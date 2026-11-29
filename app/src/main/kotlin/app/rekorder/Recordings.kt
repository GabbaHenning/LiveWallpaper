package app.rekorder

import android.content.Context
import app.rekorder.dsp.Wav
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecordingItem(val file: File, val durationMs: Long, val lastModified: Long) {
    val title: String get() = Recordings.title(file)
}

/** Verwaltung der Aufnahmen im privaten Speicher der App (nicht über andere Apps sichtbar). */
object Recordings {
    private const val DIR = "recordings"
    private const val UNDO_DIR = "undo"
    private const val PREFIX = "Aufnahme_"
    private const val STAMP = "yyyyMMdd_HHmmss"

    fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }

    fun undoDir(context: Context): File = File(context.filesDir, UNDO_DIR).apply { mkdirs() }

    /** Datei zu einem Namen aus der Navigation. Pfadtrennzeichen werden entfernt. */
    fun byName(context: Context, name: String): File =
        File(dir(context), name.substringAfterLast('/').substringAfterLast('\\'))

    /** Arbeitskopie einer Aufnahme: enthält Änderungen, die noch nicht gespeichert sind. */
    fun workDir(context: Context): File = File(context.filesDir, "work").apply { mkdirs() }

    fun workFile(context: Context, file: File): File = File(workDir(context), file.name)

    /** Sicherungskopie für "Rückgängig" (nur eine Stufe). */
    fun undoFile(context: Context, file: File): File = File(undoDir(context), file.name)

    fun newFile(context: Context): File {
        val stamp = SimpleDateFormat(STAMP, Locale.US).format(Date())
        var f = File(dir(context), "$PREFIX$stamp.wav")
        var i = 2
        while (f.exists()) {
            f = File(dir(context), "${PREFIX}${stamp}_$i.wav")
            i++
        }
        return f
    }

    fun list(context: Context): List<RecordingItem> =
        (dir(context).listFiles { f -> f.isFile && f.extension.equals("wav", ignoreCase = true) } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
            .map { f ->
                RecordingItem(
                    file = f,
                    durationMs = runCatching { Wav.info(f).durationMs }.getOrDefault(0L),
                    lastModified = f.lastModified(),
                )
            }

    /**
     * Benennt eine Aufnahme um. Liefert die neue Datei oder null, wenn der Name leer
     * oder schon vergeben ist. Arbeitskopie und Undo-Datei werden mitgenommen.
     */
    fun rename(context: Context, file: File, newBase: String): File? {
        val clean = newBase.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60)
        if (clean.isEmpty()) return null
        val target = File(file.parentFile, "$clean.wav")
        if (target.exists()) return null
        if (!file.renameTo(target)) return null
        workFile(context, file).takeIf { it.exists() }?.renameTo(workFile(context, target))
        undoFile(context, file).takeIf { it.exists() }?.renameTo(undoFile(context, target))
        return target
    }

    fun delete(context: Context, file: File) {
        file.delete()
        undoFile(context, file).delete()
        workFile(context, file).delete()
    }

    /** Anzeigetitel aus dem Dateinamen, z. B. "Aufnahme 29.11.2026 17:22". */
    fun title(file: File): String {
        val raw = file.nameWithoutExtension.removePrefix(PREFIX)
        return try {
            val date = SimpleDateFormat(STAMP, Locale.US).parse(raw.take(15))
            "Aufnahme " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(date!!)
        } catch (e: Exception) {
            file.nameWithoutExtension
        }
    }
}

/** Format für Zeitangaben, z. B. "03:07" oder "1:02:45". */
fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
