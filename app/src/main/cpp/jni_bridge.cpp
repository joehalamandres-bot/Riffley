// JNI functions for com.riffley.app.audio.NativeEngine.
#include <jni.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <string>
#include <vector>

#include "OboeEngine.h"
#include "core/ChordDetector.h"
#include "core/HumAnalyzer.h"
#include "core/HumTake.h"
#include "core/TakeCommit.h"
#include "core/Tuner.h"
#include "core/WavFile.h"

using riffley::EngineCore;
using riffley::OboeEngine;
using riffley::FxSettings;

namespace {
OboeEngine* engine(jlong handle) { return reinterpret_cast<OboeEngine*>(handle); }
bool validTrack(jint track) { return track >= 0 && track < riffley::kMaxTracks; }
EngineCore::Change changeKind(jboolean background) {
    return background ? EngineCore::Change::Background : EngineCore::Change::Deliberate;
}

std::string toString(JNIEnv* env, jstring s) {
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}
}  // namespace

#define JNI_FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_riffley_app_audio_NativeEngine_##name

JNI_FN(jlong, nativeCreate)(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new OboeEngine());
}

JNI_FN(void, nativeDestroy)(JNIEnv*, jobject, jlong h) { delete engine(h); }

JNI_FN(jboolean, nativeStart)(JNIEnv*, jobject, jlong h, jboolean withInput, jboolean phoneEchoCancel) {
    return engine(h)->start(withInput, phoneEchoCancel);
}

JNI_FN(void, nativeStop)(JNIEnv*, jobject, jlong h) { engine(h)->stop(); }

JNI_FN(jboolean, nativeHasInput)(JNIEnv*, jobject, jlong h) { return engine(h)->hasInput(); }

JNI_FN(void, nativeSetTempo)(JNIEnv*, jobject, jlong h, jdouble bpm) { engine(h)->core().setTempo(bpm); }

JNI_FN(void, nativeSetBeatsPerBar)(JNIEnv*, jobject, jlong h, jint beats) {
    engine(h)->core().setBeatsPerBar(beats);
}

JNI_FN(void, nativeSetCountInBars)(JNIEnv*, jobject, jlong h, jint bars) {
    engine(h)->core().setCountInBars(bars);
}

JNI_FN(void, nativeSetClickVolume)(JNIEnv*, jobject, jlong h, jfloat v) {
    engine(h)->core().setClickVolume(v);
}

JNI_FN(void, nativeSetClickWhileRecording)(JNIEnv*, jobject, jlong h, jboolean on) {
    engine(h)->core().setClickWhileRecording(on);
}

JNI_FN(void, nativeSetClickWhilePlaying)(JNIEnv*, jobject, jlong h, jboolean on) {
    engine(h)->core().setClickWhilePlaying(on);
}

JNI_FN(void, nativeSetInputGainDb)(JNIEnv*, jobject, jlong h, jfloat db) {
    engine(h)->core().setInputGainDb(db);
}

JNI_FN(jboolean, nativeStartRecording)(JNIEnv*, jobject, jlong h, jint track, jint userOffsetMs,
                                       jint maxSeconds, jboolean captureReference, jlong stopAtSongFrame,
                                       jlong songStartFrame) {
    if (!validTrack(track) || !engine(h)->hasInput()) return false;
    const int64_t latency = engine(h)->estimateRoundTripFrames(userOffsetMs);
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    return core.startRecording(track, latency, maxSeconds, captureReference, stopAtSongFrame, songStartFrame);
}

JNI_FN(jboolean, nativeStartPlayback)(JNIEnv*, jobject, jlong h, jlong fromFrame) {
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    return core.startPlayback(fromFrame);
}

JNI_FN(jboolean, nativeStartClickOnly)(JNIEnv*, jobject, jlong h) {
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    return core.startClickOnly();
}

JNI_FN(void, nativeStopTransport)(JNIEnv*, jobject, jlong h) { engine(h)->core().stop(); }

