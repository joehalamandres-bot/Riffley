#include "core/Track.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace riffley {

void Track::prepareRecording(int64_t capacityFrames, bool withReference) {
    // A recording cancelled during the count-in must leave the old reference
    // (what played while the old take was recorded) as it was.
    // (Asked again before the last one finished: the first stash is the real old one.)
    if (!mRefBeforeKept || mReplaced.load(std::memory_order_acquire)) {
        mRefBefore = std::move(mRef);
        mRefBefore.resize(static_cast<size_t>(mRefLength.load()));
        mRefBeforeKept = true;
    }
    mRef = std::vector<float>();
    mReplaced.store(false, std::memory_order_release);
    if (withReference) {
        mRef.assign(static_cast<size_t>(capacityFrames), 0.0f);
    } else {
        mRef.clear();
        mRef.shrink_to_fit();
    }
    mRefLength.store(0);
    Buffer& rec = mBuffers[1 - mActive.load()];
    // assign() writes every sample, so the pages are resident before the
    // audio thread touches them.
    rec.data.assign(static_cast<size_t>(capacityFrames), 0.0f);
    rec.length.store(0);
    rec.offset = 0;
}

void Track::compact() {
    if (mRefBeforeKept) {
        if (!mReplaced.load(std::memory_order_acquire)) {
            // Cancelled before it began: the old take stays, and so does its reference.
            mRef = std::move(mRefBefore);
            mRefLength.store(static_cast<int64_t>(mRef.size()));
        }
        mRefBefore = std::vector<float>();
        mRefBeforeKept = false;
    }
    const int active = mActive.load();
    Buffer& take = mBuffers[active];
    const int64_t len = take.length.load();
    if (take.offset > 0) {
        const int64_t keep = std::max<int64_t>(0, len - take.offset);
        if (keep > 0) {
            std::memmove(take.data.data(), take.data.data() + take.offset,
                         static_cast<size_t>(keep) * sizeof(float));
        }
        take.length.store(keep);
        take.offset = 0;
    }
    take.data.resize(static_cast<size_t>(take.length.load()));
    take.data.shrink_to_fit();
    mRef.resize(static_cast<size_t>(mRefLength.load()));
    mRef.shrink_to_fit();
    Buffer& spare = mBuffers[1 - active];
    spare.data.clear();
    spare.data.shrink_to_fit();
    spare.length.store(0);
    spare.offset = 0;
}

void Track::setTake(std::vector<float>&& samples) {
    Buffer& take = mBuffers[mActive.load()];
    take.data = std::move(samples);
    take.offset = 0;
    take.length.store(static_cast<int64_t>(take.data.size()));
    mPlayEnd.store(-1);
}

void Track::clear() {
    mRefBefore = std::vector<float>();
    mRefBeforeKept = false;
    mPlayEnd.store(-1);
    mRef.clear();
    mRef.shrink_to_fit();
    mRefLength.store(0);
    for (Buffer& b : mBuffers) {
        b.data.clear();
        b.data.shrink_to_fit();
        b.length.store(0);
        b.offset = 0;
    }
}

std::vector<float> Track::takeCopy() const {
    const Buffer& take = mBuffers[mActive.load()];
    const int64_t len = take.length.load();
    if (len <= take.offset) return {};
    return std::vector<float>(take.data.begin() + take.offset, take.data.begin() + len);
}

std::vector<float> Track::referenceCopy() const {
    const int64_t n = mRefLength.load();
    return std::vector<float>(mRef.begin(), mRef.begin() + n);
}

void Track::setReference(std::vector<float>&& samples) {
    mRefBefore = std::vector<float>();
    mRefBeforeKept = false;
    mRef = std::move(samples);
    mRefLength.store(static_cast<int64_t>(mRef.size()));
}

void Track::beginRecording(int64_t latencyFrames) {
    Buffer& rec = mBuffers[1 - mActive.load(std::memory_order_relaxed)];
    rec.length.store(0, std::memory_order_relaxed);
    rec.offset = std::max<int64_t>(0, latencyFrames);
    mRecording.store(true, std::memory_order_release);
}

bool Track::write(const float* input, int numFrames) {
    Buffer& rec = mBuffers[1 - mActive.load(std::memory_order_relaxed)];
    const int64_t len = rec.length.load(std::memory_order_relaxed);
    const int64_t capacity = static_cast<int64_t>(rec.data.size());
    const int64_t n = std::min<int64_t>(numFrames, capacity - len);
    if (n > 0) {
        std::memcpy(rec.data.data() + len, input, static_cast<size_t>(n) * sizeof(float));
        rec.length.store(len + n, std::memory_order_release);
    }
    return len + n < capacity;
}

void Track::limitRecording(int64_t takeFrames) {
    if (!mRecording.load(std::memory_order_relaxed) || takeFrames < 0) return;
    Buffer& rec = mBuffers[1 - mActive.load(std::memory_order_relaxed)];
    const int64_t limit = rec.offset + takeFrames;
    if (rec.length.load(std::memory_order_relaxed) > limit) rec.length.store(limit, std::memory_order_release);
    // The reference (what played meanwhile) is song time from frame 0 and is not shortened.
}

void Track::finishRecording() {
    if (!mRecording.load(std::memory_order_relaxed)) return;
    const Buffer& rec = mBuffers[1 - mActive.load(std::memory_order_relaxed)];
    if (rec.length.load(std::memory_order_relaxed) <= rec.offset) {
        // Stopped before a single usable frame arrived (the latency offset
        // swallowed it all): nothing was performed, so this counts as a
        // cancellation (Joey, 16 Dec). The old take, its cut and its
        // reference stay exactly as they were, and nothing reports a new take.
        cancelRecording();
        return;
    }
    mPlayEnd.store(-1, std::memory_order_relaxed);
    mActive.store(1 - mActive.load(std::memory_order_relaxed), std::memory_order_release);
    mReplaced.store(true, std::memory_order_release);
    mRecording.store(false, std::memory_order_release);
}

void Track::cancelRecording() {
    mRecording.store(false, std::memory_order_release);
}

int64_t Track::fullLengthFrames() const {
    const Buffer& take = mBuffers[mActive.load(std::memory_order_acquire)];
    return std::max<int64_t>(0, take.length.load(std::memory_order_acquire) - take.offset);
}

int64_t Track::lengthFrames() const {
    const int64_t full = fullLengthFrames();
    const int64_t end = mPlayEnd.load();
    return end >= 0 ? std::min(full, end) : full;
}

int64_t Track::recordedFrames() const {
    if (!isRecording()) return 0;
    const Buffer& rec = mBuffers[1 - mActive.load(std::memory_order_acquire)];
    return std::max<int64_t>(0, rec.length.load(std::memory_order_acquire) - rec.offset);
}

int Track::peaks(float* out, int buckets, int64_t framesPerBucket, bool live) const {
    if (buckets <= 0 || framesPerBucket <= 0) return 0;
    const int active = mActive.load(std::memory_order_acquire);
    const Buffer& b = mBuffers[live ? 1 - active : active];
    const int64_t len = b.length.load(std::memory_order_acquire);
    const float* data = b.data.data();
    int filled = 0;
    for (int k = 0; k < buckets; ++k) {
        const int64_t start = b.offset + k * framesPerBucket;
        const int64_t end = std::min<int64_t>(start + framesPerBucket, len);
        float peak = 0.0f;
        for (int64_t i = start; i < end; ++i) peak = std::max(peak, std::fabs(data[i]));
        out[k] = peak;
        if (start < len) filled = k + 1;
    }
    return filled;
}

}  // namespace riffley
