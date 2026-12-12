#pragma once

#include <atomic>
#include <cstdint>
#include <vector>

namespace riffley {

struct Note {
    int64_t start;  // song frame
    int64_t end;    // song frame, exclusive
    int pitch;      // MIDI note number
};

enum class Instrument : int32_t { Lead = 0, Bass = 1, Keys = 2 };

// The notes of an instrument track and a simple monophonic synth that plays
// them. A placeholder for real instrument sounds (later step): good enough to
// judge whether the right notes came out of a hum.
//
// Threading: setNotes() runs on the control thread while the engine is idle;
// render() runs on the audio thread.
class NoteTrack {
public:
    void setNotes(std::vector<Note> notes, Instrument instrument, int sampleRate);
    void clear();
    bool empty() const { return mNotes.empty(); }
    int64_t lengthFrames() const { return mNotes.empty() ? 0 : mNotes.back().end; }

    // --- audio thread ---
    void reset();  // call when the transport starts from the top
    float render(int64_t songFrame);

    std::atomic<bool> muted{false};
    std::atomic<float> gain{0.6f};

private:
    std::vector<Note> mNotes;  // sorted by start, not overlapping
    Instrument mInstrument = Instrument::Lead;
    int mSampleRate = 48000;

    // Voice state (audio thread).
    size_t mIndex = 0;
    int mPlaying = -1;      // index of the note being held, -1 if none
    double mPhase = 0.0;
    double mPhaseInc = 0.0;
    float mEnv = 0.0f;
    bool mAttacking = false;
    float mDecay = 1.0f;    // per-sample multiplier while held (keys decay)
    float mAttackStep = 0.005f;
    float mRelease = 0.999f;
    float mLowpass = 0.0f;
    float mLowpass2 = 0.0f;
};

}  // namespace riffley
