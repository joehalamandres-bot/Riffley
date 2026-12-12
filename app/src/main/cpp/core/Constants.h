#pragma once

#include <cstdint>

namespace riffley {

// The song is built from up to 6 tracks (see the spec): 2 audio tracks
// (guitar, headphone vocal) and 4 instrument tracks. Step 1 uses track 0 only,
// but the engine already mixes and records any of them by index.
constexpr int kMaxTracks = 6;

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
