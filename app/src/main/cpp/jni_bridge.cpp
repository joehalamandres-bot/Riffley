// JNI functions for com.riffley.app.audio.NativeEngine.
#include <jni.h>

#include <algorithm>
#include <string>
#include <vector>

#include "OboeEngine.h"
#include "core/WavFile.h"

using riffley::EngineCore;
using riffley::OboeEngine;

namespace {
OboeEngine* engine(jlong handle) { return reinterpret_cast<OboeEngine*>(handle); }
bool validTrack(jint track) { return track >= 0 && track < riffley::kMaxTracks; }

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

JNI_FN(jboolean, nativeStart)(JNIEnv*, jobject, jlong h, jboolean withInput) {
    return engine(h)->start(withInput);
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
                                       jint maxSeconds) {
    if (!validTrack(track) || !engine(h)->hasInput()) return false;
    const int64_t latency = engine(h)->estimateRoundTripFrames(userOffsetMs);
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    return core.startRecording(track, latency, maxSeconds);
}

JNI_FN(jboolean, nativeStartPlayback)(JNIEnv*, jobject, jlong h) {
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    return core.startPlayback();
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
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    riffley::Track& t = core.track(track);
    t.compact();
    return riffley::writeWavMono(toString(env, path), t.takeCopy(), core.sampleRate());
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

JNI_FN(void, nativeClearTrack)(JNIEnv*, jobject, jlong h, jint track) {
    if (!validTrack(track)) return;
    EngineCore& core = engine(h)->core();
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    core.track(track).clear();
}
