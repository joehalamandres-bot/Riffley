#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace riffley {

// A sampled instrument: recorded notes ("zones") at a few pitches and up to
// two dynamics. A note is played from the zone with the nearest root, pitched
// by resampling. Zones are loaded on the control thread while the engine is
// stopped; the audio thread only reads them.
class SampledInstrument {
public:
    struct Zone {
        float root = 60.0f;       // MIDI pitch of the recording, with cents
        int layer = 0;            // 0 soft, 1 loud
        int sourceRate = 32000;
        std::vector<float> data;  // mono
    };

    void addZone(Zone zone);
    void clear() { mZones.clear(); }
    bool empty() const { return mZones.empty(); }
    // The zone for a pitch at a velocity (0..1), or nullptr if none loaded.
    const Zone* pick(int pitch, float velocity) const;

    // Sustained sounds (strings) loop back and forth in the middle of the
    // sample while a note is held longer than the recording.
    bool sustains = false;
    float releaseSeconds = 0.2f;

private:
    std::vector<Zone> mZones;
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
