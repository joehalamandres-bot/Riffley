#pragma once

#include <atomic>
#include <cstdint>
#include <vector>

namespace riffley {

// One mono audio track of the song.
//
// Threading: the audio thread reads the take (sampleAt) and writes the record
// buffer (beginRecording / write / finishRecording). Everything that allocates
// or frees memory (prepareRecording, compact, setTake, clear) runs on the
// control thread only while the engine is Idle, so the two never overlap.
//
// A new recording goes into a second buffer and only replaces the take when it
// finishes, so cancelling during the count-in keeps the old take.
class Track {
public:
    // --- control thread, engine idle ---
    // withReference: also keep a copy of what the engine played while
    // recording, so the playback can later be removed from the mic signal.
    void prepareRecording(int64_t capacityFrames, bool withReference = false);
    // Trims the latency offset off the take and frees the spare buffer.
    void compact();
    void setTake(std::vector<float>&& samples);
    void clear();
    // Copy of the take (latency offset already removed).
    std::vector<float> takeCopy() const;
    // What was played while the last take was recorded. Index 0 is song
    // frame 0, the same as the take after compact(). Empty if not captured.
    std::vector<float> referenceCopy() const;
    void setReference(std::vector<float>&& samples);

    // --- audio thread ---
    // latencyFrames: how late the input is compared with what we played, so
    // that many frames are skipped at the start of the take.
    void beginRecording(int64_t latencyFrames);
    // Returns false when the record buffer is full.
    bool write(const float* input, int numFrames);
    void writeReference(float sample) {
        const int64_t n = mRefLength.load(std::memory_order_relaxed);
        if (n < static_cast<int64_t>(mRef.size())) {
            mRef[static_cast<size_t>(n)] = sample;
            mRefLength.store(n + 1, std::memory_order_release);
        }
    }
    // Record N bars: keeps the take to exactly `takeFrames` frames (the run-on past the stop frame, which
    // exists only so a block boundary can never make the take short, is dropped). Call before finishRecording.
    void limitRecording(int64_t takeFrames);
    void finishRecording();
    void cancelRecording();
    float sampleAt(int64_t songFrame) const {
        const Buffer& b = mBuffers[mActive.load(std::memory_order_acquire)];
        const int64_t i = songFrame + b.offset;
        if (songFrame < 0 || i >= b.length.load(std::memory_order_relaxed)) return 0.0f;
        const int64_t end = mPlayEnd.load(std::memory_order_relaxed);
        if (end >= 0) {
            if (songFrame >= end) return 0.0f;
            // Short fade into the cut so it doesn't click.
            const int64_t left = end - songFrame;
            if (left < kCutFadeFrames) return b.data[static_cast<size_t>(i)] * static_cast<float>(left) / kCutFadeFrames;
        }
        return b.data[static_cast<size_t>(i)];
    }

    // --- any thread ---
    // Length of the take as it plays, in frames (after any trim).
    int64_t lengthFrames() const;
    // Length of the whole recorded take, ignoring the trim.
    int64_t fullLengthFrames() const;
    // Non-destructive trim: the take plays only up to `frames` (song frames).
    // -1 plays it all. Safe on any thread.
    void setPlayEnd(int64_t frames) { mPlayEnd.store(frames); }
    int64_t playEnd() const { return mPlayEnd.load(); }
    // Frames captured so far by the recording in progress.
    int64_t recordedFrames() const;
    bool isRecording() const { return mRecording.load(std::memory_order_acquire); }
    // True once a recording prepared with prepareRecording() has really replaced
    // the take (it reached the end of the count-in, captured at least one usable
    // frame after the latency offset, and was then stopped). False for a
    // recording cancelled during the count-in or stopped before any usable audio
    // arrived; both leave the old take.
    // Reads the engine's own state, so it needs no polling to be right.
    bool replacedByRecording() const { return mReplaced.load(std::memory_order_acquire); }

    // Peak per bucket over the take, or over the recording in progress if
    // `live`. Fills up to `buckets` values and returns how many cover audio.
    int peaks(float* out, int buckets, int64_t framesPerBucket, bool live) const;

    std::atomic<float> gain{1.0f};
    std::atomic<bool> muted{false};

private:
    struct Buffer {
        std::vector<float> data;
        std::atomic<int64_t> length{0};
        int64_t offset = 0;
    };
    Buffer mBuffers[2];
    static constexpr int64_t kCutFadeFrames = 960;  // 20 ms at 48 kHz
    std::atomic<int> mActive{0};     // index of the take buffer
    std::atomic<int64_t> mPlayEnd{-1};
    std::vector<float> mRef;
    std::atomic<int64_t> mRefLength{0};
    // The reference of the take before prepareRecording() replaced it, kept until
    // the recording finishes (dropped) or is cancelled (put back by compact()).
    std::vector<float> mRefBefore;
    bool mRefBeforeKept = false;
    std::atomic<bool> mReplaced{false};
    std::atomic<bool> mRecording{false};
};

}  // namespace riffley
