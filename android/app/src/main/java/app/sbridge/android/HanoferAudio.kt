package app.sbridge.android

import android.media.*
import android.os.Build
import android.os.Process

/** Only the verified 5300 ROM. Its MediaTek mixer can send other primary audio to the modem. */
internal class HanoferAudio(private val manager: AudioManager) {
    companion object {
        fun matchesDevice() = matchesFirmware(Build.VERSION.SDK_INT, Build.MODEL, Build.FINGERPRINT)

        fun matchesFirmware(sdk: Int, model: String?, fingerprint: String?) = sdk == 27 &&
            model == "hanofer 5300 4G" &&
            fingerprint == "alps/full_k37mv1_64_bsp/k37mv1_64_bsp:12/O11019/1721448493:user/test-keys"

        private const val RATE = 16000
    }

    @Volatile private var enabled = false
    private var isolated = false
    private var gainGuard: java.lang.Process? = null

    // Keep the pipe open across BLE reconnects. EOF also restores gain if app_process dies.
    private fun lowerGain() {
        if (gainGuard?.isAlive == true) return
        gainGuard = runCatching {
            val apk = java.io.File(checkNotNull(System.getenv("CLASSPATH")))
            check(apk.name == "base.apk" && apk.parentFile?.parent == "/data/app")
            val helper = java.io.File(apk.parentFile, "lib/arm64/libsbridge_gain.so")
            ProcessBuilder(helper.absolutePath).start()
        }.onFailure { android.util.Log.e("SBridgeGain", "Mixer helper unavailable", it) }.getOrNull()
    }
    private val setParameter = Class.forName("android.media.AudioSystem").getMethod("setParameters", String::class.java)
    private val active = AudioPlaybackConfiguration::class.java.getMethod("isActive")
    private val pid = AudioPlaybackConfiguration::class.java.getMethod("getClientPid")

    // Lint assumes a current OS here. This field is never read outside the single API 27 ROM.
    @android.annotation.SuppressLint("SoonBlockedPrivateApi")
    fun input(): AudioRecord {
        check(Build.VERSION.SDK_INT == 27 && matchesDevice()) { "Unsupported Hanofer audio firmware" }
        // This ROM drops VOICE_DOWNLINK in both public builders. Use the root process's call source.
        val attributes = AudioAttributes.Builder().build()
        AudioAttributes::class.java.getDeclaredField("mSource").apply {
            isAccessible = true
            setInt(attributes, MediaRecorder.AudioSource.VOICE_DOWNLINK)
        }
        val format = AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        return AudioRecord::class.java.getConstructor(AudioAttributes::class.java, AudioFormat::class.java,
            Integer.TYPE, Integer.TYPE).newInstance(attributes, format, 8192, 0)
    }

    @Suppress("DEPRECATION")
    fun output() = AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(RATE * 2 * 60 / 1000, AudioTrack.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)), AudioTrack.MODE_STREAM)

    private fun exclusive(playing: Boolean): Boolean {
        val players = manager.activePlaybackConfigurations.filter { active.invoke(it) == true }
        return if (!playing) players.isEmpty() else players.singleOrNull()?.let { pid.invoke(it) == Process.myPid() } == true
    }

    private fun mute(direction: String, value: Int, path: String = "BGS") {
        check(setParameter.invoke(null, "Set_${path}_${direction}_Mute=$value") == 0)
    }

    // The modem speech path is independent of the BGS track. Hold it across receiver reconnects.
    fun isolate() {
        check(manager.mode == AudioManager.MODE_IN_CALL)
        isolated = true
        mute("DL", 1, "SpeechCall")
        mute("UL", 1, "SpeechCall")
        lowerGain()
    }

    fun restore(): Boolean {
        if (!isolated) return true
        gainGuard?.let { guard ->
            runCatching { guard.outputStream.close() }
            // A slow mixer rollback must not prevent restoring the handset's speech path.
            if (runCatching { !guard.isAlive || guard.waitFor(150, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    .getOrDefault(false)) gainGuard = null
        }
        val mic = runCatching { mute("UL", 0, "SpeechCall") }
        val ear = runCatching { mute("DL", 0, "SpeechCall") }
        isolated = mic.isFailure || ear.isFailure || gainGuard != null
        return !isolated
    }

    fun start() {
        check(Process.myUid() == 0 && manager.mode == AudioManager.MODE_IN_CALL && exclusive(false))
        isolate()
        enabled = true
        mute("DL", 1)
        mute("UL", 0)
    }

    fun valid(checkPlayers: Boolean) = enabled && runCatching {
        manager.mode == AudioManager.MODE_IN_CALL && (!checkPlayers || exclusive(true))
    }.getOrDefault(false)

    fun stop() {
        if (!enabled) return
        repeat(3) {
            val ul = runCatching { mute("UL", 1) }
            val dl = runCatching { mute("DL", 0) }
            if (ul.isSuccess && dl.isSuccess) {
                enabled = false
                return
            }
        }
        android.util.Log.e("sbridge", "Failed to reset Hanofer modem mix")
    }
}
