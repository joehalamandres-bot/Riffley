#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <vector>

namespace riffley {

// A sampled instrument: recorded notes ("zones") at a few pitches and up to
// two dynamics. A note is played from the zone with the nearest root, pitched
// by resampling. Zones are added on the control thread, also while playing
// (a sound picked mid-song): each goes into a fixed slot before the count
// that makes it visible to the audio thread, which only reads them.
class SampledInstrument {
public:
    struct Zone {
        float root = 60.0f;       // MIDI pitch of the recording, with cents
        int layer = 0;            // 0 soft, 1 loud
        int sourceRate = 32000;
        std::vector<float> data;  // mono
    };

    static constexpr int kMaxZones = 64;
    void addZone(Zone zone);
    bool empty() const { return mCount.load(std::memory_order_acquire) == 0; }
    // The zone for a pitch at a velocity (0..1), or nullptr if none loaded.
    const Zone* pick(int pitch, float velocity) const;

    // Sustained sounds (strings) loop back and forth in the middle of the
    // sample while a note is held longer than the recording.
    bool sustains = false;
    float releaseSeconds = 0.2f;

private:
    std::array<Zone, kMaxZones> mZones{};
    std::atomic<int> mCount{0};
};

// One playing note of a sampled instrument.
struct SamplerVoice {
    const SampledInstrument::Zone* zone = nullptr;
    double pos = 0.0;
    double step = 1.0;  // source frames per output frame
    int direction = 1;  // for the sustain loop
    int64_t end = 0;    // song frame where the key is let go
    float amp = 0.0f;
    float env = 0.0f;
    bool active = false;
};

}  // namespace riffley
