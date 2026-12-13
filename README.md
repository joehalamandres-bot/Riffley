# Riffley

A phone demo maker for song ideas, for Android. Record your guitar through the
phone mic against a visual metronome, then build the song up with more tracks.

What Riffley is for, and how features are judged, is in
[PRODUCT_VISION.md](PRODUCT_VISION.md). How the UI is separated from the engine,
and which files a UI designer may change, is in [UI_GUIDE.md](UI_GUIDE.md).

This is **step 1**: track 1 (guitar) with a visual metronome, count-in and
tempo setting, recording and playback.

## Install on your phone

1. Open the repository's **Releases** page on your phone and tap the **Riffley
   (latest build)** release. Each merge to `main` rebuilds it. Every pull
   request has its own **Riffley PR #N** release too (tag `pr-N`, link
   `releases/download/pr-N/riffley.apk`, also posted as a comment on the PR).
   It is rebuilt on each push to the PR and removed when the PR closes. The
   app shows which build it is under Save / New idea, e.g. `Build: PR #19, 1a2b3c4`.
2. Tap `riffley.apk`. Android asks to allow installs from your browser the
   first time: allow it, then tap **Install**.
3. Open Riffley and allow the microphone.

New builds install over the old one and keep your recording, because every
build is signed with the same key (`app/debug.keystore`, a debug key that is
fine to share and must not be used for a Play Store release).

## Using it

- Set the tempo with **−/+**, the slider or **Tap**. Pick a time signature and
  a count-in (off, 1 or 2 bars).
