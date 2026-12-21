#include "core/WavFile.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>

namespace riffley {

namespace {
struct FileCloser {
    void operator()(FILE* f) const { if (f) std::fclose(f); }
};
using File = std::unique_ptr<FILE, FileCloser>;

void put32(uint8_t* p, uint32_t v) {
    p[0] = v & 0xff; p[1] = (v >> 8) & 0xff; p[2] = (v >> 16) & 0xff; p[3] = (v >> 24) & 0xff;
}
void put16(uint8_t* p, uint16_t v) { p[0] = v & 0xff; p[1] = (v >> 8) & 0xff; }
uint32_t get32(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | (uint32_t(p[3]) << 24); }
uint16_t get16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
}  // namespace

bool writeWavMono(const std::string& path, const std::vector<float>& samples, int sampleRate) {
    const std::string tmp = path + ".tmp";
    File f(std::fopen(tmp.c_str(), "wb"));
    if (!f) return false;
    const uint32_t dataBytes = static_cast<uint32_t>(samples.size() * sizeof(float));
    uint8_t h[44];
    std::memcpy(h, "RIFF", 4);
    put32(h + 4, 36 + dataBytes);
    std::memcpy(h + 8, "WAVEfmt ", 8);
    put32(h + 16, 16);
    put16(h + 20, 3);  // IEEE float
    put16(h + 22, 1);  // mono
    put32(h + 24, static_cast<uint32_t>(sampleRate));
    put32(h + 28, static_cast<uint32_t>(sampleRate) * 4);
    put16(h + 32, 4);
    put16(h + 34, 32);
    std::memcpy(h + 36, "data", 4);
    put32(h + 40, dataBytes);
    bool ok = std::fwrite(h, 1, sizeof(h), f.get()) == sizeof(h);
    if (ok && !samples.empty()) {
        ok = std::fwrite(samples.data(), sizeof(float), samples.size(), f.get()) == samples.size();
    }
    ok = ok && std::fflush(f.get()) == 0;
    f.reset();
    if (!ok) { std::remove(tmp.c_str()); return false; }
    // Replace the old file only once the new one is complete.
    return std::rename(tmp.c_str(), path.c_str()) == 0;
}

bool readWavMono(const std::string& path, int targetRate, std::vector<float>& out, bool* complete) {
    if (complete) *complete = false;
    File f(std::fopen(path.c_str(), "rb"));
    if (!f) return false;
    uint8_t riff[12];
    if (std::fread(riff, 1, 12, f.get()) != 12 || std::memcmp(riff, "RIFF", 4) != 0 ||
        std::memcmp(riff + 8, "WAVE", 4) != 0) {
        return false;
    }
    int format = 0, channels = 0, rate = 0, bits = 0;
    std::vector<uint8_t> data;
    bool sawData = false, dataComplete = false;
    uint8_t ch[8];
    while (std::fread(ch, 1, 8, f.get()) == 8) {
        const uint32_t size = get32(ch + 4);
        if (std::memcmp(ch, "fmt ", 4) == 0) {
            uint8_t fmt[40] = {};
            const uint32_t n = size < sizeof(fmt) ? size : sizeof(fmt);
            if (std::fread(fmt, 1, n, f.get()) != n) return false;
            if (size > n) std::fseek(f.get(), static_cast<long>(size - n), SEEK_CUR);
            format = get16(fmt);
            channels = get16(fmt + 2);
            rate = static_cast<int>(get32(fmt + 4));
            bits = get16(fmt + 14);
            if (format == 0xFFFE && size >= 26) format = get16(fmt + 24);  // extensible
        } else if (std::memcmp(ch, "data", 4) == 0) {
            // Never trust the size in the header further than the file goes.
            const long here = std::ftell(f.get());
            std::fseek(f.get(), 0, SEEK_END);
            const long end = std::ftell(f.get());
            std::fseek(f.get(), here, SEEK_SET);
            const size_t have = here >= 0 && end >= here ? std::min<size_t>(size, static_cast<size_t>(end - here)) : 0;
            data.resize(have);
            data.resize(std::fread(data.data(), 1, have, f.get()));
            dataComplete = data.size() == size;
            sawData = true;
            break;
        } else {
            std::fseek(f.get(), static_cast<long>(size + (size & 1)), SEEK_CUR);
        }
    }
    if (channels <= 0 || rate <= 0) return false;
    const bool isFloat = format == 3 && bits == 32;
    const bool isPcm16 = format == 1 && bits == 16;
    if (!isFloat && !isPcm16) return false;

    const size_t bytesPerFrame = static_cast<size_t>(channels) * (bits / 8);
    const size_t frames = data.size() / bytesPerFrame;
    // All of it only if the header's promise was kept, down to the last whole frame.
    if (complete) *complete = sawData && dataComplete && data.size() % bytesPerFrame == 0;
    std::vector<float> mono(frames);
    for (size_t i = 0; i < frames; ++i) {
        float sum = 0.0f;
        for (int c = 0; c < channels; ++c) {
            const uint8_t* p = data.data() + i * bytesPerFrame + c * (bits / 8);
            if (isFloat) {
                float v;
                std::memcpy(&v, p, 4);
                sum += v;
            } else {
                sum += static_cast<int16_t>(get16(p)) / 32768.0f;
            }
        }
        mono[i] = sum / channels;
    }

    if (targetRate <= 0 || targetRate == rate || frames < 2) {
        out = std::move(mono);
        return true;
    }
    const double step = static_cast<double>(rate) / targetRate;
    const size_t outFrames = static_cast<size_t>((frames - 1) / step) + 1;
    out.resize(outFrames);
    for (size_t i = 0; i < outFrames; ++i) {
        const double pos = i * step;
        const size_t j = static_cast<size_t>(pos);
        const double frac = pos - j;
        const float a = mono[j];
        const float b = j + 1 < frames ? mono[j + 1] : a;
        out[i] = static_cast<float>(a + (b - a) * frac);
    }
    return true;
}

bool joinTake(const std::string& oldPath, int targetRate, int64_t startFrame,
              const std::vector<float>& added, std::vector<float>& joined, int64_t keepUntil) {
    if (startFrame < 0) return false;
    std::vector<float> take;
    bool complete = false;
    if (!readWavMono(oldPath, targetRate, take, &complete) || !complete) return false;
    return joinSamples(std::move(take), startFrame, added, joined, keepUntil);
}

JoinResult joinFiles(const std::string& oldPath, const std::string& addedPath, int targetRate, int64_t startFrame,
                     int64_t keepUntil, const std::string& outPath) {
    if (startFrame < 0) return JoinResult::Refused;
    if (outPath.empty()) return JoinResult::WriteFailed;
    std::vector<float> added;
    bool complete = false;
    // The addition is read completely too: half of it joined on would pass for the whole performance.
    if (!readWavMono(addedPath, targetRate, added, &complete) || !complete || added.empty()) return JoinResult::AddedUnusable;
    std::vector<float> take;
    if (!oldPath.empty()) {
        complete = false;
        if (!readWavMono(oldPath, targetRate, take, &complete) || !complete) return JoinResult::OldUnusable;
    }
    std::vector<float> joined;
    if (!joinSamples(std::move(take), startFrame, added, joined, keepUntil)) return JoinResult::Refused;
    return writeWavMono(outPath, joined, targetRate) ? JoinResult::Ok : JoinResult::WriteFailed;
}

bool joinSamples(std::vector<float> take, int64_t startFrame, const std::vector<float>& added,
                 std::vector<float>& joined, int64_t keepUntil) {
    if (startFrame < 0) return false;
    // The promised end can't be past the file; a start well before it is a grid that no longer matches the take.
    const int64_t promised = std::min<int64_t>(std::max<int64_t>(keepUntil, 0), static_cast<int64_t>(take.size()));
    const int64_t overlap = std::max<int64_t>(0, promised - startFrame);
    if (overlap > kMaxJoinOverlapFrames) return false;
    // The part of the old take that lies past the bar line but inside what was shown: kept, new bars over it.
    const int64_t oldEnd = static_cast<int64_t>(take.size());
    const int64_t tailFrom = std::min(startFrame, oldEnd);
    const int64_t tailTo = std::max(tailFrom, promised);
    const std::vector<float> tail(take.begin() + tailFrom, take.begin() + tailTo);
    // Past the end of what was shown (a cut), the file may still hold the audio the player cut away. A start later
    // than the cut must not bring it back: that stretch is silence, however long the gap.
    if (keepUntil > 0) {
        for (int64_t i = promised; i < std::min(startFrame, oldEnd); ++i) take[static_cast<size_t>(i)] = 0.0f;
    }
    take.resize(static_cast<size_t>(startFrame), 0.0f);  // cut, or padded with silence to the bar
    take.insert(take.end(), added.begin(), added.end());
    if (take.size() < static_cast<size_t>(startFrame) + tail.size()) take.resize(static_cast<size_t>(startFrame) + tail.size(), 0.0f);
    for (size_t i = 0; i < tail.size(); ++i) take[static_cast<size_t>(startFrame) + i] += tail[i];
    joined = std::move(take);
    return true;
}

}  // namespace riffley
