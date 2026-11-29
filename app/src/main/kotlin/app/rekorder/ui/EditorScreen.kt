package app.rekorder.ui

import android.media.MediaPlayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rekorder.Recordings
import app.rekorder.Share
import app.rekorder.dsp.AudioEdit
import app.rekorder.dsp.Denoiser
import app.rekorder.dsp.Wav
import app.rekorder.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val WAVE_BUCKETS = 400

/**
 * Bearbeitung einer Aufnahme. Änderungen landen zuerst in einer Arbeitskopie.
 * Erst "Speichern" übernimmt sie in die Aufnahme. "Rückgängig" geht einen Schritt zurück.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(fileName: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember(fileName) { Recordings.byName(context, fileName) }
    val workCopy = remember(fileName) { Recordings.workFile(context, file) }
    val undoCopy = remember(fileName) { Recordings.undoFile(context, file) }

    var sampleRate by remember { mutableIntStateOf(44100) }
    var samples by remember { mutableStateOf<ShortArray?>(null) }
    var peaks by remember { mutableStateOf(FloatArray(0)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var dirty by remember { mutableStateOf(false) }
    var canUndo by remember { mutableStateOf(false) }
    var showLeaveDialog by remember { mutableStateOf(false) }

    // Auswahl als Anteil der Gesamtlänge (0..1). selA < 0 bedeutet: keine Auswahl.
    var selA by remember { mutableFloatStateOf(-1f) }
    var selB by remember { mutableFloatStateOf(-1f) }
    var playhead by remember { mutableFloatStateOf(0f) }
    var noiseStrength by remember { mutableFloatStateOf(0.6f) }

    var isPlaying by remember { mutableStateOf(false) }
    var playerKey by remember { mutableIntStateOf(0) }
    var loadKey by remember { mutableIntStateOf(0) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    /** Aktuelle Quelle: Arbeitskopie, falls vorhanden, sonst die gespeicherte Aufnahme. */
    fun currentSource(): File = if (workCopy.exists()) workCopy else file

    // Laden beim Öffnen und nach Rückgängig / Verwerfen.
    LaunchedEffect(fileName, loadKey) {
        try {
            val data = withContext(Dispatchers.IO) { Wav.read(currentSource()) }
            sampleRate = data.sampleRate
            samples = data.samples
            peaks = withContext(Dispatchers.Default) { AudioEdit.waveform(data.samples, WAVE_BUCKETS) }
            dirty = workCopy.exists()
            canUndo = undoCopy.exists()
            selA = -1f
            selB = -1f
            playhead = 0f
            playerKey++
        } catch (e: Exception) {
            message = "Datei konnte nicht geöffnet werden: ${e.message}"
        }
    }

    // MediaPlayer auf die aktuelle Quelle. Wird nach jeder Änderung neu erstellt.
    DisposableEffect(playerKey) {
        val mp = try {
            MediaPlayer().apply {
                setDataSource(currentSource().absolutePath)
                prepare()
            }
        } catch (e: Exception) {
            null
        }
        player = mp
        onDispose {
            mp?.release()
            if (player === mp) player = null
        }
    }

    val total = samples?.size ?: 0
    val totalMs = if (sampleRate > 0) total * 1000L / sampleRate else 0L
    val hasSel = selA >= 0f && selB >= 0f && abs(selB - selA) > 0.002f
    val selFrom = if (hasSel) (min(selA, selB) * total).toInt() else 0
    val selTo = if (hasSel) (max(selA, selB) * total).toInt() else total

    // Wiedergabe: Position aktualisieren und bei Auswahlende anhalten.
    LaunchedEffect(isPlaying, playerKey) {
        while (isPlaying) {
            val mp = player ?: break
            val dur = max(mp.duration, 1)
            val pos = mp.currentPosition
            playhead = pos.toFloat() / dur
            if (hasSel && pos >= selTo * 1000L / sampleRate) {
                mp.pause()
                mp.seekTo((selFrom * 1000L / sampleRate).toInt())
                isPlaying = false
                break
            }
            if (!mp.isPlaying) {
                isPlaying = false
                break
            }
            delay(40)
        }
    }

    fun togglePlay() {
        val mp = player ?: return
        if (mp.isPlaying) {
            mp.pause()
            isPlaying = false
            return
        }
        if (sampleRate > 0) {
            val startMs = if (hasSel) (selFrom * 1000L / sampleRate).toInt() else 0
            val endMs = if (hasSel) (selTo * 1000L / sampleRate).toInt() else Int.MAX_VALUE
            val pos = mp.currentPosition
            if (pos < startMs || pos >= endMs - 50 || pos >= mp.duration - 50) mp.seekTo(startMs)
        }
        mp.start()
        isPlaying = true
    }

    /** Führt eine Bearbeitung in der Arbeitskopie aus. Vorher wird der bisherige Stand gesichert. */
    fun edit(label: String, op: (ShortArray, Int, Int) -> ShortArray) {
        val current = samples ?: return
        if (busy) return
        busy = true
        message = null
        isPlaying = false
        val from = selFrom
        val to = selTo
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    val out = op(current, from, to)
                    currentSource().copyTo(undoCopy, overwrite = true)
                    Wav.write(workCopy, sampleRate, out)
                    out
                }
                samples = result
                peaks = withContext(Dispatchers.Default) { AudioEdit.waveform(result, WAVE_BUCKETS) }
                selA = -1f
                selB = -1f
                playhead = 0f
                dirty = true
                canUndo = true
                playerKey++
                message = label
            } catch (e: Exception) {
                message = "Fehler: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun undo() {
        if (!undoCopy.exists() || busy) return
        busy = true
        isPlaying = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    undoCopy.copyTo(workCopy, overwrite = true)
                    undoCopy.delete()
                }
                message = "Letzte Änderung rückgängig gemacht"
                loadKey++
            } catch (e: Exception) {
                message = "Fehler: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    /** Übernimmt die Arbeitskopie in die Aufnahme. [after] wird danach aufgerufen. */
    fun save(after: (() -> Unit)? = null) {
        if (busy) return
        if (!workCopy.exists()) {
            after?.invoke()
            return
        }
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    workCopy.copyTo(file, overwrite = true)
                    workCopy.delete()
                    undoCopy.delete()
                }
                dirty = false
                canUndo = false
                message = "Gespeichert"
                after?.invoke()
            } catch (e: Exception) {
                message = "Speichern fehlgeschlagen: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    /** Verwirft alle nicht gespeicherten Änderungen. */
    fun discard(after: (() -> Unit)? = null) {
        if (busy) return
        scope.launch {
            withContext(Dispatchers.IO) {
                workCopy.delete()
                undoCopy.delete()
            }
            after?.invoke()
            if (after == null) loadKey++
        }
    }

    fun requestLeave() {
        if (dirty) showLeaveDialog = true else onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Recordings.title(file).ifBlank { "Bearbeiten" }) },
                navigationIcon = { TextButton(onClick = { requestLeave() }) { Text("Zurück") } },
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
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(8.dp)) {
                    Waveform(
                        peaks = peaks,
                        selA = selA,
                        selB = selB,
                        playhead = playhead,
                        onSeek = { f ->
                            selA = -1f
                            selB = -1f
                            playhead = f
                            player?.let { mp -> mp.seekTo((f * mp.duration).toInt()) }
                        },
                        onSelect = { a, b ->
                            selA = a
                            selB = b
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (hasSel) {
                            "Auswahl ${formatTime(selFrom * 1000L / sampleRate)} – ${formatTime(selTo * 1000L / sampleRate)} " +
                                "(${formatTime((selTo - selFrom) * 1000L / sampleRate)}) · Ränder zum Verschieben ziehen"
                        } else {
                            "Gesamte Aufnahme · ${formatTime(totalMs)}. Zum Auswählen über die Wellenform ziehen."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { togglePlay() }, enabled = player != null && !busy) {
                    Text(if (isPlaying) "Pause" else if (hasSel) "Auswahl abspielen" else "Abspielen")
                }
                OutlinedButton(onClick = { selA = -1f; selB = -1f }, enabled = hasSel && !busy) {
                    Text("Auswahl aufheben")
                }
            }

            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

            Button(
                onClick = { save() },
                enabled = dirty && !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (dirty) "Speichern" else "Gespeichert")
            }

            SectionHeader("Schneiden")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Auswahl behalten", enabled = hasSel && !busy, modifier = Modifier.weight(1f)) {
                    edit("Auswahl behalten") { s, a, b -> AudioEdit.keepRange(s, a, b) }
                }
                ActionButton("Auswahl löschen", enabled = hasSel && !busy, modifier = Modifier.weight(1f)) {
                    edit("Auswahl gelöscht") { s, a, b -> AudioEdit.removeRange(s, a, b) }
                }
            }

            SectionHeader("Lautstärke")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Leiser −3 dB", enabled = total > 0 && !busy, modifier = Modifier.weight(1f)) {
                    edit("Leiser gemacht") { s, a, b -> AudioEdit.gain(s, a, b, -3.0) }
                }
                ActionButton("Lauter +3 dB", enabled = total > 0 && !busy, modifier = Modifier.weight(1f)) {
                    edit("Lauter gemacht") { s, a, b -> AudioEdit.gain(s, a, b, 3.0) }
                }
            }
            ActionButton("Gesamte Aufnahme normalisieren (maximale Lautstärke ohne Übersteuerung)", enabled = total > 0 && !busy) {
                edit("Normalisiert") { s, _, _ -> AudioEdit.normalize(s) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Einblenden", enabled = total > 0 && !busy, modifier = Modifier.weight(1f)) {
                    edit("Eingeblendet") { s, a, b -> AudioEdit.fade(s, a, b, fadeIn = true) }
                }
                ActionButton("Ausblenden", enabled = total > 0 && !busy, modifier = Modifier.weight(1f)) {
                    edit("Ausgeblendet") { s, a, b -> AudioEdit.fade(s, a, b, fadeIn = false) }
                }
            }

            SectionHeader("Hintergrundgeräusche")
            Text(
                "Rauschprofil: die ausgewählte Stelle (z. B. eine stille Passage), sonst die ersten 0,5 s.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text("Stärke: ${(noiseStrength * 100).toInt()} %")
            Slider(value = noiseStrength, onValueChange = { noiseStrength = it }, valueRange = 0f..1f)
            ActionButton("Rauschen entfernen", enabled = total > 0 && !busy) {
                val strength = noiseStrength.toDouble()
                edit("Rauschen entfernt") { s, _, _ ->
                    // Rauschprofil: Auswahl, falls vorhanden, sonst die ersten 0,5 s.
                    val (nf, nt) = if (hasSel) Pair(selFrom, selTo) else Pair(0, min(s.size, sampleRate / 2))
                    Denoiser.reduce(s, nf, nt, strength)
                }
            }
            ActionButton("Rumpeln entfernen (Hochpass 100 Hz, gesamte Aufnahme)", enabled = total > 0 && !busy) {
                edit("Rumpeln gefiltert") { s, _, _ -> AudioEdit.highPass(s, 100.0, sampleRate) }
            }

            SectionHeader("Datei")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { undo() },
                    enabled = canUndo && !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("Rückgängig") }
                OutlinedButton(
                    onClick = { discard() },
                    enabled = dirty && !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("Verwerfen") }
            }
            Button(
                onClick = { Share.send(context, file) },
                enabled = !busy && !dirty,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (dirty) "Teilen (erst speichern)" else "Teilen")
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showLeaveDialog) {
        AlertDialog(
            onDismissRequest = { showLeaveDialog = false },
            title = { Text("Änderungen speichern?") },
            text = { Text("Deine Bearbeitung ist noch nicht gespeichert.") },
            confirmButton = {
                TextButton(onClick = {
                    showLeaveDialog = false
                    save(after = onBack)
                }) { Text("Speichern") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showLeaveDialog = false
                    discard(after = onBack)
                }) { Text("Verwerfen") }
            },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun ActionButton(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) {
        Text(label)
    }
}

