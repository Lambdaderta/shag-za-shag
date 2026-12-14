package ru.shagzashagom

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import javax.net.ssl.HttpsURLConnection

internal class OnlineVideoRange(
    private val connection: HttpsURLConnection,
    val input: InputStream,
    val length: Long,
    val checkSession: () -> Unit,
) : Closeable {
    override fun close() {
        try { input.close() } finally { connection.disconnect() }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun onlineVideoSource(client: OnlineClient, name: String, area: String): MediaSource {
    val uri = Uri.Builder().scheme("shag-media").authority(area).appendPath(name).build()
    return ProgressiveMediaSource.Factory { OnlineVideoDataSource(client, name, area) }
        .createMediaSource(MediaItem.fromUri(uri))
}

@androidx.annotation.OptIn(UnstableApi::class)
private class OnlineVideoDataSource(
    private val client: OnlineClient,
    private val name: String,
    private val area: String,
) : BaseDataSource(true) {
    private var body: OnlineVideoRange? = null
    private var sourceUri: Uri? = null
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val range = try {
            client.openVideoRange(name, area, dataSpec.position, dataSpec.length)
        } catch (error: IllegalStateException) {
            throw IOException(error.message, error)
        } catch (error: IllegalArgumentException) {
            throw IOException(error.message, error)
        }
        body = range
        remaining = range.length
        sourceUri = dataSpec.uri
        transferStarted(dataSpec)
        return range.length
    }

    override fun getUri(): Uri? = sourceUri

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val range = checkNotNull(body)
        try { range.checkSession() } catch (failure: IllegalStateException) { throw IOException(failure.message, failure) }
        val count = range.input.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (count < 0) throw EOFException("Загрузка видео прервалась.")
        remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun close() {
        val range = body ?: return
        body = null
        sourceUri = null
        remaining = 0L
        try { range.close() } finally { transferEnded() }
    }
}
