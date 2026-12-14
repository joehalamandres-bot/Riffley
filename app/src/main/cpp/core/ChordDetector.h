#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace riffley {

// Chord qualities by number. The numbers are shared with the app
// (data/ChordChart.kt ChordQuality), so only add to the end. The detector
// finds the first four by itself; the rest only once the player has taught
// it (see ChordProfile).
enum class ChordQuality : int {
    Major = 0,
    Minor = 1,
    Dominant7 = 2,
    Minor7 = 3,
    Major7 = 4,
    Sus2 = 5,
    Sus4 = 6,
    Diminished = 7,
    Power = 8,
};
constexpr int kQualityCount = 9;

// The chord heard on one beat of the guitar take.
struct BeatChord {
    int root = -1;  // pitch class 0 = C .. 11 = B; -1 = no chord (silence)
    ChordQuality quality = ChordQuality::Major;
    // Pitch class of the lowest strong note when it is a chord tone other
    // than the root (a slash chord such as C/E); -1 otherwise.
    int bass = -1;
    float confidence = 0.0f;  // 0..1, how clearly the beat matched the chord
};

// What the detector has learned from one player's corrected charts: how each
// chord sounds on their guitar through their phone (the average chroma of
// the beats they labelled with it) and how often they play it. Built on the
// phone from their own takes only; nothing leaves the device.
struct ChordProfile {
    static constexpr int kChords = 12 * kQualityCount;  // index root * kQualityCount + quality
    std::array<std::array<float, 12>, kChords> sum{};
    std::array<float, kChords> beats{};
    float totalBeats = 0.0f;

    // Adds one labelled beat (chroma as beatChroma gives it).
    // weight: 1 for a take in the same tuning, less for others.
    void add(const std::array<float, 12>& chroma, int root, ChordQuality quality, float weight = 1.0f);
    bool empty() const { return totalBeats <= 0.0f; }
};

struct ChordAnalysis {
    std::vector<BeatChord> beats;  // one per beat from song frame 0
    std::vector<std::array<float, 12>> chroma;  // per beat, for learning later
    int keyRoot = 0;               // best-fitting key, pitch class
    bool minorKey = false;
};

struct ChordOptions {
    double bpm = 90.0;
    int beatsPerBar = 4;
    // Beats quieter than this (dB below the loudest beat) are "no chord".
    float silenceDb = 30.0f;
    // What this player has taught it, or null for the factory detector.
    const ChordProfile* profile = nullptr;
    // Pitch classes of open strings that drone in this tuning (DADGAD, open
    // G...): they ring under every chord, so the templates expect them.
    // Empty for standard-style tunings.
    std::vector<int> drones;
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