// Fills `out` with: state, sampleRate, beat, beatsPerBar, countInBeats,
// songFrame, recordedFrames, armedTrack, inputPeak, latencyFrames.
JNI_FN(void, nativeGetStatus)(JNIEnv* env, jobject, jlong h, jdoubleArray out) {
    const riffley::EngineStatus s = engine(h)->core().status();
    const jdouble values[] = {static_cast<double>(s.state),
                              static_cast<double>(s.sampleRate),
                              static_cast<double>(s.beat),
                              static_cast<double>(s.beatsPerBar),
                              static_cast<double>(s.countInBeats),
                              static_cast<double>(s.songFrame),
                              static_cast<double>(s.recordedFrames),
                              static_cast<double>(s.armedTrack),
                              static_cast<double>(s.inputPeak),
                              static_cast<double>(s.latencyFrames)};
    const jsize n = std::min<jsize>(env->GetArrayLength(out), sizeof(values) / sizeof(values[0]));
    env->SetDoubleArrayRegion(out, 0, n, values);
}

// True once the last recording on `track` really replaced its take (it got past
// the count-in); false when it was cancelled during the count-in.
JNI_FN(jboolean, nativeTakeReplaced)(JNIEnv*, jobject, jlong h, jint track) {
    if (!validTrack(track)) return false;
    return engine(h)->core().track(track).replacedByRecording();
}

JNI_FN(jlong, nativeTrackLength)(JNIEnv*, jobject, jlong h, jint track) {
    if (!validTrack(track)) return 0;
    return engine(h)->core().track(track).lengthFrames();
}

// Peaks for a waveform: framesPerBucket frames per value. live = the
// recording in progress. Returns how many buckets hold audio.
JNI_FN(jint, nativeGetPeaks)(JNIEnv* env, jobject, jlong h, jint track, jlong framesPerBucket,
                             jboolean live, jfloatArray out) {
    if (!validTrack(track)) return 0;
    const jsize n = env->GetArrayLength(out);
    std::vector<float> peaks(static_cast<size_t>(n));
    const int filled = engine(h)->core().track(track).peaks(peaks.data(), n, framesPerBucket, live);
    env->SetFloatArrayRegion(out, 0, n, peaks.data());
    return filled;
}

// Called after a recording ends: trims the latency off the take, frees the
// spare buffer and writes the take to `path`.
JNI_FN(jboolean, nativeCommitTake)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    // Writes only a take that a recording really replaced (see core/TakeCommit.h);
    // a cancelled one leaves the file alone and counts as done.
    return riffley::commitTake(engine(h)->core(), track, toString(env, path)) != riffley::CommitResult::Failed;
}

// Retry of a failed save: writes the take the engine holds, replaced just now or not.
JNI_FN(jboolean, nativeSaveTake)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    return riffley::saveEngineTake(engine(h)->core(), track, toString(env, path));
}

// Drops what played under a hum (its take stays).
JNI_FN(void, nativeClearReference)(JNIEnv*, jobject, jlong h, jint track) {
    if (!validTrack(track)) return;
    riffley::clearReference(engine(h)->core(), track);
}

// Loads a take (or, with reference, what played under it) only if all of it can be read.
JNI_FN(jboolean, nativeLoadWhole)(JNIEnv* env, jobject, jlong h, jint track, jstring path, jboolean reference) {
    if (!validTrack(track)) return false;
    return riffley::loadWhole(engine(h)->core(), track, toString(env, path), reference);
}

