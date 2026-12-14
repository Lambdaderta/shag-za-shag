package ru.shagzashagom

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.time.format.DateTimeParseException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

internal class HttpFailure(val status: Int, message: String) : RuntimeException(message)

private fun HttpExchange.json(code: Int, data: JSONObject) {
    val bytes = data.toString().toByteArray()
    responseHeaders.set("Content-Type", "application/json; charset=utf-8")
    sendResponseHeaders(code, bytes.size.toLong())
    responseBody.use { it.write(bytes) }
}

private fun HttpExchange.length(limit: Long): Long {
    val value = requestHeaders.getFirst("Content-Length")?.toLongOrNull() ?: 0
    if (value <= 0 || value > limit) throw HttpFailure(413, "Допустимый размер от 1 байта до ${sizeLabel(limit)}.")
    return value
}

// Authorize the file before disclosing its size, cache state or any byte range.
private fun HttpExchange.sendFile(file: File) {
    val tag = "\"" + file.name + "\""
    responseHeaders.set("ETag", tag)
    responseHeaders.set("Accept-Ranges", "bytes")
    if (requestHeaders.getFirst("If-None-Match") == tag) return sendResponseHeaders(304, -1)
    val size = file.length()
    val range = requestHeaders.getFirst("Range")
    var start = 0L
    var end = size - 1
    fun invalid(): Nothing {
        responseHeaders.set("Content-Range", "bytes */$size")
        throw HttpFailure(416, "Эта часть файла недоступна.")
    }
    if (range != null) {
        val (from, to) = Regex("bytes=([0-9]*)-([0-9]*)").matchEntire(range)?.destructured ?: invalid()
        if (from.isBlank()) {
            val count = to.toLongOrNull() ?: invalid()
            start = maxOf(0L, size - count)
        } else {
            start = from.toLongOrNull() ?: invalid()
            if (to.isNotEmpty()) end = minOf(end, to.toLongOrNull() ?: invalid())
        }
        if (start > end) invalid()
        responseHeaders.set("Content-Range", "bytes $start-$end/$size")
    }
    val length = end - start + 1
    responseHeaders.set("Content-Type", "application/octet-stream")
    file.inputStream().use { source ->
        source.channel.position(start)
        sendResponseHeaders(if (range == null) 200 else 206, length)
        val buffer = ByteArray(128 * 1024)
        var remaining = length
        while (remaining > 0) {
            val n = source.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (n < 0) throw IOException("Short file")
            responseBody.write(buffer, 0, n)
            remaining -= n
        }
    }
}

private class Limits {
    private val counters = ConcurrentHashMap<String, Int>()
    private var bucket = 0L
    @Synchronized fun allow(key: String, maximum: Int) {
        val minute = System.currentTimeMillis() / 60_000
        if (minute != bucket) {
            counters.clear()
            bucket = minute
        }
        if (counters.merge(key, 1, Int::plus)!! > maximum) throw HttpFailure(429, "Слишком много попыток. Подождите минуту.")
    }
}

private class Service(private val database: Database) {
    private val limits = Limits()
    private val transfers = Semaphore(12)
    private val uploadDir = File(database.home, "incoming")
    private val apiRoute = Regex("/api/([a-zA-Z]+)")
    private val fileRoute = Regex("/files/(report|library|credential)/([a-fA-F0-9-]{36}\\.[a-z0-9]{2,5})")
    private val tokens = Regex("Bearer ([A-Za-z0-9_-]{43})")

    fun handle(exchange: HttpExchange) = exchange.use { http ->
        http.responseHeaders.set("Cache-Control", "no-store")
        http.responseHeaders.set("X-Content-Type-Options", "nosniff")
        try {
            route(http)
        } catch (e: Exception) {
            if (http.responseCode != -1 || e is IOException) return@use
            val status = when (e) {
                is HttpFailure -> e.status
                is IllegalStateException -> 403
                is IllegalArgumentException, is JSONException, is DateTimeParseException -> 400
                else -> 500
            }
            if (status == 500) System.err.println("Request failure: " + e.javaClass.name)
            val reason = e.message?.takeIf {
                (e is IllegalStateException || e is IllegalArgumentException || e is HttpFailure) &&
                    it.length <= 250 && it.any { c -> c in 'А'..'я' }
            } ?: if (status == 500) "Временная ошибка сервера." else "Проверьте данные запроса."
            http.json(status, obj("error" to reason))
        }
    }

