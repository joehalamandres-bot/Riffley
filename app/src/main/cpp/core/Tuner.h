#pragma once

#include <vector>

namespace riffley {

// Pitch of a short stretch of sound for the tuner (YIN, at 16 kHz after a
// simple decimation). Returns Hz, or 0 when there is no clear pitch.
// Covers about 60 Hz (below a guitar's low E, or drop tunings) to 1.2 kHz.
float detectTunerPitch(const std::vector<float>& samples, int sampleRate);

}  // namespace riffley
