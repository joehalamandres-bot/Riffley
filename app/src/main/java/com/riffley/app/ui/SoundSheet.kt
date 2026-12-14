@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.riffley.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.riffley.app.data.CompType
import com.riffley.app.data.DelayType
import com.riffley.app.data.FxLabels
import com.riffley.app.data.Lane
import com.riffley.app.data.ReverbType
import com.riffley.app.data.TrackFx
import com.riffley.app.ui.theme.Accent
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.Surface
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim

/**
 * A track's "Sound" line, shown under its volume: what the track sounds like
 * in a few words ("Room reverb 22% · Centre"). Tapping it opens [SoundSheet]. The
 * defaults are already tuned, so most people never need to open it.
 */
@Composable
fun SoundRow(state: RecorderUiState, lane: Lane, title: String, onChange: (Lane, TrackFx) -> Unit, onReset: (Lane) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val fx = state.fx[lane]
    Row(
        Modifier.fillMaxWidth().heightIn(min = Sizes.tempoButton)
            .clickable(role = Role.Button, onClickLabel = "Change the sound") { open = true },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Sound", color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderLabelWidth))
        Text(FxLabels.summary(fx), fontSize = FontSizes.caption, modifier = Modifier.weight(1f))
        Text("Change ›", color = TextDim, fontSize = FontSizes.caption)
    }
    if (open) {
        SoundSheet(
            title = title,
            fx = fx,
            isDefault = state.fx.isDefault(lane),
            onChange = { onChange(lane, it) },
            onReset = { onReset(lane) },
            onClose = { open = false },
        )
    }
}

@Composable
private fun SoundSheet(
    title: String,
    fx: TrackFx,
    isDefault: Boolean,
    onChange: (TrackFx) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Surface,
    ) {
        SoundPanel(title, fx, isDefault, onChange, onReset)
    }
}

@Composable
internal fun SoundPanel(
    title: String,
    fx: TrackFx,
    isDefault: Boolean,
    onChange: (TrackFx) -> Unit,
    onReset: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.xl).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Row(Modifier.heightIn(min = Sizes.controlHeight), verticalAlignment = Alignment.CenterVertically) {
            Text("$title sound", fontWeight = FontWeight.Bold, fontSize = FontSizes.title, modifier = Modifier.weight(1f))
            if (!isDefault) TextButton(onClick = onReset) { Text("Back to default") }
        }
        Spacer(Modifier.height(Spacing.m))

        FxSlider("Reverb", fx.room, 0f..1f, FxLabels.percent(fx.room),
            type = { TypePicker(fx.reverbType, ReverbType.entries, { it.label }) { onChange(fx.copy(reverbType = it)) } },
        ) { onChange(fx.copy(room = it)) }
        FxSlider("Delay", fx.echo, 0f..1f, FxLabels.percent(fx.echo),
            type = { TypePicker(fx.delayType, DelayType.entries, { it.label }) { onChange(fx.copy(delayType = it)) } },
        ) { onChange(fx.copy(echo = it)) }
        FxSlider("Pan", fx.pan, -1f..1f, FxLabels.pan(fx.pan),
            snapTo = 0f) { onChange(fx.copy(pan = it)) }
        FxSlider("Compression", fx.evenOut, 0f..1f, FxLabels.percent(fx.evenOut),
            type = { TypePicker(fx.compType, CompType.entries, { it.label }) { onChange(fx.copy(compType = it)) } },
        ) { onChange(fx.copy(evenOut = it)) }

        Spacer(Modifier.height(Spacing.m))
        Text("EQ", fontWeight = FontWeight.Bold)
        val db = -TrackFx.MAX_DB..TrackFx.MAX_DB
        FxSlider("Bass", fx.bass, db, FxLabels.db(fx.bass), snapTo = 0f) {
            onChange(fx.copy(bass = it))
        }
        FxSlider("Middle", fx.middle, db, FxLabels.db(fx.middle), snapTo = 0f) {
            onChange(fx.copy(middle = it))
        }
        FxSlider("Treble", fx.treble, db, FxLabels.db(fx.treble), snapTo = 0f) {
            onChange(fx.copy(treble = it))
        }
        Spacer(Modifier.height(Spacing.xl))
    }
}

/**
 * A labelled slider. snapTo: a value the thumb sticks to when close (centre,
 * 0 dB). type: an optional picker shown after the label (reverb, delay and
 * compression types).
 */
@Composable
private fun FxSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    snapTo: Float? = null,
    type: (@Composable () -> Unit)? = null,
    onValue: (Float) -> Unit,
) {
    val span = range.endInclusive - range.start
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Sizes.controlHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            Text(label, fontWeight = FontWeight.SemiBold, fontSize = FontSizes.small)
            // Measure the value first so a long type can wrap without displacing it.
            Box(Modifier.weight(1f)) { type?.invoke() }
            Text(valueText, color = TextDim, fontSize = FontSizes.caption)
        }
        Slider(
            value = value,
            onValueChange = { v -> onValue(if (snapTo != null && kotlin.math.abs(v - snapTo) < span * 0.03f) snapTo else v) },
            valueRange = range,
        )
    }
}

/** The visible pill is compact, but the full height of its row accepts taps. */
@Composable
private fun <T> TypePicker(current: T, all: List<T>, label: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "Choose type") { open = true }
                .heightIn(min = Sizes.controlHeight),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier.background(SurfaceHigh, CircleShape)
                    .padding(start = Spacing.l, end = Spacing.m, top = Spacing.s, bottom = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    label(current), modifier = Modifier.weight(1f, fill = false),
                    color = Cream, fontWeight = FontWeight.Medium, fontSize = FontSizes.small,
                )
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(Sizes.menuIcon), tint = Accent)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (item in all) {
                val active = item == current
                DropdownMenuItem(
                    text = { Text(label(item), color = if (active) Accent else Cream) },
                    trailingIcon = {
                        if (active) Icon(Icons.Default.Check, contentDescription = null, tint = Accent)
                    },
                    modifier = Modifier.semantics { selected = active },
                    onClick = { open = false; onPick(item) },
                )
            }
        }
    }
}

/** The track names used as the sheet's title. */
internal fun soundTitle(lane: Lane): String = when (lane) {
    Lane.Guitar -> "Guitar"
    Lane.Drums -> "Drums"
    else -> "Melody"
}
