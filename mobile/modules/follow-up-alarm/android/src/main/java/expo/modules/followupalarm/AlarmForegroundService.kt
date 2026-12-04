package expo.modules.followupalarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlin.math.abs

class AlarmForegroundService : Service() {
  companion object {
    private const val TAG = "GharAlarmService"
    const val CHANNEL_RINGING = "followup_alarm_ringing_v2"
    const val CHANNEL_MISSED = "followup_alarm_missed_v2"
    const val RINGING_NOTIF_ID = 91001
    private const val AUTO_TIMEOUT_MS = 60_000L

    @Volatile
    var isRinging: Boolean = false
      private set

    @Volatile
    var activeAlarmId: String? = null
      private set

    fun stopRinging(context: Context) {
      try {
        context.applicationContext.stopService(Intent(context.applicationContext, AlarmForegroundService::class.java))
      } catch (_: Throwable) {
      }
      try {
        val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(RINGING_NOTIF_ID)
      } catch (_: Throwable) {
      }
      isRinging = false
      activeAlarmId = null
    }
  }

  private var mediaPlayer: MediaPlayer? = null
  private var fallbackRingtone: Ringtone? = null
  private var vibrator: Vibrator? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private val handler = Handler(Looper.getMainLooper())
  private var timeoutRunnable: Runnable? = null

