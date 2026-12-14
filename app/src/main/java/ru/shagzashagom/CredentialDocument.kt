package ru.shagzashagom

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
internal fun CredentialField(document: String?, onDocument: (String?) -> Unit, onBusy: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            onBusy(true)
            error = null
            scope.launch {
                var target: File? = null
                var accepted = false
                try {
                    val file = withContext(Dispatchers.IO) {
                        val extension = when (context.contentResolver.getType(uri)) {
                            "application/pdf" -> "pdf"
                            "image/jpeg" -> "jpg"
                            "image/png" -> "png"
                            "image/webp" -> "webp"
                            else -> error("Поддерживаются PDF, JPEG, PNG и WebP.")
                        }
                        val destination = File(File(context.filesDir, "credential_docs"), "${UUID.randomUUID()}.$extension")
                        target = destination
                        copyLocalFile(context, uri, destination, MediaLimits.document)
                        destination
                    }
                    document?.let { File(File(context.filesDir, "credential_docs"), it).delete() }
                    onDocument(file.name)
                    accepted = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = errorText(failure)
                } finally {
                    if (!accepted) target?.delete()
                    busy = false
                    onBusy(false)
                }
            }
        }
    }
    if (document != null) Text("Подтверждающий документ приложен.")
    MainButton(if (document == null) "Приложить диплом или документ" else "Заменить документ", {
        runCatching { launcher.launch(arrayOf("application/pdf", "image/jpeg", "image/png", "image/webp")) }
            .onFailure { error = "Не удалось открыть выбор документов." }
    }, enabled = !busy)
    Text("PDF, JPEG, PNG или WebP до ${sizeLabel(MediaLimits.document)}.")
    if (busy) CircularProgressIndicator(Modifier.size(24.dp))
    ErrorLine(error)
}

private data class PdfPage(val bitmap: ImageBitmap, val count: Int)

@Composable
internal fun CredentialPreview(file: File) {
    if (file.extension != "pdf") {
        MediaPreview(file, imageDescription = "Документ специалиста")
        return
    }
    var index by rememberSaveable(file.name) { mutableIntStateOf(0) }
    val rendered by produceState<Result<PdfPage>?>(null, file, index) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        renderer.openPage(index).use { page ->
                            val scale = 1600f / maxOf(page.width, page.height)
                            val bitmap = Bitmap.createBitmap(
                                (page.width * scale).toInt().coerceAtLeast(1),
                                (page.height * scale).toInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888
                            )
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            PdfPage(bitmap.asImageBitmap(), renderer.pageCount)
                        }
                    }
                }
            }
        }
    }
    val page = rendered?.getOrNull()
    when {
        page != null -> {
            Text("Страница ${index + 1} из ${page.count}")
            Image(page.bitmap, "Страница ${index + 1} документа", Modifier.fillMaxWidth().heightIn(max = 760.dp))
            if (index > 0) SecondaryButton("Предыдущая страница") { index-- }
            if (index + 1 < page.count) SecondaryButton("Следующая страница") { index++ }
        }
        rendered?.isFailure == true -> ErrorLine("Не удалось открыть PDF. Проверьте, что файл читается и не защищён паролем.")
        else -> CircularProgressIndicator(Modifier.size(24.dp))
    }
}
