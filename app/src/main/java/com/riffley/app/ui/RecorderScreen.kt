@file:OptIn(ExperimentalMaterial3Api::class)

package com.riffley.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.CutHandle
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import com.riffley.app.data.Sound
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import com.riffley.app.audio.Transport
import com.riffley.app.data.Lane
import com.riffley.app.data.TrackFx
import com.riffley.app.data.SongSettings
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.Surface
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

private val TIME_SIGNATURES = listOf(2 to "2/4", 3 to "3/4", 4 to "4/4", 5 to "5/4", 6 to "6/8", 7 to "7/8")
private val COUNT_INS = listOf(0 to "Off", 1 to "1 bar", 2 to "2 bars")
private val RECORD_LENGTHS = listOf(0 to "Until Stop", 4 to "4 bars", 8 to "8 bars", 16 to "16 bars")

@Composable
fun RecorderScreen(state: RecorderUiState, actions: RecorderActions, onAskMic: () -> Unit) {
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
            actions.dismissMessage()
        }
    }

    // The finder owns playback and its own Stop button while the pads are open.
    if (state.drums.finderOpen) {
        androidx.activity.compose.BackHandler(onBack = actions::closeDrumFinder)
        Scaffold(
            containerColor = Background,
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Spacing.l)) {
                DrumCard(state, actions)
            }
        }
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        // Keep the visual click in view even when recording from further down the page.
        topBar = {
            if (locked) {
                Box(Modifier.statusBarsPadding().padding(horizontal = Spacing.xl)) {
                    MetronomeCard(state, onClick = actions::onMetronomePressed)
                }
            }
        },
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().background(Background).navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.transport == Transport.Idle) {
                    state.undoLabel?.let { label ->
                        TextButton(onClick = actions::undo) { Text(label) }
                    }
                }
                TransportRow(
                    state,
                    onRecord = actions::onRecordPressed,
                    onPlay = actions::onPlayPressed,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            // Leave room below the tracks rather than stretching both gaps around the beat lights.
            // Taller content can still use the entire viewport before it needs to scroll.
            val minimumContentHeight = maxHeight * 0.8f
            // The instrument track whose card is open (HumUiState.index), -1 for none.
            var openPart by rememberSaveable { mutableIntStateOf(-1) }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = minimumContentHeight).padding(horizontal = Spacing.xxl, vertical = Spacing.xl),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Header(state, actions)
                        if (!state.tuner.open && state.transport == Transport.Idle) {
                            TextButton(onClick = actions::openTuner, enabled = state.micReady) { Text("Tuner & tuning") }
                        }
                    }
                    IdeaButtons(state, actions)
                    if (state.ideas.listOpen) IdeasCard(state, actions)
                    if (state.tuner.open) TunerCard(state, actions)
                    TempoCard(
                        settings = state.settings,
                        locked = locked,
                        onNudge = actions::nudgeBpm,
                        onBpm = actions::setBpm,
                        onTap = { actions.tapTempo(System.currentTimeMillis()) },
                        onBeats = actions::setBeatsPerBar,
                        onCountIn = actions::setCountInBars,
                        onRecordBars = actions::setRecordBars,
                    ) {
                        ClickSettingsCard(
                            settings = state.settings,
                            onVolume = actions::setClickVolume,
                            onClickWhileRecording = actions::setClickWhileRecording,
                            onClickWhilePlaying = actions::setClickWhilePlaying,
                            onLatency = actions::setLatencyOffset,
                        )
                    }
                    if (state.engineReady && !state.micReady) MicCard(onAskMic)
                }
                if (!locked) MetronomeCard(state, onClick = actions::onMetronomePressed)
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    TrackLane(
                        state,
                        onMute = actions::toggleMute,
                        onSolo = actions::toggleSolo,
                        onVolume = actions::setVolume,
                        onFx = actions::setEffects,
                        onResetFx = actions::resetEffects,
                        onDelete = actions::deleteTake,
                        onDeleteBars = actions::deleteBars,
                        onMicGain = actions::setMicGain,
                        onTrimAt = actions::trimAt,
                        onUndoTrim = actions::undoTrim,
                        onArm = actions::arm,
                    )
                    BarsCard(state, actions)
                    ChordCard(state, actions)
                    if (state.drums.chosen != null) DrumCard(state, actions)
                    // Instrument tracks, each named after its sound ("Bass", "Piano 2"),
                    // with M, S and the record-arm dot in its header like the other tracks.
                    // One track's card is open at a time.
                    val names = state.partNames
                    for (hum in state.parts) key(hum.index) {
                        val i = hum.index
                        val open = openPart == i
                        val hasContent = hum.hasContent
                        TrackHeading(
                            state, hum.lane, names[i] ?: hum.settings.sound.label, Instrument.Melody, open,
                            {
                                openPart = if (open) -1 else i
                                // Closing an empty track drops it: record goes back to guitar.
                                if (open && !hasContent) actions.removeEmptyPart(i)
                            },
                            onMute = actions::toggleMute, onSolo = actions::toggleSolo, mixButtons = hasContent,
                            armed = state.armed == hum.lane, onArm = { actions.arm(hum.lane) },
                        ) {
                            if (hasContent) MelodyStrip(state, hum)
                            else Text("Hum it", color = TextDim, fontSize = FontSizes.small)
                        }
                        // Shown whether or not the card is open: you see your hum as you go.
                        if (state.recordingPart == i) {
                            LiveHumRoll(state, hum)
                            Spacer(Modifier.height(Spacing.ml))
                        }
                        if (open) {
                            HumTestCard(
                                state = state,
                                hum = hum,
                                onChange = { change -> actions.updateHum(i, change) },
                                onGuessKey = { actions.guessKey(i) },
                                onDelete = { actions.deleteHum(i) },
                                onCancel = {
                                    openPart = -1
                                    actions.removeEmptyPart(i)
                                },
                                onVolume = actions::setVolume,
                                onFx = actions::setEffects,
                                onResetFx = actions::resetEffects,
                                onEditNote = { n, note -> actions.editNote(i, n, note) },
                                onDeleteNote = { n -> actions.deleteNote(i, n) },
                                onQuantize = { beats -> actions.quantizeNotes(i, beats) },
                            )
                        }
                    }
                    if (state.transport == Transport.Idle) {
                        AddTrackButton(
                            state,
                            onDrums = actions::openDrumFinder,
                            onMelody = { sound ->
                                // A new instrument track, armed so Record hums onto it.
                                val part = actions.addPart(sound)
                                if (part >= 0) openPart = part
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(state: RecorderUiState, actions: RecorderActions) {
    Column {
        Text(
            "Riffley", fontSize = FontSizes.brand, fontWeight = FontWeight.Black,
            fontFamily = RiffleyFonts.display, fontStyle = FontStyle.Italic,
            letterSpacing = FontSizes.brandTracking, color = Cream,
        )
        Spacer(Modifier.height(Spacing.l))
        IdeaTitle(state, actions)
    }
}

@Composable
private fun MicCard(onAskMic: () -> Unit) {
    val context = LocalContext.current
    RCard {
        Text("Riffley needs the microphone to record your guitar.", fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(Spacing.m))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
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
    val background = lerp(Background, flashColor, flash.value * 0.18f)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = state.transport == Transport.Idle || state.transport == Transport.ClickOnly, onClick = onClick),
        shape = RiffleyShapes.card,
        colors = CardDefaults.cardColors(containerColor = background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Spacing.l),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.beatGap, Alignment.CenterHorizontally),
            ) {
                val beats = state.settings.beatsPerBar
                for (i in 0 until beats) {
                    BeatDot(
                        number = i + 1,
                        lit = i == state.beatInBar && state.transport != Transport.Idle,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            Spacer(Modifier.height(Spacing.l))
            MetronomeHeadline(state)
        }
    }
}

@Composable
private fun MetronomeHeadline(state: RecorderUiState) {
    when (state.transport) {
        Transport.CountIn -> {
            Text("Get ready", color = TextDim, fontSize = FontSizes.body)
            Text(
                if (state.countInLeft > 0) "${state.countInLeft}" else "",
                fontSize = FontSizes.countIn,
                fontWeight = FontWeight.Black, fontFamily = RiffleyFonts.display,
                color = Accent,
            )
        }
        Transport.Recording -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(Sizes.recordingDot).clip(CircleShape).background(RecordRed))
                Spacer(Modifier.width(Spacing.m))
                Text("Recording  ${formatTime(state.positionSeconds)}", fontSize = FontSizes.title, fontWeight = FontWeight.Bold)
            }
            Text(barLabel(state.bar), fontSize = FontSizes.big, fontWeight = FontWeight.Black, fontFamily = RiffleyFonts.display)
        }
        Transport.Playing -> {
            Text("Playing  ${formatTime(state.positionSeconds)}", fontSize = FontSizes.title, fontWeight = FontWeight.Bold, color = Beat)
            Text(barLabel(state.bar), fontSize = FontSizes.big, fontWeight = FontWeight.Black, fontFamily = RiffleyFonts.display)
        }
        Transport.ClickOnly -> {
            Text("Click on", fontSize = FontSizes.title, fontWeight = FontWeight.Bold)
            Text("Tap to stop", color = TextDim, fontSize = FontSizes.body)
        }
        Transport.Idle -> {
            Text("Tap for click", color = TextDim, fontSize = FontSizes.body)
        }
    }
}

