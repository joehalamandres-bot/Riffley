#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <vector>

namespace riffley {

// Per-track effects and the shared reverb and echo buses.
//
// Every track slot has its own chain: low cut -> 3-band EQ -> compressor ->
// pan, plus a reverb send and an echo send. Each reverb type (Room, Hall,
// Plate, Spring) and each delay type is one shared bus: tracks that pick the
// same type share it (they sound like they are in the same room), and a bus
// nobody has sent to for a while is skipped, so it stays cheap on a phone. Settings are atomics set on any thread; the audio thread notices a
// change and recomputes its filters at the start of the next frame.
//
// A fresh TrackFx is neutral (flat, no compression, centre, dry), so a track
// sounds exactly as before until the app sends its smart defaults.

// RBJ biquad, transposed direct form II.
struct Biquad {
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    float z1 = 0, z2 = 0;

    float process(float x) {
        const float y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }
    void reset() { z1 = z2 = 0; }
    void setBypass() { b0 = 1; b1 = b2 = a1 = a2 = 0; }
    void setHighPass(double rate, double hz, double q = 0.7071);
    void setLowPass(double rate, double hz, double q = 0.7071);
    void setLowShelf(double rate, double hz, double gainDb);
    void setHighShelf(double rate, double hz, double gainDb);
    void setPeak(double rate, double hz, double q, double gainDb);
};

enum class ReverbType : int { Room = 0, Hall, Plate, Spring };
constexpr int kReverbTypes = 4;
enum class EchoType : int { Quarter = 0, DottedEighth, Eighth, Slapback, PingPong };
constexpr int kEchoTypes = 5;
enum class CompType : int { Gentle = 0, Punchy, Squash };
constexpr int kCompTypes = 3;

// What the app can set on a track. Plain values, no units guessing.
struct FxSettings {
    float lowCutHz = 0;    // high-pass below this; 0 = off
    float bassDb = 0;      // low shelf at 120 Hz, -12..12
    float middleDb = 0;    // wide bell at 1 kHz, -12..12
    float trebleDb = 0;    // high shelf at 6 kHz, -12..12
    float squash = 0;      // compression amount 0..1 (0 = off), with make-up gain
    float pan = 0;         // -1 left .. 1 right, equal power
    float reverb = 0;      // send to the shared reverb, 0..1
    float echo = 0;        // send to the shared echo, 0..1
    int reverbType = 0;    // ReverbType
    int echoType = static_cast<int>(EchoType::DottedEighth);
    int compType = 0;      // CompType

    static constexpr int kCount = 11;
    // Order used over JNI: the fields above, top to bottom.
    static FxSettings fromArray(const float* v, int n);
};

// One track's chain. set() on any thread, process() on the audio thread.
class TrackFx {
public:
    void set(const FxSettings& s);
    FxSettings settings() const;

    // --- audio thread ---
    void setSampleRate(int rate) { mRate = rate; mDirty.store(true); }
    void reset();
    // Mono in; adds the processed, panned signal to left/right and its
    // reverb and echo sends to the inputs of the buses of its chosen types
    // (reverbIn has kReverbTypes entries, echoIn kEchoTypes).
    void process(float in, float& left, float& right, float* reverbIn, float* echoIn);
    // True when the chain changes nothing (lets the mixer skip the maths).
    bool neutral() const { return mNeutral; }

private:
    void update();

    std::atomic<float> mLowCut{0}, mBass{0}, mMiddle{0}, mTreble{0}, mSquash{0}, mPan{0}, mReverb{0}, mEcho{0};
    std::atomic<int> mReverbType{0}, mEchoType{static_cast<int>(EchoType::DottedEighth)}, mCompType{0};
    std::atomic<bool> mDirty{true};

    int mRate = 48000;
    bool mNeutral = true;
    bool mEq = false;
    Biquad mLowCutFilter, mLow, mMid, mHigh;
    // Compressor state
    bool mComp = false;
    float mThresholdDb = 0, mSlope = 0, mMakeup = 1;
    float mAttack = 0, mRelease = 0, mEnv = 0;
    float mGainL = 0.70710678f, mGainR = 0.70710678f;
    float mReverbSend = 0, mEchoSend = 0;
    int mReverbBus = 0, mEchoBus = 1;
};

// Freeverb-style stereo reverb. The type sets its size, decay, brightness
// and pre-delay: Room (medium, slightly dark), Hall (big, long), Plate
// (dense and bright), Spring (short, boxy and twangy, like a guitar amp).
class Reverb {
public:
    // Set the type before setSampleRate (it sizes the buffers).
    void setType(ReverbType type) { mType = type; }
    void setSampleRate(int rate);
    void reset();
    void process(float in, float& left, float& right);

private:
    struct Comb {
        std::vector<float> buf;
        size_t pos = 0;
        float store = 0;
        float process(float x, float feedback, float damp);
    };
    struct Allpass {
        std::vector<float> buf;
        size_t pos = 0;
        float process(float x);
    };
    static constexpr int kCombs = 8;
    static constexpr int kAllpasses = 4;
    std::array<Comb, kCombs> mCombL, mCombR;
    std::array<Allpass, kAllpasses> mApL, mApR;
    Biquad mInputHp, mInputLp;
    std::vector<float> mPreDelay;
    size_t mPrePos = 0;
    ReverbType mType = ReverbType::Room;
    float mFeedback = 0.87f, mDamp = 0.25f, mWet = 2.5f;
};

// Tempo echo with darker repeats. The type sets the time (a quarter, dotted
// eighth or eighth note, or a fixed short slapback), how many repeats, and
// whether they sit in the middle or bounce between the speakers (ping-pong,
// on a dotted eighth).
class Echo {
public:
    void setType(EchoType type) { mType = type; }
    void setSampleRate(int rate);
    void reset();
    // Picks the delay time for this tempo (slapback ignores it).
    void setTempo(double framesPerBeat);
    void process(float in, float& left, float& right);

private:
    std::vector<float> mL, mR;
    size_t mPos = 0;
    double mDelay = 18000;
    int mRate = 48000;
    EchoType mType = EchoType::DottedEighth;
    Biquad mToneL, mToneR, mInputHp;
};

// Keeps the final mix under a ceiling without the crunch of hard clipping.
// Instant attack, smooth release; transparent while the mix stays below it.
class Limiter {
public:
    void setSampleRate(int rate);
    void reset() { mGain = 1; }
    void process(float& left, float& right);

private:
    float mGain = 1;
    float mRelease = 0.9998f;
    static constexpr float kCeiling = 0.95f;
};

}  // namespace riffley
