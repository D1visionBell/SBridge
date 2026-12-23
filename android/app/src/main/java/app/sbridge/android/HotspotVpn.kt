package app.sbridge.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** This is a separate, local modem service. A paired receiver cannot request guest access. */
internal class HotspotVpn(context: Context, private val changed: () -> Unit) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var visible = false
    private var pending = false
    var state = State("checking")
        private set

    data class State(val phase: String, val requested: Boolean = false) {
        val canChange get() = phase == "ready" || (requested && phase != "stopping")
        val message get() = when (phase) {
            "checking" -> R.string.guest_checking
            "missing" -> R.string.guest_missing
            "update" -> R.string.guest_update
            "profile" -> R.string.guest_profile
            "hotspot" -> R.string.guest_hotspot
            "conflict" -> R.string.guest_conflict
            "ready" -> R.string.guest_ready
            "starting" -> R.string.guest_starting
            "root" -> R.string.guest_root
            "routing" -> R.string.guest_routing
            "retry" -> R.string.guest_retry
            "stopping" -> R.string.guest_stopping
            "cleanup", "interrupted", "failed" -> R.string.guest_cleanup
            "unsupported" -> R.string.guest_unsupported
            else -> R.string.guest_unknown
        }
    }

    private fun trusted(): Boolean = Build.VERSION.SDK_INT >= 28 &&
        app.packageManager.hasSigningCertificate(ROUTER, certificate, PackageManager.CERT_INPUT_SHA256)

    private fun read(operation: String): State {
        val packages = app.packageManager
        if (packages.getLaunchIntentForPackage(ROUTER) == null) return State("missing")
        if (!trusted()) return State("unverified")
        if (packages.resolveContentProvider(AUTHORITY, 0)?.packageName != ROUTER) return State("update")
        val reply = app.contentResolver.call(Uri.parse("content://$AUTHORITY"), operation, null, null)
            ?: return State("unavailable")
        return State(reply.getString("phase") ?: "unavailable", reply.getBoolean("requested"))
    }

    fun open(): Intent? = if (trusted()) app.packageManager.getLaunchIntentForPackage(ROUTER) else null

    fun watch(enable: Boolean) {
        visible = enable
        handler.removeCallbacks(poll)
        if (enable) query("status")
    }

    fun setEnabled(enable: Boolean) {
        if (!visible || pending || !state.canChange || enable == state.requested) return
        query(if (enable) "start" else "stop")
    }

    private val poll = Runnable { query("status") }

    private fun query(operation: String) {
        if (pending || !visible) return
        pending = true
        handler.removeCallbacks(poll)
        worker.execute {
            val result = runCatching { read(operation) }.getOrElse { State("unavailable") }
            handler.post {
                pending = false
                if (!visible) return@post
                if (state != result) {
                    state = result
                    changed()
                }
                handler.postDelayed(poll, if (result.requested || result.phase == "stopping") 2000L else 5000L)
            }
        }
    }

    companion object {
        const val ROUTER = "ir.stockland.vpnrouter"
        private const val AUTHORITY = "$ROUTER.hotspot"
        private val certificate = "6eab16b4f6cd22fd40a23fa7582aa0617ce4b0bfb7e3f27d85fa951cc2c0167f"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        private val worker = Executors.newSingleThreadExecutor()
        fun modem(model: String, sdk: Int) = model.equals("SCR01", true) && sdk == 30
    }
}
