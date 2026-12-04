import * as Notifications from 'expo-notifications';
import { Platform } from 'react-native';
import NativeAlarm from '../../modules/follow-up-alarm';

const ALARM_CHANNEL_ID = 'followup-alarm-channel';
const ALARM_CATEGORY_ID = 'followup_alarm_category';

/**
 * Configure global foreground notification behavior for Expo Notifications fallback.
 */
Notifications.setNotificationHandler({
  handleNotification: async () => ({
    shouldShowBanner: true,
    shouldShowList: true,
    shouldPlaySound: true,
    shouldSetBadge: true,
    priority: Notifications.AndroidNotificationPriority.MAX,
  }),
});

export function hasNativeAlarmEngine() {
  return Boolean(Platform.OS === 'android' && NativeAlarm && typeof NativeAlarm.scheduleAlarm === 'function');
}

/**
 * Initialize Android notification channels, categories, and request runtime permissions.
 */
export async function initNotificationService() {
  try {
    const { status: existingStatus } = await Notifications.getPermissionsAsync();
    let finalStatus = existingStatus;
    if (existingStatus !== 'granted') {
      const { status } = await Notifications.requestPermissionsAsync({
        ios: {
          allowAlert: true,
          allowBadge: true,
          allowSound: true,
        },
      });
      finalStatus = status;
    }

    if (finalStatus !== 'granted') {
      console.warn('[NotificationService] Notification permission not granted');
    }

    if (Platform.OS === 'android') {
      await Notifications.setNotificationChannelAsync(ALARM_CHANNEL_ID, {
        name: 'Urgent Follow-up Alarms',
        importance: Notifications.AndroidImportance.MAX,
        vibrationPattern: [0, 500, 250, 500, 250, 500, 250, 1000],
        enableVibrate: true,
        lightColor: '#E8A020',
        lockscreenVisibility: Notifications.AndroidNotificationVisibility.PUBLIC,
        bypassDnd: true,
        showBadge: true,
        sound: 'default',
        audioAttributes: {
          usage: Notifications.AndroidAudioUsage.ALARM,
          contentType: Notifications.AndroidAudioContentType.SONIFICATION,
        },
      });
    }

    try {
      await Notifications.setNotificationCategoryAsync(ALARM_CATEGORY_ID, [
        {
          identifier: 'ACTION_SNOOZE_5M',
          buttonTitle: '⏰ Snooze 5M',
          options: { opensAppToForeground: false },
        },
        {
          identifier: 'ACTION_CALL',
          buttonTitle: '📞 Call Now',
          options: { opensAppToForeground: true },
        },
      ]);
    } catch (catErr) {
      console.warn('[NotificationService] Category setup notice:', catErr.message);
    }

    return true;
  } catch (err) {
    console.error('[NotificationService] Init error:', err.message);
    return false;
  }
}

export async function syncNativeAuthSession(apiBaseUrl, accessToken, userId) {
  if (!hasNativeAlarmEngine() || !apiBaseUrl || !accessToken) return;
  try {
    await NativeAlarm.setAuthConfig(apiBaseUrl, accessToken, String(userId || ''));
  } catch (err) {
    console.warn('[NotificationService] Native auth sync warning:', err.message);
  }
}

export async function clearNativeAuthSession() {
  if (!hasNativeAlarmEngine()) return;
  try {
    await NativeAlarm.clearAuthConfig();
  } catch {
    // ignore
  }
}

/**
 * Schedule a true hardware alarm notification.
 * - On Android APK: uses AlarmManager.setAlarmClock + ForegroundService + Lock-screen Alarm UI.
 * - On iOS / Expo Go: falls back to expo-notifications exact date trigger.
 */
