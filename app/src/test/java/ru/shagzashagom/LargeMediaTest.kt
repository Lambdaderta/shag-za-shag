package ru.shagzashagom

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream

class LargeMediaTest {
    @Test fun handlesVideoProvidersWithMimeParametersOrFilenameOnly() {
        assertEquals("mp4", mediaExtension("video/mp4; codecs=avc1"))
        assertEquals("mp4", mediaExtension("application/octet-stream", "Запись.MP4"))
        assertEquals("mp4", mediaExtension("video/*", "recording.m4v"))
        assertEquals("mov", mediaExtension(null, "инструкция.MOV"))
        assertEquals("mkv", mediaExtension("video/x-matroska"))
        assertEquals("jpg", mediaExtension("image/*", "photo.JPG"))
        assertNull(mediaExtension("application/pdf", "document.mp4"))
        assertNull(mediaExtension("video/*", "photo.jpg"))
        assertNull(mediaExtension(null, "untitled"))
    }

    @Test fun streamsUpTo512MiBPerPhotoWithoutChangingVideoLimit() {
        assertEquals(512L * 1024 * 1024, MediaLimits.image)
        assertEquals(1024L * 1024 * 1024, MediaLimits.defaultVideo)
        val source = GeneratedStream(MediaLimits.image)
        val copied = runBlocking { copyWithinLimit(source, OutputStream.nullOutputStream(), MediaLimits.image) }
        assertEquals(MediaLimits.image, copied)
        assertTrue(source.largestRequest <= 64 * 1024)
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { copyWithinLimit(GeneratedStream(MediaLimits.image + 1), OutputStream.nullOutputStream(), MediaLimits.image) }
        }
        assertTrue(error.message.orEmpty().contains("512 МБ"))
    }

    @Test fun streamsVideoLargerThanOldLimitWithBoundedBuffer() {
        val size = 129L * 1024 * 1024
        val stream = GeneratedStream(size)
        var lastProgress = 0L
        val copied = runBlocking {
            copyWithinLimit(stream, OutputStream.nullOutputStream(), MediaLimits.defaultVideo) { lastProgress = it }
        }
        assertEquals(size, copied)
        assertTrue(lastProgress > 128L * 1024 * 1024 - 1)
        assertTrue(stream.largestRequest <= 64 * 1024)
    }

    @Test fun rejectsExcessDataEvenWhenNoSizeMetadataIsKnown() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { copyWithinLimit(GeneratedStream(65536L + 1), OutputStream.nullOutputStream(), 65536) }
        }
    }

    private class GeneratedStream(var remaining: Long) : InputStream() {
        var largestRequest = 0
        override fun read(): Int = error("Expected a buffered read")
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining == 0L) return -1
            largestRequest = maxOf(largestRequest, length)
            val count = minOf(remaining, length.toLong()).toInt()
            remaining -= count
            return count
        }
    }
}
