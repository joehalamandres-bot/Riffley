#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <vector>

#include "core/Constants.h"
#include "core/Drums.h"
#include "core/Effects.h"
#include "core/Metronome.h"
#include "core/Synth.h"
#include "core/Track.h"

namespace riffley {

// Snapshot of the engine for the UI, read on any thread.
struct EngineStatus {
    TransportState state = TransportState::Idle;
    int sampleRate = 48000;
    // Beat number heard right now (output latency taken into account),
    // counted from the start of the transport; -1 before the first beat.
    int64_t beat = -1;
    int beatsPerBar = 4;
    int countInBeats = 0;       // beats of count-in in this run (0 when playing)
    int64_t songFrame = 0;      // playhead in the song, negative during count-in
    int64_t recordedFrames = 0; // length of the recording in progress
    int armedTrack = -1;
    float inputPeak = 0.0f;     // peak input level since the last status read
    int latencyFrames = 0;      // round-trip latency used for the last recording
};

// The mixer, metronome and transport. Knows nothing about Oboe or Android:
// OboeEngine feeds it input and asks it for output, one block at a time.
class EngineCore {
public:
    EngineCore();

    // --- control thread ---
    // Must be called before audio starts (or while it is stopped).
    void setSampleRate(int sampleRate);
    int sampleRate() const { return mSampleRate; }
    // The output latency, so the visual metronome lines up with the sound.
    void setOutputLatencyFrames(int frames) { mOutputLatencyFrames.store(frames); }
    // Is an audio thread calling render()? If not, commands apply at once.
    void setAudioRunning(bool running);
    // The audio thread has stopped for good (its streams are closed). A command
    // it never took (Record, Play or Click pressed just before) is dropped
    // rather than left to run when audio starts again, and the transport goes
    // Idle; a recording in progress keeps what it captured, as with Stop.
    void audioStopped();

    void setTempo(double bpm);
    double tempo() const { return mBpm.load(); }
    void setBeatsPerBar(int beats);
    void setCountInBars(int bars);
    void setClickVolume(float volume);
    void setClickWhileRecording(bool on) { mClickWhileRecording.store(on); }
    void setClickWhilePlaying(bool on) { mClickWhilePlaying.store(on); }
    // Mic boost in dB, applied to the input before metering and recording.
    void setInputGainDb(float db);
    float inputGain() const { return mInputGain.load(std::memory_order_relaxed); }

    // Arms `track` and starts the count-in. Stops whatever was running first.
    // latencyFrames: round trip (output + input) latency to remove from the take.
    // captureReference: keep what was played during the take (for removing
    // the playback from the mic signal afterwards).
    // stopAtSongFrame: stop by itself once the song reaches this frame
    // (e.g. after N bars); -1 to keep going until stopped.
    // songStartFrame: where in the song the recording starts (0 = bar 1).
    // Later than 0 continues the song: the count-in plays the bars before it
    // and the recording replaces the armed track from there on (the caller
    // splices it onto the old take). stopAtSongFrame counts from songStartFrame
    // and is the take's exact length when the counter stops it (a Stop before
    // then keeps what was recorded).
    bool startRecording(int track, int64_t latencyFrames, int maxSeconds, bool captureReference = false,
                        int64_t stopAtSongFrame = -1, int64_t songStartFrame = 0);
    bool startPlayback(int64_t fromFrame = 0);  // song frame to start at; 0 = the top
    bool startClickOnly();
    // While a hum is being analysed (see core/HumTake), the three starts above
    // refuse (return false, change nothing): the analysis installs its result
    // when it ends, which must never stop a recording or playback. The hold is
    // taken and checked under controlMutex(), which every start also takes.
    //
    // Admission (core/HumTake): under the lock, beginAnalysisHold() succeeds
    // only if idleWithNothingToStart(); from then on no start can be posted.
    // But the audio thread takes a posted command (clearing it) before it sets
    // the state that command leads to, in the same block, so a start taken that
    // very moment still reads as Idle. So, after letting go of the lock,
    // waitForBlockAfter(blocksRendered() read at begin) must see a block end
    // (state set by then) or no audio thread at all; only then is a second
    // idleWithNothingToStart() under the lock trustworthy. A wait that times
    // out proves nothing: the analysis must not start (end the hold, Busy).
    // Every successful begin needs one endAnalysisHold().
    bool beginAnalysisHold();
    void endAnalysisHold();
    // Idle, and no command waiting except a Stop (harmless when Idle).
    bool idleWithNothingToStart() const;
    int64_t blocksRendered() const { return mBlocksRendered.load(); }
    // True once a block has ended since `mark`, or when no audio thread runs;
    // false if none ended within kBlockWaitMs (a stalled callback). Any thread;
    // takes no lock and never blocks the audio thread.
    bool waitForBlockAfter(int64_t mark) const;
    static constexpr int kBlockWaitMs = 500;
    bool analysisHeld() const { return mAnalysisHolds.load() > 0; }

