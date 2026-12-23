package app.sbridge.receiver

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.sbridge.android.sbridgeContext
import java.security.MessageDigest

internal class CallReminder : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.data?.lastPathSegment ?: return
        val prefs = preferences(context)
        val due = prefs.getLong(key, 0)
        if (due == 0L || due != intent.getLongExtra("due", 0)) return
        prefs.edit().remove(key).apply()
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        val ui = context.sbridgeContext()
        val call = ReceiverState.data.recentCalls.firstOrNull { id(it.id) == key && it.kind == CallKind.MISSED }
        val name = call?.let { ReceiverState.data.name(it.address, ui.getString(R.string.r_unknown)) }
        val open = Intent(context, ReceiverActivity::class.java).setAction(OPEN).setIdentifier(key)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notice = Notification.Builder(context, CHANNEL)
            .setContentTitle(ui.getString(R.string.reminder_title))
            .setContentText(name ?: ui.getString(R.string.reminder_open))
            .setSmallIcon(R.drawable.ic_sbridge_notification)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).build()
        manager.notify(key, 107, notice)
        ReceiverState.changed()
    }

    companion object {
        const val OPEN = "app.sbridge.receiver.MISSED_CALL"
        private const val CHANNEL = "missed_call_reminders"
        private fun preferences(context: Context) = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)

        // No names or phone numbers in the alarm store or pending intent.
        fun id(callID: String): String = android.util.Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(callID.toByteArray()),
            android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE)

        fun due(context: Context, callID: String) = preferences(context).getLong(id(callID), 0)

        fun canNotify(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,
                context.getString(R.string.reminder_title), NotificationManager.IMPORTANCE_DEFAULT))
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE
        }

        private fun alarm(context: Context, key: String, at: Long) = PendingIntent.getBroadcast(context, 0,
            Intent(context, CallReminder::class.java).setData(Uri.Builder().scheme("sbridge").authority("reminder")
                .appendPath(key).build()).putExtra("due", at),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        fun schedule(context: Context, callID: String, at: Long) {
            val key = id(callID)
            if (at == 0L) cancel(context, key) else {
                setAlarm(context, key, at)
                preferences(context).edit().putLong(key, at).apply()
            }
        }

        private fun setAlarm(context: Context, key: String, at: Long) {
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP, at, alarm(context, key, at))
        }

        private fun cancel(context: Context, key: String) {
            context.getSystemService(AlarmManager::class.java).cancel(alarm(context, key, 0))
            preferences(context).edit().remove(key).apply()
        }

        fun restore(context: Context) {
            preferences(context).all.forEach { (key, at) -> if (at is Long) setAlarm(context, key, at) }
        }

        fun clear(context: Context) {
            preferences(context).all.keys.forEach { cancel(context, it) }
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.activeNotifications.filter { it.notification.channelId == CHANNEL }.forEach { manager.cancel(it.tag, it.id) }
        }
    }
}
