@file:OptIn(ExperimentalMaterial3Api::class)

package com.riffley.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riffley.app.audio.Transport
import com.riffley.app.data.SongSettings
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.Surface
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.max
import kotlin.math.roundToInt

private val TIME_SIGNATURES = listOf(2 to "2/4", 3 to "3/4", 4 to "4/4", 5 to "5/4", 6 to "6/8", 7 to "7/8")
private val COUNT_INS = listOf(0 to "Off", 1 to "1 bar", 2 to "2 bars")
private val RECORD_LENGTHS = listOf(0 to "Until Stop", 4 to "4 bars", 8 to "8 bars", 16 to "16 bars")

@Composable
fun RecorderScreen(viewModel: RiffleyViewModel, onAskMic: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val busy = state.transport != Transport.Idle
    val locked = busy && state.transport != Transport.ClickOnly

    // Keep the screen awake while the metronome or a take is running.
    val view = LocalView.current
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.dismissMessage()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Header()
            if (state.engineReady && !state.micReady) MicCard(onAskMic)
            MetronomeCard(state, onClick = viewModel::onMetronomePressed)
            TempoCard(
                settings = state.settings,
                locked = locked,
                onNudge = viewModel::nudgeBpm,
                onBpm = viewModel::setBpm,
                onTap = { viewModel.tapTempo(System.currentTimeMillis()) },
                onBeats = viewModel::setBeatsPerBar,
                onCountIn = viewModel::setCountInBars,
                onRecordBars = viewModel::setRecordBars,
            )
            TrackLane(
                state,
                onDelete = viewModel::deleteTake,
                onMicGain = viewModel::setMicGain,
                onTrimAt = viewModel::trimAt,
                onUndoTrim = viewModel::undoTrim,
            )
            TransportRow(state, onRecord = viewModel::onRecordPressed, onPlay = viewModel::onPlayPressed)
            HumTestCard(
                state = state,
                onRecord = viewModel::onHumRecordPressed,
                onChange = viewModel::updateHum,
                onGuessKey = viewModel::guessKey,
                onDelete = viewModel::deleteHum,
            )
            ClickSettingsCard(
                settings = state.settings,
                onVolume = viewModel::setClickVolume,
                onClickWhileRecording = viewModel::setClickWhileRecording,
                onClickWhilePlaying = viewModel::setClickWhilePlaying,
                onLatency = viewModel::setLatencyOffset,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Header() {
    Column {
        Text("Riffley", fontSize = 28.sp, fontWeight = FontWeight.Black, color = Accent)
        Text("Song 1  ·  start with your guitar", color = TextDim, fontSize = 14.sp)
    }
}

@Composable
private fun MicCard(onAskMic: () -> Unit) {
    val context = LocalContext.current
    RCard {
        Text("Riffley needs the microphone to record your guitar.", fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAskMic) { Text("Allow microphone") }
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                )
            }) { Text("Open settings") }
        }
    }
}

// ---------------------------------------------------------------- metronome

@Composable
private fun MetronomeCard(state: RecorderUiState, onClick: () -> Unit) {
    // Flash the card on every beat, brighter on beat 1.
    val flash = remember { Animatable(0f) }
    LaunchedEffect(state.beatCounter) {
        if (state.beatCounter >= 0 && state.transport != Transport.Idle) {
            flash.snapTo(1f)
            flash.animateTo(0f, tween(durationMillis = 280))
        }
    }
    val flashColor = if (state.beatInBar == 0) Accent else Beat
    val background = lerp(Surface, flashColor, flash.value * 0.35f)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = state.transport == Transport.Idle || state.transport == Transport.ClickOnly, onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MetronomeHeadline(state)
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            ) {
                val beats = state.settings.beatsPerBar
                for (i in 0 until beats) {
                    BeatDot(lit = i == state.beatInBar && state.transport != Transport.Idle, accent = i == 0)
                }
            }
        }
    }
}

