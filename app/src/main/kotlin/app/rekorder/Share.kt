package app.rekorder

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Teilen über das System-Teilen-Menü: Bluetooth, Messenger, Cloud-Apps und Dateien-App.
 * Die App selbst braucht dafür keine Internet-Berechtigung.
 */
object Share {
    fun send(context: Context, file: File, mime: String = "audio/wav") {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Datei teilen"))
    }
}