private fun barLabel(bar: Int) = if (bar > 0) "Bar $bar" else " "

@Composable
private fun BeatDot(number: Int, lit: Boolean, modifier: Modifier) {
    // Switch the fill on the beat. Only the size eases between states.
    val light = if (number == 1) Accent else Cream
    val scale by animateFloatAsState(if (lit) 1f else 0.9f, tween(60), label = "beatScale")
    Box(
        modifier.widthIn(max = Sizes.beatDot).aspectRatio(1f).scale(scale)
            .background(if (lit) light else Background, CircleShape)
            .border(Sizes.beatOutline, if (lit) light else Beat, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            number.toString(), fontSize = FontSizes.title, color = if (lit) Background else Cream,
            fontFamily = RiffleyFonts.numbers, fontWeight = FontWeight.Bold,
        )
    }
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
    timing: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val signature = TIME_SIGNATURES.firstOrNull { it.first == settings.beatsPerBar }?.second ?: settings.beatsPerBar.toString()
    val count = COUNT_INS.firstOrNull { it.first == settings.countInBars }?.second ?: settings.countInBars.toString()
    val length = if (settings.recordBars > 0) " · ${settings.recordBars} bars" else ""
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !locked, role = Role.Button) { expanded = !expanded }
            .padding(vertical = Spacing.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${settings.bpm} bpm · $signature · Count-in $count$length",
            modifier = Modifier.weight(1f), fontFamily = RiffleyFonts.numbers,
            fontSize = FontSizes.small, color = TextDim,
        )
        if (!locked) Text(if (expanded) "Hide" else "Edit", color = Accent)
    }
    if (!expanded) return
    RCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                modifier = Modifier.width(Sizes.tempoButton), contentPadding = PaddingValues(Spacing.xs),
                shape = RiffleyShapes.badge, onClick = { onNudge(-1) }, enabled = !locked) { Text("−", fontSize = FontSizes.title) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${settings.bpm}", fontSize = FontSizes.bpm, fontWeight = FontWeight.Bold, fontFamily = RiffleyFonts.numbers)
                Text("BPM", color = TextDim, fontSize = FontSizes.caption)
            }
            FilledTonalButton(
                modifier = Modifier.width(Sizes.tempoButton), contentPadding = PaddingValues(Spacing.xs),
                shape = RiffleyShapes.badge, onClick = { onNudge(1) }, enabled = !locked) { Text("+", fontSize = FontSizes.title) }
            Spacer(Modifier.width(Spacing.m))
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
        Spacer(Modifier.height(Spacing.xs))
        Label("Count-in")
        ChipRow(COUNT_INS, settings.countInBars, !locked, onCountIn)
        Spacer(Modifier.height(Spacing.xs))
        Label("Record")
        ChipRow(RECORD_LENGTHS, settings.recordBars, !locked, onRecordBars)
    }
    timing()
}

