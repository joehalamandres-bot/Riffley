# Riffley UI guide

Riffley's look and its engine are built by different hands: the visual UI can
be redesigned freely (for example by ChatGPT/Codex), while the audio engine,
data and app logic stay with Claude. This guide is the contract between the
two. Read [PRODUCT_VISION.md](PRODUCT_VISION.md) first: every design choice is
judged by whether it keeps the musician in the creative moment.

## How the UI is wired

```
Composables (ui/RecorderScreen.kt, ui/HumTestCard.kt, ui/theme/*)
   │ read RecorderUiState            │ call RecorderActions
   ▼                                  ▼
ui/RecorderState.kt          ui/RecorderActions.kt      ← the contract
   ▲                                  ▲
   └──────── ui/RiffleyViewModel.kt ──┘                  ← implements it
                   │
           audio/NativeEngine.kt → app/src/main/cpp (Oboe, C++)
```

- A screen gets two things: a `RecorderUiState` (everything it can show) and a
  `RecorderActions` (everything it can ask for). Nothing else.
- Screens never call the audio engine, files or the view model directly, and
  never do slow work. If a design needs something that isn't in the state or
  the actions, ask for it (see below) rather than reaching past the contract.
- `ui/Previews.kt` has `NoOpActions` and `SampleStates` so screens can be
  designed in Android Studio previews without a phone.

## Where the look lives

| File | What it holds |
| --- | --- |
| `ui/theme/Theme.kt` | Colours and the Material colour scheme |
| `ui/theme/Tokens.kt` | Spacing, shapes, component sizes, font sizes, typefaces |
| `res/drawable/`, `res/mipmap-*/` | App icon and drawables |
| `res/font/` | Custom fonts (create it), wired up in `RiffleyFonts` |

Screens use the tokens (`Spacing.m`, `RiffleyShapes.card`, `FontSizes.title`,
`Sizes.transportButton`...) rather than literal numbers, so a lot of the look
changes from these two files.

## The screen

Riffley has one screen today, `RecorderScreen`, a scrolling column of cards.
More screens (song list, mixer, instrument tracks) will come; each will get its
own state and actions in the same way.

