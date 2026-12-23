package app.sbridge.android

import android.Manifest.permission
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.CallLog.Calls
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.provider.Telephony.Sms
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

class SenderDataSyncTest {
    @Test fun snapshotResumesAtTheFirstFrameRejectedByAFullQueue() {
        val frames = List(11) { JSONObject().put("frame", it) }
        val sent = mutableListOf<JSONObject>()
        val next = enqueueSnapshotFrames(frames, 0) { batch ->
            if (sent.isNotEmpty()) false else sent.addAll(batch)
        }
        assertEquals(4, next)
        assertEquals(frames.size, enqueueSnapshotFrames(frames, next) { sent.addAll(it) })
        assertEquals(frames, sent)
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun expandedCallHistoryIsSentOnTheFirstSmsPageAndOnlyToCapableReceivers() {
        if (Build.VERSION.SDK_INT < 29) return
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = UUID.randomUUID().toString()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                               args: Array<out String>?, sort: String?) = MatrixCursor(checkNotNull(projection)).apply {
                if (uri == Calls.CONTENT_URI) {
                    for (id in 501 downTo 1) {
                        val kind = when (id) {
                            501 -> Calls.REJECTED_TYPE
                            500 -> Calls.BLOCKED_TYPE
                            else -> Calls.INCOMING_TYPE
                        }
                        if (args?.contains(kind.toString()) == true) {
                            addRow(arrayOf<Any>(id, "1234567", id * 1_000L, 0, kind, Calls.PRESENTATION_ALLOWED))
                        }
                    }
                } else {
                    for (id in 1..101) {
                        val type = if (id <= 2) Sms.MESSAGE_TYPE_INBOX else Sms.MESSAGE_TYPE_SENT
                        addRow(arrayOf<Any>("1234567", "Text", id * 1_000L, 1, type, id, 1, if (id == 2) 2 else 1,
                            when (id) { 3 -> Sms.STATUS_COMPLETE; 4 -> Sms.STATUS_FAILED; else -> Sms.STATUS_NONE }))
                    }
                }
            }
        }
        provider.attachInfo(target, ProviderInfo().apply { authority = "call_log;sms" })
        val resolver = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(target) {
            override fun getContentResolver() = resolver
            override fun checkSelfPermission(permission: String) = PackageManager.PERMISSION_GRANTED
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("$prefix-$name", mode)
        }
        try {
            for (feature in listOf(Feature.CALLS, Feature.CALL_HISTORY, Feature.SMS)) feature.allow(context, true)
            val phone = PhoneData(context)
            val live = (1..2).map { sim ->
                SenderSmsInbox(context).liveMessage("1234567", "Text", sim * 1_000L, 1, sim).getString("id")
            }
            assertEquals(2, live.toSet().size)
            fun sync(limit: Any?, version: String? = null) =
                phone.snapshot("fixture", SmsCursor.START, null, false, true to false, true, version, callHistoryLimit(limit))
            fun rows(snapshot: List<JSONObject>) = snapshot.filter { it.getString("type") == "calls_batch" }
                .flatMap {
                    val items = it.getJSONArray("items")
                    List(items.length(), items::getJSONObject)
                }
            val expanded = sync(CALL_HISTORY_LIMIT)
            val synced = expanded.filter { it.getString("type") == "sms_batch" }.flatMap { batch ->
                val items = batch.getJSONArray("items")
                (0 until items.length()).map(items::getJSONObject)
            }
            assertEquals(live, synced.take(2).map { it.getString("id") })
            assertFalse(synced[0].has("delivered"))
            assertTrue(synced[2].getBoolean("delivered"))
            assertFalse(synced[3].getBoolean("delivered"))
            assertFalse(synced[4].has("delivered"))
            assertTrue(expanded.last().getBoolean("moreSMS"))
            assertEquals("calls_batch", expanded[1].getString("type"))
            assertEquals(500, rows(expanded).size)
            assertEquals(listOf("rejected", "blocked"), rows(expanded).take(2).map { it.getString("disposition") })
            assertTrue(rows(sync(500, expanded.last().getString("callHistoryVersion"))).isEmpty())
            assertEquals(100, rows(sync(null)).size)
            assertEquals(100, rows(sync("500")).size)
            assertFalse(rows(sync(null)).any { it.has("disposition") })

            val deletedIDs = (1..105).map { it.toString(16).padStart(64, '0') }
            val deleted = deletedIDs.mapIndexed { index, id ->
                when (index) {
                    0 -> SenderSmsInbox.Deletion(id, id, 11)
                    1 -> SenderSmsInbox.Deletion(id, deletedIDs.first(), 12)
                    else -> SenderSmsInbox.Deletion(id)
                }
            }
            SenderSmsInbox(context).rememberDeletions(deleted)
            fun tombstones(since: SmsCursor?, sharing: Boolean, capable: Boolean) =
                phone.snapshot("fixture", since, null, smsWorkflow = false, sharing = sharing to false,
                    smsTombstones = capable).filter { it.getString("type") == "sms_deleted_batch" }
            assertTrue(tombstones(null, sharing = false, capable = true).isEmpty())
            assertTrue(tombstones(null, sharing = true, capable = false).isEmpty())
            assertTrue(tombstones(SmsCursor.START, sharing = true, capable = true).isEmpty())
            val batches = tombstones(null, sharing = true, capable = true)
            assertEquals(listOf(100, 5), batches.map { it.getJSONArray("ids").length() })
            assertTrue(batches.all { it.getString("id") == "fixture" })
            val receipts = batches.flatMap { batch ->
                val items = batch.optJSONArray("rows")
                (0 until (items?.length() ?: 0)).map { items!!.getJSONObject(it) }
            }.associateBy { it.getString("id") }
            assertEquals(2, receipts.size)
            assertEquals(11L, receipts.getValue(deletedIDs[0]).getLong("row"))
            assertEquals(12L, receipts.getValue(deletedIDs[1]).getLong("row"))
            assertEquals(deletedIDs[0], receipts.getValue(deletedIDs[1]).getString("legacy"))
        } finally {
            target.deleteSharedPreferences("$prefix-sharing")
            target.deleteSharedPreferences("$prefix-sms_deletion_receipts")
            target.deleteSharedPreferences("$prefix-sms_identities")
        }
    }

    @Test fun contactWriteUsesCurrentRevisionAndSyncUsesCurrentSharing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(target.packageName, permission.READ_CONTACTS)
        instrumentation.uiAutomation.grantRuntimePermission(target.packageName, permission.WRITE_CONTACTS)
        val prefix = UUID.randomUUID().toString()
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("$prefix-$name", mode)
        }
        val number = "+155501" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000)
        val packet = JSONObject().put("name", "Sender contact fixture").put("numbers", JSONArray(listOf(number)))
        val contacts = SenderContacts(context)
        val phoneData = PhoneData(context)
        fun allowed() = SenderContacts.allowed(context)
        fun sync(sharing: Boolean, version: String? = null) =
            phoneData.snapshot("fixture", SmsCursor.START, version, smsWorkflow = false, sharing = false to sharing)
        fun contact(): JSONObject = contacts.snapshot().single { it.getJSONArray("numbers").getString(0) == number }
        try {
            assertEquals("denied", contacts.save(packet, ::allowed))
            Feature.CONTACTS.allow(context, true)
            Feature.CONTACT_WRITE.allow(context, true)
            assertEquals("saved", contacts.save(packet, ::allowed))
            val original = contact()
            val first = sync(true)
            val version = first.last().getString("contactsVersion")
            assertFalse(sync(true, version).any { it.getString("type") == "contacts_batch" })
            assertFalse(sync(false).any { it.getString("type") == "contacts_batch" })

            val edit = packet.put("contactId", original.getString("id"))
                .put("revision", original.getString("revision")).put("name", "Revised sender contact fixture")
            var authorizationChecks = 0
            assertEquals("denied", contacts.save(edit) { ++authorizationChecks == 1 })
            assertEquals(original.getString("name"), contact().getString("name"))
            assertEquals("saved", contacts.save(edit, ::allowed))
            assertEquals("stale", contacts.save(edit, ::allowed))
            assertEquals("Revised sender contact fixture", contact().getString("name"))
        } finally {
            val resolver = context.contentResolver
            val rawIds = resolver.query(Data.CONTENT_URI, arrayOf(Data.RAW_CONTACT_ID),
                "${Data.MIMETYPE} = ? AND ${Data.DATA1} = ?", arrayOf(Phone.CONTENT_ITEM_TYPE, number), null)
                ?.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }.orEmpty()
            rawIds.forEach { resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI, it), null, null) }
            target.deleteSharedPreferences("$prefix-sharing")
        }
    }
}
