package com.riffley.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import com.riffley.app.audio.Transport
import com.riffley.app.data.NOTE_NAMES
import com.riffley.app.data.CAPO_OPTIONS
import com.riffley.app.data.DETUNE_OPTIONS
import com.riffley.app.data.GuitarSetup
import com.riffley.app.data.GuitarTuning
import com.riffley.app.data.Tuning
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.RiffleyFonts
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim

/** Chromatic tuner: the nearest note, how many cents off, and which string it is. */
@Composable
fun TunerCard(state: RecorderUiState, actions: RecorderActions) {
    val tuner = state.tuner
    RCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Tuner", fontWeight = FontWeight.Bold)
                if (!tuner.open) Text("Tune your guitar with the phone mic", color = TextDim, fontSize = FontSizes.caption)
            }
            if (tuner.open) {
                TextButton(onClick = actions::closeTuner) { Text("Done") }
            } else {
                TextButton(onClick = actions::openTuner, enabled = state.micReady && state.transport == Transport.Idle) { Text("Tune") }
            }
        }
        if (!tuner.open) return@RCard

        val r = tuner.reading
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                r?.name ?: "–",
                fontSize = FontSizes.countIn,
                fontWeight = FontWeight.Black,
                fontFamily = RiffleyFonts.display,
                color = when {
                    r == null -> TextDim
                    r.inTune -> Beat
                    else -> Accent
                },
            )
            Text(
                when {
                    r == null -> "Play one string"
                    r.inTune -> "In tune"
                    r.cents < 0 -> "${-r.cents} cents flat  ·  tune up"
                    else -> "${r.cents} cents sharp  ·  tune down"
                },
                color = TextDim,
                fontSize = FontSizes.body,
            )
            Spacer(Modifier.height(Spacing.ml))
            CentsMeter(r?.cents, r?.inTune == true)
            Spacer(Modifier.height(Spacing.ml))
            // The six strings of the chosen tuning, the nearest one lit.
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.l)) {
                GuitarSetup.tunedStrings(state.settings.tuning, state.settings.detune).forEachIndexed { i, midi ->
                    Text(
                        NOTE_NAMES[Math.floorMod(midi, 12)],
                        fontWeight = if (i == tuner.nearestString) FontWeight.Black else FontWeight.Normal,
                        color = if (i == tuner.nearestString) Accent else TextDim,
                        fontSize = FontSizes.title,
                        modifier = Modifier.width(Sizes.mixButton),
                    )
                }
            }
            Spacer(Modifier.height(Spacing.l))
            GuitarSetupSection(state, actions)
        }
    }
}

/** A bar from -50 to +50 cents with a needle; the middle band is "in tune". */
@Composable
private fun CentsMeter(cents: Int?, inTune: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(Sizes.meterHeight * 4)) {
        val mid = size.width / 2f
        val band = size.width * Tuning.IN_TUNE_BAND
        drawRect(SurfaceHigh)
        drawRect(Beat.copy(alpha = 0.35f), topLeft = Offset(mid - band / 2, 0f), size = androidx.compose.ui.geometry.Size(band, size.height))
        if (cents != null) {
            val x = mid + cents / 50f * mid
            drawLine(if (inTune) Beat else Accent, Offset(x, 0f), Offset(x, size.height), strokeWidth = 8f)
        }
    }
}

/**
 * How the guitar is set up for this idea: tuning, detune and capo. The tuner
 * tunes to it and chord detection listens for it. Saved with the idea.
 */
@Composable
private fun GuitarSetupSection(state: RecorderUiState, actions: RecorderActions) {
    val st = state.settings
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text("Tuning", fontWeight = FontWeight.Bold)
        Box {
            OutlinedButton(onClick = { menu = true }) { Text(st.tuning.label) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (t in GuitarTuning.entries) {
                    DropdownMenuItem(text = { Text(t.label) }, onClick = { menu = false; actions.setTuning(t) })
                }
            }
        }
        Text("Detune the whole guitar", color = TextDim, fontSize = FontSizes.caption)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for ((d, label) in DETUNE_OPTIONS) {
                FilterChip(selected = st.detune == d, onClick = { actions.setDetune(d) }, label = { Text(label) })
            }
        }
        Text("Capo", color = TextDim, fontSize = FontSizes.caption)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (fret in CAPO_OPTIONS) {
                FilterChip(
                    selected = st.capo == fret,
                    onClick = { actions.setCapo(fret) },
                    label = { Text(if (fret == 0) "None" else "Fret $fret") },
                )
            }
        }
    }
}
