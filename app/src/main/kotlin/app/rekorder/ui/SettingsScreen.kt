package app.rekorder.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import app.rekorder.AppLog
import app.rekorder.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rekorder.RecorderSettings
import app.rekorder.SettingsStore

private val ringColors = listOf(
    0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047,
    0xFF00ACC1, 0xFF1E88E5, 0xFF8E24AA, 0xFFFFFFFF,
).map { it.toInt() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val s by SettingsStore.settings.collectAsState()

    fun update(transform: (RecorderSettings) -> RecorderSettings) =
        SettingsStore.update(context, transform)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Einstellungen") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Zurück") } },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle("Taschenlampe")
            SwitchRow(
                label = "Während der Aufnahme blinken",
                checked = s.torchBlink,
                onChange = { v -> update { it.copy(torchBlink = v) } },
            )
            if (s.torchBlink) {
                Text("Abstand zwischen zwei Blinks: ${"%.0f".format(s.torchIntervalSec)} s")
                Slider(
                    value = s.torchIntervalSec,
                    onValueChange = { v -> update { it.copy(torchIntervalSec = v) } },
                    valueRange = 1f..10f,
                    steps = 8,
                )
            }

            SectionTitle("Statusring (Frontkamera)")
            SwitchRow(
                label = "Farbigen Ring am oberen Rand zeigen",
                checked = s.statusRing,
                onChange = { v -> update { it.copy(statusRing = v) } },
            )
            if (s.statusRing) {
                Text("Farbe")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ringColors.forEach { c ->
                        val selected = c == s.ringColor
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable { update { it.copy(ringColor = c) } },
                        ) {
                            Canvas(Modifier.size(36.dp)) {
                                drawCircle(color = Color(c))
                                if (selected) {
                                    drawCircle(
                                        color = Color.Gray,
                                        radius = size.minDimension / 2 - 1f,
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 4f),
                                    )
                                }
                            }
                        }
                    }
                }
                Text("Größe: ${"%.0f".format(s.ringSizeDp)} dp")
                Slider(
                    value = s.ringSizeDp,
                    onValueChange = { v -> update { it.copy(ringSizeDp = v) } },
                    valueRange = 24f..140f,
                )
                Text("Abstand vom oberen Rand: ${"%.0f".format(s.ringTopDp)} dp")
                Slider(
                    value = s.ringTopDp,
                    onValueChange = { v -> update { it.copy(ringTopDp = v) } },
                    valueRange = 0f..120f,
                )
                Text(
                    "Der Ring ist sichtbar, solange die App geöffnet ist. " +
                        "Android erlaubt keinen Ring über anderen Apps oder bei gesperrtem Bildschirm.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            SectionTitle("Aufnahmequalität")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = s.sampleRate == 44100,
                    onClick = { update { it.copy(sampleRate = 44100) } },
                    label = { Text("44,1 kHz · Musik") },
                )
                FilterChip(
                    selected = s.sampleRate == 16000,
                    onClick = { update { it.copy(sampleRate = 16000) } },
                    label = { Text("16 kHz · Sprache, kleiner") },
                )
            }
            Text(
                "Gilt für neue Aufnahmen. 44,1 kHz braucht etwa 5 MB pro Minute, 16 kHz etwa 2 MB.",
                style = MaterialTheme.typography.bodySmall,
            )
            SectionTitle("Fehlerprotokoll")
            Text(
                "Speichert Ereignisse und Fehler, z. B. vor einem Absturz. " +
                    "Aktuell: ${AppLog.sizeKb()} KB",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        AppLog.exportFile()?.let { Share.send(context, it, mime = "text/plain") }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Protokoll teilen") }
                OutlinedButton(
                    onClick = { AppLog.clear() },
                    modifier = Modifier.weight(1f),
                ) { Text("Leeren") }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, modifier = Modifier.padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
