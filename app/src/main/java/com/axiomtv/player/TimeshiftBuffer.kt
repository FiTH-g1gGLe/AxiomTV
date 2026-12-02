package com.axiomtv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.RandomAccessFile

/**
 * Pause for live TV. When you pause, the channel keeps downloading into a file on the device (using the same single
 * connection to the provider, so one-screen accounts still work). Pressing play again carries on from the moment you
 * paused, reading from that file while it keeps filling, so you stay behind live until you choose "Go live".
 */
class TimeshiftBuffer(
    private val file: File,
    private val client: OkHttpClient,
    private val userAgent: String,
) {
    @Volatile var bytesWritten = 0L
        private set

    /** Downloading has stopped (provider closed the stream, the buffer is full, or it was stopped). */
    @Volatile var finished = false
        private set

    @Volatile var startedAt = 0L
        private set

    private var job: Job? = null

    fun start(
        url: String,
        scope: CoroutineScope,
    ) {
        stop()
        file.parentFile?.mkdirs()
        file.delete()
        bytesWritten = 0
        finished = false
        startedAt = System.currentTimeMillis()
        job =
            scope.launch(Dispatchers.IO) {
                try {
                    val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            Timber.w("Pause buffer: provider answered %d", response.code)
                            return@use
                        }
                        val input = response.body?.byteStream() ?: return@use
                        file.outputStream().use { out ->
                            val chunk = ByteArray(64 * 1024)
                            while (isActive) {
                                val read = input.read(chunk)
                                if (read < 0) break
                                out.write(chunk, 0, read)
                                out.flush()
                                bytesWritten += read
                                if (bytesWritten >= MAX_BYTES || file.usableSpace < MIN_FREE_BYTES) {
                                    Timber.i("Pause buffer full at %d MB", bytesWritten / 1_000_000)
                                    break
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (isActive) Timber.w(e, "Pause buffer stopped")
                } finally {
                    finished = true
                }
            }
    }

    fun stop() {
        job?.cancel()
        job = null
        finished = true
    }

    fun clear() {
        stop()
        file.delete()
        bytesWritten = 0
    }

    /** Reads the buffer file, waiting for more to arrive when it reaches the end of what's downloaded so far. */
    @OptIn(UnstableApi::class)
    inner class Source : BaseDataSource(false) {
        private var raf: RandomAccessFile? = null
        private var position = 0L
        private var uri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            raf = RandomAccessFile(file, "r")
            position = dataSpec.position
            transferStarted(dataSpec)
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (length == 0) return 0
            val r = raf ?: return C.RESULT_END_OF_INPUT
            var waited = 0
            while (position >= bytesWritten) {
                if (finished) return C.RESULT_END_OF_INPUT
                // Nothing new yet: wait a little (the player shows buffering if the provider is slow)
                if (waited > WAIT_LIMIT_MS) return C.RESULT_END_OF_INPUT
                Thread.sleep(40)
                waited += 40
            }
            val available = (bytesWritten - position).coerceAtMost(length.toLong()).toInt()
            r.seek(position)
            val read = r.read(buffer, offset, available)
            if (read <= 0) return C.RESULT_END_OF_INPUT
            position += read
            bytesTransferred(read)
            return read
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            raf?.close()
            raf = null
            if (uri != null) {
                uri = null
                transferEnded()
            }
        }
    }

    companion object {
        /** About 1.5 hours of a typical HD channel. */
        private const val MAX_BYTES = 3_000_000_000L
        private const val MIN_FREE_BYTES = 300_000_000L
        private const val WAIT_LIMIT_MS = 20_000
    }
}
