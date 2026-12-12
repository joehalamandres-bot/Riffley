#pragma once

#include <vector>

namespace riffley {

// A note found in a hummed or sung take, before any key snap or quantize.
struct HumNote {
    double start;  // seconds from song frame 0
    double end;    // seconds
    float pitch;   // MIDI note number with cents, e.g. 60.3
};

struct HumAnalysis {
    // The mic take with the playback removed, at the input sample rate.
    std::vector<float> cleaned;
    std::vector<HumNote> notes;
    // Pitch per 10 ms frame as MIDI note numbers, 0 where no pitch.
    std::vector<float> pitchTrack;
    double frameSeconds = 0.01;
    // Diagnostics for the test build.
    float echoReductionDb = 0.0f;  // how much quieter the playback got
    float delayMs = 0.0f;          // leftover delay between playback and mic
    bool echoCancelled = false;
};

struct HumOptions {
    bool cancelEcho = true;
    // Frames quieter than this (dB below the loudest) count as silence.
    float silenceDb = 32.0f;
};

// Offline, after the take: removes the known playback (`reference`, what the
// phone played, aligned to the take) from the mic signal with an adaptive
// filter, tracks the pitch of what is left (YIN) and splits it into notes.
// `sampleRate` should be a multiple of 16 kHz (the song runs at 48 kHz).
// Moves notes the pitch tracker put in the wrong octave back into the line
// (see HumAnalyzer.cpp). analyzeHum already does this; exposed for tests.
void foldOctaves(std::vector<HumNote>& notes);
// How common each interval of 0..12 semitones is in a hummed line.
extern const float kIntervalOdds[13];

HumAnalysis analyzeHum(const std::vector<float>& mic, const std::vector<float>& reference,
                       int sampleRate, const HumOptions& options = {});

}  // namespace riffley
