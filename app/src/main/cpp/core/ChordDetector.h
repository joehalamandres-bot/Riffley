#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace riffley {

// Chord qualities the detector can find. The numbers are shared with the app
// (data/ChordChart.kt ChordQuality), so only add to the end.
enum class ChordQuality : int {
    Major = 0,
    Minor = 1,
    Dominant7 = 2,
    Minor7 = 3,
};
constexpr int kDetectedQualities = 4;

// The chord heard on one beat of the guitar take.
struct BeatChord {
    int root = -1;  // pitch class 0 = C .. 11 = B; -1 = no chord (silence)
    ChordQuality quality = ChordQuality::Major;
    // Pitch class of the lowest strong note when it is a chord tone other
    // than the root (a slash chord such as C/E); -1 otherwise.
    int bass = -1;
    float confidence = 0.0f;  // 0..1, how clearly the beat matched the chord
};

struct ChordAnalysis {
    std::vector<BeatChord> beats;  // one per beat from song frame 0
    int keyRoot = 0;               // best-fitting key, pitch class
    bool minorKey = false;
};

struct ChordOptions {
    double bpm = 90.0;
    int beatsPerBar = 4;
    // Beats quieter than this (dB below the loudest beat) are "no chord".
    float silenceDb = 30.0f;
};

// Offline, after the take: finds a chord for every beat of a guitar (or
// piano) take. The take must start at song frame 0 = bar 1 beat 1, which is
// how the engine stores takes. Chords mostly change on bar lines, less often
// mid-bar and rarely on other beats, so the beats are tied together with a
// Viterbi search that charges for every change.
ChordAnalysis detectChords(const std::vector<float>& audio, int sampleRate, const ChordOptions& options);

// Per-beat 12-bin pitch-class profile (chroma), normalized; exposed for tests.
std::vector<std::array<float, 12>> beatChroma(const std::vector<float>& audio, int sampleRate,
                                              const ChordOptions& options);

}  // namespace riffley
