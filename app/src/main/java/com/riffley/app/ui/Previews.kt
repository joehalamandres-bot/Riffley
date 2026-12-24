package com.riffley.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.ui.theme.RiffleyTheme
import kotlin.math.abs
import kotlin.math.sin

/** Actions that do nothing, for previews and design work. */
object NoOpActions : RecorderActions {
    override fun onRecordPressed() {}
    override fun onPlayPressed() {}
    override fun setPlayFrom(seconds: Double) {}
    override fun onMetronomePressed() {}
    override fun toggleMute(lane: com.riffley.app.data.Lane) {}
    override fun openDrumFinder() {}
    override fun openTuner() {}
    override fun closeTuner() {}
    override fun onDrumTapPlayPressed() {}
    override fun tapDrum(pad: com.riffley.app.data.DrumPad) {}
    override fun clearDrumTaps() {}
    override fun auditionGroove(id: Int) {}
    override fun browseDrumStyle(style: String) {}
    override fun useGroove(id: Int) {}
    override fun closeDrumFinder() {}
    override fun removeDrums() {}
    override fun toggleSolo(lane: com.riffley.app.data.Lane) {}
    override fun setVolume(lane: com.riffley.app.data.Lane, volume: Float) {}
    override fun setEffects(lane: com.riffley.app.data.Lane, fx: com.riffley.app.data.TrackFx) {}
    override fun resetEffects(lane: com.riffley.app.data.Lane) {}
    override fun setBpm(bpm: Int) {}
    override fun nudgeBpm(delta: Int) {}
    override fun tapTempo(nowMillis: Long) {}
    override fun setBeatsPerBar(beats: Int) {}
    override fun setCountInBars(bars: Int) {}
    override fun setRecordBars(bars: Int) {}
    override fun setClickVolume(v: Float) {}
    override fun setClickWhileRecording(on: Boolean) {}
    override fun setClickWhilePlaying(on: Boolean) {}
    override fun setLatencyOffset(ms: Int) {}
    override fun setMicGain(db: Int) {}
    override fun deleteTake() {}
    override fun deleteBars(fromBar: Int, toBar: Int) {}
    override fun trimAt(seconds: Double) {}
    override fun undoTrim() {}
    override fun undo() {}
    override fun arm(lane: com.riffley.app.data.Lane) {}
    override fun addPart(sound: com.riffley.app.data.Sound): Int = -1
    override fun removeEmptyPart(part: Int) {}
    override fun updateHum(part: Int, change: (HumSettings) -> HumSettings) {}
    override fun guessKey(part: Int) {}
    override fun deleteHum(part: Int) {}
    override fun editNote(part: Int, index: Int, note: com.riffley.app.data.PlayedNote) {}
    override fun deleteNote(part: Int, index: Int) {}
    override fun evenNoteVelocities(part: Int) {}
    override fun quantizeNotes(part: Int, beats: Double) {}
    override fun setContinueTake(on: Boolean) {}
    override fun repeatBars(fromBar: Int, toBar: Int, times: Int) {}
    override fun saveIdea(name: String?) {}
    override fun discardUnsaved() {}
    override fun saveUnsavedAsNewIdea() {}
    override fun newIdea() {}
    override fun openIdeas() {}
    override fun closeIdeas() {}
    override fun openIdea(id: String) {}
    override fun renameIdea(id: String, name: String) {}
    override fun deleteIdea(id: String) {}
    override fun shareIdea() {}
    override fun shareOpened() {}
    override fun dismissMessage() {}
    override fun setTuning(tuning: com.riffley.app.data.GuitarTuning) {}
    override fun setDetune(semitones: Int) {}
    override fun setCapo(fret: Int) {}
    override fun findChords() {}
    override fun setChord(span: Int, chord: com.riffley.app.data.Chord?) {}
    override fun splitChord(span: Int) {}
    override fun joinChord(span: Int) {}
    override fun setBassStyle(style: com.riffley.app.data.BassStyle) {}
    override fun writeBass() {}
    override fun resetChordLearning() {}
    override fun confirmChart() {}
    override fun setCollectTestTakes(on: Boolean) {}
    override fun deleteTestTakes() {}
}

