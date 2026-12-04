package expo.modules.followupalarm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class FollowUpAlarmModule : Module() {
  private val ctx: Context
    get() = appContext.reactContext ?: throw IllegalStateException("React context unavailable")

  override fun definition() = ModuleDefinition {
    Name("FollowUpAlarm")

    AsyncFunction("setAuthConfig") { apiBaseUrl: String, accessToken: String, userId: String ->
      val appCtx = ctx.applicationContext
      AlarmStorage.saveAuthConfig(appCtx, apiBaseUrl, accessToken, userId)
      AlarmSchedulerHelper.ensureBackgroundSyncJob(appCtx)
      true
    }

    AsyncFunction("clearAuthConfig") {
      val appCtx = ctx.applicationContext
      AlarmStorage.clearAuthConfig(appCtx)
      AlarmSchedulerHelper.cancelBackgroundSyncJob(appCtx)
      AlarmSchedulerHelper.cancelAllAlarms(appCtx)
      true
    }

    AsyncFunction("scheduleAlarm") { params: Map<String, Any?> ->
      val appCtx = ctx.applicationContext
      val id = (params["id"] as? String)?.takeIf { it.isNotBlank() }
        ?: (params["leadId"] as? String)?.takeIf { it.isNotBlank() }
        ?: (params["taskId"] as? String)?.takeIf { it.isNotBlank() }
        ?: "alarm_${System.currentTimeMillis()}"

      val triggerNum = params["triggerAtMillis"] as? Number
      val triggerAtMillis = triggerNum?.toLong() ?: (System.currentTimeMillis() + 5000L)

      val leadId = (params["leadId"] as? String)?.takeIf { it.isNotBlank() }
      val taskId = (params["taskId"] as? String)?.takeIf { it.isNotBlank() }
      val leadName = (params["leadName"] as? String)?.takeIf { it.isNotBlank() } ?: "Prospect"
      val phone = (params["phone"] as? String)?.takeIf { it.isNotBlank() }
      val title = (params["title"] as? String)?.takeIf { it.isNotBlank() } ?: "Follow-Up Reminder"
      val body = (params["body"] as? String)?.takeIf { it.isNotBlank() }
        ?: "Scheduled follow-up with $leadName is due now!"
      val repeatMinutes = (params["repeatMinutes"] as? Number)?.toInt() ?: 0

      val record = AlarmRecord(
        id = id,
        triggerAtMillis = triggerAtMillis,
        leadId = leadId,
        taskId = taskId,
        leadName = leadName,
        phone = phone,
        title = title,
        body = body,
        repeatMinutes = repeatMinutes
      )
      AlarmSchedulerHelper.scheduleAlarm(appCtx, record)
    }

    AsyncFunction("cancelAlarm") { id: String ->
      AlarmSchedulerHelper.cancelAlarm(ctx.applicationContext, id)
      true
    }

    AsyncFunction("cancelAllAlarms") {
      AlarmSchedulerHelper.cancelAllAlarms(ctx.applicationContext)
      true
    }

    AsyncFunction("stopRinging") {
      AlarmForegroundService.stopRinging(ctx.applicationContext)
      try {
        ctx.applicationContext.sendBroadcast(Intent(AlarmRingActivity.ACTION_CLOSE_RING_UI).apply {
          setPackage(ctx.packageName)
        })
      } catch (_: Throwable) {
      }
      true
    }

    AsyncFunction("getScheduledAlarms") {
      val list = AlarmStorage.getAllAlarms(ctx.applicationContext)
      list.map {
        mapOf(
          "id" to it.id,
          "triggerAtMillis" to it.triggerAtMillis,
          "leadId" to it.leadId,
          "taskId" to it.taskId,
          "leadName" to it.leadName,
          "phone" to it.phone,
          "title" to it.title,
          "body" to it.body,
          "repeatMinutes" to it.repeatMinutes
        )
      }
    }

    AsyncFunction("consumePendingSyncActions") {
      AlarmStorage.consumePendingSync(ctx.applicationContext)
    }

    AsyncFunction("getAlarmHealthStatus") {
      val appCtx = ctx.applicationContext
      mapOf(
        "notificationsEnabled" to AlarmSchedulerHelper.areNotificationsEnabled(appCtx),
        "exactAlarmAllowed" to AlarmSchedulerHelper.canScheduleExactAlarms(appCtx),
        "fullScreenIntentAllowed" to AlarmSchedulerHelper.canUseFullScreenIntent(appCtx),
        "batteryOptimizationIgnored" to AlarmSchedulerHelper.isIgnoringBatteryOptimizations(appCtx),
        "isRinging" to AlarmForegroundService.isRinging,
        "scheduledCount" to AlarmStorage.getAllAlarms(appCtx).size,
        "sdkInt" to Build.VERSION.SDK_INT
      )
    }

    AsyncFunction("openExactAlarmSettings") {
      val appCtx = ctx.applicationContext
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
          val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = Uri.parse("package:${appCtx.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
          appCtx.startActivity(intent)
          return@AsyncFunction true
        } catch (_: Throwable) {
        }
      }
      openAppDetails(appCtx)
      true
    }

    AsyncFunction("openFullScreenIntentSettings") {
      val appCtx = ctx.applicationContext
      if (Build.VERSION.SDK_INT >= 34) {
        try {
          val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
            data = Uri.parse("package:${appCtx.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
          appCtx.startActivity(intent)
          return@AsyncFunction true
        } catch (_: Throwable) {
        }
      }
      openAppDetails(appCtx)
      true
    }

    AsyncFunction("requestIgnoreBatteryOptimizations") {
      val appCtx = ctx.applicationContext
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        try {
          val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${appCtx.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
          appCtx.startActivity(intent)
          return@AsyncFunction true
        } catch (_: Throwable) {
        }
      }
      openAppDetails(appCtx)
      true
    }

    AsyncFunction("testAlarmInSeconds") { seconds: Int, leadName: String, phone: String? ->
      val appCtx = ctx.applicationContext
      val safeSecs = seconds.coerceIn(3, 300)
      val triggerMs = System.currentTimeMillis() + safeSecs * 1000L
      val record = AlarmRecord(
        id = "test_alarm_demo",
        triggerAtMillis = triggerMs,
        leadId = null,
        taskId = null,
        leadName = leadName.ifBlank { "Test Client (Demo)" },
        phone = phone?.takeIf { it.isNotBlank() } ?: "9999999999",
        title = "Follow-Up Alarm Test",
        body = "Your background/lock-screen alarm works! Tap Snooze or Dismiss.",
        repeatMinutes = 0
      )
      AlarmSchedulerHelper.scheduleAlarm(appCtx, record)
    }
  }

  private fun openAppDetails(appCtx: Context) {
    try {
      appCtx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${appCtx.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      })
    } catch (_: Throwable) {
    }
  }
}
