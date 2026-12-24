package com.riffley.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface as DialogSurface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.riffley.app.audio.Transport
import com.riffley.app.data.Lane
import com.riffley.app.ui.theme.*

/** The engine may have accepted Record before the first count-in status tick. */
internal val RecorderUiState.capturing: Boolean
    get() = recordingTrack >= 0 || transport == Transport.CountIn || transport == Transport.Recording

@Composable
internal fun PlaybackBar(
    state: RecorderUiState,
    actions: RecorderActions,
    selected: IntRange?,
    clear: () -> Unit,
    short: Boolean,
    toStart: () -> Unit,
) {
    val active = state.capturing
    val playing = state.transport == Transport.Playing
    val idle = state.transport == Transport.Idle && !active && !state.exporting
    // The contract exposes one callback. Only actual Undo labels are safe to
    // abbreviate to "Undo" or invoke directly from the transport.
    val reviewLabel = state.undoLabel?.takeUnless { it == "Undo" || it.startsWith("Undo ") }
    val armed = state.armed
    val destination = when (armed) {
        null -> "Nothing armed"
        is Lane.Part -> "Record " + (state.partNames[armed.index] ?: "melody").lowercase()
        else -> "Record guitar"
    }
    val recordLabel = when {
        state.transport == Transport.CountIn -> "Cancel"
        active -> "Stop"
        else -> destination
    }
    val seconds = if (playing || active) state.positionSeconds else state.playFromSeconds
    val bar = if (playing || active) state.bar else 1 + (seconds / barSecondsOf(state) + 1e-6).toInt()
    val canSeek = state.take.hasAudio && !active && !state.exporting
    Column(Modifier.fillMaxWidth().background(Background).navigationBarsPadding()) {
        HorizontalDivider(color = SurfaceHigh)
        if (state.unsaved != null) {
            // Cap long warnings on small displays so recovery never displaces Stop. The message scrolls
            // inside the banner; Retry, Save as new idea and Discard stay in view, wrapping if they must.
            UnsavedBanner(state, actions,
                maxHeight = if (short) (LocalConfiguration.current.screenHeightDp * 0.45f).dp else 220.dp)
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (short) 28.dp else 44.dp)
                .padding(horizontal = Spacing.xl),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(formatTime(seconds), fontSize = FontSizes.small, color = TextDim)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                when {
                    state.transport == Transport.CountIn -> Status("Count-in  ${state.countInLeft}", Accent)
                    active -> Status(if (state.transport == Transport.Recording) "Recording" else "Starting…", RecordRed)
                    selected != null -> TextButton(onClick = clear) { Text("Clear selection") }
                    playing -> Status("Playing", Beat)
                    state.transport == Transport.ClickOnly -> {
                        if (state.take.hasAudio && armed == Lane.Guitar) Status(guitarMode(state), Accent)
                        else Status("Click on", Beat)
                    }
                    state.exporting -> Status("Mixing…", TextDim)
                    state.take.hasAudio && armed == Lane.Guitar -> GuitarStart(state, actions)
                    state.undoLabel != null && reviewLabel == null -> Status(state.undoLabel, TextDim)
                }
            }
            Text(if (bar > 0) "Bar $bar" else "", fontSize = FontSizes.small, color = TextDim)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = if (short) 0.dp else Spacing.xs),
            verticalAlignment = Alignment.Top,
        ) {
            TransportKey("To start", enabled = canSeek, short = short, onClick = toStart) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(3.dp, 20.dp).background(Cream))
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(26.dp).scale(-1f, 1f), tint = Cream)
                }
            }
            TransportKey(
                if (playing) "Stop" else "Play", color = Cream, short = short,
                enabled = playing || canSeek, onClick = actions::onPlayPressed,
            ) {
                if (playing) StopMark() else Icon(Icons.Default.PlayArrow, null, Modifier.size(34.dp), tint = Background)
            }
            TransportKey(
                recordLabel, color = RecordRed, primary = true, short = short,
                enabled = active || (!playing && !state.exporting && armed != null && selected == null),
                onClick = actions::onRecordPressed,
            ) {
                if (active) StopMark() else Box(Modifier.size(22.dp).background(Background, CircleShape))
            }
            if (reviewLabel != null) {
                RecoveryKey(reviewLabel, idle, short, onConfirm = actions::undo)
            } else TransportKey(
                // The guitar mode or selection can occupy the status line. Keep the
                // edit visible here, with the complete action exposed to TalkBack.
                if (idle && !short && (selected != null || (state.take.hasAudio && armed == Lane.Guitar)))
                    state.undoLabel ?: "Undo" else "Undo",
                spoken = state.undoLabel ?: "Undo", enabled = idle && state.undoLabel != null,
                short = short, onClick = actions::undo,
            ) {
                androidx.compose.foundation.Canvas(Modifier.size(26.dp)) {
                    val arrow = androidx.compose.ui.graphics.Path().apply {
                        moveTo(0.38f * size.width, 0.18f * size.height)
                        lineTo(0.1f * size.width, 0.46f * size.height)
                        lineTo(0.38f * size.width, 0.74f * size.height)
                        moveTo(0.12f * size.width, 0.46f * size.height)
                        lineTo(0.57f * size.width, 0.46f * size.height)
                        quadraticTo(size.width * .9f, size.height * .46f, size.width * .9f, size.height * .84f)
                    }
                    drawPath(arrow, Cream, style = androidx.compose.ui.graphics.drawscope.Stroke(2.6.dp.toPx()))
                }
            }
        }
    }
}

