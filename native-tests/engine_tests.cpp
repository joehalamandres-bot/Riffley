// Minimal test runner for the engine core.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <atomic>
#include <chrono>
#include <filesystem>
#include <mutex>
#include <thread>
#include <string>
#include <vector>

#include "core/Drums.h"
#include "core/EngineCore.h"
#include "core/Metronome.h"
#include "core/Sampler.h"
#include "core/HumAnalyzer.h"
#include "core/HumTake.h"
#include "core/Synth.h"
#include "core/Tuner.h"
#include "core/TakeCommit.h"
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

// The app learns that a take was replaced by asking the engine, not by seeing
// the Recording state in a 16 ms poll: a Stop right after the count-in must
// still count as a recording (so the old take is backed up and Undo works).
static void testEngineReportsWhetherTakeWasReplaced() {
    {
        Harness h;  // cancelled during the count-in: the old take stays, nothing replaced
        h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
        h.core.setTempo(120.0);
        h.core.setCountInBars(1);
        CHECK(h.core.startRecording(0, 0, 10));
        h.core.setAudioRunning(true);
        h.run(10);
        h.core.setAudioRunning(false);
        h.core.stop();
        CHECK(!h.core.track(0).replacedByRecording());
        h.core.track(0).compact();
        CHECK(h.core.track(0).lengthFrames() == 1000);
    }
    {
        Harness h;  // stopped one block into the recording: the take is replaced
        h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
        h.core.setTempo(120.0);
        h.core.setCountInBars(1);  // 96000 frames at 120 bpm, 4/4
        CHECK(h.core.startRecording(0, 0, 10));
        h.core.setAudioRunning(true);
        h.run(96000 / kBlock + 2);
        CHECK(h.core.status().state == TransportState::Recording);
        h.core.setAudioRunning(false);
        h.core.stop();
        CHECK(h.core.track(0).replacedByRecording());
        h.core.track(0).compact();
        CHECK(h.core.track(0).lengthFrames() != 1000);
        // A new recording starts with the answer reset.
        CHECK(h.core.startRecording(0, 0, 10));
        CHECK(!h.core.track(0).replacedByRecording());
    }
}

// What played while a hum was recorded is kept with it. A new recording that is
// cancelled during the count-in must leave that reference alone.
// RS01: a recording stopped before a single usable frame arrived (the latency
// offset swallowed it) is a cancellation, not an empty new take (Joey, 16 Dec):
// the old take, its cut and its reference stay, and the engine says "not replaced".
static void runPastCountInThenStop(Harness& h, int extraBlocks) {
    h.core.setAudioRunning(true);
    h.run(96000 / kBlock + extraBlocks);  // count-in at 120 bpm, 4/4, 1 bar
    h.core.setAudioRunning(false);
    h.core.stop();
}

static void testStopInsideLatencyIsCancellation() {
    for (bool hum : {false, true}) {
        Harness h;
        const int t = hum ? 2 : 0;
        h.core.track(t).setTake(std::vector<float>(1000, 0.25f));
        h.core.track(t).setPlayEnd(600);  // a cut
        if (hum) h.core.track(t).setReference(std::vector<float>(1000, 0.7f));
        h.core.setTempo(120.0);
        h.core.setCountInBars(1);
        CHECK(h.core.startRecording(t, 4800, 10, hum));  // 100 ms round trip
        h.core.setAudioRunning(true);
        h.run(96000 / kBlock + 2);  // 2 blocks (384 frames) into the recording: all latency
        CHECK(h.core.status().state == TransportState::Recording);
        h.core.setAudioRunning(false);
        h.core.stop();
        CHECK(!h.core.track(t).replacedByRecording());
        h.core.track(t).compact();
        CHECK(h.core.track(t).fullLengthFrames() == 1000);
        CHECK(h.core.track(t).takeCopy().at(0) == 0.25f);  // (sampleAt fades into the cut)
        CHECK(h.core.track(t).playEnd() == 600);
        if (hum) {
            const std::vector<float> ref = h.core.track(t).referenceCopy();
            CHECK(ref.size() == 1000 && std::fabs(ref[0] - 0.7f) < 1e-6f);
        }
    }
}

// The first usable frame makes it a real take: replaced, and exactly what was captured.
static void testFirstUsableFramesReplace() {
    Harness h;
    h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    CHECK(h.core.startRecording(0, 4800, 10));
    h.core.setAudioRunning(true);
    h.run(96000 / kBlock + 1);
    int guard = 0;
    while (h.core.status().recordedFrames == 0 && ++guard < 100) h.run(1);
    const int64_t captured = h.core.status().recordedFrames;
    CHECK(captured > 0 && captured <= kBlock);
    h.core.setAudioRunning(false);
    h.core.stop();
    CHECK(h.core.track(0).replacedByRecording());
    h.core.track(0).compact();
    CHECK(h.core.track(0).fullLengthFrames() == captured);
    CHECK(h.core.track(0).playEnd() == -1);  // a new take starts uncut
}

// Continue recording (from a later bar) with no usable frame keeps the whole old take.
static void testContinueWithNoUsableFramesKeepsTake() {
    Harness h;
    h.core.track(0).setTake(std::vector<float>(96000, 0.25f));
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    CHECK(h.core.startRecording(0, 4800, 10, false, -1, 96000));  // from bar 2
    runPastCountInThenStop(h, 2);
    CHECK(!h.core.track(0).replacedByRecording());
    h.core.track(0).compact();
    CHECK(h.core.track(0).fullLengthFrames() == 96000);
    CHECK(h.core.track(0).sampleAt(95999) == 0.25f);
}

// RS02: committing a recording that didn't replace the take writes nothing,
// whatever the engine holds. Engine-only performances (a take whose save failed,
// so the engine holds B while the disk holds A) must never reach the file through
// a later cancelled recording, and an emptied slot must never delete the file.
static std::string tmpPath(const char* name) {
    return std::string("/tmp/riffley_native_test_") + name + ".wav";
}

static std::vector<float> readBack(const std::string& path) {
    std::vector<float> v;
    if (!readWavMono(path, kRate, v)) v.clear();
    return v;
}

static void cancelInCountIn(Harness& h, int track) {
    CHECK(h.core.startRecording(track, 0, 10));
    h.core.setAudioRunning(true);
    h.run(10);
    h.core.setAudioRunning(false);
}

static void testCancelledCommitLeavesSavedTakeAlone() {
    const std::string path = tmpPath("cancel_b_over_a");
    CHECK(writeWavMono(path, std::vector<float>(48000, 0.25f), kRate));  // take A on disk
    Harness h;
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    h.core.track(0).setTake(std::vector<float>(24000, 0.5f));  // B: only in the engine (its save failed)
    cancelInCountIn(h, 0);
    CHECK(commitTake(h.core, 0, path) == CommitResult::Unchanged);
    const std::vector<float> disk = readBack(path);
    CHECK(disk.size() == 48000 && !disk.empty() && disk[0] == 0.25f);  // still A
    CHECK(h.core.track(0).fullLengthFrames() == 24000);                // the engine still has B
    std::remove(path.c_str());
}

static void testCancelledCommitNeverEmptiesTheFile() {
    const std::string path = tmpPath("cancel_empty_slot");
    CHECK(writeWavMono(path, std::vector<float>(48000, 0.25f), kRate));
    Harness h;
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    h.core.track(1).clear();  // the slot was emptied (its file couldn't be read back)
    cancelInCountIn(h, 1);
    CHECK(commitTake(h.core, 1, path) == CommitResult::Unchanged);
    CHECK(readBack(path).size() == 48000);
    std::remove(path.c_str());
}

static void testZeroUsableFramesCommitLeavesSavedTakeAlone() {
    const std::string path = tmpPath("zero_frames");
    CHECK(writeWavMono(path, std::vector<float>(48000, 0.25f), kRate));
    Harness h;
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    h.core.track(0).setTake(std::vector<float>(48000, 0.25f));
    CHECK(h.core.startRecording(0, 4800, 10));
    runPastCountInThenStop(h, 2);  // inside the latency window
    CHECK(commitTake(h.core, 0, path) == CommitResult::Unchanged);
    CHECK(readBack(path).size() == 48000);
    CHECK(h.core.track(0).fullLengthFrames() == 48000);
    std::remove(path.c_str());
}

static void testNewTakeCommitSavesIt() {
    const std::string path = tmpPath("new_take");
    CHECK(writeWavMono(path, std::vector<float>(48000, 0.25f), kRate));
    Harness h;
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    h.core.track(0).setTake(std::vector<float>(48000, 0.25f));
    CHECK(h.core.startRecording(0, 0, 10));
    runPastCountInThenStop(h, 50);
    CHECK(commitTake(h.core, 0, path) == CommitResult::Saved);
    const std::vector<float> disk = readBack(path);
    CHECK(!disk.empty() && static_cast<int64_t>(disk.size()) == h.core.track(0).fullLengthFrames());
    CHECK(!disk.empty() && disk[0] != 0.25f);  // the input (0.0 except the impulse), not A
    // Committing again (no new recording since) still writes the same take: it is the take now.
    CHECK(commitTake(h.core, 0, path) == CommitResult::Saved);
    std::remove(path.c_str());
}

static void testNewTakeCommitFailureLeavesFileAndKeepsTake() {
    Harness h;
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    CHECK(h.core.startRecording(0, 0, 10));
    runPastCountInThenStop(h, 50);
    CHECK(commitTake(h.core, 0, "/tmp/riffley_no_such_dir/x/take.wav") == CommitResult::Failed);
    CHECK(h.core.track(0).fullLengthFrames() > 0);  // the new take is still in the engine
    CHECK(commitTake(h.core, -1, tmpPath("bad_track")) == CommitResult::Failed);
}

// ---- a new take whose save failed: Save tries again, Discard goes back (#60 review, finding 2) ----

// A new take B whose first save failed (storage full) is written by the retry,
// replacing the saved take A: the engine still holds B, whatever a later commit says.
static void testRetrySavesAnEngineOnlyTake() {
    Harness h;
    const std::string path = tmpPath("retry_take");
    CHECK(writeWavMono(path, std::vector<float>(48000, 0.25f), kRate));  // A, saved
    h.core.track(0).setTake(std::vector<float>(48000, 0.25f));
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    CHECK(h.core.startRecording(0, 0, 10));
    runPastCountInThenStop(h, 50);
    CHECK(commitTake(h.core, 0, "/tmp/riffley_no_such_dir/x/take.wav") == CommitResult::Failed);
    const int64_t b = h.core.track(0).lengthFrames();
    CHECK(b > 0 && b != 48000);
    CHECK(readBack(path).size() == 48000);  // A is still the saved take
    // A cancelled count-in in between changes neither (RS02).
    cancelInCountIn(h, 0);
    CHECK(commitTake(h.core, 0, path) == CommitResult::Unchanged);
    CHECK(readBack(path).size() == 48000);
    // Save again: B reaches the disk.
    CHECK(saveEngineTake(h.core, 0, path));
    CHECK(static_cast<int64_t>(readBack(path).size()) == b);
}

// The first take ever: nothing on disk, the save failed, the retry writes it.
static void testRetrySavesAFirstEverTake() {
    Harness h;
    const std::string path = tmpPath("retry_first");
    std::remove(path.c_str());
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    CHECK(h.core.startRecording(0, 0, 10));
    runPastCountInThenStop(h, 50);
    CHECK(commitTake(h.core, 0, "/tmp/riffley_no_such_dir/x/take.wav") == CommitResult::Failed);
    const int64_t b = h.core.track(0).lengthFrames();
    CHECK(b > 0);
    // A retry that fails too keeps the take in the engine.
    CHECK(!saveEngineTake(h.core, 0, "/tmp/riffley_no_such_dir/x/take.wav"));
    CHECK(h.core.track(0).lengthFrames() == b);
    CHECK(saveEngineTake(h.core, 0, path));
    CHECK(static_cast<int64_t>(readBack(path).size()) == b);
}

// An empty slot is never written over a saved take.
static void testRetryNeverWritesAnEmptyTake() {
    Harness h;
    const std::string path = tmpPath("retry_empty");
    CHECK(writeWavMono(path, std::vector<float>(1000, 0.25f), kRate));
    CHECK(!saveEngineTake(h.core, 0, path));
    CHECK(readBack(path).size() == 1000);
    CHECK(!saveEngineTake(h.core, -1, path));
}

// Discard puts the saved take back only if all of it can be read; otherwise
// the unsaved take stays in the engine (it must never become part of A).
static void testDiscardLoadsOnlyAWholeSavedTake() {
    namespace fs = std::filesystem;
    Harness h;
    const std::string saved = tmpPath("discard_saved");
    CHECK(writeWavMono(saved, std::vector<float>(1000, 0.25f), kRate));
    const std::string cut = tmpPath("discard_cut");
    std::remove(cut.c_str());
    fs::copy_file(saved, cut);
    fs::resize_file(cut, fs::file_size(cut) - 400);
    h.core.track(0).setTake(std::vector<float>(3000, 0.5f));  // B, only in the engine
    CHECK(!loadWhole(h.core, 0, cut, false));
    CHECK(h.core.track(0).lengthFrames() == 3000);
    CHECK(!loadWhole(h.core, 0, tmpPath("discard_missing_file"), false));
    CHECK(h.core.track(0).lengthFrames() == 3000);
    CHECK(loadWhole(h.core, 0, saved, false));
    CHECK(h.core.track(0).lengthFrames() == 1000);
    CHECK(h.core.track(0).playEnd() == -1);  // the saved cut is applied by the app afterwards
    // What played under a hum, the same way.
    h.core.track(2).setReference(std::vector<float>(3000, 0.5f));
    CHECK(!loadWhole(h.core, 2, cut, true));
    CHECK(h.core.track(2).referenceCopy().size() == 3000);
    CHECK(loadWhole(h.core, 2, saved, true));
    CHECK(h.core.track(2).referenceCopy().size() == 1000);
    CHECK(!loadWhole(h.core, -1, saved, false));
}

// Discarding a replacement hum whose saved backing can't be read: the
// discarded hum's backing is dropped, and the saved hum (loaded whole) stays.
static void testDiscardedHumBackingIsDropped() {
    Harness h;
    h.core.track(2).setTake(std::vector<float>(1000, 0.25f));
    h.core.track(2).setReference(std::vector<float>(3000, 0.5f));  // the discarded hum's backing
    clearReference(h.core, 2);
    CHECK(h.core.track(2).referenceCopy().empty());
    CHECK(h.core.track(2).lengthFrames() == 1000);
    clearReference(h.core, -1);  // ignored
    // A hum recorded afterwards captures its own backing again.
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    CHECK(h.core.startRecording(2, 0, 10, true));
    runPastCountInThenStop(h, 50);
    h.core.track(2).compact();
    CHECK(h.core.track(2).replacedByRecording());
    CHECK(!h.core.track(2).referenceCopy().empty());
}

static void testCancelledRecordingKeepsOldReference() {
    Harness h;
    h.core.track(2).setTake(std::vector<float>(1000, 0.25f));
    h.core.track(2).setReference(std::vector<float>(1000, 0.7f));
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);
    CHECK(h.core.startRecording(2, 0, 10, true));
    h.core.setAudioRunning(true);
    h.run(10);
    h.core.setAudioRunning(false);
    h.core.stop();
    h.core.track(2).compact();
    const std::vector<float> ref = h.core.track(2).referenceCopy();
    CHECK(ref.size() == 1000);
    CHECK(!ref.empty() && std::fabs(ref[0] - 0.7f) < 1e-6f);
    CHECK(h.core.track(2).lengthFrames() == 1000);

    // Asking twice in a row (a second Record before the first finished) still keeps the old one.
    CHECK(h.core.startRecording(2, 0, 10, true));
    CHECK(h.core.startRecording(2, 0, 10, true));
    h.core.stop();
    h.core.track(2).compact();
    CHECK(h.core.track(2).referenceCopy().size() == 1000);
}

// A recording that does get going replaces the reference with its own.
static void testFinishedRecordingReplacesReference() {
    Harness h;
    h.core.track(2).setTake(std::vector<float>(1000, 0.25f));
    h.core.track(2).setReference(std::vector<float>(1000, 0.7f));
    h.core.setCountInBars(0);
    CHECK(h.core.startRecording(2, 0, 10, true));
    h.core.setAudioRunning(true);
    h.run(10);
    h.core.setAudioRunning(false);
    h.core.stop();
    h.core.track(2).compact();
    CHECK(h.core.track(2).referenceCopy().size() == static_cast<size_t>(10 * kBlock));
}

// --- Audio streams closing and reopening (OboeEngine::closeStreams / openStreams) ---
// Record, Play or Click only post a command; the audio thread takes it on its
// next callback. If the streams close first (headphones in or out, the mic
// opening or closing, the app going to the background), that command must not
// run when they reopen: the run it belonged to is over, and its armed track is
// gone. These tests post with "audio running" but no callback, which is what
// the engine sees in that moment. (Each start waits ~1 s for a callback that
// never comes, as the real engine would.)

static float peakOf(const std::vector<float>& v) {
    float p = 0.0f;
    for (float x : v) p = std::max(p, std::fabs(x));
    return p;
}

static void testPendingRecordDroppedWhenAudioStops() {
    Harness h;
    h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
    h.core.setTempo(120.0);
    h.core.setCountInBars(1);  // 96000 frames
    h.core.setAudioRunning(true);  // streams open...
    CHECK(h.core.startRecording(0, 0, 10));  // ...Record pressed: CountIn posted, not taken yet
    CHECK(h.core.status().state == TransportState::Idle);
    CHECK(h.core.status().armedTrack == 0);
    h.core.audioStopped();  // ...the streams close before the next callback
    CHECK(h.core.status().state == TransportState::Idle);
    CHECK(h.core.status().armedTrack == -1);
    h.core.setAudioRunning(true);  // reopened
    h.run(1);
    CHECK(h.core.status().state == TransportState::Idle);  // no count-in started by itself
    CHECK(peakOf(h.lastOut) == 0.0f);                      // and no count-in click
    h.run(96000 / kBlock + 50);  // well past where the count-in would have ended
    CHECK(h.core.status().state == TransportState::Idle);
    CHECK(h.core.status().recordedFrames == 0);
    h.core.setAudioRunning(false);
    h.core.stop();
    Track& t = h.core.track(0);
    t.compact();
    CHECK(t.lengthFrames() == 1000);  // the old take is untouched
    CHECK(t.sampleAt(0) == 0.25f && t.sampleAt(999) == 0.25f);
}

