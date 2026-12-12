#include "core/Tuner.h"

#include <algorithm>
#include <cmath>

namespace riffley {

float detectTunerPitch(const std::vector<float>& samples, int sampleRate) {
    constexpr int kRate = 16000;
    const int factor = std::max(1, sampleRate / kRate);
    // Box-filter decimation: good enough below 1.2 kHz for a tuner.
    std::vector<float> x(samples.size() / static_cast<size_t>(factor));
    for (size_t i = 0; i < x.size(); ++i) {
        float s = 0.0f;
        for (int k = 0; k < factor; ++k) s += samples[i * factor + static_cast<size_t>(k)];
        x[i] = s / factor;
    }
    const int rate = sampleRate / factor;
    const int minTau = rate / 1200;
    const int maxTau = rate / 60;
    const int window = static_cast<int>(x.size()) - maxTau - 2;
    if (window < 256 || minTau < 2) return 0.0f;

    double energy = 0.0;
    for (int i = 0; i < window; ++i) energy += static_cast<double>(x[i]) * x[i];
    if (energy / window < 1e-7) return 0.0f;  // silence

    std::vector<float> d(static_cast<size_t>(maxTau) + 2, 0.0f);
    for (int tau = 1; tau <= maxTau + 1; ++tau) {
        double sum = 0.0;
        for (int i = 0; i < window; ++i) {
            const double diff = x[static_cast<size_t>(i)] - x[static_cast<size_t>(i + tau)];
            sum += diff * diff;
        }
        d[static_cast<size_t>(tau)] = static_cast<float>(sum);
    }
    // Cumulative mean normalised difference.
    double running = 0.0;
    d[0] = 1.0f;
    for (int tau = 1; tau <= maxTau + 1; ++tau) {
        running += d[static_cast<size_t>(tau)];
        d[static_cast<size_t>(tau)] = running > 0 ? static_cast<float>(d[static_cast<size_t>(tau)] * tau / running) : 1.0f;
    }
    int tau = -1;
    for (int t = minTau; t <= maxTau; ++t) {
        if (d[static_cast<size_t>(t)] < 0.12f) {
            while (t + 1 <= maxTau && d[static_cast<size_t>(t + 1)] < d[static_cast<size_t>(t)]) ++t;
            tau = t;
            break;
        }
    }
    if (tau < 0) return 0.0f;
    const double a = d[static_cast<size_t>(tau - 1)], b = d[static_cast<size_t>(tau)], c = d[static_cast<size_t>(tau + 1)];
    const double denom = a - 2 * b + c;
    const double t = tau + (std::fabs(denom) > 1e-12 ? 0.5 * (a - c) / denom : 0.0);
    return static_cast<float>(rate / t);
}

}  // namespace riffley
