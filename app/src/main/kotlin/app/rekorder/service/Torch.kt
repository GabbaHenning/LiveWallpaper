package app.rekorder.service

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/** Schaltet die Taschenlampe (Torch-Modus). Dafür ist keine Kamera-Berechtigung nötig. */
object Torch {
    fun set(context: Context, on: Boolean) {
        try {
            val cm = context.getSystemService(CameraManager::class.java) ?: return
            val id = cm.cameraIdList.firstOrNull { cid ->
                cm.getCameraCharacteristics(cid).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            cm.setTorchMode(id, on)
        } catch (e: CameraAccessException) {
            // Kamera gerade belegt oder nicht verfügbar: Blinken wird übersprungen.
        } catch (e: IllegalArgumentException) {
            // Kein Blitz vorhanden.
        }
    }
}
