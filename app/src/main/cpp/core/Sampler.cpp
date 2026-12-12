#include "core/Sampler.h"

#include <cmath>
#include <limits>

namespace riffley {

void SampledInstrument::addZone(Zone zone) {
    if (zone.data.empty() || zone.sourceRate <= 0) return;
    mZones.push_back(std::move(zone));
}

const SampledInstrument::Zone* SampledInstrument::pick(int pitch, float velocity) const {
    bool hasLoud = false;
    for (const Zone& z : mZones) hasLoud |= z.layer > 0;
    const int layer = hasLoud && velocity >= 0.75f ? 1 : 0;
    const Zone* best = nullptr;
    float bestDistance = std::numeric_limits<float>::max();
    for (const Zone& z : mZones) {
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
