#include "OboeEngine.h"

#include <android/log.h>

#include <algorithm>
#include <cmath>

#define LOG_TAG "RiffleyEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace riffley {

OboeEngine::OboeEngine() : mSelf(this, [](OboeEngine*) {}) {}

OboeEngine::~OboeEngine() { stop(); }

bool OboeEngine::start(bool withInput, bool phoneEchoCancel) {
    std::lock_guard<std::mutex> lock(mStreamLock);
    mWantInput = withInput;
    mPhoneEchoCancel = phoneEchoCancel;
    closeStreams();
    return openStreams(withInput, phoneEchoCancel);
}

void OboeEngine::stop() {
    std::lock_guard<std::mutex> lock(mStreamLock);
    closeStreams();
}

bool OboeEngine::openStreams(bool withInput, bool phoneEchoCancel) {
    oboe::AudioStreamBuilder out;
    out.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            // The song always runs at 48 kHz, whatever device is in use, so
            // takes keep their speed when headphones come and go. Most phones
            // run at 48 kHz natively; others get resampled by Oboe.
            ->setSampleRate(kSongSampleRate)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setUsage(oboe::Usage::Media)
            ->setContentType(oboe::ContentType::Music)
            ->setDataCallback(mSelf)
            ->setErrorCallback(mSelf);
    oboe::Result r = out.openStream(mOut);
    if (r != oboe::Result::OK) {
        LOGW("Output open failed: %s", oboe::convertToText(r));
        mOut.reset();
        return false;
    }
    // Two bursts of buffering: low latency with some protection from glitches.
    mOut->setBufferSizeInFrames(mOut->getFramesPerBurst() * 2);
    const int sampleRate = mOut->getSampleRate();

    if (withInput) {
        // Unprocessed = no automatic gain or noise suppression, best for
        // instruments. Not every phone has it, so fall back step by step.
        std::vector<oboe::InputPreset> presets;
        if (phoneEchoCancel) presets.push_back(oboe::InputPreset::VoiceCommunication);
        presets.insert(presets.end(), {oboe::InputPreset::Unprocessed, oboe::InputPreset::VoiceRecognition,
                                       oboe::InputPreset::Generic});
        for (oboe::InputPreset preset : presets) {
            oboe::AudioStreamBuilder in;
            in.setDirection(oboe::Direction::Input)
                    ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                    ->setSharingMode(oboe::SharingMode::Exclusive)
                    ->setFormat(oboe::AudioFormat::Float)
                    ->setChannelCount(oboe::ChannelCount::Mono)
                    ->setSampleRate(sampleRate)
                    ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
                    ->setInputPreset(preset)
                    ->setErrorCallback(mSelf);
            r = in.openStream(mIn);
            if (r == oboe::Result::OK) break;
            LOGW("Input open failed with preset %d: %s", static_cast<int>(preset), oboe::convertToText(r));
            mIn.reset();
        }
        if (mIn) {
            const int32_t cap = std::max<int32_t>(mIn->getBufferCapacityInFrames(), 8192);
            mInputBuffer.assign(static_cast<size_t>(cap), 0.0f);
        }
    }
    if (mInputBuffer.empty()) mInputBuffer.assign(8192, 0.0f);

    mCore.setSampleRate(sampleRate);
    if (mIn) mIn->requestStart();
    r = mOut->requestStart();
    if (r != oboe::Result::OK) {
        LOGW("Output start failed: %s", oboe::convertToText(r));
        closeStreams();
        return false;
    }
    mCore.setAudioRunning(true);
    LOGI("Streams open: %d Hz, burst %d, input %s", sampleRate, mOut->getFramesPerBurst(),
         mIn ? "yes" : "no");
    return true;
}

void OboeEngine::closeStreams() {
    mCore.setAudioRunning(false);
    if (mOut) {
        mOut->stop();
        mOut->close();
        mOut.reset();
    }
    if (mIn) {
        mIn->stop();
        mIn->close();
        mIn.reset();
    }
    // No audio thread now, so the core can be put back to Idle directly. A
    // command the audio thread never took is dropped here: it must not run
    // when the streams reopen (headphones, mic on or off, app back in front).
    mCore.audioStopped();
}

void OboeEngine::updateOutputLatency() {
    if (!mOut) return;
    auto latency = mOut->calculateLatencyMillis();
    const double ms = latency ? latency.value()
                              : 1000.0 * mOut->getBufferSizeInFrames() / mOut->getSampleRate();
    mCore.setOutputLatencyFrames(static_cast<int>(ms * mOut->getSampleRate() / 1000.0));
}

int64_t OboeEngine::estimateRoundTripFrames(int userOffsetMs) {
    std::lock_guard<std::mutex> lock(mStreamLock);
    if (!mOut) return 0;
    const int rate = mOut->getSampleRate();
    auto outLatency = mOut->calculateLatencyMillis();
    double ms = outLatency ? outLatency.value() : 1000.0 * mOut->getBufferSizeInFrames() / rate;
    if (mIn) {
        auto inLatency = mIn->calculateLatencyMillis();
        ms += inLatency ? inLatency.value() : 1000.0 * mIn->getFramesPerBurst() * 2 / rate;
    }
    ms += userOffsetMs;
    LOGI("Round-trip latency estimate: %.1f ms (user offset %d ms)", ms, userOffsetMs);
    return std::max<int64_t>(0, std::llround(ms * rate / 1000.0));
}

oboe::DataCallbackResult OboeEngine::onAudioReady(oboe::AudioStream* stream, void* audioData,
                                                  int32_t numFrames) {
    int inputFrames = 0;
    if (mIn) {
        // Take everything that has arrived (timeout 0 = never block), which
        // keeps the input latency at its minimum.
        auto result = mIn->read(mInputBuffer.data(), static_cast<int32_t>(mInputBuffer.size()), 0);
        if (result) inputFrames = result.value();
        // Mic boost. Unprocessed input has no automatic gain, so it is often quiet.
        const float gain = mCore.inputGain();
        if (gain != 1.0f) {
            float* in = mInputBuffer.data();
            for (int i = 0; i < inputFrames; ++i) in[i] = std::clamp(in[i] * gain, -1.0f, 1.0f);
        }
    }
    mCore.render(mInputBuffer.data(), inputFrames, static_cast<float*>(audioData), numFrames,
                 stream->getChannelCount());
    // Refresh now and then so the visual metronome tracks the real output latency.
    static thread_local int counter = 0;
    if (++counter % 64 == 0) updateOutputLatency();
    return oboe::DataCallbackResult::Continue;
}

void OboeEngine::onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) {
    LOGW("Stream error %s, reopening", oboe::convertToText(error));
    // E.g. headphones were plugged in or out. Reopen on the new device.
    std::lock_guard<std::mutex> lock(mStreamLock);
    if (stream != mOut.get() && stream != mIn.get()) return;  // already handled
    closeStreams();
    openStreams(mWantInput, mPhoneEchoCancel);
}

}  // namespace riffley