namespace {
// samples[0, end) + (times - 1) more copies of samples[start, end) + samples[end, ...).
std::vector<float> repeatRange(const std::vector<float>& in, int64_t start, int64_t end, int times) {
    std::vector<float> src = in;
    if (static_cast<int64_t>(src.size()) < end) src.resize(static_cast<size_t>(end), 0.0f);
    std::vector<float> out(src.begin(), src.begin() + end);
    for (int k = 1; k < times; ++k) out.insert(out.end(), src.begin() + start, src.begin() + end);
    out.insert(out.end(), src.begin() + end, src.end());
    return out;
}

// samples with [start, end) taken out.
std::vector<float> removeRange(const std::vector<float>& in, int64_t start, int64_t end) {
    const int64_t n = static_cast<int64_t>(in.size());
    const int64_t a = std::min(start, n);
    const int64_t b = std::min(end, n);
    std::vector<float> out(in.begin(), in.begin() + a);
    out.insert(out.end(), in.begin() + b, in.end());
    return out;
}
}  // namespace

// Repeats song frames [start, end) of a track's take (and of what was played
// while it was recorded) so they play `times` times in a row; everything after
// moves later. Stops the transport.
JNI_FN(void, nativeRepeatFrames)(JNIEnv*, jobject, jlong h, jint track, jlong start, jlong end, jint times) {
    if (!validTrack(track) || start < 0 || end <= start || times < 2) return;
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    riffley::Track& t = core.track(track);
    const std::vector<float> take = t.takeCopy();
    if (take.empty()) return;
    const int64_t playEnd = t.playEnd();
    t.setTake(repeatRange(take, start, end, times));
    const std::vector<float> ref = t.referenceCopy();
    if (!ref.empty()) t.setReference(repeatRange(ref, start, end, times));
    if (playEnd >= 0) t.setPlayEnd(playEnd >= end ? playEnd + (end - start) * (times - 1) : playEnd);
}

// Takes song frames [start, end) out of a track's take (and of what was played
// while it was recorded); everything after moves earlier. Stops the transport.
JNI_FN(void, nativeDeleteFrames)(JNIEnv*, jobject, jlong h, jint track, jlong start, jlong end) {
    if (!validTrack(track) || start < 0 || end <= start) return;
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    riffley::Track& t = core.track(track);
    const std::vector<float> take = t.takeCopy();
    if (take.empty()) return;
    const int64_t playEnd = t.playEnd();
    t.setTake(removeRange(take, start, end));
    const std::vector<float> ref = t.referenceCopy();
    if (!ref.empty()) t.setReference(removeRange(ref, start, end));
    if (playEnd >= 0) t.setPlayEnd(playEnd >= end ? playEnd - (end - start) : std::min(playEnd, start));
}

// After a recording that continued the song from startFrame: puts the old
// take (read from oldPath) before it, cut or padded with silence to
// startFrame (never dropping audio before keepUntil, the end of the old take as
// it was shown: see joinTake), and saves the joined take to outPath. False, with the engine
// and the file at outPath left as they were, if the old take can't be read
// completely or the joined take can't be written.
JNI_FN(jboolean, nativeSpliceTake)(JNIEnv* env, jobject, jlong h, jint track, jstring oldPath, jlong startFrame,
                                   jlong keepUntil, jstring outPath) {
    if (!validTrack(track) || startFrame < 0) return false;
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    riffley::Track& t = core.track(track);
    // The take before must be read completely: if not, nothing is written and the engine is left as it was.
    std::vector<float> joined;
    if (!riffley::joinTake(toString(env, oldPath), core.sampleRate(), startFrame, t.takeCopy(), joined, keepUntil)) return false;
    // Replaces the file only once the joined take is complete; the engine follows only if it was saved.
    if (!riffley::writeWavMono(toString(env, outPath), joined, core.sampleRate())) return false;
    t.setTake(std::move(joined));
    return true;
}

// File to file, touching no track: the take at oldPath ("" = none) joined with the new bars saved at addedPath (see
// joinFiles). For a retry or a copy of bars that couldn't be joined the first time; the engine is left as it is.
JNI_FN(jboolean, nativeJoinFiles)(JNIEnv* env, jobject, jlong h, jstring oldPath, jstring addedPath, jlong startFrame,
                                  jlong keepUntil, jstring outPath) {
    if (startFrame < 0) return false;
    return riffley::joinFiles(toString(env, oldPath), toString(env, addedPath), engine(h)->core().sampleRate(), startFrame,
                              keepUntil, toString(env, outPath));
}