@Composable
private fun MetronomeHeadline(state: RecorderUiState) {
    when (state.transport) {
        Transport.CountIn -> {
            Text("Get ready", color = TextDim, fontSize = 14.sp)
            Text(
                if (state.countInLeft > 0) "${state.countInLeft}" else "",
                fontSize = 64.sp,
                fontWeight = FontWeight.Black,
                color = Accent,
            )
        }
        Transport.Recording -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(RecordRed))
                Spacer(Modifier.width(8.dp))
                Text("Recording  ${formatTime(state.positionSeconds)}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Text(barLabel(state.bar), fontSize = 40.sp, fontWeight = FontWeight.Black)
        }
        Transport.Playing -> {
            Text("Playing  ${formatTime(state.positionSeconds)}", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Beat)
            Text(barLabel(state.bar), fontSize = 40.sp, fontWeight = FontWeight.Black)
        }
        Transport.ClickOnly -> {
            Text("Click on", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Tap to stop", color = TextDim, fontSize = 14.sp)
        }
        Transport.Idle -> {
            Text("${state.settings.bpm} BPM", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Tap here to hear the click", color = TextDim, fontSize = 14.sp)
        }
    }
}

private fun barLabel(bar: Int) = if (bar > 0) "Bar $bar" else " "

@Composable
private fun BeatDot(lit: Boolean, accent: Boolean) {
    val onColor = if (accent) Accent else Beat
    val color by animateColorAsState(if (lit) onColor else SurfaceHigh, tween(60), label = "beat")
    val scale by animateFloatAsState(if (lit) 1.15f else 0.85f, tween(60), label = "beatScale")
    Box(
        Modifier
            .size(if (accent) 40.dp else 34.dp)
            .scale(scale)
            .clip(CircleShape)
            .background(color)
    )
}

// ---------------------------------------------------------------- tempo

@Composable
private fun TempoCard(
    settings: SongSettings,
    locked: Boolean,
    onNudge: (Int) -> Unit,
    onBpm: (Int) -> Unit,
    onTap: () -> Unit,
    onBeats: (Int) -> Unit,
    onCountIn: (Int) -> Unit,
    onRecordBars: (Int) -> Unit,
) {
    RCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = { onNudge(-1) }, enabled = !locked) { Text("−", fontSize = 22.sp) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${settings.bpm}", fontSize = 44.sp, fontWeight = FontWeight.Black)
                Text("BPM", color = TextDim, fontSize = 12.sp)
            }
            FilledTonalButton(onClick = { onNudge(1) }, enabled = !locked) { Text("+", fontSize = 22.sp) }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onTap, enabled = !locked) { Text("Tap") }
        }
        Slider(
            value = settings.bpm.toFloat(),
            onValueChange = { onBpm(it.roundToInt()) },
            valueRange = 40f..240f,
            enabled = !locked,
        )
        Label("Time signature")
        ChipRow(TIME_SIGNATURES, settings.beatsPerBar, !locked, onBeats)
        Spacer(Modifier.height(4.dp))
        Label("Count-in")
        ChipRow(COUNT_INS, settings.countInBars, !locked, onCountIn)
        Spacer(Modifier.height(4.dp))
        Label("Record")
        ChipRow(RECORD_LENGTHS, settings.recordBars, !locked, onRecordBars)
    }
}

@Composable
private fun ChipRow(options: List<Pair<Int, String>>, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((value, label) in options) {
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text(label) },
                enabled = enabled,
            )
        }
    }
}

// ---------------------------------------------------------------- track lane

