// Minimal test runner for the engine core.
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "core/EngineCore.h"
#include "core/Metronome.h"
#include "core/HumAnalyzer.h"
#include "core/Synth.h"
#include "core/WavFile.h"
#include <random>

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

// A hum over guitar playback, as the phone mic would hear it without
// headphones: the playback comes back delayed and coloured by the room.
static void testHumOverPlaybackGivesRightNotes() {
    const int rate = kRate;
    const int len = rate * 5;
    const double twoPi = 6.283185307179586;
    std::mt19937 rng(42);
    std::normal_distribution<float> noise(0.0f, 0.001f);

    // Strummed chord every half second, with harmonics.
    std::vector<float> ref(len, 0.0f);
    const double chord[] = {110.0, 146.83, 196.0, 246.94, 329.63};
    for (int i = 0; i < len; ++i) {
        const double t = static_cast<double>(i) / rate;
        const double sinceStrum = std::fmod(t, 0.5);
        double v = 0.0;
        for (double f : chord) {
            for (int h = 1; h <= 4; ++h) v += std::sin(twoPi * f * h * t) / (h * h);
        }
        ref[i] = static_cast<float>(0.12 * v * std::exp(-sinceStrum * 4.0));
    }

    // Echo path: 25 ms extra delay plus a few room reflections.
    std::vector<float> mic(len, 0.0f);
    const int taps[][2] = {{1200, 100}, {1260, 35}, {1400, 20}, {1700, 10}, {2100, 6}};
    for (auto& tp : taps) {
        for (int i = tp[0]; i < len; ++i) mic[i] += ref[i - tp[0]] * tp[1] / 200.0f;
    }

    // The hummed line: A3, C4, E4, D4 with a little vibrato.
    struct { double start, end; int pitch; } hum[] = {{1.0, 1.6, 57}, {1.8, 2.4, 60}, {2.6, 3.4, 64}, {3.6, 4.2, 62}};
    for (auto& n : hum) {
        const double f0 = 440.0 * std::pow(2.0, (n.pitch - 69) / 12.0);
        double phase = 0.0;
        for (int i = static_cast<int>(n.start * rate); i < static_cast<int>(n.end * rate); ++i) {
            const double t = static_cast<double>(i) / rate - n.start;
            const double f = f0 * (1.0 + 0.004 * std::sin(twoPi * 5.5 * t));
            phase += twoPi * f / rate;
            const double env = std::min(1.0, t / 0.03) * std::min(1.0, (n.end - n.start - t) / 0.03);
            mic[i] += static_cast<float>(0.15 * env * (std::sin(phase) + 0.5 * std::sin(2 * phase) + 0.25 * std::sin(3 * phase)));
        }
    }
    for (float& v : mic) v += noise(rng);

    HumAnalysis a = analyzeHum(mic, ref, rate);
    std::printf("echo reduced %.1f dB, delay %.1f ms, %zu notes:", a.echoReductionDb, a.delayMs, a.notes.size());
    for (auto& n : a.notes) std::printf(" [%.2f-%.2f %.2f]", n.start, n.end, n.pitch);
    std::printf("\n");
    CHECK(a.echoCancelled);
    CHECK(a.echoReductionDb > 12.0f);
    CHECK(std::fabs(a.delayMs - 25.0f) < 5.0f);
    CHECK(a.cleaned.size() == mic.size());
    CHECK(a.notes.size() == 4);
    for (size_t i = 0; i < std::min<size_t>(4, a.notes.size()); ++i) {
        CHECK(std::lround(a.notes[i].pitch) == hum[i].pitch);
        CHECK(std::fabs(a.notes[i].start - hum[i].start) < 0.06);
        CHECK(std::fabs(a.notes[i].end - hum[i].end) < 0.08);
    }

    // Without removing the playback, the guitar gets in the way.
    HumOptions raw;
    raw.cancelEcho = false;
    HumAnalysis b = analyzeHum(mic, ref, rate, raw);
    std::printf("without echo removal: %zu notes\n", b.notes.size());
}

static void testNoteTrackPlaysNotes() {
    NoteTrack t;
    t.setNotes({{20000, 30000, 69}, {0, 500, 57}}, Instrument::Lead, kRate);
    CHECK(t.lengthFrames() == 30000);
    float inFirst = 0, gap = 0, inSecond = 0;
    for (int64_t f = 0; f < 31000; ++f) {
        const float s = std::fabs(t.render(f));
        if (f >= 100 && f < 500) inFirst = std::max(inFirst, s);
        if (f >= 18000 && f < 20000) gap = std::max(gap, s);
        if (f >= 21000 && f < 30000) inSecond = std::max(inSecond, s);
    }
    CHECK(inFirst > 0.05f);
    CHECK(inSecond > 0.05f);
    CHECK(gap < inSecond * 0.1f);  // released between the notes
}