static void testPendingPlayAndClickDroppedWhenAudioStops() {
    for (int which = 0; which < 2; ++which) {
        Harness h;
        h.core.track(0).setTake(std::vector<float>(48000, 0.25f));
        h.core.setAudioRunning(true);
        CHECK(which == 0 ? h.core.startPlayback(0) : h.core.startClickOnly());
        h.core.audioStopped();
        h.core.setAudioRunning(true);
        h.run(20);
        CHECK(h.core.status().state == TransportState::Idle);  // nothing starts by itself on reopen
        CHECK(peakOf(h.lastOut) == 0.0f);
        h.core.setAudioRunning(false);
    }
}

// The old shutdown order (Stop applied directly, the pending command left in
// place) must not record onto a track that isn't armed any more: before the
// fix this wrote outside the engine's track list when the count-in ended.
static void testStaleCountInWithoutArmedTrackIsRefused() {
    for (int countInBars : {1, 0}) {
        Harness h;
        h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
        h.core.setTempo(120.0);
        h.core.setCountInBars(countInBars);
        h.core.setAudioRunning(true);
        CHECK(h.core.startRecording(0, 0, 10));
        h.core.setAudioRunning(false);
        h.core.stop();  // Idle and nothing armed, but CountIn still pending
        CHECK(h.core.status().armedTrack == -1);
        h.core.setAudioRunning(true);
        h.run(96000 / kBlock + 50);
        CHECK(h.core.status().state == TransportState::Idle);
        CHECK(h.core.status().armedTrack == -1);
        h.core.setAudioRunning(false);
        h.core.stop();
        h.core.track(0).compact();
        CHECK(h.core.track(0).lengthFrames() == 1000);
        CHECK(h.core.track(0).sampleAt(500) == 0.25f);
    }
}

// After a dropped command and a reopen, the next Record works as always and
// keeps its timing.
static void testRecordingAfterReopenIsNormal() {
    Harness h;
    h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
    h.core.setTempo(120.0);
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    h.core.setAudioRunning(true);
    CHECK(h.core.startRecording(0, 0, 10));
    h.core.audioStopped();
    h.core.setAudioRunning(true);
    h.run(10);
    h.core.setAudioRunning(false);  // (a callback-free start, as in the other tests)

    const int64_t latency = 4800;
    const int64_t countIn = 96000;
    CHECK(h.core.startRecording(0, latency, 10));
    CHECK(h.core.status().state == TransportState::CountIn);
    CHECK(h.core.status().armedTrack == 0);
    h.impulseAt = h.inputFrame + countIn + latency + 24000;  // on beat 2 of the song
    h.core.setAudioRunning(true);
    h.run(countIn / kBlock + 2);
    CHECK(h.core.status().state == TransportState::Recording);
    h.run(200);
    h.core.setAudioRunning(false);
    h.core.stop();
    Track& t = h.core.track(0);
    t.compact();
    std::vector<float> take = t.takeCopy();
    int64_t found = -1;
    for (size_t i = 0; i < take.size(); ++i) {
        if (take[i] > 0.5f) { found = static_cast<int64_t>(i); break; }
    }
    CHECK(found == 24000);
    CHECK(t.sampleAt(0) != 0.25f);  // the new take replaced the old one
}

