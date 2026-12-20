package app.sbridge.android

import java.util.concurrent.TimeUnit

internal enum class CellularCallProgress(val wire: Int) {
    WAITING(0), ANSWERED(1), UNAVAILABLE(2);

    companion object {
        private const val ACTIVE = 1
        private const val DIALING = 3
        private const val ALERTING = 4

        fun read(): CellularCallProgress = runCatching {
            val process = ProcessBuilder("/system/bin/dumpsys", "-t", "1", "telephony.registry")
                .redirectErrorStream(true).start()
            try {
                val progress = process.inputStream.bufferedReader().useLines(::parse)
                if (process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0) progress else UNAVAILABLE
            } finally {
                process.destroy()
            }
        }.getOrDefault(UNAVAILABLE)

        // shortcut: uses the shell's Android telephony dump while dialing. Switch to a system call-state callback if this format changes.
        internal fun parse(lines: Sequence<String>): CellularCallProgress {
            val states = lines.map { it.trim() }.filter { it.startsWith("mForegroundCallState=") }
                .mapNotNull { it.substringAfter('=').toIntOrNull() }.filter { it >= 0 }.toList()
            return when {
                states.isEmpty() -> UNAVAILABLE
                states.count { it == ACTIVE } == 1 && states.none { it == DIALING || it == ALERTING } -> ANSWERED
                else -> WAITING
            }
        }
    }
}
