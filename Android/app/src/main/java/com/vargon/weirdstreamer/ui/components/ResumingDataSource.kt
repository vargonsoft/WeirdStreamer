package com.vargon.weirdstreamer.ui.components

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import java.io.InterruptedIOException

/** A server stream whose connection was lost partway and couldn't be picked up again. */
class StreamLostException(cause: IOException) : IOException(cause)

/**
 * Picks a server's transcode up again where its connection was lost. Its length isn't known, and ExoPlayer starts
 * such a stream over from the beginning after an error; but the server keeps it for a player that comes back
 * (transcache.go). Connections do get lost: a player with minutes of video stops reading, and a proxy in front of
 * the server closes one nothing is read from. Files (whose length is known) are left to ExoPlayer.
 */
@OptIn(UnstableApi::class)
class ResumingDataSource(private val upstream: DataSource) : DataSource {
    private var spec: DataSpec? = null // set for a stream to pick up again
    private var read = 0L
    private var lostSince = 0 // times it was lost without another byte in between

    override fun open(dataSpec: DataSpec): Long {
        spec = null
        read = 0
        lostSince = 0
        val length = upstream.open(dataSpec)
        // (a part asked for from the middle comes with a made-up end, transcodeUnknownLength)
        if (length == C.LENGTH_UNSET.toLong() || length > 1L shl 41) spec = dataSpec
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            try {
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
                upstream.open(from.subrange(read))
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
        upstream.close()
    }

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = ResumingDataSource(upstream.createDataSource())
    }

    companion object {
        private val WAITS_MS = longArrayOf(0, 1000, 2000, 4000, 8000)
    }
}

/** Has the media source factory read the server's streams through [upstream], each picked up again when its connection
 *  is lost; one that can't be is the player's error at once, never the stream over from its beginning. */
@OptIn(UnstableApi::class)
fun DefaultMediaSourceFactory.setServerStreams(upstream: DataSource.Factory): DefaultMediaSourceFactory =
    setDataSourceFactory(ResumingDataSource.Factory(upstream))
        .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                if (info.exception is StreamLostException) C.TIME_UNSET else super.getRetryDelayMsFor(info)
        })
