@file:OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.riffley.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.riffley.app.audio.Transport
import com.riffley.app.data.Lane
import com.riffley.app.data.Parts
import com.riffley.app.data.SongSettings
import com.riffley.app.data.Sound
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.Surface
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.abs
import kotlin.math.roundToInt

private val TIME_SIGNATURES = listOf(2 to "2/4", 3 to "3/4", 4 to "4/4", 5 to "5/4", 6 to "6/8", 7 to "7/8")
private val COUNT_INS = listOf(0 to "Off", 1 to "1 bar", 2 to "2 bars")
private val RECORD_LENGTHS = listOf(0 to "Until Stop", 4 to "4 bars", 8 to "8 bars", 16 to "16 bars")

@Composable
fun RecorderScreen(
    state: RecorderUiState,
    actions: RecorderActions,
    onAskMic: () -> Unit,
    /** Previews and screenshots only: open the note editor on a track to begin with. */
    editorStart: NoteEditorStart = NoteEditorStart(),
) {
    val snackbar = remember { SnackbarHostState() }
    val busy = state.capturing || state.transport != Transport.Idle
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
    var zoom by rememberSaveable(state.ideas.currentId, take.seconds) { mutableFloatStateOf(editorStart.zoom) }
    var start by rememberSaveable(state.ideas.currentId, take.seconds) { mutableDoubleStateOf(editorStart.windowStart) }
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

    key(state.ideas.currentId) {
        ArrangementScreen(state, actions, onAskMic, window, setWindow, snackbar, editorStart)
    }
}

private enum class Panel { Timing, Click, Gain }

// A bar number is valid only on the grid where it was picked. Key the
// saveable state itself so restoring the screen also respects that grid.
@Composable
private fun rememberBarEndpoint(state: RecorderUiState) =
    key(state.take.seconds, state.settings.bpm, state.settings.beatsPerBar) {
        rememberSaveable { mutableIntStateOf(0) }
    }

