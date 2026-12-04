package expo.modules.followupalarm

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

class AlarmSyncJobService : JobService() {
  companion object {
    private const val TAG = "GharAlarmSyncJob"

    fun safeStr(obj: JSONObject?, key: String): String {
      if (obj == null || obj.isNull(key)) return ""
      val v = obj.optString(key, "")
      return if (v == "null") "" else v
    }

    fun parseIsoToMillis(iso: String?): Long? {
      if (iso.isNullOrBlank()) return null
      return try {
        var clean = iso.trim()
        // Convert trailing 'Z' to +0000 and strip colons in timezone offset like +05:30 -> +0530
        if (clean.endsWith("Z")) {
          clean = clean.dropLast(1) + "+0000"
        } else {
          clean = clean.replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
        }
        // Remove fractional seconds (Supabase returns 6 microsecond digits which SimpleDateFormat misparses)
        clean = clean.replace(Regex("\\.\\d+"), "")

        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).apply {
          timeZone = TimeZone.getTimeZone("UTC")
        }
        fmt.parse(clean)?.time
      } catch (_: Throwable) {
        null
      }
    }
  }

  override fun onStartJob(params: JobParameters?): Boolean {
    thread {
      try {
        syncFromServer()
      } catch (t: Throwable) {
        Log.w(TAG, "Sync job failed: ${t.message}")
      } finally {
        jobFinished(params, false)
      }
    }
    return true
  }

  override fun onStopJob(params: JobParameters?): Boolean = true

  private fun httpGetJson(urlString: String, token: String): String? {
    var conn: HttpURLConnection? = null
    return try {
      val url = URL(urlString)
      conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 8000
        readTimeout = 8000
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Accept", "application/json")
      }
      if (conn.responseCode in 200..299) {
        BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
      } else {
        null
      }
    } catch (_: Throwable) {
      null
    } finally {
      conn?.disconnect()
    }
  }

  private fun syncFromServer() {
    val auth = AlarmStorage.getAuthConfig(applicationContext) ?: return
    val now = System.currentTimeMillis()

    // 1. Sync upcoming lead follow-ups created from Web or other team members
    val leadsRaw = httpGetJson("${auth.apiBaseUrl}/leads?limit=50", auth.accessToken)
    if (leadsRaw != null) {
      try {
        val root = JSONObject(leadsRaw)
        val leadsArr = root.optJSONArray("leads") ?: root.optJSONArray("data") ?: JSONArray()
        for (i in 0 until leadsArr.length()) {
          val lead = leadsArr.optJSONObject(i) ?: continue
          val stage = safeStr(lead, "stage")
          if (stage == "Lost / Dropped" || stage == "Sold / Closed Won") continue
          val leadId = safeStr(lead, "id").takeIf { it.isNotBlank() } ?: continue
          val nextFollowUp = safeStr(lead, "next_followup_at")
          val dueMs = parseIsoToMillis(nextFollowUp) ?: continue
          val leadName = safeStr(lead, "name").ifBlank { "Client" }
          val phone = safeStr(lead, "phone")

          // Schedule any upcoming reminder or any missed reminder from the last 15 minutes
          val occKey = "${leadId}_${dueMs}"
          if (dueMs > now) {
            val existing = AlarmStorage.getAlarm(applicationContext, leadId)
            if (existing == null || kotlin.math.abs(existing.triggerAtMillis - dueMs) > 30_000L) {
              AlarmSchedulerHelper.scheduleAlarm(
                applicationContext,
                AlarmRecord(
                  id = leadId,
                  triggerAtMillis = dueMs,
                  leadId = leadId,
                  taskId = null,
                  leadName = leadName,
                  phone = phone.takeIf { it.isNotBlank() },
                  title = leadName,
                  body = "Scheduled follow-up with $leadName is due now!",
                  repeatMinutes = 0
                )
              )
            }
          } else if ((now - dueMs) <= 15 * 60_000L && !AlarmStorage.isOccurrenceHandled(applicationContext, occKey)) {
            AlarmStorage.markOccurrenceHandled(applicationContext, occKey)
            AlarmSchedulerHelper.scheduleAlarm(
              applicationContext,
              AlarmRecord(
                id = leadId,
                triggerAtMillis = now + 2000L,
                leadId = leadId,
                taskId = null,
                leadName = leadName,
                phone = phone.takeIf { it.isNotBlank() },
                title = leadName,
                body = "Follow-up with $leadName is overdue! Tap to call or snooze.",
                repeatMinutes = 5
              )
            )
          }
        }
      } catch (e: Throwable) {
        Log.w(TAG, "Error parsing leads sync: ${e.message}")
      }
    }

    // 2. Sync upcoming tasks
    val tasksRaw = httpGetJson("${auth.apiBaseUrl}/tasks", auth.accessToken)
    if (tasksRaw != null) {
      try {
        val root = JSONObject(tasksRaw)
        val tasksArr = root.optJSONArray("tasks") ?: JSONArray()
        for (i in 0 until tasksArr.length()) {
          val task = tasksArr.optJSONObject(i) ?: continue
          val status = safeStr(task, "status")
          if (status == "completed" || task.optBoolean("completed", false)) continue
          val taskId = safeStr(task, "id").takeIf { it.isNotBlank() } ?: continue
          val dueMs = parseIsoToMillis(safeStr(task, "due_date")) ?: continue
          val title = safeStr(task, "title").ifBlank { "Follow-up Task" }
          val desc = safeStr(task, "description")
          val repeatMins = if (desc.contains("[SNOOZE_REPEAT_5M]") || desc.contains("[SNOOZE_5M]")) 5 else 0
          val leadObj = task.optJSONObject("lead")
          val leadId = safeStr(leadObj, "id").ifBlank { safeStr(task, "lead_id") }
          val leadName = safeStr(leadObj, "name").ifBlank { title }
          val phone = safeStr(leadObj, "phone")

          val occKey = "${taskId}_${dueMs}"
          if (dueMs > now) {
            val existing = AlarmStorage.getAlarm(applicationContext, taskId)
            if (existing == null || kotlin.math.abs(existing.triggerAtMillis - dueMs) > 30_000L) {
              AlarmSchedulerHelper.scheduleAlarm(
                applicationContext,
                AlarmRecord(
                  id = taskId,
                  triggerAtMillis = dueMs,
                  leadId = leadId.takeIf { it.isNotBlank() },
                  taskId = taskId,
                  leadName = leadName,
                  phone = phone?.takeIf { it.isNotBlank() },
                  title = title,
                  body = title,
                  repeatMinutes = repeatMins
                )
              )
            }
          } else if ((now - dueMs) <= 15 * 60_000L && !AlarmStorage.isOccurrenceHandled(applicationContext, occKey)) {
            AlarmStorage.markOccurrenceHandled(applicationContext, occKey)
            AlarmSchedulerHelper.scheduleAlarm(
              applicationContext,
              AlarmRecord(
                id = taskId,
                triggerAtMillis = now + 3000L,
                leadId = leadId.takeIf { it.isNotBlank() },
                taskId = taskId,
                leadName = leadName,
                phone = phone?.takeIf { it.isNotBlank() },
                title = title,
                body = "Task overdue: $title",
                repeatMinutes = repeatMins
              )
            )
          }
        }
      } catch (e: Throwable) {
        Log.w(TAG, "Error parsing tasks sync: ${e.message}")
      }
    }
  }
}
