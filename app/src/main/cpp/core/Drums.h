#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <vector>

namespace riffley {

// The drum sounds Riffley knows, in the order the groove library and the app
// use (tools/drums/build_grooves.py, data/Grooves.kt).
enum DrumPiece : int {
    kKick = 0, kSnare, kSidestick, kHihatClosed, kHihatOpen, kHihatPedal,
    kTomHigh, kTomMid, kTomLow, kCrash, kRide, kRideBell,
    kDrumPieceCount
};

struct DrumHit {
    int64_t frame;   // song frame
    int piece;       // DrumPiece
    float velocity;  // 0..1
};

// Samples of one acoustic kit: a few velocity layers (soft to hard) per piece.
// Loaded on the control thread while the engine is stopped.
class DrumKit {
public:
    void setLayer(int piece, int layer, std::vector<float> samples);
    bool has(int piece) const;
    // The sample for a hit, and the gain to play it at.
    const std::vector<float>* pick(int piece, float velocity, float& gain) const;

private:
    std::array<std::vector<std::vector<float>>, kDrumPieceCount> mLayers;
};

// A drum part: hits at song frames, played through a kit with a small pool
// of voices. Also plays live pad taps (trigger), even while stopped.
//
// Threading: setHits()/clear() on the control thread while the engine is
// stopped; trigger() on any thread; reset()/render() on the audio thread.
class DrumTrack {
public:
    void setHits(std::vector<DrumHit> hits, const DrumKit* kit);
    void clear();
    bool empty() const { return mHits.empty(); }
    int64_t lengthFrames() const { return mHits.empty() ? 0 : mHits.back().frame + 1; }

    // Play a piece now (pad tap). Lock-free; one tap per audio block.
    void trigger(int piece, float velocity);

    // --- audio thread ---
    void reset();  // the transport starts from the top
    // One output sample. songFrame < 0 (or not playing) plays only pad taps.
    float render(int64_t songFrame, bool playing);

    std::atomic<bool> muted{false};
    std::atomic<float> gain{1.0f};
    const DrumKit* kit() const { return mKit; }
    void setKit(const DrumKit* kit) { mKit = kit; }

private:
    struct Voice {
        const std::vector<float>* sample = nullptr;
        size_t pos = 0;
        float gain = 0.0f;
        float choke = 1.0f;  // fades to 0 when an open hi-hat is closed
        bool choking = false;
        int piece = -1;
        uint32_t age = 0;
    };
    void start(int piece, float velocity);

    std::vector<DrumHit> mHits;  // sorted by frame
    const DrumKit* mKit = nullptr;
    size_t mIndex = 0;
    std::array<Voice, 24> mVoices{};
    uint32_t mAge = 0;
    std::atomic<uint32_t> mLiveTap{0};  // (piece + 1) << 8 | velocity * 127
};

}  // namespace riffley
