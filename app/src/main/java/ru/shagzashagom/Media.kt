package ru.shagzashagom

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

internal object MediaLimits {
    const val defaultVideo = 1024L * 1024 * 1024
    const val image = maxImageSize
    const val document = 24L * 1024 * 1024
    fun video(context: Context) = localConfigString(context, R.string.shag_video_limit_bytes)?.toLongOrNull() ?: defaultVideo
    fun forFile(file: File, videoLimit: Long) = if (file.extension in videoExtensions) videoLimit else image
}

internal fun localConfigString(context: Context, resource: Int): String? = try {
    context.getString(resource)
} catch (_: Resources.NotFoundException) {
    null
}

private val safeName = Regex("^[0-9a-fA-F-]{36}\\.[a-z0-9]{2,5}$")
private const val diskReserve = 8L * 1024 * 1024

private fun draftFile(context: Context, name: String, library: Boolean): File {
    require(safeName.matches(name) && name.substringAfterLast('.') in videoExtensions + imageExtensions)
    return File(File(context.filesDir, if (library) "library_media" else "media"), name)
}

private fun newMediaFile(context: Context, extension: String, library: Boolean): File =
    draftFile(context, "${UUID.randomUUID()}.$extension", library)

internal fun discardDraftMedia(context: Context, name: String, library: Boolean = false) {
    runCatching { draftFile(context, name, library).delete() }
}

internal fun mediaExtension(mime: String?, displayName: String? = null): String? {
    val type = mime.orEmpty().substringBefore(';').trim().lowercase()
    return when (type) {
        "video/mp4", "video/x-m4v", "video/m4v", "application/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/3gpp", "video/3gp" -> "3gp"
        "video/x-matroska", "video/mkv", "application/x-matroska" -> "mkv"
        "video/quicktime", "video/mov" -> "mov"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/heic", "image/heif" -> "heic"
        "image/avif" -> "avif"
        "image/gif" -> "gif"
        else -> {
            // Some document providers expose only a filename and a generic MIME type.
            val extension = displayName?.substringAfterLast('.', "")?.lowercase() ?: return null
            val normalized = if (extension == "m4v") "mp4" else extension
            when (type) {
                "", "*/*", "application/octet-stream", "binary/octet-stream" ->
                    normalized.takeIf { it in videoExtensions || it in imageExtensions }
                "video/*" -> normalized.takeIf { it in videoExtensions }
                "image/*" -> normalized.takeIf { it in imageExtensions }
                else -> null
            }
        }
    }
}

private fun selectedExtension(context: Context, uri: Uri): String {
    val resolver = context.contentResolver
    val type = resolver.getType(uri)
    mediaExtension(type)?.let { return it }
    val name = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
    return requireNotNull(mediaExtension(type, name)) {
        "Не удалось определить формат. Выберите видео MP4, MOV, MKV, WebM, 3GP или фотографию."
    }
}

internal suspend fun copyWithinLimit(
    source: InputStream, sink: OutputStream, limit: Long,
    ensureSpace: (Int) -> Unit = {}, progressed: suspend (Long) -> Unit = {},
): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    var nextUpdate = 4L * 1024 * 1024
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = source.read(buffer)
        if (count < 0) break
        require(count.toLong() <= limit - total) { "Размер файла превышает ${sizeLabel(limit)}." }
        if (total == 0L || total >= nextUpdate - buffer.size) ensureSpace(count)
        sink.write(buffer, 0, count)
        total += count
        if (total >= nextUpdate) {
            nextUpdate = total + 4L * 1024 * 1024
            progressed(total)
        }
    }
    require(total > 0) { "Выбранный файл пуст." }
    return total
}

internal suspend fun copyLocalFile(
    context: Context, uri: Uri, destination: File, limit: Long, progressed: suspend (Long) -> Unit = {},
) {
    val parent = requireNotNull(destination.parentFile)
    check(parent.isDirectory || parent.mkdirs()) { "Не удалось подготовить папку для файла." }
    val resolver = context.contentResolver
    val declared = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { size -> size >= 0L } else null
        }
    }.getOrNull()
    require(declared == null || declared <= limit) { "Размер файла превышает ${sizeLabel(limit)}." }
    fun ensureSpace(size: Long) {
        check(parent.usableSpace - diskReserve >= size) { "На устройстве недостаточно свободного места." }
    }
    ensureSpace(declared ?: 1)
    try {
        val input = resolver.openInputStream(uri) ?: error("Не удалось открыть выбранный файл.")
        input.use { source ->
            destination.outputStream().buffered().use { sink ->
                copyWithinLimit(source, sink, limit, { ensureSpace(it.toLong()) }, progressed)
            }
        }
    } catch (error: Exception) {
        destination.delete()
        throw error
    }
}

