#include "core/Sampler.h"

#include <cmath>
#include <limits>

namespace riffley {

void SampledInstrument::addZone(Zone zone) {
    if (zone.data.empty() || zone.sourceRate <= 0) return;
    const int n = mCount.load(std::memory_order_relaxed);
    if (n >= kMaxZones) return;
    mZones[static_cast<size_t>(n)] = std::move(zone);
    mCount.store(n + 1, std::memory_order_release);
}

const SampledInstrument::Zone* SampledInstrument::pick(int pitch, float velocity) const {
    const int count = mCount.load(std::memory_order_acquire);
    bool hasLoud = false;
    for (int i = 0; i < count; ++i) hasLoud |= mZones[static_cast<size_t>(i)].layer > 0;
    const int layer = hasLoud && velocity >= 0.75f ? 1 : 0;
    const Zone* best = nullptr;
    float bestDistance = std::numeric_limits<float>::max();
    for (int i = 0; i < count; ++i) {
        const Zone& z = mZones[static_cast<size_t>(i)];
        // Prefer the right layer; fall back to any layer.
        const float d = std::fabs(z.root - static_cast<float>(pitch)) + (z.layer == layer ? 0.0f : 1000.0f);
        if (d < bestDistance) {
            bestDistance = d;
            best = &z;
        }
    }
    return best;
}

}  // namespace riffley
