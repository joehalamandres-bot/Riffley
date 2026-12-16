#pragma once

#include <string>

#include "core/EngineCore.h"

namespace riffley {

// What committing a finished recording did to the take's file.
enum class CommitResult {
    // The recording didn't replace the take (cancelled in the count-in, stopped
    // before any usable audio, or never started): nothing was written or
    // deleted, whatever the engine holds. The saved take on disk is the truth.
    Unchanged,
    Saved,   // a new take: written (complete) to the path
    Failed,  // a new take that couldn't be written; the file is as it was
};

// After a recording on `track` ends: stops the transport, trims the latency off
// the take (which also puts back the old reference of a cancelled recording)
// and, only if the recording really replaced the take, writes it to `path`.
// Control thread; takes the engine's control lock.
CommitResult commitTake(EngineCore& core, int track, const std::string& path);

}  // namespace riffley
