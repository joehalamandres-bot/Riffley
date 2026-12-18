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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.Cream
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import com.riffley.app.data.Parts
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    // Pin the visual click to the top only while recording. Playback keeps the
    // card where it is, so pressing Play doesn't shove the whole page around.
    val pinMetronome = state.transport == Transport.Recording || state.transport == Transport.CountIn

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

    // Both expanded lanes sit directly inside the same full-width track column.
    // Keep horizontal position in song seconds, independent of density or screen size.
    val bar = barSecondsOf(state)
    val take = state.take
    val range = remember(take.seconds, bar, state.parts) {
        val lastNote = state.parts.maxOfOrNull { part ->
            part.notes.maxOfOrNull { it.end } ?: 0.0
        } ?: 0.0
        val lastPitch = state.parts.maxOfOrNull { part ->
            part.analysis?.let { it.pitchTrack.size * it.frameSeconds } ?: 0.0
        } ?: 0.0
        LaneWindow.forSong(take.seconds, lastNote, lastPitch, bar)
    }
    var zoom by rememberSaveable(state.ideas.currentId, take.seconds) { mutableFloatStateOf(1f) }
    var start by rememberSaveable(state.ideas.currentId, take.seconds) { mutableDoubleStateOf(0.0) }
    val window = LaneWindow(range.fit, range.extent, zoom, start)
    val setWindow: (LaneWindow) -> Unit = { zoom = it.zoom; start = it.start }
    LaunchedEffect(state.positionSeconds, state.transport, zoom) {
        if (state.transport == Transport.Playing && (zoom > 1f || window.start > 0.0)) {
            val p = state.positionSeconds
            if (p < window.start || p > window.start + window.span * 0.95) {
                // Following playback must never page into the spare editing bar.
                setWindow(window.movedTo(minOf(p - window.span * 0.05, window.fit - window.span)))
            }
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
            if (pinMetronome) {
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
                // A recording that isn't saved: the warning stays in view until it is saved or discarded.
                UnsavedBanner(state, actions)
                // Greyed out rather than hidden while busy, so the bar keeps its height.
                state.undoLabel?.let { label ->
                    TextButton(onClick = actions::undo, enabled = state.transport == Transport.Idle) { Text(label) }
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
                        if (!state.tuner.open) {
                            TextButton(onClick = actions::openTuner, enabled = state.micReady && state.transport == Transport.Idle) { Text("Tuner & tuning") }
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
                if (!pinMetronome) MetronomeCard(state, onClick = actions::onMetronomePressed)
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    TrackLane(
                        state, window, setWindow,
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
                        onPlayFrom = actions::setPlayFrom,
                    )
                    // Instrument tracks, each named after its sound ("Bass", "Piano 2"),
                    // with M, S and the record-arm dot in its header like the other tracks.
                    // One track's card is open at a time.
                    val names = state.partNames
                    val partTrack: @Composable (HumUiState) -> Unit = { hum -> key(hum.index) {
                        val i = hum.index
                        val open = openPart == i
                        val hasContent = hum.hasContent
                        TrackHeading(
                            state, hum.lane, names[i] ?: hum.settings.sound.label, Instrument.Melody, open,
                            {
                                // Tapping anywhere on the heading (the "Hum it" hint included) only
                                // folds or opens the card. An empty track stays, and stays armed;
                                // Cancel in its card is what drops it.
                                openPart = Parts.openAfterTap(openPart, i)
                            },
                            onMute = actions::toggleMute, onSolo = actions::toggleSolo, mixButtons = hasContent,
                            armed = state.armed == hum.lane, onArm = { actions.arm(hum.lane) },
                        ) {
                            if (hasContent) MelodyStrip(state, hum, window.fit)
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
                                window = window,
                                onWindow = setWindow,
                                hum = hum,
                                onChange = { change -> actions.updateHum(i, change) },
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
                                onEvenVelocities = { actions.evenNoteVelocities(i) },
                                onQuantize = { beats -> actions.quantizeNotes(i, beats) },
                                onPlayFrom = actions::setPlayFrom,
                            )
                        }
                    } }
                    // Workflow order: guitar, its chords, then the bass written from them.
                    ChordCard(state, actions)
                    val bass = state.part(state.bassTrack)
                    if (bass != null) partTrack(bass)
                    BassCard(state, actions)
                    BarsCard(state, actions)
                    if (state.drums.chosen != null) DrumCard(state, actions)
                    for (hum in state.parts) if (hum.index != bass?.index) partTrack(hum)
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
    // Every state gets the height of the tallest one (two lines with the big bar
    // number), so the card keeps its size when Play, Record or the click start.
    Box(contentAlignment = Alignment.Center) {
        Column(Modifier.alpha(0f).clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(" ", fontSize = FontSizes.title, fontWeight = FontWeight.Bold)
            Text(" ", fontSize = FontSizes.big, fontWeight = FontWeight.Black, fontFamily = RiffleyFonts.display)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            MetronomeHeadlineText(state)
        }
    }
}

@Composable
private fun MetronomeHeadlineText(state: RecorderUiState) {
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
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit,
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
    onPlayFrom: (Double) -> Unit,
) {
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
            armed = state.armed == Lane.Guitar, onArm = { onArm(Lane.Guitar) },
        ) {
            if (take.hasAudio && !details && !recording) {
                GuitarWaveform(state, onTrimAt, compact = true, window = window)
            } else {
                Text(formatTime(take.trimSeconds ?: take.seconds), fontFamily = RiffleyFonts.numbers)
            }
        }
        if (details || recording || !take.hasAudio) {
            GuitarWaveform(
                state, onTrimAt, picked = picked, onPick = onPick,
                window = window, onWindow = onWindow, onPlayFrom = onPlayFrom,
            )
        }
        // The mic meter (with its "Too loud" warning) shows whenever the guitar is
        // armed, as its mic is live then, and never pops in and out on its own: a
        // clip used to add the row for a moment and shove the page up and down on
        // every click or drum hit the mic heard from the speaker.
        val micLive = state.armed == Lane.Guitar && state.micReady
        if (details || recording || micLive) {
            Spacer(Modifier.height(Spacing.ml))
            InputMeter(state.inputLevel, state.micReady)
        }
        if (details) {
            if (take.hasAudio) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ZoomButtons(window.zoom, onZoom = { z ->
                        onWindow(if (z <= 1f) window.fitted() else window.transform(z))
                    })
                    Spacer(Modifier.weight(1f))
                    // Greyed out while playing rather than hidden, so the row keeps its size.
                    val idle = state.transport == Transport.Idle
                    if (picked != null) {
                        TextButton(onClick = { onPick(null); onDeleteBars(picked.first, picked.last) }, enabled = idle) {
                            Text(if (picked.first == picked.last) "Delete bar ${picked.first}" else "Delete bars ${picked.first}–${picked.last}")
                        }
                    } else {
                        // No pop-up: Delete removes the dimmed end if there is one, else
                        // the take. Undo (at the top) brings it back.
                        val trim = take.trimSeconds
                        val cutBar = if (trim != null) barOf(state, trim) else 0
                        if (trim != null && cutBar in 1 until takeBars(state)) {
                            TextButton(onClick = { onDeleteBars(cutBar + 1, takeBars(state)) }, enabled = idle) { Text("Delete dimmed end") }
                        } else {
                            TextButton(onClick = onDelete, enabled = idle) { Text("Delete take") }
                        }
                    }
                }
                VolumeRow(state.mix, Lane.Guitar, onVolume)
                SoundRow(state, Lane.Guitar, soundTitle(Lane.Guitar), onFx, onResetFx)
            }
            val trim = take.trimSeconds
            if (take.hasAudio && !recording && trim != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Cut after bar ${barOf(state, trim)}",
                        color = TextDim,
                        fontSize = FontSizes.caption,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onUndoTrim) { Text("Remove cut") }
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
        }
    }
}

