// Runs the chord detector on one WAV and prints a chord per beat, for the
// benchmark scripts in tools/chords (GuitarSet, and takes exported from the
// phone).
//   chord_bench take.wav bpm beatsPerBar [startSeconds] [drone pitch classes...]
// Output: one line per beat "root quality bass" (root -1 = no chord), then
// "key root minor".
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "core/ChordDetector.h"
#include "core/WavFile.h"

int main(int argc, char** argv) {
    if (argc < 4) {
        std::fprintf(stderr, "usage: chord_bench take.wav bpm beatsPerBar [startSeconds] [drones...]\n");
        return 2;
    }
    constexpr int kRate = 48000;
    std::vector<float> audio;
    if (!riffley::readWavMono(argv[1], kRate, audio)) {
        std::fprintf(stderr, "can't read %s\n", argv[1]);
        return 1;
    }
    const double start = argc > 4 ? std::atof(argv[4]) : 0.0;
    const size_t skip = static_cast<size_t>(start * kRate);
    if (skip > 0) audio.erase(audio.begin(), audio.begin() + static_cast<long>(std::min(skip, audio.size())));
    riffley::ChordOptions o;
    o.bpm = std::atof(argv[2]);
    o.beatsPerBar = std::atoi(argv[3]);
    for (int i = 5; i < argc; ++i) o.drones.push_back(std::atoi(argv[i]));
    const riffley::ChordAnalysis a = riffley::detectChords(audio, kRate, o);
    for (const auto& b : a.beats) std::printf("%d %d %d\n", b.root, static_cast<int>(b.quality), b.bass);
    std::printf("key %d %d\n", a.keyRoot, a.minorKey ? 1 : 0);
    return 0;
}
