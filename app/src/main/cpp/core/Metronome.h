#pragma once

#include <cstdint>
#include <vector>

namespace riffley {

// Sample-accurate click generator and beat-grid maths. Frame 0 of the grid is
// a downbeat (beat 1 of a bar).
class Metronome {
public:
    void setSampleRate(int sampleRate);  // control thread, while no audio runs
    int sampleRate() const { return mSampleRate; }

    static double framesPerBeat(int sampleRate, double bpm);

    // Beat number (0-based, counting from the grid start) that contains `frame`.
    static int64_t beatAt(int64_t frame, double framesPerBeat);

    // Click sample for `frame` on a grid with the given tempo and bar length.
    // Beat 1 of each bar is accented.
    float sampleAt(int64_t frame, double framesPerBeat, int beatsPerBar) const;

private:
    int mSampleRate = 48000;
    std::vector<float> mAccent;
    std::vector<float> mNormal;
};

}  // namespace riffley