    // R02: work the app does in the background (installing the drum kit, the
    // drum hits, notes whose sound finished loading) must never end a recording.
    // A recording is accepted from the moment startRecording() arms its track
    // (under controlMutex, before the count-in command is posted) until the run
    // ends and disarms it (finishRecordingAndIdle, after the take is finished or
    // cancelled): the posted command, the block in which the audio thread has
    // taken it but not yet set the state, the count-in, the recording and its
    // ending. Read under controlMutex() it is exact: no start can arm a track
    // meanwhile.
    bool recordingAccepted() const { return mArmed.load() >= 0; }
    // How a change to the tracks, kit or notes treats the transport.
    enum class Change {
        Deliberate,  // the musician's own edit: stops whatever runs (stopAndWait)
        Background,  // refused (false, nothing changed) while a recording is accepted;
                     // otherwise stops playback or the click as before
    };
    // The stop a change makes first. Call under controlMutex(). False: refused
    // (Background while a recording is accepted); the caller changes nothing.
    bool stopForChange(Change change);
    // Installs one velocity layer of a drum piece. Takes controlMutex().
    bool loadDrumLayer(int piece, int layer, std::vector<float> samples, Change change);
    // Puts these hits (song frames) on drum track `index`. Takes controlMutex().
    bool setDrumHits(int index, std::vector<DrumHit> hits, Change change);
    // Puts these notes on note track `index`, played by `instrument`. Takes controlMutex().
    bool setNotes(int index, std::vector<Note> notes, int instrument, Change change);
    // Stops the transport and waits until the audio thread no longer touches
    // the tracks, so the caller may then change them.
    void stopAndWait();
    void stop();

    // Track access for the control thread. Only change a track after stopAndWait().
    Track& track(int index) { return mTracks[static_cast<size_t>(index)]; }
    NoteTrack& notes(int index) { return mNoteTracks[static_cast<size_t>(index)]; }
    DrumTrack& drums(int index) { return mDrumTracks[static_cast<size_t>(index)]; }
    // The kit every drum track and the tap pads play. Change it only while stopped.
    DrumKit& kit() { return mKit; }
    // Sampled instruments by Instrument index (synth indices stay empty).
    SampledInstrument& instrument(int index) { return mInstruments[static_cast<size_t>(index)]; }
    // A track slot's effects (EQ, compression, pan, reverb and echo sends).
    // Set from any thread; neutral until the app sends its settings.
    TrackFx& fx(int index) { return mFx[static_cast<size_t>(index)]; }
    // Silences reverb and echo tails and filter memory. Control thread while
    // stopped (or audio thread when a run starts); also picks up the tempo
    // for the echo.
    void resetEffects();
    // Play a drum now, for the tap pads. Any thread; heard even when stopped.
    void tapDrum(int piece, float velocity) { mPads.trigger(piece, velocity); }
    // The newest `frames` frames of mic input (after the mic boost), for the
    // tuner. Any thread; a block written meanwhile may tear, which is fine.
    std::vector<float> recentInput(int frames) const;
    // The song frame being heard at steady-clock time nowNanos (output latency
    // taken off), interpolated within the audio block; for timing pad taps.
    int64_t heardSongFrameAt(int64_t nowNanos) const;
    std::mutex& controlMutex() { return mControlMutex; }

    EngineStatus status();

    // --- audio thread ---
    // input: mono samples captured since the last call (count may vary).
    // output: interleaved, `channels` per frame.
    void render(const float* input, int inputFrames, float* output, int outputFrames, int channels);

#ifdef RIFFLEY_TEST_HOOKS
    // Desktop tests only (never built into the app): called on the audio thread
    // after render() has taken a posted command and before it applies it, the
    // moment the command is gone but the state it leads to isn't set yet.
    void (*testCommandTaken)(void* arg) = nullptr;
    void* testCommandTakenArg = nullptr;
#endif

public:
    // Length of the longest track, audio, notes or drums.
    int64_t songLengthFrames() const;

