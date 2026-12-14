#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <vector>

#include "core/Sampler.h"

namespace riffley {

struct Note {
    int64_t start;  // song frame
    int64_t end;    // song frame, exclusive
    int pitch;      // MIDI note number
    float velocity = 0.8f;  // 0..1
};

// Level of a note played at [velocity] (0..1): soft notes are quieter, never silent.
float velocityAmp(float velocity);

// 0-2 are the built-in synth sounds; the rest are sampled instruments.
enum class Instrument : int32_t { Lead = 0, Bass = 1, Keys = 2, Piano = 3, Strings = 4, SampledBass = 5, Guitar = 6 };
constexpr int kFirstSampled = 3;
constexpr int kInstrumentCount = 7;

// The notes of an instrument track, played either by a simple monophonic
// synth or, polyphonically (notes may overlap, e.g. chords), by a sampled
// instrument.
//
// Threading: setNotes() runs on the control thread while the engine is idle;
// render() runs on the audio thread.
class NoteTrack {
public:
    // sampler: the sampled instrument to play, or nullptr for the synth.
    void setNotes(std::vector<Note> notes, Instrument instrument, int sampleRate,
                  const SampledInstrument* sampler = nullptr);
    void clear();
    bool empty() const { return mNotes.empty(); }
    int64_t lengthFrames() const { return mNotes.empty() ? 0 : mNotes.back().end; }

    // --- audio thread ---
    void reset();  // call when the transport starts from the top
    float render(int64_t songFrame);

    std::atomic<bool> muted{false};
    std::atomic<float> gain{0.6f};

private:
    float renderSampled(int64_t songFrame);

    std::vector<Note> mNotes;  // sorted by start; overlap only when sampled
    const SampledInstrument* mSampler = nullptr;
    static constexpr int kVoices = 16;
    std::array<SamplerVoice, kVoices> mVoices{};
    float mAttackSampled = 0.01f;
    Instrument mInstrument = Instrument::Lead;
    int mSampleRate = 48000;

    // Voice state (audio thread).
    size_t mIndex = 0;
    int mPlaying = -1;      // index of the note being held, -1 if none
    double mPhase = 0.0;
    double mPhaseInc = 0.0;
    float mEnv = 0.0f;
    bool mAttacking = false;
    float mNoteAmp = 1.0f;  // the held note's velocity level (synth sounds)
    float mDecay = 1.0f;    // per-sample multiplier while held (keys decay)
    float mAttackStep = 0.005f;
    float mRelease = 0.999f;
    float mLowpass = 0.0f;
    float mLowpass2 = 0.0f;
};

}  // namespace riffley