@Composable
private fun ChipRow(options: List<Pair<Int, String>>, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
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
    onMute: (Lane) -> Unit,
    onSolo: (Lane) -> Unit,
    onVolume: (Lane, Float) -> Unit,
    onFx: (Lane, TrackFx) -> Unit,
    onResetFx: (Lane) -> Unit,
    onDelete: () -> Unit,
    onDeleteBars: (Int, Int) -> Unit,
    onMicGain: (Int) -> Unit,
    onTrimAt: (Double) -> Unit,
    onUndoTrim: () -> Unit,
    onArm: (Lane) -> Unit,
) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val take = state.take
    val recording = state.recordingGuitar && state.transport == Transport.Recording
    var details by rememberSaveable { mutableStateOf(false) }
    // Bars picked by dragging across the waveform (0 = none); a new or edited take clears them.
    var pickFrom by rememberSaveable(take.seconds) { mutableIntStateOf(0) }
    var pickTo by rememberSaveable(take.seconds) { mutableIntStateOf(0) }
    val picked = if (pickFrom > 0) minOf(pickFrom, pickTo)..maxOf(pickFrom, pickTo) else null
    val onPick: (IntRange?) -> Unit = { r -> pickFrom = r?.first ?: 0; pickTo = r?.last ?: 0 }
    Column(Modifier.fillMaxWidth()) {
        TrackHeading(
            state, Lane.Guitar, "Guitar", Instrument.Guitar, details, { details = !details },
            onMute = onMute, onSolo = onSolo, mixButtons = take.hasAudio,
            armed = if (take.hasAudio) state.armed == Lane.Guitar else null, onArm = { onArm(Lane.Guitar) },
        ) {
            if (take.hasAudio && !details && !recording) {
                Waveform(state, onTrimAt, compact = true)
            } else {
                Text(formatTime(take.trimSeconds ?: take.seconds), fontFamily = RiffleyFonts.numbers)
            }
        }
        if (details || recording || !take.hasAudio) Waveform(state, onTrimAt, picked = picked, onPick = onPick)
        if (details || recording || state.inputLevel >= 0.98f) {
            Spacer(Modifier.height(Spacing.ml))
            InputMeter(state.inputLevel, state.micReady)
        }
        if (details) {
            if (take.hasAudio) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    if (state.transport == Transport.Idle) {
                        if (picked != null) {
                            TextButton(onClick = { onPick(null); onDeleteBars(picked.first, picked.last) }) {
                                Text(if (picked.first == picked.last) "Delete bar ${picked.first}" else "Delete bars ${picked.first}–${picked.last}")
                            }
                        } else {
                            TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
                        }
                    }
                }
                VolumeRow(state.mix, Lane.Guitar, onVolume)
                SoundRow(state, Lane.Guitar, soundTitle(Lane.Guitar), onFx, onResetFx)
            }
            if (picked != null && !recording) {
                Text(
                    (if (picked.first == picked.last) "Bar ${picked.first}" else "Bars ${picked.first}–${picked.last}") +
                        " picked. Every track loses them; Undo puts them back. Tap the waveform to clear.",
                    color = TextDim,
                    fontSize = FontSizes.caption,
                )
            }
            if (take.hasAudio && !recording) {
                val trim = take.trimSeconds
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            trim == null -> "Drag the orange handle to cut the end at a bar line"
                            take.autoTrimmed -> "Cut the silence at the end, after bar ${barOf(state, trim)}"
                            else -> "Cut after bar ${barOf(state, trim)}. Drag the handle to move it."
                        },
                        color = TextDim,
                        fontSize = FontSizes.caption,
                        modifier = Modifier.weight(1f),
                    )
                    if (trim != null) TextButton(onClick = onUndoTrim) { Text("Remove cut") }
                }
            } else {
                Spacer(Modifier.height(Spacing.ml))
            }
            Spacer(Modifier.height(Sizes.meterHeight))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mic boost", color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderLabelWidth))
                Slider(
                    value = state.settings.micGainDb.toFloat(),
                    onValueChange = { onMicGain(it.roundToInt()) },
                    valueRange = 0f..30f,
                    modifier = Modifier.weight(1f),
                )
                Text("+${state.settings.micGainDb} dB", fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderValueWidth))
            }
            Text(
                "Play loud and set it so the meter gets near the end but doesn't say \"Too loud\".",
                color = TextDim,
                fontSize = FontSizes.caption,
            )
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the whole take?") },
            text = {
                Text(
                    "You can bring it back with Undo until you record a new take. " +
                        "To delete just some bars, drag across them on the waveform first.",
                )
            },
            confirmButton = {
                val trim = take.trimSeconds
                Row {
                    // The dimmed part after the cut can go on its own.
                    if (trim != null) {
                        val cutBar = barOf(state, trim)
                        TextButton(onClick = { confirmDelete = false; onDeleteBars(cutBar + 1, takeBars(state)) }) {
                            Text("Dimmed end only")
                        }
                    }
                    TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Whole take") }
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

private fun barSecondsOf(state: RecorderUiState) = state.settings.beatsPerBar * 60.0 / state.settings.bpm

private fun barOf(state: RecorderUiState, seconds: Double) = (seconds / barSecondsOf(state)).roundToInt()

/** Bars the whole take spans, cut-off part included. */
private fun takeBars(state: RecorderUiState) = ceil(state.take.seconds / barSecondsOf(state) - 0.01).toInt().coerceAtLeast(1)

@Composable
private fun Waveform(
    state: RecorderUiState,
    onTrimAt: (Double) -> Unit,
    compact: Boolean = false,
    picked: IntRange? = null,
    onPick: (IntRange?) -> Unit = {},
) {
    val take = state.take
    val barSeconds = barSecondsOf(state)
    val canTrim = !compact && take.hasAudio && !take.live && state.transport != Transport.Recording
    val currentTake by rememberUpdatedState(take)
    val currentOnTrim by rememberUpdatedState(onTrimAt)
    val currentOnPick by rememberUpdatedState(onPick)
    val currentState by rememberUpdatedState(state)
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (compact) Sizes.noteStrip else Sizes.waveformHeight)
            .clip(RiffleyShapes.panel)
            .pointerInput(canTrim) {
                if (!canTrim) return@pointerInput
                // Drag the end handle to move the cut; it snaps to the nearest bar line.
                // Only a drag that starts on the handle moves it, so a stray swipe
                // across the waveform can't cut most of the take away. A drag
                // anywhere else picks whole bars (nothing changes until Delete).
                var draggingHandle = false
                var anchorBar = 0
                val grab = Sizes.trimHandleGrab.toPx()
                fun barAt(x: Float): Int {
                    val seconds = x / size.width * currentTake.seconds
                    return (floor(seconds / barSecondsOf(currentState)).toInt() + 1).coerceIn(1, takeBars(currentState))
                }
                detectHorizontalDragGestures(
                    onDragStart = { start ->
                        val t = currentTake
                        val handleX = ((t.trimSeconds ?: t.seconds) / t.seconds * size.width).toFloat()
                        draggingHandle = abs(start.x - handleX) <= grab
                        if (!draggingHandle) {
                            anchorBar = barAt(start.x)
                            currentOnPick(anchorBar..anchorBar)
                        }
                    },
                    onDragEnd = { draggingHandle = false },
                    onDragCancel = { draggingHandle = false },
                ) { change, _ ->
                    change.consume()
                    if (draggingHandle) {
                        currentOnTrim(change.position.x / size.width * currentTake.seconds)
                    } else {
                        val bar = barAt(change.position.x)
                        currentOnPick(minOf(anchorBar, bar)..maxOf(anchorBar, bar))
                    }
                }
            }
            .pointerInput(canTrim) {
                if (!canTrim) return@pointerInput
                // A tap clears the picked bars.
                detectTapGestures(onTap = { currentOnPick(null) })
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // A blank ruled lane gives the first take a home without implying tab detection.
            if (take.peaks.isEmpty()) {
                repeat(6) { line ->
                    val y = size.height * (line + 0.5f) / 6f
                    drawLine(Beat.copy(alpha = 0.42f), Offset(0f, y), Offset(size.width, y))
                }
            }
            // While recording, the view grows from a 16-second window.
            val totalSeconds = if (compact) max(0.001, take.trimSeconds ?: take.seconds) else if (take.live) max(take.seconds, 16.0) else max(take.seconds, 0.001)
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
                val color = if (take.live) RecordRed else Beat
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

            // Picked bars are highlighted.
            if (picked != null && !compact && take.hasAudio && !take.live) {
                val x0 = ((picked.first - 1) * barSeconds * pxPerSecond).toFloat()
                val x1 = (minOf(picked.last * barSeconds, totalSeconds) * pxPerSecond).toFloat()
                drawRect(Accent.copy(alpha = 0.28f), topLeft = Offset(x0, 0f), size = Size(x1 - x0, size.height))
            }

            // The part cut off is dimmed, with a handle at the cut.
            val trim = take.trimSeconds
            if (!compact && take.hasAudio && !take.live) {
                val x = ((trim ?: take.seconds) * pxPerSecond).toFloat().coerceAtMost(size.width - 6f)
                if (trim != null) {
                    drawRect(Color.Black.copy(alpha = 0.55f), topLeft = Offset(x, 0f), size = Size(size.width - x, size.height))
                }
                drawLine(CutHandle, Offset(x, 0f), Offset(x, size.height), strokeWidth = 5f)
                drawCircle(CutHandle, radius = 11f, center = Offset(x, size.height / 2f))
            }

            if (state.transport == Transport.Playing && take.hasAudio) {
                val x = (state.positionSeconds * pxPerSecond).toFloat().coerceAtMost(size.width)
                drawLine(Accent, Offset(x, 0f), Offset(x, size.height), strokeWidth = 4f)
            }
        }
    }
}

