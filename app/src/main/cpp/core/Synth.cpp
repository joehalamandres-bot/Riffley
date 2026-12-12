#include "core/Synth.h"

#include <algorithm>
#include <cmath>

namespace riffley {

namespace {
constexpr double kTwoPi = 6.283185307179586;
double midiToHz(int pitch) { return 440.0 * std::pow(2.0, (pitch - 69) / 12.0); }
}  // namespace

void NoteTrack::setNotes(std::vector<Note> notes, Instrument instrument, int sampleRate) {
    std::sort(notes.begin(), notes.end(), [](const Note& a, const Note& b) { return a.start < b.start; });
    mNotes = std::move(notes);
    mInstrument = instrument;
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    // Envelope: ~4 ms attack, ~70 ms release; keys fade over ~0.6 s while held.
    mAttackStep = 1.0f / (0.004f * mSampleRate);
    mRelease = std::exp(-1.0f / (0.07f * mSampleRate));
    mDecay = instrument == Instrument::Keys ? std::exp(-1.0f / (0.6f * mSampleRate)) : 1.0f;
    reset();
}

void NoteTrack::clear() {
    mNotes.clear();
    mNotes.shrink_to_fit();
    reset();
}

void NoteTrack::reset() {
    mIndex = 0;
    mPlaying = -1;
    mPhase = 0.0;
    mEnv = 0.0f;
    mAttacking = false;
    mLowpass = mLowpass2 = 0.0f;
}

float NoteTrack::render(int64_t songFrame) {
    if (mNotes.empty() || songFrame < 0) return 0.0f;

    // Skip notes that are over.
    while (mIndex < mNotes.size() && mNotes[mIndex].end <= songFrame) ++mIndex;
    const bool inNote = mIndex < mNotes.size() && mNotes[mIndex].start <= songFrame;
    if (inNote && mPlaying != static_cast<int>(mIndex)) {
        // New note: retrigger.
        mPlaying = static_cast<int>(mIndex);
        mPhaseInc = midiToHz(mNotes[mIndex].pitch) / mSampleRate;
        if (mInstrument == Instrument::Keys) mEnv = 0.0f;  // strike each note afresh
        mAttacking = true;
    }
    const bool gate = inNote;
    if (!gate) mPlaying = -1;

    if (gate) {
        if (mAttacking) {
            mEnv += mAttackStep;
            if (mEnv >= 1.0f) { mEnv = 1.0f; mAttacking = false; }
        } else {
            mEnv *= mDecay;  // keys fade while held; other sounds sustain (mDecay = 1)
        }
    } else {
        mEnv *= mRelease;
        if (mEnv < 1e-5f) { mEnv = 0.0f; return 0.0f; }
    }

    mPhase += mPhaseInc;
    if (mPhase >= 1.0) mPhase -= 1.0;
    const double p = mPhase;
    float s = 0.0f;
    switch (mInstrument) {
        case Instrument::Lead: {
            // Saw, softened by a two-pole low-pass.
            const float saw = static_cast<float>(2.0 * p - 1.0);
            mLowpass += 0.25f * (saw - mLowpass);
            mLowpass2 += 0.25f * (mLowpass - mLowpass2);
            s = 0.5f * mLowpass2;
            break;
        }
        case Instrument::Bass: {
            const float square = p < 0.5 ? 1.0f : -1.0f;
            const float sub = static_cast<float>(std::sin(kTwoPi * p));
            mLowpass += 0.08f * (0.5f * square + sub - mLowpass);
            mLowpass2 += 0.08f * (mLowpass - mLowpass2);
            s = 0.55f * mLowpass2;
            break;
        }
        case Instrument::Keys: {
            s = static_cast<float>(0.5 * std::sin(kTwoPi * p) + 0.18 * std::sin(2 * kTwoPi * p) +
                                   0.06 * std::sin(3 * kTwoPi * p));
            break;
        }
    }
    return s * mEnv * gain.load(std::memory_order_relaxed);
}

}  // namespace riffley