@Composable
private fun ArrangementScreen(
    state: RecorderUiState,
    actions: RecorderActions,
    onAskMic: () -> Unit,
    window: LaneWindow,
    setWindow: (LaneWindow) -> Unit,
    snackbar: SnackbarHostState,
    editorStart: NoteEditorStart = NoteEditorStart(),
) {
    val take = state.take
    val idle = state.transport == Transport.Idle && !state.capturing
    val locked = state.capturing || (!idle && state.transport != Transport.ClickOnly)
    val scroll = rememberScrollState()
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    var expanded by rememberSaveable { mutableStateOf(state.parts.isEmpty() && state.drums.chosen == null) }
    var chords by rememberSaveable { mutableStateOf(false) }
    var openPart by rememberSaveable { mutableIntStateOf(-1) }
    // The enlarged note editor: the track it shows (-1: the arrangement), the note picked in it, its grid and whether
    // its instrument settings are unfolded. All kept while the editor is closed, so reopening finds the same note.
    var editingPart by rememberSaveable { mutableIntStateOf(editorStart.part) }
    var noteSelection by rememberSaveable(stateSaver = NoteSelectionSaver) {
        mutableStateOf<NoteSelection?>(
            state.parts.firstOrNull { it.index == editorStart.part }?.let { selectionOf(it, editorStart.selected) },
        )
    }
    var editorGrid by rememberSaveable {
        mutableDoubleStateOf(
            editorStart.grid.takeIf { it > 0.0 }
                ?: state.parts.firstOrNull { it.index == editorStart.part }?.let(::startingGrid) ?: 0.5,
        )
    }
    var editorGridPart by rememberSaveable { mutableIntStateOf(editorStart.part) }
    var editorInstrument by rememberSaveable { mutableStateOf(editorStart.instrumentOpen) }
    var editorQuantize by rememberSaveable { mutableStateOf(editorStart.quantizeOpen) }
    // The arrangement's own zoom and position, put back when the editor closes (zero zoom: nothing kept).
    var savedZoom by rememberSaveable { mutableFloatStateOf(0f) }
    var savedStart by rememberSaveable { mutableDoubleStateOf(0.0) }
    val editorHum = openEditor(state, editingPart)
    var focusPart by remember { mutableIntStateOf(-1) }
    var pickFrom by rememberBarEndpoint(state)
    var pickTo by rememberBarEndpoint(state)
    val picked = if (pickFrom > 0) minOf(pickFrom, pickTo)..maxOf(pickFrom, pickTo) else null
    val pick: (IntRange?) -> Unit = { pickFrom = it?.first ?: 0; pickTo = it?.last ?: 0 }
    val toggle: (Panel) -> Unit = { panel = if (it == panel) null else it }
    val firstTake = !take.hasAudio && !state.capturing
    var clickOpen by rememberSaveable { mutableStateOf(false) }
    // Every row of the arrangement draws with one window, under one ruler. It zooms only while an
    // editor that can zoom (the open guitar lane or an instrument's note editor) is showing.
    val rows = arrangementWindow(state, window, editing = (expanded && !firstTake) || openPart >= 0 || editorHum != null)
    val playFrom: (Double) -> Unit = { seconds -> pick(null); actions.setPlayFrom(seconds) }
    val short = LocalConfiguration.current.screenHeightDp < 520 ||
        (LocalDensity.current.fontScale > 1.3f && LocalConfiguration.current.screenHeightDp < 700)

    // Android Back leaves the editor, like Done. A recording starting, or the track going, closes it too.
    // Every way out (Done, Back, a recording starting, the track going) puts the arrangement's zoom and position
    // back as they were when the editor opened; the editor's own zooming and scrolling are only for editing.
    val closeEditor: () -> Unit = {
        if (savedZoom > 0f) {
            setWindow(LaneWindow(window.fit, window.extent, savedZoom, savedStart))
            savedZoom = 0f
        }
        editingPart = -1
    }
    androidx.activity.compose.BackHandler(enabled = editorHum != null) { closeEditor() }
    LaunchedEffect(editingPart, editorHum == null) { if (editingPart >= 0 && editorHum == null) closeEditor() }
    LaunchedEffect(panel, state.tuner.open, state.ideas.listOpen) {
        if (panel != null || state.tuner.open || state.ideas.listOpen) scroll.scrollTo(0)
    }
    LaunchedEffect(state.capturing, state.recordingGuitar) {
        if (state.capturing) panel = null
        if (state.recordingGuitar) {
            expanded = true
            scroll.scrollTo(0)
        }
    }
    LaunchedEffect(firstTake) {
        if (firstTake) {
            expanded = true
            chords = false
        }
    }
    val header: @Composable () -> Unit = {
        // The first recording has its own tempo, meter and click settings.
        RecorderHeader(state, actions, panel, locked, toggle, timing = !firstTake, editing = editorHum != null)
    }
    Scaffold(
        containerColor = Background,
        topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Spacing.xl)) {
                if (!short) header()
                BeatRow(state, compact = short || (take.hasAudio && !state.capturing),
                    onClick = actions::onMetronomePressed)
                if (take.hasAudio) {
                    ArrangementRuler(state, rows, setWindow, playFrom,
                        enabled = !state.capturing && !state.exporting && !state.drums.tapping)
                }
            }
        },
        bottomBar = {
            PlaybackBar(
                state, actions, picked, clear = { pick(null) }, short = short,
                toStart = {
                    setWindow(window.movedTo(0.0))
                    actions.setPlayFrom(0.0)
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (editorHum != null) {
            Box(Modifier.fillMaxSize().padding(padding).padding(horizontal = Spacing.xl, vertical = Spacing.m)) {
                NoteEditor(
                    state, actions, editorHum, rows, setWindow,
                    noteSelection, { noteSelection = it },
                    editorGrid, { editorGrid = it },
                    editorInstrument, { editorInstrument = it },
                    editorQuantize, { editorQuantize = it },
                    onDone = closeEditor,
                )
            }
            return@Scaffold
        }
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll)
                .padding(horizontal = Spacing.xl, vertical = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            if (short) header()
            if (state.engineReady && !state.micReady) MicCard(onAskMic)
            when (panel) {
                Panel.Gain -> RCard {
                    if (!firstTake && !expanded && state.armed == Lane.Guitar) {
                        InputMeter(state.inputLevel, state.micReady)
                    }
                    GuitarGain(state, actions)
                }
                Panel.Timing -> TempoCard(
                    settings = state.settings,
                    locked = locked,
                    onNudge = actions::nudgeBpm,
                    onBpm = actions::setBpm,
                    onTap = { actions.tapTempo(System.currentTimeMillis()) },
                    onBeats = actions::setBeatsPerBar,
                    onCountIn = actions::setCountInBars,
                    onRecordBars = actions::setRecordBars,
                )
                Panel.Click -> ClickSettingsCard(
                    settings = state.settings,
                    onVolume = actions::setClickVolume,
                    onClickWhileRecording = actions::setClickWhileRecording,
                    onClickWhilePlaying = actions::setClickWhilePlaying,
                    onLatency = actions::setLatencyOffset,
                    locked = locked,
                )
                null -> Unit
            }
            if (state.ideas.listOpen && idle && !state.exporting) IdeasCard(state, actions)
            if (state.tuner.open && !state.capturing) TunerCard(state, actions)
            if (firstTake) {
                FirstRecording(state, actions, locked, clickOpen, onClick = { clickOpen = !clickOpen })
            } else {
                GuitarLane(
                    state, actions, rows, setWindow, picked, pick,
                    expanded, onToggle = {
                        expanded = !expanded
                        if (!expanded) pick(null)
                    },
                    chords, onChords = { chords = !chords },
                )
            }
            if (state.parts.isNotEmpty() || state.drums.chosen != null) HorizontalDivider(color = SurfaceHigh)
            // Instrument tracks, each named after its sound ("Bass", "Piano 2"),
            // with M, S and the record-arm dot in its header like the other tracks.
            // One track's card is open at a time.
            val names = state.partNames
            val partTrack: @Composable (HumUiState) -> Unit = { hum -> key(hum.index) {
                val i = hum.index
                val open = openPart == i
                val hasContent = hum.hasContent
                val reveal = remember { BringIntoViewRequester() }
                LaunchedEffect(focusPart == i, state.recordingPart == i) {
                    if (focusPart == i || state.recordingPart == i) {
                        // Allow the new row and the collapsed guitar to be placed first.
                        androidx.compose.runtime.withFrameNanos { }
                        reveal.bringIntoView()
                        if (focusPart == i) focusPart = -1
                    }
                }
                val armed = state.armed == hum.lane
                Column(Modifier.bringIntoViewRequester(reveal).armedEdge(armed)) {
                    TrackHeading(
                        state, hum.lane, names[i] ?: hum.settings.sound.label, Instrument.Melody, open,
                        {
                            // Tapping anywhere on the heading (the "Hum it" hint included) only
                            // folds or opens the card. An empty track stays, and stays armed;
                            // Cancel in its card is what drops it.
                            openPart = Parts.openAfterTap(openPart, i)
                        },
                        onMute = actions::toggleMute, onSolo = actions::toggleSolo, mixButtons = hasContent,
                        armed = armed, onArm = { actions.arm(hum.lane) },
                        detail = if (i == state.bassTrack && state.bassFollowsChords) "Follows chords" else null,
                    ) {
                        if (hasContent) MelodyStrip(state, hum, rows)
                        else Text("Hum it", color = TextDim, fontSize = FontSizes.small)
                    }
                    // Directly under the track's preview: open the enlarged note editor.
                    if (hasContent && editNotesOffered(hum)) {
                        EditNotesButton(names[i] ?: hum.settings.sound.label, editNotesEnabled(state, hum)) {
                            if (editorGridPart != i) {
                                editorGrid = startingGrid(hum)
                                editorGridPart = i
                            }
                            noteSelection = reconcileSelection(noteSelection, hum)
                            // The editor starts on what the arrangement showed: zoomed only if its rows were.
                            savedZoom = window.zoom
                            savedStart = window.start
                            if (!((expanded && !firstTake) || openPart >= 0)) setWindow(window.fitted())
                            editingPart = i
                        }
                    }
                }
                // Shown whether or not the card is open: you see your hum as you go.
                if (state.recordingPart == i) {
                    LiveHumRoll(state, hum)
                    Spacer(Modifier.height(Spacing.ml))
                }
                if (open) {
                    if (i == state.bassTrack) BassCard(state, actions)
                    HumTestCard(
                        state = state,
                        // The same window as every other row, also while a guitar take is growing.
                        window = rows,
                        onWindow = setWindow,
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
                        onEvenVelocities = { actions.evenNoteVelocities(i) },
                        onQuantize = { beats -> actions.quantizeNotes(i, beats) },
                        onPlayFrom = actions::setPlayFrom,
                    )
                }
            } }
            val bass = state.part(state.bassTrack)
            if (bass != null) partTrack(bass)
            if (state.drums.chosen != null) DrumCard(state, actions, rows)
            for (hum in state.parts) if (hum.index != bass?.index) partTrack(hum)
            if (!state.capturing) {
                AddTrackButton(
                    state, beforeGuitar = !take.hasAudio,
                    onDrums = actions::openDrumFinder,
                    onMelody = { sound ->
                        val part = actions.addPart(sound)
                        if (part >= 0) {
                            pick(null)
                            panel = null
                            expanded = false
                            openPart = part
                            focusPart = part
                        }
                    },
                )
            }
            Spacer(Modifier.height(Spacing.m))
        }
    }
}