/**
 * Wellenform mit Auswahl. Der Anfang und das Ende der Auswahl sind einzeln ziehbar:
 * Wer nahe an einem Rand anfasst, verschiebt nur diesen Rand. Sonst wird neu ausgewählt.
 */
@Composable
private fun Waveform(
    peaks: FloatArray,
    selA: Float,
    selB: Float,
    playhead: Float,
    onSeek: (Float) -> Unit,
    onSelect: (Float, Float) -> Unit,
) {
    val barColor = MaterialTheme.colorScheme.primary
    val dimColor = MaterialTheme.colorScheme.outlineVariant
    val selColor = MaterialTheme.colorScheme.primaryContainer
    val headColor = MaterialTheme.colorScheme.error

    // Aktuelle Werte für die Gesten, die beim ersten Composable-Aufbau gestartet werden.
    val latestA = rememberUpdatedState(selA)
    val latestB = rememberUpdatedState(selB)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
            .pointerInput(Unit) {
                detectTapGestures { o -> onSeek((o.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                // 0 = neue Auswahl, 1 = linker Rand, 2 = rechter Rand
                var mode = 0
                var fixed = 0f
                var anchor = 0f
                detectDragGestures(
                    onDragStart = { o ->
                        val x = (o.x / size.width).coerceIn(0f, 1f)
                        val a = latestA.value
                        val b = latestB.value
                        val lo = min(a, b)
                        val hi = max(a, b)
                        val tol = 24.dp.toPx() / size.width
                        val hasSel = a >= 0f && b >= 0f
                        when {
                            hasSel && abs(x - lo) < tol -> { mode = 1; fixed = hi }
                            hasSel && abs(x - hi) < tol -> { mode = 2; fixed = lo }
                            else -> { mode = 0; anchor = x; onSelect(x, x) }
                        }
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val x = (change.position.x / size.width).coerceIn(0f, 1f)
                        when (mode) {
                            1 -> onSelect(x, fixed)
                            2 -> onSelect(fixed, x)
                            else -> onSelect(anchor, x)
                        }
                    },
                )
            },
    ) {
        val w = size.width
        val h = size.height
        val mid = h / 2
        val hasSel = selA >= 0f && selB >= 0f
        val lo = min(selA, selB)
        val hi = max(selA, selB)

        if (hasSel) {
            drawRect(
                color = selColor,
                topLeft = Offset(lo * w, 0f),
                size = Size((hi - lo) * w, h),
            )
        }
        if (peaks.isNotEmpty()) {
            val barW = w / peaks.size
            for (i in peaks.indices) {
                val f = (i + 0.5f) / peaks.size
                val inSel = hasSel && f >= lo && f <= hi
                val amp = max(0.02f, peaks[i]) * mid * 0.95f
                drawRect(
                    color = if (inSel) barColor else dimColor,
                    topLeft = Offset(i * barW, mid - amp),
                    size = Size(max(1f, barW * 0.7f), amp * 2),
                )
            }
        }
        if (hasSel) {
            // Ränder sichtbar machen: Linie plus Griff oben und unten
            val handle = 3.dp.toPx()
            for (xPos in listOf(lo * w, hi * w)) {
                drawLine(barColor, Offset(xPos, 0f), Offset(xPos, h), strokeWidth = handle)
                drawCircle(barColor, radius = 7.dp.toPx(), center = Offset(xPos, 8.dp.toPx()))
                drawCircle(barColor, radius = 7.dp.toPx(), center = Offset(xPos, h - 8.dp.toPx()))
            }
        }
        val px = playhead.coerceIn(0f, 1f) * w
        drawRect(color = headColor, topLeft = Offset(px, 0f), size = Size(2.dp.toPx(), h))
    }
}