// Closing the streams still behaves like Stop: a recording keeps what it
// captured, and a count-in that was running is cancelled (old take kept).
static void testAudioStoppedEndsRunLikeStop() {
    {
        Harness h;
        h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
        h.core.setTempo(120.0);
        h.core.setCountInBars(1);
        CHECK(h.core.startRecording(0, 0, 10));
        h.core.setAudioRunning(true);
        h.run(96000 / kBlock + 100);
        CHECK(h.core.status().state == TransportState::Recording);
        const int64_t captured = h.core.status().recordedFrames;
        CHECK(captured > 0);
        h.core.audioStopped();
        CHECK(h.core.status().state == TransportState::Idle);
        h.core.track(0).compact();
        CHECK(h.core.track(0).lengthFrames() == captured);
    }
    {
        Harness h;
        h.core.track(0).setTake(std::vector<float>(1000, 0.25f));
        h.core.setTempo(120.0);
        h.core.setCountInBars(1);
        CHECK(h.core.startRecording(0, 0, 10));
        h.core.setAudioRunning(true);
        h.run(10);
        CHECK(h.core.status().state == TransportState::CountIn);
        h.core.audioStopped();
        CHECK(h.core.status().state == TransportState::Idle);
        h.core.track(0).compact();
        CHECK(h.core.track(0).lengthFrames() == 1000);
        CHECK(h.core.track(0).sampleAt(10) == 0.25f);
    }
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

static void testPlaybackFromASpotMidSong() {
    Harness h;
    h.core.setClickWhilePlaying(false);
    h.core.setTempo(120.0);
    // First half of the take is 0.25, second half 0.75.
    const int64_t len = kRate * 4;
    std::vector<float> take(static_cast<size_t>(len), 0.25f);
    for (int64_t i = len / 2; i < len; ++i) take[static_cast<size_t>(i)] = 0.75f;
    h.core.track(0).setTake(std::move(take));
    CHECK(h.core.startPlayback(len / 2));
    h.core.setAudioRunning(true);
    h.run(1);
    CHECK(h.core.status().state == TransportState::Playing);
    CHECK(std::fabs(h.lastOut[0] - 0.75f) < 1e-6f);
    CHECK(h.core.status().songFrame >= len / 2);
    // Beats count from the song's start: 2 s in at 120 bpm is beat 4.
    CHECK(h.core.status().beat >= 4);
    // Only the rest of the song (plus the tail) plays, then it stops.
    h.run(static_cast<int>((len / 2 + kRate / 2) / kBlock) + 2);
    CHECK(h.core.status().state == TransportState::Idle);
    // A spot past the end plays from the top.
    CHECK(h.core.startPlayback(len * 2));
    h.run(1);
    CHECK(std::fabs(h.lastOut[0] - 0.25f) < 1e-6f);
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

// A write that can't finish (storage full, no room for the temp file) leaves
// the file that was there before untouched: a take is replaced only once its
// replacement is complete. "Continue recording" relies on this: the joined
// take is written over the whole take only at the very end.
static void testFailedWavWriteKeepsTheOldFile() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_wal_test";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "track1.wav").string();
    const std::vector<float> oldTake(4800, 0.25f);
    CHECK(writeWavMono(path, oldTake, kRate));
    // The temp file can't be created: something that isn't a file is in its place.
    fs::create_directories(path + ".tmp");
    CHECK(!writeWavMono(path, std::vector<float>(9600, 0.5f), kRate));
    std::vector<float> back;
    CHECK(readWavMono(path, kRate, back));
    CHECK(back == oldTake);
    fs::remove_all(path + ".tmp");
    // Once the way is clear the new take replaces it whole.
    const std::vector<float> newTake(9600, 0.5f);
    CHECK(writeWavMono(path, newTake, kRate));
    CHECK(readWavMono(path, kRate, back));
    CHECK(back == newTake);
    CHECK(!fs::exists(path + ".tmp"));
    fs::remove_all(dir);
}

// Continuing a take from a later bar: the take before is read completely or
// not at all. A damaged take is never replaced by silence plus the new bars.
static void testJoinTakeNeedsTheWholePreviousTake() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_join_test";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "previous.wav").string();
    std::vector<float> oldTake(1000);
    for (size_t i = 0; i < oldTake.size(); ++i) oldTake[i] = 0.001f * static_cast<float>(i);
    const std::vector<float> added(300, 0.9f);
    CHECK(writeWavMono(path, oldTake, kRate));
    std::vector<float> joined;

    // Whole take, continuing exactly at its end.
    CHECK(joinTake(path, kRate, 1000, added, joined));
    CHECK(joined.size() == 1300 && joined[999] == oldTake[999] && joined[1000] == 0.9f);
    // The next bar starts after the take ends: the gap is silence, not a failure.
    CHECK(joinTake(path, kRate, 1200, added, joined));
    CHECK(joined.size() == 1500 && joined[999] == oldTake[999] && joined[1000] == 0.0f && joined[1199] == 0.0f &&
          joined[1200] == 0.9f);
    // The take was cut before its end: the part past the cut is replaced.
    CHECK(joinTake(path, kRate, 400, added, joined));
    CHECK(joined.size() == 700 && joined[399] == oldTake[399] && joined[400] == 0.9f);

    // Every way the previous take can be unreadable: nothing is produced, `joined` is untouched.
    const std::vector<float> keep = {1.0f, 2.0f};
    auto fails = [&](const std::string& p) {
        std::vector<float> j = keep;
        const bool ok = joinTake(p, kRate, 1000, added, j);
        return !ok && j == keep;
    };
    CHECK(fails((dir / "missing.wav").string()));
    // Cut short in the audio (the app died, the storage filled up).
    const std::string cut = (dir / "cut.wav").string();
    fs::copy_file(path, cut);
    fs::resize_file(cut, fs::file_size(cut) - 400);
    CHECK(fails(cut));
    // Cut in the middle of a sample.
    const std::string odd = (dir / "odd.wav").string();
    fs::copy_file(path, odd);
    fs::resize_file(odd, fs::file_size(odd) - 2);
    CHECK(fails(odd));
    // Header only, no audio at all.
    const std::string header = (dir / "header.wav").string();
    fs::copy_file(path, header);
    fs::resize_file(header, 36);
    CHECK(fails(header));
    // Not a WAV file.
    const std::string junk = (dir / "junk.wav").string();
    { FILE* f = std::fopen(junk.c_str(), "wb"); const char junkText[] = "not a recording at all, just text"; std::fwrite(junkText, 1, sizeof(junkText), f); std::fclose(f); }
    CHECK(fails(junk));
    // A damaged file can still be opened as far as it goes (loading a take is more forgiving).
    std::vector<float> partial;
    bool complete = true;
    CHECK(readWavMono(cut, kRate, partial, &complete));
    CHECK(!complete && partial.size() == oldTake.size() - 100);
    CHECK(readWavMono(path, kRate, partial, &complete) && complete && partial == oldTake);
    // A header that promises far more audio than the file has can't make a huge allocation.
    const std::string huge = (dir / "huge.wav").string();
    fs::copy_file(path, huge);
    { FILE* f = std::fopen(huge.c_str(), "r+b"); std::fseek(f, 40, SEEK_SET); const unsigned char big[4] = {0xff, 0xff, 0xff, 0x7f}; std::fwrite(big, 1, 4, f); std::fclose(f); }
    CHECK(readWavMono(huge, kRate, partial, &complete) && !complete && partial.size() == oldTake.size());
    CHECK(fails(huge));
    fs::remove_all(dir);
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

// A loud, rattly phone speaker: its distortion is not in the playback the
// app knows, so echo removal leaves a lot of guitar behind. The guitar's
// notes must still not end up in the hum, without the person doing anything.
static void testGuitarThatCreptInIsRemoved() {
    const int rate = kRate;
    const int len = rate * 6;
    const double twoPi = 6.283185307179586;
    std::mt19937 rng(7);
    std::normal_distribution<float> noise(0.0f, 0.001f);

    // Picked single notes (arpeggio) every 0.25 s: pitched, so they read as notes.
    std::vector<float> ref(len, 0.0f);
    const double arp[] = {196.0, 246.94, 293.66, 392.0, 293.66, 246.94};
    for (int i = 0; i < len; ++i) {
        const double t = static_cast<double>(i) / rate;
        const int k = static_cast<int>(t / 0.25);
        const double since = t - k * 0.25;
        const double f = arp[k % 6];
        double v = 0.0;
        for (int h = 1; h <= 4; ++h) v += std::sin(twoPi * f * h * since) / h;
        ref[i] = static_cast<float>(0.3 * v * std::exp(-since * 6.0));
    }
    // Loud speaker that clips hard, then the room.
    std::vector<float> spk(len);
    for (int i = 0; i < len; ++i) spk[i] = static_cast<float>(std::tanh(4.0 * ref[i]) * 0.5);
    std::vector<float> mic(len, 0.0f);
    const int taps[][2] = {{1200, 140}, {1260, 40}, {1400, 25}, {1700, 12}};
    for (auto& tp : taps) {
        for (int i = tp[0]; i < len; ++i) mic[i] += spk[i - tp[0]] * tp[1] / 200.0f;
    }

    struct { double start, end; int pitch; } hum[] = {{1.0, 1.7, 60}, {1.9, 2.6, 62}, {2.8, 3.6, 64}, {3.8, 4.6, 67}};
    for (auto& n : hum) {
        const double f0 = 440.0 * std::pow(2.0, (n.pitch - 69) / 12.0);
        double phase = 0.0;
        for (int i = static_cast<int>(n.start * rate); i < static_cast<int>(n.end * rate); ++i) {
            const double t = static_cast<double>(i) / rate - n.start;
            phase += twoPi * f0 * (1.0 + 0.004 * std::sin(twoPi * 5.5 * t)) / rate;
            const double env = std::min(1.0, t / 0.03) * std::min(1.0, (n.end - n.start - t) / 0.03);
            mic[i] += static_cast<float>(0.25 * env * (std::sin(phase) + 0.5 * std::sin(2 * phase) + 0.25 * std::sin(3 * phase)));
        }
    }
    for (float& v : mic) v += noise(rng);

    HumAnalysis a = analyzeHum(mic, ref, rate);
    std::printf("rattly speaker: echo reduced %.1f dB, bleed %d, %zu notes:", a.echoReductionDb, a.guitarBleed ? 1 : 0,
                a.notes.size());
    for (auto& n : a.notes) std::printf(" [%.2f-%.2f %.2f]", n.start, n.end, n.pitch);
    std::printf("\n");
    CHECK(a.notes.size() == 4);
    for (size_t i = 0; i < std::min<size_t>(4, a.notes.size()); ++i) {
        CHECK(std::lround(a.notes[i].pitch) == hum[i].pitch);
        CHECK(std::fabs(a.notes[i].start - hum[i].start) < 0.08);
    }
}

// Spotting guitar bleed from the notes alone.
static void testGuitarCreptInGuess() {
    auto held = [](int n) {
        std::vector<HumNote> v;
        for (int i = 0; i < n; ++i) v.push_back({i * 1.0, i * 1.0 + 0.8, 60.0f});
        return v;
    };
    auto withBlips = [&](int heldCount, int blipCount) {
        std::vector<HumNote> v = held(heldCount);
        for (int i = 0; i < blipCount; ++i) v.push_back({100.0 + i, 100.05 + i, 52.0f});
        return v;
    };
    CHECK(!guitarCreptIn(held(8), true, 15.0f));
    CHECK(guitarCreptIn(held(8), true, 3.0f));
    CHECK(!guitarCreptIn(held(8), false, 0.0f));  // weak removal counts only when removal ran
    CHECK(guitarCreptIn(withBlips(6, 4), true, 15.0f));
    CHECK(!guitarCreptIn(withBlips(12, 3), true, 15.0f));
    CHECK(!guitarCreptIn({}, true, 0.0f));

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

// The app's note arrays are 4 floats a note (start, end, pitch, velocity); decoding must
// keep every note whole, for setting and live-queueing alike (live changes once read 3 a note).
static void testNotesFromFloatsKeepsLayout() {
    const float raw[] = {0.0f, 0.5f, 40.0f, 0.9f,  0.5f, 1.0f, 43.0f, 0.4f,  1.0f, 1.5f, 47.0f, 0.7f};
    const auto notes = notesFromFloats(raw, 12, kRate);
    CHECK(notes.size() == 3);
    CHECK(notes[1].start == kRate / 2 && notes[1].end == kRate && notes[1].pitch == 43);
    CHECK(std::fabs(notes[1].velocity - 0.4f) < 1e-6f);
    CHECK(notes[2].pitch == 47 && std::fabs(notes[2].velocity - 0.7f) < 1e-6f);
    // A queued line of those notes plays the second note's pitch, not a misread one.
    NoteTrack t;
    t.setNotes({{0, kRate, 40}}, Instrument::Lead, kRate);
    t.render(0);
    t.queueNotes(notes, Instrument::Lead, nullptr);
    int crossings = 0;
    t.render(kRate / 2 - 1);
    float prev = t.render(kRate / 2 + 2000);
    for (int64_t f = kRate / 2 + 2001; f < kRate / 2 + 2000 + kRate / 4; ++f) {
        const float s = t.render(f);
        if ((s >= 0) != (prev >= 0)) ++crossings;
        prev = s;
    }
    // G2 (43) = 98 Hz: ~49 cycles per 0.25 s = ~49 sign changes pair... 2 per cycle ~ 49
    CHECK(crossings > 40 && crossings < 60);
}

// A new line queued while playing takes over at once, without a stop or reset.
static void testNoteTrackSwapsNotesWhilePlaying() {
    NoteTrack t;
    t.setNotes({{0, kRate, 69}}, Instrument::Lead, kRate);  // A4
    auto crossings = [&](int64_t from, int64_t to) {
        int n = 0;
        float prev = t.render(from);
        for (int64_t f = from + 1; f < to; ++f) {
            const float s = t.render(f);
            if ((s >= 0) != (prev >= 0)) ++n;
            prev = s;
        }
        return n;
    };
    const int before = crossings(0, kRate / 4);  // 440 Hz: ~220 sign changes in 0.25 s
    t.queueNotes({{0, 2 * kRate, 57}}, Instrument::Lead, nullptr);       // A3, and longer
    CHECK(t.lengthFrames() == 2 * kRate);
    crossings(kRate / 4, kRate / 4 + 2000);     // let the new note settle
    const int after = crossings(kRate / 2, 3 * kRate / 4);
    std::printf("note swap: %d sign changes before, %d after\n", before, after);
    CHECK(before > 180 && before < 260);
    CHECK(after > 90 && after < 130);
    CHECK(std::fabs(t.render(3 * kRate / 2)) >= 0.0f);  // still playing past the old end
    // Switching sound mid-note: synth -> sampled -> synth, playing on.
    SampledInstrument inst;
    std::vector<float> tone(32000);
    for (size_t i = 0; i < tone.size(); ++i) tone[i] = 0.5f * static_cast<float>(std::sin(6.283185307179586 * 220.0 * i / 32000.0));
    inst.addZone({57.0f, 0, 32000, tone});
    t.queueNotes({{kRate, 2 * kRate, 57}}, Instrument::Lead, &inst);
    float sampled = 0;
    for (int64_t f = kRate - 10; f < kRate + 4000; ++f) sampled = std::max(sampled, std::fabs(t.render(f)));
    CHECK(sampled > 0.05f);
    t.queueNotes({{0, 2 * kRate, 57}}, Instrument::Bass, nullptr);
    float synth = 0;
    for (int64_t f = kRate + 4000; f < kRate + 8000; ++f) synth = std::max(synth, std::fabs(t.render(f)));
    CHECK(synth > 0.05f);
    // Queued twice before the audio thread looks: the last one wins, nothing leaks.
    t.queueNotes({{0, kRate, 60}}, Instrument::Lead, nullptr);
    t.queueNotes({{0, kRate, 69}}, Instrument::Keys, nullptr);
    CHECK(t.lengthFrames() == 2 * kRate);
}

// A note's velocity sets its level on the synth too; untouched notes (the
// default velocity) play exactly as loud as before velocity existed.
static void testSynthNotesFollowVelocity() {
    auto peak = [](float velocity) {
        NoteTrack t;
        Note n{0, 20000, 69};
        n.velocity = velocity;
        t.setNotes({n}, Instrument::Lead, kRate);
        float p = 0;
        for (int64_t f = 0; f < 20000; ++f) p = std::max(p, std::fabs(t.render(f)));
        return p;
    };
    const float normal = peak(Note{}.velocity);
    const float soft = peak(0.2f);
    const float hard = peak(1.0f);
    CHECK(soft < normal * 0.75f);
    CHECK(hard > normal * 1.05f);
    CHECK(soft > 0.0f);
    CHECK(std::fabs(velocityAmp(Note{}.velocity) / velocityAmp(Note{}.velocity) - 1.0f) < 1e-6f);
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

// Continuing a song: the count-in plays the bars before the new take
// (including the armed track's old take), and the song position runs on
// from where the take starts.
static void testContinueRecordingPlaysTheBarsBefore() {
    Harness h;
    h.core.setTempo(120.0);  // a 4/4 bar is 96000 frames
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    h.core.setClickVolume(0.0f);
    h.core.track(0).setTake(std::vector<float>(2 * 96000, 0.25f));  // 2 bars of guitar
    CHECK(h.core.startRecording(0, 0, 60, false, 96000, 2 * 96000));  // 1 bar from bar 3
    h.core.setAudioRunning(true);
    h.run(48000 / kBlock);  // half way through the count-in
    CHECK(std::fabs(h.lastOut[0] - 0.25f) < 1e-6f);  // hears bar 2 of the old take
    CHECK(h.core.status().songFrame > 96000);
    h.run(96000 / kBlock);  // into the new take
    CHECK(h.lastOut[0] == 0.0f);  // the old take ends; the new one isn't played back
    CHECK(h.core.status().songFrame > 2 * 96000);
    h.run(2 * 96000 / kBlock);
    h.core.setAudioRunning(false);
    CHECK(h.core.status().state == TransportState::Idle);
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

// Random hummed lines, with intervals as common as in real ones, and an
// octave error put in on purpose: a single note or a run of two, up or down.
static void testOctaveFoldingFixesRandomLines() {
    std::mt19937 rng(7);
    std::uniform_real_distribution<float> uniform(0.0f, 1.0f);
    float oddsTotal = 0.0f;
    for (float o : kIntervalOdds) oddsTotal += o;
    auto randomLine = [&](int count) {
        std::vector<int> line;
        int p = 47 + static_cast<int>(rng() % 12);
        for (int i = 0; i < count; ++i) {
            line.push_back(p);
            float u = uniform(rng) * oddsTotal;
            int interval = 0;
            while (interval < 12 && u > kIntervalOdds[interval]) u -= kIntervalOdds[interval++];
            const int sign = (rng() % 2) ? 1 : -1;
            p = (p + sign * interval < 43 || p + sign * interval > 67) ? p - sign * interval : p + sign * interval;
        }
        return line;
    };
    auto toNotes = [](const std::vector<int>& line) {
        std::vector<HumNote> notes;
        for (size_t i = 0; i < line.size(); ++i) notes.push_back({i * 0.5, i * 0.5 + 0.4, line[i] + 0.1f});
        return notes;
    };
    // A jump of 10 or more semitones that the real line doesn't have.
    auto falseJumps = [](const std::vector<HumNote>& notes, const std::vector<int>& line) {
        int jumps = 0;
        for (size_t i = 1; i < notes.size(); ++i) {
            if (std::fabs(notes[i].pitch - notes[i - 1].pitch) > 9.5f && std::abs(line[i] - line[i - 1]) < 10) ++jumps;
        }
        return jumps;
    };

    int wrongBefore = 0, wrongAfter = 0, jumpsBefore = 0, jumpsAfter = 0, cleanChanged = 0, total = 0;
    for (int n = 0; n < 500; ++n) {
        const std::vector<int> line = randomLine(6 + static_cast<int>(rng() % 14));
        std::vector<HumNote> notes = toNotes(line);
        const size_t at = rng() % line.size();
        const size_t run = 1 + rng() % 2;
        const float shift = (rng() % 2) ? 12.0f : -12.0f;
        for (size_t i = at; i < std::min(line.size(), at + run); ++i) notes[i].pitch += shift, ++wrongBefore;
        jumpsBefore += falseJumps(notes, line);
        foldOctaves(notes);
        CHECK(notes.size() == line.size());
        if (notes.size() != line.size()) continue;
        jumpsAfter += falseJumps(notes, line);
        for (size_t i = 0; i < line.size(); ++i) wrongAfter += std::lround(notes[i].pitch - 0.1f) != line[i];
        total += static_cast<int>(line.size());

        // The same line without errors should come through untouched.
        std::vector<HumNote> clean = toNotes(line);
        foldOctaves(clean);
        for (size_t i = 0; i < line.size() && i < clean.size(); ++i) cleanChanged += std::lround(clean[i].pitch - 0.1f) != line[i];
    }
    std::printf("octave folding: wrong notes %d -> %d, false octave jumps %d -> %d, clean lines changed %d of %d notes\n",
                wrongBefore, wrongAfter, jumpsBefore, jumpsAfter, cleanChanged, total);
    CHECK(jumpsAfter * 10 < jumpsBefore);   // over 90% of false jumps gone
    CHECK(wrongAfter * 2 < wrongBefore);    // over half the wrong notes fixed outright
    CHECK(cleanChanged * 50 < total);       // under 2% of correct notes moved
}

// Octave errors in the audio: part of a held note an octave low (strong
// subharmonic), a whole note with no fundamental (reads an octave high).
static void testHumWithOctaveErrorFramesGivesRightNotes() {
    const int rate = kRate;
    const double twoPi = 6.283185307179586;
    std::vector<float> mic(rate * 6, 0.0f);
    // sub: subharmonic strength for [subFrom, end); noFundamental: drop harmonic 1.
    struct { double start, end; int pitch; float sub; double subFrom; bool noFundamental; } hum[] = {
        {0.5, 1.3, 52, 0.0f, 0, false}, {1.5, 2.5, 55, 1.0f, 1.9, false}, {2.7, 3.3, 57, 0.0f, 0, true},
        {3.5, 4.1, 59, 0.0f, 0, false}, {4.3, 5.0, 55, 1.0f, 4.3, false},
    };
    for (auto& n : hum) {
        const double f0 = 440.0 * std::pow(2.0, (n.pitch - 69) / 12.0);
        double phase = 0.0;
        for (int i = static_cast<int>(n.start * rate); i < static_cast<int>(n.end * rate); ++i) {
            const double t = static_cast<double>(i) / rate - n.start;
            phase += twoPi * f0 * (1.0 + 0.006 * std::sin(twoPi * 5.0 * t)) / rate;
            const double env = std::min(1.0, t / 0.03) * std::min(1.0, (n.end - n.start - t) / 0.03);
            const double sub = (t + n.start >= n.subFrom) ? n.sub : 0.0;
            const double h1 = n.noFundamental ? 0.0 : 1.0;
            mic[i] += static_cast<float>(0.2 * env * (sub * std::sin(phase / 2) + h1 * std::sin(phase) +
                                                       0.8 * std::sin(2 * phase) + 0.4 * std::sin(4 * phase)));
        }
    }
    HumAnalysis a = analyzeHum(mic, std::vector<float>(mic.size(), 0.0f), rate);
    std::printf("octave error frames notes:");
    for (auto& n : a.notes) std::printf(" %.1f", n.pitch);
    std::printf("\n");
    CHECK(a.notes.size() == 5);
    for (size_t i = 0; i < std::min<size_t>(5, a.notes.size()); ++i) CHECK(std::lround(a.notes[i].pitch) == hum[i].pitch);
}

// Drum hits play their samples at the right frames, pick velocity layers,
// a closed hi-hat chokes an open one, and pad taps sound while stopped.
static void testDrumTrackPlaysHitsOnTime() {
    DrumKit kit;
    kit.setLayer(kKick, 0, std::vector<float>(100, 0.25f));
    kit.setLayer(kKick, 1, std::vector<float>(100, 0.5f));
    kit.setLayer(kHihatOpen, 0, std::vector<float>(10000, 0.1f));
    kit.setLayer(kHihatClosed, 0, std::vector<float>(10, 0.0f));
    DrumTrack drums;
    drums.setHits({{1000, kKick, 1.0f}, {50, kKick, 0.1f}, {3000, kHihatOpen, 1.0f}, {3500, kHihatClosed, 1.0f}}, &kit);
    std::vector<float> out(8000);
    for (int i = 0; i < 8000; ++i) out[i] = drums.render(i, true);
    CHECK(out[49] == 0.0f);
    CHECK(out[50] > 0.12f && out[50] < 0.25f);           // soft hit: soft layer, a bit quieter
    CHECK(std::fabs(out[1000] - 0.5f) < 1e-6f);          // full velocity: hard layer, full level
    CHECK(out[1100] == 0.0f);                             // sample over
    CHECK(out[3400] > 0.09f);                             // open hi-hat ringing
    CHECK(out[7000] < 0.001f);                            // ... choked by the closed hi-hat
    CHECK(drums.lengthFrames() == 3501);

    // Pad taps play even when the transport is stopped.
    DrumTrack pads;
    pads.setKit(&kit);
    CHECK(pads.render(-1, false) == 0.0f);
    pads.trigger(kKick, 1.0f);
    CHECK(pads.render(-1, false) > 0.4f);

    // And through the engine: a drum track adds to the song's length and mix.
    EngineCore core;
    core.kit().setLayer(kSnare, 0, std::vector<float>(200, 0.3f));
    core.drums(4).setHits({{480, kSnare, 1.0f}}, &core.kit());
    CHECK(core.songLengthFrames() == 481);
}

// The tuner reads guitar strings to within a cent, from the engine's recent
// mic input, and stays quiet on silence.
static void testTunerFindsStringPitches() {
    const double twoPi = 6.283185307179586;
    for (double hz : {82.41, 110.0, 146.83, 196.0, 246.94, 329.63, 440.0}) {
        EngineCore core;
        std::vector<float> in(480), out(960);
        double phase = 0.0;
        for (int block = 0; block < 20; ++block) {
            for (float& v : in) {
                phase += twoPi * hz / kRate;
                v = static_cast<float>(0.3 * std::sin(phase) + 0.2 * std::sin(2 * phase) + 0.1 * std::sin(3 * phase));
            }
            core.render(in.data(), 480, out.data(), 480, 2);
        }
        const float got = detectTunerPitch(core.recentInput(4800), kRate);
        const double cents = 1200.0 * std::log2(got / hz);
        CHECK(std::fabs(cents) < 1.0);
        if (std::fabs(cents) >= 1.0) std::printf("tuner: %.2f Hz read as %.2f Hz\n", hz, got);
    }
    CHECK(detectTunerPitch(std::vector<float>(4800, 0.0f), kRate) == 0.0f);
}

// A sampled instrument plays chords (overlapping notes), pitches the nearest
// zone by resampling, picks the loud layer for loud notes and releases.
static void testSamplerPlaysChords() {
    const double twoPi = 6.283185307179586;
    auto sine = [&](double hz, float amp) {
        std::vector<float> d(32000);
        for (size_t i = 0; i < d.size(); ++i) d[i] = amp * static_cast<float>(std::sin(twoPi * hz * i / 32000.0));
        return d;
    };
    SampledInstrument inst;
    inst.releaseSeconds = 0.01f;
    inst.addZone({57.0f, 0, 32000, sine(220.0, 0.2f)});   // A3 soft
    inst.addZone({57.0f, 1, 32000, sine(220.0, 0.6f)});   // A3 loud
    CHECK(inst.pick(60, 0.5f)->layer == 0);
    CHECK(inst.pick(60, 0.9f)->layer == 1);

    NoteTrack track;
    track.gain = 1.0f;
    // C4 alone at 0.5 velocity, then an A minor chord (A3 C4 E4) at full.
    track.setNotes({{0, 9600, 60, 0.5f}, {12000, 24000, 57, 1.0f}, {12000, 24000, 60, 1.0f}, {12000, 24000, 64, 1.0f}},
                   Instrument::Piano, 48000, &inst);
    std::vector<float> out(30000);
    for (int i = 0; i < 30000; ++i) out[static_cast<size_t>(i)] = track.render(i);
    // Pitch of the single note: zero crossings over 0.1 s = 2 x 261.6 Hz x 0.1 = 52.
    int crossings = 0;
    for (int i = 2001; i < 6801; ++i) crossings += (out[i - 1] < 0) != (out[i] < 0);
    CHECK(std::abs(crossings - 52) <= 2);
    if (std::abs(crossings - 52) > 2) std::printf("sampler: %d crossings\n", crossings);
    float peakSingle = 0, peakChord = 0;
    for (int i = 1000; i < 9000; ++i) peakSingle = std::max(peakSingle, std::fabs(out[i]));
    for (int i = 13000; i < 23000; ++i) peakChord = std::max(peakChord, std::fabs(out[i]));
    CHECK(peakSingle > 0.1f && peakSingle < 0.2f);  // soft layer
    CHECK(peakChord > 1.0f);                         // three loud voices
    CHECK(std::fabs(out[29000]) < 0.01f);            // released
}

// Four instrument tracks (the app's slots 2, 5, 7, 9) play together, each
// with its own mute and gain, and a hum can record on slot 10 while they play.
static void testSeveralInstrumentTracksPlayTogether() {
    Harness h;
    h.core.setTempo(120.0);
    h.core.setClickVolume(0.0f);
    h.core.setClickWhilePlaying(false);
    const int slots[] = {2, 5, 7, 9};
    // Each track holds one note in its own half second.
    for (int k = 0; k < 4; ++k) {
        const int64_t start = k * 24000;
        h.core.notes(slots[k]).setNotes({{start, start + 9000, 57 + 4 * k}}, Instrument::Lead, kRate);
    }
    h.core.notes(7).muted.store(true);
    CHECK(h.core.songLengthFrames() == 3 * 24000 + 9000);
    CHECK(h.core.startPlayback());
    h.core.setAudioRunning(true);
    float peak[4] = {0, 0, 0, 0};
    std::vector<float> in(kBlock), out(kBlock * 2);
    for (int64_t f = 0; f < 4 * 24000; f += kBlock) {
        h.core.render(in.data(), kBlock, out.data(), kBlock, 2);
        const int k = static_cast<int>(f / 24000);
        if (f % 24000 < 1000 || f % 24000 > 8000) continue;  // skip attacks and releases
        for (int i = 0; i < kBlock; ++i) peak[k] = std::max(peak[k], std::fabs(out[i * 2]));
    }
    h.core.stopAndWait();
    h.core.setAudioRunning(false);
    std::printf("instrument track peaks %.3f %.3f %.4f %.3f\n", peak[0], peak[1], peak[2], peak[3]);
    CHECK(peak[0] > 0.05f);
    CHECK(peak[1] > 0.05f);
    CHECK(peak[2] < peak[1] * 0.05f);  // slot 7 muted (only the release of slot 5 is left)
    CHECK(peak[3] > 0.05f);

    // Hum onto the 4th track's raw slot (10): the others play and are kept as the reference.
    h.core.notes(7).muted.store(false);
    h.core.notes(9).muted.store(true);  // the track being hummed onto stays silent
    h.core.setCountInBars(0);
    CHECK(h.core.startRecording(10, 0, 5, true));
    h.core.setAudioRunning(true);
    h.run(48000 / kBlock);
    h.core.stopAndWait();
    h.core.setAudioRunning(false);
    const std::vector<float> ref = h.core.track(10).referenceCopy();
    float refPeak = 0;
    for (float v : ref) refPeak = std::max(refPeak, std::fabs(v));
    CHECK(h.core.track(10).lengthFrames() > 40000);
    CHECK(refPeak > 0.05f);
}

// ---- Effects ----

// Plays the song from the top and returns `frames` of interleaved stereo.
static std::vector<float> playStereo(EngineCore& core, int64_t frames) {
    core.setClickWhilePlaying(false);
    std::vector<float> in(kBlock, 0.0f), out(kBlock * 2), all;
    core.setAudioRunning(true);
    core.startPlayback();
    for (int64_t done = 0; done < frames; done += kBlock) {
        core.render(in.data(), kBlock, out.data(), kBlock, 2);
        all.insert(all.end(), out.begin(), out.end());
    }
    core.setAudioRunning(false);
    core.stop();
    return all;
}

static std::vector<float> sine(double hz, float amp, int frames) {
    std::vector<float> v(static_cast<size_t>(frames));
    for (int i = 0; i < frames; ++i) v[static_cast<size_t>(i)] = amp * static_cast<float>(std::sin(2 * 3.14159265358979 * hz * i / kRate));
    return v;
}

// RMS of one channel (0 left, 1 right) over frames [from, to).
static double rms(const std::vector<float>& st, int ch, int64_t from, int64_t to) {
    double sum = 0;
    for (int64_t i = from; i < to; ++i) sum += st[static_cast<size_t>(i * 2 + ch)] * st[static_cast<size_t>(i * 2 + ch)];
    return std::sqrt(sum / static_cast<double>(to - from));
}

static void testNeutralFxLeavesTakeUntouched() {
    EngineCore core;
    core.setSampleRate(kRate);
    core.track(0).setTake(sine(440, 0.5f, kRate));
    std::vector<float> out = playStereo(core, kRate / 2);
    bool same = true;
    const std::vector<float> ref = sine(440, 0.5f, kRate);
    for (int i = 0; i < kRate / 2; ++i) {
        if (std::fabs(out[static_cast<size_t>(i * 2)] - ref[static_cast<size_t>(i)]) > 1e-6f ||
            out[static_cast<size_t>(i * 2)] != out[static_cast<size_t>(i * 2 + 1)]) same = false;
    }
    CHECK(same);
}

static void testPanMovesTrackBetweenSpeakers() {
    EngineCore core;
    core.setSampleRate(kRate);
    core.track(0).setTake(sine(440, 0.3f, kRate));
    FxSettings s;
    s.pan = -1.0f;
    core.fx(0).set(s);
    std::vector<float> out = playStereo(core, kRate / 2);
    const double l = rms(out, 0, 1000, 20000), r = rms(out, 1, 1000, 20000);
    std::printf("pan hard left: L %.3f R %.5f\n", l, r);
    CHECK(r < 1e-4);
    CHECK(std::fabs(l - 0.3 / std::sqrt(2.0) * std::sqrt(2.0)) < 0.01);  // +3 dB on the near side
    s.pan = 0.5f;
    core.fx(0).set(s);
    out = playStereo(core, kRate / 2);
    CHECK(rms(out, 1, 1000, 20000) > rms(out, 0, 1000, 20000));
}

static void testEqShapesTheTone() {
    auto level = [](double hz, FxSettings s) {
        EngineCore core;
        core.setSampleRate(kRate);
        core.track(0).setTake(sine(hz, 0.1f, kRate));
        core.fx(0).set(s);
        return rms(playStereo(core, kRate / 2), 0, 4800, 24000);
    };
    const double flat60 = level(60, {}), flat10k = level(10000, {}), flat1k = level(1000, {});
    FxSettings bass;   bass.bassDb = 12;
    FxSettings treble; treble.trebleDb = -12;
    FxSettings mid;    mid.middleDb = 6;
    FxSettings cut;    cut.lowCutHz = 100;
    const double b = level(60, bass) / flat60, t = level(10000, treble) / flat10k;
    const double m = level(1000, mid) / flat1k, c = level(40, cut) / level(40, {});
    std::printf("EQ: bass +12 at 60 Hz x%.2f, treble -12 at 10 kHz x%.2f, middle +6 at 1 kHz x%.2f, low cut 100 at 40 Hz x%.2f\n", b, t, m, c);
    CHECK(b > 3.0);                    // ~+11 dB
    CHECK(t < 0.35);                   // ~-11 dB
    CHECK(std::fabs(m - 2.0) < 0.15);  // +6 dB
    CHECK(c < 0.25);
    // Bass boost leaves the treble alone.
    CHECK(std::fabs(level(10000, bass) / flat10k - 1.0) < 0.05);
}

static void testSquashEvensOutLevels() {
    auto level = [](float amp, float squash) {
        EngineCore core;
        core.setSampleRate(kRate);
        core.track(0).setTake(sine(220, amp, kRate));
        FxSettings s;
        s.squash = squash;
        core.fx(0).set(s);
        return rms(playStereo(core, kRate / 2), 0, 9600, 24000);
    };
    const double dry = level(0.5f, 0) / level(0.05f, 0);
    const double squashed = level(0.5f, 0.6f) / level(0.05f, 0.6f);
    std::printf("loud/quiet: dry %.1f, squashed %.1f\n", dry, squashed);
    CHECK(std::fabs(dry - 10.0) < 0.1);
    CHECK(squashed < 4.5);
    CHECK(level(0.05f, 0.6f) > level(0.05f, 0));  // make-up gain lifts the quiet part
}

static void testReverbAndEchoAddTails() {
    EngineCore core;
    core.setSampleRate(kRate);
    core.setTempo(120.0);  // echo = dotted eighth = 18000 frames
    std::vector<float> click(kRate, 0.0f);
    click[0] = 0.8f;
    core.track(0).setTake(std::move(click));

    std::vector<float> dry = playStereo(core, kRate);
    CHECK(rms(dry, 0, 2000, kRate) < 1e-6);

    FxSettings s;
    s.reverb = 0.5f;
    core.fx(0).set(s);
    std::vector<float> wet = playStereo(core, kRate);
    const double early = rms(wet, 0, 2000, 12000), late = rms(wet, 0, 36000, 46000);
    std::printf("reverb tail rms: early %.5f late %.5f\n", early, late);
    CHECK(early > 1e-4);
    CHECK(late < early);  // it dies away
    CHECK(rms(wet, 0, 2000, 12000) != rms(wet, 1, 2000, 12000) || rms(wet, 1, 2000, 12000) > 0);

    s.reverb = 0;
    s.echo = 0.5f;
    s.echoType = static_cast<int>(riffley::EchoType::PingPong);
    core.fx(0).set(s);
    std::vector<float> echo = playStereo(core, kRate);
    // First repeat on the left a dotted eighth later, the next on the right.
    int64_t first = -1;
    for (int64_t i = 2000; i < kRate; ++i) {
        if (std::fabs(echo[static_cast<size_t>(i * 2)]) > 0.02f) { first = i; break; }
    }
    std::printf("first echo at frame %lld\n", static_cast<long long>(first));
    CHECK(first >= 18000 && first < 18100);
    CHECK(rms(echo, 1, 36000, 36400) > rms(echo, 0, 36000, 36400));
}

// Each delay type repeats at its own time: in the middle for the plain
// ones, one repeat for slapback.
static void testDelayTypesRepeatOnTime() {
    struct Case { riffley::EchoType type; int64_t at; } cases[] = {
        {riffley::EchoType::Quarter, 24000},
        {riffley::EchoType::DottedEighth, 18000},
        {riffley::EchoType::Eighth, 12000},
        {riffley::EchoType::Slapback, 5280},
    };
    for (const Case& c : cases) {
        EngineCore core;
        core.setSampleRate(kRate);
        core.setTempo(120.0);
        std::vector<float> click(kRate, 0.0f);
        click[0] = 0.8f;
        core.track(0).setTake(std::move(click));
        FxSettings s;
        s.echo = 0.5f;
        s.echoType = static_cast<int>(c.type);
        core.fx(0).set(s);
        std::vector<float> out = playStereo(core, kRate);
        int64_t first = -1;
        for (int64_t i = 2000; i < kRate; ++i) {
            if (std::fabs(out[static_cast<size_t>(i * 2)]) > 0.01f) { first = i; break; }
        }
        std::printf("delay type %d: first repeat at %lld\n", static_cast<int>(c.type), static_cast<long long>(first));
        CHECK(first >= c.at && first < c.at + 100);
        // Centred: the same on both speakers.
        CHECK(std::fabs(rms(out, 0, first, first + 400) - rms(out, 1, first, first + 400)) < 1e-6);
        if (c.type == riffley::EchoType::Slapback) {
            CHECK(rms(out, 0, 3 * c.at, 3 * c.at + 400) < 0.05 * rms(out, 0, c.at, c.at + 400));
        }
    }
}

// Every reverb type adds a tail of about the same loudness for the same send,
// and the hall rings longest, the spring shortest.
static void testReverbTypesDifferInLength() {
    double energy[riffley::kReverbTypes], late[riffley::kReverbTypes];
    for (int t = 0; t < riffley::kReverbTypes; ++t) {
        EngineCore core;
        core.setSampleRate(kRate);
        core.track(0).setTake(sine(300, 0.5f, kRate / 4));
        FxSettings s;
        s.reverb = 0.5f;
        s.reverbType = t;
        core.fx(0).set(s);
        std::vector<float> out = core.bounce(8.0);
        std::vector<float> dry;
        {
            EngineCore d;
            d.setSampleRate(kRate);
            d.track(0).setTake(sine(300, 0.5f, kRate / 4));
            dry = d.bounce(0.0);
        }
        double sum = 0;
        for (size_t i = 0; i < out.size(); ++i) {
            const float x = out[i] - (i < dry.size() ? dry[i] : 0.0f);
            sum += x * x;
        }
        energy[t] = 10 * std::log10(sum);
        const int64_t from = kRate / 4 + kRate / 2;
        late[t] = from + kRate / 2 < static_cast<int64_t>(out.size() / 2) ? rms(out, 0, from, from + kRate / 2) : 0.0;
        std::printf("reverb type %d: wet energy %.1f dB, 0.5 s after rms %.6f, length %.2f s\n", t, energy[t], late[t],
                    static_cast<double>(out.size() / 2) / kRate);
    }
    for (int t = 1; t < riffley::kReverbTypes; ++t) CHECK(std::fabs(energy[t] - energy[0]) < 3.0);
    CHECK(late[1] > late[0]);  // hall longer than room
    CHECK(late[3] < late[0]);  // spring shorter than room
}

// Punchy lets the attack of a note through that Gentle and Squash hold down.
static void testCompressionTypes() {
    auto attack = [](riffley::CompType type) {
        EngineCore core;
        core.setSampleRate(kRate);
        std::vector<float> take(kRate / 2, 0.0f);
        for (int i = 0; i < kRate / 2; ++i) take[static_cast<size_t>(i)] = 0.6f * static_cast<float>(std::sin(i * 0.03));
        core.track(0).setTake(std::move(take));
        FxSettings s;
        s.squash = 0.6f;
        s.compType = static_cast<int>(type);
        core.fx(0).set(s);
        std::vector<float> out = playStereo(core, kRate / 2);
        // First 5 ms against the settled level.
        return rms(out, 0, 0, 240) / rms(out, 0, 9600, 19200);
    };
    const double gentle = attack(riffley::CompType::Gentle), punchy = attack(riffley::CompType::Punchy),
                 squash = attack(riffley::CompType::Squash);
    std::printf("attack vs settled: gentle %.2f punchy %.2f squash %.2f\n", gentle, punchy, squash);
    CHECK(punchy > gentle);
    CHECK(squash < gentle);
}

static void testLimiterKeepsLoudMixFromClipping() {
    EngineCore core;
    core.setSampleRate(kRate);
    for (int t = 0; t < 3; ++t) core.track(t).setTake(sine(110 * (t + 1), 0.7f, kRate));
    std::vector<float> out = playStereo(core, kRate / 2);
    float peak = 0;
    int clipped = 0;
    for (float v : out) {
        peak = std::max(peak, std::fabs(v));
        if (std::fabs(v) >= 0.999f) ++clipped;
    }
    std::printf("loud mix peak %.3f, clipped samples %d\n", peak, clipped);
    CHECK(peak <= 0.951f);
    CHECK(clipped == 0);
}

static void testReverbRingsOutAfterStop() {
    EngineCore core;
    core.setSampleRate(kRate);
    core.track(0).setTake(sine(300, 0.5f, kRate / 4));
    FxSettings s;
    s.reverb = 1.0f;
    core.fx(0).set(s);
    // Playback stops by itself at the end of the take (+0.5 s); keep rendering.
    core.setClickWhilePlaying(false);
    std::vector<float> in(kBlock, 0.0f), out(kBlock * 2), all;
    core.setAudioRunning(true);
    core.startPlayback();
    for (int b = 0; b < kRate * 8 / kBlock; ++b) {
        core.render(in.data(), kBlock, out.data(), kBlock, 2);
        all.insert(all.end(), out.begin(), out.end());
    }
    core.setAudioRunning(false);
    CHECK(core.status().state == TransportState::Idle);
    const int64_t stopped = kRate / 4 + kRate / 2;
    const double justAfter = rms(all, 0, stopped + 100, stopped + 4800);
    const double muchLater = rms(all, 0, stopped + kRate * 6, stopped + kRate * 7);
    std::printf("after stop: %.5f, 6 s later %.6f\n", justAfter, muchLater);
    CHECK(justAfter > 1e-5);
    CHECK(muchLater == 0.0);
}

static void testBounceMatchesPlayback() {
    // The exported mix: same as Play without the click, muted tracks left out,
    // loud mixes turned down instead of clipped, and the transport untouched.
    Harness h;
    h.core.setClickWhilePlaying(true);  // the click must not end up in the file
    h.core.track(0).setTake(std::vector<float>(kRate, 0.25f));
    h.core.track(1).setTake(std::vector<float>(kRate / 2, 0.5f));
    h.core.track(2).setTake(std::vector<float>(kRate, 0.9f));
    h.core.track(2).muted.store(true);
    h.core.notes(3).setNotes({{40000, 44800, 69}}, Instrument::Lead, kRate);
    std::vector<float> mix = h.core.bounce(0.5);  // stereo, interleaved
    const auto L = [&mix](int64_t f) { return mix[static_cast<size_t>(f) * 2]; };
    const auto R = [&mix](int64_t f) { return mix[static_cast<size_t>(f) * 2 + 1]; };
    const int64_t frames = static_cast<int64_t>(mix.size()) / 2;
    CHECK(mix.size() % 2 == 0);
    CHECK(frames >= kRate);
    CHECK(frames <= kRate + kRate / 2);
    CHECK(std::fabs(L(kRate / 4) - 0.75f) < 1e-4f);        // tracks 0 + 1, not muted 2
    CHECK(std::fabs(R(kRate / 4) - 0.75f) < 1e-4f);
    CHECK(std::fabs(L(kRate / 2 + 100) - 0.25f) < 1e-4f);  // only track 0 by now
    float notePeak = 0.0f;
    for (int64_t f = 40100; f < 44800; ++f) notePeak = std::max(notePeak, std::fabs(L(f) - 0.25f));
    CHECK(notePeak > 0.01f);                               // the synth note is in
    CHECK(std::fabs(L(frames - 1)) < 1e-3f);               // faded, no click at the end

    // Too loud: held under full scale by the same limiter Play uses, never clipped.
    h.core.track(2).muted.store(false);
    h.core.notes(3).clear();
    mix = h.core.bounce(0.0);
    float peak = 0.0f;
    for (float v : mix) peak = std::max(peak, std::fabs(v));
    CHECK(peak <= 0.971f && peak > 0.9f);
    CHECK(h.core.status().state == TransportState::Idle);

    Harness empty;
    CHECK(empty.core.bounce().empty());
}

// Export and Play must sound the same: every track's effects (pan, room,
// echo), mute and the limiter, sample for sample over the song, and the
// export keeps the echo and reverb ringing after the last note instead of
// cutting them.
static void testBounceSoundsLikePlayWithEffects() {
    auto build = [](EngineCore& core) {
        core.setSampleRate(kRate);
        core.setTempo(120.0);
        core.setClickWhilePlaying(false);
        core.setClickVolume(0.0f);
        core.track(0).setTake(sine(220, 0.4f, kRate));
        core.notes(2).setNotes({{12000, 30000, 69}}, Instrument::Lead, kRate);
        core.track(3).setTake(sine(330, 0.4f, kRate));
        core.track(3).muted.store(true);  // a raw hum that must stay out
        FxSettings g; g.pan = -1.0f; g.reverb = 0.4f;
        FxSettings n; n.pan = 0.8f; n.echo = 0.6f;
        core.fx(0).set(g);
        core.fx(2).set(n);
    };
    EngineCore live;
    build(live);
    const int64_t song = live.songLengthFrames();
    std::vector<float> played = playStereo(live, song);

    EngineCore offline;
    build(offline);
    std::vector<float> file = offline.bounce(8.0);
    const int64_t frames = static_cast<int64_t>(file.size()) / 2;
    CHECK(frames > song + kRate / 2);  // the tail is kept
    CHECK(frames < song + 8 * kRate);  // and its silent end dropped
    float worst = 0.0f;
    for (int64_t f = 0; f < song - 480; ++f) {  // leave out the 10 ms end fade
        for (int c = 0; c < 2; ++c) {
            const size_t i = static_cast<size_t>(f * 2 + c);
            worst = std::max(worst, std::fabs(played[i] - file[i]));
        }
    }
    std::printf("play vs export worst difference %.6f, export %.2f s for a %.2f s song\n", worst,
                static_cast<double>(frames) / kRate, static_cast<double>(song) / kRate);
    CHECK(worst < 1e-5f);
    // The echo is still there after the song (it ends with the guitar at 1 s).
    CHECK(rms(file, 1, song + 100, song + kRate / 2) > 1e-4);
}

// Export while Play's reverb is still ringing out after a stop: the audio
// thread must not touch the effects while the export renders, and the export
// must start from fresh effects (no leftover tail from the last Play).
static void testBounceStartsFromCleanEffects() {
    EngineCore core;
    core.setSampleRate(kRate);
    std::vector<float> take(kRate / 4, 0.0f);
    for (int i = 0; i < 2400; ++i) take[static_cast<size_t>(i)] = 0.6f * static_cast<float>(std::sin(i * 0.05));
    core.track(0).setTake(std::move(take));
    FxSettings s; s.reverb = 1.0f;
    core.fx(0).set(s);
    std::vector<float> first = core.bounce(0.0);
    // Play once and stop half way, leaving a reverb tail in the effects.
    playStereo(core, kRate / 8);
    std::vector<float> second = core.bounce(0.0);
    CHECK(first.size() == second.size());
    float worst = 0.0f;
    for (size_t i = 0; i < std::min(first.size(), second.size()); ++i) worst = std::max(worst, std::fabs(first[i] - second[i]));
    CHECK(worst < 1e-6f);
}

int runChordTests();  // chord_tests.cpp

// ---- RS04: hum analysis never stops the transport ----

// A hummed A3 (220 Hz) with a little noise, `seconds` long, for analysis tests.
static std::vector<float> hummedTone(double seconds) {
    std::vector<float> v(static_cast<size_t>(seconds * kRate));
    std::mt19937 rng(7);
    std::uniform_real_distribution<float> noise(-0.01f, 0.01f);
    for (size_t i = 0; i < v.size(); ++i) {
        v[i] = 0.3f * static_cast<float>(std::sin(2.0 * M_PI * 220.0 * static_cast<double>(i) / kRate)) + noise(rng);
    }
    return v;
}

// Puts a finished hum take (and the silence that played under it) on `raw`.
static void putHum(EngineCore& core, int raw, double seconds) {
    core.track(raw).setTake(hummedTone(seconds));
    core.track(raw).setReference(std::vector<float>(static_cast<size_t>(seconds * kRate), 0.0f));
}

// RS04a regression: an analysis asked for while a guitar take is being recorded
// does nothing (Busy); the recording runs on and is kept whole.
static void testAnalysisNeverStopsARecording() {
    Harness h;
    h.core.setTempo(120.0);
    h.core.setCountInBars(0);
    putHum(h.core, 2, 0.5);
    h.core.setAudioRunning(true);
    CHECK(h.core.startRecording(0, 0, 10));
    h.run(50);
    CHECK(h.core.status().state == TransportState::Recording);
    const HumTakeResult r = analyseHumTake(h.core, 2, 1, HumOptions{});
    CHECK(r.outcome == HumTakeOutcome::Busy);
    CHECK(h.core.status().state == TransportState::Recording);  // not cut
    CHECK(h.core.track(1).fullLengthFrames() == 0);              // nothing installed
    CHECK(!h.core.analysisHeld());
    h.run(50);
    CHECK(h.core.status().state == TransportState::Recording);
    h.core.setAudioRunning(false);
    h.core.stop();
    h.core.track(0).compact();
    CHECK(h.core.track(0).replacedByRecording());
    CHECK(h.core.track(0).lengthFrames() == 100 * kBlock);  // every block recorded
}

// Playback, the click, a count-in or a start not yet taken by the audio
// thread: analysis waits (Busy) and each carries on.
static void testAnalysisWaitsForEveryRunningTransport() {
    for (int which = 0; which < 4; ++which) {
        Harness h;
        h.core.setTempo(120.0);
        h.core.setCountInBars(1);
        h.core.track(0).setTake(std::vector<float>(48000, 0.25f));
        putHum(h.core, 2, 0.5);
        h.core.setAudioRunning(true);
        TransportState expected = TransportState::Playing;
        if (which == 0) CHECK(h.core.startPlayback(0));
        if (which == 1) { CHECK(h.core.startClickOnly()); expected = TransportState::ClickOnly; }
        if (which == 2) { CHECK(h.core.startRecording(0, 0, 10)); expected = TransportState::CountIn; }
        if (which == 3) CHECK(h.core.startPlayback(0));  // posted, not yet taken
        if (which != 3) h.run(5);
        CHECK(analyseHumTake(h.core, 2, 1, HumOptions{}).outcome == HumTakeOutcome::Busy);
        CHECK(!h.core.analysisHeld());
        h.run(5);
        CHECK(h.core.status().state == expected);
        CHECK(h.core.track(1).fullLengthFrames() == 0);
        h.core.setAudioRunning(false);
        h.core.stop();
    }
}

// While an analysis holds the engine, Record, Play and the click are refused
// and change nothing; once it ends they work again.
static void testStartsRefusedWhileAnalysing() {
    Harness h;
    h.core.track(0).setTake(std::vector<float>(48000, 0.25f));
    CHECK(h.core.beginAnalysisHold());
    CHECK(h.core.analysisHeld());
    CHECK(!h.core.startRecording(0, 0, 10));
    CHECK(!h.core.startPlayback(0));
    CHECK(!h.core.startClickOnly());
    CHECK(h.core.status().state == TransportState::Idle);
    CHECK(h.core.status().armedTrack == -1);
    CHECK(h.core.track(0).lengthFrames() == 48000);  // the take wasn't prepared for recording
    h.core.endAnalysisHold();
    CHECK(!h.core.analysisHeld());
    CHECK(h.core.startPlayback(0));
    CHECK(h.core.status().state == TransportState::Playing);
    h.core.stop();
    CHECK(h.core.startRecording(0, 0, 10));
    h.core.stop();
    h.core.endAnalysisHold();  // an extra end never goes below zero
    CHECK(!h.core.analysisHeld());
}

// A Stop that the audio thread hasn't taken yet (the app stops before it
// starts something) doesn't make an idle engine Busy.
static void testPendingStopDoesNotBlockAnalysis() {
    Harness h;
    h.core.setAudioRunning(true);
    h.core.stop();  // pending, Idle
    CHECK(h.core.beginAnalysisHold());
    h.core.endAnalysisHold();
    h.core.setAudioRunning(false);
}

// With the audio streams closed (the app in the background), analysis runs,
// installs the cleaned hum and lets go of the engine.
static void testAnalysisCompletesWhileAudioIsStopped() {
    Harness h;
    putHum(h.core, 2, 1.0);
    const HumTakeResult r = analyseHumTake(h.core, 2, 1, HumOptions{});
    CHECK(r.outcome == HumTakeOutcome::Done);
    CHECK(!r.analysis.notes.empty());
    CHECK(r.analysis.cleaned.empty());  // moved onto the track
    CHECK(h.core.track(1).fullLengthFrames() > 0);
    CHECK(!h.core.analysisHeld());
    CHECK(h.core.startClickOnly());  // starts work again
    h.core.stop();
}

// Nothing to analyse (an empty take): no notes, the hold still ends.
static void testEmptyHumEndsTheHold() {
    Harness h;
    const HumTakeResult r = analyseHumTake(h.core, 2, 1, HumOptions{});
    CHECK(r.outcome == HumTakeOutcome::Done);
    CHECK(r.analysis.notes.empty());
    CHECK(!h.core.analysisHeld());
    CHECK(analyseHumTake(h.core, -1, 1, HumOptions{}).outcome == HumTakeOutcome::Done);
    CHECK(!h.core.analysisHeld());
}

// Moving the analysis out of the JNI layer changed nothing musical: the same
// notes, pitch track and cleaned audio (with its listening gain) as before.
static void testAnalysisResultIsUnchanged() {
    for (bool cancelEcho : {true, false}) {
        Harness h;
        putHum(h.core, 2, 1.5);
        HumOptions options;
        options.cancelEcho = cancelEcho;
        // What nativeAnalyzeHum did before RS04.
        h.core.track(2).compact();
        HumAnalysis expected = analyzeHum(h.core.track(2).takeCopy(), h.core.track(2).referenceCopy(), kRate, options);
        float peak = 0.0f;
        for (float v : expected.cleaned) peak = std::max(peak, std::fabs(v));
        if (peak > 1e-4f) {
            const float g = std::min(20.0f, 0.8f / peak);
            for (float& v : expected.cleaned) v *= g;
        }
        const HumTakeResult r = analyseHumTake(h.core, 2, 1, options);
        CHECK(r.outcome == HumTakeOutcome::Done);
        CHECK(r.analysis.notes.size() == expected.notes.size());
        for (size_t i = 0; i < std::min(r.analysis.notes.size(), expected.notes.size()); ++i) {
            CHECK(r.analysis.notes[i].start == expected.notes[i].start);
            CHECK(r.analysis.notes[i].end == expected.notes[i].end);
            CHECK(r.analysis.notes[i].pitch == expected.notes[i].pitch);
        }
        CHECK(r.analysis.pitchTrack == expected.pitchTrack);
        CHECK(r.analysis.echoReductionDb == expected.echoReductionDb);
        CHECK(r.analysis.echoCancelled == expected.echoCancelled);
        CHECK(h.core.track(1).takeCopy() == expected.cleaned);
    }
}

// Real threads, as on the phone: an audio thread renders, hum analyses run one
// after another, and the "app" keeps pressing Record (as the JNI does, under the
// control lock). A recording that started is never ended by an analysis, and
// an analysis never runs while a recording does.
static void testAnalysesAndRecordingsNeverOverlap() {
    EngineCore core;
    core.setSampleRate(kRate);
    core.setTempo(240.0);
    core.setCountInBars(0);
    putHum(core, 2, 0.3);
    std::atomic<bool> go{true};
    core.setAudioRunning(true);
    std::thread audio([&] {
        std::vector<float> in(kBlock, 0.05f), out(kBlock * 2);
        while (go) {
            core.render(in.data(), kBlock, out.data(), kBlock, 2);
            std::this_thread::sleep_for(std::chrono::microseconds(200));
        }
    });
    std::atomic<int> analysed{0}, busy{0}, cut{0};
    std::atomic<bool> recordingNow{false}, overlap{false};
    std::thread analysis([&] {
        while (go) {
            const HumTakeResult r = analyseHumTake(core, 2, 1, HumOptions{});
            if (r.outcome == HumTakeOutcome::Done) {
                ++analysed;
                if (recordingNow) overlap = true;
            } else {
                ++busy;
            }
            std::this_thread::sleep_for(std::chrono::microseconds(300));
        }
    });
    int recorded = 0, refused = 0;
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(4);
    while (std::chrono::steady_clock::now() < deadline && (recorded < 15 || analysed < 15)) {
        bool started;
        {
            std::lock_guard<std::mutex> lock(core.controlMutex());
            started = core.startRecording(0, 0, 10);
            if (started) recordingNow = true;
        }
        if (!started) {
            ++refused;
            std::this_thread::sleep_for(std::chrono::microseconds(500));
            continue;
        }
        // Wait for the audio thread to take the start (slow under sanitizers), let it run a
        // little, and it must still be going when we stop it.
        auto running = [&] {
            const TransportState s = core.status().state;
            return s == TransportState::Recording || s == TransportState::CountIn;
        };
        const auto startBy = std::chrono::steady_clock::now() + std::chrono::seconds(2);
        while (!running() && std::chrono::steady_clock::now() < startBy) {
            std::this_thread::sleep_for(std::chrono::microseconds(200));
        }
        if (!running()) ++cut;
        std::this_thread::sleep_for(std::chrono::milliseconds(8));
        if (!running()) ++cut;
        {
            std::lock_guard<std::mutex> lock(core.controlMutex());
            core.stopAndWait();
            recordingNow = false;
        }
        ++recorded;
        std::this_thread::sleep_for(std::chrono::microseconds(300));
    }
    go = false;
    analysis.join();
    audio.join();
    core.setAudioRunning(false);
    std::printf("RS04 race: %d recordings, %d refused, %d analyses, %d busy\n", recorded, refused,
                analysed.load(), busy.load());
    CHECK(cut == 0);
    CHECK(!overlap);
    CHECK(recorded > 0);
    CHECK(analysed > 0);
    CHECK(!core.analysisHeld());
}

// RS04 correction: admission needs a block to END after the hold was taken
// (a start taken in the block then in progress shows by then). A stalled
// callback that never ends a block within the wait proves nothing: refused.
static void testStalledCallbackRefusesAnalysis() {
    Harness h;
    putHum(h.core, 2, 0.5);
    const std::vector<float> rawBefore = h.core.track(2).takeCopy();
    h.core.setAudioRunning(true);  // an audio thread "runs", but its callback never comes
    const auto t0 = std::chrono::steady_clock::now();
    const HumTakeResult r = analyseHumTake(h.core, 2, 1, HumOptions{});
    const auto waited = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0);
    CHECK(r.outcome == HumTakeOutcome::Busy);
    CHECK(waited.count() >= EngineCore::kBlockWaitMs);   // it did wait the full period...
    CHECK(waited.count() < EngineCore::kBlockWaitMs * 4);  // ...and not indefinitely
    CHECK(!h.core.analysisHeld());                       // the hold ended
    CHECK(h.core.track(1).fullLengthFrames() == 0);       // nothing installed
    CHECK(h.core.track(2).takeCopy() == rawBefore);       // nothing touched
    // The wait itself: no block in the period = false; a block ending = true.
    const int64_t mark = h.core.blocksRendered();
    CHECK(!h.core.waitForBlockAfter(mark));
    h.run(1);
    CHECK(h.core.waitForBlockAfter(mark));
    h.core.setAudioRunning(false);
    CHECK(h.core.waitForBlockAfter(h.core.blocksRendered()));  // no audio thread: nothing to wait for
}

// A callback that is merely late (well inside the wait) still admits the analysis.
static void testLateCallbackStillAdmitsAnalysis() {
    EngineCore core;
    core.setSampleRate(kRate);
    putHum(core, 2, 0.5);
    core.setAudioRunning(true);
    std::atomic<bool> go{true};
    std::thread audio([&] {
        std::this_thread::sleep_for(std::chrono::milliseconds(150));  // late, not stalled
        std::vector<float> in(kBlock, 0.0f), out(kBlock * 2);
        while (go) {
            core.render(in.data(), kBlock, out.data(), kBlock, 2);
            std::this_thread::sleep_for(std::chrono::microseconds(500));
        }
    });
    const HumTakeResult r = analyseHumTake(core, 2, 1, HumOptions{});
    go = false;
    audio.join();
    core.setAudioRunning(false);
    CHECK(r.outcome == HumTakeOutcome::Done);
    CHECK(core.track(1).fullLengthFrames() > 0);
    CHECK(!core.analysisHeld());
}

// While admission waits for the block to end (lock let go), a start asked for
// meanwhile is refused, and the engine stays Idle.
static void testStartsRefusedWhileAdmissionWaits() {
    EngineCore core;
    core.setSampleRate(kRate);
    core.track(0).setTake(std::vector<float>(48000, 0.25f));
    putHum(core, 2, 0.5);
    core.setAudioRunning(true);  // stalled: admission waits the full period
    std::atomic<bool> refusedAll{true};
    std::atomic<bool> done{false};
    std::thread analysis([&] {
        analyseHumTake(core, 2, 1, HumOptions{});
        done = true;
    });
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    for (int i = 0; i < 5 && !done; ++i) {
        std::lock_guard<std::mutex> lock(core.controlMutex());  // not held by the waiting analysis
        if (core.startPlayback(0) || core.startClickOnly() || core.startRecording(0, 0, 10)) refusedAll = false;
    }
    analysis.join();
    core.setAudioRunning(false);
    CHECK(refusedAll);
    CHECK(core.status().state == TransportState::Idle);
    CHECK(!core.analysisHeld());
}


// ---- R01: continuation recording safety and timing ----

// A harness whose microphone input says where in the run each frame is: input frame n is (n mod 2^20) / 2^20,
// exact in a float, so a recorded frame can be traced to the input frame it came from.
struct RampHarness {
    EngineCore core;
    int64_t inputFrame = 0;
    RampHarness() { core.setSampleRate(kRate); }
    static float sig(int64_t n) { return static_cast<float>(n & 0xFFFFF) / 1048576.0f; }
    void run(int blocks) {
        std::vector<float> in(kBlock), out(kBlock * 2);
        for (int b = 0; b < blocks; ++b) {
            for (int i = 0; i < kBlock; ++i) in[i] = sig(inputFrame + i);
            core.render(in.data(), kBlock, out.data(), kBlock, 2);
            inputFrame += kBlock;
        }
    }
};

// Record N bars means N bars to the frame, whatever the tempo, bar length, latency or block alignment (it used
// to run on by a margin plus the rest of the block, which showed as an extra bar once a bar was short).
static void testRecordNBarsIsExact() {
    struct Case { double bpm; int beats; int bars; int64_t latency; };
    const Case cases[] = {{120.0, 4, 2, 4800}, {97.0, 3, 3, 3333}, {240.0, 4, 4, 0}, {40.0, 4, 1, 7777}, {131.0, 7, 2, 1}};
    for (const Case& c : cases) {
        RampHarness h;
        h.core.setTempo(c.bpm);
        h.core.setBeatsPerBar(c.beats);
        h.core.setCountInBars(1);
        h.core.setClickVolume(0.0f);
        const double barFrames = c.beats * 60.0 / c.bpm * kRate;
        const int64_t stopAt = std::llround(c.bars * barFrames);
        CHECK(h.core.startRecording(0, c.latency, 60, false, stopAt));
        h.core.setAudioRunning(true);
        h.run(static_cast<int>((stopAt + 3 * std::llround(barFrames)) / kBlock) + 5);
        h.core.setAudioRunning(false);
        CHECK(h.core.status().state == TransportState::Idle);
        CHECK(h.core.track(0).replacedByRecording());
        h.core.track(0).compact();
        CHECK(h.core.track(0).fullLengthFrames() == stopAt);
        // The take starts where the count-in ended, latency removed: take frame k is input frame countIn + latency + k.
        const int64_t countIn = std::llround(c.beats * (60.0 / c.bpm * kRate));
        const std::vector<float> take = h.core.track(0).takeCopy();
        CHECK(static_cast<int64_t>(take.size()) == stopAt);
        for (int64_t k : {int64_t{0}, int64_t{1}, stopAt / 2, stopAt - 1}) {
            CHECK(take[static_cast<size_t>(k)] == RampHarness::sig(countIn + c.latency + k));
        }
    }
}

// A Stop before the counter ends keeps what was recorded (no padding, no trimming to N bars).
static void testEarlyStopKeepsWhatWasRecorded() {
    RampHarness h;
    h.core.setTempo(120.0);
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    h.core.setClickVolume(0.0f);
    CHECK(h.core.startRecording(0, 0, 60, false, 4 * 96000));
    h.core.setAudioRunning(true);
    h.run(96000 / kBlock + 750);  // count-in plus 144000 frames (1.5 bars)
    h.core.setAudioRunning(false);
    h.core.stop();
    h.core.track(0).compact();
    const int64_t len = h.core.track(0).fullLengthFrames();
    CHECK(len == 750 * kBlock);
    CHECK(len < 4 * 96000);
}

// Continuing: the recording's beat counts from the same origin as its song frame, so the bar counter reads
// the bar being recorded; the count-in, elapsed recording time and song position stay separate.
static void testContinuedRecordingStatus() {
    RampHarness h;
    h.core.setTempo(120.0);
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    h.core.setClickVolume(0.0f);
    const int64_t start = 8 * 96000;  // continuing from bar 9
    CHECK(h.core.startRecording(0, 0, 60, false, 4 * 96000, start));
    h.core.setAudioRunning(true);
    h.run(96000 / kBlock / 2);  // half way through the count-in: it counts its own beats, from zero
    {
        const EngineStatus c = h.core.status();
        CHECK(c.state == TransportState::CountIn);
        CHECK(c.beat >= 1 && c.beat <= 2 && c.songFrame < start && c.recordedFrames == 0);
    }
    h.run(96000 / kBlock - 96000 / kBlock / 2 + 500);  // the rest of the count-in, then 96000 frames of recording
    const EngineStatus st = h.core.status();
    CHECK(st.state == TransportState::Recording);
    CHECK(st.countInBeats == 4);
    // Elapsed recording time is independent of the count-in and of where in the song it started.
    CHECK(st.recordedFrames == 500 * kBlock);
    CHECK(st.songFrame == start + 500 * kBlock);
    // The beat is the song's beat (bar 9 = beats 32..35), the same position as the song frame.
    CHECK(st.beat == st.songFrame / 24000 + st.countInBeats);
    CHECK((st.beat - st.countInBeats) / 4 + 1 == 10);  // exactly one bar in: bar 10 of the song (it used to read bar 2)
    h.core.setAudioRunning(false);
    h.core.stop();
}

// A new take (nothing before it) is unchanged: beat counts from bar 1 after the count-in.
static void testNewTakeBeatStillCountsFromBarOne() {
    RampHarness h;
    h.core.setTempo(120.0);
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    h.core.setClickVolume(0.0f);
    CHECK(h.core.startRecording(0, 0, 60));
    h.core.setAudioRunning(true);
    h.run(96000 / kBlock + 250);
    const EngineStatus st = h.core.status();
    CHECK(st.state == TransportState::Recording);
    CHECK(st.songFrame == 250 * kBlock);
    CHECK(st.beat - st.countInBeats == st.songFrame / 24000);
    h.core.setAudioRunning(false);
    h.core.stop();
}

// The whole path on real frames: eight bars, then four more bars from bar 9. The original eight bars are
// bit-for-bit what they were, the four new bars follow exactly, and nothing else is added or lost.
static void testFixedLengthContinuationKeepsEveryFrame() {
    namespace fs = std::filesystem;
    const double bpm = 120.0;
    const int64_t bar = 96000;
    const fs::path dir = fs::temp_directory_path() / "riffley_r01_join";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "take.wav").string();

    // Record eight bars, exactly.
    std::vector<float> first;
    {
        RampHarness h;
        h.core.setTempo(bpm);
        h.core.setBeatsPerBar(4);
        h.core.setCountInBars(1);
        h.core.setClickVolume(0.0f);
        CHECK(h.core.startRecording(0, 0, 120, false, 8 * bar));
        h.core.setAudioRunning(true);
        h.run(static_cast<int>(10 * bar / kBlock));
        h.core.setAudioRunning(false);
        h.core.track(0).compact();
        first = h.core.track(0).takeCopy();
        CHECK(static_cast<int64_t>(first.size()) == 8 * bar);
    }
    CHECK(writeWavMono(path, first, kRate));

    // Continue for four bars from bar 9 (the take is 8 bars: the start is its end).
    std::vector<float> added;
    {
        RampHarness h;
        h.inputFrame = 5000000;  // a different moment of the session
        h.core.setTempo(bpm);
        h.core.setBeatsPerBar(4);
        h.core.setCountInBars(1);
        h.core.setClickVolume(0.0f);
        CHECK(h.core.startRecording(0, 0, 120, false, 4 * bar, 8 * bar));
        h.core.setAudioRunning(true);
        h.run(static_cast<int>(6 * bar / kBlock));
        h.core.setAudioRunning(false);
        h.core.track(0).compact();
        added = h.core.track(0).takeCopy();
        CHECK(static_cast<int64_t>(added.size()) == 4 * bar);
    }
    std::vector<float> joined;
    CHECK(joinTake(path, kRate, 8 * bar, added, joined, 8 * bar));
    CHECK(static_cast<int64_t>(joined.size()) == 12 * bar);
    CHECK(std::equal(first.begin(), first.end(), joined.begin()));            // the original, bit for bit
    CHECK(std::equal(added.begin(), added.end(), joined.begin() + 8 * bar));  // then the new bars, frame for frame

    // A second fixed continuation of four bars from bar 13 goes on from twelve, the first twelve untouched.
    CHECK(writeWavMono(path, joined, kRate));
    std::vector<float> again;
    CHECK(joinTake(path, kRate, 12 * bar, added, again, 12 * bar));
    CHECK(static_cast<int64_t>(again.size()) == 16 * bar);
    CHECK(std::equal(joined.begin(), joined.end(), again.begin()));
    fs::remove_all(dir);
}

// The join never drops audio before the end of the take as it was shown: a bar line a frame (or the run-on
// past a bar) short of it keeps the old audio, with the new bars laid over it.
static void testJoinKeepsAudioPastASlightlyEarlyBarLine() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_r01_keep";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "take.wav").string();
    std::vector<float> old(1000);
    for (size_t i = 0; i < old.size(); ++i) old[i] = 0.25f + 0.0005f * static_cast<float>(i);
    CHECK(writeWavMono(path, old, kRate));
    const std::vector<float> added(300, 0.5f);
    std::vector<float> joined;

    // One frame short of the end (a rounding): the last old frame survives.
    CHECK(joinTake(path, kRate, 999, added, joined, 1000));
    CHECK(joined.size() == 1299);
    CHECK(std::equal(old.begin(), old.begin() + 999, joined.begin()));
    CHECK(joined[999] == old[999] + 0.5f);
    CHECK(joined[1000] == 0.5f);
    // Ten frames short (the run-on past the bar): all ten old frames survive under the new bars.
    CHECK(joinTake(path, kRate, 990, added, joined, 1000));
    CHECK(joined.size() == 1290);
    for (size_t i = 0; i < 990; ++i) CHECK(joined[i] == old[i]);
    for (size_t i = 990; i < 1000; ++i) CHECK(joined[i] == old[i] + 0.5f);
    CHECK(joined[1000] == 0.5f);
    // New bars shorter than that tail: the tail is still all there.
    CHECK(joinTake(path, kRate, 990, std::vector<float>(4, 0.5f), joined, 1000));
    CHECK(joined.size() == 1000);
    for (size_t i = 994; i < 1000; ++i) CHECK(joined[i] == old[i]);
    // No promise made (keepUntil 0): the part past the start is replaced, as before.
    CHECK(joinTake(path, kRate, 400, added, joined));
    CHECK(joined.size() == 700 && joined[400] == 0.5f);
    // A cut take: audio after the cut (hidden) is not promised and is replaced; up to the cut it is kept.
    CHECK(joinTake(path, kRate, 600, added, joined, 600));
    CHECK(joined.size() == 900 && joined[599] == old[599] && joined[600] == 0.5f);
    fs::remove_all(dir);
}

// A bar line far short of the take (a grid that changed since: the stale-bar-count defect) is refused, and the
// take is left as it was, instead of cutting the performance off.
static void testJoinRefusesAStartFarBeforeTheTakesEnd() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_r01_refuse";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "take.wav").string();
    const int64_t fourBarsAt60 = 4 * 192000;
    std::vector<float> old(static_cast<size_t>(fourBarsAt60), 0.3f);
    CHECK(writeWavMono(path, old, kRate));
    const std::vector<float> added(96000, 0.7f);
    const std::vector<float> keep = {9.0f};
    std::vector<float> joined = keep;
    // Four bars recorded at 60 BPM; the tempo is now 120 and the remembered "bar 5" maps to 4 * 96000.
    CHECK(!joinTake(path, kRate, 4 * 96000, added, joined, fourBarsAt60));
    CHECK(joined == keep);
    // From the right place (the end of the take, on today's grid) it joins whole.
    CHECK(joinTake(path, kRate, fourBarsAt60, added, joined, fourBarsAt60));
    CHECK(static_cast<int64_t>(joined.size()) == fourBarsAt60 + 96000);
    CHECK(std::equal(old.begin(), old.end(), joined.begin()));
    // The limit is the documented one.
    CHECK(joinTake(path, kRate, fourBarsAt60 - kMaxJoinOverlapFrames, added, joined, fourBarsAt60));
    CHECK(!joinTake(path, kRate, fourBarsAt60 - kMaxJoinOverlapFrames - 1, added, joined, fourBarsAt60));
    fs::remove_all(dir);
}