| Section | Shows | Actions |
| --- | --- | --- |
| Header | App name; song title `ideas.currentName` (`IdeaTitle`: tap to rename) | `renameIdea(ideas.currentId, name)` |
| Idea buttons (`IdeasCard.kt`) | Save, New idea, Ideas, Share; only enabled when `transport` is `Idle` (Share also with the click alone running). Share reads "Mixing…" while `exporting` | `saveIdea(name)` (asks for a name, then confirms with `message`), `newIdea`, `openIdeas`, `shareIdea` (mixes the idea to an .m4a and sets `share`; the screen opens the share sheet with `openShareSheet` in `Share.kt`, then calls `shareOpened`) |
| Ideas list (`IdeasCard.kt`) | When `ideas.listOpen`: `ideas.list` (name, `updatedMillis`), the open one (`currentId`) marked | `openIdea(id)`, `renameIdea(id, name)`, `deleteIdea(id)` (always confirm first), `newIdea`, `closeIdeas` |
| Mic card | Only when the mic isn't allowed (`engineReady && !micReady`) | `onAskMic` (screen parameter), open app settings |
| Metronome card | Beat lights (`settings.beatsPerBar`, `beatInBar`, flash on `beatCounter`), count-in number (`countInLeft`), recording/playing time (`positionSeconds`) and `bar`, BPM when idle | `onMetronomePressed` (click on/off, only when idle) |
| Tempo card | `settings.bpm`, time signature (`beatsPerBar`), count-in bars, record length (`recordBars`); locked while recording/playing | `setBpm`, `nudgeBpm`, `tapTempo`, `setBeatsPerBar`, `setCountInBars`, `setRecordBars` |
| Guitar track | Waveform of `take.peaks` (whole take, `take.seconds`; `GuitarWaveform.kt`: bar-number ruler on top, labels every 1/2/4/8 bars to fit; zoom with − / + or a pinch, scroll by dragging the ruler or with two fingers; the play-from marker `playFromSeconds`), the cut (`take.trimSeconds`, `take.autoTrimmed`), live recording (`take.live`, `recordingGuitar`), playhead, bar lines, mic level (`inputLevel`, 0..1, ≥0.98 is too loud), mic boost (`settings.micGainDb`), Undo (`undoLabel`), M and S buttons and volume fader (`mix[Lane.Guitar]`, volume 0..`MAX_VOLUME`) | `toggleMute(Lane.Guitar)`, `toggleSolo(Lane.Guitar)`, `setVolume(Lane.Guitar, v)`, `deleteTake`, `trimAt(seconds)` (drag the handle; snaps to bars), `setPlayFrom(seconds)` (tap the waveform; snaps to a beat; Play starts there), `undoTrim` (remove the cut), `undo`, `setMicGain` |
| Record arm | A red dot right after M and S in the Guitar header and in every instrument track's header (`ArmButton`, no "Armed" wording anywhere), filled on the armed track (`armed`, one at a time; only once there is a guitar take). The Record button says what it will record ("Record guitar" / "Record bass", from `partNames`) | `arm(Lane.Guitar)`, `arm(hum.lane)` |
| Bars card (`BarsCard.kt`) | Only with a guitar take: `songBars`; when opened, a "When you press Record guitar" choice (Start over from bar 1, or Keep going from bar `continueFromBar` = `continueTake`), and Repeat a section: a bar range (1..`songBars`), 2/4/8 times, one Repeat button that names the bars and the result. Every label says what will happen, with bar numbers | `setContinueTake(on)`, `repeatBars(fromBar, toBar, times)` (Undo restores) |
| Transport | Record/Stop (records onto `armed`) and Play/Stop, based on `transport` and `take.hasAudio`. Play plays every lane through `mix`; there is no per-source play picker | `onRecordPressed`, `onPlayPressed` |
| Instrument tracks | `parts`: up to `MAX_PARTS` (4) tracks, each a `HumUiState` with its own `index` (callbacks take it as `part`) and mix lane `hum.lane` (= `Lane.Part(index)`). Header titled `partNames[index]` ("Piano", "Bass", "Piano 2"); one card open at a time. A track added from "+ Add track" starts empty (`!hasContent`, "Hum it") and armed; Cancel or closing it drops it (`removeEmptyPart`). Per track: take, analysing spinner, notes (`hum.notes`), pitch line (`hum.analysis.pitchTrack`; null for notes written by a feature, e.g. auto bass: then the graph shows notes only), instrument chips (`hum.settings.sound`), key/scale/octave, the editable note graph (`NoteGraph(state, hum, …)`: drag a note to move it, drag an end to resize, tap to pick then Delete note, tap empty space to play from there (`setPlayFrom`, same marker as the guitar wave), pinch to zoom, Fit; `hum.edited` once changed by hand), Quantize (length chips 1/4..1/32 + button), the live piano roll while humming onto it (`recordingPart == index`), M and S and a volume fader (`mix[hum.lane]`, 0..`MAX_VOLUME`). No permanent clean-up switches: guitar removal is always on, and a "Guitar crept in. Try extra clean-up" tip (`Leak.guitarCreptIn`) turns on `settings.phoneEchoCancel` (one mic mode for the whole idea, every track follows), with a "Turn off" line while it is on | `addPart(sound)` (returns the index, -1 if full), `removeEmptyPart(part)`, `toggleMute(hum.lane)`, `toggleSolo(hum.lane)`, `setVolume(hum.lane, v)`, `updateHum(part) { it.copy(...) }`, `guessKey(part)`, `deleteHum(part)`, `editNote(part, i, note)`, `deleteNote(part, i)`, `quantizeNotes(part, beats)` |
| Live piano roll (while humming) | `recordingHum`, `hum.livePitch` (song seconds + fractional MIDI), `hum.liveNotes` (rough notes), `positionSeconds` for the playhead | none (it only shows) |
| Track sound (`SoundSheet.kt`) | A "Sound" line under each track's volume (Guitar, Melody, Drums) with a short summary (`FxLabels.summary(fx[lane])`, e.g. "Room reverb 22% · Centre"). Tapping it opens a bottom sheet: Reverb, Delay, Pan, Compression (the first, second and fourth with a type drop-down after the name: `ReverbType`, `DelayType`, `CompType`), then EQ: Bass, Middle, Treble (names only, no hint text). Smart defaults per kind of track (`TrackFx.defaultFor`); "Back to default" only shows once changed (`fx.isDefault(lane)`). Changes are heard live and go into the export | `setEffects(lane, fx)`, `resetEffects(lane)` |
| Drums card (`DrumCard.kt`) | `drums.chosen` (style, `originalBpm`), M/S/volume (`mix[Lane.Drums]`); when `drums.finderOpen`: two big tap pads, `drums.tapping`, tap counts, `drums.matches` (percent, style, `originalBpm`) and the style browser (`drums.styles`, `drums.browseStyle`, `drums.browse`) with the one previewing (`auditioningId`), `drums.needsFourFour`, and the credit line `DRUM_CREDITS` (must stay visible: CC BY) | `openDrumFinder`, `tapDrum(pad)` (on touch-down), `onDrumTapPlayPressed`, `clearDrumTaps`, `auditionGroove(id)` (preview), `browseDrumStyle(style)`, `useGroove(id)` (Add), `closeDrumFinder`, `removeDrums`, `toggleMute/toggleSolo/setVolume(Lane.Drums)` |
| Tuner card (`TunerCard.kt`) | `tuner.open`; when open: `tuner.reading` (note `name`, `octave`, `cents` -50..50, `inTune`, `hz`; null = no clear note), `tuner.nearestString` (0 = low E .. 5 = high E) | `openTuner` (needs `micReady`, only when stopped), `closeTuner` |
| Click and timing | Click volume, click while recording/playing, sync adjust (`settings.*`) | `setClickVolume`, `setClickWhileRecording`, `setClickWhilePlaying`, `setLatencyOffset` |
| Snackbar | `message` | `dismissMessage` after showing it |

