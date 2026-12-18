#pragma once

#include "core/EngineCore.h"
#include "core/HumAnalyzer.h"

namespace riffley {

// What analysing a hum take did.
enum class HumTakeOutcome {
    // The transport was running (or a start was waiting), so nothing was done:
    // analysis never stops a recording, playback or the click. Try again once Idle.
    Busy,
    // Analysed: the cleaned hum is on the clean track and `analysis` holds the notes.
    Done,
};

struct HumTakeResult {
    HumTakeOutcome outcome = HumTakeOutcome::Busy;
    HumAnalysis analysis;  // Done only; its `cleaned` has been moved onto the clean track
};

// After a hum take on rawTrack: removes what played under it, brings the cleaned
// audio up to a comfortable level, puts it on cleanTrack and finds the notes.
// For as long as it runs (seconds), the engine refuses to start Record, Play or
// the click (EngineCore::beginAnalysisHold), so installing the result can't cut
// anything short. Starts only once the engine shows it is Idle with no start in
// flight (see EngineCore.h, "Admission"); otherwise, or if the audio callback
// is stalled past EngineCore::kBlockWaitMs, Busy with nothing changed. Control
// thread (any thread but the audio one); takes the control lock briefly, never
// while waiting, and analyses without it.
HumTakeResult analyseHumTake(EngineCore& core, int rawTrack, int cleanTrack, const HumOptions& options);

}  // namespace riffley
