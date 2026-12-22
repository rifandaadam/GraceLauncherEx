package com.galaxyrio.gracelauncher.platform

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Lightweight diagnostics: logcat always, rolling file log in debuggable builds. */
internal object GestureDiag {
    private const val TAG = "GraceGesture"
    private const val FILE_NAME = "gesture_debug.log"
    private const val MAX_BYTES = 256 * 1024
    private val lock = Any()
    private val format = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US) }

    fun log(context: Context?, event: String) {
        val line = "${format.get()!!.format(Date())} $event"
        Log.i(TAG, line)
        append(context, line)
    }

    fun log(context: Context?, event: String, error: Throwable) {
        val line = "${format.get()!!.format(Date())} $event: ${error.javaClass.simpleName}: ${error.message}"
        Log.w(TAG, line, error)
        append(context, line + "\n" + stackTrace(error))
    }

    private fun append(context: Context?, text: String) {
        if (context == null) return
        val appContext = context.applicationContext ?: return
        if ((appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        runCatching {
            synchronized(lock) {
                val file = File(appContext.filesDir, FILE_NAME)
                if (file.length() > MAX_BYTES) {
                    val backup = File(appContext.filesDir, "$FILE_NAME.1")
                    backup.delete()
                    file.renameTo(backup)
                }
                file.appendText(text + "\n")
            }
        }
    }

    private fun stackTrace(error: Throwable): String {
        val writer = StringWriter()
        error.printStackTrace(PrintWriter(writer))
        return writer.toString().lineSequence().take(12).joinToString("\n")
    }
}
