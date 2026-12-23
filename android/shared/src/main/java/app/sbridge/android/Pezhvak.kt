package app.sbridge.android

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/** Only these short codes may cross the paired channel. No text, numbers, or recordings. */
internal enum class Pezhvak {
    CHECKING,
    REPAIRING,
    READY,
    REPAIRED,
    BUSY,
    OFFLINE,
    PAUSED,
    UPDATE,
    CONTROL,
    SETUP,
    SHIZUKU,
    MIC,
    MEDIA,
    UNSUPPORTED,
    POWER,
    RECEIVER_POWER,
    ALERTS,
    SENDER_ALERTS,
    BT,
    WIRELESS,
    CONNECTING,
    ENGINE;

    val running get() = this == CHECKING || this == REPAIRING || this == CONNECTING || this == ENGINE
    val warning get() = this == POWER || this == RECEIVER_POWER || this == ALERTS || this == SENDER_ALERTS

    companion object {
        fun read(value: String): List<Pezhvak>? {
            val codes = value.split(',').takeIf { it.size in 1..5 } ?: return null
            val result = codes.map { code -> entries.firstOrNull { it.name == code } ?: return null }
            return result.takeIf { it.distinct().size == it.size && !it.first().warning &&
                !it.first().running && it.drop(1).all(Pezhvak::warning) }
        }

        fun describe(context: Context, labels: Int, result: List<Pezhvak>): String {
            val names = context.resources.getStringArray(labels)
            return result.distinct().joinToString("\n") { names[it.ordinal] }
        }

        @android.annotation.SuppressLint("ObsoleteSdkInt") // Sender also runs on API 26 and 27.
        fun restricted(context: Context) = Build.VERSION.SDK_INT >= 28 &&
            context.getSystemService(ActivityManager::class.java).isBackgroundRestricted

        fun notifications(context: Context) = context.getSystemService(NotificationManager::class.java)
            .areNotificationsEnabled()
    }
}