JNI_FN(jboolean, nativeLoadTrack)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    std::vector<float> samples;
    if (!riffley::readWavMono(toString(env, path), core.sampleRate(), samples)) return false;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    core.track(track).setTake(std::move(samples));
    return true;
}

// Like nativeLoadTrack, but true only if the file held all the audio its header
// promises. A damaged file is still loaded as far as it goes, as when opening.
JNI_FN(jboolean, nativeLoadTrackChecked)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    std::vector<float> samples;
    bool complete = false;
    if (!riffley::readWavMono(toString(env, path), core.sampleRate(), samples, &complete)) return false;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    core.track(track).setTake(std::move(samples));
    return complete;
}

JNI_FN(void, nativeClearTrack)(JNIEnv*, jobject, jlong h, jint track) {
    if (!validTrack(track)) return;
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    core.track(track).clear();
}

JNI_FN(void, nativeSetTrackMuted)(JNIEnv*, jobject, jlong h, jint track, jboolean audioMuted, jboolean notesMuted) {
    if (!validTrack(track)) return;
    engine(h)->core().track(track).muted.store(audioMuted);
    engine(h)->core().notes(track).muted.store(notesMuted);
    engine(h)->core().drums(track).muted.store(notesMuted);  // a track's drums count as its notes
}

JNI_FN(void, nativeSetTrackGain)(JNIEnv*, jobject, jlong h, jint track, jfloat audioGain, jfloat notesGain) {
    if (!validTrack(track)) return;
    engine(h)->core().track(track).gain.store(std::clamp(audioGain, 0.0f, 8.0f));
    engine(h)->core().notes(track).gain.store(std::clamp(notesGain, 0.0f, 2.0f));
    engine(h)->core().drums(track).gain.store(std::clamp(notesGain, 0.0f, 2.0f));
}

// A track's effects, in FxSettings order: low cut Hz, bass dB, middle dB,
// treble dB, squash 0..1, pan -1..1, reverb send 0..1, echo send 0..1,
// reverb type, delay type, compression type (see the enums in Effects.h).
// Safe while playing: the audio thread picks the change up on its next frame.
JNI_FN(void, nativeSetTrackFx)(JNIEnv* env, jobject, jlong h, jint track, jfloatArray values) {
    if (!validTrack(track)) return;
    float v[FxSettings::kCount] = {};
    const jsize n = std::min<jsize>(env->GetArrayLength(values), FxSettings::kCount);
    env->GetFloatArrayRegion(values, 0, n, v);
    engine(h)->core().fx(track).set(FxSettings::fromArray(v, n));
}

// One velocity layer (0 = softest) of a drum piece, mono at the engine's rate.
// background: never stop a recording (R02); false = refused while a recording
// is accepted, nothing changed, try again once it is over.
JNI_FN(jboolean, nativeLoadDrumSample)(JNIEnv* env, jobject, jlong h, jint piece, jint layer, jfloatArray samples,
                                       jboolean background) {
    std::vector<float> data(static_cast<size_t>(env->GetArrayLength(samples)));
    env->GetFloatArrayRegion(samples, 0, static_cast<jsize>(data.size()), data.data());
    return engine(h)->core().loadDrumLayer(piece, layer, std::move(data), changeKind(background));
}

// One recorded note of a sampled instrument (see assets/instruments). Stops the transport.
JNI_FN(void, nativeLoadInstrumentZone)(JNIEnv* env, jobject, jlong h, jint instrument, jint layer, jfloat root,
                                       jint sourceRate, jfloatArray samples) {
    if (instrument < riffley::kFirstSampled || instrument >= riffley::kInstrumentCount) return;
    riffley::SampledInstrument::Zone zone;
    zone.root = root;
    zone.layer = layer;
    zone.sourceRate = sourceRate;
    zone.data.resize(static_cast<size_t>(env->GetArrayLength(samples)));
    env->GetFloatArrayRegion(samples, 0, static_cast<jsize>(zone.data.size()), zone.data.data());
    EngineCore& core = engine(h)->core();
    // No stop: a zone becomes visible to the audio thread only once complete.
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.instrument(instrument).addZone(std::move(zone));
}

