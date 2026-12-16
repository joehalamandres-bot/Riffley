#include "core/TakeCommit.h"

#include <mutex>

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

}  // namespace riffley
