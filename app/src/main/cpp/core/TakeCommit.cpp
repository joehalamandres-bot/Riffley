#include "core/TakeCommit.h"

#include <mutex>
#include <vector>

#include "core/WavFile.h"

namespace riffley {

CommitResult commitTake(EngineCore& core, int track, const std::string& path) {
    if (track < 0 || track >= kMaxTracks) return CommitResult::Failed;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    Track& t = core.track(track);
    t.compact();
    // A recording that didn't replace the take must never write: the engine may
    // hold something that isn't the saved take (a take whose save failed, or a
    // slot emptied because its file couldn't be read), and writing it here
    // would put that over the saved take with no backup or Undo.
    if (!t.replacedByRecording()) return CommitResult::Unchanged;
    return writeWavMono(path, t.takeCopy(), core.sampleRate()) ? CommitResult::Saved : CommitResult::Failed;
}

bool saveEngineTake(EngineCore& core, int track, const std::string& path) {
    if (track < 0 || track >= kMaxTracks) return false;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    std::vector<float> take = core.track(track).takeCopy();
    if (take.empty()) return false;  // nothing to keep: never write an empty take over a saved one
    return writeWavMono(path, take, core.sampleRate());
}

bool loadWhole(EngineCore& core, int track, const std::string& path, bool reference) {
    if (track < 0 || track >= kMaxTracks) return false;
    std::vector<float> samples;
    bool complete = false;
    if (!readWavMono(path, core.sampleRate(), samples, &complete) || !complete) return false;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    if (reference) core.track(track).setReference(std::move(samples));
    else core.track(track).setTake(std::move(samples));
    return true;
}

void clearReference(EngineCore& core, int track) {
    if (track < 0 || track >= kMaxTracks) return;
    std::lock_guard<std::mutex> lock(core.controlMutex());
    core.stopAndWait();
    core.track(track).setReference(std::vector<float>());
}

}  // namespace riffley
