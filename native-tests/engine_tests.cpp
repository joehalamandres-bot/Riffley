// Minimal test runner for the engine core.
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "core/EngineCore.h"
#include "core/Metronome.h"
#include "core/WavFile.h"

using namespace riffley;

static int gFailures = 0;
#define CHECK(cond)                                                          \
    do {                                                                     \
        if (!(cond)) {                                                       \
            std::fprintf(stderr, "%s:%d: CHECK failed: %s\n", __FILE__, __LINE__, #cond); \
            ++gFailures;                                                     \
        }                                                                    \
    } while (0)

constexpr int kRate = 48000;
constexpr int kBlock = 192;

// Runs the engine for `blocks` blocks. Input is silence except a single
// impulse at absolute input frame `impulseAt` (counted from the first call).
struct Harness {
    EngineCore core;
    int64_t inputFrame = 0;
    int64_t impulseAt = -1;
    std::vector<float> lastOut;

    Harness() { core.setSampleRate(kRate); }

    void run(int blocks) {
        std::vector<float> in(kBlock), out(kBlock * 2);
        for (int b = 0; b < blocks; ++b) {
            for (int i = 0; i < kBlock; ++i) in[i] = (inputFrame + i == impulseAt) ? 1.0f : 0.0f;
            core.render(in.data(), kBlock, out.data(), kBlock, 2);
            inputFrame += kBlock;
            lastOut = out;
        }
    }
};

static void testMetronomeGrid() {
    Metronome m;
    m.setSampleRate(kRate);
    const double fpb = Metronome::framesPerBeat(kRate, 120.0);
    CHECK(fpb == 24000.0);
    CHECK(Metronome::beatAt(0, fpb) == 0);
    CHECK(Metronome::beatAt(23999, fpb) == 0);
    CHECK(Metronome::beatAt(24000, fpb) == 1);
    // Clicks start at each beat and are silent between beats.
    float accentEnergy = 0, normalEnergy = 0;
    for (int i = 0; i < 1000; ++i) {
        accentEnergy += std::fabs(m.sampleAt(i, fpb, 4));
        normalEnergy += std::fabs(m.sampleAt(24000 + i, fpb, 4));
    }
    CHECK(accentEnergy > normalEnergy);  // beat 1 is accented
    CHECK(normalEnergy > 0);
    CHECK(m.sampleAt(12000, fpb, 4) == 0.0f);
    CHECK(m.sampleAt(-5, fpb, 4) == 0.0f);
}

static void testCountInThenRecordAlignsTake() {
    Harness h;
    h.core.setTempo(120.0);   // 24000 frames per beat
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1); // 96000 frames of count-in
    const int64_t latency = 4800;  // 100 ms round trip
    CHECK(h.core.startRecording(0, latency, 10));
    CHECK(h.core.status().state == TransportState::CountIn);

    // The player hits the downbeat of bar 1 exactly on time: it reaches us
    // 'latency' frames after the count-in ends, plus one beat later.
    const int64_t countIn = 96000;
    h.impulseAt = countIn + latency + 24000;
    h.core.setAudioRunning(true);
    h.run(countIn / kBlock + 2);
    CHECK(h.core.status().state == TransportState::Recording);
    h.run(200);  // ~0.8 s more
    h.core.setAudioRunning(false);
    h.core.stop();
    CHECK(h.core.status().state == TransportState::Idle);

    Track& t = h.core.track(0);
    t.compact();
    std::vector<float> take = t.takeCopy();
    int64_t found = -1;
    for (size_t i = 0; i < take.size(); ++i) {
        if (take[i] > 0.5f) { found = static_cast<int64_t>(i); break; }
    }
    // The hit should land on beat 2 of the song, i.e. song frame 24000.
    std::printf("impulse found at song frame %lld\n", static_cast<long long>(found));
    CHECK(found == 24000);
}

static void testCancelDuringCountInKeepsOldTake() {
    Harness h;
    h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
    h.core.setTempo(120.0);
    CHECK(h.core.startRecording(0, 0, 10));
    h.core.setAudioRunning(true);
    h.run(10);
    h.core.setAudioRunning(false);
    h.core.stop();
    h.core.track(0).compact();
    CHECK(h.core.track(0).lengthFrames() == 1000);
    CHECK(h.core.track(0).sampleAt(10) == 0.25f);
}

static void testPlaybackPlaysTakeAndStopsAtEnd() {
    Harness h;
    h.core.setClickWhilePlaying(false);
    h.core.track(0).setTake(std::vector<float>(kBlock * 4, 0.5f));
    CHECK(h.core.startPlayback());
    h.core.setAudioRunning(true);
    h.run(1);
    CHECK(h.core.status().state == TransportState::Playing);
    CHECK(std::fabs(h.lastOut[0] - 0.5f) < 1e-6f);
    CHECK(std::fabs(h.lastOut[1] - 0.5f) < 1e-6f);
    h.run(kRate / kBlock);  // past the end plus the half-second tail
    CHECK(h.core.status().state == TransportState::Idle);
}

static void testPlaybackRefusedWithoutAudio() {
    Harness h;
    CHECK(!h.core.startPlayback());
}

static void testWavRoundTrip() {
    std::vector<float> samples = {0.0f, 0.5f, -0.5f, 1.0f, -1.0f, 0.25f};
    const std::string path = "/tmp/riffley_test.wav";
    CHECK(writeWavMono(path, samples, kRate));
    std::vector<float> back;
    CHECK(readWavMono(path, kRate, back));
    CHECK(back == samples);
    // Resampling 48k -> 24k halves the length.
    std::vector<float> half;
    CHECK(readWavMono(path, kRate / 2, half));
    CHECK(half.size() == 3);
    std::remove(path.c_str());
}

int main() {
    testMetronomeGrid();
    testCountInThenRecordAlignsTake();
    testCancelDuringCountInKeepsOldTake();
    testPlaybackPlaysTakeAndStopsAtEnd();
    testPlaybackRefusedWithoutAudio();
    testWavRoundTrip();
    if (gFailures) {
        std::fprintf(stderr, "%d check(s) failed\n", gFailures);
        return 1;
    }
    std::printf("All engine tests passed\n");
    return 0;
}
