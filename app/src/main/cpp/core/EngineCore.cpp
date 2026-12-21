#include "core/EngineCore.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <thread>

namespace riffley {

EngineCore::EngineCore() {
    setSampleRate(mSampleRate);
    mPads.setKit(&mKit);
    for (DrumTrack& d : mDrumTracks) d.setKit(&mKit);
    auto setup = [this](Instrument i, bool sustains, float release) {
        SampledInstrument& s = mInstruments[static_cast<size_t>(i)];
        s.sustains = sustains;
        s.releaseSeconds = release;
    };
    setup(Instrument::Piano, false, 0.3f);
    setup(Instrument::Strings, true, 0.35f);
    setup(Instrument::SampledBass, false, 0.08f);
    setup(Instrument::Guitar, false, 0.2f);
    setup(Instrument::SoftBass, false, 0.1f);
    setup(Instrument::UprightBass, false, 0.15f);
    setup(Instrument::SynthBass, true, 0.08f);  // a steady tone: loops while held
}

void EngineCore::setSampleRate(int sampleRate) {
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    mMetronome.setSampleRate(mSampleRate);
    for (TrackFx& f : mFx) f.setSampleRate(mSampleRate);
    for (int i = 0; i < kReverbTypes; ++i) {
        mReverbs[static_cast<size_t>(i)].setType(static_cast<ReverbType>(i));
        mReverbs[static_cast<size_t>(i)].setSampleRate(mSampleRate);
    }
    for (int i = 0; i < kEchoTypes; ++i) {
        mEchoes[static_cast<size_t>(i)].setType(static_cast<EchoType>(i));
        mEchoes[static_cast<size_t>(i)].setSampleRate(mSampleRate);
    }
    // Long enough for the longest tail (hall reverb, quarter-note echo at 40 bpm).
    mBusTailFrames = 10 * static_cast<int64_t>(mSampleRate);
    mLimiter.setSampleRate(mSampleRate);
    resetEffects();
}

void EngineCore::resetEffects() {
    for (TrackFx& f : mFx) f.reset();
    for (Reverb& r : mReverbs) r.reset();
    for (Echo& e : mEchoes) e.reset();
    mReverbIdle.fill(mBusTailFrames);
    mEchoIdle.fill(mBusTailFrames);
    mLimiter.reset();
    mFxTailFrames = 0;
    setEchoTempo(Metronome::framesPerBeat(mSampleRate, mBpm.load()));
}

void EngineCore::setEchoTempo(double framesPerBeat) {
    for (Echo& e : mEchoes) e.setTempo(framesPerBeat);
}

void EngineCore::setAudioRunning(bool running) { mAudioRunning.store(running); }

void EngineCore::audioStopped() {
    mAudioRunning.store(false);
    // Left pending, it would run on the next audio callback after the streams
    // reopen, long after the run it belonged to was stopped.
    mPending.store(Command::None);
    finishRecordingAndIdle();
}

void EngineCore::setTempo(double bpm) { mBpm.store(std::clamp(bpm, kMinBpm, kMaxBpm)); }

void EngineCore::setBeatsPerBar(int beats) { mBeatsPerBar.store(std::clamp(beats, 1, 12)); }

void EngineCore::setCountInBars(int bars) { mCountInBars.store(std::clamp(bars, 0, 4)); }

void EngineCore::setClickVolume(float volume) { mClickVolume.store(std::clamp(volume, 0.0f, 1.0f)); }

void EngineCore::setInputGainDb(float db) {
    mInputGain.store(std::pow(10.0f, std::clamp(db, -12.0f, 36.0f) / 20.0f));
}

void EngineCore::post(Command command) {
    if (mAudioRunning.load()) {
        mPending.store(command, std::memory_order_release);
    } else {
        // No audio thread: we are the only one touching the engine.
        applyCommand(command);
    }
}

void EngineCore::stop() { post(Command::Stop); }

void EngineCore::waitForOneBlock() {
    if (!mAudioRunning.load()) return;
    using namespace std::chrono;
    const auto deadline = steady_clock::now() + milliseconds(500);
    const int64_t seen = mBlocksRendered.load();
    while (mBlocksRendered.load() == seen) {
        if (steady_clock::now() > deadline || !mAudioRunning.load()) break;
        std::this_thread::sleep_for(milliseconds(1));
    }
}

void EngineCore::stopAndWait() {
    stop();
    if (!mAudioRunning.load()) return;
    using namespace std::chrono;
    const auto deadline = steady_clock::now() + milliseconds(500);
    while (mState.load() != TransportState::Idle || mPending.load() != Command::None) {
        if (steady_clock::now() > deadline || !mAudioRunning.load()) break;
        std::this_thread::sleep_for(milliseconds(1));
    }
    // A block that began before the stop may still be running: wait for it.
    waitForOneBlock();
    if (mState.load() != TransportState::Idle) {
        // The audio thread is stuck or gone; take over.
        mPending.store(Command::None);
        finishRecordingAndIdle();
    }
}

bool EngineCore::startRecording(int track, int64_t latencyFrames, int maxSeconds, bool captureReference,
                                int64_t stopAtSongFrame, int64_t songStartFrame) {
    if (track < 0 || track >= kMaxTracks) return false;
    if (analysisHeld()) return false;  // a hum analysis would stop it when it ends
    stopAndWait();
    const int seconds = std::clamp(maxSeconds, 1, kMaxRecordSeconds);
    mTracks[static_cast<size_t>(track)].prepareRecording(
            static_cast<int64_t>(seconds) * mSampleRate + std::max<int64_t>(0, latencyFrames),
            captureReference);
    mArmed.store(track);
    mArmReference.store(captureReference);
    // The take loses latencyFrames at its start when it is trimmed, so run on
    // for that long (plus a block of margin) to keep the full length.
    mArmStopAt.store(stopAtSongFrame >= 0 ? stopAtSongFrame + std::max<int64_t>(0, latencyFrames) + 1024 : -1);
    mArmStopFrames.store(stopAtSongFrame >= 0 ? stopAtSongFrame : -1);
    mArmLatency.store(latencyFrames);
    mSongStart.store(std::max<int64_t>(0, songStartFrame));
    post(Command::CountIn);
    return true;
}

bool EngineCore::startPlayback(int64_t fromFrame) {
    if (analysisHeld()) return false;
    stopAndWait();
    const int64_t length = songLengthFrames();
    if (length <= 0) return false;
    // Play from a tapped spot; a spot at or past the end plays from the top.
    mSongStart.store(fromFrame > 0 && fromFrame < length ? fromFrame : 0);
    post(Command::Play);
    return true;
}

bool EngineCore::startClickOnly() {
    if (analysisHeld()) return false;
    stopAndWait();
    mSongStart.store(0);
    post(Command::Click);
    return true;
}

bool EngineCore::idleWithNothingToStart() const {
    if (mState.load() != TransportState::Idle) return false;
    const Command pending = mPending.load();
    return pending == Command::None || pending == Command::Stop;
}

bool EngineCore::stopForChange(Change change) {
    // Stopping (and so the change) would end, cancel or cut short the recording.
    if (change == Change::Background && recordingAccepted()) return false;
    stopAndWait();
    return true;
}

bool EngineCore::loadDrumLayer(int piece, int layer, std::vector<float> samples, Change change) {
    std::lock_guard<std::mutex> lock(mControlMutex);
    if (!stopForChange(change)) return false;
    mKit.setLayer(piece, layer, std::move(samples));
    return true;
}

bool EngineCore::setDrumHits(int index, std::vector<DrumHit> hits, Change change) {
    if (index < 0 || index >= kMaxTracks) return false;
    std::lock_guard<std::mutex> lock(mControlMutex);
    if (!stopForChange(change)) return false;
    mDrumTracks[static_cast<size_t>(index)].setHits(std::move(hits), &mKit);
    return true;
}

bool EngineCore::setNotes(int index, std::vector<Note> notes, int instrument, Change change) {
    if (index < 0 || index >= kMaxTracks) return false;
    std::lock_guard<std::mutex> lock(mControlMutex);
    if (!stopForChange(change)) return false;
    const int inst = std::clamp(instrument, 0, kInstrumentCount - 1);
    SampledInstrument* sampler = inst >= kFirstSampled ? &mInstruments[static_cast<size_t>(inst)] : nullptr;
    mNoteTracks[static_cast<size_t>(index)].setNotes(std::move(notes), static_cast<Instrument>(inst), mSampleRate, sampler);
    return true;
}

bool EngineCore::beginAnalysisHold() {
    if (!idleWithNothingToStart()) return false;
    mAnalysisHolds.fetch_add(1);
    return true;
}

bool EngineCore::waitForBlockAfter(int64_t mark) const {
    using namespace std::chrono;
    const auto deadline = steady_clock::now() + milliseconds(kBlockWaitMs);
    while (mAudioRunning.load()) {
        if (mBlocksRendered.load() != mark) return true;
        if (steady_clock::now() > deadline) return false;  // stalled or very late: nothing is known
        std::this_thread::sleep_for(milliseconds(1));
    }
    return true;  // no audio thread: commands apply at once, under the control lock
}

void EngineCore::endAnalysisHold() {
    if (mAnalysisHolds.load() > 0) mAnalysisHolds.fetch_sub(1);
}

int64_t EngineCore::songLengthFrames() const {
    int64_t longest = 0;
    for (const Track& t : mTracks) longest = std::max(longest, t.lengthFrames());
    for (const NoteTrack& n : mNoteTracks) longest = std::max(longest, n.lengthFrames());
    for (const DrumTrack& d : mDrumTracks) longest = std::max(longest, d.lengthFrames());
    return longest;
}

void EngineCore::finishRecordingAndIdle() {
    const int armed = mArmed.load();
    if (armed >= 0) {
        Track& t = mTracks[static_cast<size_t>(armed)];
        if (mState.load() == TransportState::Recording) {
            t.finishRecording();
        } else {
            t.cancelRecording();
        }
    }
    mArmed.store(-1);
    mStopAtFrame = -1;
    setStateFromAudio(TransportState::Idle);
}

void EngineCore::applyCommand(Command command) {
    switch (command) {
        case Command::None:
            return;
        case Command::Stop:
            finishRecordingAndIdle();
            return;
        default:
            break;
    }
    if (command == Command::CountIn) {
        const int armed = mArmed.load();
        if (armed < 0 || armed >= kMaxTracks) {
            // No track to record onto (the run it was posted for was stopped
            // meanwhile): don't start a count-in that has nowhere to record.
            finishRecordingAndIdle();
            return;
        }
    }
    mRunFramesPerBeat = Metronome::framesPerBeat(mSampleRate, mBpm.load());
    mRunBeatsPerBar = mBeatsPerBar.load();
    mTransportFrame.store(0);
    mStopAtFrame = -1;
    for (NoteTrack& n : mNoteTracks) n.reset();
    for (DrumTrack& d : mDrumTracks) d.reset();
    resetEffects();
    setEchoTempo(mRunFramesPerBeat);
    switch (command) {
        case Command::CountIn: {
            const int64_t countIn = std::llround(mCountInBars.load() * mRunBeatsPerBar * mRunFramesPerBeat);
            mCountInFrames.store(countIn);
            if (countIn == 0) {
                mTracks[static_cast<size_t>(mArmed.load())].beginRecording(mArmLatency.load());
                setStateFromAudio(TransportState::Recording);
            } else {
                setStateFromAudio(TransportState::CountIn);
            }
            break;
        }
        case Command::Play:
            mCountInFrames.store(0);
            // Let the last note ring a moment before stopping.
            mStopAtFrame = songLengthFrames() - mSongStart.load() + mSampleRate / 2;
            setStateFromAudio(TransportState::Playing);
            break;
        case Command::Click:
            mCountInFrames.store(0);
            setStateFromAudio(TransportState::ClickOnly);
            break;
        default:
            break;
    }
}

void EngineCore::render(const float* input, int inputFrames, float* output, int outputFrames,
                        int channels) {
    const Command taken = mPending.exchange(Command::None, std::memory_order_acq_rel);
#ifdef RIFFLEY_TEST_HOOKS
    if (taken != Command::None && testCommandTaken != nullptr) testCommandTaken(testCommandTakenArg);
#endif
    applyCommand(taken);

    // Input level meter, always on so the user can check the mic.
    float peak = mInputPeak.load(std::memory_order_relaxed);
    for (int i = 0; i < inputFrames; ++i) peak = std::max(peak, std::fabs(input[i]));
    mInputPeak.store(peak, std::memory_order_relaxed);
    {
        uint32_t end = mRecentEnd.load(std::memory_order_relaxed);
        for (int i = 0; i < inputFrames; ++i) mRecent[(end + static_cast<uint32_t>(i)) % kRecentFrames] = input[i];
        mRecentEnd.store(end + static_cast<uint32_t>(inputFrames), std::memory_order_release);
    }

    if (mOffline.load(std::memory_order_acquire)) {
        // bounce() owns the tracks and effects: play nothing until it is done.
        std::fill(output, output + static_cast<size_t>(outputFrames) * static_cast<size_t>(channels), 0.0f);
        mBlocksRendered.fetch_add(1, std::memory_order_release);
        return;
    }

    TransportState state = mState.load(std::memory_order_relaxed);
    if (state == TransportState::ClickOnly) {
        // Follow tempo changes live while just listening to the click.
        mRunFramesPerBeat = Metronome::framesPerBeat(mSampleRate, mBpm.load(std::memory_order_relaxed));
        mRunBeatsPerBar = mBeatsPerBar.load(std::memory_order_relaxed);
    }

    const int armed = mArmed.load(std::memory_order_relaxed);
    const int64_t countIn = mCountInFrames.load(std::memory_order_relaxed);
    const int64_t songStart = mSongStart.load(std::memory_order_relaxed);
    const float clickVolume = mClickVolume.load(std::memory_order_relaxed);
    const bool captureReference = mArmReference.load(std::memory_order_relaxed);
    const int64_t armStopAt = mArmStopAt.load(std::memory_order_relaxed);
    int64_t frame = mTransportFrame.load(std::memory_order_relaxed);
    int recordFromInput = (state == TransportState::Recording) ? 0 : -1;

    for (int i = 0; i < outputFrames; ++i) {
        bool click = false;
        switch (state) {
            case TransportState::Idle:
                break;
            case TransportState::ClickOnly:
            case TransportState::CountIn:
                click = true;
                break;
            case TransportState::Recording:
                click = mClickWhileRecording.load(std::memory_order_relaxed);
                break;
            case TransportState::Playing:
                click = mClickWhilePlaying.load(std::memory_order_relaxed);
                break;
        }
        float left = 0.0f, right = 0.0f;
        // Continuing a song (songStart > 0): the count-in plays the bars before.
        if (state == TransportState::Recording || state == TransportState::Playing ||
            (state == TransportState::CountIn && songStart > 0)) {
            const int64_t songFrame = frame - countIn + songStart;
            // Never play back what we are recording (the old take does play before it).
            mixSongFrame(songFrame, songFrame >= songStart ? armed : -1, left, right);
            mFxTailFrames = 5 * static_cast<int64_t>(mSampleRate);
        } else if (mFxTailFrames > 0) {
            // Stopped: let the reverb and echo ring out instead of cutting them.
            --mFxTailFrames;
            mixBuses(nullptr, nullptr, left, right);
            mLimiter.process(left, right);
        }
        float mono = mPads.render(-1, false);
        // Playing from a spot mid-song keeps the click on the song's beats.
        if (click) {
            const int64_t clickFrame = state == TransportState::Playing ? frame + songStart : frame;
            mono += clickVolume * mMetronome.sampleAt(clickFrame, mRunFramesPerBeat, mRunBeatsPerBar);
        }

        left = std::clamp(left + mono, -1.0f, 1.0f);
        right = std::clamp(right + mono, -1.0f, 1.0f);
        if (state == TransportState::Recording && captureReference) {
            mTracks[static_cast<size_t>(armed)].writeReference(0.5f * (left + right));
        }
        if (channels == 1) {
            output[i] = 0.5f * (left + right);
        } else {
            output[i * channels] = left;
            output[i * channels + 1] = right;
            for (int c = 2; c < channels; ++c) output[i * channels + c] = 0.5f * (left + right);
        }

        if (state != TransportState::Idle) ++frame;
        if (state == TransportState::CountIn && frame >= countIn && armed < 0) {
            // Nothing armed to record onto (see applyCommand): end the run.
            finishRecordingAndIdle();
            state = TransportState::Idle;
            recordFromInput = -1;
        } else if (state == TransportState::CountIn && frame >= countIn) {
            mTracks[static_cast<size_t>(armed)].beginRecording(mArmLatency.load(std::memory_order_relaxed));
            state = TransportState::Recording;
            setStateFromAudio(state);
            // Input arrives in blocks too: start at the matching point of this block.
            recordFromInput = static_cast<int>(static_cast<int64_t>(i + 1) * inputFrames / outputFrames);
        } else if (state == TransportState::Recording && armStopAt >= 0 && frame - countIn >= armStopAt) {
            // Record N bars: done. Keep this block's input first.
            if (armed >= 0 && recordFromInput >= 0) {
                Track& stopped = mTracks[static_cast<size_t>(armed)];
                stopped.write(input + recordFromInput, inputFrames - recordFromInput);
                // N bars means N bars to the frame: the take is not left longer by the run-on margin or the
                // rest of this block (that would show as an extra bar once the grid is tight or the tempo fast).
                stopped.limitRecording(mArmStopFrames.load(std::memory_order_relaxed));
            }
            finishRecordingAndIdle();
            state = TransportState::Idle;
            recordFromInput = -1;
        } else if (state == TransportState::Playing && mStopAtFrame >= 0 && frame >= mStopAtFrame) {
            finishRecordingAndIdle();
            state = TransportState::Idle;
        }
    }

    if (state == TransportState::Recording && recordFromInput >= 0 && armed >= 0) {
        Track& track = mTracks[static_cast<size_t>(armed)];
        if (!track.write(input + recordFromInput, inputFrames - recordFromInput)) {
            finishRecordingAndIdle();  // buffer full
        }
    }

    mTransportFrame.store(frame, std::memory_order_relaxed);
    mBlockEndNanos.store(std::chrono::duration_cast<std::chrono::nanoseconds>(
                                 std::chrono::steady_clock::now().time_since_epoch()).count(),
                         std::memory_order_relaxed);
    mBlocksRendered.fetch_add(1, std::memory_order_release);
}

void EngineCore::mixSongFrame(int64_t songFrame, int skipTrack, float& left, float& right) {
    left = right = 0.0f;
    float reverbIn[kReverbTypes] = {}, echoIn[kEchoTypes] = {};
    for (int t = 0; t < kMaxTracks; ++t) {
        if (t == skipTrack) continue;
        const size_t i = static_cast<size_t>(t);
        float x = 0.0f;
        const Track& track = mTracks[i];
        if (!track.muted.load(std::memory_order_relaxed)) {
            x += track.sampleAt(songFrame) * track.gain.load(std::memory_order_relaxed);
        }
        NoteTrack& notes = mNoteTracks[i];
        if (!notes.muted.load(std::memory_order_relaxed)) x += notes.render(songFrame);
        DrumTrack& drums = mDrumTracks[i];
        if (!drums.empty()) {
            // Drums always render (to keep their voices in time) and are dropped when muted.
            const float d = drums.render(songFrame, true);
            if (!drums.muted.load(std::memory_order_relaxed)) x += d;
        }
        mFx[i].process(x, left, right, reverbIn, echoIn);
    }
    mixBuses(reverbIn, echoIn, left, right);
    mLimiter.process(left, right);
}

void EngineCore::mixBuses(const float* reverbIn, const float* echoIn, float& left, float& right) {
    // A bus with no input for longer than its tail is silent: skip its maths.
    auto run = [this](auto& bus, int64_t& idle, float in, float& l, float& r) {
        if (in != 0.0f) idle = 0;
        else if (idle >= mBusTailFrames) return;
        else ++idle;
        bus.process(in, l, r);
    };
    for (size_t i = 0; i < mReverbs.size(); ++i) run(mReverbs[i], mReverbIdle[i], reverbIn ? reverbIn[i] : 0.0f, left, right);
    for (size_t i = 0; i < mEchoes.size(); ++i) run(mEchoes[i], mEchoIdle[i], echoIn ? echoIn[i] : 0.0f, left, right);
}

std::vector<float> EngineCore::bounce(double tailSeconds) {
    stopAndWait();
    const int64_t length = songLengthFrames();
    if (length <= 0) return {};
    const int64_t total = length + static_cast<int64_t>(std::max(0.0, tailSeconds) * mSampleRate);
    // The audio thread may still be ringing out reverb and echo after a stop.
    // Take the effects away from it (it plays silence while mOffline is set)
    // and wait for the block it may be in the middle of.
    mOffline.store(true, std::memory_order_release);
    waitForOneBlock();
    // Render as Play does from the top: fresh voices, fresh effect tails.
    for (NoteTrack& n : mNoteTracks) n.reset();
    for (DrumTrack& d : mDrumTracks) d.reset();
    resetEffects();
    std::vector<float> out(static_cast<size_t>(total) * 2);
    float peak = 0.0f;
    for (int64_t f = 0; f < total; ++f) {
        float left = 0.0f, right = 0.0f;
        mixSongFrame(f, -1, left, right);
        out[static_cast<size_t>(f) * 2] = left;
        out[static_cast<size_t>(f) * 2 + 1] = right;
        peak = std::max(peak, std::max(std::fabs(left), std::fabs(right)));
    }
    for (NoteTrack& n : mNoteTracks) n.reset();
    for (DrumTrack& d : mDrumTracks) d.reset();
    resetEffects();
    mOffline.store(false, std::memory_order_release);

    // Playback clips at full scale; a file can do better and turn it down.
    constexpr float kCeiling = 0.97f;  // about -0.3 dBFS
    if (peak > kCeiling) {
        const float g = kCeiling / peak;
        for (float& v : out) v *= g;
    }
    // Drop the silent end of the tail, keep a short fade so it never clicks.
    auto silent = [&out](int64_t f) {
        return std::fabs(out[static_cast<size_t>(f) * 2]) < 1e-4f && std::fabs(out[static_cast<size_t>(f) * 2 + 1]) < 1e-4f;
    };
    int64_t end = total;
    while (end > length && silent(end - 1)) --end;
    out.resize(static_cast<size_t>(end) * 2);
    const int64_t fade = std::min<int64_t>(end, mSampleRate / 100);  // 10 ms
    for (int64_t i = 0; i < fade; ++i) {
        const float g = static_cast<float>(i) / static_cast<float>(fade);
        out[static_cast<size_t>(end - 1 - i) * 2] *= g;
        out[static_cast<size_t>(end - 1 - i) * 2 + 1] *= g;
    }
    return out;
}

std::vector<float> EngineCore::recentInput(int frames) const {
    frames = std::clamp(frames, 0, kRecentFrames);
    const uint32_t end = mRecentEnd.load(std::memory_order_acquire);
    std::vector<float> out(static_cast<size_t>(frames));
    for (int i = 0; i < frames; ++i) out[static_cast<size_t>(i)] = mRecent[(end - static_cast<uint32_t>(frames) + static_cast<uint32_t>(i)) % kRecentFrames];
    return out;
}

int64_t EngineCore::heardSongFrameAt(int64_t nowNanos) const {
    const int64_t transport = mTransportFrame.load();
    const int64_t sinceBlock = std::max<int64_t>(0, nowNanos - mBlockEndNanos.load());
    // Within one block at most (~40 ms), in case the audio thread stalls.
    const int64_t ahead = std::min<int64_t>(sinceBlock * mSampleRate / 1000000000LL, mSampleRate / 25);
    return transport + ahead - mOutputLatencyFrames.load() - mCountInFrames.load() + mSongStart.load();
}

EngineStatus EngineCore::status() {
    EngineStatus s;
    s.state = mState.load();
    s.sampleRate = mSampleRate;
    s.beatsPerBar = mBeatsPerBar.load();
    const int64_t transport = mTransportFrame.load();
    const int64_t countIn = mCountInFrames.load();
    const double fpb = Metronome::framesPerBeat(mSampleRate, mBpm.load());
    if (s.state != TransportState::Idle) {
        const int64_t heard = transport - mOutputLatencyFrames.load();
        // Playing, or recording from a spot mid-song (continuing a take), counts beats (and so bars) from the
        // song's start, the same origin as songFrame. The count-in counts its own beats from zero.
        const bool fromSongStart = s.state == TransportState::Playing || s.state == TransportState::Recording;
        const int64_t beatFrame = heard + (fromSongStart ? mSongStart.load() : 0);
        s.beat = beatFrame < 0 ? -1 : Metronome::beatAt(beatFrame, fpb);
        s.songFrame = heard - countIn + mSongStart.load();
    }
    s.countInBeats = static_cast<int>(std::llround(static_cast<double>(countIn) / fpb));
    s.armedTrack = mArmed.load();
    if (s.armedTrack >= 0) s.recordedFrames = mTracks[static_cast<size_t>(s.armedTrack)].recordedFrames();
    s.inputPeak = mInputPeak.exchange(0.0f);
    s.latencyFrames = static_cast<int>(mArmLatency.load());
    return s;
}

}  // namespace riffley