- Tap the metronome card to hear the click on its own.
- Tap **Record**. The count-in clicks out loud; once recording starts the
  click goes quiet (so the mic doesn't record it) and the lights keep showing
  the beat. Turn on **Click while recording** if you wear headphones.
- Tap **Stop**, then **Play** to hear the take, with the click if you like.
- The silence after you stop playing is cut automatically at the bar line
  where your playing ended (the last chord may ring a third of a bar past
  it). **Undo cut** brings it back; drag on the waveform to move the cut to
  another bar line. Nothing is deleted, the cut only changes what plays.
- Or set **Record: 4 / 8 / 16 bars** and recording stops by itself.

Takes are lined up so that bar 1 starts exactly where the count-in ends, with
the phone's own audio delay measured and trimmed off. If a take still sounds
late against the click, use **Sync adjust** under *Click and timing*.

## Ideas

Each song idea is saved on the phone as you go (takes, hum, drums, settings).
**Save** names it, **New idea** starts a blank one, **Ideas** lists them to
open, rename or delete. Tap the song title to rename it. Each idea lives in
`files/songs/<id>/` with its own settings (`data/Ideas.kt`).

## Growing an idea

Under the guitar track, **Bars** has two ways to grow an idea:

- **Record adds bars**: Record guitar carries on after the take instead of
  replacing it. The count-in plays the bar before, so you come in in time;
  the new bars are joined onto the take (Undo takes them off).
- **Repeat bars** from–to ×2, ×4 or ×8: every track (guitar, melody, drums)
  plays those bars again and the rest of the idea moves along. Undo puts it
  back. All tracks are kept in song time, so edits change them together
  (`data/Arrange.kt`, `nativeRepeatFrames`).

## Hum test (headphone-free)

A test of the riskiest idea: humming a part over the guitar while it plays
out loud, with no headphones.

1. Record a guitar take, then arm the Melody track (the red dot, or
   **Arm melody**), lay the phone down and press **Record**. The guitar plays
   through the speaker while you hum. Recording again replaces the melody;
   **Undo** brings the old one back.
2. Riffley keeps an exact copy of what it played and, after the take, removes
   it from the mic signal with an adaptive echo canceller (`HumAnalyzer`).
   It only learns the echo where you are not humming, then applies it fixed.
3. The pitch of what is left is tracked (YIN) and split into notes.
4. Pick the key (or **Guess**), scale and quantize (off, 1/4, 1/8, 1/16), shift
   the octave, and choose a sound (piano, strings, bass, guitar or synth).
   Notes lock to the nearest note in the key, like autotune. On piano and
   strings, **Chords** turns each note into a chord from the key, with your
   note on top (the tune stays on top) or as the root; chords are picked to
   favour the key's main chords and move smoothly (`data/Chords.kt`).
5. Press **Play** to hear everything together. Each track has **M** (mute),
   **S** (solo) and a volume slider. Test-only chips also play the cleaned
   hum or what the mic heard. Compare with Riffley's echo removal off, and
   with the phone's own echo canceller on (voice-call mode).

## Drum finder

No beatboxing: tap a rough beat and pick a real drummer's groove.

1. Tap **+ Add track** and pick **Drums**. Nothing plays yet: press
   **Tap along** to start the song (or just the click, before there is a
   guitar take), or skip tapping and browse beats by style (Rock, Funk, ...).
2. Tap the **Kick** and **Snare** pads along with it, for a bar or two or
   over and over. Taps snap to 16ths; a step tapped in only one pass out of
   several is ignored.
3. Matches update as you tap: grooves ranked by % match of their accented
   kicks and snares (a hit one 16th off counts half), with a style tag, one
   per recorded performance.
4. Press **Preview** (the play button) on a match or a browsed beat to hear
   it with your song first (press again to stop; a preview is heard even if
   the drum track is muted). **Add** puts it on the drum track,
   looped from bar 1 to the end of the guitar take, at the song's tempo with
   the drummer's own timing and dynamics. 4/4 only for now.

Grooves come from Google Magenta's [Groove MIDI Dataset](https://magenta.tensorflow.org/datasets/groove)
(CC BY 4.0): 491 4/4 beat performances by 10 drummers, cut into 2,604
two-bar grooves (`tools/drums/build_grooves.py`, 420 kB). Drum sounds are
[Big Rusty Drums](https://github.com/sfzinstruments/karoryfer.big-rusty-drums)
by Karoryfer Samples (CC0), 33 samples (`tools/drums/build_kit.py`, 4.8 MB).
Full credits: `app/src/main/assets/drums/CREDITS.txt`.

## Sounds

Melody tracks play real recorded instruments through a small sample player in
the engine (`core/Sampler`): a few notes per instrument at one or two
dynamics, the nearest one pitched to each note, notes may overlap (chords),
strings sustain by looping. Built by `tools/instruments/build_instruments.py`
from free libraries (about 20 MB in all), loaded the first time a sound is
picked:

- Piano: [Salamander Grand Piano](https://github.com/sfzinstruments/SalamanderGrandPiano) by Alexander Holm (CC BY 3.0, credited in the app)
- Strings: [VSCO 2 Community Edition](https://github.com/sgossner/VSCO-2-CE) by Versilian Studios (CC0)
- Bass: [Growlybass](https://github.com/sfzinstruments/karoryfer.growlybass) and guitar: [Black and Green Guitars](https://github.com/sfzinstruments/karoryfer.black-and-green-guitars), by Karoryfer Samples (CC0)

Full credits: `app/src/main/assets/instruments/CREDITS.txt`.

## How it is built

```
app/src/main/cpp/
  core/              plain C++, no Android: unit-tested on a desktop
    EngineCore       transport (idle, click, count-in, record, play), mixer
    Metronome        sample-accurate click and beat grid
    Track            one mono track: take + record buffer
    WavFile          saving and loading takes
    HumAnalyzer      echo removal, pitch tracking, note splitting (hum test)
    Synth            simple monophonic instrument for note tracks
  OboeEngine         low-latency Oboe output + mic input, runs EngineCore
  jni_bridge.cpp     functions for NativeEngine.kt
app/src/main/java/com/riffley/app/
  audio/NativeEngine.kt   Kotlin wrapper for the engine
  data/                   song settings, track files, the 6 track slots
  ui/                     Compose screens, theme, view model; contract in
                          RecorderState.kt + RecorderActions.kt (UI_GUIDE.md)
native-tests/             desktop tests for core/
```

- **Audio thread.** Oboe's output callback drives everything: each callback
  reads all mic input that has arrived, then `EngineCore::render` makes the
  click and the mix. Nothing on that thread allocates or locks.
- **Timing.** The song runs at a fixed 48 kHz. The beat grid starts at the
  first count-in click; song frame 0 is the downbeat of bar 1. The round-trip
  latency (output + input, from Oboe's timestamps, plus the user's adjustment)
  is cut from the start of each take, so takes sit on the grid and can later be
  cut into bars, looped and arranged.
- **Tracks.** The engine already holds and mixes 6 tracks by index and records
  into any of them, while the others play along. Step 1 only turns on track 1.
  A new recording goes into a spare buffer, so stopping during the count-in
  keeps the previous take.

### Planned next steps

1. ~~Track 1: guitar, metronome, count-in, playback~~ (this)
2. Headphone vocal track, mixer and per-track effects (reverb, delay, EQ,
   compression, pan): add an effect chain per `Track` in `EngineCore::render`.
3. Hum-to-MIDI and beatbox-to-drums with instrument sounds: instrument tracks
   render notes from a synth/sampler instead of a take.
4. Chord detection on track 1 and text prompts to edit or create parts.

## Building

GitHub Actions builds the APK on every push (`.github/workflows/android.yml`).
Locally: Android Studio, or `./gradlew assembleDebug` with the Android SDK and
NDK installed. Engine tests:

```
cmake -S native-tests -B native-tests/build && cmake --build native-tests/build && native-tests/build/engine_tests
```
