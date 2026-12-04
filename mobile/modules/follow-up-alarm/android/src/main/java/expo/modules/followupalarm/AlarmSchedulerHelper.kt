package expo.modules.followupalarm

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.AlarmManagerCompat
import androidx.core.app.NotificationManagerCompat
import kotlin.math.abs

object AlarmSchedulerHelper {
  private const val TAG = "GharAlarmScheduler"
  private const val SYNC_JOB_ID = 89012

  const val ACTION_FIRE_ALARM = "com.ghar.crm.ACTION_FIRE_ALARM"
  const val ACTION_SNOOZE_ALARM = "com.ghar.crm.ACTION_SNOOZE_ALARM"
  const val ACTION_DISMISS_ALARM = "com.ghar.crm.ACTION_DISMISS_ALARM"
  const val ACTION_CALL_LEAD = "com.ghar.crm.ACTION_CALL_LEAD"

  const val EXTRA_ALARM_ID = "alarm_id"
  const val EXTRA_LEAD_ID = "lead_id"
  const val EXTRA_TASK_ID = "task_id"
  const val EXTRA_LEAD_NAME = "lead_name"
  const val EXTRA_PHONE = "phone"
  const val EXTRA_TITLE = "title"
  const val EXTRA_BODY = "body"
  const val EXTRA_REPEAT_MINUTES = "repeat_minutes"
  const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"
  const val EXTRA_TRIGGER_MS = "trigger_ms"