@Composable
private fun InputMeter(level: Float, micReady: Boolean) {
    val clipped = level >= 0.98f
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (clipped) "Too loud" else "Mic", color = if (clipped) RecordRed else TextDim, fontSize = FontSizes.caption,
            modifier = Modifier.width(Sizes.meterLabelWidth))
        Box(
            Modifier
                .weight(1f)
                .height(Sizes.meterHeight)
                .clip(RiffleyShapes.meter)
                .background(SurfaceHigh)
        ) {
            if (micReady) {
                Box(
                    Modifier
                        .fillMaxWidth(level.coerceIn(0f, 1f))
                        .height(Sizes.meterHeight)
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
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.m),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        if (!playing) RoundButton(
            label = when {
                recordingOrCounting -> "Stop"
                state.armed is Lane.Part -> "Record " + (state.partNames[(state.armed as Lane.Part).index] ?: "melody").lowercase()
                state.take.hasAudio -> "Record guitar"
                else -> "Record"
            },
            color = RecordRed,
            enabled = !playing,
            onClick = onRecord,
        ) {
            if (recordingOrCounting) StopSquare() else Box(Modifier.size(Sizes.recordGlyph).clip(CircleShape).background(Cream))
        }
        if (playing || (state.take.hasAudio && !recordingOrCounting)) RoundButton(
            label = if (playing) "Stop" else "Play",
            color = Cream,
            enabled = playing || (state.take.hasAudio && !recordingOrCounting),
            onClick = onPlay,
        ) {
            if (playing) StopSquare() else Icon(Icons.Filled.PlayArrow, contentDescription = null,
                tint = Background, modifier = Modifier.size(Sizes.playGlyph))
        }
    }
}

