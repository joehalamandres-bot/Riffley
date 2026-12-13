#include "core/EngineCore.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <thread>

namespace riffley {

EngineCore::EngineCore() {
    mMetronome.setSampleRate(mSampleRate);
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
}

void EngineCore::setSampleRate(int sampleRate) {
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    mMetronome.setSampleRate(mSampleRate);
}

void EngineCore::setAudioRunning(bool running) { mAudioRunning.store(running); }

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
    const int64_t seen = mBlocksRendered.load();
    while (mBlocksRendered.load() == seen) {
        if (steady_clock::now() > deadline || !mAudioRunning.load()) break;
        std::this_thread::sleep_for(milliseconds(1));
    }
    if (mState.load() != TransportState::Idle) {
        // The audio thread is stuck or gone; take over.
        mPending.store(Command::None);
        finishRecordingAndIdle();
    }
}

bool EngineCore::startRecording(int track, int64_t latencyFrames, int maxSeconds, bool captureReference,
                                int64_t stopAtSongFrame, int64_t songStartFrame) {
    if (track < 0 || track >= kMaxTracks) return false;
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
    mArmLatency.store(latencyFrames);
    mSongStart.store(std::max<int64_t>(0, songStartFrame));
    post(Command::CountIn);
    return true;
}

bool EngineCore::startPlayback() {
    stopAndWait();
    mSongStart.store(0);
    if (songLengthFrames() <= 0) return false;
    post(Command::Play);
    return true;
}

bool EngineCore::startClickOnly() {
    stopAndWait();
    mSongStart.store(0);
    post(Command::Click);
    return true;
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
    mRunFramesPerBeat = Metronome::framesPerBeat(mSampleRate, mBpm.load());
    mRunBeatsPerBar = mBeatsPerBar.load();
    mTransportFrame.store(0);
    mStopAtFrame = -1;
    for (NoteTrack& n : mNoteTracks) n.reset();
    for (DrumTrack& d : mDrumTracks) d.reset();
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
            mStopAtFrame = songLengthFrames() + mSampleRate / 2;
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
    applyCommand(mPending.exchange(Command::None, std::memory_order_acq_rel));

    // Input level meter, always on so the user can check the mic.
    float peak = mInputPeak.load(std::memory_order_relaxed);
    for (int i = 0; i < inputFrames; ++i) peak = std::max(peak, std::fabs(input[i]));
    mInputPeak.store(peak, std::memory_order_relaxed);
    {
        uint32_t end = mRecentEnd.load(std::memory_order_relaxed);
        for (int i = 0; i < inputFrames; ++i) mRecent[(end + static_cast<uint32_t>(i)) % kRecentFrames] = input[i];
        mRecentEnd.store(end + static_cast<uint32_t>(inputFrames), std::memory_order_release);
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
        float mix = 0.0f;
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
        // Continuing a song (songStart > 0): the count-in plays the bars before.
        if (state == TransportState::Recording || state == TransportState::Playing ||
            (state == TransportState::CountIn && songStart > 0)) {
            const int64_t songFrame = frame - countIn + songStart;
            // Never play back what we are recording (the old take does play before it).
            float left = 0.0f, right = 0.0f;
            mixSongFrame(songFrame, songFrame >= songStart ? armed : -1, left, right);
            mix += 0.5f * (left + right);  // the phone plays mono for now
        }
        mix += mPads.render(-1, false);
        if (click) mix += clickVolume * mMetronome.sampleAt(frame, mRunFramesPerBeat, mRunBeatsPerBar);

        mix = std::clamp(mix, -1.0f, 1.0f);
        if (state == TransportState::Recording && captureReference) {
            mTracks[static_cast<size_t>(armed)].writeReference(mix);
        }
        for (int c = 0; c < channels; ++c) output[i * channels + c] = mix;

        if (state != TransportState::Idle) ++frame;
        if (state == TransportState::CountIn && frame >= countIn) {
            mTracks[static_cast<size_t>(armed)].beginRecording(mArmLatency.load(std::memory_order_relaxed));
            state = TransportState::Recording;
            setStateFromAudio(state);
            // Input arrives in blocks too: start at the matching point of this block.
            recordFromInput = static_cast<int>(static_cast<int64_t>(i + 1) * inputFrames / outputFrames);
        } else if (state == TransportState::Recording && armStopAt >= 0 && frame - countIn >= armStopAt) {
            // Record N bars: done. Keep this block's input first.
            if (armed >= 0 && recordFromInput >= 0) {
                mTracks[static_cast<size_t>(armed)].write(input + recordFromInput, inputFrames - recordFromInput);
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

void EngineCore::mixSongFrame(int64_t songFrame, int skip, float& left, float& right) {
    float mix = 0.0f;
    for (int t = 0; t < kMaxTracks; ++t) {
        if (t == skip) continue;
        const Track& track = mTracks[static_cast<size_t>(t)];
        if (!track.muted.load(std::memory_order_relaxed)) {
            mix += track.sampleAt(songFrame) * track.gain.load(std::memory_order_relaxed);
        }
    }
    for (int t = 0; t < kMaxTracks; ++t) {
        if (t == skip) continue;
        NoteTrack& notes = mNoteTracks[static_cast<size_t>(t)];
        if (notes.muted.load(std::memory_order_relaxed)) continue;
        mix += notes.render(songFrame);
    }
    for (int t = 0; t < kMaxTracks; ++t) {
        if (t == skip) continue;
        DrumTrack& drums = mDrumTracks[static_cast<size_t>(t)];
        if (drums.empty()) continue;
        const float d = drums.render(songFrame, true);
        if (!drums.muted.load(std::memory_order_relaxed)) mix += d;
    }
    left = mix;
    right = mix;
}

std::vector<float> EngineCore::bounce(double tailSeconds) {
    stopAndWait();
    const int64_t length = songLengthFrames();
    if (length <= 0) return {};
    const int64_t total = length + static_cast<int64_t>(std::max(0.0, tailSeconds) * mSampleRate);
    // The audio thread leaves the tracks alone while idle, so render them here.
    for (NoteTrack& n : mNoteTracks) n.reset();
    for (DrumTrack& d : mDrumTracks) d.reset();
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
        s.beat = heard < 0 ? -1 : Metronome::beatAt(heard, fpb);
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