export async function scheduleFollowUpAlarm({
  id,
  title,
  body,
  date,
  leadId,
  leadName,
  phone,
  taskId,
  repeatMinutes = 0,
}) {
  try {
    const alarmKey = String(id || leadId || taskId || `alarm_${Date.now()}`);
    const targetDate = new Date(date);
    if (isNaN(targetDate.getTime())) return null;

    const now = Date.now();
    const triggerAtMillis = Math.max(now + 1500, targetDate.getTime());
    const displayName = leadName || title || 'Prospect';
    const messageBody = body || `Scheduled follow-up with ${displayName} is due right now!`;

    // Always cancel any existing fallback Expo notification for this ID first
    await cancelExpoFallbackNotification(alarmKey);

    // 1. Primary Engine: Android Native Hardware Alarm Clock (survives app kill & screen off)
    if (hasNativeAlarmEngine()) {
      const scheduled = await NativeAlarm.scheduleAlarm({
        id: alarmKey,
        triggerAtMillis,
        leadId: leadId ? String(leadId) : '',
        taskId: taskId ? String(taskId) : '',
        leadName: displayName,
        phone: phone ? String(phone) : '',
        title: title || `Follow-Up Alarm: ${displayName}`,
        body: messageBody,
        repeatMinutes: Number(repeatMinutes) || 0,
      });
      if (scheduled) {
        return alarmKey;
      }
    }

    // 2. Fallback Engine: Expo Notifications (iOS & Expo Go development)
    const identifier = `alarm_${alarmKey}`;
    const notifId = await Notifications.scheduleNotificationAsync({
      identifier,
      content: {
        title: `🚨 FOLLOW-UP ALARM: ${displayName}`,
        body: messageBody,
        sound: true,
        priority: Notifications.AndroidNotificationPriority.MAX,
        vibrate: [0, 500, 250, 500, 250, 500, 250, 1000],
        categoryIdentifier: ALARM_CATEGORY_ID,
        data: {
          id: alarmKey,
          leadId: leadId || null,
          taskId: taskId || null,
          leadName: displayName,
          phone: phone || null,
          repeatMinutes: Number(repeatMinutes) || 0,
          type: 'followup_alarm',
        },
      },
      trigger: {
        channelId: ALARM_CHANNEL_ID,
        type: Notifications.SchedulableTriggerInputTypes.DATE,
        date: new Date(triggerAtMillis),
      },
    });

    return notifId;
  } catch (err) {
    console.error('[NotificationService] Failed to schedule alarm:', err.message);
    return null;
  }
}

async function cancelExpoFallbackNotification(id) {
  if (!id) return;
  try {
    await Notifications.cancelScheduledNotificationAsync(`alarm_${id}`);
  } catch {
    // Ignore if not present
  }
}

/**
 * Cancel both native AlarmManager alarm and any Expo fallback notification.
 */
export async function cancelFollowUpAlarm(id) {
  if (!id) return;
  const key = String(id);
  if (hasNativeAlarmEngine()) {
    try {
      await NativeAlarm.cancelAlarm(key);
    } catch {
      // ignore
    }
  }
  await cancelExpoFallbackNotification(key);
}

/**
 * Stop currently ringing alarm audio/vibration immediately.
 */
export async function stopRingingAlarm() {
  if (hasNativeAlarmEngine()) {
    try {
      await NativeAlarm.stopRinging();
    } catch {
      // ignore
    }
  }
}

/**
 * Quick 5-Minute Snooze Alarm.
 */
export async function scheduleSnoozeAlarm({
  leadId,
  taskId,
  leadName,
  phone,
  minutes = 5,
}) {
  const mins = Math.max(1, Number(minutes) || 5);
  const nextDate = new Date(Date.now() + mins * 60 * 1000);
  const alarmKey = String(leadId || taskId || 'snooze');
  const displayName = leadName || 'Follow-Up';

  return scheduleFollowUpAlarm({
    id: alarmKey,
    leadId,
    taskId,
    leadName: displayName,
    phone,
    title: `⏰ Snoozed Alarm: ${displayName}`,
    body: `${mins}-minute snooze alert! Follow-up with ${displayName} is pending action.`,
    date: nextDate,
    repeatMinutes: 5,
  });
}

/**
 * Sync pending native snooze/dismiss actions performed on lock screen while app was closed.
 */
export async function consumeNativePendingActions(leadsAPI, tasksAPI) {
  if (!hasNativeAlarmEngine() || !NativeAlarm.consumePendingSyncActions) return [];
  try {
    const actions = await NativeAlarm.consumePendingSyncActions();
    if (!Array.isArray(actions) || actions.length === 0) return [];

    for (const evt of actions) {
      if (evt.action === 'snooze' && evt.nextTriggerAtMillis > Date.now()) {
        const untilIso = new Date(evt.nextTriggerAtMillis).toISOString();
        if (evt.leadId && leadsAPI?.snooze) {
          await leadsAPI.snooze(evt.leadId, { until: untilIso, minutes: 5 }).catch(() => {});
        } else if (evt.taskId && tasksAPI?.snooze) {
          await tasksAPI.snooze(evt.taskId, { until: untilIso, minutes: 5 }).catch(() => {});
        }
      }
    }
    return actions;
  } catch (err) {
    console.warn('[NotificationService] consumeNativePendingActions error:', err.message);
    return [];
  }
}