`transport` is one of `Idle`, `ClickOnly`, `CountIn`, `Recording`, `Playing`.

### First recording and the compact arrangement (UI01)

- **First recording** (no guitar take yet, `!take.hasAudio`): the header without its
  tempo row, the big numbered beat lights, the Guitar card (armed by default:
  `armed == Lane.Guitar`, read-only `inputLevel` meter) and one setup card: Tempo
  (− / + / Tap), Meter, Count-in, Length (`recordBars`) and Click (expands to the
  click settings). Instrument parts aren't offered yet; "+ Add drums" is.
- **Arrangement** (once there is a take): compact rows (Guitar, the written bass,
  Drums, the other parts), each a heading with M, S and its arm dot, and a
  read-only strip under it: the guitar waveform with its chord names
  (`chords.chart`, up to `songBars`), each part's notes (`hum.notes`), and the drum
  groove's 2-bar loops from bar 1 to `songBars` (nothing drawn outside 4/4, where
  no drums play). Tapping a heading opens that track's controls; arming is the
  separate dot. The armed row has a coral edge in the margin.
- **One bar ruler** (`ArrangementRuler`, in the fixed top bar) over every row: tap
  a number to play from that bar, drag to scroll when zoomed. Every strip, the
  open guitar lane and the open note editor draw with the same window
  (`arrangementWindow`), so bar lines and playheads line up; the rows show the
  whole song unless an editor that can zoom is open.
### The enlarged note editor (UI02)

- **Edit notes** (`EditNotesButton`) sits directly under an instrument track's preview strip, for a track
  with notes or an analysed hum (`editNotesOffered`). It is greyed out, not hidden, while a take is recorded or the
  notes are being found. It opens `NoteEditor` in place of the scrolling track list. The fixed top (beat lights and
  bar ruler) and bottom (Play, Record or Stop, Undo, recovery banner) stay; Done and Android Back close it. A
  recording starting, or the track going, closes it too.
