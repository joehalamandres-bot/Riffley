#include "core/HumTake.h"

#include <algorithm>
#include <cmath>
#include <mutex>
#include <optional>
#include <utility>
#include <vector>

namespace riffley {

namespace {
// Ends the analysis hold on every way out, exceptions included.
class HoldRelease {
public:
    explicit HoldRelease(EngineCore& core) : mCore(core) {}
    ~HoldRelease() {
        std::lock_guard<std::mutex> lock(mCore.controlMutex());
        mCore.endAnalysisHold();
    }
    HoldRelease(const HoldRelease&) = delete;
    HoldRelease& operator=(const HoldRelease&) = delete;

private:
    EngineCore& mCore;
};
}  // namespace

HumTakeResult analyseHumTake(EngineCore& core, int rawTrack, int cleanTrack, const HumOptions& options) {
    HumTakeResult result;
    if (rawTrack < 0 || rawTrack >= kMaxTracks || cleanTrack < 0 || cleanTrack >= kMaxTracks) {
        result.outcome = HumTakeOutcome::Done;  // nothing to analyse: no notes (as before)
        return result;
    }
    std::vector<float> mic, ref;
    std::optional<HoldRelease> release;  // declared first: it ends the hold after any lock below is let go
    int64_t mark = 0;
    {
        std::lock_guard<std::mutex> lock(core.controlMutex());
        if (!core.beginAnalysisHold()) return result;  // Busy: something is running or about to
        release.emplace(core);
        mark = core.blocksRendered();
    }
    // From here no start can be posted. One the audio thread took just before
    // shows once the block it was taken in has ended: wait for that without the
    // lock (the audio thread never waits for it), at most kBlockWaitMs.
    const bool settled = core.waitForBlockAfter(mark);
    {
        std::lock_guard<std::mutex> lock(core.controlMutex());
        // A timed-out wait proves nothing about a start in flight: don't analyse.
        if (!settled || !core.idleWithNothingToStart()) return result;  // Busy; the hold ends on return
        // Idle and nothing waiting: this only lets a block that began before go Idle finish.
        core.stopAndWait();
        core.track(rawTrack).compact();
        mic = core.track(rawTrack).takeCopy();
        ref = core.track(rawTrack).referenceCopy();
    }
    result.analysis = analyzeHum(mic, ref, core.sampleRate(), options);

    // Bring the cleaned hum up to a comfortable level for listening.
    std::vector<float>& cleaned = result.analysis.cleaned;
    float peak = 0.0f;
    for (float v : cleaned) peak = std::max(peak, std::fabs(v));
    if (peak > 1e-4f) {
        const float g = std::min(20.0f, 0.8f / peak);
        for (float& v : cleaned) v *= g;
    }
    {
        std::lock_guard<std::mutex> lock(core.controlMutex());
        // Still Idle: the hold refused every start meanwhile, so this stops nothing.
        core.stopAndWait();
        core.track(cleanTrack).setTake(std::move(cleaned));
    }
    cleaned = std::vector<float>();
    result.outcome = HumTakeOutcome::Done;
    return result;
}

}  // namespace riffley
