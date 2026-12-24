@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.riffley.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.Cream
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.riffley.app.audio.Transport
import com.riffley.app.data.DrumPad
import com.riffley.app.data.Groove
import com.riffley.app.data.Lane
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlinx.coroutines.launch

/**
 * The drum track and the drum finder: tap a rough kick and snare beat along
 * with the song, then try and pick from real drummers' grooves that match.
 */
@Composable
internal fun DrumCard(state: RecorderUiState, actions: RecorderActions, window: LaneWindow? = null) {
    val drums = state.drums
    val chosen = drums.chosen
    var open by rememberSaveable { mutableStateOf(false) }
    if (!drums.finderOpen && chosen != null) {
        // The groove only plays in 4/4 (the library has nothing else): say so rather than draw loops.
        val plays = state.settings.beatsPerBar == 4
        TrackHeading(
            state, Lane.Drums, "Drums", Instrument.Snare, open, { open = !open },
            onMute = actions::toggleMute, onSolo = actions::toggleSolo,
            detail = if (plays) "${chosen.style} · ${Groove.BARS}-bar loop" else chosen.style,
        ) {
            when {
                !plays -> Text("Silent: drums play in 4/4 only", color = TextDim, fontSize = FontSizes.small)
                window != null && state.songBars > 0 -> DrumStrip(state, window)
            }
        }
        if (!open) return
    }
    Column(Modifier.fillMaxWidth()) {
        if (drums.finderOpen) {
            Text("Tap a rhythm", fontWeight = FontWeight.Bold, fontSize = FontSizes.brand)
        } else if (chosen != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                // Greyed out while playing rather than hidden, so the card keeps its height.
                TextButton(onClick = actions::removeDrums, enabled = state.transport == Transport.Idle) { Text("Remove") }
            }
            VolumeRow(state.mix, Lane.Drums, actions::setVolume)
            SoundRow(state, Lane.Drums, soundTitle(Lane.Drums), actions::setEffects, actions::resetEffects)
            Text("${chosen.style} · recorded at ${chosen.originalBpm} BPM", color = TextDim, fontSize = FontSizes.small)
        }

        if (!drums.finderOpen) {
            Spacer(Modifier.height(Spacing.ml))
            Button(onClick = actions::openDrumFinder, enabled = drums.ready && state.transport == Transport.Idle) {
                Text(if (chosen == null) "Find drums" else "Change drums")
            }
            return@Column
        }

        Spacer(Modifier.height(Spacing.ml))
        if (drums.needsFourFour) {
            Text("The drum finder works in 4/4 for now. Set the time signature to 4/4 and try again.", fontSize = FontSizes.small)
            TextButton(onClick = actions::closeDrumFinder) { Text("Close") }
            return@Column
        }
        val tappingNow = drums.tapping && state.transport != Transport.Idle
        Spacer(Modifier.height(Spacing.ml))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.l)) {
            TapPad("Kick", DrumPad.Kick, Beat, actions, Modifier.weight(1f))
            TapPad("Snare", DrumPad.Snare, Accent, actions, Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${drums.kickTaps} kicks  ·  ${drums.snareTaps} snares",
                color = TextDim,
                fontSize = FontSizes.caption,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = actions::onDrumTapPlayPressed) {
                Text(if (tappingNow) "Stop" else if (drums.kickTaps + drums.snareTaps > 0) "Tap again" else "Tap along")
            }
            if (drums.kickTaps + drums.snareTaps > 0) TextButton(onClick = actions::clearDrumTaps) { Text("Clear") }
            TextButton(onClick = actions::closeDrumFinder) { Text("Close") }
        }

        fun playing(g: GrooveUi) = drums.auditioningId == g.id && state.transport == Transport.Playing
        if (drums.matches.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.ml))
            Text("Best matches", fontWeight = FontWeight.Bold)
            for (match in drums.matches) GrooveRow(match, playing(match), actions)
        }

        if (drums.styles.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.ml))
            Text("Browse by style", fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                for (style in drums.styles) {
                    FilterChip(
                        selected = drums.browseStyle == style,
                        onClick = { actions.browseDrumStyle(style) },
                        label = { Text(style) },
                    )
                }
            }
            for (g in drums.browse) GrooveRow(g, playing(g), actions)
        }
        Spacer(Modifier.height(Spacing.ml))
        Text(DRUM_CREDITS, color = TextDim, fontSize = FontSizes.tiny)
    }
}

/** Required credit for the groove library (CC BY 4.0); the kit is CC0 but credited too. */
const val DRUM_CREDITS = "Grooves from the Groove MIDI Dataset by Google Magenta (CC BY 4.0), cut into 2-bar loops. " +
    "Drum sounds from Big Rusty Drums by Karoryfer Samples (CC0)."

/** A big pad that plays its drum and records the tap the moment the finger lands. */
@Composable
private fun TapPad(label: String, pad: DrumPad, color: Color, actions: RecorderActions, modifier: Modifier) {
    val flash = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(
        modifier
            .height(Sizes.drumPad)
            .clip(RiffleyShapes.card)
            .background(lerp(color, Cream, flash.value))
            .semantics { contentDescription = label; role = Role.Button }
            .pointerInput(pad) {
                detectTapGestures(onPress = {
                    actions.tapDrum(pad)
                    scope.launch {
                        flash.snapTo(1f)
                        flash.animateTo(0f, tween(180))
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            InstrumentArt(
                if (pad == DrumPad.Kick) Instrument.Kick else Instrument.Snare,
                Background, Modifier.size(Sizes.padArt),
            )
            Spacer(Modifier.height(Spacing.m))
            Text(label, fontWeight = FontWeight.Black, fontSize = FontSizes.title, color = Background)
        }
    }
}

/** A groove to try: Preview plays it with the song (press again to stop), Add puts it on the drum track. */
@Composable
private fun GrooveRow(groove: GrooveUi, playing: Boolean, actions: RecorderActions) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RiffleyShapes.panel)
            .background(if (playing) SurfaceHigh else Color.Transparent)
            .clickable { actions.auditionGroove(groove.id) }
            .padding(vertical = Spacing.s, horizontal = Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(Sizes.previewButton)
                .clip(CircleShape)
                .background(if (playing) Accent else Cream)
                .semantics { contentDescription = if (playing) "Stop preview" else "Preview ${groove.style}" },
            contentAlignment = Alignment.Center,
        ) {
            if (playing) Box(Modifier.size(Sizes.previewGlyph * 0.7f).clip(RiffleyShapes.small).background(Background))
            else Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Background, modifier = Modifier.size(Sizes.previewGlyph))
        }
        Spacer(Modifier.width(Spacing.m))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (groove.percent != null) {
                    Text("${groove.percent}%  ", fontWeight = FontWeight.Black, fontFamily = RiffleyFonts.numbers)
                }
                Text(groove.style, fontWeight = FontWeight.Bold)
            }
            Text(
                if (playing) "Previewing with your song" else "Drummer ${groove.drummer}  ·  played at ${groove.originalBpm} BPM",
                color = TextDim,
                fontSize = FontSizes.caption,
                // One line either way, so starting a preview doesn't change the row's height.
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = { actions.useGroove(groove.id) }) { Text("Add") }
    }
}
