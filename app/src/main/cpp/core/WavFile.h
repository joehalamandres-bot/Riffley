#pragma once

#include <string>
#include <vector>

namespace riffley {

// Writes mono 32-bit float WAV.
bool writeWavMono(const std::string& path, const std::vector<float>& samples, int sampleRate);

// Reads 16-bit PCM or 32-bit float WAV, mixes down to mono and resamples to
// targetRate (linear; fine for a take that was recorded on another device).
bool readWavMono(const std::string& path, int targetRate, std::vector<float>& out);

}  // namespace riffley
