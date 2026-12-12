package com.riffley.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.roundToInt
import com.riffley.app.data.Lane
import com.riffley.app.data.MAX_VOLUME
import com.riffley.app.data.Mix
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.MuteOn
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.Spacing
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim

/** DAW-style M (mute) and S (solo) buttons for a track header. */
@Composable
fun MuteSoloButtons(mix: Mix, lane: Lane, onMute: (Lane) -> Unit, onSolo: (Lane) -> Unit) {
    val m = mix[lane]
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        MixButton("M", "Mute", on = m.muted, onColor = MuteOn) { onMute(lane) }
        MixButton("S", "Solo", on = m.soloed, onColor = Beat) { onSolo(lane) }
    }
}

@Composable
private fun MixButton(letter: String, name: String, on: Boolean, onColor: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(Sizes.mixButton)
            .clip(RiffleyShapes.badge)
            .background(if (on) onColor else SurfaceHigh)
            .clickable(role = Role.Switch, onClick = onClick)
            .semantics {
                contentDescription = name
                stateDescription = if (on) "On" else "Off"
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, fontWeight = FontWeight.Black, fontSize = FontSizes.small, color = if (on) Color.Black else TextDim)
    }
}

/** A track's volume fader, shown as a percentage (100% = as recorded). */
@Composable
fun VolumeRow(mix: Mix, lane: Lane, onVolume: (Lane, Float) -> Unit) {
    val volume = mix[lane].volume
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Volume", color = TextDim, fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderLabelWidth))
        Slider(
            value = volume,
            onValueChange = { onVolume(lane, it) },
            valueRange = 0f..MAX_VOLUME,
            modifier = Modifier.weight(1f),
        )
        Text("${(volume * 100).roundToInt()}%", fontSize = FontSizes.caption, modifier = Modifier.width(Sizes.sliderValueWidth))
    }
}

/** DAW-style record arm: a red dot, filled when this track is the one Record records onto. */
@Composable
fun ArmButton(armed: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(Sizes.mixButton).clip(CircleShape)
            .border(Sizes.beatOutline, RecordRed, CircleShape)
            .background(if (armed) RecordRed else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (armed) "Armed for recording" else "Arm for recording" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(Sizes.armDot).clip(CircleShape).background(if (armed) Cream else RecordRed))
    }
}