static void testReferenceIsCaptured() {
    Harness h;
    h.core.setClickWhileRecording(false);
    h.core.track(0).setTake(std::vector<float>(kRate, 0.5f));
    h.core.setCountInBars(0);
    CHECK(h.core.startRecording(2, 0, 10, true));
    h.core.setAudioRunning(true);
    h.run(10);
    h.core.setAudioRunning(false);
    h.core.stop();
    h.core.track(2).compact();
    std::vector<float> ref = h.core.track(2).referenceCopy();
    CHECK(ref.size() == static_cast<size_t>(10 * kBlock));
    CHECK(!ref.empty() && std::fabs(ref[0] - 0.5f) < 1e-6f);
}

static void testRecordNBarsStopsByItself() {
    Harness h;
    h.core.setTempo(120.0);  // a 4/4 bar is 96000 frames
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    const int64_t latency = 4800;
    CHECK(h.core.startRecording(0, latency, 60, false, 2 * 96000));  // 2 bars
    h.core.setAudioRunning(true);
    h.run((96000 + 3 * 96000) / kBlock);  // count-in plus more than enough
    h.core.setAudioRunning(false);
    CHECK(h.core.status().state == TransportState::Idle);
    h.core.track(0).compact();
    const int64_t len = h.core.track(0).lengthFrames();
    std::printf("2-bar take: %lld frames\n", static_cast<long long>(len));
    CHECK(len >= 2 * 96000);
    CHECK(len < 2 * 96000 + 4000);
}

static void testTrimCutsAndFades() {
    Track t;
    t.setTake(std::vector<float>(10000, 0.5f));
    t.setPlayEnd(5000);
    CHECK(t.lengthFrames() == 5000);
    CHECK(t.fullLengthFrames() == 10000);
    CHECK(t.sampleAt(1000) == 0.5f);
    CHECK(t.sampleAt(4999) < 0.01f);  // faded at the cut
    CHECK(t.sampleAt(4999) > 0.0f);
    CHECK(t.sampleAt(6000) == 0.0f);
    t.setPlayEnd(-1);  // undo
    CHECK(t.lengthFrames() == 10000);
    CHECK(t.sampleAt(6000) == 0.5f);
}

// Some notes of a hum have a strong "subharmonic" (every other cycle
// differs), which fools a pitch tracker into reading an octave too low.
static void testHumOctaveErrorsAreCorrected() {
    const int rate = kRate;
    const double twoPi = 6.283185307179586;
    std::vector<float> mic(rate * 6, 0.0f);
    struct { double start, end; int pitch; float sub; } hum[] = {
        {0.5, 1.2, 50, 0.0f}, {1.4, 2.0, 53, 0.5f}, {2.2, 3.0, 55, 0.0f},
        {3.2, 3.8, 57, 0.9f}, {4.0, 4.6, 55, 0.0f}, {4.8, 5.5, 48, 0.0f},
    };
    for (auto& n : hum) {
        const double f0 = 440.0 * std::pow(2.0, (n.pitch - 69) / 12.0);
        double phase = 0.0;
        for (int i = static_cast<int>(n.start * rate); i < static_cast<int>(n.end * rate); ++i) {
            const double t = static_cast<double>(i) / rate - n.start;
            phase += twoPi * f0 * (1.0 + 0.006 * std::sin(twoPi * 5.0 * t)) / rate;
            const double env = std::min(1.0, t / 0.03) * std::min(1.0, (n.end - n.start - t) / 0.03);
            mic[i] += static_cast<float>(0.2 * env * (n.sub * std::sin(phase / 2) + std::sin(phase) +
                                                       0.5 * std::sin(2 * phase) + 0.25 * std::sin(3 * phase)));
        }
    }
    HumAnalysis a = analyzeHum(mic, std::vector<float>(mic.size(), 0.0f), rate);
    std::printf("octave test notes:");
    for (auto& n : a.notes) std::printf(" %.1f", n.pitch);
    std::printf("\n");
    CHECK(a.notes.size() == 6);
    for (size_t i = 0; i < std::min<size_t>(6, a.notes.size()); ++i) CHECK(std::lround(a.notes[i].pitch) == hum[i].pitch);
}

int main() {
    testHumOctaveErrorsAreCorrected();
    testRecordNBarsStopsByItself();
    testTrimCutsAndFades();
    testHumOverPlaybackGivesRightNotes();
    testNoteTrackPlaysNotes();
    testReferenceIsCaptured();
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
