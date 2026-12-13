#include "core/Effects.h"

#include <algorithm>
#include <cmath>

namespace riffley {

namespace {
constexpr double kPi = 3.14159265358979323846;

float dbToGain(float db) { return std::pow(10.0f, db / 20.0f); }

// Keeps decaying tails from turning into denormals, which are slow on some CPUs.
inline float undenormal(float x) { return std::fabs(x) < 1e-15f ? 0.0f : x; }
}  // namespace

// ---- Biquad (Robert Bristow-Johnson's cookbook) ----

static void normalise(Biquad& f, double b0, double b1, double b2, double a0, double a1, double a2) {
    f.b0 = static_cast<float>(b0 / a0);
    f.b1 = static_cast<float>(b1 / a0);
    f.b2 = static_cast<float>(b2 / a0);
    f.a1 = static_cast<float>(a1 / a0);
    f.a2 = static_cast<float>(a2 / a0);
}

void Biquad::setHighPass(double rate, double hz, double q) {
    const double w = 2 * kPi * std::min(hz, rate * 0.45) / rate;
    const double c = std::cos(w), alpha = std::sin(w) / (2 * q);
    normalise(*this, (1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha);
}

void Biquad::setLowPass(double rate, double hz, double q) {
    const double w = 2 * kPi * std::min(hz, rate * 0.45) / rate;
    const double c = std::cos(w), alpha = std::sin(w) / (2 * q);
    normalise(*this, (1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha);
}

void Biquad::setLowShelf(double rate, double hz, double gainDb) {
    const double A = std::pow(10.0, gainDb / 40), w = 2 * kPi * hz / rate;
    const double c = std::cos(w), s = std::sin(w), alpha = s / 2 * std::sqrt(2.0);  // slope 1
    const double r = 2 * std::sqrt(A) * alpha;
    normalise(*this, A * ((A + 1) - (A - 1) * c + r), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - r),
              (A + 1) + (A - 1) * c + r, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - r);
}

void Biquad::setHighShelf(double rate, double hz, double gainDb) {
    const double A = std::pow(10.0, gainDb / 40), w = 2 * kPi * std::min(hz, rate * 0.45) / rate;
    const double c = std::cos(w), s = std::sin(w), alpha = s / 2 * std::sqrt(2.0);
    const double r = 2 * std::sqrt(A) * alpha;
    normalise(*this, A * ((A + 1) + (A - 1) * c + r), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - r),
              (A + 1) - (A - 1) * c + r, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - r);
}

void Biquad::setPeak(double rate, double hz, double q, double gainDb) {
    const double A = std::pow(10.0, gainDb / 40), w = 2 * kPi * hz / rate;
    const double c = std::cos(w), alpha = std::sin(w) / (2 * q);
    normalise(*this, 1 + alpha * A, -2 * c, 1 - alpha * A, 1 + alpha / A, -2 * c, 1 - alpha / A);
}

// ---- FxSettings ----

FxSettings FxSettings::fromArray(const float* v, int n) {
    FxSettings s;
    auto at = [&](int i, float fallback) { return i < n && std::isfinite(v[i]) ? v[i] : fallback; };
    s.lowCutHz = std::clamp(at(0, 0), 0.0f, 400.0f);
    s.bassDb = std::clamp(at(1, 0), -12.0f, 12.0f);
    s.middleDb = std::clamp(at(2, 0), -12.0f, 12.0f);
    s.trebleDb = std::clamp(at(3, 0), -12.0f, 12.0f);
    s.squash = std::clamp(at(4, 0), 0.0f, 1.0f);
    s.pan = std::clamp(at(5, 0), -1.0f, 1.0f);
    s.reverb = std::clamp(at(6, 0), 0.0f, 1.0f);
    s.echo = std::clamp(at(7, 0), 0.0f, 1.0f);
    return s;
}

// ---- TrackFx ----

void TrackFx::set(const FxSettings& s) {
    mLowCut.store(s.lowCutHz);
    mBass.store(s.bassDb);
    mMiddle.store(s.middleDb);
    mTreble.store(s.trebleDb);
    mSquash.store(s.squash);
    mPan.store(s.pan);
    mReverb.store(s.reverb);
    mEcho.store(s.echo);
    mDirty.store(true, std::memory_order_release);
}

FxSettings TrackFx::settings() const {
    FxSettings s;
    s.lowCutHz = mLowCut.load();
    s.bassDb = mBass.load();
    s.middleDb = mMiddle.load();
    s.trebleDb = mTreble.load();
    s.squash = mSquash.load();
    s.pan = mPan.load();
    s.reverb = mReverb.load();
    s.echo = mEcho.load();
    return s;
}

void TrackFx::reset() {
    mLowCutFilter.reset();
    mLow.reset();
    mMid.reset();
    mHigh.reset();
    mEnv = 0;
}

void TrackFx::update() {
    const double rate = mRate;
    const float lowCut = mLowCut.load(), bass = mBass.load(), middle = mMiddle.load(), treble = mTreble.load();
    const float squash = mSquash.load(), pan = mPan.load();
    if (lowCut > 0) mLowCutFilter.setHighPass(rate, lowCut); else mLowCutFilter.setBypass();
    if (bass != 0) mLow.setLowShelf(rate, 120, bass); else mLow.setBypass();
    if (middle != 0) mMid.setPeak(rate, 1000, 0.7, middle); else mMid.setBypass();
    if (treble != 0) mHigh.setHighShelf(rate, 6000, treble); else mHigh.setBypass();
    mEq = lowCut > 0 || bass != 0 || middle != 0 || treble != 0;

    // Compression: more squash = lower threshold and higher ratio. Make-up gain
    // gives back about half of what a loud part loses, so turning it up makes
    // the track more even rather than just quieter.
    mComp = squash > 0.001f;
    mThresholdDb = -6.0f - 24.0f * squash;
    const float ratio = 1.5f + 4.5f * squash;
    mSlope = 1.0f - 1.0f / ratio;
    mMakeup = dbToGain(-mThresholdDb * mSlope * 0.5f);
    mAttack = std::exp(-1.0f / (0.005f * mRate));
    mRelease = std::exp(-1.0f / (0.150f * mRate));

    // Equal-power pan, scaled so a centred track is exactly as loud on each
    // speaker as the old mono mix (hard left is then +3 dB on that side).
    const double angle = (pan + 1.0) * kPi / 4;
    mGainL = static_cast<float>(std::cos(angle) * std::sqrt(2.0));
    mGainR = static_cast<float>(std::sin(angle) * std::sqrt(2.0));

    mReverbSend = mReverb.load();
    mEchoSend = mEcho.load();
    mNeutral = !mEq && !mComp && pan == 0 && mReverbSend == 0 && mEchoSend == 0;
}

void TrackFx::process(float in, float& left, float& right, float& reverbSend, float& echoSend) {
    if (mDirty.exchange(false, std::memory_order_acq_rel)) update();
    if (mNeutral) {
        left += in;
        right += in;
        return;
    }
    float x = in;
    if (mEq) x = mHigh.process(mMid.process(mLow.process(mLowCutFilter.process(x))));
    if (mComp) {
        const float level = std::fabs(x);
        mEnv = level > mEnv ? mAttack * mEnv + (1 - mAttack) * level : mRelease * mEnv + (1 - mRelease) * level;
        mEnv = undenormal(mEnv);
        float gain = mMakeup;
        if (mEnv > 1e-6f) {
            const float overDb = 20.0f * std::log10(mEnv) - mThresholdDb;
            if (overDb > 0) gain *= dbToGain(-overDb * mSlope);
        }
        x *= gain;
    }
    left += x * mGainL;
    right += x * mGainR;
    reverbSend += x * mReverbSend;
    echoSend += x * mEchoSend;
}

// ---- Reverb ----

namespace {
// Freeverb's tunings at 44.1 kHz, scaled to the engine rate.
constexpr int kCombTuning[] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
constexpr int kAllpassTuning[] = {556, 441, 341, 225};
constexpr int kStereoSpread = 23;
constexpr float kRoom = 0.87f;      // feedback: a medium room, about 1.5 s
constexpr float kDamp = 0.25f;      // a little darker than bright, less hiss
constexpr float kWet = 2.5f;       // send 1 = about -4 dB under the dry track, 0.3 = about -14 dB
}  // namespace

float Reverb::Comb::process(float x, float feedback, float damp) {
    const float out = buf[pos];
    store = undenormal(out * (1 - damp) + store * damp);
    buf[pos] = x + store * feedback;
    if (++pos >= buf.size()) pos = 0;
    return out;
}

float Reverb::Allpass::process(float x) {
    const float b = buf[pos];
    buf[pos] = undenormal(x + b * 0.5f);
    if (++pos >= buf.size()) pos = 0;
    return b - x;
}

void Reverb::setSampleRate(int rate) {
    const double scale = rate / 44100.0;
    for (int i = 0; i < kCombs; ++i) {
        mCombL[i].buf.assign(static_cast<size_t>(kCombTuning[i] * scale), 0.0f);
        mCombR[i].buf.assign(static_cast<size_t>((kCombTuning[i] + kStereoSpread) * scale), 0.0f);
    }
    for (int i = 0; i < kAllpasses; ++i) {
        mApL[i].buf.assign(static_cast<size_t>(kAllpassTuning[i] * scale), 0.0f);
        mApR[i].buf.assign(static_cast<size_t>((kAllpassTuning[i] + kStereoSpread) * scale), 0.0f);
    }
    // Keep the low end out of the room (mud) and the top out (fizz).
    mInputHp.setHighPass(rate, 200);
    mInputLp.setLowPass(rate, 7000);
    mPreDelay.assign(static_cast<size_t>(rate * 0.02), 0.0f);  // 20 ms keeps the dry note clear
    reset();
}

void Reverb::reset() {
    for (auto* combs : {&mCombL, &mCombR})
        for (Comb& c : *combs) { std::fill(c.buf.begin(), c.buf.end(), 0.0f); c.pos = 0; c.store = 0; }
    for (auto* aps : {&mApL, &mApR})
        for (Allpass& a : *aps) { std::fill(a.buf.begin(), a.buf.end(), 0.0f); a.pos = 0; }
    std::fill(mPreDelay.begin(), mPreDelay.end(), 0.0f);
    mPrePos = 0;
    mInputHp.reset();
    mInputLp.reset();
}

void Reverb::process(float in, float& left, float& right) {
    if (mPreDelay.empty()) return;
    float x = mPreDelay[mPrePos];
    mPreDelay[mPrePos] = mInputLp.process(mInputHp.process(in));
    if (++mPrePos >= mPreDelay.size()) mPrePos = 0;
    x *= 0.015f * kCombs;  // Freeverb's fixed input gain, summed over its combs
    float l = 0, r = 0;
    for (int i = 0; i < kCombs; ++i) {
        l += mCombL[i].process(x, kRoom, kDamp);
        r += mCombR[i].process(x, kRoom, kDamp);
    }
    l /= kCombs;
    r /= kCombs;
    for (int i = 0; i < kAllpasses; ++i) {
        l = mApL[i].process(l);
        r = mApR[i].process(r);
    }
    left += l * kWet;
    right += r * kWet;
}

// ---- Echo ----

void Echo::setSampleRate(int rate) {
    // Room for a dotted eighth at the slowest tempo (40 bpm: 1.125 s).
    const size_t frames = static_cast<size_t>(rate * 1.5);
    mL.assign(frames, 0.0f);
    mR.assign(frames, 0.0f);
    mToneL.setLowPass(rate, 3500);
    mToneR.setLowPass(rate, 3500);
    mInputHp.setHighPass(rate, 250);
    reset();
}

void Echo::reset() {
    std::fill(mL.begin(), mL.end(), 0.0f);
    std::fill(mR.begin(), mR.end(), 0.0f);
    mPos = 0;
    mToneL.reset();
    mToneR.reset();
    mInputHp.reset();
}

void Echo::process(float in, float& left, float& right) {
    if (mL.empty()) return;
    constexpr float kFeedback = 0.38f;
    const size_t n = mL.size();
    const size_t d = static_cast<size_t>(std::clamp(mDelay, 1.0, static_cast<double>(n - 1)));
    const size_t read = (mPos + n - d) % n;
    const float l = mL[read], r = mR[read];
    // Ping-pong: the input starts on the left, each repeat crosses over.
    mL[mPos] = undenormal(mInputHp.process(in) + mToneR.process(r) * kFeedback);
    mR[mPos] = undenormal(mToneL.process(l) * kFeedback);
    if (++mPos >= n) mPos = 0;
    left += l;
    right += r;
}

// ---- Limiter ----

void Limiter::setSampleRate(int rate) {
    mRelease = std::exp(-1.0f / (0.12f * rate));
    reset();
}

void Limiter::process(float& left, float& right) {
    const float peak = std::max(std::fabs(left), std::fabs(right));
    const float needed = peak > kCeiling ? kCeiling / peak : 1.0f;
    // Clamp down at once, recover slowly.
    mGain = needed < mGain ? needed : needed - (needed - mGain) * mRelease;
    left *= mGain;
    right *= mGain;
}

}  // namespace riffley
