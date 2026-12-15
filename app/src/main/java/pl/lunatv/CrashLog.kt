package pl.lunatv

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Prosty dziennik diagnostyczny zapisywany na urzadzeniu (widoczny w menu > Diagnostyka). */
object CrashLog {
    private const val TAG = "LunaTV"
    private const val MAX_BYTES = 64 * 1024
    private var file: File? = null

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "diagnostics.log")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write("CRASH w wątku ${thread.name}: ${Log.getStackTraceString(error)}") }
            previous?.uncaughtException(thread, error)
        }
        write("Start aplikacji ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }

    @Synchronized
    fun write(message: String) {
        Log.w(TAG, message)
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) f.writeText(f.readText().takeLast(MAX_BYTES / 2))
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$ts $message\n")
        }
    }

    @Synchronized
    fun read(): String = runCatching { file?.readText() }.getOrNull().orEmpty().ifEmpty { "(brak wpisów)" }

    @Synchronized
    fun clear() {
        runCatching { file?.delete() }
    }
}
