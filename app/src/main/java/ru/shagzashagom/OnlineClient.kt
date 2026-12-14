package ru.shagzashagom

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

internal class SessionExpiredException(message: String = "Сеанс завершён. Войдите снова.") : IllegalStateException(message)
internal class OnlineApiException(val status: Int, message: String) : IllegalStateException(message)

internal class OnlineClient(
    context: Context,
    serverUrl: String = context.getString(R.string.shag_server_url),
    private val connectionFor: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    private val app = context.applicationContext
    private val endpoint = serverUrl.trim().trimEnd('/').also {
        val uri = URI(it)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "Не удалось определить защищённый адрес сервера."
        }
    }
    private val preferences = app.getSharedPreferences("online_sessions", Context.MODE_PRIVATE)
    private val sessionVersionKey = "$endpoint.version"
    private val privateTls by lazy { certificateSocketFactory() }
    private val key by lazy { sessionKey() }

    val signedIn: Boolean get() = preferences.contains(endpoint)

    fun clearSession() = synchronized(sessionLock) { replaceSession(null) }

    fun call(action: String, args: JSONObject = JSONObject()): JSONObject {
        require(actionName.matches(action)) { "Недопустимое действие." }
        val session = readSession()
        val connection = open("api/$action", "POST", session)
        try {
            val payload = args.toString().toByteArray(Charsets.UTF_8)
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setFixedLengthStreamingMode(payload.size)
            writeRequest(connection, session) { it.write(payload) }
            requireSuccess(connection, session)
            val response = try {
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            } catch (_: JSONException) {
                throw IOException("Не удалось прочитать ответ сервера.")
            }
            synchronized(sessionLock) {
                requireCurrent(session)
                if (response.has("session") && !response.isNull("session")) {
                    val token = response.opt("session") as? String
                    check(token != null && bearerToken.matches(token)) { "Сервер вернул недействительный ключ сеанса." }
                    replaceSession(token)
                }
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    fun upload(file: File, area: String) {
        val limit = fileLimit(file, area)
        val length = file.length()
        require(file.isFile && length > 0L) { "Файл недоступен или пуст. Выберите его ещё раз." }
        require(length <= limit) { "Размер файла превышает ${sizeLabel(limit)}." }
        val session = readSession()
        if (area != "credential" && session.token == null) throw SessionExpiredException()
        val connection = open("files/$area/${file.name}", "PUT", session)
        try {
            connection.doOutput = true
            connection.readTimeout = fileTimeoutMs
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.setFixedLengthStreamingMode(length)
            writeRequest(connection, session) { output -> file.inputStream().use { it.copyTo(output, bufferSize) } }
            requireSuccess(connection, session)
            synchronized(sessionLock) { requireCurrent(session) }
        } finally {
            connection.disconnect()
        }
    }

    fun download(file: File, area: String) {
        val limit = fileLimit(file, area)
        val session = readSession()
        if (session.token == null) throw SessionExpiredException()
        val connection = open("files/$area/${file.name}", "GET", session)
        try {
            connection.readTimeout = fileTimeoutMs
            connection.setRequestProperty("Accept", "application/octet-stream")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val cached = file.isFile && file.length() in 1L..limit
            if (cached) connection.setRequestProperty("If-None-Match", "\"${file.name}\"")
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED && cached) {
                synchronized(sessionLock) {
                    requireCurrent(session)
                    check(file.isFile && file.length() in 1L..limit) { "Локальная копия недоступна. Откройте файл ещё раз." }
                }
                return
            }
            requireSuccess(connection, session)
            check(connection.responseCode == HttpURLConnection.HTTP_OK) { "Сервер вернул неполный файл." }
            val declaredSize = connection.contentLengthLong
            require(declaredSize <= limit) { "Размер файла превышает ${sizeLabel(limit)}." }
            val directory = requireNotNull(file.parentFile)
            check(directory.isDirectory || directory.mkdirs()) { "Не удалось подготовить папку для файла." }
            val partial = File.createTempFile(".download-", ".part", directory)
            try {
                val received = connection.inputStream.use { input ->
                    partial.outputStream().use { output -> copyDownload(input, output, limit) }
                }
                if (received == 0L || (declaredSize >= 0 && declaredSize != received)) {
                    throw IOException("Файл загружен не полностью. Повторите попытку.")
                }
                synchronized(sessionLock) {
                    requireCurrent(session)
                    Files.move(partial.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                partial.delete()
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Each seek opens a new authorized request. The caller owns the connection until it closes the range. */
    internal fun openVideoRange(name: String, area: String, start: Long, length: Long): OnlineVideoRange {
        require(area == "library" || area == "report")
        require(fileName.matches(name) && name.substringAfterLast('.') in videoExtensions)
        val limit = fileLimit(File(name), area)
        require(start in 0L..limit && (length == -1L || length > 0))
        val session = readSession()
        if (session.token == null) throw SessionExpiredException()
        val connection = open("files/$area/$name", "GET", session)
        try {
            connection.readTimeout = fileTimeoutMs
            connection.setRequestProperty("Accept", "application/octet-stream")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val end = if (length < 0) "" else (start + minOf(length, Long.MAX_VALUE - start) - 1).toString()
            connection.setRequestProperty("Range", "bytes=$start-$end")
            val status = connection.responseCode
            val header = connection.getHeaderField("Content-Range").orEmpty()
            if (status == 416 && header == "bytes */$start") {
                return OnlineVideoRange(connection, byteArrayOf().inputStream(), 0) { requireCurrent(session) }
            }
            requireSuccess(connection, session)
            val range = contentRange.matchEntire(header)
            val from = range?.groupValues?.get(1)?.toLongOrNull()
            val to = range?.groupValues?.get(2)?.toLongOrNull()
            val size = range?.groupValues?.get(3)?.toLongOrNull()
            if (status != HttpURLConnection.HTTP_PARTIAL || from != start || to == null || size == null ||
                size !in 1L..limit || to !in start until size || (length > 0 && to - start + 1 > length)) {
                throw IOException("Сервер вернул неверный фрагмент видео.")
            }
            requireCurrent(session)
            return OnlineVideoRange(connection, connection.inputStream, to - start + 1) { requireCurrent(session) }
        } catch (failure: Exception) {
            connection.disconnect()
            throw failure
        }
    }

    private fun open(path: String, method: String, session: Session): HttpsURLConnection =
        connectionFor(URL("$endpoint/$path")).apply {
            privateTls?.let { sslSocketFactory = it }
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 15_000
            readTimeout = 40_000
            requestMethod = method
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-store")
            setRequestProperty("X-Request-Id", UUID.randomUUID().toString())
            session.token?.let { setRequestProperty("Authorization", "Bearer $it") }
        }

    private fun writeRequest(connection: HttpsURLConnection, session: Session, write: (OutputStream) -> Unit) {
        try {
            connection.outputStream.use(write)
        } catch (failure: IOException) {
            // A server may reject the upload before it has consumed the body.
            if (runCatching { connection.responseCode }.getOrDefault(-1) in 400..599) requireSuccess(connection, session)
            throw failure
        }
    }

    private fun requireSuccess(connection: HttpsURLConnection, session: Session) {
        val status = connection.responseCode
        if (status in 200..299) return
        val message = runCatching {
            connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val body = CharArray(8192)
                var count = 0
                while (count < body.size) {
                    val read = reader.read(body, count, body.size - count)
                    if (read < 0) break
                    count += read
                }
                (JSONObject(String(body, 0, count)).opt("error") as? String)?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
        if (status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            synchronized(sessionLock) {
                if (session.token != null && currentVersion() == session.version) replaceSession(null)
            }
            throw SessionExpiredException(message ?: "Сеанс завершён. Войдите снова.")
        }
        throw OnlineApiException(status, message ?: when (status) {
            HttpURLConnection.HTTP_FORBIDDEN -> "Нет доступа к этим данным."
            HttpURLConnection.HTTP_NOT_FOUND -> "Данные больше недоступны."
            HttpURLConnection.HTTP_ENTITY_TOO_LARGE -> "Файл слишком большой."
            429 -> "Слишком много запросов. Повторите немного позже."
            else -> "Сервер не выполнил запрос. Попробуйте ещё раз."
        })
    }

    private fun fileLimit(file: File, area: String): Long {
        require(fileName.matches(file.name)) { "Недопустимое имя файла." }
        return when (area) {
            "credential" -> {
                require(file.extension in setOf("pdf", "jpg", "jpeg", "png", "webp")) { "Неподдерживаемый формат документа." }
                MediaLimits.document
            }
            "library", "report" -> {
                require(file.extension in videoExtensions || file.extension in imageExtensions) { "Неподдерживаемый формат вложения." }
                MediaLimits.forFile(file, MediaLimits.video(app))
            }
            else -> throw IllegalArgumentException("Недопустимая папка вложения.")
        }
    }

    private fun copyDownload(input: InputStream, output: OutputStream, limit: Long): Long {
        val buffer = ByteArray(bufferSize)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return total
            require(count.toLong() <= limit - total) { "Размер файла превышает ${sizeLabel(limit)}." }
            output.write(buffer, 0, count)
            total += count
        }
    }

    private class Session(val version: Long, val token: String?)

    private fun currentVersion() = preferences.getLong(sessionVersionKey, 0L)

    private fun requireCurrent(session: Session) {
        check(currentVersion() == session.version) { "Учётная запись изменилась. Откройте экран ещё раз." }
    }

    private fun readSession(): Session = synchronized(sessionLock) {
        val version = currentVersion()
        val encoded = preferences.getString(endpoint, null) ?: return@synchronized Session(version, null)
        val token = try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            require(payload.size > 28)
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, payload, 0, 12))
                updateAAD(endpoint.toByteArray(Charsets.UTF_8))
                doFinal(payload, 12, payload.size - 12).toString(Charsets.UTF_8)
            }
        } catch (_: GeneralSecurityException) {
            replaceSession(null)
            throw SessionExpiredException()
        } catch (_: IllegalArgumentException) {
            replaceSession(null)
            throw SessionExpiredException()
        }
        Session(version, token)
    }

    // Called with sessionLock held, including across multiple Store instances.
    private fun replaceSession(token: String?) {
        val edit = preferences.edit().putLong(sessionVersionKey, currentVersion() + 1)
        if (token == null) edit.remove(endpoint)
        else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(endpoint.toByteArray(Charsets.UTF_8))
            check(cipher.iv.size == 12)
            val encrypted = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
            edit.putString(endpoint, Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }
        check(edit.commit()) { "Не удалось сохранить состояние входа на устройстве." }
    }

    private fun sessionKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    @SuppressLint("DiscouragedApi")
    private fun certificateSocketFactory(): SSLSocketFactory? {
        // The private CA is present only in builds configured for that server.
        val resource = app.resources.getIdentifier("shag_ca", "raw", app.packageName)
        if (resource == 0) return null
        val ca = app.resources.openRawResource(resource).use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val anchors = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("server-ca", ca) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(anchors) }
        return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
    }

    private companion object {
        val sessionLock = Any()
        val actionName = Regex("[A-Za-z][A-Za-z0-9_.-]{0,79}")
        val fileName = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\.[a-z0-9]{2,5}")
        val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
        val bearerToken = Regex("[A-Za-z0-9._~+/=-]{1,8192}")
        const val keyAlias = "shagzashagom.online.session.v1"
        const val bufferSize = 64 * 1024
        const val fileTimeoutMs = 120_000
    }
}
