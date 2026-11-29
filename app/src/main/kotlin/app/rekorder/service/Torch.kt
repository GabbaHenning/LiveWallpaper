package app.rekorder.service

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/**
 * Schaltet die Taschenlampe (Torch-Modus). Dafür ist keine Kamera-Berechtigung nötig.
 * Die Kamera-ID wird nur einmal ermittelt, damit nicht bei jedem Blinken die Kamera-Schnittstelle abgefragt wird.
 */
object Torch {
    @Volatile
    private var cachedId: String? = null

    fun set(context: Context, on: Boolean) {
        try {
            val cm = context.getSystemService(CameraManager::class.java) ?: return
            val id = cachedId ?: findTorchCamera(cm)?.also { cachedId = it } ?: return
            cm.setTorchMode(id, on)
        } catch (e: CameraAccessException) {
            app.rekorder.AppLog.error("TORCH", "Kamerazugriff fehlgeschlagen (on=$on)", e)
        } catch (e: IllegalArgumentException) {
            // Kein Blitz vorhanden.
        }
    }

    private fun findTorchCamera(cm: CameraManager): String? =
        cm.cameraIdList.firstOrNull { cid ->
            cm.getCameraCharacteristics(cid).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
}
