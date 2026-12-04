package expo.modules.followupalarm

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

data class AlarmRecord(
  val id: String,
  val triggerAtMillis: Long,
  val leadId: String?,
  val taskId: String?,
  val leadName: String,
  val phone: String?,
  val title: String,
  val body: String,
  val repeatMinutes: Int
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("triggerAtMillis", triggerAtMillis)
    put("leadId", leadId ?: "")
    put("taskId", taskId ?: "")
    put("leadName", leadName)
    put("phone", phone ?: "")
    put("title", title)
    put("body", body)
    put("repeatMinutes", repeatMinutes)
  }

  companion object {
    fun fromJson(obj: JSONObject): AlarmRecord? {
      val id = obj.optString("id", "").trim()
      if (id.isEmpty()) return null
      return AlarmRecord(
        id = id,
        triggerAtMillis = obj.optLong("triggerAtMillis", 0L),
        leadId = obj.optString("leadId", "").takeIf { it.isNotBlank() },
        taskId = obj.optString("taskId", "").takeIf { it.isNotBlank() },
        leadName = obj.optString("leadName", "Prospect").ifBlank { "Prospect" },
        phone = obj.optString("phone", "").takeIf { it.isNotBlank() },
        title = obj.optString("title", "Follow-up Reminder"),
        body = obj.optString("body", "Scheduled follow-up is due now!"),
        repeatMinutes = obj.optInt("repeatMinutes", 0)
      )
    }
  }
}

object AlarmStorage {
  private const val ALARMS_PREFS_NAME = "ghar_followup_alarms_dp_v1"
  private const val AUTH_PREFS_NAME = "ghar_followup_auth_v1"
  private const val KEY_ALARMS_MAP = "alarms_map"
  private const val KEY_HANDLED_MAP = "handled_map"
  private const val KEY_PENDING_SYNC = "pending_sync_queue"

  private const val KEY_API_BASE = "api_base_url"
  private const val KEY_ACCESS_TOKEN = "access_token"
  private const val KEY_USER_ID = "user_id"

