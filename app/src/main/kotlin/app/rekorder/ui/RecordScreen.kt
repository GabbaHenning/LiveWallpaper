package app.rekorder.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rekorder.RecStatus
import app.rekorder.RecordingState
import app.rekorder.SettingsStore
import app.rekorder.formatTime
import app.rekorder.service.RecordingService
import kotlin.math.sqrt

/** Aufnahme-Bildschirm: Zeitanzeige, Pegel, Pause/Stopp und optional der Statusring. */
@Composable
fun RecordScreen(onFinished: (String) -> Unit) {
    val context = LocalContext.current
    val status by RecordingState.status.collectAsState()
    val elapsed by RecordingState.elapsedMs.collectAsState()
    val level by RecordingState.level.collectAsState()
    val finished by RecordingState.finished.collectAsState()
    val settings by SettingsStore.settings.collectAsState()

    // Bildschirm während der Aufnahme nicht abschalten.
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    // Nach dem Stoppen direkt zur Bearbeitung der fertigen Aufnahme.
    LaunchedEffect(finished) {
        finished?.let {
            RecordingState.consumeFinished()
            onFinished(it.name)
        }
    }

    val paused = status == RecStatus.PAUSED
    val idle = status == RecStatus.IDLE

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101010)),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = when (status) {
                    RecStatus.RECORDING -> "● REC"
                    RecStatus.PAUSED -> "PAUSE"
                    RecStatus.IDLE -> "Wird beendet…"
                },
                color = if (paused) Color(0xFFFFC107) else Color(0xFFEF5350),
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = formatTime(elapsed),
                color = Color.White,
                fontSize = 72.sp,
                fontWeight = FontWeight.Light,
            )
            Spacer(Modifier.height(24.dp))
            LevelBar(level)
            Spacer(Modifier.height(40.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton(
                    onClick = { context.startService(RecordingService.intent(context, RecordingService.ACTION_PAUSE_RESUME)) },
                    enabled = !idle,
                ) {
                    Text(if (paused) "Weiter" else "Pause")
                }
                Button(
                    onClick = { context.startService(RecordingService.intent(context, RecordingService.ACTION_STOP)) },
                    enabled = !idle,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                ) {
                    Text("Stopp")
                }
            }
        }

        if (settings.statusRing) {
            StatusRing(
                color = Color(settings.ringColor),
                sizeDp = settings.ringSizeDp.dp,
                topDp = settings.ringTopDp.dp,
                pulsing = status == RecStatus.RECORDING,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

@Composable
private fun LevelBar(level: Float) {
    // Wurzel macht leise Pegel besser sichtbar.
    val v = sqrt(level.coerceIn(0f, 1f))
    Canvas(modifier = Modifier.fillMaxWidth().height(14.dp)) {
        drawRoundRect(
            color = Color(0xFF333333),
            size = size,
            cornerRadius = CornerRadius(size.height / 2),
        )
        val w = size.width * v
        if (w > 0f) {
            drawRoundRect(
                color = if (v > 0.85f) Color(0xFFEF5350) else Color(0xFF66BB6A),
                size = Size(w, size.height),
                cornerRadius = CornerRadius(size.height / 2),
            )
        }
    }
}

/**
 * Pulsierender Ring am oberen Rand, dort wo die Frontkamera sitzt.
 * Er ist nur sichtbar, solange die App im Vordergrund ist.
 */
@Composable
fun StatusRing(
    color: Color,
    sizeDp: Dp,
    topDp: Dp,
    pulsing: Boolean,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "ring")
    val pulse by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulse",
    )
    val alpha = if (pulsing) pulse else 0.45f
    Canvas(
        modifier = modifier
            .padding(top = topDp)
            .size(sizeDp),
    ) {
        val stroke = size.minDimension * 0.12f
        drawCircle(
            color = color.copy(alpha = alpha),
            radius = size.minDimension / 2 - stroke / 2,
            style = Stroke(width = stroke),
        )
    }
}
