package com.riffley.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.riffley.app.data.BassStyle
import com.riffley.app.data.Chord
import com.riffley.app.data.ChordChart
import com.riffley.app.data.ChordQuality
import com.riffley.app.data.ChordShape
import com.riffley.app.data.ChordSpan
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.Sound
import com.riffley.app.data.TrackFx
import com.riffley.app.ui.theme.Background
import com.riffley.app.ui.theme.RiffleyTheme
import com.riffley.app.ui.theme.Spacing

private val chartForPreview = ChordChart(4, listOf(ChordSpan(0, 4, Chord(0, ChordQuality.Major))))

@Composable
private fun PhoneColumn(content: @Composable () -> Unit) {
    RiffleyTheme {
        Surface(color = Background) {
            Column(Modifier.fillMaxWidth().padding(Spacing.xxl)) { content() }
        }
    }
}

@Preview(name = "Bass • first write", widthDp = 320, fontScale = 1.15f)
@Composable
private fun FirstBassPreview() = PhoneColumn {
    val state = SampleStates.withTake.copy(chords = ChordsUiState(chart = chartForPreview))
    BassCard(state, NoOpActions) {}
}

@Preview(name = "Bass • playing with hand edits", widthDp = 390)
@Composable
private fun LiveBassPreview() = PhoneColumn {
    val notes = List(8) { PlayedNote(it * 2.0, it * 2.0 + 1.5, 36 + it % 3) }
    val hum = HumUiState(settings = HumSettings(sound = Sound.SoftBass, partId = 1L), notes = notes, edited = true)
    var activeStyle by remember { mutableStateOf(BassStyle.FollowKick) }
    val state = SampleStates.playing.copy(
        parts = listOf(hum),
        chords = ChordsUiState(
            chart = chartForPreview, bassStyle = activeStyle, bassPart = hum.index,
            bassPartId = hum.settings.partId, written = notes.dropLast(1),
        ),
    )
    val actions = remember {
        object : RecorderActions by NoOpActions {
            override fun setBassStyle(style: BassStyle) { activeStyle = style }
        }
    }
    BassCard(state, actions) {
        TrackHeading(
            state, hum.lane, hum.settings.sound.label, Instrument.Melody, false, {},
            actions::toggleMute, actions::toggleSolo, armed = false,
        ) { MelodyStrip(state, hum) }
    }
}

@Preview(name = "Harmony • piano", widthDp = 320)
@Preview(name = "Harmony • larger type", widthDp = 360, fontScale = 1.4f)
@Composable
private fun HarmonyPreview() = PhoneColumn {
    var settings by remember {
        mutableStateOf(HumSettings(sound = Sound.Piano, chords = true, chordShape = ChordShape.OnTop))
    }
    HarmonyRow(settings) { settings = it(settings) }
}

@Preview(name = "About • compact screen", widthDp = 360, heightDp = 500)
@Composable
private fun AboutPreview() = PhoneColumn {
    BuildLine {}
    AboutPanel {}
}

@Preview(name = "Sound • tap a type to change it", widthDp = 320, heightDp = 740)
@Composable
private fun SoundPreview() {
    val defaults = TrackFx.defaultFor(Lane.Guitar)
    var fx by remember { mutableStateOf(defaults) }
    RiffleyTheme {
        Surface {
            SoundPanel("Guitar", fx, fx == defaults, onChange = { fx = it }, onReset = { fx = defaults })
        }
    }
}
