package app.rekorder

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Einfaches Fehlerprotokoll in einer Datei im privaten Speicher der App.
 * Java-Fehler werden mit vollem Stacktrace gespeichert. Native Abstürze (z. B. im Kamera-Treiber)
 * können nicht abgefangen werden, aber die letzten Schritte davor stehen im Protokoll.
 */
object AppLog {
    private const val NAME = "rekorder.log"
    private const val OLD_NAME = "rekorder.old.log"
    private const val MAX_BYTES = 300_000L

    @Volatile
    private var dir: File? = null
    private val lock = Any()

    fun init(context: Context) {
        if (dir == null) dir = File(context.filesDir, "logs").apply { mkdirs() }
    }

    fun file(): File? = dir?.let { File(it, NAME) }

    fun log(tag: String, msg: String) = write("I", tag, msg)

    fun error(tag: String, msg: String, t: Throwable? = null) {
        write("E", tag, if (t != null) "$msg\n${t.stackTraceToString()}" else msg)
    }

    private fun write(level: String, tag: String, msg: String) {
        val d = dir ?: return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        try {
            synchronized(lock) {
                val f = File(d, NAME)
                if (f.exists() && f.length() > MAX_BYTES) {
                    File(d, OLD_NAME).delete()
                    f.renameTo(File(d, OLD_NAME))
                }
                f.appendText("$stamp $level [$tag] $msg\n")
            }
        } catch (_: Exception) {
            // Protokollieren darf die App nie zum Absturz bringen.
        }
    }

    /** Schreibt beim Start Gerät und Android-Version ins Protokoll. */
    fun sessionStart() {
        log("APP", "Start: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
    }

    /** Fängt unbehandelte Java-Fehler ab, schreibt sie ins Protokoll und reicht sie dann weiter. */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            error("CRASH", "Unbehandelter Fehler im Thread ${thread.name}", e)
            previous?.uncaughtException(thread, e)
        }
    }

    /** Alte und neue Datei zusammen als eine Textdatei zum Teilen. */
    fun exportFile(): File? {
        val d = dir ?: return null
        val out = File(d, "rekorder-protokoll.txt")
        synchronized(lock) {
            out.writeText("")
            listOf(OLD_NAME, NAME).forEach { name ->
                val f = File(d, name)
                if (f.exists()) out.appendText(f.readText())
            }
        }
        return out
    }

    fun clear() {
        val d = dir ?: return
        synchronized(lock) {
            File(d, NAME).delete()
            File(d, OLD_NAME).delete()
        }
    }

    fun sizeKb(): Long {
        val d = dir ?: return 0
        return (File(d, NAME).length() + File(d, OLD_NAME).length()) / 1024
    }
}