@Composable
private fun RowScope.RecoveryKey(label: String, idle: Boolean, short: Boolean, onConfirm: () -> Unit) {
    // A different idea, action or transport state must dismiss any pending choice.
    var reviewing by remember(label, idle) { mutableStateOf(false) }
    TransportKey(
        "Review", spoken = "Review recovery action", enabled = idle, short = short,
        onClick = { reviewing = true },
    ) {
        Icon(Icons.Default.Warning, null, Modifier.size(26.dp), tint = Accent)
    }
    if (idle && reviewing) {
        Dialog(onDismissRequest = { reviewing = false }) {
            DialogSurface(shape = RiffleyShapes.card, color = Surface, contentColor = Cream) {
                // Scroll the whole prompt, including the buttons, on short displays.
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Spacing.xl),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    Text("Review recovery action", fontWeight = FontWeight.Bold)
                    if (label == "Keep current, set old copies aside") {
                        Text("Your current recordings will stay in place. Old copies will be set aside " +
                            "on this phone. You’ll lose the Undo steps that rely on them.")
                    }
                    TextButton(
                        onClick = { reviewing = false; onConfirm() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(label, textAlign = TextAlign.Center) }
                    TextButton(onClick = { reviewing = false }, modifier = Modifier.fillMaxWidth()) {
                        Text("Cancel")
                    }
                }
            }
        }
    }
}

@Composable
private fun Status(text: String, color: Color) {
    Text(text, color = color, fontSize = FontSizes.small, fontWeight = FontWeight.Bold,
        maxLines = 2, textAlign = TextAlign.Center)
}

private fun guitarMode(state: RecorderUiState): String =
    // Non-breaking spaces keep "bar 12" together, so a narrow screen wraps between the words before it.
    if (state.continueTake) "Continue at bar\u00A0${state.continueFromBar}" else "Replace from bar\u00A01"

/** No timeline selection or play marker is passed to the recording action. */
@Composable
private fun GuitarStart(state: RecorderUiState, actions: RecorderActions) {
    var menu by remember { mutableStateOf(false) }
    val next = "Continue at bar ${state.continueFromBar}"
    val label = guitarMode(state)
    Box {
        TextButton(onClick = { menu = true }, contentPadding = PaddingValues(horizontal = Spacing.s)) {
            // Narrow screens and large text wrap onto a second line; the mode and its bar are never cut off.
            Text("$label\u00A0▾", color = Accent, textAlign = TextAlign.Center, fontSize = FontSizes.small, maxLines = 2)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text("Start over from bar 1") },
                onClick = { menu = false; actions.setContinueTake(false) },
            )
            DropdownMenuItem(
                text = { Text(next) },
                onClick = { menu = false; actions.setContinueTake(true) },
            )
        }
    }
}

@Composable
private fun StopMark() {
    Box(Modifier.size(21.dp).background(Background, RiffleyShapes.small))
}

@Composable
private fun RowScope.TransportKey(
    label: String,
    spoken: String = label,
    enabled: Boolean,
    short: Boolean,
    onClick: () -> Unit,
    color: Color = Color.Transparent,
    primary: Boolean = false,
    glyph: @Composable () -> Unit,
) {
    Column(
        Modifier.weight(if (primary) 1.52f else 1f)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(if (short) 48.dp else 64.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(if (short) 46.dp else if (primary) 62.dp else 52.dp)
                .background(color, CircleShape), contentAlignment = Alignment.Center) { glyph() }
        }
        Text(label, Modifier.clearAndSetSemantics {}, color = Cream, fontWeight = FontWeight.Bold,
            fontSize = 14.sp, lineHeight = 17.sp, textAlign = TextAlign.Center,
            // "Record upright bass 2" wraps onto as many lines as it needs: the destination is never cut off.
            minLines = if (short) 1 else 2, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}
