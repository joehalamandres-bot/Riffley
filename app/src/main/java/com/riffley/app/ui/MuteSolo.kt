package com.riffley.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.dp
import com.riffley.app.data.Lane
import com.riffley.app.data.MAX_VOLUME
import com.riffley.app.data.Mix
import com.riffley.app.ui.theme.Beat
import com.riffley.app.ui.theme.Cream
import com.riffley.app.ui.theme.FontSizes
import com.riffley.app.ui.theme.MuteOn
import com.riffley.app.ui.theme.RecordRed
import com.riffley.app.ui.theme.RiffleyShapes
import com.riffley.app.ui.theme.Sizes
import com.riffley.app.ui.theme.SurfaceHigh
import com.riffley.app.ui.theme.TextDim
import kotlin.math.roundToInt

/** DAW-style M (mute) and S (solo) buttons for a track header. */
@Composable
fun MuteSoloButtons(mix: Mix, lane: Lane, onMute: (Lane) -> Unit, onSolo: (Lane) -> Unit, track: String = "") {
    val m = mix[lane]
    Row {
        MixButton("M", "Mute $track", on = m.muted, onColor = MuteOn) { onMute(lane) }
        MixButton("S", "Solo $track", on = m.soloed, onColor = Beat) { onSolo(lane) }
    }
}

@Composable
private fun MixButton(letter: String, name: String, on: Boolean, onColor: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clickable(role = Role.Switch, onClick = onClick)
            .semantics {
                contentDescription = name
                stateDescription = if (on) "On" else "Off"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(34.dp).clip(RiffleyShapes.badge).background(if (on) onColor else SurfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text(letter, fontWeight = FontWeight.Bold, color = if (on) Color.Black else Cream)
            if (on) Box(Modifier.align(Alignment.BottomCenter).size(14.dp, 3.dp).background(Color.Black))
        }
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
fun ArmButton(armed: Boolean, enabled: Boolean, onClick: () -> Unit, track: String = "") {
    Box(
        Modifier.size(48.dp)
            .clickable(enabled = enabled, role = Role.Switch, onClick = onClick)
            .semantics {
                contentDescription = "Arm $track for recording"
                stateDescription = if (armed) "Armed" else "Off"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(23.dp).border(2.dp, if (armed) RecordRed else TextDim, CircleShape))
        if (armed) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(RecordRed))
            Box(Modifier.size(3.dp, 29.dp).background(RecordRed))
        }
    }
}