@Composable
internal fun MediaField(
    store: Store,
    value: String?,
    update: (String?) -> Unit,
    onBusy: (Boolean) -> Unit,
    allowRecord: Boolean = false,
    committedName: String? = null,
    library: Boolean = false,
) {
    val context = LocalContext.current
    val videoLimit = remember(context) { MediaLimits.video(context) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var copied by remember { mutableLongStateOf(0) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var captureName by rememberSaveable { mutableStateOf<String?>(null) }

    fun replace(name: String?) {
        val obsolete = value?.takeUnless { it == committedName || it == name }
        update(name)
        if (obsolete != null) scope.launch(Dispatchers.IO) { runCatching { draftFile(context, obsolete, library).delete() } }
    }

    fun importMedia(uri: Uri?) {
        if (uri != null) {
            busy = true
            onBusy(true)
            error = null
            copied = 0
            job = scope.launch {
                var destination: File? = null
                var accepted = false
                try {
                    val file = withContext(Dispatchers.IO) {
                        val extension = selectedExtension(context, uri)
                        val target = newMediaFile(context, extension, library)
                        destination = target
                        copyLocalFile(context, uri, target, MediaLimits.forFile(target, videoLimit)) { size ->
                            withContext(Dispatchers.Main.immediate) { copied = size }
                        }
                        target
                    }
                    replace(file.name)
                    accepted = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = when (failure) {
                        is SecurityException, is FileNotFoundException -> "Нет доступа к файлу. Выберите его на устройстве ещё раз."
                        is IOException -> "Не удалось скопировать файл. Проверьте доступ к нему и свободное место на устройстве."
                        else -> errorText(failure)
                    }
                } finally {
                    if (!accepted) destination?.delete()
                    onBusy(false)
                    busy = false
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::importMedia)
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::importMedia)
    val captureContract = remember(videoLimit) {
        object : ActivityResultContracts.CaptureVideo() {
            override fun createIntent(context: Context, input: Uri): Intent =
                super.createIntent(context, input).apply {
                    clipData = ClipData.newRawUri("Видеоотчёт", input)
                    putExtra(MediaStore.EXTRA_SIZE_LIMIT, videoLimit)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
        }
    }
    val recorder = rememberLauncherForActivityResult(captureContract) { success ->
        val name = captureName
        captureName = null
        if (name != null) {
            val recorded = draftFile(context, name, library)
            val length = recorded.length()
            when {
                success && length in 1L..videoLimit -> replace(name)
                else -> {
                    recorded.delete()
                    if (success) error = if (length > videoLimit) "Запись больше ${sizeLabel(videoLimit)}. Снимите более короткое видео."
                        else "Камера не сохранила запись. Повторите попытку."
                }
            }
        }
    }

    Text(if (library) "Фото или видео к инструкции" else "Фото или видео к отчёту (необязательно)",
        style = MaterialTheme.typography.titleMedium)
    Text("Фото до ${sizeLabel(MediaLimits.image)}, видео до ${sizeLabel(videoLimit)}.",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (value != null) {
        val description = if (library) "Фото к инструкции упражнения" else "Фото к отчёту"
        if (store.isOnline && value == committedName) {
            SavedMedia(store, value, description, maxImageHeight = 320.dp)
        } else {
            val file = remember(context, value, library, committedName) {
                runCatching { draftFile(context, value, library) }.getOrNull()?.let {
                    if (!it.isFile && library && value == committedName) draftFile(context, value, false) else it
                }
            }
            if (file == null) ErrorLine("Файл недоступен.") else {
                if (file.isFile) {
                    val label = if (file.extension in videoExtensions) "Видео" else "Фото"
                    Text("$label · ${sizeLabel(file.length())}")
                }
                MediaPreview(file, description, maxImageHeight = 320.dp)
            }
        }
        SecondaryButton("Убрать вложение") { if (!busy) replace(null) }
    }
    fun openGallery() {
        error = null
        runCatching {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        }.onFailure { error = "На устройстве не удалось открыть выбор файлов." }
    }
    val pickLabel = if (value == null) "Выбрать фото или видео" else "Заменить вложение"
    if (library) {
        if (!busy) {
            SecondaryButton(pickLabel, ::openGallery)
            TextButton(onClick = {
                error = null
                runCatching {
                    documents.launch(arrayOf("image/*", "video/*", "application/octet-stream", "binary/octet-stream",
                        "application/mp4", "application/x-matroska"))
                }.onFailure { error = "Не удалось открыть файлы. Выберите фото или видео из галереи." }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Выбрать из файлов") }
        }
    } else {
        MainButton(pickLabel, ::openGallery, enabled = !busy && captureName == null)
    }
    if (allowRecord) {
        OutlinedMediaRecord(enabled = !busy && captureName == null) {
            error = null
            val file = runCatching {
                check(context.filesDir.usableSpace > diskReserve)
                newMediaFile(context, "mp4", library).also {
                    val folder = requireNotNull(it.parentFile)
                    check(folder.isDirectory || folder.mkdirs())
                }
            }.getOrElse {
                error = "Не удалось подготовить место для записи."
                return@OutlinedMediaRecord
            }
            captureName = file.name
            runCatching {
                recorder.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            }.onFailure {
                file.delete()
                captureName = null
                error = "Камера недоступна. Можно выбрать готовую запись."
            }
        }
    }
    if (busy) {
        CircularProgressIndicator(Modifier.size(24.dp))
        Text(if (copied == 0L) "Копирование файла…" else "Скопировано ${sizeLabel(copied)}")
        SecondaryButton("Отменить копирование") { job?.cancel() }
    }
    ErrorLine(error)
}

@Composable
private fun OutlinedMediaRecord(enabled: Boolean, invoke: () -> Unit) {
    androidx.compose.material3.OutlinedButton(invoke, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text("Записать видео")
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun SavedMedia(store: Store, name: String, imageDescription: String, maxImageHeight: Dp = 760.dp) {
    if (store is OnlineStore && name.substringAfterLast('.') in videoExtensions) {
        var playing by rememberSaveable(store, name) { mutableStateOf(false) }
        if (playing) VideoPreview(store to name, online = true) { setMediaSource(store.videoSource(name)) }
        else SecondaryButton("Воспроизвести видео") { playing = true }
        return
    }
    var retry by remember(store, name) { mutableIntStateOf(0) }
    val result by key(store, name) {
        produceState<Result<File>?>(null, retry) {
            value = null
            value = withContext(Dispatchers.IO) { runCatching { store.mediaFile(name) } }
        }
    }
    val file = result?.getOrNull()
    if (file != null) MediaPreview(file, imageDescription, maxImageHeight)
    else if (result != null) {
        ErrorLine(result?.exceptionOrNull()?.let(::errorText) ?: "Файл недоступен.")
        TextButton(onClick = { retry++ }) { Text("Попробовать снова") }
    }
    else CircularProgressIndicator(Modifier.size(24.dp))
}

@Composable
internal fun MediaPreview(file: File, imageDescription: String, maxImageHeight: Dp = 760.dp) {
    if (!file.isFile) {
        ErrorLine("Файл не найден на устройстве.")
    } else if (file.extension in videoExtensions) {
        VideoPreview(file, online = false) { setMediaItem(MediaItem.fromUri(Uri.fromFile(file))) }
    } else {
        val result by key(file) {
            produceState<Result<ImageBitmap>?>(null) {
                value = withContext(Dispatchers.IO) { runCatching { decodeMediaPhoto(file, 1280) } }
            }
        }
        val bitmap = result?.getOrNull()
        when {
            bitmap != null -> Image(bitmap, imageDescription, Modifier.fillMaxWidth().heightIn(max = maxImageHeight),
                contentScale = ContentScale.Fit)
            result == null -> CircularProgressIndicator(Modifier.size(24.dp))
            else -> Text("Не удалось открыть изображение на этом устройстве.")
        }
    }
}

internal fun decodeMediaPhoto(file: File, maxDimension: Int): ImageBitmap {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val longest = maxOf(width, height)
            if (longest > maxDimension) {
                decoder.setTargetSize((width.toLong() * maxDimension / longest).toInt().coerceAtLeast(1),
                    (height.toLong() * maxDimension / longest).toInt().coerceAtLeast(1))
            }
        }.asImageBitmap()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimension) sample *= 2
    return requireNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }))
        .asImageBitmap()
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoPreview(source: Any, online: Boolean, load: ExoPlayer.() -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var error by remember(source) { mutableStateOf<String?>(null) }
    val player = remember(source) {
        ExoPlayer.Builder(context.applicationContext).build().apply {
            playWhenReady = online
            load()
            addListener(object : Player.Listener {
                override fun onPlayerError(failure: PlaybackException) {
                    error = if (online) "Не удалось воспроизвести видео. Проверьте подключение и попробуйте снова."
                        else "Не удалось воспроизвести видео. Проверьте формат записи."
                }
            })
            prepare()
        }
    }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    AndroidView(
        factory = { PlayerView(it).apply { this.player = player; useController = true } },
        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        update = { it.player = player }
    )
    ErrorLine(error)
    if (online && error != null) SecondaryButton("Повторить воспроизведение") {
        error = null
        player.prepare()
        player.play()
    }
}
