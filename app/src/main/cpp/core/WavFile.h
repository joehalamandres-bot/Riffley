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
//
// keepUntil: the end of the take as it was shown and played (its cut, or its
// whole length); 0 = no such promise. Audio before it is never dropped: if the
// bar line startFrame falls short of it (by a rounding or the run-on past the
// bar, never by a changed grid), the old audio from startFrame to keepUntil is
// kept and the new bars are laid over it. A startFrame more than
// kMaxJoinOverlapFrames short of keepUntil is refused (false, `joined`
// untouched) instead of cutting performance away. A startFrame later than
// keepUntil leaves silence from keepUntil to startFrame: audio the player cut
// away (it stays in the file) never comes back into the take.
constexpr int64_t kMaxJoinOverlapFrames = 12000;  // 0.25 s at 48 kHz: well past 1% of a bar at 40 BPM in 4/4
bool joinTake(const std::string& oldPath, int targetRate, int64_t startFrame,
              const std::vector<float>& added, std::vector<float>& joined, int64_t keepUntil = 0);

// joinTake's rule on samples already in memory: [take] (the old take; empty = none) cut or padded to startFrame,
// then `added`.
bool joinSamples(std::vector<float> take, int64_t startFrame, const std::vector<float>& added,
                 std::vector<float>& joined, int64_t keepUntil = 0);

// joinTake between files, touching no engine: the take at oldPath ("" = there is none, so the new bars follow
// silence) joined with the bars saved at addedPath (read completely), written to outPath only once the joined take
// is complete (writeWavMono replaces the file in one step). The same inputs always give the same file: a retry
// joins from the take before and the saved bars, never from a take already joined.
//
// What failed is told apart, because it decides what can be tried next: a take or bars that can't be read
// completely (or an empty addition) will fail again however often it is tried; a start far short of the take is a
// grid that no longer matches it; only WriteFailed is about the output (full storage), and may work later.
enum class JoinResult : int { Ok = 0, OldUnusable = 1, AddedUnusable = 2, Refused = 3, WriteFailed = 4 };
JoinResult joinFiles(const std::string& oldPath, const std::string& addedPath, int targetRate, int64_t startFrame,
                     int64_t keepUntil, const std::string& outPath);

}  // namespace riffley