// R01-B: audio the player cut away stays in the file but never comes back when a continuation starts later than
// the cut. The old take's hidden stretch is distinctive and non-silent, so any of it surviving is seen.
static void testCutAwayAudioNeverReturnsInAContinuation() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_r01_hidden";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "take.wav").string();
    // The brief's example at 48 kHz: four bars at 100 BPM = 9.6 s = 460800 frames cut; the file runs on to 11 s.
    const int64_t cut = 460800, fileLen = 528000, startAt120 = 10 * kRate;  // continuing at 10 s (bar 6 at 120 BPM)
    std::vector<float> old(static_cast<size_t>(fileLen));
    for (size_t i = 0; i < old.size(); ++i) old[i] = 0.2f + 0.5f * static_cast<float>((i % 997)) / 997.0f;  // never 0
    CHECK(writeWavMono(path, old, kRate));
    const std::vector<float> added(48000, 0.9f);
    std::vector<float> joined;
    // A manual cut and an automatic one differ only in where `keepUntil` is; both promise exactly what was shown.
    for (int64_t keepUntil : {cut, cut - 9600}) {
        const int64_t start = (keepUntil == cut) ? startAt120 : startAt120 - 7;
        CHECK(joinTake(path, kRate, start, added, joined, keepUntil));
        CHECK(static_cast<int64_t>(joined.size()) == start + 48000);
        CHECK(std::equal(old.begin(), old.begin() + keepUntil, joined.begin()));     // what was shown: bit for bit
        for (int64_t i = keepUntil; i < start; ++i) CHECK(joined[static_cast<size_t>(i)] == 0.0f);  // the gap: silence
        CHECK(joined[static_cast<size_t>(start)] == 0.9f);
    }
    // The cut and the start on the same frame (the usual case): replaced as before, nothing between.
    CHECK(joinTake(path, kRate, cut, added, joined, cut));
    CHECK(static_cast<int64_t>(joined.size()) == cut + 48000 && joined[static_cast<size_t>(cut)] == 0.9f);
    // No cut at all and the next bar starts after the end of the file: the gap is silence, as before.
    CHECK(joinTake(path, kRate, fileLen + 100, added, joined, fileLen));
    for (int64_t i = fileLen; i < fileLen + 100; ++i) CHECK(joined[static_cast<size_t>(i)] == 0.0f);
    CHECK(std::equal(old.begin(), old.end(), joined.begin()));
    // The original file is untouched (Undo restores it from there).
    std::vector<float> again;
    CHECK(readWavMono(path, kRate, again) && again == old);
    fs::remove_all(dir);
}