@Composable
private fun RecorderHeader(
    state: RecorderUiState,
    actions: RecorderActions,
    panel: Panel?,
    locked: Boolean,
    toggle: (Panel) -> Unit,
    /** The tempo, meter and Click row under the title (the first recording shows them in its own card). */
    timing: Boolean = true,
    /**
     * The enlarged note editor covers the arrangement, where these panels (and the Ideas list and the tuner) open.
     * They are greyed out meanwhile rather than opening somewhere nobody can see.
     */
    editing: Boolean = false,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(com.riffley.app.R.drawable.rifftape_cassette), "Rifftape", Modifier.size(40.dp))
        Spacer(Modifier.width(Spacing.m))
        Box(Modifier.weight(1f)) { IdeaTitle(state, actions) }
        IconButton(onClick = { toggle(Panel.Gain) }, enabled = !state.capturing && !editing) {
            val color = if (editing) TextDim else if (panel == Panel.Gain) Accent else Cream
            Canvas(Modifier.size(24.dp).semantics { contentDescription = "Guitar mic gain" }) {
                val u = size.width / 24f
                drawRoundRect(color, Offset(8*u, 1*u), Size(8*u, 13*u), CornerRadius(4*u))
                drawArc(color, 0f, 180f, false, Offset(4*u, 2*u), Size(16*u, 16*u), style = Stroke(2*u))
                drawLine(color, Offset(12*u, 18*u), Offset(12*u, 22*u), 2*u)
                drawLine(color, Offset(8*u, 22*u), Offset(16*u, 22*u), 2*u)
            }
        }
        IdeaButtons(state, actions, cardsAvailable = !editing)
    }
    HorizontalDivider(color = SurfaceHigh)
    if (!timing) return
    val settings = state.settings
    val signature = TIME_SIGNATURES.firstOrNull { it.first == settings.beatsPerBar }?.second
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // The tempo and the whole time signature take the width Click leaves, and wrap rather than being cut off.
        TextButton(
            onClick = { toggle(Panel.Timing) }, enabled = (!locked || panel == Panel.Timing) && !editing,
            modifier = Modifier.weight(1f), contentPadding = PaddingValues(Spacing.xs),
        ) {
            Text("${settings.bpm}\u00A0BPM · ${signature ?: settings.beatsPerBar}\u00A0▾", maxLines = 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = if (locked || editing) TextDim else if (panel == Panel.Timing) Accent else Cream,
                fontSize = FontSizes.body, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.width(1.dp).height(20.dp).background(SurfaceHigh))
        TextButton(
            onClick = { toggle(Panel.Click) }, enabled = !state.capturing && !editing,
            contentPadding = PaddingValues(Spacing.m, Spacing.xs),
        ) {
            val on = state.transport == Transport.ClickOnly ||
                (state.transport == Transport.Playing && settings.clickWhilePlaying)
            Text("Click " + if (panel == Panel.Click) "▴" else "▾",
                color = if (editing) TextDim else if (on || panel == Panel.Click) Accent else Cream,
                fontSize = FontSizes.body, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * The first recording: the guitar, armed from the start, with its input meter, and everything that sets up the
 * take (tempo, meter, count-in, length and the click). The arrangement takes over once there is a take.
 */
@Composable
private fun FirstRecording(
    state: RecorderUiState,
    actions: RecorderActions,
    locked: Boolean,
    clickOpen: Boolean,
    onClick: () -> Unit,
) {
    val armed = state.armed == Lane.Guitar
    Box(Modifier.armedEdge(armed)) {
        RCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InstrumentArt(Instrument.Guitar, Cream, Modifier.size(Sizes.trackBadge))
                Spacer(Modifier.width(Spacing.m))
                Text("Guitar", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                ArmButton(armed, state.transport == Transport.Idle && state.recordingTrack < 0,
                    { actions.arm(Lane.Guitar) }, "Guitar")
            }
            InputMeter(state.inputLevel, state.micReady && armed)
        }
    }
    RCard {
        TempoRow(state.settings.bpm, !locked, actions)
        HorizontalDivider(color = SurfaceHigh)
        SettingChoice("Meter", TIME_SIGNATURES, state.settings.beatsPerBar, !locked, actions::setBeatsPerBar)
        HorizontalDivider(color = SurfaceHigh)
        SettingChoice("Count-in", COUNT_INS, state.settings.countInBars, !locked, actions::setCountInBars)
        HorizontalDivider(color = SurfaceHigh)
        SettingChoice("Length", RECORD_LENGTHS, state.settings.recordBars, !locked, actions::setRecordBars)
        HorizontalDivider(color = SurfaceHigh)
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp)
                .semantics { stateDescription = if (clickOpen) "Expanded" else "Collapsed" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Click", Modifier.weight(1f))
            Text((if (state.settings.clickWhileRecording) "On while recording" else "Off while recording") +
                if (clickOpen) "  ▴" else "  ▾", fontWeight = FontWeight.Bold)
        }
        if (clickOpen) {
            ClickSettings(
                settings = state.settings,
                onVolume = actions::setClickVolume,
                onClickWhileRecording = actions::setClickWhileRecording,
                onClickWhilePlaying = actions::setClickWhilePlaying,
                onLatency = actions::setLatencyOffset,
                locked = locked,
            )
        }
    }
}

/** Tempo with − / + and Tap, on one line (the name goes above it on a narrow screen or with large type). */
@Composable
private fun TempoRow(bpm: Int, enabled: Boolean, actions: RecorderActions) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 300.dp || LocalDensity.current.fontScale > 1.3f
        val controls: @Composable RowScope.() -> Unit = {
            FilledTonalButton(
                modifier = Modifier.size(Sizes.tempoButton), contentPadding = PaddingValues(0.dp),
                shape = RiffleyShapes.badge, onClick = { actions.nudgeBpm(-1) }, enabled = enabled,
            ) { Text("−", fontSize = FontSizes.title) }
            Column(
                Modifier.widthIn(min = 72.dp).semantics(mergeDescendants = true) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("$bpm", fontSize = FontSizes.title, fontWeight = FontWeight.Bold, fontFamily = RiffleyFonts.numbers)
                Text("BPM", color = TextDim, fontSize = FontSizes.caption)
            }
            FilledTonalButton(
                modifier = Modifier.size(Sizes.tempoButton), contentPadding = PaddingValues(0.dp),
                shape = RiffleyShapes.badge, onClick = { actions.nudgeBpm(1) }, enabled = enabled,
            ) { Text("+", fontSize = FontSizes.title) }
            Spacer(Modifier.width(Spacing.s))
            OutlinedButton(onClick = { actions.tapTempo(System.currentTimeMillis()) }, enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = Spacing.l)) {
                Text("Tap", maxLines = 1, softWrap = false)
            }
        }
        if (stacked) {
            Column(Modifier.padding(vertical = Spacing.xs)) {
                Text("Tempo")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically, content = controls)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                Text("Tempo", Modifier.weight(1f))
                controls()
            }
        }
    }
}

