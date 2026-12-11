package com.mkilany.mg4nav

import android.app.Application
import android.content.Intent
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/** Shows the crash trace on screen (and saves it) so crashes can be diagnosed without ADB. */
class CrashApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try { Places.init(this) } catch (_: Throwable) {}
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
                val txt = "Thread: ${t.name}\n$sw"
                try { File(filesDir, "last_crash.txt").writeText(txt) } catch (_: Throwable) {}
                try { File("/sdcard/Download/mg4nav-crash.txt").writeText(txt) } catch (_: Throwable) {}
                val i = Intent(this, CrashActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra("trace", txt.take(30000))
                startActivity(i)
                Thread.sleep(1500)
            } catch (_: Throwable) {}
            if (prev != null) prev.uncaughtException(t, e) else { Process.killProcess(Process.myPid()) }
        }
    }
}