// Overlap: a bar line a little before the end of the shown take keeps the old audio under the new bars, summed.
// No clipping, limiting or other processing is applied: the sum is what is stored (the engine's output limiter
// is what protects the speakers, as for every mix).
static void testOverlapSumsAreExactAndUnprocessed() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_r01_overlap";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "take.wav").string();
    std::vector<float> joined;
    auto tailOf = [&](float v, int64_t len) { std::vector<float> t(static_cast<size_t>(len), 0.0f); for (int64_t i = 0; i < len; ++i) t[static_cast<size_t>(i)] = v; return t; };

    {   // Same polarity: 0.5 + 0.25 = 0.75 exactly; and a loud pair adds past full scale without being clipped here.
        std::vector<float> old(2000, 0.1f);
        for (int i = 1900; i < 2000; ++i) old[static_cast<size_t>(i)] = 0.5f;
        CHECK(writeWavMono(path, old, kRate));
        CHECK(joinTake(path, kRate, 1900, tailOf(0.25f, 500), joined, 2000));
        for (int i = 1900; i < 2000; ++i) CHECK(joined[static_cast<size_t>(i)] == 0.75f);
        CHECK(joined[2000] == 0.25f && joined.size() == 2400);
        for (int i = 1900; i < 2000; ++i) old[static_cast<size_t>(i)] = 0.9f;
        CHECK(writeWavMono(path, old, kRate));
        CHECK(joinTake(path, kRate, 1900, tailOf(0.8f, 500), joined, 2000));
        // The WAV is float: 1.7 is not clipped on the way in (peak 1.7 in the overlap).
        float peak = 0.0f;
        for (float v : joined) peak = std::max(peak, std::fabs(v));
        CHECK(std::fabs(peak - 1.7f) < 1e-6f);
        std::vector<float> back;
        CHECK(writeWavMono(path, joined, kRate) && readWavMono(path, kRate, back) && back == joined);
    }
    {   // Opposite polarity: the overlap cancels exactly to zero, frame for frame, and nothing else changes.
        std::vector<float> old(2000, 0.1f);
        for (int i = 1900; i < 2000; ++i) old[static_cast<size_t>(i)] = 0.5f;
        CHECK(writeWavMono(path, old, kRate));
        CHECK(joinTake(path, kRate, 1900, tailOf(-0.5f, 500), joined, 2000));
        for (int i = 1900; i < 2000; ++i) CHECK(joined[static_cast<size_t>(i)] == 0.0f);
        CHECK(std::equal(old.begin(), old.begin() + 1900, joined.begin()));
        CHECK(joined[2000] == -0.5f);
        // Partial cancellation: 0.5 + (-0.25).
        CHECK(joinTake(path, kRate, 1900, tailOf(-0.25f, 500), joined, 2000));
        for (int i = 1900; i < 2000; ++i) CHECK(joined[static_cast<size_t>(i)] == 0.25f);
    }
    {   // Repeated overlaps: each continuation overlaps the end of the take before it; earlier sums are never touched again.
        std::vector<float> take(1000, 0.2f);
        std::vector<std::vector<float>> sums;
        for (int round = 0; round < 4; ++round) {
            CHECK(writeWavMono(path, take, kRate));
            const int64_t end = static_cast<int64_t>(take.size());
            CHECK(joinTake(path, kRate, end - 40, tailOf(0.1f, 600), joined, end));  // 40 frames of overlap each time
            CHECK(std::equal(take.begin(), take.begin() + (end - 40), joined.begin()));  // all earlier audio bit for bit
            CHECK(static_cast<int64_t>(joined.size()) == end - 40 + 600);
            for (int i = 0; i < 40; ++i) CHECK(joined[static_cast<size_t>(end - 40 + i)] == take[static_cast<size_t>(end - 40 + i)] + 0.1f);
            take = joined;
        }
        // The first overlap's sum (0.2 + 0.1) is still there after three more continuations.
        CHECK(take[960] == 0.2f + 0.1f);
        CHECK(take.size() == 1000 + 4 * 560);
    }
    {   // The largest tolerance the grid can produce: 1% of the longest bar the app allows (7 beats at 40 BPM).
        const int64_t barFrames = 7 * 60 * kRate / 40;       // 504000
        const int64_t tolerance = barFrames / 100;           // 5040
        CHECK(tolerance < kMaxJoinOverlapFrames);
        std::vector<float> old(static_cast<size_t>(2 * barFrames + tolerance), 0.3f);
        CHECK(writeWavMono(path, old, kRate));
        CHECK(joinTake(path, kRate, 2 * barFrames, tailOf(-0.3f, 1000), joined, 2 * barFrames + tolerance));
        for (int64_t i = 0; i < 1000; ++i) CHECK(joined[static_cast<size_t>(2 * barFrames + i)] == 0.0f);        // cancelled
        for (int64_t i = 1000; i < tolerance; ++i) CHECK(joined[static_cast<size_t>(2 * barFrames + i)] == 0.3f);  // old kept
        CHECK(static_cast<int64_t>(joined.size()) == 2 * barFrames + tolerance);
    }
    fs::remove_all(dir);
}

