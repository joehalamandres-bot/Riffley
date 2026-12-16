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

// Writes the take the engine holds on `track` to `path`, whether or not a
// recording just replaced it: the retry of a save that failed, when the engine
// holds the only copy of a new take. True if all of it was written (the file is
// replaced only once complete). Control thread; takes the control lock.
bool saveEngineTake(EngineCore& core, int track, const std::string& path);

// Puts the take in `path` (or, with `reference`, what played while it was
// recorded) on `track`, but only if all of it could be read: otherwise the
// engine keeps what it holds. Discarding an unsaved take must never swap it for
// part of the saved one. Control thread; takes the control lock.
bool loadWhole(EngineCore& core, int track, const std::string& path, bool reference);

// Drops what played while `track` was recorded (its take stays): when a hum is
// discarded and the saved hum's backing can't be put back, the discarded hum's
// backing must not stay with the saved one. Control thread; takes the control lock.
void clearReference(EngineCore& core, int track);

}  // namespace riffley