private fun barOf(state: RecorderUiState, seconds: Double) = (seconds / barSecondsOf(state)).roundToInt()

/** Zoom the waveform out and in (pinching it works too). */
@Composable
private fun ZoomButtons(zoom: Float, onZoom: (Float) -> Unit) {
    TextButton(onClick = { onZoom(zoom / 2f) }, enabled = zoom > 1f) { Text("−", fontSize = FontSizes.title) }
    Text(
        if (zoom <= 1.01f) "Zoom" else "${formatZoom(zoom)}×",
        color = TextDim, fontSize = FontSizes.caption, fontFamily = RiffleyFonts.numbers,
    )
    TextButton(onClick = { onZoom(zoom * 2f) }, enabled = zoom < MAX_WAVE_ZOOM) { Text("+", fontSize = FontSizes.title) }
}

private fun formatZoom(zoom: Float): String =
    if (abs(zoom - zoom.roundToInt()) < 0.05f) zoom.roundToInt().toString() else String.format(java.util.Locale.US, "%.1f", zoom)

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
        // Record stays (greyed out) while playing so Stop doesn't slide into its place.
        RoundButton(
            label = when {
                recordingOrCounting -> "Stop"
                state.armed == null -> "Nothing armed"
                state.armed is Lane.Part -> "Record " + (state.partNames[(state.armed as Lane.Part).index] ?: "melody").lowercase()
                state.take.hasAudio -> "Record guitar"
                else -> "Record"
            },
            color = RecordRed,
            enabled = !playing && (recordingOrCounting || state.armed != null),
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
                caption = "Headphones only",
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
        // Greyed out (not hidden) while playing so the page below doesn't jump.
        TextButton(onClick = { open = true }, enabled = state.transport == Transport.Idle) { Text("+  Add track") }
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
                // Bass sounds are not melody instruments: the bass is written from the chords.
                for (sound in Sound.entries.filter { !it.isBass }) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(sound.label)
                                if (!state.take.hasAudio) {
                                    Text("Record guitar first", color = TextDim, fontSize = FontSizes.caption)
                                }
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