  private var alarmId: String = ""
  private var leadId: String = ""
  private var taskId: String = ""
  private var leadName: String = "Prospect"
  private var phone: String = ""
  private var titleText: String = "Follow-Up Alarm"
  private var bodyText: String = "Scheduled follow-up is due now!"
  private var repeatMinutes: Int = 0

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent == null) {
      stopSelf()
      return START_NOT_STICKY
    }

    alarmId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID) ?: "default"
    leadId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID) ?: ""
    taskId = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TASK_ID) ?: ""
    leadName = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME)?.takeIf { it.isNotBlank() } ?: "Prospect"
    phone = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_PHONE) ?: ""
    titleText = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Follow-Up Alarm"
    bodyText = intent.getStringExtra(AlarmSchedulerHelper.EXTRA_BODY)?.takeIf { it.isNotBlank() }
      ?: "Follow-up with $leadName is due right now!"
    repeatMinutes = intent.getIntExtra(AlarmSchedulerHelper.EXTRA_REPEAT_MINUTES, 0)

    isRinging = true
    activeAlarmId = alarmId

    createChannels()
    val notification = buildRingingNotification()

    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        startForeground(RINGING_NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
      } else {
        startForeground(RINGING_NOTIF_ID, notification)
      }
    } catch (t: Throwable) {
      Log.e(TAG, "startForeground failed: ${t.message}", t)
      try {
        startForeground(RINGING_NOTIF_ID, notification)
      } catch (_: Throwable) {
      }
    }

    acquireWakeLock()
    startAlarmAudioAndVibration()
    launchRingActivityIfAllowed()
    scheduleTimeout()

    return START_NOT_STICKY
  }

  private fun resolveSmallIcon(): Int {
    val customIcon = resources.getIdentifier("notification_icon", "drawable", packageName)
    return if (customIcon != 0) customIcon else applicationInfo.icon
  }

  private fun createChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

      // Silent high-priority channel for live ringing service (MediaPlayer plays STREAM_ALARM loudly!)
      val ringingChannel = NotificationChannel(
        CHANNEL_RINGING,
        "Active Follow-Up Alarm",
        NotificationManager.IMPORTANCE_HIGH
      ).apply {
        description = "Urgent full-screen follow-up alarm clock"
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        setBypassDnd(true)
        enableLights(true)
        enableVibration(false)
        setSound(null, null)
        setShowBadge(true)
      }
      nm.createNotificationChannel(ringingChannel)

      // Missed/Reminder channel with notification chime
      val missedChannel = NotificationChannel(
        CHANNEL_MISSED,
        "Missed Follow-Up Alerts",
        NotificationManager.IMPORTANCE_HIGH
      ).apply {
        description = "Alerts for missed or upcoming CRM follow-ups"
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        setBypassDnd(true)
        enableLights(true)
        enableVibration(true)
        setShowBadge(true)
      }
      nm.createNotificationChannel(missedChannel)
    }
  }

  private fun buildRingIntent(): Intent {
    return Intent(this, AlarmRingActivity::class.java).apply {
      addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or
          Intent.FLAG_ACTIVITY_CLEAR_TOP or
          Intent.FLAG_ACTIVITY_SINGLE_TOP
      )
      data = Uri.parse("gharalarm://ring/${Uri.encode(alarmId)}")
      putExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID, alarmId)
      putExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID, leadId)
      putExtra(AlarmSchedulerHelper.EXTRA_TASK_ID, taskId)
      putExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME, leadName)
      putExtra(AlarmSchedulerHelper.EXTRA_PHONE, phone)
      putExtra(AlarmSchedulerHelper.EXTRA_TITLE, titleText)
      putExtra(AlarmSchedulerHelper.EXTRA_BODY, bodyText)
      putExtra(AlarmSchedulerHelper.EXTRA_REPEAT_MINUTES, repeatMinutes)
    }
  }

  private fun buildActionPendingIntent(actionName: String, reqOffset: Int): PendingIntent {
    val intent = Intent(this, AlarmReceiver::class.java).apply {
      action = actionName
      data = Uri.parse("gharalarm://$actionName/${Uri.encode(alarmId)}")
      putExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID, alarmId)
      putExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID, leadId)
      putExtra(AlarmSchedulerHelper.EXTRA_TASK_ID, taskId)
      putExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME, leadName)
      putExtra(AlarmSchedulerHelper.EXTRA_PHONE, phone)
      putExtra(AlarmSchedulerHelper.EXTRA_TITLE, titleText)
      putExtra(AlarmSchedulerHelper.EXTRA_BODY, bodyText)
      putExtra(AlarmSchedulerHelper.EXTRA_REPEAT_MINUTES, repeatMinutes)
      putExtra(AlarmSchedulerHelper.EXTRA_SNOOZE_MINUTES, 5)
    }
    val reqCode = abs(alarmId.hashCode()) + reqOffset
    return PendingIntent.getBroadcast(
      this,
      reqCode,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }

  private fun buildRingingNotification(): Notification {
    val ringIntent = buildRingIntent()
    val fullScreenPI = PendingIntent.getActivity(
      this,
      abs(alarmId.hashCode()) + 20000,
      ringIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val snoozePI = buildActionPendingIntent(AlarmSchedulerHelper.ACTION_SNOOZE_ALARM, 30001)
    val dismissPI = buildActionPendingIntent(AlarmSchedulerHelper.ACTION_DISMISS_ALARM, 30002)

    val builder = NotificationCompat.Builder(this, CHANNEL_RINGING)
      .setSmallIcon(resolveSmallIcon())
      .setContentTitle("🚨 FOLLOW-UP ALARM: $leadName")
      .setContentText(bodyText)
      .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
      .setCategory(NotificationCompat.CATEGORY_ALARM)
      .setPriority(NotificationCompat.PRIORITY_MAX)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setOngoing(true)
      .setAutoCancel(false)
      .setSilent(true)
      .setContentIntent(fullScreenPI)
      .setFullScreenIntent(fullScreenPI, true)
      .setDeleteIntent(dismissPI)
      .addAction(0, "⏰ Snooze 5m", snoozePI)

    if (phone.isNotBlank()) {
      val callPI = buildActionPendingIntent(AlarmSchedulerHelper.ACTION_CALL_LEAD, 30003)
      builder.addAction(0, "📞 Call", callPI)
    }
    builder.addAction(0, "✕ Stop", dismissPI)

    return builder.build()
  }

  private fun launchRingActivityIfAllowed() {
    try {
      startActivity(buildRingIntent())
    } catch (t: Throwable) {
      Log.d(TAG, "Direct startActivity suppressed (relying on fullScreenIntent): ${t.message}")
    }
  }

  private fun acquireWakeLock() {
    try {
      val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
      wakeLock = pm.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "GharCRM:FollowUpAlarmWakeLock"
      ).apply {
        setReferenceCounted(false)
        acquire(90_000L)
      }
    } catch (t: Throwable) {
      Log.w(TAG, "WakeLock failed: ${t.message}")
    }
  }

  private fun startAlarmAudioAndVibration() {
    val alarmUri: Uri? =
      RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    if (alarmUri != null) {
      try {
        val attrs = AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ALARM)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build()

        mediaPlayer = MediaPlayer().apply {
          setDataSource(applicationContext, alarmUri)
          setAudioAttributes(attrs)
          isLooping = true
          prepare()
          start()
        }
      } catch (t: Throwable) {
        Log.w(TAG, "MediaPlayer alarm failed, trying Ringtone fallback: ${t.message}")
        try {
          fallbackRingtone = RingtoneManager.getRingtone(applicationContext, alarmUri)?.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
              isLooping = true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
              audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            }
            play()
          }
        } catch (_: Throwable) {
        }
      }
    }

    try {
      vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
      } else {
        @Suppress("DEPRECATION")
        getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
      }

      val pattern = longArrayOf(0L, 800L, 400L, 800L, 400L)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val effect = VibrationEffect.createWaveform(pattern, 0)
        val audioAttrs = AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ALARM)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build()
        @Suppress("DEPRECATION")
        vibrator?.vibrate(effect, audioAttrs)
      } else {
        @Suppress("DEPRECATION")
        vibrator?.vibrate(pattern, 0)
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Vibration failed: ${t.message}")
    }
  }

  private fun scheduleTimeout() {
    timeoutRunnable?.let { handler.removeCallbacks(it) }
    val r = Runnable {
      handleMissedTimeout()
    }
    timeoutRunnable = r
    handler.postDelayed(r, AUTO_TIMEOUT_MS)
  }

  private fun handleMissedTimeout() {
    Log.d(TAG, "Alarm timed out after 60s without manual action id=$alarmId repeat=$repeatMinutes")

    // If continuous 5-min repeat is ON, auto-rearm AlarmManager natively for +repeatMinutes!
    val effectiveRepeat = if (repeatMinutes > 0) repeatMinutes else 0
    if (effectiveRepeat > 0) {
      val nextMs = System.currentTimeMillis() + effectiveRepeat * 60_000L
      val nextRecord = AlarmRecord(
        id = alarmId,
        triggerAtMillis = nextMs,
        leadId = leadId.takeIf { it.isNotBlank() },
        taskId = taskId.takeIf { it.isNotBlank() },
        leadName = leadName,
        phone = phone.takeIf { it.isNotBlank() },
        title = titleText,
        body = bodyText,
        repeatMinutes = effectiveRepeat
      )
      AlarmSchedulerHelper.scheduleAlarm(applicationContext, nextRecord)
    } else {
      AlarmStorage.removeAlarm(applicationContext, alarmId)
    }

    postMissedNotification(effectiveRepeat)
    stopSelf()
  }

  private fun postMissedNotification(autoSnoozeMins: Int) {
    try {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      }
      val contentPI = if (launchIntent != null) {
        PendingIntent.getActivity(
          this,
          abs(alarmId.hashCode()) + 40000,
          launchIntent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
      } else null

      val snoozePI = buildActionPendingIntent(AlarmSchedulerHelper.ACTION_SNOOZE_ALARM, 40001)
      val subtitle = if (autoSnoozeMins > 0) {
        "Missed follow-up with $leadName! Repeating again in $autoSnoozeMins min."
      } else {
        "Missed follow-up alarm for $leadName. Tap to view or snooze."
      }

      val builder = NotificationCompat.Builder(this, CHANNEL_MISSED)
        .setSmallIcon(resolveSmallIcon())
        .setContentTitle("⏰ Missed Follow-Up: $leadName")
        .setContentText(subtitle)
        .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setAutoCancel(true)
        .addAction(0, "⏰ Snooze 5m", snoozePI)

      if (contentPI != null) builder.setContentIntent(contentPI)
      if (phone.isNotBlank()) {
        builder.addAction(0, "📞 Call", buildActionPendingIntent(AlarmSchedulerHelper.ACTION_CALL_LEAD, 40002))
      }

      nm.notify(abs(alarmId.hashCode()) + 50000, builder.build())
    } catch (_: Throwable) {
    }
  }

  override fun onDestroy() {
    isRinging = false
    activeAlarmId = null

    timeoutRunnable?.let { handler.removeCallbacks(it) }
    timeoutRunnable = null

    try {
      mediaPlayer?.let {
        if (it.isPlaying) it.stop()
        it.release()
      }
    } catch (_: Throwable) {
    }
    mediaPlayer = null

    try {
      fallbackRingtone?.stop()
    } catch (_: Throwable) {
    }
    fallbackRingtone = null

    try {
      vibrator?.cancel()
    } catch (_: Throwable) {
    }
    vibrator = null

    try {
      if (wakeLock?.isHeld == true) wakeLock?.release()
    } catch (_: Throwable) {
    }
    wakeLock = null

    super.onDestroy()
  }
}