  fun canScheduleExactAlarms(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
      am?.canScheduleExactAlarms() ?: false
    } else {
      true
    }
  }

  fun canUseFullScreenIntent(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= 34) {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      nm?.canUseFullScreenIntent() ?: true
    } else {
      true
    }
  }

  fun areNotificationsEnabled(context: Context): Boolean {
    return NotificationManagerCompat.from(context).areNotificationsEnabled()
  }

  fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
      pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    } else {
      true
    }
  }

  fun buildFirePendingIntent(context: Context, record: AlarmRecord): PendingIntent {
    val intent = Intent(context, AlarmReceiver::class.java).apply {
      action = ACTION_FIRE_ALARM
      data = Uri.parse("gharalarm://fire/${Uri.encode(record.id)}")
      putExtra(EXTRA_ALARM_ID, record.id)
      putExtra(EXTRA_LEAD_ID, record.leadId ?: "")
      putExtra(EXTRA_TASK_ID, record.taskId ?: "")
      putExtra(EXTRA_LEAD_NAME, record.leadName)
      putExtra(EXTRA_PHONE, record.phone ?: "")
      putExtra(EXTRA_TITLE, record.title)
      putExtra(EXTRA_BODY, record.body)
      putExtra(EXTRA_REPEAT_MINUTES, record.repeatMinutes)
      putExtra(EXTRA_TRIGGER_MS, record.triggerAtMillis)
    }
    val requestCode = abs(record.id.hashCode())
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    return PendingIntent.getBroadcast(context, requestCode, intent, flags)
  }

  private fun buildShowAppPendingIntent(context: Context, record: AlarmRecord): PendingIntent {
    val ringIntent = Intent(context, AlarmRingActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      data = Uri.parse("gharalarm://show/${Uri.encode(record.id)}")
      putExtra(EXTRA_ALARM_ID, record.id)
      putExtra(EXTRA_LEAD_ID, record.leadId ?: "")
      putExtra(EXTRA_TASK_ID, record.taskId ?: "")
      putExtra(EXTRA_LEAD_NAME, record.leadName)
      putExtra(EXTRA_PHONE, record.phone ?: "")
      putExtra(EXTRA_TITLE, record.title)
      putExtra(EXTRA_BODY, record.body)
      putExtra(EXTRA_REPEAT_MINUTES, record.repeatMinutes)
    }
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    return PendingIntent.getActivity(context, abs(record.id.hashCode()) + 10000, ringIntent, flags)
  }

  fun scheduleAlarm(context: Context, record: AlarmRecord): Boolean {
    return try {
      val appCtx = context.applicationContext
      val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager

      val now = System.currentTimeMillis()
      val safeTriggerMs = if (record.triggerAtMillis <= now) now + 1500L else record.triggerAtMillis
      val normalized = record.copy(triggerAtMillis = safeTriggerMs)

      // Persist in device-protected storage so it survives phone reboot & app force-close
      AlarmStorage.saveAlarm(appCtx, normalized)

      val firePI = buildFirePendingIntent(appCtx, normalized)
      // Cancel any stale alarm with the same ID first
      alarmManager.cancel(firePI)

      if (canScheduleExactAlarms(appCtx)) {
        // Use AlarmManager.setAlarmClock — highest priority Android alarm:
        // Exempt from Doze, exempt from OEM background kill, allowed to start FGS and Activity!
        val showPI = buildShowAppPendingIntent(appCtx, normalized)
        val clockInfo = AlarmManager.AlarmClockInfo(safeTriggerMs, showPI)
        alarmManager.setAlarmClock(clockInfo, firePI)
        Log.d(TAG, "Scheduled setAlarmClock id=${normalized.id} at=$safeTriggerMs (in ${(safeTriggerMs - now) / 1000}s)")
      } else {
        AlarmManagerCompat.setAndAllowWhileIdle(
          alarmManager,
          AlarmManager.RTC_WAKEUP,
          safeTriggerMs,
          firePI
        )
        Log.w(TAG, "Scheduled fallback setAndAllowWhileIdle id=${normalized.id} (exact alarm permission denied)")
      }
      true
    } catch (t: Throwable) {
      Log.e(TAG, "Failed to schedule alarm id=${record.id}: ${t.message}", t)
      false
    }
  }

  fun cancelAlarm(context: Context, id: String) {
    if (id.isBlank()) return
    try {
      val appCtx = context.applicationContext
      val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
      val stubRecord = AlarmRecord(
        id = id,
        triggerAtMillis = 0L,
        leadId = null,
        taskId = null,
        leadName = "",
        phone = null,
        title = "",
        body = "",
        repeatMinutes = 0
      )
      val firePI = buildFirePendingIntent(appCtx, stubRecord)
      alarmManager.cancel(firePI)
      firePI.cancel()
      AlarmStorage.removeAlarm(appCtx, id)
      Log.d(TAG, "Cancelled alarm id=$id")
    } catch (t: Throwable) {
      Log.e(TAG, "Cancel alarm error id=$id: ${t.message}")
    }
  }

  fun cancelAllAlarms(context: Context) {
    val appCtx = context.applicationContext
    val all = AlarmStorage.getAllAlarms(appCtx)
    all.forEach { cancelAlarm(appCtx, it.id) }
    AlarmStorage.clearAllAlarms(appCtx)
  }

  fun rescheduleAllSavedAlarms(context: Context) {
    val appCtx = context.applicationContext
    val now = System.currentTimeMillis()
    val all = AlarmStorage.getAllAlarms(appCtx)
    Log.d(TAG, "Rescheduling ${all.size} saved alarms after boot/update")
    for (record in all) {
      if (record.triggerAtMillis > now) {
        scheduleAlarm(appCtx, record)
      } else if (record.repeatMinutes > 0) {
        // Missed while phone was off — ring 5s after boot completes
        scheduleAlarm(appCtx, record.copy(triggerAtMillis = now + 5000L))
      } else if ((now - record.triggerAtMillis) < 24 * 3600_000L) {
        // Missed within last 24h while powered off — ring once after boot
        scheduleAlarm(appCtx, record.copy(triggerAtMillis = now + 5000L))
      } else {
        AlarmStorage.removeAlarm(appCtx, record.id)
      }
    }
  }

  fun ensureBackgroundSyncJob(context: Context) {
    try {
      val appCtx = context.applicationContext
      val jobScheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
      val existing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        jobScheduler.getPendingJob(SYNC_JOB_ID)
      } else {
        jobScheduler.allPendingJobs.firstOrNull { it.id == SYNC_JOB_ID }
      }
      if (existing != null) return

      val component = ComponentName(appCtx, AlarmSyncJobService::class.java)
      val builder = JobInfo.Builder(SYNC_JOB_ID, component)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPersisted(true)
        .setPeriodic(15 * 60 * 1000L) // Android minimum periodic interval: 15 mins

      jobScheduler.schedule(builder.build())
      Log.d(TAG, "Scheduled 15-min AlarmSyncJobService")
    } catch (t: Throwable) {
      Log.w(TAG, "Could not schedule AlarmSyncJobService: ${t.message}")
    }
  }

  fun cancelBackgroundSyncJob(context: Context) {
    try {
      val jobScheduler = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
      jobScheduler?.cancel(SYNC_JOB_ID)
    } catch (_: Throwable) {
    }
  }
}