    // --- control thread ---
    // Renders the whole song offline, as Play would sound without the click
    // (mute, solo, levels and every track's effects apply), plus up to
    // `tailSeconds` for the last notes, reverb and echo to ring out (the
    // silent end is dropped). Stops the transport first; the audio thread
    // plays silence meanwhile. Loud mixes are turned down to just under full
    // scale instead of clipping. Interleaved stereo (left, right); empty if
    // there is no song.
    std::vector<float> bounce(double tailSeconds = 8.0);

private:
    enum class Command : int32_t { None, Stop, CountIn, Play, Click };

    void post(Command command);
    // Waits (up to 0.5 s) until the audio thread finishes the block it is in.
    void waitForOneBlock();
    void applyCommand(Command command);
    void finishRecordingAndIdle();
    void setStateFromAudio(TransportState s) { mState.store(s, std::memory_order_release); }
    // The whole song at one frame, through every track's effects, the shared
    // reverb and echo and the limiter: stereo, added to nothing (overwrites
    // left/right). skipTrack is left out (the track being recorded); -1 for none.
    // Used by render() and by offline rendering, so both sound the same.
    void mixSongFrame(int64_t songFrame, int skipTrack, float& left, float& right);
    // Reverb and echo returns for one frame, added to left/right. Inputs are
    // per bus (kReverbTypes and kEchoTypes entries); null = nothing sent.
    void mixBuses(const float* reverbIn, const float* echoIn, float& left, float& right);
    void setEchoTempo(double framesPerBeat);

    int mSampleRate = 48000;
    Metronome mMetronome;
    std::array<Track, kMaxTracks> mTracks;
    std::array<NoteTrack, kMaxTracks> mNoteTracks;
    std::array<DrumTrack, kMaxTracks> mDrumTracks;
    DrumKit mKit;
    std::array<SampledInstrument, kInstrumentCount> mInstruments;
    DrumTrack mPads;
    std::array<TrackFx, kMaxTracks> mFx;
    // One bus per reverb and delay type, shared by the tracks that pick it.
    std::array<Reverb, kReverbTypes> mReverbs;
    std::array<Echo, kEchoTypes> mEchoes;
    // Audio thread: frames each bus has gone without input. Past its tail it
    // is silent and skipped.
    std::array<int64_t, kReverbTypes> mReverbIdle{};
    std::array<int64_t, kEchoTypes> mEchoIdle{};
    int64_t mBusTailFrames = 0;
    Limiter mLimiter;
    int64_t mFxTailFrames = 0;  // audio thread: frames of reverb/echo tail left to play after a stop
    std::atomic<int64_t> mBlockEndNanos{0};  // steady clock when the last block was rendered
    std::mutex mControlMutex;

    std::atomic<Command> mPending{Command::None};
    std::atomic<int> mAnalysisHolds{0};
    std::atomic<TransportState> mState{TransportState::Idle};
    std::atomic<bool> mAudioRunning{false};
    // bounce() is rendering on the control thread: the audio thread leaves the
    // tracks and effects alone and outputs silence.
    std::atomic<bool> mOffline{false};
    std::atomic<int64_t> mBlocksRendered{0};

    std::atomic<double> mBpm{90.0};
    std::atomic<int> mBeatsPerBar{4};
    std::atomic<int> mCountInBars{1};
    std::atomic<float> mClickVolume{0.8f};
    std::atomic<bool> mClickWhileRecording{false};
    std::atomic<bool> mClickWhilePlaying{true};
    std::atomic<float> mInputGain{1.0f};

    // Set by the control thread before posting CountIn, read by the audio thread.
    std::atomic<int> mArmed{-1};
    std::atomic<int64_t> mArmLatency{0};
    std::atomic<bool> mArmReference{false};
    std::atomic<int64_t> mArmStopAt{-1};
    std::atomic<int64_t> mArmStopFrames{-1};  // the take's exact length when stopped by the counter

    // Audio-thread state (published through atomics for status()).
    std::atomic<int64_t> mTransportFrame{0};
    std::atomic<int64_t> mCountInFrames{0};
    std::atomic<int64_t> mSongStart{0};  // song frame where the run's recording starts
    std::atomic<int> mOutputLatencyFrames{0};
    std::atomic<float> mInputPeak{0.0f};
    // The last moments of mic input, always kept, for the tuner.
    static constexpr int kRecentFrames = 8192;
    std::array<float, kRecentFrames> mRecent{};
    std::atomic<uint32_t> mRecentEnd{0};
    double mRunFramesPerBeat = 32000.0;  // tempo locked for the current run
    int mRunBeatsPerBar = 4;
    int64_t mStopAtFrame = -1;          // auto-stop for playback
};

}  // namespace riffley
