package app.rekorder.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.rekorder.RecStatus
import app.rekorder.RecordingItem
import app.rekorder.RecordingState
import app.rekorder.Recordings
import app.rekorder.Share
import app.rekorder.formatTime
import app.rekorder.service.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onRecord: () -> Unit, onSettings: () -> Unit, onEdit: (String) -> Unit) {
    val context = LocalContext.current
    val status by RecordingState.status.collectAsState()
    val elapsed by RecordingState.elapsedMs.collectAsState()

    var recordings by remember { mutableStateOf<List<RecordingItem>>(emptyList()) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var toDelete by remember { mutableStateOf<RecordingItem?>(null) }
    var denied by remember { mutableStateOf(false) }

    // Liste neu laden, wenn die App wieder sichtbar wird oder sich der Aufnahmezustand ändert.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshKey++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(status, refreshKey) {
        recordings = withContext(Dispatchers.IO) { Recordings.list(context) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) {
            denied = false
            startRecording(context)
            onRecord()
        } else {
            denied = true
        }
    }

    fun onRecordTapped() {
        if (status != RecStatus.IDLE) {
            onRecord()
            return
        }
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startRecording(context)
            onRecord()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Rekorder") },
                actions = { TextButton(onClick = onSettings) { Text("Einstellungen") } },
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (status != RecStatus.IDLE) {
                item {
                    Card(
                        onClick = onRecord,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "● Aufnahme läuft · ${formatTime(elapsed)} · antippen zum Öffnen",
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }

            item {
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { onRecordTapped() },
                    modifier = Modifier.fillMaxWidth().height(72.dp),
                    colors = ButtonDefaults.buttonColors(),
                ) {
                    Text("Aufnehmen", style = MaterialTheme.typography.titleLarge)
                }
            }

            if (denied) {
                item {
                    Text(
                        "Ohne Mikrofon-Berechtigung kann nicht aufgenommen werden. " +
                            "Bitte in den Android-Einstellungen für Rekorder erlauben.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            item {
                Text(
                    "Aufnahmen (${recordings.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }

            if (recordings.isEmpty()) {
                item { Text("Noch keine Aufnahmen.", style = MaterialTheme.typography.bodyMedium) }
            }

            items(recordings, key = { it.file.name }) { item ->
                RecordingRow(
                    item = item,
                    onOpen = { onEdit(item.file.name) },
                    onShare = { Share.send(context, item.file) },
                    onDelete = { toDelete = item },
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    toDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Aufnahme löschen?") },
            text = { Text("\"${item.title}\" wird endgültig gelöscht.") },
            confirmButton = {
                TextButton(onClick = {
                    Recordings.delete(context, item.file)
                    toDelete = null
                    refreshKey++
                }) { Text("Löschen") }
            },
            dismissButton = {
                TextButton(onClick = { toDelete = null }) { Text("Abbrechen") }
            },
        )
    }
}

@Composable
private fun RecordingRow(
    item: RecordingItem,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            Text(
                "Länge ${formatTime(item.durationMs)} · ${sizeLabel(item.file.length())}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onOpen) { Text("Bearbeiten") }
                TextButton(onClick = onShare) { Text("Teilen") }
                TextButton(onClick = onDelete) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

private fun sizeLabel(bytes: Long): String =
    if (bytes >= 1024 * 1024) "%.1f MB".format(bytes / 1024.0 / 1024.0) else "${bytes / 1024} KB"

/** Startet den Aufnahmedienst (Vordergrund). Die Berechtigungen müssen vorher geprüft sein. */
private fun startRecording(context: Context) {
    ContextCompat.startForegroundService(context, RecordingService.intent(context, RecordingService.ACTION_START))
}

