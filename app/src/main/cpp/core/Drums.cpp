#include "core/Drums.h"

#include <algorithm>
#include <cmath>

namespace riffley {

void DrumKit::setLayer(int piece, int layer, std::vector<float> samples) {
    if (piece < 0 || piece >= kDrumPieceCount || layer < 0 || layer > 7) return;
    auto& layers = mLayers[static_cast<size_t>(piece)];
    if (static_cast<int>(layers.size()) <= layer) layers.resize(static_cast<size_t>(layer) + 1);
    layers[static_cast<size_t>(layer)] = std::move(samples);
}

bool DrumKit::has(int piece) const {
    if (piece < 0 || piece >= kDrumPieceCount) return false;
    for (const auto& l : mLayers[static_cast<size_t>(piece)]) if (!l.empty()) return true;
    return false;
}

const std::vector<float>* DrumKit::pick(int piece, float velocity, float& gain) const {
    if (piece < 0 || piece >= kDrumPieceCount) return nullptr;
    const auto& layers = mLayers[static_cast<size_t>(piece)];
    const int count = static_cast<int>(layers.size());
    if (count == 0) return nullptr;
    const float v = std::clamp(velocity, 0.0f, 1.0f);
    // Layers split the velocity range evenly; within a layer the level
    // follows the velocity, down to half at the bottom of the layer.
    const int layer = std::min(count - 1, static_cast<int>(v * count));
    const float top = static_cast<float>(layer + 1) / count;
    const float bottom = static_cast<float>(layer) / count;
    gain = 0.5f + 0.5f * (v - bottom) / (top - bottom);
    const std::vector<float>* s = &layers[static_cast<size_t>(layer)];
    // A missing layer falls back to the nearest one there is.
    for (int d = 1; s->empty() && d < count; ++d) {
        if (layer - d >= 0 && !layers[static_cast<size_t>(layer - d)].empty()) s = &layers[static_cast<size_t>(layer - d)];
        else if (layer + d < count && !layers[static_cast<size_t>(layer + d)].empty()) s = &layers[static_cast<size_t>(layer + d)];
    }
    return s->empty() ? nullptr : s;
}

void DrumTrack::setHits(std::vector<DrumHit> hits, const DrumKit* kit) {
    std::sort(hits.begin(), hits.end(), [](const DrumHit& a, const DrumHit& b) { return a.frame < b.frame; });
    mHits = std::move(hits);
    mKit = kit;
    reset();
}

void DrumTrack::clear() {
    mHits.clear();
    mHits.shrink_to_fit();
    reset();
}

void DrumTrack::trigger(int piece, float velocity) {
    if (piece < 0 || piece >= kDrumPieceCount) return;
    const uint32_t v = static_cast<uint32_t>(std::clamp(velocity, 0.0f, 1.0f) * 127.0f);
    mLiveTap.store(static_cast<uint32_t>(piece + 1) << 8 | v, std::memory_order_release);
}

void DrumTrack::reset() {
    mIndex = 0;
    for (Voice& v : mVoices) v = Voice{};
}

void DrumTrack::start(int piece, float velocity) {
    if (mKit == nullptr) return;
    float level = 1.0f;
    const std::vector<float>* sample = mKit->pick(piece, velocity, level);
    if (sample == nullptr) return;
    // Closing the hi-hat (closed hit or pedal) chokes a ringing open hi-hat.
    if (piece == kHihatClosed || piece == kHihatPedal) {
        for (Voice& v : mVoices) if (v.sample && v.piece == kHihatOpen) v.choking = true;
    }
    // Take a free voice, or the oldest one.
    Voice* target = &mVoices[0];
    for (Voice& v : mVoices) {
        if (v.sample == nullptr) { target = &v; break; }
        if (v.age < target->age) target = &v;
    }
    *target = Voice{sample, 0, level, 1.0f, false, piece, ++mAge};
}

float DrumTrack::render(int64_t songFrame, bool playing) {
    const uint32_t tap = mLiveTap.exchange(0, std::memory_order_acq_rel);
    if (tap != 0) start(static_cast<int>(tap >> 8) - 1, (tap & 0xff) / 127.0f);
    if (playing && songFrame >= 0) {
        while (mIndex < mHits.size() && mHits[mIndex].frame <= songFrame) {
            // Hits more than a few ms behind (after a jump) are skipped, not stacked.
            if (songFrame - mHits[mIndex].frame < 256) start(mHits[mIndex].piece, mHits[mIndex].velocity);
            ++mIndex;
        }
    }
    float out = 0.0f;
    for (Voice& v : mVoices) {
        if (v.sample == nullptr) continue;
        if (v.pos >= v.sample->size() || v.choke < 1e-4f) { v.sample = nullptr; continue; }
        if (v.choking) v.choke *= 0.9985f;  // ~15 ms
        out += (*v.sample)[v.pos++] * v.gain * v.choke;
    }
    return out * gain.load(std::memory_order_relaxed);
}

}  // namespace riffley