@Composable
private fun TrackLane(
    state: RecorderUiState,
    onDelete: () -> Unit,
    onMicGain: (Int) -> Unit,
    onTrimAt: (Double) -> Unit,
    onUndoTrim: () -> Unit,
) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val take = state.take
    val recording = state.transport == Transport.Recording && state.recordingTrack == GUITAR_TRACK
    RCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(Accent),
                contentAlignment = Alignment.Center,
            ) { Text("1", fontWeight = FontWeight.Black, color = Color.Black) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Guitar", fontWeight = FontWeight.Bold)
                Text(
                    when {
                        recording -> "Recording through the phone mic"
                        take.hasAudio -> "Take  ${formatTime(take.trimSeconds ?: take.seconds)}  ·  ${barCount(state)}"
                        else -> "Phone mic  ·  no headphones needed"
                    },
                    color = TextDim,
                    fontSize = 12.sp,
                )
            }
            if (take.hasAudio && state.transport == Transport.Idle) {
                TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
            }
        }
        Spacer(Modifier.height(10.dp))
        Waveform(state, onTrimAt = onTrimAt)
        if (take.hasAudio && !recording) {
            val trim = take.trimSeconds
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        trim == null -> "Drag on the waveform to cut the end at a bar line"
                        take.autoTrimmed -> "Cut the silence at the end, after bar ${barOf(state, trim)}"
                        else -> "Cut after bar ${barOf(state, trim)}. Drag to move it."
                    },
                    color = TextDim,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                if (trim != null) TextButton(onClick = onUndoTrim) { Text("Undo cut") }
            }
        } else {
            Spacer(Modifier.height(10.dp))
        }
        InputMeter(state.inputLevel, state.micReady)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mic boost", color = TextDim, fontSize = 12.sp, modifier = Modifier.width(72.dp))
            Slider(
                value = state.settings.micGainDb.toFloat(),
                onValueChange = { onMicGain(it.roundToInt()) },
                valueRange = 0f..30f,
                modifier = Modifier.weight(1f),
            )
            Text("+${state.settings.micGainDb} dB", fontSize = 12.sp, modifier = Modifier.width(52.dp))
        }
        Text(
            "Play loud and set it so the meter gets near the end but doesn't say \"Too loud\".",
            color = TextDim,
            fontSize = 12.sp,
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this take?") },
            text = { Text("The guitar recording will be gone for good.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

private fun barSecondsOf(state: RecorderUiState) = state.settings.beatsPerBar * 60.0 / state.settings.bpm

private fun barOf(state: RecorderUiState, seconds: Double) = (seconds / barSecondsOf(state)).roundToInt()

private fun barCount(state: RecorderUiState): String {
    val seconds = state.take.trimSeconds ?: state.take.seconds
    val bars = seconds / barSecondsOf(state)
    val whole = bars.roundToInt()
    return if (kotlin.math.abs(bars - whole) < 0.02) "$whole bars" else "%.1f bars".format(bars)
}

@Composable
private fun Waveform(state: RecorderUiState, onTrimAt: (Double) -> Unit) {
    val take = state.take
    val barSeconds = barSecondsOf(state)
    val canTrim = take.hasAudio && !take.live && state.transport != Transport.Recording
    val currentTake by rememberUpdatedState(take)
    val currentOnTrim by rememberUpdatedState(onTrimAt)
    Box(
        Modifier
            .fillMaxWidth()
            .height(96.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceHigh)
            .pointerInput(canTrim) {
                if (!canTrim) return@pointerInput
                // Drag (or tap) to set where the take ends; it snaps to the nearest bar line.
                detectHorizontalDragGestures { change, _ ->
                    val seconds = change.position.x / size.width * currentTake.seconds
                    currentOnTrim(seconds)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (take.peaks.isEmpty()) {
            Text("Your guitar take will appear here", color = TextDim, fontSize = 13.sp)
        }
        Canvas(Modifier.fillMaxSize()) {
            // While recording, the view grows from a 16-second window.
            val totalSeconds = if (take.live) max(take.seconds, 16.0) else max(take.seconds, 0.001)
            val pxPerSecond = size.width / totalSeconds.toFloat()

            // Bar lines, so the take reads against the grid (bars 1, 5, 9... stronger).
            if (take.hasAudio) {
                var bar = 0
                var t = 0.0
                while (t <= totalSeconds) {
                    val x = (t * pxPerSecond).toFloat()
                    val strong = bar % 4 == 0
                    drawLine(
                        color = Color.White.copy(alpha = if (strong) 0.18f else 0.07f),
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = if (strong) 2f else 1f,
                    )
                    bar++
                    t = bar * barSeconds
                }
            }

            val n = take.peaks.size
            if (n > 0) {
                val bucketSeconds = take.seconds / n
                val mid = size.height / 2f
                val color = if (take.live) RecordRed else Accent
                val step = max(1, (n / size.width).toInt()) // at most one bar per pixel
                var i = 0
                while (i < n) {
                    var peak = 0f
                    for (j in i until minOf(n, i + step)) peak = max(peak, take.peaks[j])
                    val x = (i * bucketSeconds * pxPerSecond).toFloat()
                    val h = (peak.coerceIn(0f, 1f) * (size.height * 0.48f)).coerceAtLeast(1f)
                    drawRect(
                        color = color,
                        topLeft = Offset(x, mid - h),
                        size = Size(max(1f, (step * bucketSeconds * pxPerSecond).toFloat() - 0.5f), h * 2),
                    )
                    i += step
                }
            }

            // The part cut off is dimmed, with a handle at the cut.
            val trim = take.trimSeconds
            if (trim != null && !take.live) {
                val x = (trim * pxPerSecond).toFloat()
                drawRect(Color.Black.copy(alpha = 0.55f), topLeft = Offset(x, 0f), size = Size(size.width - x, size.height))
                drawLine(Accent, Offset(x, 0f), Offset(x, size.height), strokeWidth = 5f)
                drawCircle(Accent, radius = 9f, center = Offset(x, size.height / 2f))
            }

            if (state.transport == Transport.Playing && take.hasAudio) {
                val x = (state.positionSeconds * pxPerSecond).toFloat().coerceAtMost(size.width)
                drawLine(Beat, Offset(x, 0f), Offset(x, size.height), strokeWidth = 4f)
            }
        }
    }
}

@Composable
private fun InputMeter(level: Float, micReady: Boolean) {
    val clipped = level >= 0.98f
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (clipped) "Too loud" else "Mic", color = if (clipped) RecordRed else TextDim, fontSize = 12.sp,
            modifier = Modifier.width(56.dp))
        Box(
            Modifier
                .weight(1f)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(SurfaceHigh)
        ) {
            if (micReady) {
                Box(
                    Modifier
                        .fillMaxWidth(level.coerceIn(0f, 1f))
                        .height(6.dp)
                        .background(if (clipped) RecordRed else if (level > 0.7f) Accent else Beat)
                )
            }
        }
    }
}

// ---------------------------------------------------------------- transport

@Composable
private fun TransportRow(state: RecorderUiState, onRecord: () -> Unit, onPlay: () -> Unit) {
    val recordingOrCounting = state.transport == Transport.Recording || state.transport == Transport.CountIn
    val playing = state.transport == Transport.Playing
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        RoundButton(
            label = if (recordingOrCounting) "Stop" else if (state.take.hasAudio) "Record again" else "Record",
            color = RecordRed,
            enabled = !playing,
            onClick = onRecord,
        ) {
            if (recordingOrCounting) StopSquare() else Box(Modifier.size(26.dp).clip(CircleShape).background(Color.White))
        }
        RoundButton(
            label = if (playing) "Stop" else "Play",
            color = Beat,
            enabled = state.take.hasAudio && !recordingOrCounting,
            onClick = onPlay,
        ) {
            if (playing) StopSquare() else Icon(Icons.Filled.PlayArrow, contentDescription = null,
                tint = Color.Black, modifier = Modifier.size(40.dp))
        }
    }
}

@Composable
private fun StopSquare() {
    Box(Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)).background(Color.White))
}