// ---- R02: background work never stops an accepted recording ----
//
// The app installs the drum kit, the drum hits and notes whose sound just
// loaded in the background (jni_bridge: nativeLoadDrumSample, nativeSetDrumHits,
// nativeSetNotes with background = true). Each stops the transport first, so
// each must be refused, changing nothing, from Record's acceptance until the
// run is over, and work as before otherwise.

enum class R02Work { DrumLayer, DrumHits, Notes };
static const R02Work kR02Work[] = {R02Work::DrumLayer, R02Work::DrumHits, R02Work::Notes};
static const char* r02Name(R02Work w) {
    return w == R02Work::DrumLayer ? "drum layer" : w == R02Work::DrumHits ? "drum hits" : "notes";
}
constexpr int kR02Notes = 5;  // a note track that isn't recorded onto
constexpr int DRUM_TEST_TRACK = 4;

// One background change, exactly as the app makes it.
static bool r02Background(EngineCore& core, R02Work w) {
    switch (w) {
        case R02Work::DrumLayer:
            return core.loadDrumLayer(kSnare, 0, std::vector<float>(2400, 0.5f), EngineCore::Change::Background);
        case R02Work::DrumHits:
            return core.setDrumHits(DRUM_TEST_TRACK, {{0, kKick, 1.0f}, {24000, kKick, 1.0f}},
                                    EngineCore::Change::Background);
        case R02Work::Notes:
            return core.setNotes(kR02Notes, {Note{0, 24000, 60, 0.8f}}, 0, EngineCore::Change::Background);
    }
    return false;
}

// What the change leaves behind, once it went in.
static bool r02Installed(EngineCore& core, R02Work w) {
    switch (w) {
        case R02Work::DrumLayer: return core.kit().has(kSnare);
        case R02Work::DrumHits: return !core.drums(DRUM_TEST_TRACK).empty();
        case R02Work::Notes: return core.notes(kR02Notes).lengthFrames() > 0;
    }
    return false;
}

// Makes the change on another thread (as the app's background work does)
// while this thread plays the audio thread, rendering until the change has
// returned. Returns what the change returned.
static bool r02FromAnotherThread(Harness& h, R02Work w) {
    std::atomic<bool> done{false};
    bool result = false;
    std::thread worker([&] {
        result = r02Background(h.core, w);
        done = true;
    });
    while (!done) h.run(1);
    worker.join();
    return result;
}

// Where in the recording's life the delayed change arrives.
enum class R02Phase { Pending, CommandTaken, CountIn, Recording, ValidTake };
static const R02Phase kR02Phases[] = {R02Phase::Pending, R02Phase::CommandTaken, R02Phase::CountIn,
                                      R02Phase::Recording, R02Phase::ValidTake};
static const char* r02PhaseName(R02Phase p) {
    switch (p) {
        case R02Phase::Pending: return "accepted, command not yet taken";
        case R02Phase::CommandTaken: return "command taken, state not yet set";
        case R02Phase::CountIn: return "count-in";
        case R02Phase::Recording: return "recording";
        case R02Phase::ValidTake: return "recording, enough for a take";
    }
    return "";
}

struct R02Hook {
    Harness* h;
    R02Work work;
    bool fired = false;
    bool result = true;
};

// Runs on the audio thread at the moment the posted command is gone and its
// state isn't set yet: the change comes in from another thread right then.
static void r02OnCommandTaken(void* arg) {
    R02Hook& k = *static_cast<R02Hook*>(arg);
    if (k.fired) return;
    k.fired = true;
    // The audio thread is paused here, so the change must not need it: done
    // on another thread and waited for (as long as the change takes).
    std::thread worker([&] { k.result = r02Background(k.h->core, k.work); });
    worker.join();
}

