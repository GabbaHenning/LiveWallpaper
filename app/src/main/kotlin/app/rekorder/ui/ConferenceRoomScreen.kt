package app.rekorder.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import app.rekorder.Recordings
import app.rekorder.conference.ConferenceController
import app.rekorder.conference.QrCode
import app.rekorder.formatTime
import kotlinx.coroutines.launch

/** Konferenzraum: QR/Link für Teilnehmer (Master), Teilnehmerliste, Start/Stopp, Ergebnis. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConferenceRoomScreen(onBack: () -> Unit, onOpenRecording: (String) -> Unit) {
    val role by ConferenceController.role.collectAsState()
    val status by ConferenceController.status.collectAsState()
    val info by ConferenceController.roomInfo.collectAsState()
    val participants by ConferenceController.participants.collectAsState()
    val elapsed by ConferenceController.elapsedMs.collectAsState()
    val result by ConferenceController.resultFile.collectAsState()
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Konferenzraum") },
                navigationIcon = {
                    TextButton(onClick = {
                        scope.launch {
                            ConferenceController.leave()
                            onBack()
                        }
                    }) { Text("Verlassen") }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            info?.let {
                Text("Raum: ${it.room}  •  Code: ${it.code}")
                if (role == ConferenceController.Role.MASTER) {
                    Image(
                        bitmap = QrCode.bitmap(it.toUri()).asImageBitmap(),
                        contentDescription = "QR-Code zum Beitreten",
                        modifier = Modifier.size(220.dp),
                    )
                    Text(it.toUri(), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("Teilnehmer: ${participants.size + 1} (dieses Gerät + ${participants.size})")
            participants.forEach { Text("• $it") }
            if (status == ConferenceController.Status.RECORDING) {
                Text(
                    "Aufnahme läuft: ${formatTime(elapsed)}  (max. 2 h)",
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            // Eine Aufnahme pro Raum: nach dem Mischen (result != null) gibt es keinen Start-Button mehr
            if (role == ConferenceController.Role.MASTER && result == null) {
                if (status == ConferenceController.Status.RECORDING) {
                    Button(
                        onClick = { scope.launch { ConferenceController.stopRecording() } },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Stopp & zu einer Datei mischen")
                    }
                } else {
                    Button(
                        onClick = { scope.launch { ConferenceController.startRecording() } },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Aufnahme starten")
                    }
                }
            }
            result?.let { f ->
                Text("Gemischt gespeichert: ${Recordings.title(f)}")
                Button(onClick = { onOpenRecording(f.name) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Im Editor öffnen")
                }
            }
        }
    }
}