/** Example states to design against, without a phone or the audio engine. */
object SampleStates {
    private val strumming = FloatArray(1700) { i ->
        if (i >= 1600) 0.01f else (0.25f + 0.5f * abs(sin(i / 50.0 * Math.PI)).toFloat())
    }

    val empty = RecorderUiState(engineReady = true, micReady = true)

    val withTake = empty.copy(
        take = TakeUi(seconds = 17.0, trimSeconds = 16.0, autoTrimmed = true, peaks = strumming),
        inputLevel = 0.3f,
    )

    val countIn = withTake.copy(transport = Transport.CountIn, beatInBar = 1, beatCounter = 1, countInLeft = 3)

    val playing = withTake.copy(
        transport = Transport.Playing, beatInBar = 0, beatCounter = 12, bar = 4, positionSeconds = 6.2,
    )

    // A populated four-track idea at 96 BPM in 4/4 (2.5 s bars): 8 bars of guitar with chords, the bass
    // written from those chords (still following them), a drum groove, and a hummed piano line.
    private const val BAR = 2.5
    private val guitarPeaks = FloatArray(2000) { i ->
        val beat = (i % 62) / 62f
        (0.2f + 0.6f * (1f - beat) * (0.75f + 0.25f * sin(i / 310.0 * Math.PI).toFloat())).coerceIn(0f, 1f)
    }
    private val progression = listOf(
        com.riffley.app.data.Chord(7, com.riffley.app.data.ChordQuality.Major),   // G
        com.riffley.app.data.Chord(2, com.riffley.app.data.ChordQuality.Major),   // D
        com.riffley.app.data.Chord(4, com.riffley.app.data.ChordQuality.Minor),   // Em
        com.riffley.app.data.Chord(0, com.riffley.app.data.ChordQuality.Major),   // C
    )
    private val chart = com.riffley.app.data.ChordChart(
        beatsPerBar = 4,
        spans = List(8) { bar -> com.riffley.app.data.ChordSpan(bar * 4, 4, progression[bar % 4]) },
        keyRoot = 7, bpm = 96,
    )
    private val bassNotes = List(16) { half ->
        val root = progression[(half / 2) % 4].root
        com.riffley.app.data.PlayedNote(half * BAR / 2, half * BAR / 2 + BAR / 2 - 0.05, 36 + root + if (half % 2 == 1) 7 else 0)
    }
    private val pianoNotes = listOf(67, 69, 71, 74, 72, 71, 69, 67, 64, 66, 67, 69, 71, 69, 67, 62).mapIndexed { n, midi ->
        val start = 2 * BAR + n * BAR / 4
        com.riffley.app.data.PlayedNote(start, start + BAR / 4 - 0.08, midi)
    }
    private val bass = HumUiState(
        index = 0, settings = HumSettings(sound = com.riffley.app.data.Sound.Bass, partId = 11L), notes = bassNotes,
    )
    private val piano = HumUiState(
        index = 1, settings = HumSettings(sound = com.riffley.app.data.Sound.Piano, partId = 12L),
        hasTake = true, notes = pianoNotes,
    )

    val fourTracks = empty.copy(
        settings = empty.settings.copy(bpm = 96),
        take = TakeUi(seconds = 20.4, trimSeconds = 20.0, peaks = guitarPeaks),
        songBars = 8, continueFromBar = 9, inputLevel = 0.18f,
        parts = listOf(bass, piano),
        chords = ChordsUiState(chart = chart, bassPart = 0, bassPartId = 11L, written = bassNotes),
        drums = DrumUiState(ready = true, chosen = GrooveUi(id = 4, percent = null, style = "Rock", originalBpm = 104, drummer = 3)),
        ideas = IdeasUiState(currentName = "Back porch in G"),
        playFromSeconds = 5.0,
    )

    val fourTracksPlaying = fourTracks.copy(
        transport = Transport.Playing, beatInBar = 2, beatCounter = 26, bar = 5, positionSeconds = 11.2,
    )
}