@Composable
private fun RoundButton(
    label: String,
    color: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(if (enabled) color else SurfaceHigh)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { content() }
        Spacer(Modifier.height(6.dp))
        Text(label, color = if (enabled) MaterialTheme.colorScheme.onBackground else TextDim, fontSize = 13.sp)
    }
}

// ---------------------------------------------------------------- settings

@Composable
private fun ClickSettingsCard(
    settings: SongSettings,
    onVolume: (Float) -> Unit,
    onClickWhileRecording: (Boolean) -> Unit,
    onClickWhilePlaying: (Boolean) -> Unit,
    onLatency: (Int) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    RCard {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Click and timing", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(if (open) "Hide" else "Show", color = Accent)
        }
        if (open) {
            Spacer(Modifier.height(8.dp))
            Label("Click volume")
            Slider(value = settings.clickVolume, onValueChange = onVolume, valueRange = 0f..1f)
            SwitchRow(
                title = "Click while recording",
                caption = "Leave this off unless you wear headphones, or the mic will record the click. " +
                    "The lights still show every beat.",
                checked = settings.clickWhileRecording,
                onChange = onClickWhileRecording,
            )
            SwitchRow(
                title = "Click during playback",
                caption = null,
                checked = settings.clickWhilePlaying,
                onChange = onClickWhilePlaying,
            )
            Spacer(Modifier.height(8.dp))
            Label("Sync adjust: ${if (settings.latencyOffsetMs > 0) "+" else ""}${settings.latencyOffsetMs} ms")
            Slider(
                value = settings.latencyOffsetMs.toFloat(),
                onValueChange = { onLatency((it / 5f).roundToInt() * 5) },
                valueRange = -100f..200f,
            )
            Text(
                "Riffley measures your phone's delay and lines takes up with the beat. " +
                    "If takes still sound late against the click, move this to the right.",
                color = TextDim,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
internal fun SwitchRow(title: String, caption: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            if (caption != null) Text(caption, color = TextDim, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---------------------------------------------------------------- bits

@Composable
internal fun RCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Surface),
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
internal fun Label(text: String) {
    Text(text, color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
}

internal fun formatTime(seconds: Double): String {
    val total = seconds.toInt()
    return "%d:%02d".format(total / 60, total % 60)
}
