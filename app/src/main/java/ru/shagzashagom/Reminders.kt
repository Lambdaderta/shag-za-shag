package ru.shagzashagom

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val Channel = "rehabilitation-reminders"
private const val DefaultHour = 10

private data class Reminder(val enabled: Boolean, val time: LocalTime, val schedule: String)

private fun loadReminder(context: Context, patient: String): Reminder {
    val prefs = context.getSharedPreferences("reminder_settings", Context.MODE_PRIVATE)
    return Reminder(
        prefs.getBoolean("$patient.enabled", false),
        LocalTime.of(prefs.getInt("$patient.hour", DefaultHour), prefs.getInt("$patient.minute", 0)),
        prefs.getString("$patient.schedule", "").orEmpty()
    )
}

private fun saveReminder(context: Context, patient: String, enabled: Boolean, time: LocalTime) {
    val schedule = UUID.randomUUID().toString()
    val prefs = context.getSharedPreferences("reminder_settings", Context.MODE_PRIVATE)
    prefs.edit {
        putBoolean("$patient.enabled", enabled)
        putInt("$patient.hour", time.hour)
        putInt("$patient.minute", time.minute)
        putString("$patient.schedule", schedule)
    }
    WorkManager.getInstance(context).cancelAllWorkByTag(reminderTag(patient))
    if (enabled) trackNextReminder(context, patient, Reminder(true, time, schedule))
}

private fun reminderTag(patient: String) = "reminder:$patient"

internal fun nextReminderAt(now: ZonedDateTime, time: LocalTime): ZonedDateTime {
    val today = now.toLocalDate().atTime(time).atZone(now.zone)
    return if (today > now) today else now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone)
}

private fun trackNextReminder(context: Context, patient: String, config: Reminder) {
    val now = ZonedDateTime.now()
    val next = nextReminderAt(now, config.time)
    val delay = Duration.between(now, next).toMillis().coerceAtLeast(0L)
    val request = OneTimeWorkRequestBuilder<DailyReminderWorker>()
        .setInputData(workDataOf("patient" to patient, "schedule" to config.schedule))
        .setInitialDelay(delay, TimeUnit.MILLISECONDS).addTag(reminderTag(patient)).build()
    val name = "${reminderTag(patient)}:${config.schedule}:${next.toLocalDate()}"
    WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request)
}

class DailyReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { deliver() }

    private fun deliver(): Result {
        val patient = inputData.getString("patient") ?: return Result.failure()
        val config = loadReminder(applicationContext, patient)
        if (!config.enabled || config.schedule != inputData.getString("schedule")) return Result.success()
        trackNextReminder(applicationContext, patient, config)

        val store = runCatching { openStore(applicationContext) }.getOrNull() ?: return Result.retry()
        return try {
            store.use {
                if (it.patientId != patient || it.role !in listOf(Role.PATIENT, Role.REPRESENTATIVE)) return Result.success()
                val today = LocalDate.now()
                val records = it.assessments(patient)
                if (records.none { record -> !record.confirmed }) return Result.success()

                val nextRetest = it.nextRetest(patient)
                val confirmedAt = records.filter { record -> record.confirmed && record.total != null }
                    .maxOfOrNull { record -> record.createdAt } ?: 0
                val pendingNew = records.any { record -> !record.confirmed && record.createdAt > confirmedAt }
                val retestDue = nextRetest != null && today >= nextRetest && !pendingNew
                val tasksDue = it.tasks(patient, today).any { task -> !task.done }
                if ((tasksDue || retestDue) && mayNotify(applicationContext)) showReminder(applicationContext)
                Result.success()
            }
        } catch (_: IllegalStateException) {
            // The session or the representative's access can end while the worker is reading.
            Result.success()
        } catch (_: java.io.IOException) { Result.retry() }
    }
}

private fun mayNotify(context: Context): Boolean {
    return (Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()
}

@android.annotation.SuppressLint("MissingPermission")
private fun showReminder(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(Channel, "Занятия и повторные опросы", NotificationManager.IMPORTANCE_DEFAULT))
    val intent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val notification = NotificationCompat.Builder(context, Channel)
        .setSmallIcon(R.drawable.ic_notice)
        .setContentTitle("Шаг за шагом").setContentText("Откройте приложение, чтобы проверить план на сегодня.")
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setAutoCancel(true).setContentIntent(intent).build()
    manager.notify(1, notification)
}

@Composable
internal fun ReminderSettings(patient: String) {
    val context = LocalContext.current
    val original = remember(patient) { loadReminder(context, patient) }
    var enabled by rememberSaveable(patient) { mutableStateOf(original.enabled) }
    var hour by rememberSaveable(patient) { mutableStateOf(original.time.hour.toString()) }
    var minute by rememberSaveable(patient) { mutableStateOf(original.time.minute.toString().padStart(2, '0')) }
    var error by rememberSaveable(patient) { mutableStateOf<String?>(null) }
    var status by rememberSaveable(patient) { mutableStateOf<String?>(null) }
    var requestedTime by rememberSaveable(patient) { mutableStateOf<String?>(null) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val time = requestedTime?.let { LocalTime.parse(it) } ?: LocalTime.of(DefaultHour, 0)
        requestedTime = null
        if (granted && mayNotify(context)) {
            saveReminder(context, patient, true, time)
            error = null
            status = "Напоминания включены."
        } else error = "Android не разрешил уведомления. Разрешите их в настройках приложения."
    }

    Panel {
        Text("Напоминания", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.fillMaxWidth()) {
            Text("Уведомлять о незавершённых заданиях и наступившем сроке повторного опроса.")
            Switch(enabled, onCheckedChange = { enabled = it; error = null; status = null },
                modifier = Modifier.semantics { contentDescription = "Напоминания Android" })
        }
        if (enabled) {
            Field("Часы (0–23)", hour, { hour = it.take(2) }, keyboard = KeyboardType.Number)
            Field("Минуты (0–59)", minute, { minute = it.take(2) }, keyboard = KeyboardType.Number)
            Text("Android может доставить уведомление позже выбранного времени, если устройство экономит заряд.")
        }
        ErrorLine(error)
        status?.let { Text(it) }
        SecondaryButton("Сохранить напоминания") {
            status = null
            val h = hour.toIntOrNull()
            val m = minute.toIntOrNull()
            if (enabled && (h == null || h !in 0..23 || m == null || m !in 0..59)) {
                error = "Укажите часы от 0 до 23 и минуты от 0 до 59."
            } else {
                val time = if (enabled) LocalTime.of(h!!, m!!) else original.time
                if (enabled && Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestedTime = time.toString()
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else if (enabled && !mayNotify(context)) {
                    error = "Разрешите уведомления в настройках Android."
                } else {
                    saveReminder(context, patient, enabled, time)
                    error = null
                    status = if (enabled) "Напоминания включены." else "Напоминания выключены."
                }
            }
        }
    }
}
