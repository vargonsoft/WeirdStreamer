package com.vargon.weirdstreamer.music

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vargon.weirdstreamer.CredentialManager
import com.vargon.weirdstreamer.api.ApiClient
import com.vargon.weirdstreamer.api.models.MusicPlayed
import com.vargon.weirdstreamer.downloads.DownloadStore
import com.vargon.weirdstreamer.repository.normalizedServerUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Fetches the music download queue a track at a time (docs/MUSIC.md, Phase 7), in the background with a
 * notification, on Wi-Fi unless Settings › Downloads allows mobile data (the videos' setting). An original is
 * the file as it is; a conversion comes whole through the stream (`audiocodec=`). Also fetches the groups'
 * covers and sends the plays made offline.
 */
class MusicDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        private const val WORK_NAME = "music-downloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 4102

        fun schedule(context: Context, restart: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<MusicDownloadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (DownloadStore.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
                request
            )
        }

        /** Sends plays made offline (and fetches what's queued) once a network is there. */
        fun sendPlays(context: Context) = schedule(context)
    }

    private val credentials = CredentialManager(context)

    override suspend fun doWork(): Result {
        DownloadStore.init(applicationContext)
        MusicDownloads.init(applicationContext)
        sendPlays()
        while (true) {
            val d = MusicDownloads.nextQueued() ?: break
            setForeground(foregroundInfo(d))
            try {
                download(d)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Network trouble: back to the queue, and WorkManager tries again later
                MusicDownloads.update(d.id) { it.copy(state = MusicDownload.State.QUEUED) }
                return Result.retry()
            } catch (e: Exception) {
                MusicDownloads.update(d.id) { it.copy(state = MusicDownload.State.FAILED, error = e.message ?: "Download failed") }
            }
        }
        fetchCovers()
        fetchLyrics()
        return Result.success()
    }

    private fun http(server: String, account: String?) = ApiClient.downloadClient(server, credentials, account)

    private suspend fun download(start: MusicDownload) = withContext(Dispatchers.IO) {
        if (start.account != null && credentials.tokenOf(start.serverAddress, start.account) == null) {
            throw IllegalStateException("Sign in to the server as ${start.account} again, then retry")
        }
        MusicDownloads.update(start.id) { it.copy(state = MusicDownload.State.DOWNLOADING, bytesDone = 0) } ?: return@withContext
        val path = Base64.encodeToString(start.path.toByteArray(), Base64.NO_WRAP)
        val url = normalizedServerUrl(start.serverAddress) + "/api/media/stream?path=" +
            java.net.URLEncoder.encode(path, "UTF-8") + "&auto-transcode=0" + start.query
        val part = MusicDownloads.partFile(start)
        // A conversion takes a while to start: the server makes it as it sends it
        val client = http(start.serverAddress, start.account).newBuilder().readTimeout(3, TimeUnit.MINUTES).build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException(if (response.code == 404) "No longer on the server" else "The server answered ${response.code}")
            }
            val body = response.body ?: throw IOException("No data")
            val total = body.contentLength().coerceAtLeast(0)
            var done = 0L
            var shown = 0L
            part.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - shown > 512 * 1024) {
                            shown = done
                            // Removed meanwhile: stop
                            MusicDownloads.update(start.id) { it.copy(bytesDone = done, bytesTotal = total) } ?: return@withContext
                        }
                    }
                }
            }
            if (total > 0 && done < total) throw IOException("Cut off")
        }
        val target = MusicDownloads.finalFile(start)
        if (MusicDownloads.get(start.id) == null || !part.renameTo(target)) {
            part.delete()
            return@withContext
        }
        MusicDownloads.update(start.id) {
            it.copy(state = MusicDownload.State.DONE, localFile = target.absolutePath, bytesDone = target.length(), bytesTotal = target.length())
        } ?: target.delete()
    }

    private suspend fun fetchCovers() = withContext(Dispatchers.IO) {
        for (g in MusicDownloads.coversToFetch()) {
            val cover = g.cover ?: continue
            runCatching {
                val url = normalizedServerUrl(g.serverAddress) + cover + "&size=600"
                http(g.serverAddress, g.account).newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val file = MusicDownloads.coverFile(g)
                    r.body?.byteStream()?.use { input -> file.outputStream().use { input.copyTo(it) } }
                    MusicDownloads.setCover(g.id, g.serverAddress, g.account, file.absolutePath)
                }
            }
        }
    }

    // Each downloaded track's lyrics; those the server can't give now are tried at the next run
    private suspend fun fetchLyrics() = withContext(Dispatchers.IO) {
        for (d in MusicDownloads.lyricsToFetch()) {
            runCatching {
                val api = ApiClient.create(d.serverAddress, credentials, d.account)
                val r = api.musicLyrics(Base64.encodeToString(d.path.toByteArray(), Base64.NO_WRAP))
                val body = r.body()
                if (r.isSuccessful && body != null && MusicDownloads.get(d.id) != null) MusicDownloads.saveLyrics(d, body)
            }
        }
    }

    // Plays made offline, as the player would have sent them
    private suspend fun sendPlays() = withContext(Dispatchers.IO) {
        val plays = MusicDownloads.takePlays()
        val failed = plays.filter { p ->
            runCatching {
                val api = ApiClient.create(p.serverAddress, credentials, p.account)
                api.musicPlayed(MusicPlayed(Base64.encodeToString(p.path.toByteArray(), Base64.NO_WRAP))).isSuccessful
            }.getOrDefault(false).not()
        }
        // Kept for the next run unless the server refused them for good
        failed.forEach { MusicDownloads.addPlay(it) }
    }

    private fun foregroundInfo(d: MusicDownload): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
        val left = MusicDownloads.tracks.value.count { it.isActive }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(d.track.title)
            .setContentText(if (left > 1) "$left songs left" else "Downloading for offline listening")
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }
}