- **Nothing about opening or closing is stored or sent**: the editor only reads `hum.notes` and calls the same
  actions as the track card (`editNote`, `deleteNote`, `evenNoteVelocities`, `quantizeNotes`, `updateHum`,
  `guessKey`, `setPlayFrom`, and for the bass `setBassStyle` / `writeBass`). Armed track, instrument, playback,
  arrangement window and every note are untouched. The picked note is kept (`NoteSelection`, found again by value)
  while the editor is closed.
- **Layout**: the heading (the instrument's name, "Edit notes" and a yellow **Done**) never scrolls. Under it, a
  compact bar "Instrument / Key" (each opens the same folded settings: the instrument chips, Harmony, Key, Octave
  and, for the bass, style and Write / Rewrite: `InstrumentChoices`, `OctaveStepper`, `BassCard`), the song's
  chords, the grid, a toolbar (zoom out, Fit, zoom in on the left; **Quantize ›** on the right), then the picked
  note's pitch with Delete note and its Velocity. Controls that are open take room from the grid (`noteGridHeight`:
  about 300 dp where there is room, never under 168 dp), so the grid and its chords stay visible while Quantize or
  the instrument settings are used; the page scrolls only when the screen is too short for all of it.
- **The grid** (`NoteGraph`) draws with the arrangement's own window, so its bar and beat lines sit under the
  ruler's numbers. Pitch rows read like a keyboard (black keys a shade darker, C lines named, the picked note's row
  lightly banded). Ordinary notes are pale green (fainter the softer they are), the picked note yellow with a
  round white handle on each end of its touch span. The hummed pitch trace is drawn quietly behind the notes and
  only sets the pitch range when there are no notes.
- **Touch** (`hitNote`): tap a note to pick it. Only the picked note can be edited: drag its body to move it (time
  and pitch), drag a handle to resize it. What is drawn decides first: a handle (on top), then any note whose box
  is under the finger (the picked one moves; any other is only ever picked, so a drag that starts on it scrolls
  and changes nothing), and only in space with no note drawn does extra reach apply: a note narrower than 48 dp is
  touched as if 48 dp wide, and the picked note's ends reach a little past it. A neighbour is therefore never taken
  by the picked note's reach; where a handle is drawn over another note, a drag resizes and a plain tap picks the
  other note (`noteBehindHandle`). A second finger cancels an edit in progress and zooms. Tap empty space to let
  go and play from there. Edits snap to the Quantize grid and apply when the finger lifts (`NoteEdit.drag`).
- **Which note is picked** (`NoteSelection`, in the editor and the inline track card): the track (its slot and its
  own `partId`) and the note's value, never a position alone. It follows an edit (`selectionAfterEdit`), is found
  again if the list shifts, and is dropped (`reconcileSelection`, run whenever the notes change) when the note is
  gone or changed (Undo, Quantize, an edit elsewhere), the track was replaced, or two identical notes make "which"
  unanswerable. It never moves to a different note.
- **Quantize**: the **Quantize ›** toolbar button folds a row of grid chips (`QUANTIZE_LENGTHS`) and one button
  open. The chips set what dragged notes snap to and change nothing else; only the button, which names the grid
  ("Quantize all notes to 1/8"), rewrites the notes.
- **The arrangement's view** (zoom, position, scroll, open panels) is restored when the editor closes by any route
  (Done, Back, a recording starting, the track going); the editor's own zooming is only for editing.
- **Header controls while the editor is open**: the mic gain, tempo / meter and Click buttons, and the Ideas and
  Tuner entries of the idea menu, are greyed out (their panels open in the arrangement, which the editor covers).
  Edit notes is not offered, and an open editor closes, while the tuner or the Ideas list is open.
- **Screen readers**: the grid's description and the picked note's pitch (a live region) are recomputed with the
  notes, so they always say the current pitch.