/**
 * Sync all upcoming follow-ups and tasks to Android AlarmManager.
 * Schedules upcoming future alarms accurately without causing false loops on old overdue items.
 */
export async function syncUpcomingAlarmsFromLeadsAndTasks(leads = [], tasks = []) {
  try {
    const now = Date.now();

    for (const lead of leads) {
      if (!lead?.next_followup_at) continue;
      if (lead.stage === 'Lost / Dropped' || lead.stage === 'Sold / Closed Won') continue;

      const target = new Date(lead.next_followup_at).getTime();
      if (isNaN(target)) continue;

      if (target > now) {
        await scheduleFollowUpAlarm({
          id: lead.id,
          leadId: lead.id,
          leadName: lead.name,
          phone: lead.phone,
          title: lead.name,
          date: lead.next_followup_at,
        });
      }
    }

    for (const task of tasks) {
      if (task?.completed || task?.status === 'completed' || !task?.due_date) continue;

      const target = new Date(task.due_date).getTime();
      if (isNaN(target)) continue;

      const repeatMinutes =
        task.description &&
        (task.description.includes('[SNOOZE_REPEAT_5M]') || task.description.includes('[SNOOZE_5M]'))
          ? 5
          : 0;

      if (target > now) {
        await scheduleFollowUpAlarm({
          id: task.id,
          taskId: task.id,
          leadId: task.lead_id || task.lead?.id,
          leadName: task.lead?.name || task.title,
          phone: task.lead?.phone,
          title: task.title,
          date: task.due_date,
          repeatMinutes,
        });
      }
    }
  } catch (err) {
    console.error('[NotificationService] Sync upcoming alarms error:', err.message);
  }
}

export async function getAlarmHealthStatus() {
  const { status } = await Notifications.getPermissionsAsync();
  const notifGranted = status === 'granted';

  if (hasNativeAlarmEngine() && NativeAlarm.getAlarmHealthStatus) {
    try {
      const nativeStatus = await NativeAlarm.getAlarmHealthStatus();
      return {
        nativeEngineAvailable: true,
        notificationsEnabled: notifGranted && nativeStatus.notificationsEnabled,
        exactAlarmAllowed: Boolean(nativeStatus.exactAlarmAllowed),
        fullScreenIntentAllowed: Boolean(nativeStatus.fullScreenIntentAllowed),
        batteryOptimizationIgnored: Boolean(nativeStatus.batteryOptimizationIgnored),
        scheduledCount: Number(nativeStatus.scheduledCount || 0),
        sdkInt: Number(nativeStatus.sdkInt || 0),
      };
    } catch {
      // fall through
    }
  }

  return {
    nativeEngineAvailable: false,
    notificationsEnabled: notifGranted,
    exactAlarmAllowed: true,
    fullScreenIntentAllowed: false,
    batteryOptimizationIgnored: true,
    scheduledCount: 0,
    sdkInt: 0,
  };
}

export async function openExactAlarmSettings() {
  if (hasNativeAlarmEngine() && NativeAlarm.openExactAlarmSettings) {
    return NativeAlarm.openExactAlarmSettings();
  }
  return false;
}

export async function openFullScreenIntentSettings() {
  if (hasNativeAlarmEngine() && NativeAlarm.openFullScreenIntentSettings) {
    return NativeAlarm.openFullScreenIntentSettings();
  }
  return false;
}

export async function requestIgnoreBatteryOptimizations() {
  if (hasNativeAlarmEngine() && NativeAlarm.requestIgnoreBatteryOptimizations) {
    return NativeAlarm.requestIgnoreBatteryOptimizations();
  }
  return false;
}

export async function triggerTestAlarmIn10s(leadName = 'Test Client (Demo)', phone = '9999999999') {
  if (hasNativeAlarmEngine() && NativeAlarm.testAlarmInSeconds) {
    return NativeAlarm.testAlarmInSeconds(10, leadName, phone);
  }
  const target = new Date(Date.now() + 10_000);
  return scheduleFollowUpAlarm({
    id: 'test_alarm_demo',
    leadName,
    phone,
    title: 'Follow-Up Alarm Test',
    body: 'Test reminder fired! On the standalone Android APK, this rings as a full-screen lock-screen alarm.',
    date: target,
    repeatMinutes: 0,
  });
}