@Composable
private fun StopSquare() {
    Box(Modifier.size(Sizes.stopGlyph).clip(RiffleyShapes.small).background(Background))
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
                .size(Sizes.transportButton)
                .clip(CircleShape)
                .background(if (enabled) color else SurfaceHigh)
                .semantics { contentDescription = label }
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { content() }
        Spacer(Modifier.height(Sizes.meterHeight))
        Text(label, color = if (enabled) MaterialTheme.colorScheme.onBackground else TextDim, fontSize = FontSizes.body, fontWeight = FontWeight.Bold)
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
            Spacer(Modifier.height(Spacing.m))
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
            Spacer(Modifier.height(Spacing.m))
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
                fontSize = FontSizes.caption,
            )
        }
    }
}

@Composable
internal fun SwitchRow(title: String, caption: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = Spacing.l)) {
            Text(title)
            if (caption != null) Text(caption, color = TextDim, fontSize = FontSizes.caption)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---------------------------------------------------------------- bits

@Composable
internal fun RCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RiffleyShapes.card,
        colors = CardDefaults.cardColors(containerColor = Surface),
    ) {
        Column(Modifier.padding(Spacing.sheetInset)) { content() }
    }
}

@Composable
internal fun Label(text: String) {
    Text(text, color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.padding(bottom = Spacing.xs))
}

