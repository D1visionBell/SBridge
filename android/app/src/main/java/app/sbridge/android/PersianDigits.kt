package app.sbridge.android

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** No microphone permission or network input. Only the bounded SIM reply from an explicit test. */
internal object PersianDigits {
    private const val ORIGINAL = "vosk-model-small-fa-0.42"
    private const val NAME = "vosk-fa-digits-0.42-v1"
    private const val GRAMMAR = """["صفر","یک","دو","سه","چهار","پنج","شش","هفت","هشت","نه","یه","[unk]"]"""
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private var release: ScheduledFuture<*>? = null
    private var model: Model? = null

    private fun directory(context: Context): File {
        val dir = File(context.noBackupFilesDir, NAME)
        if (dir.isDirectory) return dir
        val tmp = File(context.noBackupFilesDir, "$NAME.tmp")
        try {
            ZipInputStream(context.assets.open("$NAME.zip").buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    require(entry.name.startsWith("$ORIGINAL/"))
                    val file = File(tmp, entry.name.substringAfter('/'))
                    require(file.canonicalPath.startsWith(tmp.canonicalPath + File.separator))
                    file.parentFile?.mkdirs()
                    file.outputStream().buffered().use { zip.copyTo(it) }
                }
            }
            check(tmp.renameTo(dir))
            return dir
        } finally {
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    private fun load(context: Context): Model {
        release?.cancel(false)
        release = worker.schedule({
            model?.close()
            model = null
        }, 60, TimeUnit.SECONDS)
        return model ?: run {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            Model(directory(context).absolutePath).also {
                model = it
                // Only retire the previous extracted model after its replacement opened successfully.
                File(context.noBackupFilesDir, ORIGINAL).takeIf { old -> old.isDirectory }?.deleteRecursively()
            }
        }
    }

    fun prepare(context: Context) {
        worker.execute { runCatching { load(context) }.onFailure(::report) }
    }

    private fun report(error: Throwable) {
        Log.w("SBridgeRelay", "Number recognizer unavailable: ${error.javaClass.simpleName}")
    }

    fun recognize(context: Context, reply: ByteArray, current: () -> Boolean, done: (Int?, Boolean) -> Unit) {
        worker.execute {
            try {
                if (!current()) return@execute
                val result = runCatching { decode(load(context), reply) }.onFailure(::report)
                if (current()) done(result.getOrNull(), result.isSuccess)
            } finally {
                reply.fill(0)
            }
        }
    }

    private fun decode(model: Model, reply: ByteArray): Int? {
        val frame = ByteArray(AudioBridge.FRAME_BYTES)
        val converter = checkNotNull(TelephonyPcm.converter(16000, false, frame.size))
        val data = ByteArray(reply.size / 3 + 32000) // 200 ms leading and 800 ms trailing silence
        try {
            var offset = 6400
            for (i in reply.indices step frame.size) {
                reply.copyInto(frame, 0, i, i + frame.size)
                val downsampled = converter.convert(frame)
                downsampled.copyInto(data, offset)
                offset += downsampled.size
            }
            Recognizer(model, 16000f, GRAMMAR).use { recognizer ->
                recognizer.setWords(true)
                recognizer.acceptWaveForm(data, data.size)
                val words = JSONObject(recognizer.finalResult).optJSONArray("result") ?: return null
                if (words.length() != 2) return null
                var pair = 0
                for (i in 0..1) {
                    val item = words.getJSONObject(i)
                    val value = digit(item.optString("word"), item.optDouble("conf"),
                        item.optDouble("end") - item.optDouble("start")) ?: return null
                    pair = pair * 10 + value
                }
                return pair
            }
        } finally {
            frame.fill(0)
            data.fill(0)
        }
    }

    private val names = listOf("صفر", "یک", "دو", "سه", "چهار", "پنج", "شش", "هفت", "هشت", "نه")
    internal fun digit(word: String, confidence: Double, duration: Double): Int? {
        if (confidence !in 0.8..1.0 || duration !in 0.09..2.0) return null
        return if (word == "یه") 1 else names.indexOf(word).takeIf { it >= 0 }
    }
}