@Composable
private fun GuitarGain(state: RecorderUiState, actions: RecorderActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Guitar mic gain", color = TextDim, fontSize = FontSizes.small, modifier = Modifier.weight(1f))
        Text("+${state.settings.micGainDb} dB", fontWeight = FontWeight.Bold, color = Beat)
    }
    Slider(
        value = state.settings.micGainDb.toFloat(), valueRange = 0f..30f,
        modifier = Modifier.semantics { contentDescription = "Guitar mic gain in decibels" },
        onValueChange = { actions.setMicGain(it.roundToInt()) },
    )
}

@Composable
private fun SettingChoice(
    name: String, options: List<Pair<Int, String>>, selected: Int, enabled: Boolean, change: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) { open = true }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, Modifier.weight(1f))
            Text((options.firstOrNull { it.first == selected }?.second ?: "$selected bars") + "  ▾",
                fontWeight = FontWeight.Bold)
        }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            options.forEach { (value, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; change(value) })
            }
        }
    }
}

@Composable
private fun MicCard(onAskMic: () -> Unit) {
    val context = LocalContext.current
    RCard {
        Text("Rifftape needs the microphone to record your guitar.", fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(Spacing.m))
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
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
private fun BeatRow(state: RecorderUiState, compact: Boolean, onClick: () -> Unit) {
    val canClick = !state.capturing &&
        (state.transport == Transport.Idle || state.transport == Transport.ClickOnly)
    val beats = state.settings.beatsPerBar
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = canClick, role = Role.Button,
                onClickLabel = if (state.transport == Transport.ClickOnly) "Stop click" else "Start click",
                onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = if (state.beatInBar < 0) "$beats beats"
                    else "Beat ${state.beatInBar + 1} of $beats"
            }
            .heightIn(min = 48.dp).padding(vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(beats) { i ->
            val lit = state.transport != Transport.Idle && state.beatInBar == i
            val light = if (i == 0) Accent else Cream
            val shape = if (compact) RiffleyShapes.badge else CircleShape
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val size = if (compact) Modifier.fillMaxWidth().heightIn(min = 32.dp)
                    else Modifier.widthIn(max = 64.dp).aspectRatio(1f)
                Box(
                    size.clearAndSetSemantics {}
                        .background(if (lit) light else if (compact) SurfaceHigh else Background, shape)
                        .border(if (i == 0) 2.dp else 1.dp,
                            if (lit || i == 0) light else if (compact) SurfaceHigh else Beat, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text((i + 1).toString(), color = if (lit) Background else light,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                        fontSize = if (compact || beats > 5) FontSizes.body else FontSizes.title)
                }
            }
        }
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
) {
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
private fun GuitarLane(
    state: RecorderUiState,
    actions: RecorderActions,
    window: LaneWindow,
    onWindow: (LaneWindow) -> Unit,
    picked: IntRange?,
    onPick: (IntRange?) -> Unit,
    expanded: Boolean,
    onToggle: () -> Unit,
    chords: Boolean,
    onChords: () -> Unit,
) {
    val take = state.take
    val idle = state.transport == Transport.Idle && !state.capturing && !state.exporting
    val open = expanded || state.recordingGuitar
    var more by remember { mutableStateOf(false) }
    val chordNames = !state.recordingGuitar && !take.live
    Column(Modifier.fillMaxWidth().armedEdge(state.armed == Lane.Guitar)) {
        TrackHeading(
            state, Lane.Guitar, "Guitar", Instrument.Guitar, open, onToggle,
            onMute = actions::toggleMute, onSolo = actions::toggleSolo, mixButtons = take.hasAudio,
            armed = state.armed == Lane.Guitar, onArm = { actions.arm(Lane.Guitar) },
        ) {
            if (take.hasAudio && !open) Column {
                GuitarWaveform(state, actions::trimAt, compact = true, window = window)
                if (chordNames) ChordStrip(state, window)
            }
        }
        if (!open) return@Column
        // The arrangement's ruler is the bar ruler for this lane too.
        GuitarWaveform(
            state, actions::trimAt, picked = picked, onPick = onPick,
            window = window, onWindow = onWindow, onPlayFrom = actions::setPlayFrom, ruler = false,
        )
        if (chordNames && take.hasAudio) ChordStrip(state, window)
        if (state.armed == Lane.Guitar && state.micReady) {
            Spacer(Modifier.height(Spacing.s))
            InputMeter(state.inputLevel, true)
        }
        if (!take.hasAudio || state.capturing) return@Column
        if (take.trimSeconds != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = actions::undoTrim, enabled = idle) { Text("Restore full take") }
            }
        }
        if (picked != null) {
            val from = picked.first
            val to = picked.last
            val last = takeBars(state)
            // The backend delegates deletion of the whole guitar to deleteTake().
            // Keep that action exclusively in the separate track menu.
            if (from in 1..last && to in from..last && (from > 1 || to < last)) {
                TextButton(
                    enabled = idle,
                    onClick = { onPick(null); actions.deleteBars(from, to) },
                ) {
                    Text(if (from == to) "Delete bar $from · all tracks" else "Delete bars $from–$to · all tracks",
                        color = if (idle) RecordRed else TextDim)
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically) {
            ZoomButtons(window.zoom) { z ->
                onWindow(if (z <= 1f) window.fitted() else window.transform(z))
            }
            TextButton(
                onClick = onChords, modifier = Modifier.semantics {
                    stateDescription = if (chords) "Expanded" else "Collapsed"
                },
            ) { Text(if (chords) "Chords ▴" else "Chords ▾", color = if (chords) Beat else Cream) }
            Box {
                IconButton(onClick = { more = true }, enabled = idle && picked == null) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Guitar options")
                }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    DropdownMenuItem(
                        text = { Text("Delete take and chord chart", color = RecordRed) },
                        enabled = idle && picked == null,
                        onClick = { more = false; actions.deleteTake() },
                    )
                }
            }
        }
        if (chords) {
            ChordCard(state, actions)
            if (state.part(state.bassTrack) == null) BassCard(state, actions)
        }
        VolumeRow(state.mix, Lane.Guitar, actions::setVolume)
        SoundRow(state, Lane.Guitar, soundTitle(Lane.Guitar), actions::setEffects, actions::resetEffects)
        if (picked == null) BarsCard(state, actions)
    }
}

/** Zoom the waveform out and in (pinching it works too). */
@Composable
private fun ZoomButtons(zoom: Float, onZoom: (Float) -> Unit) {
    IconButton(onClick = { onZoom(zoom / 2f) }, enabled = zoom > 1f,
        modifier = Modifier.semantics { contentDescription = "Zoom out" }) {
        Text("−", fontSize = FontSizes.title)
    }
    Text(
        if (zoom <= 1.01f) "Zoom" else "${formatZoom(zoom)}×",
        color = TextDim, fontSize = FontSizes.caption, fontFamily = RiffleyFonts.numbers,
    )
    IconButton(onClick = { onZoom(zoom * 2f) }, enabled = zoom < MAX_WAVE_ZOOM,
        modifier = Modifier.semantics { contentDescription = "Zoom in" }) {
        Text("+", fontSize = FontSizes.title)
    }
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
                .semantics { contentDescription = if (!micReady) "Microphone unavailable" else if (clipped) "Input clipping" else "Guitar input level" }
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

// ---------------------------------------------------------------- settings

@Composable
private fun ClickSettingsCard(
    settings: SongSettings,
    onVolume: (Float) -> Unit,
    onClickWhileRecording: (Boolean) -> Unit,
    onClickWhilePlaying: (Boolean) -> Unit,
    onLatency: (Int) -> Unit,
    locked: Boolean,
) {
    RCard { ClickSettings(settings, onVolume, onClickWhileRecording, onClickWhilePlaying, onLatency, locked) }
}

@Composable
private fun ClickSettings(
    settings: SongSettings,
    onVolume: (Float) -> Unit,
    onClickWhileRecording: (Boolean) -> Unit,
    onClickWhilePlaying: (Boolean) -> Unit,
    onLatency: (Int) -> Unit,
    locked: Boolean,
) {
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
        valueRange = -100f..200f, enabled = !locked,
    )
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
 * "+ Add a part" with a menu of track types: drums (pick a beat, with
 * preview) or a hummed instrument track (up to MAX_PARTS) played by the chosen sound.
 * Before the first guitar take only drums can be added, so the button is a quiet "+ Add drums".
 */
@Composable
private fun AddTrackButton(
    state: RecorderUiState,
    beforeGuitar: Boolean,
    onDrums: () -> Unit,
    onMelody: (Sound) -> Unit,
) {
    val canDrums = state.drums.chosen == null
    val canMelody = state.canAddPart && !beforeGuitar
    if (!canDrums && !canMelody) return
    var open by remember { mutableStateOf(false) }
    val enabled = state.transport == Transport.Idle && !state.exporting
    if (beforeGuitar) {
        TextButton(onClick = onDrums, enabled = enabled && state.drums.ready,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("+  Add drums", fontWeight = FontWeight.Bold) }
        return
    }
    Box {
        // Greyed out (not hidden) while playing so the page below doesn't jump.
        FilledTonalButton(
            onClick = { open = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            shape = RiffleyShapes.card,
        ) { Text("+  Add a part", fontSize = FontSizes.body, fontWeight = FontWeight.Bold) }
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
                        text = { Text(sound.label) },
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
