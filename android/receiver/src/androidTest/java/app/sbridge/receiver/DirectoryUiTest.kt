package app.sbridge.receiver

import android.graphics.Bitmap
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.sbridge.android.PairKey
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DirectoryUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun directoriesKeepSearchAndActionsInReach() {
        assumeTrue(context.packageName == "app.sbridge.android.receiver.uiqa")
        val contacts = listOf("Layla Rahimi", "Daniel Reyes", "Amelia Brooks", "Ariana Noor", "Mina Farzan",
            "Nora Bennett", "Olivia Chen", "Sara Ahmadi").mapIndexed { index, name ->
            ReceivedContact("$index", name, listOf("+120255501${(index + 10)}"), revision = "sample")
        }
        val now = System.currentTimeMillis()
        val texts = listOf("Sounds good. I have the deck.", "Can you call me when you get a chance?",
            "I’ll send the new address in a minute.", "Thanks for the update.", "The package arrived this morning.",
            "Dinner at 7 works for me.", "The reservation is confirmed.", "I’m on the way.")
        val messages = contacts.mapIndexed { index, contact ->
            ReceivedSms("sms-$index", contact.numbers.single(), texts[index], now - index * 6_000_000L, "in",
                read = index !in setOf(0, 3))
        } + ReceivedSms("older", contacts.first().numbers.single(), "Bring the project deck tomorrow.",
            now - 60_000_000L, "in", read = true)
        val fixture = ReceiverData(contacts = contacts, messages = messages,
            favoriteContacts = setOf("0"), smsLocal = SmsLocal(pinned = setOf(contacts.first().numbers.single())))
        val pairing = PairKey(context)
        if (pairing.exists()) pairing.forget()
        ReceiverVault(context).save(fixture)

        ActivityScenario.launch(ReceiverActivity::class.java).use { screen ->
            screen.onActivity { it.delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_NO }
            screen.onActivity { useFixture(fixture) }
            tap("Contacts")
            see(By.text("All contacts"))
            device.waitForIdle()
            val addContact = see(By.desc("Add contact on Sender"))
            assertTrue(addContact.visibleBounds.width() <= 64 * context.resources.displayMetrics.density)
            capture("contacts-light")
            tap("Favorites")
            gone("Daniel Reyes")
            tap("Layla Rahimi")
            see(By.text("Phone numbers"))
            capture("contact-detail")
            screen.onActivity { useFixture(fixture.retainSharedData(texts = null, contacts = false)) }
            gone("Phone numbers")
            gone("Layla Rahimi")
            screen.onActivity { useFixture(fixture) }
            tap("Layla Rahimi")
            see(By.desc("Contact options")).click()
            tap("Edit contact on Sender")
            see(By.text("Save"))
            screen.onActivity { useFixture(fixture.retainSharedData(texts = null, contacts = false)) }
            gone("Save")
            gone("Layla Rahimi")
            screen.onActivity { useFixture(fixture) }
            tap("All contacts")
            setSearch("Daniel")
            see(By.text("Daniel Reyes"))
            gone("Layla Rahimi")
            setSearch("")
            tap("Messages")
            see(By.text("Unread"))
            capture("messages-light")
            tap("Unread")
            gone("Daniel Reyes")
            tap("Inbox")
            setSearch("project deck")
            see(By.text("Bring the project deck tomorrow."))
            gone("Daniel Reyes")
            capture("messages-search")
            setSearch("")

            screen.onActivity { it.delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_YES }
            screen.onActivity { useFixture(fixture) }
            see(By.text("Unread"))
            capture("messages-dark")
            tap("Contacts")
            see(By.text("All contacts"))
            capture("contacts-dark")
            tap("Messages")
            see(By.text("Unread"))

            pairing.save(PairKey.random())
            see(By.text("Daniel Reyes")).longClick()
            see(By.text("1 selected"))
            see(By.desc("More options")).click()
            tap("Manage selection")
            tap("Archive")
            gone("Daniel Reyes")
            assertTrue(ReceiverVault(context).load().smsLocal.archived.contains(contacts[1].numbers.single()))
            see(By.desc("More options")).click()
            tap("Archived")
            see(By.text("Daniel Reyes"))
            tap("Inbox")

            tap("Layla Rahimi")
            see(By.desc("Search in conversation")).click()
            see(By.clazz("android.widget.EditText").text("Search in conversation")).text = "deck"
            see(By.text("1 of 2"))
            see(By.desc("Next match")).click()
            see(By.text("2 of 2"))
            device.pressBack()
            capture("conversation-search")
        }
    }

    private fun useFixture(fixture: ReceiverData) {
        ReceiverState.data = fixture
        ReceiverState.paired = true
        ReceiverState.connected = true
        ReceiverState.canWriteContacts = true
        ReceiverState.canSendSms = true
        ReceiverState.changed()
    }

    private fun tap(text: String) = see(By.text(text)).click()

    private fun gone(text: String) = assertTrue(text, device.wait(Until.gone(By.text(text)), 5_000))

    private fun setSearch(query: String) {
        see(By.clazz("android.widget.EditText")).apply { click(); text = query }
        device.pressBack()
    }

    private fun see(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 5_000)) { selector.toString() }

    private fun capture(name: String) {
        device.waitForIdle()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(context.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
