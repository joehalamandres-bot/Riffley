package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.riffley.app.audio.Transport
import com.riffley.app.data.Lane
import com.riffley.app.ui.theme.*

// Original line drawings in a square 100-unit view box.
internal enum class Instrument(val outline: String) {
    Kick(
        "M50 10 A37 37 0 1 1 50 84 A37 37 0 1 1 50 10 Z " +
            "M23 73 L16 91 M77 73 L84 91 M50 82 V58 M42 91 H58 " +
            "M50 46 A6 6 0 1 1 50 58 A6 6 0 1 1 50 46 Z " +
            "M28 13 L31 19 M72 13 L69 19 M10 47 H17 M83 47 H90 M28 77 L31 73 M72 77 L69 73"
    ),
    Snare(
        "M12 46 C12 30 88 30 88 46 C88 62 12 62 12 46 Z " +
            "M12 46 V74 C12 90 88 90 88 74 V46 M26 55 V74 M50 59 V80 M74 55 V74 " +
            "M8 12 L45 43 M92 9 L57 44"
    ),
    Guitar(
        "M58 47 C64 60 54 63 50 69 C47 85 35 96 19 82 C2 68 10 50 27 47 " +
            "C35 44 35 30 51 39 L76 14 L80 8 L92 20 L84 25 Z " +
            "M39 49 A7 7 0 1 1 39 63 A7 7 0 1 1 39 49 Z M21 62 L33 74 M74 18 L81 25"
    ),
    Melody("M35 70 V24 L82 13 V60 M35 36 L82 25 M35 70 A12 10 0 1 1 11 70 A12 10 0 1 1 35 70 M82 60 A12 10 0 1 1 58 60 A12 10 0 1 1 82 60"),
}

@Composable
internal fun InstrumentArt(instrument: Instrument, ink: Color, modifier: Modifier) {
    val path = remember(instrument) { PathParser().parsePathString(instrument.outline).toPath() }
    Canvas(modifier) {
        scale(size.minDimension / 100f, pivot = Offset.Zero) {
            drawPath(path, ink, style = Stroke(
                width = if (size.minDimension > Sizes.trackBadge.toPx()) 3.5f else 6f,
                cap = StrokeCap.Round, join = StrokeJoin.Round,
            ))
        }
    }
}

@Composable
internal fun TrackHeading(
    state: RecorderUiState,
    lane: Lane,
    title: String,
    instrument: Instrument,
    open: Boolean,
    toggle: () -> Unit,
    onMute: (Lane) -> Unit,
    onSolo: (Lane) -> Unit,
    /** Shows M and S (hide them on a track with nothing in it yet). */
    mixButtons: Boolean = true,
    /** Record arm: null hides the button (lanes that can't be recorded). */
    armed: Boolean? = null,
    onArm: () -> Unit = {},
    /** A short fact about the track under its name ("Rock · 2-bar loop"); null for none. */
    detail: String? = null,
    preview: @Composable () -> Unit,
) {
    val mix = state.mix[lane]
    val ink = if (mix.soloed && !mix.muted) Accent else Cream
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 296.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.35f
        val controls: @Composable () -> Unit = {
            if (mixButtons) MuteSoloButtons(state.mix, lane, onMute, onSolo, title)
            if (armed != null) ArmButton(armed, state.transport == Transport.Idle && state.recordingTrack < 0, onArm, title)
        }
        Column(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InstrumentArt(instrument, ink, Modifier.size(Sizes.trackBadge))
                Spacer(Modifier.width(Spacing.s))
                Column(Modifier.weight(1f)) {
                    Text(title, color = ink, fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    val mixNote = if (mix.muted) "Muted" else if (mix.soloed) "Solo" else null
                    if (mixNote != null || detail != null) {
                        Row {
                            if (mixNote != null) Text(mixNote, color = Accent, fontSize = FontSizes.caption)
                            if (mixNote != null && detail != null) Text("  ·  ", color = TextDim, fontSize = FontSizes.caption)
                            if (detail != null) Text(detail, color = TextDim, fontSize = FontSizes.caption, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                }
                if (!stacked) controls()
                Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                    Text(if (open) "−" else "⌄", color = TextDim, fontSize = FontSizes.title)
                }
            }
            if (stacked && (mixButtons || armed != null)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { controls() }
            }
            Box(Modifier.fillMaxWidth().alpha(if (mix.muted) 0.52f else 1f)) { preview() }
        }
    }
}

@Composable
internal fun MelodyStrip(state: RecorderUiState, hum: HumUiState, window: LaneWindow) {
    val notes = hum.notes
    if (notes.isEmpty()) {
        Text(if (hum.analysing) "Finding notes…" else "No notes", color = TextDim)
        return
    }
    val low = notes.minOf { it.midi }
    val range = (notes.maxOf { it.midi } - low).coerceAtLeast(1)
    val bar = barSecondsOf(state)
    Canvas(Modifier.fillMaxWidth().height(Sizes.noteStrip).clipToBounds()) {
        val unit = size.width / window.span
        barLines(window, bar, com.riffley.app.data.Timeline.barsFor(window.extent, bar))
        val h = Sizes.noteStroke.toPx()
        for (note in notes) {
            val y = (size.height - h) * (1f - (note.midi - low).toFloat() / range)
            drawRect(Beat, Offset(window.x(note.start, size.width), y),
                Size(((note.end - note.start) * unit).toFloat().coerceAtLeast(1f), h))
        }
        playhead(state, window)
    }
}
