#include "core/Synth.h"

#include <algorithm>
#include <cmath>

namespace riffley {

namespace {
constexpr double kTwoPi = 6.283185307179586;
double midiToHz(int pitch) { return 440.0 * std::pow(2.0, (pitch - 69) / 12.0); }
}  // namespace

std::vector<Note> notesFromFloats(const float* raw, size_t count, double rate) {
    std::vector<Note> out;
    for (size_t i = 0; i + kNoteStride <= count; i += kNoteStride) {
        const float* f = raw + i;
        const int64_t start = std::llround(f[0] * rate);
        const int64_t end = std::llround(f[1] * rate);
        if (end > start) out.push_back({start, end, static_cast<int>(std::lround(f[2])), std::clamp(f[3], 0.0f, 1.0f)});
    }
    return out;
}

float velocityAmp(float velocity) { return 0.45f + 0.55f * std::clamp(velocity, 0.0f, 1.0f); }

void NoteTrack::setNotes(std::vector<Note> notes, Instrument instrument, int sampleRate,
                         const SampledInstrument* sampler) {
    std::sort(notes.begin(), notes.end(), [](const Note& a, const Note& b) { return a.start < b.start; });
    mNotes = std::move(notes);
    delete mQueued.exchange(nullptr);
    delete mRetired.exchange(nullptr);
    mLength.store(endOf(mNotes), std::memory_order_relaxed);
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    setSound(instrument, sampler);
    reset();
}

void NoteTrack::setSound(Instrument instrument, const SampledInstrument* sampler) {
    mSampler = sampler;
    mInstrument = instrument;
    // Envelope: ~4 ms attack, ~70 ms release; keys fade over ~0.6 s while held.
    mAttackStep = 1.0f / (0.004f * mSampleRate);
    mRelease = std::exp(-1.0f / (0.07f * mSampleRate));
    mDecay = instrument == Instrument::Keys ? std::exp(-1.0f / (0.6f * mSampleRate)) : 1.0f;
    mAttackSampled = 1.0f / (0.004f * mSampleRate);
}

void NoteTrack::clear() {
    mNotes.clear();
    mNotes.shrink_to_fit();
    delete mQueued.exchange(nullptr);
    delete mRetired.exchange(nullptr);
    mLength.store(0, std::memory_order_relaxed);
    reset();
}

NoteTrack::~NoteTrack() {
    delete mQueued.exchange(nullptr);
    delete mRetired.exchange(nullptr);
}

void NoteTrack::queueNotes(std::vector<Note> notes, Instrument instrument, const SampledInstrument* sampler) {
    std::sort(notes.begin(), notes.end(), [](const Note& a, const Note& b) { return a.start < b.start; });
    // Lengths only grow while playing, so the song doesn't stop short of either line.
    mLength.store(std::max(mLength.load(std::memory_order_relaxed), endOf(notes)), std::memory_order_relaxed);
    delete mRetired.exchange(nullptr, std::memory_order_acq_rel);
    // A list queued before and not yet picked up is simply replaced.
    delete mQueued.exchange(new Queued{std::move(notes), instrument, sampler}, std::memory_order_acq_rel);
}

void NoteTrack::takeQueued(int64_t songFrame) {
    Queued* next = mQueued.exchange(nullptr, std::memory_order_acq_rel);
    if (next == nullptr) return;
    mNotes.swap(next->notes);
    if (next->instrument != mInstrument || next->sampler != mSampler) {
        // A new sound: sampled voices of the old one would be left hanging, so let
        // them go; the synth fades in on the new note.
        if (mSampler != nullptr && next->sampler == nullptr) {
            for (SamplerVoice& v : mVoices) v = SamplerVoice{};
        } else if (mSampler != nullptr && next->sampler != mSampler) {
            // Sampled -> another sampled sound: let go of the old notes (they fade with
            // the new sound's release). Left held they would be looped or cut by the
            // new sound's settings (e.g. a plucked bass bounced back and forth like a
            // sustained synth bass), which is heard as rumble.
            for (SamplerVoice& v : mVoices) if (v.active) v.end = 0;
        }
        mEnv = 0.0f;
        mAttacking = false;
        setSound(next->instrument, next->sampler);
    }
    // Rarely the control thread has not freed the last one yet: free it here.
    delete mRetired.exchange(next, std::memory_order_acq_rel);
    if (mSampler != nullptr) {
        // Start with the first note that has not begun; voices already sounding ring out.
        mIndex = static_cast<size_t>(std::lower_bound(mNotes.begin(), mNotes.end(), songFrame,
            [](const Note& n, int64_t f) { return n.start < f; }) - mNotes.begin());
    } else {
        // The synth plays the note under the playhead (retriggered, so the pitch is the new one's).
        mIndex = 0;
        mPlaying = -1;
    }
}

void NoteTrack::reset() {
    mIndex = 0;
    mPlaying = -1;
    mPhase = 0.0;
    mEnv = 0.0f;
    mAttacking = false;
    mNoteAmp = 1.0f;
    mLowpass = mLowpass2 = 0.0f;
    for (SamplerVoice& v : mVoices) v = SamplerVoice{};
}

float NoteTrack::render(int64_t songFrame) {
    if (mQueued.load(std::memory_order_relaxed) != nullptr) takeQueued(songFrame);
    if (mNotes.empty() || songFrame < 0) return 0.0f;
    if (mSampler != nullptr) return renderSampled(songFrame);

    // Skip notes that are over.
    while (mIndex < mNotes.size() && mNotes[mIndex].end <= songFrame) ++mIndex;
    const bool inNote = mIndex < mNotes.size() && mNotes[mIndex].start <= songFrame;
    if (inNote && mPlaying != static_cast<int>(mIndex)) {
        // New note: retrigger.
        mPlaying = static_cast<int>(mIndex);
        mPhaseInc = midiToHz(mNotes[mIndex].pitch) / mSampleRate;
        if (mInstrument == Instrument::Keys) mEnv = 0.0f;  // strike each note afresh
        mAttacking = true;
        // Relative to the default velocity, so untouched notes sound as before.
        mNoteAmp = velocityAmp(mNotes[mIndex].velocity) / velocityAmp(Note{}.velocity);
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
        default: {  // keys, and sampled sounds while their samples load
            s = static_cast<float>(0.5 * std::sin(kTwoPi * p) + 0.18 * std::sin(2 * kTwoPi * p) +
                                   0.06 * std::sin(3 * kTwoPi * p));
            break;
        }
    }
    return s * mEnv * mNoteAmp * gain.load(std::memory_order_relaxed);
}

float NoteTrack::renderSampled(int64_t songFrame) {
    const SampledInstrument& inst = *mSampler;
    // Start every note that begins now (chords start several at once).
    while (mIndex < mNotes.size() && mNotes[mIndex].start <= songFrame) {
        const Note& n = mNotes[mIndex++];
        if (n.end <= songFrame) continue;  // missed (e.g. started mid-song)
        const SampledInstrument::Zone* zone = inst.pick(n.pitch, n.velocity);
        if (zone == nullptr) continue;
        // Free voice, else steal the quietest.
        SamplerVoice* voice = &mVoices[0];
        for (SamplerVoice& v : mVoices) {
            if (!v.active) { voice = &v; break; }
            if (v.env * v.amp < voice->env * voice->amp) voice = &v;
        }
        voice->zone = zone;
        voice->pos = 0.0;
        voice->direction = 1;
        voice->step = std::pow(2.0, (n.pitch - zone->root) / 12.0) * zone->sourceRate / mSampleRate;
        voice->end = n.end;
        voice->amp = velocityAmp(n.velocity);
        voice->env = 0.0f;
        voice->active = true;
    }

    const float release = std::exp(-1.0f / (std::max(0.01f, inst.releaseSeconds) * mSampleRate));
    float out = 0.0f;
    for (SamplerVoice& v : mVoices) {
        if (!v.active) continue;
        const std::vector<float>& d = v.zone->data;
        const double last = static_cast<double>(d.size()) - 2.0;
        const bool held = songFrame < v.end;
        if (held) {
            v.env = std::min(1.0f, v.env + mAttackSampled);
        } else {
            v.env *= release;
            if (v.env < 1e-4f) { v.active = false; continue; }
        }
        if (inst.sustains && held) {
            // Bounce inside the steady middle of the recording (before the
            // fade the build script baked into its end).
            const double loopStart = 0.35 * d.size();
            const double loopEnd = d.size() - 0.35 * v.zone->sourceRate;
            if (loopEnd > loopStart + 1000) {
                if (v.direction > 0 && v.pos >= loopEnd) v.direction = -1;
                if (v.direction < 0 && v.pos <= loopStart) v.direction = 1;
            }
        }
        if (v.pos >= last || v.pos < 0.0) { v.active = false; continue; }
        const size_t i = static_cast<size_t>(v.pos);
        const float frac = static_cast<float>(v.pos - static_cast<double>(i));
        out += (d[i] + (d[i + 1] - d[i]) * frac) * v.env * v.amp;
        v.pos += v.step * v.direction;
    }
    return out * gain.load(std::memory_order_relaxed);
}

}  // namespace riffley
