package com.vargon.weirdstreamer.ui.components

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.vargon.weirdstreamer.WeirdStreamerApplication
import okhttp3.Call
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicLong

/** A server stream whose connection was lost partway and couldn't be picked up again. */
class StreamLostException(cause: IOException) : IOException(cause)

/**
 * Picks a server's transcode up again where its connection was lost. Its length isn't known, and ExoPlayer starts
 * such a stream over from the beginning after an error; but the server keeps it for a player that comes back
 * (transcache.go). Connections do get lost: a player with minutes of video stops reading, and a proxy in front of
 * the server closes one nothing is read from. Files (whose length is known) are left to ExoPlayer.
 */
@OptIn(UnstableApi::class)
class ResumingDataSource(private val upstream: DataSource, private val connections: StreamConnections? = null) : DataSource {
    @Volatile private var call: Call? = null
    @Volatile private var opened: Uri? = null
    @Volatile private var reading = false
    @Volatile private var readAt = 0L

    /** Closes its connection when it's [uri]'s and nothing has read from it for a moment; the next read opens it again. */
    internal fun hangUp(uri: Uri, now: Long) {
        if (opened == uri && !reading && now - readAt > 700) call?.cancel()
    }

    private fun connect(dataSpec: DataSpec): Long {
        reading = true
        try {
            return upstream.open(dataSpec)
        } finally {
            call = connections?.last?.get()
            readAt = SystemClock.elapsedRealtime()
            reading = false
        }
    }

    private var spec: DataSpec? = null // set for a stream to pick up again
    private var read = 0L
    private var lostSince = 0 // times it was lost without another byte in between

    override fun open(dataSpec: DataSpec): Long {
        spec = null
        read = 0
        lostSince = 0
        opened = dataSpec.uri
        connections?.add(this)
        val length = connect(dataSpec)
        // (a part asked for from the middle comes with a made-up end, transcodeUnknownLength)
        if (length == C.LENGTH_UNSET.toLong() || length > 1L shl 41) spec = dataSpec
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            try {
                reading = true
                val count = upstream.read(buffer, offset, length)
                if (count > 0) {
                    read += count
                    lostSince = 0
                }
                return count
            } catch (e: IOException) {
                val from = spec
                if (from == null || Thread.currentThread().isInterrupted) throw e
                if (++lostSince > WAITS_MS.size) throw StreamLostException(e)
                resume(from, e)
            } finally {
                readAt = SystemClock.elapsedRealtime()
                reading = false
            }
        }
    }

    private fun resume(from: DataSpec, lost: IOException) {
        var failure = lost
        for (wait in WAITS_MS) {
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
            try {
                upstream.close()
            } catch (_: IOException) {
            }
            try {
                connect(from.subrange(read))
                return
            } catch (e: IOException) {
                failure = e
                if (e is HttpDataSource.InvalidResponseCodeException) break // the server no longer has it
            }
        }
        throw StreamLostException(failure)
    }

    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
    override fun close() {
        spec = null
        opened = null
        call = null
        connections?.remove(this)
        upstream.close()
    }

    class Factory(private val upstream: DataSource.Factory, private val connections: StreamConnections? = null) : DataSource.Factory {
        override fun createDataSource(): DataSource = ResumingDataSource(upstream.createDataSource(), connections)
    }

    companion object {
        private val WAITS_MS = longArrayOf(0, 1000, 2000, 4000, 8000)
    }
}

/** One player's connections to the server: what arrives over them, and closing one that nothing reads from now. */
@OptIn(UnstableApi::class)
class StreamConnections : Call.Factory, TransferListener {
    internal val last = ThreadLocal<Call>() // the call a thread made last
    private val count = AtomicLong()
    private val open = mutableSetOf<ResumingDataSource>()

    /** The bytes that have arrived in all. */
    val arrived: Long get() = count.get()

    override fun newCall(request: Request): Call =
        WeirdStreamerApplication.getOkHttpClient().newCall(request).also { last.set(it) }

    internal fun add(source: ResumingDataSource) = synchronized(open) { open.add(source); Unit }
    internal fun remove(source: ResumingDataSource) = synchronized(open) { open.remove(source); Unit }

    /** Closes the connection of [uri]'s stream if the player no longer reads it: what the server still sent would take its
     *  share from the stream that's to take over. A player that reads on after all opens it again where it was. */
    fun hangUp(uri: Uri) {
        val now = SystemClock.elapsedRealtime()
        synchronized(open) { open.toList() }.forEach { it.hangUp(uri, now) }
    }

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        count.addAndGet(bytesTransferred.toLong())
    }
}

/** Has the media source factory read the server's streams through [connections], each picked up again when its connection
 *  is lost; one that can't be is the player's error at once, never the stream over from its beginning. */
@OptIn(UnstableApi::class)
fun DefaultMediaSourceFactory.setServerStreams(connections: StreamConnections): DefaultMediaSourceFactory =
    setDataSourceFactory(ResumingDataSource.Factory(
        OkHttpDataSource.Factory(connections).setUserAgent("WeirdStreamer/1.0").setTransferListener(connections), connections))
        .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                if (info.exception is StreamLostException) C.TIME_UNSET else super.getRetryDelayMsFor(info)
        })