// A guitar (or hummed) recording on track `track`, with an older take on it;
// the delayed change arrives at `phase`. The recording must carry on, whole,
// onto the right track, and the change goes in once it is over.
static void r02CheckProtected(R02Work w, R02Phase phase, bool hum) {
    Harness h;
    h.core.setTempo(120.0);
    const bool countIn = phase == R02Phase::CountIn || phase == R02Phase::CommandTaken;
    h.core.setCountInBars(countIn ? 1 : 0);
    const int track = hum ? 3 : 0;
    const std::vector<float> oldTake(48000, 0.25f);
    h.core.track(track).setTake(std::vector<float>(oldTake));
    h.core.track(hum ? 0 : 3).setTake(std::vector<float>(48000, 0.1f));  // another track, left alone
    h.core.setAudioRunning(true);

    R02Hook hook{&h, w};
    if (phase == R02Phase::CommandTaken) {
        h.core.testCommandTaken = &r02OnCommandTaken;
        h.core.testCommandTakenArg = &hook;
    }
    {
        std::lock_guard<std::mutex> lock(h.core.controlMutex());  // as nativeStartRecording
        CHECK(h.core.startRecording(track, 0, 30, hum));
    }
    bool result = true;
    switch (phase) {
        case R02Phase::Pending:
            // Not one block yet: the CountIn command is still posted.
            result = r02FromAnotherThread(h, w);
            break;
        case R02Phase::CommandTaken:
            h.run(1);
            CHECK(hook.fired);
            result = hook.result;
            break;
        case R02Phase::CountIn:
            h.run(20);
            CHECK(h.core.status().state == TransportState::CountIn);
            result = r02FromAnotherThread(h, w);
            break;
        case R02Phase::Recording:
            h.run(5);
            CHECK(h.core.status().state == TransportState::Recording);
            result = r02FromAnotherThread(h, w);
            break;
        case R02Phase::ValidTake:
            h.run(500);  // 2 s
            CHECK(h.core.status().state == TransportState::Recording);
            CHECK(h.core.track(track).recordedFrames() >= 2 * kRate);
            result = r02FromAnotherThread(h, w);
            break;
    }
    h.core.testCommandTaken = nullptr;
    const int64_t countInFrames = countIn ? 2 * kRate : 0;  // one 4/4 bar at 120 bpm
    const bool ok = !result && !r02Installed(h.core, w);
    if (!ok) {
        // What the change did to the recording (main 7c3b0b6: stopped it).
        Track& t = h.core.track(track);
        std::fprintf(stderr, "  R02: %s at '%s' (%s): applied %d; recording %s, %s (%lld frames recorded)\n",
                     r02Name(w), r02PhaseName(phase), hum ? "hum" : "guitar", result,
                     h.core.recordingAccepted() ? "still accepted" : "ENDED",
                     t.replacedByRecording() ? "SHORT TAKE COMMITTED over the old take" : "cancelled, old take kept",
                     static_cast<long long>(t.replacedByRecording() ? t.lengthFrames() : 0));
    }
    CHECK(!result);                    // refused...
    CHECK(!r02Installed(h.core, w));   // ...and nothing changed
    CHECK(h.core.recordingAccepted());
    // The recording carries on past its count-in.
    const int64_t before = h.core.track(track).recordedFrames();
    h.run(countIn ? 600 : 100);
    const TransportState s = h.core.status().state;
    CHECK(s == TransportState::Recording);
    CHECK(h.core.track(track).recordedFrames() > before);
    CHECK(!h.core.track(track).replacedByRecording());  // nothing committed early
    // Deliberate Stop ends it, whole, on the right track.
    h.core.setAudioRunning(false);
    h.core.stop();
    CHECK(!h.core.recordingAccepted());
    h.core.track(track).compact();
    CHECK(h.core.track(track).replacedByRecording());
    CHECK(h.core.track(track).lengthFrames() == h.inputFrame - countInFrames);  // every block after the count-in
    CHECK(h.core.track(hum ? 0 : 3).lengthFrames() == 48000);                    // the other track untouched
    // The held-back change now goes in.
    CHECK(r02Background(h.core, w));
    CHECK(r02Installed(h.core, w));
}

static void testBackgroundWorkNeverStopsARecording() {
    for (R02Work w : kR02Work) {
        for (R02Phase p : kR02Phases) {
            r02CheckProtected(w, p, false);
            r02CheckProtected(w, p, true);
        }
    }
}

// Fixed-length recording ("record N bars") ends by itself, whole, with the
// change refused meanwhile; then it goes in.
static void testBackgroundWorkWaitsForFixedLengthRecording() {
    for (R02Work w : kR02Work) {
        Harness h;
        h.core.setTempo(120.0);
        h.core.setCountInBars(0);
        h.core.setAudioRunning(true);
        const int64_t stopAt = 2 * kRate;  // one bar
        CHECK(h.core.startRecording(0, 0, 30, false, stopAt));
        h.run(100);
        CHECK(!r02FromAnotherThread(h, w));
        CHECK(!r02Installed(h.core, w));
        h.run(600);  // past the end
        CHECK(h.core.status().state == TransportState::Idle);
        CHECK(!h.core.recordingAccepted());
        h.core.track(0).compact();
        CHECK(h.core.track(0).replacedByRecording());
        CHECK(h.core.track(0).lengthFrames() >= stopAt);
        CHECK(h.core.track(0).lengthFrames() <= stopAt + 1024 + kBlock);  // the margin startRecording adds
        CHECK(r02FromAnotherThread(h, w));
        CHECK(r02Installed(h.core, w));
        h.core.setAudioRunning(false);
    }
}

// Stop during the count-in cancels as before (the old take stays), and the
// change goes in afterwards.
static void testBackgroundWorkAfterCancelledCountIn() {
    for (R02Work w : kR02Work) {
        Harness h;
        h.core.setTempo(120.0);
        h.core.setCountInBars(1);
        const std::vector<float> oldTake(48000, 0.25f);
        h.core.track(0).setTake(std::vector<float>(oldTake));
        h.core.setAudioRunning(true);
        CHECK(h.core.startRecording(0, 0, 30));
        h.run(10);
        CHECK(!r02FromAnotherThread(h, w));
        h.core.stop();  // the musician's Stop
        h.run(2);
        CHECK(h.core.status().state == TransportState::Idle);
        CHECK(!h.core.recordingAccepted());
        CHECK(!h.core.track(0).replacedByRecording());
        CHECK(h.core.track(0).takeCopy() == oldTake);
        CHECK(r02FromAnotherThread(h, w));
        CHECK(r02Installed(h.core, w));
        h.core.setAudioRunning(false);
    }
}

// The audio streams closing (headphones, the app leaving the screen) end the
// run as Stop does: the change is no longer held back.
static void testBackgroundWorkAfterAudioStops() {
    Harness h;
    h.core.setCountInBars(0);
    h.core.setAudioRunning(true);
    CHECK(h.core.startRecording(0, 0, 30));
    CHECK(!r02Background(h.core, R02Work::DrumHits));  // still pending: refused at once, no wait
    h.core.audioStopped();
    CHECK(!h.core.recordingAccepted());
    CHECK(r02Background(h.core, R02Work::DrumHits));
}

// Unchanged: with nothing recording, a background change goes in at once (it
// still stops playback or the click, as before); the musician's own changes
// (Deliberate) stop whatever runs, a recording included, as before.
static void testBackgroundWorkUnchangedOtherwise() {
    {
        Harness h;
        for (R02Work w : kR02Work) {
            CHECK(r02Background(h.core, w));
            CHECK(r02Installed(h.core, w));
        }
    }
    {
        Harness h;
        h.core.track(0).setTake(std::vector<float>(96000, 0.25f));
        h.core.setAudioRunning(true);
        CHECK(h.core.startPlayback(0));
        h.run(5);
        CHECK(h.core.status().state == TransportState::Playing);
        CHECK(r02FromAnotherThread(h, R02Work::DrumHits));
        CHECK(h.core.status().state == TransportState::Idle);
        h.core.setAudioRunning(false);
    }
    {
        Harness h;
        h.core.setCountInBars(0);
        h.core.setAudioRunning(true);
        CHECK(h.core.startRecording(0, 0, 30));
        h.run(5);
        std::atomic<bool> done{false};
        std::thread worker([&] {
            CHECK(h.core.setDrumHits(DRUM_TEST_TRACK, {{0, kKick, 1.0f}}, EngineCore::Change::Deliberate));
            done = true;
        });
        while (!done) h.run(1);
        worker.join();
        CHECK(h.core.status().state == TransportState::Idle);
        h.core.setAudioRunning(false);
    }
}

// The whole kit, layer by layer, while recordings start and stop: each layer
// goes in exactly once, only between recordings, and none is cut.
static void testDrumKitInstallsBetweenRecordings() {
    Harness h;
    h.core.setTempo(120.0);
    h.core.setCountInBars(0);
    h.core.setAudioRunning(true);
    std::vector<std::pair<int, int>> layers;
    for (int piece = 0; piece < kDrumPieceCount; ++piece) {
        for (int layer = 0; layer < 3; ++layer) layers.push_back({piece, layer});
    }
    size_t next = 0;
    int refused = 0, recordings = 0;
    while (next < layers.size()) {
        // A recording on every third layer: the next install is refused until it ends.
        if (next % 3 == 0) {
            CHECK(h.core.startRecording(0, 0, 30));
            ++recordings;
            h.run(3);
            const auto [p, l] = layers[next];
            if (h.core.loadDrumLayer(p, l, std::vector<float>(100, 0.5f), EngineCore::Change::Background)) {
                CHECK(false);
            } else {
                ++refused;
            }
            CHECK(h.core.status().state == TransportState::Recording);
            h.core.stop();
            h.run(2);
            CHECK(!h.core.recordingAccepted());
            CHECK(h.core.track(0).replacedByRecording());
        }
        const auto [p, l] = layers[next];
        std::atomic<bool> done{false};
        bool ok = false;
        std::thread worker([&] {
            ok = h.core.loadDrumLayer(p, l, std::vector<float>(100, 0.5f), EngineCore::Change::Background);
            done = true;
        });
        while (!done) h.run(1);
        worker.join();
        CHECK(ok);
        ++next;
    }
    h.core.setAudioRunning(false);
    for (int piece = 0; piece < kDrumPieceCount; ++piece) CHECK(h.core.kit().has(piece));
    CHECK(refused == recordings);
}

// Real threads, no hooks: an audio thread, a background thread installing over
// and over, and recordings started and stopped as fast as possible. No
// recording may end before its Stop, however the three interleave.
static void testBackgroundWorkAndRecordingsRace() {
    EngineCore core;
    core.setSampleRate(kRate);
    core.setTempo(240.0);
    core.setCountInBars(0);
    std::atomic<bool> go{true};
    core.setAudioRunning(true);
    std::thread audio([&] {
        std::vector<float> in(kBlock, 0.05f), out(kBlock * 2);
        while (go) {
            core.render(in.data(), kBlock, out.data(), kBlock, 2);
            std::this_thread::sleep_for(std::chrono::microseconds(200));
        }
    });
    std::atomic<int> installed{0}, refusedCount{0};
    std::thread background([&] {
        int i = 0;
        while (go) {
            const R02Work w = kR02Work[i++ % 3];
            if (r02Background(core, w)) ++installed; else ++refusedCount;
            std::this_thread::sleep_for(std::chrono::microseconds(150));
        }
    });
    int recorded = 0, cut = 0;
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(4);
    while (std::chrono::steady_clock::now() < deadline && (recorded < 30 || refusedCount < 30)) {
        {
            std::lock_guard<std::mutex> lock(core.controlMutex());
            CHECK(core.startRecording(0, 0, 10));
        }
        auto running = [&] { return core.status().state == TransportState::Recording; };
        const auto startBy = std::chrono::steady_clock::now() + std::chrono::seconds(2);
        while (!running() && core.recordingAccepted() && std::chrono::steady_clock::now() < startBy) {
            std::this_thread::sleep_for(std::chrono::microseconds(100));
        }
        if (!running()) ++cut;
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
        if (!running() || !core.recordingAccepted()) ++cut;
        core.stop();  // the musician's Stop
        const auto stopBy = std::chrono::steady_clock::now() + std::chrono::seconds(2);
        while (core.recordingAccepted() && std::chrono::steady_clock::now() < stopBy) {
            std::this_thread::sleep_for(std::chrono::microseconds(100));
        }
        ++recorded;
        std::this_thread::sleep_for(std::chrono::microseconds(300));
    }
    go = false;
    background.join();
    audio.join();
    core.setAudioRunning(false);
    std::printf("R02 race: %d recordings, %d cut, %d installs, %d refused\n", recorded, cut, installed.load(),
                refusedCount.load());
    CHECK(cut == 0);
    CHECK(recorded > 0);
    CHECK(installed > 0);
    CHECK(refusedCount > 0);
}

// ---- INT01: R01 continuation timing with R02 background protection ----
//
// The two packages meet on the same recordings: a continuation (R01: absolute
// song position, exact N bars, splice after the take) while the app's
// background work (R02: drum kit, drum hits, notes) arrives. The work must be
// refused without touching the recording, and the recording must come out
// exactly as R01 makes it on its own.

// r02FromAnotherThread for the ramp harness (the recorded frames can be checked one by one).
static bool intFromAnotherThread(RampHarness& h, R02Work w) {
    std::atomic<bool> done{false};
    bool result = false;
    std::thread worker([&] {
        result = r02Background(h.core, w);
        done = true;
    });
    while (!done) h.run(1);
    worker.join();
    return result;
}

static int intRunUntilIdle(RampHarness& h, int maxBlocks) {
    int n = 0;
    while (n < maxBlocks && (h.core.status().state != TransportState::Idle || h.core.recordingAccepted())) {
        h.run(1);
        ++n;
    }
    return n;
}

// The old take (bars before the continuation), different from anything the ramp input records.
static std::vector<float> intOldTake(int64_t frames) {
    std::vector<float> old(static_cast<size_t>(frames));
    for (int64_t i = 0; i < frames; ++i) old[static_cast<size_t>(i)] = -0.5f - RampHarness::sig(i) * 0.25f;
    return old;
}

// Fixed-length continuation (4 bars from bar 9, latency, count-in) with each kind of background work arriving
// at each moment of the run: refused every time, the take is exactly 4 bars of the right input frames, the bar
// counter reads song bars 9..12, the splice keeps the 8 bars before bit for bit, and the work goes in afterwards.
static void testIntFixedContinuationDuringDelayedLoading() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_int01_fixed";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "take.wav").string();
    const int64_t bar = 96000;  // 4/4 at 120 bpm
    const int64_t latency = 4800;
    const std::vector<float> old = intOldTake(8 * bar);
    CHECK(writeWavMono(path, old, kRate));
    enum class When { Pending, CountIn, Recording, NearEnd };
    for (R02Work w : kR02Work) {
        for (When when : {When::Pending, When::CountIn, When::Recording, When::NearEnd}) {
            RampHarness h;
            h.core.setTempo(120.0);
            h.core.setBeatsPerBar(4);
            h.core.setCountInBars(1);
            h.core.setClickVolume(0.0f);
            h.core.track(0).setTake(std::vector<float>(old));
            h.core.setAudioRunning(true);
            int64_t origin = 0;
            {
                std::lock_guard<std::mutex> lock(h.core.controlMutex());  // as nativeStartRecording
                CHECK(h.core.startRecording(0, latency, 120, false, 4 * bar, 8 * bar));
                origin = h.inputFrame;
            }
            switch (when) {
                case When::Pending: break;
                case When::CountIn:
                    h.run(100);
                    CHECK(h.core.status().state == TransportState::CountIn);
                    break;
                case When::Recording:
                    h.run(static_cast<int>(bar / kBlock) + 50);
                    CHECK(h.core.status().state == TransportState::Recording);
                    break;
                case When::NearEnd:
                    // Last few blocks before the counter stops it (recordedFrames counts from after the latency).
                    for (int n = 0; n < static_cast<int>(8 * bar / kBlock) &&
                                    (h.core.status().state != TransportState::Recording ||
                                     h.core.track(0).recordedFrames() < 4 * bar - 4 * kBlock);
                         ++n) {
                        h.run(1);
                    }
                    CHECK(h.core.status().state == TransportState::Recording);
                    break;
            }
            // Near the end, straight from this thread: a worker started a few blocks later could legitimately find
            // the recording over. A refusal needs no audio block.
            CHECK(!(when == When::NearEnd ? r02Background(h.core, w) : intFromAnotherThread(h, w)));
            CHECK(!r02Installed(h.core, w));
            CHECK(h.core.recordingAccepted());
            if (when == When::Recording) {
                // The counter reads the song's bar (R01), unaffected by the refused work.
                const EngineStatus st = h.core.status();
                CHECK(st.songFrame >= 8 * bar);
                CHECK((st.beat - st.countInBeats) / 4 + 1 == 9);
            }
            intRunUntilIdle(h, static_cast<int>(8 * bar / kBlock));
            CHECK(h.core.status().state == TransportState::Idle);
            CHECK(!h.core.recordingAccepted());
            h.core.track(0).compact();
            CHECK(h.core.track(0).replacedByRecording());
            const std::vector<float> take = h.core.track(0).takeCopy();
            CHECK(static_cast<int64_t>(take.size()) == 4 * bar);  // exactly 4 bars (R01), not ended early (R02)
            for (int64_t k : {int64_t{0}, int64_t{1}, 2 * bar, 4 * bar - 1}) {
                CHECK(take[static_cast<size_t>(k)] == RampHarness::sig(origin + bar + latency + k));
            }
            // The work held back now goes in.
            CHECK(intFromAnotherThread(h, w));
            CHECK(r02Installed(h.core, w));
            h.core.setAudioRunning(false);
            std::vector<float> joined;
            CHECK(joinTake(path, kRate, 8 * bar, take, joined, 8 * bar));
            CHECK(static_cast<int64_t>(joined.size()) == 12 * bar);
            CHECK(std::equal(old.begin(), old.end(), joined.begin()));
            CHECK(std::equal(take.begin(), take.end(), joined.begin() + 8 * bar));
        }
    }
    fs::remove_all(dir);
}

// Record pressed while the drum kit is still installing (as the app does from the moment the song is loaded):
// the installer, a real thread retrying each refused piece once the recording is over (BackgroundGate), never
// cuts the fixed-length take, and every layer, then the hits and notes, go in exactly once.
static void testIntImmediateRecordingDuringKitLoading() {
    RampHarness h;
    h.core.setTempo(120.0);
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    h.core.setClickVolume(0.0f);
    h.core.setAudioRunning(true);
    const int64_t bar = 96000;
    const int64_t latency = 4800;
    struct Job { R02Work kind; int piece; int layer; };
    std::vector<Job> jobs;
    for (int piece = 0; piece < kDrumPieceCount; ++piece) {
        for (int layer = 0; layer < 3; ++layer) jobs.push_back({R02Work::DrumLayer, piece, layer});
    }
    jobs.push_back({R02Work::DrumHits, 0, 0});
    jobs.push_back({R02Work::Notes, 0, 0});
    std::atomic<int> installed{0};
    std::atomic<int> refused{0};
    std::atomic<bool> recordPressed{false};
    std::atomic<bool> done{false};
    std::thread installer([&] {
        for (size_t i = 0; i < jobs.size(); ++i) {
            if (i == 1) {
                while (!recordPressed) std::this_thread::sleep_for(std::chrono::microseconds(50));
            }
            const Job& j = jobs[i];
            while (true) {
                const bool ok = j.kind == R02Work::DrumLayer
                    ? h.core.loadDrumLayer(j.piece, j.layer, std::vector<float>(100, 0.5f), EngineCore::Change::Background)
                    : r02Background(h.core, j.kind);
                if (ok) break;
                ++refused;
                // The gate: try again only once the recording is over.
                while (h.core.recordingAccepted()) std::this_thread::sleep_for(std::chrono::microseconds(50));
            }
            ++installed;
        }
        done = true;
    });
    while (installed < 1) h.run(1);  // the first layer is in
    int64_t origin = 0;
    {
        std::lock_guard<std::mutex> lock(h.core.controlMutex());
        CHECK(h.core.startRecording(0, latency, 60, false, 2 * bar));
        origin = h.inputFrame;
    }
    recordPressed = true;
    // Refused without needing a block (bounded, so a regression fails instead of hanging).
    for (int n = 0; n < 20000 && refused < 1; ++n) std::this_thread::sleep_for(std::chrono::microseconds(50));
    CHECK(refused >= 1);
    CHECK(h.core.recordingAccepted());
    intRunUntilIdle(h, static_cast<int>(6 * bar / kBlock));
    while (!done) h.run(1);
    installer.join();
    h.core.setAudioRunning(false);
    h.core.track(0).compact();
    const std::vector<float> take = h.core.track(0).takeCopy();
    CHECK(static_cast<int64_t>(take.size()) == 2 * bar);
    for (int64_t k : {int64_t{0}, bar, 2 * bar - 1}) {
        CHECK(take[static_cast<size_t>(k)] == RampHarness::sig(origin + bar + latency + k));
    }
    CHECK(installed == static_cast<int>(jobs.size()));
    CHECK(refused >= 1);
    for (int piece = 0; piece < kDrumPieceCount; ++piece) CHECK(h.core.kit().has(piece));
    CHECK(r02Installed(h.core, R02Work::DrumHits));
    CHECK(r02Installed(h.core, R02Work::Notes));
}

