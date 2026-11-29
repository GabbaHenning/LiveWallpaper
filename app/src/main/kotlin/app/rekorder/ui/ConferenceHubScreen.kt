package app.rekorder.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rekorder.conference.ConferenceController

/** Konferenz-Hub: Raum erstellen (Master) oder per Beitritts-Link beitreten (QR-Scan folgt in Phase 3b). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConferenceHubScreen(onBack: () -> Unit, onEnterRoom: () -> Unit) {
    val message by ConferenceController.message.collectAsState()
    var uri by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Konferenz") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Zurück") } },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier.padding(pad).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Mehrere Geräte nehmen gleichzeitig auf und werden zu einer Datei gemischt " +
                    "(lokales WLAN, TLS mit Fingerabdruck-Pinning, max. 2 h)."
            )
            Button(
                onClick = { ConferenceController.createRoom(); onEnterRoom() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Raum erstellen (Master)")
            }
            OutlinedTextField(
                value = uri,
                onValueChange = { uri = it },
                label = { Text("Beitritts-Link (aus QR-Code)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    try {
                        ConferenceController.join(uri)
                        onEnterRoom()
                    } catch (e: Exception) {
                        error = e.message ?: e.javaClass.simpleName
                    }
                },
                enabled = uri.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Raum beitreten")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
