package expo.modules.followupalarm

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs

class AlarmReceiver : BroadcastReceiver() {
  companion object {
    private const val TAG = "GharAlarmReceiver"
  }

  override fun onReceive(context: Context, intent: Intent?) {
    if (intent == null) return
    val appCtx = context.applicationContext
    val action = intent.action ?: return

    Log.d(TAG, "onReceive action=$action")

    when (action) {
      Intent.ACTION_BOOT_COMPLETED,
      Intent.ACTION_LOCKED_BOOT_COMPLETED,
      Intent.ACTION_MY_PACKAGE_REPLACED,
      "android.intent.action.QUICKBOOT_POWERON",
      "com.htc.intent.action.QUICKBOOT_POWERON" -> {
        AlarmSchedulerHelper.rescheduleAllSavedAlarms(appCtx)
        AlarmSchedulerHelper.ensureBackgroundSyncJob(appCtx)
        return
      }

      AlarmSchedulerHelper.ACTION_FIRE_ALARM -> {
        val alarmId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID) ?: return
        val stored = AlarmStorage.getAlarm(appCtx, alarmId)
        val triggerMs = intent.getLongExtra(AlarmSchedulerHelper.EXTRA_TRIGGER_MS, stored?.triggerAtMillis ?: 0L)
        AlarmStorage.markOccurrenceHandled(appCtx, "${alarmId}_${triggerMs}")

        val serviceIntent = Intent(appCtx, AlarmForegroundService::class.java).apply {
          putExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID, alarmId)
          putExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID, intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID) ?: stored?.leadId ?: "")
          putExtra(AlarmSchedulerHelper.EXTRA_TASK_ID, intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TASK_ID) ?: stored?.taskId ?: "")
          putExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME, intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME) ?: stored?.leadName ?: "Prospect")
          putExtra(AlarmSchedulerHelper.EXTRA_PHONE, intent.getStringExtra(AlarmSchedulerHelper.EXTRA_PHONE) ?: stored?.phone ?: "")
          putExtra(AlarmSchedulerHelper.EXTRA_TITLE, intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TITLE) ?: stored?.title ?: "Follow-Up Alarm")
          putExtra(AlarmSchedulerHelper.EXTRA_BODY, intent.getStringExtra(AlarmSchedulerHelper.EXTRA_BODY) ?: stored?.body ?: "")
          putExtra(AlarmSchedulerHelper.EXTRA_REPEAT_MINUTES, intent.getIntExtra(AlarmSchedulerHelper.EXTRA_REPEAT_MINUTES, stored?.repeatMinutes ?: 0))
        }
        try {
          ContextCompat.startForegroundService(appCtx, serviceIntent)
        } catch (t: Throwable) {
          Log.e(TAG, "Failed to start AlarmForegroundService: ${t.message}", t)
        }
        return
      }

      AlarmSchedulerHelper.ACTION_SNOOZE_ALARM -> {
        val alarmId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID) ?: "default"
        val leadId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID)?.takeIf { it.isNotBlank() }
        val taskId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TASK_ID)?.takeIf { it.isNotBlank() }
        val leadName = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME) ?: "Prospect"
        val phone = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_PHONE)?.takeIf { it.isNotBlank() }
        val title = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TITLE) ?: "Follow-Up Alarm"
        val mins = intent.getIntExtra(AlarmSchedulerHelper.EXTRA_SNOOZE_MINUTES, 5).coerceAtLeast(1)

        AlarmForegroundService.stopRinging(appCtx)
        cancelMissedNotification(appCtx, alarmId)
        closeRingActivity(appCtx)

        val nextTriggerMs = System.currentTimeMillis() + mins * 60_000L
        val snoozedRecord = AlarmRecord(
          id = alarmId,
          triggerAtMillis = nextTriggerMs,
          leadId = leadId,
          taskId = taskId,
          leadName = leadName,
          phone = phone,
          title = title,
          body = "Snoozed follow-up with $leadName is due now!",
          repeatMinutes = mins
        )
        AlarmSchedulerHelper.scheduleAlarm(appCtx, snoozedRecord)
        AlarmStorage.enqueuePendingSync(appCtx, "snooze", leadId, taskId, nextTriggerMs)

        // Sync snooze directly to backend even when app is killed
        val pendingResult = goAsync()
        thread {
          try {
            syncSnoozeToBackend(appCtx, leadId, taskId, mins)
          } finally {
            pendingResult.finish()
          }
        }
        return
      }

      AlarmSchedulerHelper.ACTION_DISMISS_ALARM -> {
        val alarmId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID) ?: "default"
        val leadId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID)?.takeIf { it.isNotBlank() }
        val taskId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TASK_ID)?.takeIf { it.isNotBlank() }

        AlarmForegroundService.stopRinging(appCtx)
        AlarmSchedulerHelper.cancelAlarm(appCtx, alarmId)
        cancelMissedNotification(appCtx, alarmId)
        closeRingActivity(appCtx)
        AlarmStorage.enqueuePendingSync(appCtx, "dismiss", leadId, taskId, 0L)
        return
      }

      AlarmSchedulerHelper.ACTION_CALL_LEAD -> {
        val alarmId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID) ?: "default"
        val leadId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID)?.takeIf { it.isNotBlank() }
        val taskId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TASK_ID)?.takeIf { it.isNotBlank() }
        val phone = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_PHONE) ?: ""

        AlarmForegroundService.stopRinging(appCtx)
        AlarmSchedulerHelper.cancelAlarm(appCtx, alarmId)
        cancelMissedNotification(appCtx, alarmId)
        closeRingActivity(appCtx)
        AlarmStorage.enqueuePendingSync(appCtx, "dismiss", leadId, taskId, 0L)

        if (phone.isNotBlank()) {
          val digits = phone.replace(Regex("[^0-9]"), "")
          val dialTarget = if (digits.length >= 10) "+91${digits.takeLast(10)}" else phone
          try {
            appCtx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialTarget")).apply {
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
          } catch (_: Throwable) {
          }
        }
        return
      }
    }
  }

  private fun cancelMissedNotification(context: Context, alarmId: String) {
    try {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      nm?.cancel(abs(alarmId.hashCode()) + 50000)
    } catch (_: Throwable) {
    }
  }

  private fun closeRingActivity(context: Context) {
    try {
      context.sendBroadcast(Intent(AlarmRingActivity.ACTION_CLOSE_RING_UI).apply {
        setPackage(context.packageName)
      })
    } catch (_: Throwable) {
    }
  }

  private fun syncSnoozeToBackend(context: Context, leadId: String?, taskId: String?, minutes: Int) {
    val auth = AlarmStorage.getAuthConfig(context) ?: return
    val endpoint = when {
      !leadId.isNullOrBlank() -> "${auth.apiBaseUrl}/leads/$leadId/snooze"
      !taskId.isNullOrBlank() -> "${auth.apiBaseUrl}/tasks/$taskId/snooze"
      else -> return
    }

    var conn: HttpURLConnection? = null
    try {
      val url = URL(endpoint)
      conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 8000
        readTimeout = 8000
        doOutput = true
        setRequestProperty("Authorization", "Bearer ${auth.accessToken}")
        setRequestProperty("Content-Type", "application/json")
      }
      val payload = JSONObject().apply { put("minutes", minutes) }.toString()
      OutputStreamWriter(conn.outputStream).use { it.write(payload) }
      val code = conn.responseCode
      Log.d(TAG, "Backend snooze sync HTTP $code -> $endpoint")
    } catch (t: Throwable) {
      Log.w(TAG, "Backend snooze sync failed (will retry when app opens): ${t.message}")
    } finally {
      conn?.disconnect()
    }
  }
}
