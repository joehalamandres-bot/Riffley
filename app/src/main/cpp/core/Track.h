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
    void prepareRecording(int64_t capacityFrames);
    // Trims the latency offset off the take and frees the spare buffer.
    void compact();
    void setTake(std::vector<float>&& samples);
    void clear();
    // Copy of the take (latency offset already removed).
    std::vector<float> takeCopy() const;

    // --- audio thread ---
    // latencyFrames: how late the input is compared with what we played, so
    // that many frames are skipped at the start of the take.
    void beginRecording(int64_t latencyFrames);
    // Returns false when the record buffer is full.
    bool write(const float* input, int numFrames);
    void finishRecording();
    void cancelRecording();
    float sampleAt(int64_t songFrame) const {
        const Buffer& b = mBuffers[mActive.load(std::memory_order_acquire)];
        const int64_t i = songFrame + b.offset;
        if (songFrame < 0 || i >= b.length.load(std::memory_order_relaxed)) return 0.0f;
        return b.data[static_cast<size_t>(i)];
    }

    // --- any thread ---
    // Usable length of the take in frames.
    int64_t lengthFrames() const;
    // Frames captured so far by the recording in progress.
    int64_t recordedFrames() const;
    bool isRecording() const { return mRecording.load(std::memory_order_acquire); }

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
    std::atomic<int> mActive{0};     // index of the take buffer
    std::atomic<bool> mRecording{false};
};

}  // namespace riffley
