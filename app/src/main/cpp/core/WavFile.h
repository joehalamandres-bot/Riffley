#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace riffley {

// Writes mono 32-bit float WAV.
bool writeWavMono(const std::string& path, const std::vector<float>& samples, int sampleRate);

// Reads 16-bit PCM or 32-bit float WAV, mixes down to mono and resamples to
// targetRate (linear; fine for a take that was recorded on another device).
// A file cut short is still read as far as it goes (so a damaged take can be
// opened); `complete`, if given, says whether all the audio the header
// promises was there.
bool readWavMono(const std::string& path, int targetRate, std::vector<float>& out, bool* complete = nullptr);

// The take saved at oldPath, cut or padded with silence to startFrame, then
// `added`, in `joined` (continuing a take from a later bar). False, with
// `joined` untouched, if the old take can't be read completely: a damaged
// take is never silently replaced by silence.
bool joinTake(const std::string& oldPath, int targetRate, int64_t startFrame,
              const std::vector<float>& added, std::vector<float>& joined);

}  // namespace riffley
