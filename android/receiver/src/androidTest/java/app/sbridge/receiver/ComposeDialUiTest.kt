package app.sbridge.receiver

import android.content.Intent
import android.graphics.Bitmap
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.sbridge.android.PairKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ComposeDialUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val data = ReceiverData(contacts = listOf(
        ReceivedContact("1", "Layla Rahimi", listOf("+12025550110")),
        ReceivedContact("2", "Daniel Reyes", listOf("+12025550111")),
        ReceivedContact("3", "Mina Farzan", listOf("+12025550112")),
        ReceivedContact("4", "Nora Bennett", listOf("+12025550113"))
    ))

    @Test fun fullscreenDialAndInlineRecipientSelection() {
        assumeTrue(context.packageName == "app.sbridge.android.receiver.uiqa")
        val pairing = PairKey(context)
        if (pairing.exists()) pairing.forget()
        ReceiverVault(context).save(data)
        val alternate = InstrumentationRegistry.getArguments().getString("alternateTheme") == "true"

        AppCompatDelegate.setDefaultNightMode(if (alternate) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES)
        ActivityScenario.launch(ReceiverActivity::class.java).use { screen ->
            screen.onActivity { seedConnected() }
            see(By.desc("New call")).click()
            see(By.desc("Navigate up"))
            assertFalse(device.hasObject(By.text("Messages")))
            see(By.textStartsWith("0")).longClick()
            device.waitForIdle()
            see(By.clazz("android.widget.EditText").text("+"))
            see(By.text("1")).click()
            see(By.textStartsWith("2")).click()
            see(By.clazz("android.widget.EditText").text("+12"))
            val erase = see(By.desc("Delete digit"))
            erase.click()
            see(By.clazz("android.widget.EditText").text("+1"))
            pairing.save(PairKey.random())
            screen.recreate()
            screen.onActivity { seedConnected() }
            see(By.clazz("android.widget.EditText").text("+1"))
            see(By.desc("Delete digit")).longClick()
            see(By.clazz("android.widget.EditText").text("Phone number"))
            capture(if (alternate) "new-call-light" else "new-call-dark")
            device.pressBack()
            see(By.text("Messages"))
        }

        AppCompatDelegate.setDefaultNightMode(if (alternate) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO)
        ActivityScenario.launch<ConversationActivity>(Intent(context, ConversationActivity::class.java)).use { screen ->
            screen.onActivity { seedConnected() }
            see(By.text("New message"))
            see(By.text("Daniel Reyes"))
            capture(if (alternate) "new-message-dark" else "new-message-light")
            val recipient = see(By.clazz("android.widget.EditText").text("To · Name or phone number"))
            recipient.click()
            recipient.text = "Mina"
            see(By.text("Mina Farzan"))
            assertTrue(device.wait(Until.gone(By.text("Daniel Reyes")), 5_000))
            see(By.text("Mina Farzan")).click()
            see(By.textContains("+12025550112"))
            see(By.clazz("android.widget.EditText").text("Text message")).text = "See you tomorrow."
            see(By.clazz("android.widget.EditText").text("See you tomorrow."))
            screen.recreate()
            see(By.clazz("android.widget.EditText").text("See you tomorrow."))
        }
    }

    private fun seedConnected() {
        ReceiverState.paired = true
        ReceiverState.connected = true
        ReceiverState.canDial = true
        ReceiverState.canSendSms = true
        ReceiverState.audioMode = "two_way"
        ReceiverState.data = data
        ReceiverState.changed()
    }

    private fun see(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 5_000)) { selector.toString() }

    private fun capture(name: String) {
        device.waitForIdle()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(context.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
