package app.sbridge.android

import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderStabilityTest {
    @Test fun pausedBluetoothShowsTheSenderActionAfterRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        fun label(resource: Int) = By.text(instrumentation.targetContext.getString(resource))

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            device.wait(Until.findObject(label(R.string.s_ui_skip_setup)), 3_000)?.click()
            var previous = RelayState()
            try {
                scenario.onActivity {
                    previous = RelayState.current
                    RelayState.set(RelayState(running = true, detail = "Waiting for Bluetooth to turn on.",
                        receivers = listOf(ReceiverDevice("test-receiver", "Receiver fixture", false, false))))
                }
                assertTrue(device.wait(Until.hasObject(label(R.string.s_turn_on_bluetooth)), 5_000))
                scenario.recreate()
                assertTrue(device.wait(Until.hasObject(label(R.string.s_turn_on_bluetooth)), 5_000))
                val receiverAction = instrumentation.targetContext.getString(R.string.s_reconnect_receiver, "Receiver fixture")
                assertTrue(device.wait(Until.hasObject(By.desc(receiverAction)), 5_000))
            } finally {
                scenario.onActivity { RelayState.set(previous) }
            }
        }
    }
}