// Drum hits as (seconds, piece, velocity 0..1) triples. Stops the transport;
// background: as nativeLoadDrumSample (false = refused, nothing changed).
JNI_FN(jboolean, nativeSetDrumHits)(JNIEnv* env, jobject, jlong h, jint track, jfloatArray hits,
                                    jboolean background) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    const jsize n = env->GetArrayLength(hits) / 3;
    std::vector<float> raw(static_cast<size_t>(n) * 3);
    env->GetFloatArrayRegion(hits, 0, n * 3, raw.data());
    std::vector<riffley::DrumHit> out;
    out.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        const int64_t frame = std::llround(static_cast<double>(raw[i * 3]) * core.sampleRate());
        if (frame >= 0) out.push_back({frame, static_cast<int>(raw[i * 3 + 1]), raw[i * 3 + 2]});
    }
    return core.setDrumHits(track, std::move(out), changeKind(background));
}

// The pitch the mic hears now in Hz, 0 when there is none (tuner).
JNI_FN(jfloat, nativeTunerPitch)(JNIEnv*, jobject, jlong h) {
    EngineCore& core = engine(h)->core();
    return riffley::detectTunerPitch(core.recentInput(4800), core.sampleRate());  // 100 ms
}

JNI_FN(void, nativeTapDrum)(JNIEnv*, jobject, jlong h, jint piece, jfloat velocity) {
    engine(h)->core().tapDrum(piece, velocity);
}

// Where in the song the listener is right now, in seconds (output latency
// taken off). Meaningful while playing.
JNI_FN(jdouble, nativeHeardSongSeconds)(JNIEnv*, jobject, jlong h) {
    EngineCore& core = engine(h)->core();
    const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                std::chrono::steady_clock::now().time_since_epoch()).count();
    return static_cast<double>(core.heardSongFrameAt(now)) / core.sampleRate();
}

JNI_FN(jboolean, nativeSaveTrack)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    std::vector<float> take;
    {
        std::lock_guard<std::mutex> lock(core.controlMutex());
        take = core.track(track).takeCopy();
    }
    return riffley::writeWavMono(toString(env, path), take, core.sampleRate());
}

// The whole song mixed down (as Play sounds, without the click) for export:
// interleaved stereo 16-bit samples; empty when there is nothing to play.
JNI_FN(jshortArray, nativeBounce)(JNIEnv* env, jobject, jlong h, jdouble tailSeconds) {
    EngineCore& core = engine(h)->core();
    std::vector<float> mix;
    {
        std::lock_guard<std::mutex> lock(core.controlMutex());
        mix = core.bounce(tailSeconds);
    }
    std::vector<jshort> pcm(mix.size());
    for (size_t i = 0; i < mix.size(); ++i) {
        pcm[i] = static_cast<jshort>(std::lrint(std::clamp(mix[i], -1.0f, 1.0f) * 32767.0f));
    }
    std::vector<float>().swap(mix);  // free before Java gets its copy
    jshortArray out = env->NewShortArray(static_cast<jsize>(pcm.size()));
    if (out == nullptr) return nullptr;  // out of memory; Java sees the exception
    env->SetShortArrayRegion(out, 0, static_cast<jsize>(pcm.size()), pcm.data());
    return out;
}