@Preview(showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun EmptyPreview() {
    RiffleyTheme { RecorderScreen(SampleStates.empty, NoOpActions, onAskMic = {}) }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun PlayingPreview() {
    RiffleyTheme { RecorderScreen(SampleStates.playing, NoOpActions, onAskMic = {}) }
}

@Preview(name = "Take and undo", widthDp = 360, heightDp = 760)
@Composable
private fun ReviewPreview() {
    RiffleyTheme {
        RecorderScreen(SampleStates.withTake.copy(undoLabel = "Undo cut"), NoOpActions, onAskMic = {})
    }
}

@Preview(name = "Count-in", widthDp = 360, heightDp = 760)
@Composable
private fun CountInPreview() {
    RiffleyTheme { RecorderScreen(SampleStates.countIn, NoOpActions, onAskMic = {}) }
}

@Preview(name = "Seven beats on a small phone", widthDp = 320, heightDp = 640)
@Composable
private fun RecordingPreview() {
    val sample = SampleStates.withTake
    val recording = sample.copy(
        settings = sample.settings.copy(beatsPerBar = 7),
        transport = Transport.Recording, recordingTrack = GUITAR_TRACK,
        beatInBar = 6, beatCounter = 6, bar = 1, positionSeconds = 3.0,
        take = TakeUi(seconds = 3.0, peaks = sample.take.peaks.copyOf(300), live = true),
    )
    RiffleyTheme { RecorderScreen(recording, NoOpActions, onAskMic = {}) }
}

@Preview(name = "Drum pads", widthDp = 360, heightDp = 800)
@Composable
private fun PadPreview() {
    RiffleyTheme {
        RecorderScreen(
            SampleStates.empty.copy(drums = DrumUiState(ready = true, finderOpen = true)),
            NoOpActions, onAskMic = {},
        )
    }
}

@Preview(name = "Armed bass · large type", widthDp = 320, heightDp = 640, fontScale = 1.4f)
@Composable
private fun ArmedPartPreview() {
    val bass = HumUiState(index = 0, settings = HumSettings().copy(sound = com.riffley.app.data.Sound.SoftBass))
    val sample = SampleStates.withTake.copy(
        armed = bass.lane, parts = listOf(bass), songBars = 8, continueFromBar = 9,
        ideas = IdeasUiState(currentName = "A long name for the second chorus"),
    )
    RiffleyTheme { RecorderScreen(sample, NoOpActions, onAskMic = {}) }
}

@Preview(name = "Recovery · short display", widthDp = 720, heightDp = 360)
@Composable
private fun RecoveryPreview() {
    val sample = SampleStates.withTake.copy(
        unsaved = UnsavedUi("The new take is still on this phone. Try saving again."),
        undoLabel = "Undo new take",
    )
    RiffleyTheme { RecorderScreen(sample, NoOpActions, onAskMic = {}) }
}

@Preview(name = "Stopped with selection of record mode", widthDp = 360, heightDp = 740)
@Composable
private fun ContinuePreview() {
    val sample = SampleStates.withTake.copy(
        songBars = 8, continueFromBar = 9, continueTake = true, undoLabel = "Undo cut",
    )
    RiffleyTheme { RecorderScreen(sample, NoOpActions, onAskMic = {}) }
}

@Preview(name = "First recording", widthDp = 390, heightDp = 844)
@Composable
private fun FirstRecordingPreview() {
    RiffleyTheme { RecorderScreen(SampleStates.empty, NoOpActions, onAskMic = {}) }
}

@Preview(name = "Four tracks", widthDp = 390, heightDp = 844)
@Composable
private fun FourTrackPreview() {
    RiffleyTheme { RecorderScreen(SampleStates.fourTracks, NoOpActions, onAskMic = {}) }
}

@Preview(name = "Four tracks · playing, bass armed", widthDp = 390, heightDp = 844)
@Composable
private fun FourTrackPlayingPreview() {
    RiffleyTheme {
        RecorderScreen(SampleStates.fourTracksPlaying.copy(armed = com.riffley.app.data.Lane.Part(0)), NoOpActions, onAskMic = {})
    }
}

@Preview(name = "Four tracks · small phone, large type", widthDp = 320, heightDp = 640, fontScale = 1.4f)
@Composable
private fun FourTrackSmallPreview() {
    RiffleyTheme { RecorderScreen(SampleStates.fourTracks, NoOpActions, onAskMic = {}) }
}
