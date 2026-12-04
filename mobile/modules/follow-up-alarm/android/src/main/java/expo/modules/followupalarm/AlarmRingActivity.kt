package expo.modules.followupalarm

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AlarmRingActivity : Activity() {
  companion object {
    const val ACTION_CLOSE_RING_UI = "com.ghar.crm.ACTION_CLOSE_RING_UI"
  }

  private var alarmId: String = ""
  private var leadId: String = ""
  private var taskId: String = ""
  private var leadName: String = "Prospect"
  private var phone: String = ""
  private var titleText: String = "Follow-Up Alarm"
  private var bodyText: String = "Scheduled follow-up is due now!"
  private var repeatMinutes: Int = 0

  private lateinit var clockTextView: TextView
  private val clockHandler = Handler(Looper.getMainLooper())
  private val clockRunnable = object : Runnable {
    override fun run() {
      clockTextView.text = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
      clockHandler.postDelayed(this, 1000L)
    }
  }

  private val closeReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      finish()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applyLockScreenFlags()
    parseIntent(intent)
    setContentView(buildAlarmView())

    val filter = IntentFilter(ACTION_CLOSE_RING_UI)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(closeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
    } else {
      @Suppress("UnspecifiedRegisterReceiverFlag")
      registerReceiver(closeReceiver, filter)
    }

    clockHandler.post(clockRunnable)
  }

  override fun onNewIntent(newIntent: Intent?) {
    super.onNewIntent(newIntent)
    if (newIntent != null) {
      setIntent(newIntent)
      parseIntent(newIntent)
      setContentView(buildAlarmView())
    }
  }

  private fun parseIntent(i: Intent?) {
    alarmId = i?.getStringExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID) ?: "default"
    leadId = i?.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID) ?: ""
    taskId = i?.getStringExtra(AlarmSchedulerHelper.EXTRA_TASK_ID) ?: ""
    leadName = i?.getStringExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME)?.takeIf { it.isNotBlank() } ?: "Prospect"
    phone = i?.getStringExtra(AlarmSchedulerHelper.EXTRA_PHONE) ?: ""
    titleText = i?.getStringExtra(AlarmSchedulerHelper.EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Follow-Up Alarm"
    bodyText = i?.getStringExtra(AlarmSchedulerHelper.EXTRA_BODY)?.takeIf { it.isNotBlank() }
      ?: "Time to follow up with $leadName!"
    repeatMinutes = i?.getIntExtra(AlarmSchedulerHelper.EXTRA_REPEAT_MINUTES, 0) ?: 0
  }

  private fun applyLockScreenFlags() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
          WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
      )
    }
    window.addFlags(
      WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
        WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
    )
  }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

  private fun roundedBg(colorHex: String, radiusDp: Int = 14, strokeHex: String? = null): GradientDrawable {
    return GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(radiusDp).toFloat()
      setColor(Color.parseColor(colorHex))
      if (strokeHex != null) {
        setStroke(dp(1), Color.parseColor(strokeHex))
      }
    }
  }

  private fun buildAlarmView(): View {
    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setBackgroundColor(Color.parseColor("#0A0D14"))
      setPadding(dp(24), dp(52), dp(24), dp(36))
    }

    val badge = TextView(this).apply {
      text = "🚨  G.H.A.R CRM FOLLOW-UP ALARM"
      setTextColor(Color.parseColor("#E8A020"))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      setTypeface(null, Typeface.BOLD)
      letterSpacing = 0.08f
      background = roundedBg("#261C0A", 20, "#E8A020")
      setPadding(dp(16), dp(8), dp(16), dp(8))
    }
    root.addView(badge)

    clockTextView = TextView(this).apply {
      text = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
      setTypeface(null, Typeface.BOLD)
      gravity = Gravity.CENTER
      setPadding(0, dp(24), 0, dp(8))
    }
    root.addView(clockTextView)

    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      background = roundedBg("#141926", 20, "#2A3244")
      setPadding(dp(22), dp(24), dp(22), dp(24))
      val lp = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
      )
      lp.topMargin = dp(20)
      lp.bottomMargin = dp(28)
      layoutParams = lp
    }

    val prospectLabel = TextView(this).apply {
      text = "CLIENT FOLLOW-UP DUE"
      setTextColor(Color.parseColor("#9CA3AF"))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      setTypeface(null, Typeface.BOLD)
      letterSpacing = 0.1f
      gravity = Gravity.CENTER
    }
    card.addView(prospectLabel)

    val nameView = TextView(this).apply {
      text = leadName
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
      setTypeface(null, Typeface.BOLD)
      gravity = Gravity.CENTER
      setPadding(0, dp(8), 0, dp(8))
    }
    card.addView(nameView)

    val descView = TextView(this).apply {
      text = bodyText
      setTextColor(Color.parseColor("#D1D5DB"))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      gravity = Gravity.CENTER
      setPadding(0, dp(4), 0, if (phone.isNotBlank()) dp(10) else 0)
    }
    card.addView(descView)

    if (phone.isNotBlank()) {
      val phoneView = TextView(this).apply {
        text = "📞  $phone"
        setTextColor(Color.parseColor("#34D399"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
      }
      card.addView(phoneView)
    }

    root.addView(card)

    val spacer = View(this).apply {
      layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
    }
    root.addView(spacer)

    // Snooze 5 Min button (Gold)
    val snoozeBtn = Button(this).apply {
      text = "⏰   SNOOZE 5 MINUTES"
      setTextColor(Color.parseColor("#0A0D14"))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
      setTypeface(null, Typeface.BOLD)
      isAllCaps = false
      background = roundedBg("#E8A020", 14)
      val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56))
      lp.bottomMargin = dp(12)
      layoutParams = lp
      setOnClickListener { triggerSnooze(5) }
    }
    root.addView(snoozeBtn)

    // Call Client button (Emerald Green, if phone present)
    if (phone.isNotBlank()) {
      val callBtn = Button(this).apply {
        text = "📞   CALL CLIENT NOW"
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTypeface(null, Typeface.BOLD)
        isAllCaps = false
        background = roundedBg("#10B981", 14)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56))
        lp.bottomMargin = dp(12)
        layoutParams = lp
        setOnClickListener { triggerCallClient() }
      }
      root.addView(callBtn)
    }

    // Open CRM App button
    val openAppBtn = Button(this).apply {
      text = "OPEN IN G.H.A.R CRM"
      setTextColor(Color.parseColor("#E8A020"))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      setTypeface(null, Typeface.BOLD)
      isAllCaps = false
      background = roundedBg("#1A202C", 14, "#E8A020")
      val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50))
      lp.bottomMargin = dp(12)
      layoutParams = lp
      setOnClickListener { openCrmAndStop() }
    }
    root.addView(openAppBtn)

    // Dismiss / Stop Alarm button
    val dismissBtn = Button(this).apply {
      text = "✕   STOP & DISMISS ALARM"
      setTextColor(Color.parseColor("#F87171"))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      setTypeface(null, Typeface.BOLD)
      isAllCaps = false
      background = roundedBg("#1F1418", 14, "#7F1D1D")
      val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50))
      layoutParams = lp
      setOnClickListener { triggerDismiss() }
    }
    root.addView(dismissBtn)

    return root
  }

  private fun sendActionBroadcast(action: String, extraMinutes: Int = 5) {
    val intent = Intent(this, AlarmReceiver::class.java).apply {
      this.action = action
      data = Uri.parse("gharalarm://ui/${Uri.encode(action)}/${Uri.encode(alarmId)}")
      putExtra(AlarmSchedulerHelper.EXTRA_ALARM_ID, alarmId)
      putExtra(AlarmSchedulerHelper.EXTRA_LEAD_ID, leadId)
      putExtra(AlarmSchedulerHelper.EXTRA_TASK_ID, taskId)
      putExtra(AlarmSchedulerHelper.EXTRA_LEAD_NAME, leadName)
      putExtra(AlarmSchedulerHelper.EXTRA_PHONE, phone)
      putExtra(AlarmSchedulerHelper.EXTRA_TITLE, titleText)
      putExtra(AlarmSchedulerHelper.EXTRA_BODY, bodyText)
      putExtra(AlarmSchedulerHelper.EXTRA_REPEAT_MINUTES, repeatMinutes)
      putExtra(AlarmSchedulerHelper.EXTRA_SNOOZE_MINUTES, extraMinutes)
    }
    sendBroadcast(intent)
  }

  private fun triggerSnooze(minutes: Int) {
    sendActionBroadcast(AlarmSchedulerHelper.ACTION_SNOOZE_ALARM, minutes)
    finish()
  }

  private fun triggerDismiss() {
    sendActionBroadcast(AlarmSchedulerHelper.ACTION_DISMISS_ALARM)
    finish()
  }

  private fun dismissKeyguardAndRun(action: () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
      if (km != null && km.isKeyguardLocked) {
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
          override fun onDismissSucceeded() {
            action()
          }

          override fun onDismissCancelled() {
            action()
          }

          override fun onDismissError() {
            action()
          }
        })
        return
      }
    }
    action()
  }

  private fun triggerCallClient() {
    AlarmForegroundService.stopRinging(this)
    AlarmStorage.removeAlarm(this, alarmId)
    AlarmStorage.enqueuePendingSync(this, "dismiss", leadId, taskId, 0L)

    dismissKeyguardAndRun {
      val digits = phone.replace(Regex("[^0-9]"), "")
      val dialTarget = if (digits.length >= 10) "+91${digits.takeLast(10)}" else phone
      try {
        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialTarget")).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
      } catch (_: Throwable) {
      }
      finish()
    }
  }

  private fun openCrmAndStop() {
    AlarmForegroundService.stopRinging(this)
    dismissKeyguardAndRun {
      try {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
          putExtra("alarm_lead_id", leadId)
          putExtra("alarm_task_id", taskId)
        }
        if (launchIntent != null) startActivity(launchIntent)
      } catch (_: Throwable) {
      }
      finish()
    }
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    // Prevent accidental hardware back press from killing an active alarm without snoozing/stopping
  }

  override fun onDestroy() {
    clockHandler.removeCallbacks(clockRunnable)
    try {
      unregisterReceiver(closeReceiver)
    } catch (_: Throwable) {
    }
    super.onDestroy()
  }
}
