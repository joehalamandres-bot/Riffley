#pragma once

#include <cstdint>

namespace riffley {

// Engine track slots. Each slot holds an audio take, a note track and a drum
// track, mixed and recorded by index. The app maps its tracks onto them
// (data/Parts.kt): 0 guitar, 1 headphone vocal (later), 4 drums, and for each
// of up to 4 hummed instrument tracks a notes slot (2, 5, 7, 9) plus a slot
// for the hum as the mic heard it (3, 6, 8, 10). 11 is spare.
constexpr int kMaxTracks = 12;

constexpr int kSongSampleRate = 48000;
constexpr double kMinBpm = 40.0;
constexpr double kMaxBpm = 240.0;
constexpr int kMaxRecordSeconds = 600;

enum class TransportState : int32_t {
    Idle = 0,       // silent
    ClickOnly = 1,  // metronome only, to find the tempo or practise
    CountIn = 2,    // clicking the count-in bars before recording
    Recording = 3,  // recording the armed track, other tracks play along
    Playing = 4,    // playing all tracks from the start of the song
};

}  // namespace riffley
