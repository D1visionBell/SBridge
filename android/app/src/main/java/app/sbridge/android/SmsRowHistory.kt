package app.sbridge.android

import android.Manifest.permission
import android.content.Context
import android.provider.Telephony.Sms
import androidx.core.content.edit
import org.json.JSONObject

// A missing row on one incremental page is never sufficient evidence of deletion.
// Retain only the provider row and digest previously sent, never the number or SMS text.
internal class SmsRowHistory(private val context: Context, private val later: (() -> Boolean) -> Unit) {
    private val records by lazy { context.getSharedPreferences("sms_shared_rows", Context.MODE_PRIVATE) }
    private var checking = false

    fun remember(messages: List<JSONObject>) {
        if (messages.isEmpty() || !readable()) return
        val changes = mutableMapOf<String, String>()
        for (message in messages) {
            val row = message.optLong("row").takeIf { it > 0 }?.toString() ?: continue
            val id = message.getString("id")
            if (records.getString(row, null) != id) changes[row] = id
        }
        if (changes.isEmpty()) return
        val previous = records.all.keys - changes.keys
        val excess = previous.size + changes.size - SenderSmsInbox.HISTORY
        records.edit {
            if (excess > 0) previous.sortedBy { it.toLongOrNull() ?: 0 }.take(excess).forEach { remove(it) }
            changes.forEach { (row, id) -> putString(row, id) }
        }
    }

    fun checkMissing(visible: Set<Long>, witness: Long) {
        if (checking || witness <= 0 || witness !in visible || !readable()) return
        val missing = mutableMapOf<Long, String>()
        for ((key, value) in records.all) {
            val row = key.toLongOrNull() ?: continue
            if (row !in visible && value is String) missing[row] = value
        }
        if (missing.isEmpty()) return
        // Rows outside the 5,000-message window and messages moved to another folder still exist.
        val absent = runCatching { probe(missing, witness) }.getOrNull() ?: return
        if (absent.isEmpty()) return
        checking = true
        later {
            checking = false
            val confirmed = probe(absent, witness).filter { (row, id) -> records.getString(row.toString(), null) == id }
            if (confirmed.isEmpty() || !readable()) return@later false
            val inbox = SenderSmsInbox(context)
            val existing = inbox.deletions().associateBy { it.id }
            val receipts = confirmed.mapNotNull { (row, id) ->
                // Qualify by row even for single-SIM phones. Never erase a reinserted copy.
                if (existing[id]?.row == row) null else SenderSmsInbox.Deletion(id, id, row)
            }
            if (receipts.isNotEmpty()) inbox.rememberDeletions(receipts)
            records.edit { confirmed.keys.forEach { remove(it.toString()) } }
            receipts.isNotEmpty()
        }
    }

    private fun readable() = Feature.SMS.active(context) && context.hasPermission(permission.READ_SMS)

    private fun probe(missing: Map<Long, String>, witness: Long): Map<Long, String> {
        if (!readable()) return emptyMap()
        val present = mutableSetOf<Long>()
        for (batch in missing.keys.chunked(100)) {
            val args = (batch + witness).map(Long::toString).toTypedArray()
            val found = mutableSetOf<Long>()
            context.contentResolver.query(Sms.CONTENT_URI, arrayOf(Sms._ID),
                Sms._ID + " IN (" + args.joinToString(",") { "?" } + ")", args, null)?.use { cursor ->
                while (cursor.moveToNext()) found.add(cursor.getLong(0))
                if (found.size != cursor.count) return emptyMap()
            } ?: return emptyMap()
            if (witness !in found) return emptyMap()
            present.addAll(found)
        }
        return verifiedSmsAbsence(missing, present, witness, readable())
    }
}

// Treat a large drop, inaccessible inbox or missing control row as an inconclusive provider result.
internal fun verifiedSmsAbsence(candidates: Map<Long, String>, present: Set<Long>, witness: Long,
                                readable: Boolean): Map<Long, String> {
    if (!readable || witness <= 0 || witness !in present) return emptyMap()
    return (candidates - present).takeIf { it.size <= 100 }.orEmpty()
}