// notes: [startSeconds, endSeconds, midiPitch, velocity 0..1] per note.
// Overlapping notes (chords) need a sampled instrument (index 3 and up).
// Stops the transport; background: as nativeLoadDrumSample (false = refused).
JNI_FN(jboolean, nativeSetNotes)(JNIEnv* env, jobject, jlong h, jint track, jfloatArray notes, jint instrument,
                                 jboolean background) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    const jsize n = env->GetArrayLength(notes) / riffley::kNoteStride;
    std::vector<float> raw(static_cast<size_t>(n) * riffley::kNoteStride);
    env->GetFloatArrayRegion(notes, 0, n * riffley::kNoteStride, raw.data());
    std::vector<riffley::Note> out = riffley::notesFromFloats(raw.data(), raw.size(), core.sampleRate());
    return core.setNotes(track, std::move(out), instrument, changeKind(background));
}

// New notes (or sound) for a track while it plays: no stop, see NoteTrack::queueNotes.
JNI_FN(void, nativeQueueNotes)(JNIEnv* env, jobject, jlong h, jint track, jfloatArray notes, jint instrument) {
    if (!validTrack(track)) return;
    EngineCore& core = engine(h)->core();
    // Same layout as nativeSetNotes (this once read 3 floats a note and garbled every live change).
    const jsize n = env->GetArrayLength(notes) / riffley::kNoteStride;
    std::vector<float> raw(static_cast<size_t>(n) * riffley::kNoteStride);
    env->GetFloatArrayRegion(notes, 0, n * riffley::kNoteStride, raw.data());
    std::vector<riffley::Note> out = riffley::notesFromFloats(raw.data(), raw.size(), core.sampleRate());
    const int inst = std::clamp(static_cast<int>(instrument), 0, riffley::kInstrumentCount - 1);
    riffley::SampledInstrument* sampler = inst >= riffley::kFirstSampled ? &core.instrument(inst) : nullptr;
    core.notes(track).queueNotes(std::move(out), static_cast<riffley::Instrument>(inst), sampler);
}

// After a hum take on rawTrack: removes the playback, writes the cleaned
// audio to cleanTrack and returns
// [noteCount, frameSeconds, echoReductionDb, delayMs, echoCancelled,
//  notes (start, end, pitch) x noteCount, pitch track...].
// null (Busy): the transport was running, so nothing was done (core/HumTake);
// analyse again once it is Idle. While this runs, Record, Play and the click
// can't start.
JNI_FN(jfloatArray, nativeAnalyzeHum)(JNIEnv* env, jobject, jlong h, jint rawTrack, jint cleanTrack,
                                       jboolean cancelEcho) {
    if (!validTrack(rawTrack) || !validTrack(cleanTrack)) return env->NewFloatArray(0);
    EngineCore& core = engine(h)->core();
    riffley::HumOptions options;
    options.cancelEcho = cancelEcho;
    riffley::HumTakeResult r = riffley::analyseHumTake(core, rawTrack, cleanTrack, options);
    if (r.outcome == riffley::HumTakeOutcome::Busy) return nullptr;
    const riffley::HumAnalysis& a = r.analysis;

    std::vector<float> out = {static_cast<float>(a.notes.size()), static_cast<float>(a.frameSeconds),
                              a.echoReductionDb, a.delayMs, a.echoCancelled ? 1.0f : 0.0f};
    for (const riffley::HumNote& n : a.notes) {
        out.push_back(static_cast<float>(n.start));
        out.push_back(static_cast<float>(n.end));
        out.push_back(n.pitch);
    }
    out.insert(out.end(), a.pitchTrack.begin(), a.pitchTrack.end());
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

// The playback captured with a hum take, saved so the take can be analysed
// again after the app restarts.
JNI_FN(jboolean, nativeSaveReference)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    std::vector<float> ref;
    {
        std::lock_guard<std::mutex> lock(core.controlMutex());
        ref = core.track(track).referenceCopy();
    }
    if (ref.empty()) return false;
    return riffley::writeWavMono(toString(env, path), ref, core.sampleRate());
}

JNI_FN(jboolean, nativeLoadReference)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    std::vector<float> samples;
    if (!riffley::readWavMono(toString(env, path), core.sampleRate(), samples)) return false;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    core.track(track).setReference(std::move(samples));
    return true;
}

