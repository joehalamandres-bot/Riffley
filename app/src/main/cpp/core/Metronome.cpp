#include "core/Metronome.h"

#include <cmath>

namespace riffley {

namespace {
void buildClick(std::vector<float>& table, int sampleRate, double freq, float amp) {
    const int len = sampleRate * 35 / 1000;  // 35 ms
    table.resize(static_cast<size_t>(len));
    const double twoPi = 6.283185307179586;
    for (int i = 0; i < len; ++i) {
        const double t = static_cast<double>(i) / sampleRate;
        const double attack = std::fmin(1.0, i / (0.001 * sampleRate));  // 1 ms ramp, no pop
        const double env = attack * std::exp(-t * 90.0);
        table[static_cast<size_t>(i)] =
                static_cast<float>(amp * env * (std::sin(twoPi * freq * t) +
                                                0.3 * std::sin(twoPi * freq * 2.0 * t)));
    }
}
}  // namespace

void Metronome::setSampleRate(int sampleRate) {
    mSampleRate = sampleRate > 0 ? sampleRate : 48000;
    buildClick(mAccent, mSampleRate, 1760.0, 0.75f);
    buildClick(mNormal, mSampleRate, 1175.0, 0.55f);
}

double Metronome::framesPerBeat(int sampleRate, double bpm) {
    return sampleRate * 60.0 / bpm;
}

int64_t Metronome::beatAt(int64_t frame, double framesPerBeat) {
    return static_cast<int64_t>(std::floor(static_cast<double>(frame) / framesPerBeat));
}

float Metronome::sampleAt(int64_t frame, double framesPerBeat, int beatsPerBar) const {
    if (frame < 0 || mNormal.empty()) return 0.0f;
    const int64_t beat = beatAt(frame, framesPerBeat);
    const int64_t beatStart = std::llround(static_cast<double>(beat) * framesPerBeat);
    const int64_t offset = frame - beatStart;
    const std::vector<float>& table = (beat % beatsPerBar == 0) ? mAccent : mNormal;
    if (offset < 0 || offset >= static_cast<int64_t>(table.size())) return 0.0f;
    return table[static_cast<size_t>(offset)];
}

}  // namespace riffley
