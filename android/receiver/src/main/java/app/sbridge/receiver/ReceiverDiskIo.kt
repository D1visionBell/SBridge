package app.sbridge.receiver

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** Runs vault reads and writes for components that work without [ReceiverService] off the main thread. */
internal object ReceiverDiskIo {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "sbridge-receiver-vault").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    fun execute(task: () -> Unit) = executor.execute(task)

    fun onMain(task: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) task() else main.post(task)
    }

    /** Loads the saved relay data in the background and delivers it on the main thread, or null on failure. */
    fun load(context: Context, done: (ReceiverData?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val data = runCatching { ReceiverVault(app).load(removeScratch = false) }.getOrNull()
            main.post { done(data) }
        }
    }
}