Behaviour that must survive any redesign:

- The beat lights must stay prominent and in time: while recording without
  headphones they are the only metronome.
- Record and Stop must be one big, obvious tap away.
- Tempo controls stay disabled while recording or playing.
- The screen stays awake while anything is running (`view.keepScreenOn`).
- No explainer lines under controls (Joey, 14 Dec: they're self-explanatory and make the screen busy). Short status lines are fine ("Cut after bar 8", "Record guitar first"); a help mode may come later.
- Deleting a take or its dimmed end has no pop-up (Joey: undo, not "are you sure"): Delete says what it removes ("Delete dimmed end" / "Delete take") and Undo brings it back.
- Undo (`undoLabel` / `undo`) is always in reach while a change to the take
  can be undone.
- The cut only moves when a drag starts on its handle, so a stray swipe
  can't cut a take away.
- Every lane with something in it has M (mute) and S (solo) in its header
  and a volume fader,
  with DAW rules (`Mix.audible`): if any lane is soloed only soloed lanes
  play, and mute always wins. They work live while playing.
- Drum pads call `tapDrum` the moment the finger lands (`detectTapGestures`
  `onPress`), never on release: the tap's timing is read right then.
- The drum credit line stays visible in the drum finder.
- Recording is DAW-style: arm a track, press the one Record button. There is
  no separate record button per track. Recording over a part replaces it, and
  Undo (`undoLabel`) brings the old part back.
- Everything saves as it happens; Save only names and confirms. Deleting an
  idea always asks first (it removes its recordings for good). Idea actions
  only work when stopped.
- The sound picker offers every `Sound` (`hum.settings.sound`, set with
  `updateHum { it.copy(sound = ...) }`, `Sound.label` is the name).
  `SOUND_CREDITS` (the piano is CC BY) lives in the About dialog, opened by
  tapping the build label under Save/New idea; it must stay there.
- Only when `hum.settings.sound.canChord` (piano, strings): a **Chords**
  toggle (`hum.settings.chords`) and, while it is on, the choice of
  `ChordShape` (`chordShape`, `ChordShape.label`). All through `updateHum`.
  The note preview still shows the tune, not the chord notes.

## Which files to change

**Free to change:** `ui/RecorderScreen.kt`, `ui/HumTestCard.kt`, `ui/LiveHumRoll.kt`, `ui/DrumCard.kt`, `ui/TunerCard.kt`, `ui/MuteSolo.kt`, `ui/Previews.kt`,
anything in `ui/theme/`, new UI files under `ui/` (for example
`ui/components/`), and `res/` drawables, mipmaps, fonts and `values/colors.xml`
/ `themes.xml`. Restructure the layout, split files and add components as you
like, as long as screens only use the state and the actions.

**Don't change** (ask instead):

- `app/src/main/cpp/**` and `native-tests/**`: the audio engine
- `audio/**` and `data/**`: engine wrapper, storage and music logic
- `ui/RiffleyViewModel.kt`, `ui/RecorderState.kt`, `ui/RecorderActions.kt`:
  the contract and its implementation
- `MainActivity.kt`, `AndroidManifest.xml`, Gradle files, `.github/`
- `assets/drums/**` and `tools/`: the groove library and drum sounds (built by scripts)
- New libraries: ask first. Compose, Material 3 and core icons are already in.

## Branches and pull requests

- UI work goes on branches named `codex/ui-<topic>` (for example
  `codex/ui-new-theme`), with a pull request into `main`.
- Keep a UI pull request to UI files. If it needs a change to the contract or
  the engine, say so in the PR description and leave that part to Claude.
- GitHub Actions must be green (it builds the APK and runs the tests). Each
  merge to `main` publishes the APK at the usual download link.

## Asking for new state or actions

Describe what the design needs in the PR or an issue (for example "the
metronome card needs the time until the next beat" or "a way to rename the
song"), and it gets added to `RecorderState.kt` / `RecorderActions.kt` and
implemented in the view model.