internal fun formatTime(seconds: Double): String {
    val total = seconds.toInt()
    return "%d:%02d".format(total / 60, total % 60)
}

/**
 * "+ Add track" with a menu of track types: drums (pick a beat, with
 * preview) or a hummed instrument track (up to MAX_PARTS) played by the chosen sound.
 */
@Composable
private fun AddTrackButton(
    state: RecorderUiState,
    onDrums: () -> Unit,
    onMelody: (Sound) -> Unit,
) {
    val canDrums = state.drums.chosen == null
    val canMelody = state.canAddPart
    if (!canDrums && !canMelody) return
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("+  Add track") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (canDrums) {
                DropdownMenuItem(
                    text = { Text("Drums") },
                    enabled = state.drums.ready,
                    onClick = {
                        open = false
                        onDrums()
                    },
                )
            }
            if (canMelody) {
                for (sound in Sound.entries) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(sound.label)
                                Text(
                                    if (state.take.hasAudio) "Hum it, hear it as ${sound.label.lowercase()}"
                                    else "Record guitar first, then hum it",
                                    color = TextDim, fontSize = FontSizes.caption,
                                )
                            }
                        },
                        enabled = state.take.hasAudio,
                        onClick = {
                            open = false
                            onMelody(sound)
                        },
                    )
                }
            }
        }
    }
}