    private fun route(http: HttpExchange) {
        val path = http.requestURI.rawPath
        val method = http.requestMethod
        if (path == "/health" && method == "GET") return http.json(200, obj("ok" to true))
        val ip = http.requestHeaders.getFirst("X-Real-IP") ?: http.remoteAddress.hostString
        val token = http.requestHeaders.getFirst("Authorization")?.let {
            tokens.matchEntire(it)?.groupValues?.get(1) ?: throw HttpFailure(401, "Войдите снова.")
        }
        val action = apiRoute.matchEntire(path)?.groupValues?.get(1)
        if (method == "POST" && action != null) {
            if (action in setOf("login", "register", "redeemSpecialistCode", "setUpAdmin")) limits.allow("auth/$ip", 30)
            if (action == "submitApplication") limits.allow("apply/$ip", 10)
            if (token == null) limits.allow("public/$ip", 180)
            else limits.allow("session/" + digest(token), 240)
            val size = http.length(1024L * 1024).toInt()
            val bytes = http.requestBody.readNBytes(size)
            require(bytes.size == size)
            val input = JSONObject(bytes.toString(Charsets.UTF_8))
            val result = database.request(token) { handle(action, input) }
            return http.json(200, result)
        }

        val match = fileRoute.matchEntire(path) ?: throw HttpFailure(404, "Адрес недоступен.")
        val (area, name) = match.destructured
        if (token == null && !(area == "credential" && method == "PUT")) throw HttpFailure(401, "Войдите в аккаунт.")
        if (!transfers.tryAcquire()) throw HttpFailure(503, "Сервер занят. Повторите попытку позже.")
        try {
            when (method) {
                "GET" -> {
                    val file = database.request(token) { fileForRead(area, name) }
                    http.sendFile(file)
                }
                "PUT" -> {
                    limits.allow("uploads/$ip", if (area == "credential") 8 else 30)
                    val target = database.request(token) { fileForWrite(area, name) }
                    val limit = when {
                        area == "credential" -> 24L * 1024 * 1024
                        target.extension in videoExtensions -> 1024L * 1024 * 1024
                        else -> maxImageSize
                    }
                    val size = http.length(limit)
                    if (uploadDir.usableSpace < size + 20L * 1024 * 1024 * 1024)
                        throw HttpFailure(507, "На сервере недостаточно места.")
                    val file = File.createTempFile("upload-", ".part", uploadDir)
                    try {
                        val saved = file.outputStream().use { http.requestBody.copyTo(it, 128 * 1024) }
                        require(saved == size) { "Файл передан не полностью." }
                        database.request(token) { saveUpload(file, area, name) }
                        http.json(200, obj("ok" to true))
                    } finally {
                        file.delete()
                    }
                }
                else -> throw HttpFailure(405, "Метод недоступен.")
            }
        } finally {
            transfers.release()
        }
    }
}

fun main() {
    val home = File(requireNotNull(System.getenv("SHAG_DATA")))
    for (area in listOf("credential", "library", "report", "incoming")) File(home, area).mkdirs()
    File(home, "incoming").listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
    val database = Database(home)
    val service = Service(database)
    val port = System.getenv("SHAG_PORT")?.toInt() ?: 18444
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", port), 128)
    server.createContext("/", service::handle)
    server.executor = Executors.newFixedThreadPool(32)
    val cleaner = Executors.newSingleThreadScheduledExecutor()
    cleaner.scheduleAtFixedRate({
        runCatching { database.request(null) { collectExpiredFiles() } }
            .onFailure { System.err.println("Upload cleanup failed") }
    }, 0, 1, TimeUnit.HOURS)
    Runtime.getRuntime().addShutdownHook(Thread { server.stop(2) })
    server.start()
    println("Shag service listening on loopback port $port")
}
