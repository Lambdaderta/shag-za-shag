package ru.shagzashagom

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.cert.Certificate
import java.util.ArrayDeque
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

@RunWith(AndroidJUnit4::class)
class OnlineClientTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val endpoint = "https://transport-${UUID.randomUUID()}.example.test"
    private val replies = ArrayDeque<Reply>()
    private val requests = mutableListOf<TestConnection>()
    private val directory by lazy { File(context.cacheDir, UUID.randomUUID().toString()).apply { mkdirs() } }

    private fun client() = OnlineClient(context, endpoint) { url ->
        TestConnection(url, replies.removeFirst()).also(requests::add)
    }

    @After fun cleanUp() {
        context.getSharedPreferences("online_sessions", Context.MODE_PRIVATE).edit()
            .remove(endpoint).remove("$endpoint.version").commit()
        directory.deleteRecursively()
    }

    @Test fun bearerIsEncryptedRestoredAndClearedOnUnauthorized() {
        val token = "test-only-token-${UUID.randomUUID()}"
        val original = client()
        assertFalse(original.signedIn)
        replies += Reply(json = JSONObject().put("session", token))
        val args = JSONObject().put("login", "test")
        original.call("login", args)
        val login = requests.single()
        assertEquals("/api/login", login.url.path)
        assertEquals("POST", login.requestMethod)
        assertEquals(args.toString(), login.written.toString("UTF-8"))
        assertEquals(args.toString().toByteArray().size.toLong(), login.length)
        assertNull(login.getRequestProperty("Authorization"))
        val requestId = login.getRequestProperty("X-Request-Id")
        UUID.fromString(requestId)
        val stored = context.getSharedPreferences("online_sessions", Context.MODE_PRIVATE).getString(endpoint, null)
        assertTrue(stored != null && !stored.contains(token))

        val restored = client()
        assertTrue(restored.signedIn)
        replies += Reply(json = JSONObject().put("ok", true))
        assertTrue(restored.call("snapshot").getBoolean("ok"))
        assertEquals("Bearer $token", requests.last().getRequestProperty("Authorization"))
        assertNotEquals(requestId, requests.last().getRequestProperty("X-Request-Id"))
        replies += Reply(status = 401, json = JSONObject().put("error", "Сеанс отозван."))
        val error = runCatching { restored.call("snapshot") }.exceptionOrNull()
        assertTrue(error is SessionExpiredException)
        assertEquals("Сеанс отозван.", error?.message)
        assertFalse(original.signedIn)
    }

    @Test fun onlyCredentialUploadAcceptsAnonymousRequestAndUsesFixedLengthBody() {
        val api = client()
        val bytes = ByteArray(150_000) { (it % 97).toByte() }
        val photo = File(directory, "${UUID.randomUUID()}.jpg").apply { writeBytes(bytes) }
        assertTrue(runCatching { api.upload(photo, "report") }.exceptionOrNull() is SessionExpiredException)
        assertTrue(runCatching { api.download(photo, "credential") }.exceptionOrNull() is SessionExpiredException)
        assertTrue(requests.isEmpty())
        replies += Reply(status = 201)
        api.upload(photo, "credential")
        val upload = requests.single()
        assertEquals("/files/credential/${photo.name}", upload.url.path)
        assertEquals("PUT", upload.requestMethod)
        assertEquals(bytes.size.toLong(), upload.length)
        assertNull(upload.getRequestProperty("Authorization"))
        assertArrayEquals(bytes, upload.written.toByteArray())
    }

    @Test fun downloadRechecksCachedFileAccessAndPublishesOnlyCompleteTransfers() {
        val api = client()
        replies += Reply(json = JSONObject().put("session", "test-token"))
        api.call("login")
        val file = File(directory, "${UUID.randomUUID()}.mp4")
        val packet = ByteArray(150_000) { (it % 113).toByte() }
        replies += Reply(bytes = packet)
        api.download(file, "library")
        assertEquals("/files/library/${file.name}", requests.last().url.path)
        assertNull(requests.last().getRequestProperty("If-None-Match"))
        assertArrayEquals(packet, file.readBytes())
        replies += Reply(status = 304)
        api.download(file, "library")
        assertEquals("GET", requests.last().requestMethod)
        assertEquals("Bearer test-token", requests.last().getRequestProperty("Authorization"))
        assertEquals("\"${file.name}\"", requests.last().getRequestProperty("If-None-Match"))
        replies += Reply(status = 403, json = JSONObject().put("error", "Нет доступа к файлу."))
        val denied = runCatching { api.download(file, "library") }.exceptionOrNull()
        assertTrue(denied is OnlineApiException && denied.status == 403)
        replies += Reply(bytes = byteArrayOf(5), declaredSize = 2048)
        assertTrue(runCatching { api.download(file, "library") }.exceptionOrNull() is IOException)
        assertArrayEquals(packet, file.readBytes())
        assertEquals(listOf(file), directory.listFiles()?.toList())
    }

    private class Reply(
        val status: Int = 200,
        json: JSONObject = JSONObject(),
        val bytes: ByteArray = json.toString().toByteArray(),
        val declaredSize: Long = bytes.size.toLong(),
    )

    private class TestConnection(url: URL, private val reply: Reply) : HttpsURLConnection(url) {
        val written = ByteArrayOutputStream()
        val length get() = maxOf(fixedContentLength.toLong(), fixedContentLengthLong)
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getResponseCode() = reply.status
        override fun getOutputStream() = written
        override fun getInputStream() = reply.bytes.inputStream()
        override fun getErrorStream() = reply.bytes.inputStream()
        override fun getContentLengthLong() = reply.declaredSize
    }
}