  private fun alarmPrefs(context: Context): SharedPreferences {
    val appCtx = context.applicationContext
    val storageCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      appCtx.createDeviceProtectedStorageContext()
    } else {
      appCtx
    }
    return storageCtx.getSharedPreferences(ALARMS_PREFS_NAME, Context.MODE_PRIVATE)
  }

  private fun authPrefs(context: Context): SharedPreferences? {
    return try {
      context.applicationContext.getSharedPreferences(AUTH_PREFS_NAME, Context.MODE_PRIVATE)
    } catch (_: Throwable) {
      null
    }
  }

  @Synchronized
  fun saveAlarm(context: Context, record: AlarmRecord) {
    val prefs = alarmPrefs(context)
    val root = try {
      JSONObject(prefs.getString(KEY_ALARMS_MAP, "{}") ?: "{}")
    } catch (_: Throwable) {
      JSONObject()
    }
    root.put(record.id, record.toJson())
    prefs.edit().putString(KEY_ALARMS_MAP, root.toString()).commit()
  }

  @Synchronized
  fun getAlarm(context: Context, id: String): AlarmRecord? {
    val prefs = alarmPrefs(context)
    val root = try {
      JSONObject(prefs.getString(KEY_ALARMS_MAP, "{}") ?: "{}")
    } catch (_: Throwable) {
      return null
    }
    val obj = root.optJSONObject(id) ?: return null
    return AlarmRecord.fromJson(obj)
  }

  @Synchronized
  fun removeAlarm(context: Context, id: String) {
    val prefs = alarmPrefs(context)
    val root = try {
      JSONObject(prefs.getString(KEY_ALARMS_MAP, "{}") ?: "{}")
    } catch (_: Throwable) {
      JSONObject()
    }
    root.remove(id)
    prefs.edit().putString(KEY_ALARMS_MAP, root.toString()).commit()
  }

  @Synchronized
  fun clearAllAlarms(context: Context) {
    alarmPrefs(context).edit().remove(KEY_ALARMS_MAP).commit()
  }

  @Synchronized
  fun getAllAlarms(context: Context): List<AlarmRecord> {
    val prefs = alarmPrefs(context)
    val root = try {
      JSONObject(prefs.getString(KEY_ALARMS_MAP, "{}") ?: "{}")
    } catch (_: Throwable) {
      return emptyList()
    }
    val list = mutableListOf<AlarmRecord>()
    val keys = root.keys()
    while (keys.hasNext()) {
      val k = keys.next()
      root.optJSONObject(k)?.let { obj ->
        AlarmRecord.fromJson(obj)?.let { list.add(it) }
      }
    }
    return list
  }

  /**
   * Mark a specific occurrence (id + dueTimestampMs) as handled/dismissed/alerted
   * so background sync jobs do not re-trigger the exact same past due occurrence.
   */
  @Synchronized
  fun markOccurrenceHandled(context: Context, key: String, timestampMs: Long = System.currentTimeMillis()) {
    val prefs = alarmPrefs(context)
    val root = try {
      JSONObject(prefs.getString(KEY_HANDLED_MAP, "{}") ?: "{}")
    } catch (_: Throwable) {
      JSONObject()
    }
    root.put(key, timestampMs)
    // Prune entries older than 7 days
    val cutoff = System.currentTimeMillis() - 7L * 86400_000L
    val keysToRemove = mutableListOf<String>()
    val iter = root.keys()
    while (iter.hasNext()) {
      val k = iter.next()
      if (root.optLong(k, 0L) < cutoff) {
        keysToRemove.add(k)
      }
    }
    keysToRemove.forEach { root.remove(it) }
    prefs.edit().putString(KEY_HANDLED_MAP, root.toString()).apply()
  }

  @Synchronized
  fun isOccurrenceHandled(context: Context, key: String): Boolean {
    val prefs = alarmPrefs(context)
    val root = try {
      JSONObject(prefs.getString(KEY_HANDLED_MAP, "{}") ?: "{}")
    } catch (_: Throwable) {
      return false
    }
    return root.has(key)
  }

  @Synchronized
  fun enqueuePendingSync(context: Context, action: String, leadId: String?, taskId: String?, nextTriggerAtMillis: Long) {
    val prefs = alarmPrefs(context)
    val arr = try {
      JSONArray(prefs.getString(KEY_PENDING_SYNC, "[]") ?: "[]")
    } catch (_: Throwable) {
      JSONArray()
    }
    arr.put(JSONObject().apply {
      put("action", action)
      put("leadId", leadId ?: "")
      put("taskId", taskId ?: "")
      put("nextTriggerAtMillis", nextTriggerAtMillis)
      put("updatedAtMillis", System.currentTimeMillis())
    })
    prefs.edit().putString(KEY_PENDING_SYNC, arr.toString()).commit()
  }

  @Synchronized
  fun consumePendingSync(context: Context): List<Map<String, Any?>> {
    val prefs = alarmPrefs(context)
    val arr = try {
      JSONArray(prefs.getString(KEY_PENDING_SYNC, "[]") ?: "[]")
    } catch (_: Throwable) {
      JSONArray()
    }
    val out = mutableListOf<Map<String, Any?>>()
    for (i in 0 until arr.length()) {
      val o = arr.optJSONObject(i) ?: continue
      out.add(
        mapOf(
          "action" to o.optString("action", ""),
          "leadId" to o.optString("leadId", "").takeIf { it.isNotBlank() },
          "taskId" to o.optString("taskId", "").takeIf { it.isNotBlank() },
          "nextTriggerAtMillis" to o.optLong("nextTriggerAtMillis", 0L),
          "updatedAtMillis" to o.optLong("updatedAtMillis", 0L)
        )
      )
    }
    prefs.edit().remove(KEY_PENDING_SYNC).commit()
    return out
  }

  fun saveAuthConfig(context: Context, apiBaseUrl: String, accessToken: String, userId: String) {
    authPrefs(context)?.edit()
      ?.putString(KEY_API_BASE, apiBaseUrl.trimEnd('/'))
      ?.putString(KEY_ACCESS_TOKEN, accessToken)
      ?.putString(KEY_USER_ID, userId)
      ?.commit()
  }

  fun clearAuthConfig(context: Context) {
    authPrefs(context)?.edit()?.clear()?.commit()
  }

  data class AuthConfig(val apiBaseUrl: String, val accessToken: String, val userId: String)

  fun getAuthConfig(context: Context): AuthConfig? {
    val prefs = authPrefs(context) ?: return null
    val apiBase = prefs.getString(KEY_API_BASE, null) ?: return null
    val token = prefs.getString(KEY_ACCESS_TOKEN, null) ?: return null
    val userId = prefs.getString(KEY_USER_ID, "") ?: ""
    if (apiBase.isBlank() || token.isBlank()) return null
    return AuthConfig(apiBase, token, userId)
  }
}