// As nativeLoadTrackChecked, for the reference (what played while recording).
JNI_FN(jboolean, nativeLoadReferenceChecked)(JNIEnv* env, jobject, jlong h, jint track, jstring path) {
    if (!validTrack(track)) return false;
    EngineCore& core = engine(h)->core();
    std::vector<float> samples;
    bool complete = false;
    if (!riffley::readWavMono(toString(env, path), core.sampleRate(), samples, &complete)) return false;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    core.track(track).setReference(std::move(samples));
    return complete;
}

// Trim: the take plays up to `frames` (-1 for all of it).
JNI_FN(void, nativeSetPlayEnd)(JNIEnv*, jobject, jlong h, jint track, jlong frames) {
    if (!validTrack(track)) return;
    engine(h)->core().track(track).setPlayEnd(frames);
}

JNI_FN(jlong, nativeFullLength)(JNIEnv*, jobject, jlong h, jint track) {
    if (!validTrack(track)) return 0;
    return engine(h)->core().track(track).fullLengthFrames();
}

// Chords of a take, one per beat. drones: open-string pitch classes of the
// tuning (may be empty). examples: what the player taught it, per labelled
// beat [weight, root, quality, 12 chroma values]. Returns [keyRoot, minorKey,
// beatCount, then per beat root (-1 none), quality, bass (-1 none),
// confidence, then per beat its 12 chroma values]. Only the part of the take
// that plays (after the trim) counts. Takes a second or two: call off the
// main thread.
JNI_FN(jfloatArray, nativeDetectChords)(JNIEnv* env, jobject, jlong h, jint track, jdouble bpm, jint beatsPerBar,
                                        jintArray drones, jfloatArray examples) {
    if (!validTrack(track)) return env->NewFloatArray(0);
    EngineCore& core = engine(h)->core();
    std::vector<float> take;
    {
        std::lock_guard<std::mutex> lock(core.controlMutex());
        take = core.track(track).takeCopy();
        const int64_t plays = core.track(track).lengthFrames();
        if (plays >= 0 && plays < static_cast<int64_t>(take.size())) take.resize(static_cast<size_t>(plays));
    }
    riffley::ChordOptions options;
    options.bpm = bpm;
    options.beatsPerBar = beatsPerBar;
    const jsize nd = drones ? env->GetArrayLength(drones) : 0;
    if (nd > 0) {
        options.drones.resize(static_cast<size_t>(nd));
        env->GetIntArrayRegion(drones, 0, nd, options.drones.data());
    }
    riffley::ChordProfile profile;
    const jsize ne = examples ? env->GetArrayLength(examples) : 0;
    if (ne >= 15) {
        std::vector<float> ex(static_cast<size_t>(ne));
        env->GetFloatArrayRegion(examples, 0, ne, ex.data());
        for (size_t i = 0; i + 15 <= ex.size(); i += 15) {
            std::array<float, 12> chroma{};
            for (int k = 0; k < 12; ++k) chroma[static_cast<size_t>(k)] = ex[i + 3 + static_cast<size_t>(k)];
            profile.add(chroma, static_cast<int>(ex[i + 1]), static_cast<riffley::ChordQuality>(static_cast<int>(ex[i + 2])), ex[i]);
        }
        options.profile = &profile;
    }
    const riffley::ChordAnalysis a = riffley::detectChords(take, core.sampleRate(), options);
    std::vector<float> out = {static_cast<float>(a.keyRoot), a.minorKey ? 1.0f : 0.0f, static_cast<float>(a.beats.size())};
    for (const riffley::BeatChord& c : a.beats) {
        out.push_back(static_cast<float>(c.root));
        out.push_back(static_cast<float>(static_cast<int>(c.quality)));
        out.push_back(static_cast<float>(c.bass));
        out.push_back(c.confidence);
    }
    for (const auto& c : a.chroma) out.insert(out.end(), c.begin(), c.end());
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(out.size()));
    env->SetFloatArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}
