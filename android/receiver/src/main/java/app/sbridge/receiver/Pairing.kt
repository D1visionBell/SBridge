package app.sbridge.receiver

import androidx.lifecycle.ViewModel

internal class Pairing : ViewModel() {
    private var credential: ByteArray? = null
    val hasPending get() = credential != null

    fun replace(value: ByteArray) {
        clear()
        credential = value
    }

    fun take(serviceRunning: Boolean): ByteArray? {
        if (serviceRunning) return null
        val selected = credential
        credential = null
        return selected
    }

    fun clear() {
        credential?.fill(0)
        credential = null
    }

    override fun onCleared() = clear()
}
