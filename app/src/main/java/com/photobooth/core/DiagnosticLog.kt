package com.photobooth.core

import android.content.Context
import android.util.Log
import com.photobooth.core.PhotoboothLog.TAG
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Small persistent journal of hardware events (camera found/lost, connection failures and their diagnosis), kept in
 * files/logs/hardware.log so a problem met during an event can be read afterwards: logcat keeps only hours.
 * Read it with `adb shell run-as com.photobooth cat files/logs/hardware.log` (debug build) or from the admin panel.
 */
object DiagnosticLog {
    private const val MAX_BYTES = 512 * 1024L
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "diag-log").apply { isDaemon = true } }
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    @Volatile private var file: File? = null

    fun init(context: Context) {
        file = File(context.filesDir, "logs/hardware.log").also { it.parentFile?.mkdirs() }
    }

    /** Logs to logcat and appends to the journal (off the calling thread). */
    fun event(message: String) {
        Log.i(TAG, message)
        val f = file ?: return
        val line = "${stamp.format(Date())} $message\n"
        writer.execute {
            runCatching {
                if (f.length() > MAX_BYTES) f.renameTo(File(f.parentFile, f.name + ".1"))
                f.appendText(line)
            }
        }
    }

    fun tail(maxLines: Int = 200): List<String> = runCatching { file?.readLines()?.takeLast(maxLines) }.getOrNull().orEmpty()
}