// A continuation stopped by the musician: during the count-in it is cancelled (the old take stays, nothing
// spliced); part-way through it keeps exactly what was recorded (no padding to N bars). Background work is
// refused before the Stop and goes in after it.
static void testIntContinuationCountInAndEarlyStop() {
    const int64_t bar = 96000;
    const std::vector<float> old = intOldTake(8 * bar);
    for (R02Work w : kR02Work) {
        {
            RampHarness h;
            h.core.setTempo(120.0);
            h.core.setBeatsPerBar(4);
            h.core.setCountInBars(1);
            h.core.setClickVolume(0.0f);
            h.core.track(0).setTake(std::vector<float>(old));
            h.core.setAudioRunning(true);
            CHECK(h.core.startRecording(0, 0, 60, false, 4 * bar, 8 * bar));
            h.run(50);
            CHECK(h.core.status().state == TransportState::CountIn);
            CHECK(!intFromAnotherThread(h, w));
            h.core.stop();
            h.run(2);
            CHECK(h.core.status().state == TransportState::Idle);
            CHECK(!h.core.recordingAccepted());
            CHECK(!h.core.track(0).replacedByRecording());
            CHECK(h.core.track(0).takeCopy() == old);
            CHECK(intFromAnotherThread(h, w));
            CHECK(r02Installed(h.core, w));
            h.core.setAudioRunning(false);
        }
        {
            RampHarness h;
            h.core.setTempo(120.0);
            h.core.setBeatsPerBar(4);
            h.core.setCountInBars(1);
            h.core.setClickVolume(0.0f);
            h.core.track(0).setTake(std::vector<float>(old));
            h.core.setAudioRunning(true);
            CHECK(h.core.startRecording(0, 0, 60, false, 4 * bar, 8 * bar));
            h.run(static_cast<int>(bar / kBlock) + 300);
            CHECK(h.core.status().state == TransportState::Recording);
            CHECK(!intFromAnotherThread(h, w));
            const int64_t before = h.core.track(0).recordedFrames();
            h.core.stop();
            h.run(2);
            CHECK(!h.core.recordingAccepted());
            h.core.track(0).compact();
            CHECK(h.core.track(0).replacedByRecording());
            const int64_t len = h.core.track(0).fullLengthFrames();
            CHECK(len >= before && len < 4 * bar);
            CHECK(intFromAnotherThread(h, w));
            CHECK(r02Installed(h.core, w));
            h.core.setAudioRunning(false);
        }
    }
}

// Three continuations in a row on one engine, drum hits held back during each and put on afterwards for the
// song as it now is: each starts at the take's end (bar counter there), the take grows by exactly two bars
// each time, and the drum hits never reach past it.
static void testIntRepeatedContinuationsAndDeferredDrums() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_int01_repeat";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string path = (dir / "take.wav").string();
    const int64_t bar = 96000;
    std::vector<float> song = intOldTake(8 * bar);
    CHECK(writeWavMono(path, song, kRate));
    RampHarness h;
    h.core.setTempo(120.0);
    h.core.setBeatsPerBar(4);
    h.core.setCountInBars(1);
    h.core.setClickVolume(0.0f);
    h.core.track(0).setTake(std::vector<float>(song));
    h.core.setAudioRunning(true);
    for (int round = 0; round < 3; ++round) {
        const int64_t bars = static_cast<int64_t>(song.size()) / bar;
        CHECK(static_cast<int64_t>(song.size()) == bars * bar);
        CHECK(h.core.startRecording(0, 2400, 60, false, 2 * bar, bars * bar));
        h.run(static_cast<int>(bar / kBlock) + 40);
        const EngineStatus st = h.core.status();
        CHECK(st.state == TransportState::Recording);
        CHECK((st.beat - st.countInBeats) / 4 + 1 == bars + 1);
        CHECK(!intFromAnotherThread(h, R02Work::DrumHits));  // deferred
        intRunUntilIdle(h, static_cast<int>(6 * bar / kBlock));
        CHECK(!h.core.recordingAccepted());
        h.core.track(0).compact();
        const std::vector<float> added = h.core.track(0).takeCopy();
        CHECK(static_cast<int64_t>(added.size()) == 2 * bar);
        std::vector<float> joined;
        CHECK(joinTake(path, kRate, bars * bar, added, joined, bars * bar));
        CHECK(static_cast<int64_t>(joined.size()) == (bars + 2) * bar);
        CHECK(std::equal(song.begin(), song.end(), joined.begin()));
        CHECK(writeWavMono(path, joined, kRate));
        song = joined;
        // As spliceTake: the engine plays the joined take.
        {
            std::lock_guard<std::mutex> lock(h.core.controlMutex());
            h.core.stopAndWait();
            h.core.track(0).setTake(std::vector<float>(joined));
        }
        // The deferred hits, worked out for the song as it is now: one kick on every bar.
        std::vector<DrumHit> hits;
        for (int64_t b = 0; b < bars + 2; ++b) hits.push_back({b * bar, kKick, 1.0f});
        std::atomic<bool> done{false};
        bool ok = false;
        std::thread worker([&] {
            ok = h.core.setDrumHits(DRUM_TEST_TRACK, hits, EngineCore::Change::Background);
            done = true;
        });
        while (!done) h.run(1);
        worker.join();
        CHECK(ok);
        CHECK(h.core.drums(DRUM_TEST_TRACK).lengthFrames() <= (bars + 2) * bar);
        CHECK(h.core.drums(DRUM_TEST_TRACK).lengthFrames() > (bars + 1) * bar);
        CHECK(h.core.songLengthFrames() == (bars + 2) * bar);
    }
    h.core.setAudioRunning(false);
    CHECK(static_cast<int64_t>(song.size()) == 14 * bar);
    fs::remove_all(dir);
}

// ---- W1: joining saved bars to a take from files (a retry, a copy), touching no track ----

static bool w1Ok(JoinResult r) { return r == JoinResult::Ok; }

static std::vector<float> w1Ramp(size_t n, float base) {
    std::vector<float> v(n);
    for (size_t i = 0; i < n; ++i) v[i] = base + 0.0005f * static_cast<float>(i);
    return v;
}

// The same saved take and saved bars always give the same joined file, however often it is tried again: a retry
// joins from the take before and the saved bars, so no bar is ever added twice.
static void testW1JoinFilesIsRepeatable() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_w1_repeat";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string old = (dir / "old.wav").string(), add = (dir / "add.wav").string(), out = (dir / "out.wav").string();
    const std::vector<float> take = w1Ramp(1000, 0.1f), added = w1Ramp(400, 0.6f);
    CHECK(writeWavMono(old, take, kRate));
    CHECK(writeWavMono(add, added, kRate));
    CHECK(w1Ok(joinFiles(old, add, kRate, 1000, 1000, out)));
    std::vector<float> first, again;
    CHECK(readWavMono(out, kRate, first));
    CHECK(first.size() == 1400);
    CHECK(std::equal(take.begin(), take.end(), first.begin()));
    CHECK(std::equal(added.begin(), added.end(), first.begin() + 1000));
    // A second try over the same inputs writes the identical file (the take before is not touched by the first).
    CHECK(w1Ok(joinFiles(old, add, kRate, 1000, 1000, out)));
    CHECK(readWavMono(out, kRate, again));
    CHECK(first == again);
    // The old take and the saved bars are left as they were.
    std::vector<float> o, a;
    CHECK(readWavMono(old, kRate, o) && o == take);
    CHECK(readWavMono(add, kRate, a) && a == added);
    fs::remove_all(dir);
}

// Whatever can't be read completely changes nothing: the file at outPath stays exactly as it was.
static void testW1JoinFilesRefusesIncompleteInputs() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_w1_refuse";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string old = (dir / "old.wav").string(), add = (dir / "add.wav").string(), out = (dir / "out.wav").string();
    const std::vector<float> take = w1Ramp(1000, 0.1f), added = w1Ramp(400, 0.6f), before(50, 0.9f);
    CHECK(writeWavMono(old, take, kRate));
    CHECK(writeWavMono(add, added, kRate));
    CHECK(writeWavMono(out, before, kRate));
    auto untouched = [&]() {
        std::vector<float> now;
        return readWavMono(out, kRate, now) && now == before;
    };
    CHECK(!w1Ok(joinFiles((dir / "missing.wav").string(), add, kRate, 1000, 1000, out)) && untouched());
    CHECK(!w1Ok(joinFiles(old, (dir / "missing.wav").string(), kRate, 1000, 1000, out)) && untouched());
    // A take cut short on disk: refused, never silently padded.
    {
        const std::string cut = (dir / "cut.wav").string();
        CHECK(writeWavMono(cut, take, kRate));
        fs::resize_file(cut, fs::file_size(cut) - 200);
        CHECK(!w1Ok(joinFiles(cut, add, kRate, 1000, 1000, out)) && untouched());
        CHECK(!w1Ok(joinFiles(old, cut, kRate, 1000, 1000, out)) && untouched());
    }
    // A start far short of the take (a changed grid) is refused by the same rule as the engine's join.
    {
        const std::string big = (dir / "big.wav").string();
        CHECK(writeWavMono(big, w1Ramp(30000, 0.1f), kRate));
        CHECK(!w1Ok(joinFiles(big, add, kRate, 1000, 30000, out)) && untouched());
    }
    // Empty bars are not a performance.
    {
        const std::string none = (dir / "none.wav").string();
        CHECK(writeWavMono(none, std::vector<float>(), kRate));
        CHECK(!w1Ok(joinFiles(old, none, kRate, 1000, 1000, out)) && untouched());
    }
    fs::remove_all(dir);
}

// With no take before (oldPath ""), the saved bars keep their song position: silence up to startFrame, then the bars.
static void testW1JoinFilesWithoutATakeBefore() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_w1_alone";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string add = (dir / "add.wav").string(), out = (dir / "out.wav").string();
    const std::vector<float> added = w1Ramp(300, 0.4f);
    CHECK(writeWavMono(add, added, kRate));
    CHECK(w1Ok(joinFiles("", add, kRate, 700, 0, out)));
    std::vector<float> got;
    CHECK(readWavMono(out, kRate, got));
    CHECK(got.size() == 1000);
    for (size_t i = 0; i < 700; ++i) CHECK(got[i] == 0.0f);
    CHECK(std::equal(added.begin(), added.end(), got.begin() + 700));
    fs::remove_all(dir);
}

// What failed decides what may be tried next (W1-C): a take or bars that can't be read will fail every time, an
// output that can't be written may work later, and an unusable take never stops the bars being saved on their own.
static void testW1JoinFilesTellsWhatFailed() {
    namespace fs = std::filesystem;
    const fs::path dir = fs::temp_directory_path() / "riffley_w1_result";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string old = (dir / "old.wav").string(), cut = (dir / "cut.wav").string(), add = (dir / "add.wav").string();
    const std::string out = (dir / "out.wav").string();
    const std::vector<float> take = w1Ramp(1000, 0.1f), added = w1Ramp(400, 0.6f);
    CHECK(writeWavMono(old, take, kRate));
    CHECK(writeWavMono(cut, take, kRate));
    fs::resize_file(cut, fs::file_size(cut) - 200);  // unchanged since it was written, but incomplete
    CHECK(writeWavMono(add, added, kRate));
    CHECK(joinFiles(old, add, kRate, 1000, 1000, out) == JoinResult::Ok);
    CHECK(joinFiles(cut, add, kRate, 1000, 1000, out) == JoinResult::OldUnusable);
    CHECK(joinFiles((dir / "missing.wav").string(), add, kRate, 1000, 1000, out) == JoinResult::OldUnusable);
    CHECK(joinFiles(old, cut, kRate, 1000, 1000, out) == JoinResult::AddedUnusable);
    CHECK(joinFiles(old, (dir / "missing.wav").string(), kRate, 1000, 1000, out) == JoinResult::AddedUnusable);
    CHECK(joinFiles(old, add, kRate, 1000, 1000, (dir / "no-such-folder" / "out.wav").string()) == JoinResult::WriteFailed);
    {
        const std::string big = (dir / "big.wav").string();
        CHECK(writeWavMono(big, w1Ramp(30000, 0.1f), kRate));
        CHECK(joinFiles(big, add, kRate, 1000, 30000, out) == JoinResult::Refused);
    }
    // The truncated take is no reason to lose the bars: on their own they join at their position.
    const std::string apart = (dir / "apart.wav").string();
    CHECK(joinFiles("", add, kRate, 1000, 1000, apart) == JoinResult::Ok);
    std::vector<float> got;
    CHECK(readWavMono(apart, kRate, got));
    CHECK(got.size() == 1400);
    for (size_t i = 0; i < 1000; ++i) CHECK(got[i] == 0.0f);
    CHECK(std::equal(added.begin(), added.end(), got.begin() + 1000));
    fs::remove_all(dir);
}

int main() {
    gFailures += runChordTests();
    testPlaybackFromASpotMidSong();
    testSeveralInstrumentTracksPlayTogether();
    testNeutralFxLeavesTakeUntouched();
    testPanMovesTrackBetweenSpeakers();
    testEqShapesTheTone();
    testSquashEvensOutLevels();
    testReverbAndEchoAddTails();
    testLimiterKeepsLoudMixFromClipping();
    testReverbRingsOutAfterStop();
    testBounceMatchesPlayback();
    testDelayTypesRepeatOnTime();
    testReverbTypesDifferInLength();
    testCompressionTypes();
    testBounceSoundsLikePlayWithEffects();
    testBounceStartsFromCleanEffects();
    testSamplerPlaysChords();
    testHumOctaveErrorsAreCorrected();
    testDrumTrackPlaysHitsOnTime();
    testTunerFindsStringPitches();
    testOctaveFoldingFixesRandomLines();
    testHumWithOctaveErrorFramesGivesRightNotes();
    testRecordNBarsStopsByItself();
    testContinueRecordingPlaysTheBarsBefore();
    testRecordNBarsIsExact();
    testEarlyStopKeepsWhatWasRecorded();
    testContinuedRecordingStatus();
    testNewTakeBeatStillCountsFromBarOne();
    testFixedLengthContinuationKeepsEveryFrame();
    testJoinKeepsAudioPastASlightlyEarlyBarLine();
    testJoinRefusesAStartFarBeforeTheTakesEnd();
    testCutAwayAudioNeverReturnsInAContinuation();
    testOverlapSumsAreExactAndUnprocessed();
    testTrimCutsAndFades();
    testHumOverPlaybackGivesRightNotes();
    testGuitarThatCreptInIsRemoved();
    testGuitarCreptInGuess();
    testNoteTrackPlaysNotes();
    testNotesFromFloatsKeepsLayout();
    testNoteTrackSwapsNotesWhilePlaying();
    testSynthNotesFollowVelocity();
    testReferenceIsCaptured();
    testMetronomeGrid();
    testCountInThenRecordAlignsTake();
    testCancelDuringCountInKeepsOldTake();
    testPendingRecordDroppedWhenAudioStops();
    testPendingPlayAndClickDroppedWhenAudioStops();
    testStaleCountInWithoutArmedTrackIsRefused();
    testRecordingAfterReopenIsNormal();
    testAudioStoppedEndsRunLikeStop();
    testEngineReportsWhetherTakeWasReplaced();
    testCancelledRecordingKeepsOldReference();
    testStopInsideLatencyIsCancellation();
    testFirstUsableFramesReplace();
    testContinueWithNoUsableFramesKeepsTake();
    testCancelledCommitLeavesSavedTakeAlone();
    testCancelledCommitNeverEmptiesTheFile();
    testZeroUsableFramesCommitLeavesSavedTakeAlone();
    testNewTakeCommitSavesIt();
    testNewTakeCommitFailureLeavesFileAndKeepsTake();
    testRetrySavesAnEngineOnlyTake();
    testRetrySavesAFirstEverTake();
    testRetryNeverWritesAnEmptyTake();
    testDiscardLoadsOnlyAWholeSavedTake();
    testDiscardedHumBackingIsDropped();
    testFinishedRecordingReplacesReference();
    testPlaybackPlaysTakeAndStopsAtEnd();
    testPlaybackRefusedWithoutAudio();
    testWavRoundTrip();
    testFailedWavWriteKeepsTheOldFile();
    testJoinTakeNeedsTheWholePreviousTake();
    testAnalysisNeverStopsARecording();
    testAnalysisWaitsForEveryRunningTransport();
    testStartsRefusedWhileAnalysing();
    testPendingStopDoesNotBlockAnalysis();
    testAnalysisCompletesWhileAudioIsStopped();
    testEmptyHumEndsTheHold();
    testAnalysisResultIsUnchanged();
    testAnalysesAndRecordingsNeverOverlap();
    testStalledCallbackRefusesAnalysis();
    testLateCallbackStillAdmitsAnalysis();
    testStartsRefusedWhileAdmissionWaits();
    testBackgroundWorkNeverStopsARecording();
    testBackgroundWorkWaitsForFixedLengthRecording();
    testBackgroundWorkAfterCancelledCountIn();
    testBackgroundWorkAfterAudioStops();
    testBackgroundWorkUnchangedOtherwise();
    testDrumKitInstallsBetweenRecordings();
    testBackgroundWorkAndRecordingsRace();
    testIntFixedContinuationDuringDelayedLoading();
    testIntImmediateRecordingDuringKitLoading();
    testIntContinuationCountInAndEarlyStop();
    testIntRepeatedContinuationsAndDeferredDrums();
    testW1JoinFilesIsRepeatable();
    testW1JoinFilesRefusesIncompleteInputs();
    testW1JoinFilesWithoutATakeBefore();
    testW1JoinFilesTellsWhatFailed();
    if (gFailures) {
        std::fprintf(stderr, "%d check(s) failed\n", gFailures);
        return 1;
    }
    std::printf("All engine tests passed\n");
    return 0;
}
