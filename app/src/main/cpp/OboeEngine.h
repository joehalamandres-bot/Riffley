#pragma once

#include <cstring>  // Oboe 1.9.3 headers use memset without including it
#include <memory>
#include <mutex>
#include <vector>

#include <oboe/Oboe.h>

#include "core/EngineCore.h"

namespace riffley {

// Opens a low-latency Oboe output stream (driven by its callback) and a
// matching mono input stream, and runs EngineCore between them: each output
// callback reads all the mic input that has arrived, then renders the mix.
class OboeEngine : public oboe::AudioStreamDataCallback,
                   public oboe::AudioStreamErrorCallback {
public:
    OboeEngine();
    ~OboeEngine() override;

    // Open and start the streams. withInput needs the RECORD_AUDIO permission.
    // phoneEchoCancel: open the mic in voice-call mode, which turns on the
    // phone's own echo canceller (and usually its automatic gain).
    bool start(bool withInput, bool phoneEchoCancel = false);
    void stop();
    bool hasInput() const { return mIn != nullptr; }

    EngineCore& core() { return mCore; }

    // Round-trip latency estimate (output + input) in frames, from the
    // streams' timestamps, plus the user's manual adjustment.
    int64_t estimateRoundTripFrames(int userOffsetMs);

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    bool openStreams(bool withInput, bool phoneEchoCancel);
    void closeStreams();
    void updateOutputLatency();

    std::mutex mStreamLock;
    std::shared_ptr<oboe::AudioStream> mOut;
    std::shared_ptr<oboe::AudioStream> mIn;
    std::shared_ptr<OboeEngine> mSelf;  // non-owning, for Oboe's shared_ptr callbacks
    std::vector<float> mInputBuffer;
    bool mWantInput = false;
    bool mPhoneEchoCancel = false;
    EngineCore mCore;
};

}  // namespace riffley
