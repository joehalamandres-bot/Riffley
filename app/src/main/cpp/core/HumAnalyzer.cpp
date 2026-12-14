#include "core/HumAnalyzer.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <numeric>

namespace riffley {

namespace {

constexpr double kPi = 3.141592653589793;
constexpr int kRate = 16000;  // analysis rate: plenty for voice pitch
constexpr int kHop = 160;     // 10 ms
constexpr int kWindow = 512;  // YIN integration window (32 ms)
constexpr int kMinTau = kRate / 1100;  // highest pitch ~1100 Hz
constexpr int kMaxTau = kRate / 65;    // lowest pitch ~65 Hz
// A note counts as voice only if it is at least as loud (energy, median over
// the note) as the guitar estimated to be left over after echo removal. That
// estimate leans high, so notes that are only the guitar come out well
// below 1 (about 0.6 at most in the tests) and a hum over it above 1.5.
constexpr float kVoiceOverGuitar = 1.0f;

// Windowed-sinc low-pass, cutoff as a fraction of the sample rate.
std::vector<float> lowpassKernel(int taps, double cutoff) {
    std::vector<float> h(static_cast<size_t>(taps));
    const int mid = taps / 2;
    double sum = 0.0;
    for (int i = 0; i < taps; ++i) {
        const int n = i - mid;
        const double sinc = n == 0 ? 2.0 * cutoff : std::sin(2.0 * kPi * cutoff * n) / (kPi * n);
        const double window = 0.54 - 0.46 * std::cos(2.0 * kPi * i / (taps - 1));  // Hamming
        h[static_cast<size_t>(i)] = static_cast<float>(sinc * window);
        sum += h[static_cast<size_t>(i)];
    }
    for (float& v : h) v = static_cast<float>(v / sum);
    return h;
}

std::vector<float> decimate(const std::vector<float>& x, int factor) {
    if (factor <= 1) return x;
    const std::vector<float> h = lowpassKernel(16 * factor + 1, 0.45 / factor);
    const int mid = static_cast<int>(h.size()) / 2;
    const int64_t n = static_cast<int64_t>(x.size());
    std::vector<float> y(static_cast<size_t>(n / factor));
    for (size_t k = 0; k < y.size(); ++k) {
        const int64_t c = static_cast<int64_t>(k) * factor;
        double acc = 0.0;
        for (size_t j = 0; j < h.size(); ++j) {
            const int64_t i = c + static_cast<int64_t>(j) - mid;
            if (i >= 0 && i < n) acc += h[j] * x[static_cast<size_t>(i)];
        }
        y[k] = static_cast<float>(acc);
    }
    return y;
}

std::vector<float> interpolate(const std::vector<float>& x, int factor, size_t outLength) {
    std::vector<float> y(outLength, 0.0f);
    if (factor <= 1) {
        std::copy_n(x.begin(), std::min(x.size(), outLength), y.begin());
        return y;
    }
    const std::vector<float> h = lowpassKernel(16 * factor + 1, 0.45 / factor);
    const int mid = static_cast<int>(h.size()) / 2;
    for (size_t o = 0; o < outLength; ++o) {
        double acc = 0.0;
        // Only every factor-th tap meets a non-zero (stuffed) sample.
        for (size_t j = 0; j < h.size(); ++j) {
            const int64_t pos = static_cast<int64_t>(o) + mid - static_cast<int64_t>(j);
            if (pos < 0 || pos % factor != 0) continue;
            const int64_t i = pos / factor;
            if (i < static_cast<int64_t>(x.size())) acc += h[j] * x[static_cast<size_t>(i)];
        }
        y[o] = static_cast<float>(acc * factor);
    }
    return y;
}

double energy(const std::vector<float>& x, size_t from, size_t to) {
    double e = 0.0;
    for (size_t i = from; i < std::min(to, x.size()); ++i) e += static_cast<double>(x[i]) * x[i];
    return e;
}

// Normalised cross-correlation of mic against ref shifted by `lag`
// (mic[n] ~ ref[n - lag]) over the first `length` samples.
double correlation(const std::vector<float>& mic, const std::vector<float>& ref, int lag, size_t length) {
    double xy = 0.0, xx = 0.0, yy = 0.0;
    for (size_t n = 0; n < length; ++n) {
        const int64_t r = static_cast<int64_t>(n) - lag;
        if (r < 0 || r >= static_cast<int64_t>(ref.size()) || n >= mic.size()) continue;
        const double a = mic[n], b = ref[static_cast<size_t>(r)];
        xy += a * b;
        xx += a * a;
        yy += b * b;
    }
    return (xx > 0 && yy > 0) ? xy / std::sqrt(xx * yy) : 0.0;
}

// Leftover delay between the playback and its echo in the mic, in 16 kHz
// samples. Coarse search at 4 kHz, then refined.
int findDelay(const std::vector<float>& mic, const std::vector<float>& ref) {
    const std::vector<float> mic4 = decimate(mic, 4), ref4 = decimate(ref, 4);
    const size_t len4 = std::min<size_t>(mic4.size(), 4000 * 20);
    int best = 0;
    double bestCorr = -1.0;
    for (int lag = -200; lag <= 800; ++lag) {  // -50 ms .. +200 ms
        const double c = std::fabs(correlation(mic4, ref4, lag, len4));
        if (c > bestCorr) { bestCorr = c; best = lag; }
    }
    const size_t len = std::min<size_t>(mic.size(), kRate * 20);
    int fine = best * 4;
    bestCorr = -1.0;
    for (int lag = best * 4 - 6; lag <= best * 4 + 6; ++lag) {
        const double c = std::fabs(correlation(mic, ref, lag, len));
        if (c > bestCorr) { bestCorr = c; fine = lag; }
    }
    return fine;
}

float median(std::vector<float> v);

constexpr int kTaps = 640;  // echo canceller: 40 ms of echo path
constexpr int kPre = 48;    // ... starting 3 ms before the bulk delay, for safety

// Energy of the playback that can be echoing into mic[from, to): the bulk
// delay plus the room tail. `ref` must cover the whole range or be padded.
double echoingEnergy(const std::vector<float>& ref, int64_t from, int64_t to, int delay) {
    double e = 0.0;
    const int64_t n = static_cast<int64_t>(ref.size());
    for (int64_t i = std::max<int64_t>(0, from - delay - (kTaps - kPre)); i < std::min(n, to - delay + kPre); ++i) {
        e += static_cast<double>(ref[static_cast<size_t>(i)]) * ref[static_cast<size_t>(i)];
    }
    return e;
}

// Normalised LMS echo canceller. The filter covers the echo path from
// (delay - pre) samples onwards, so it handles the room as well as the
// speaker and mic. Returns mic minus the estimated echo. `leftoverGain` is
// how much guitar is still there: leftover energy over echoingEnergy, in
// stretches where the mic heard the playback alone.
std::vector<float> cancelEcho(const std::vector<float>& mic, const std::vector<float>& ref, int delay,
                              float& reductionDb, float& leftoverGain) {
    const int64_t n = static_cast<int64_t>(mic.size());

    // Zero-padded copy of ref so the inner loops need no bounds checks:
    // padded[pad + i] == ref[i].
    const int64_t pad = kTaps + std::abs(delay) + kPre + 1;
    std::vector<float> padded(static_cast<size_t>(n + 2 * pad), 0.0f);
    std::copy_n(ref.begin(), std::min<size_t>(ref.size(), static_cast<size_t>(n)), padded.begin() + pad);

    // While the person hums, the mic holds more than the echo and the
    // filter would learn the wrong thing (worse, voice and guitar share
    // notes). So it only adapts in 20 ms blocks that look like echo alone:
    // the mic is no louder than the playback times the typical echo gain.
    // Then a final pass runs with the filter fixed, since the echo path
    // barely changes while the phone lies still.
    constexpr int64_t kBlock = kRate / 50;  // 20 ms
    const int64_t blocks = n / kBlock + 1;
    std::vector<double> em(static_cast<size_t>(blocks), 0.0), er(static_cast<size_t>(blocks), 0.0);
    double maxEr = 0.0;
    for (int64_t b = 0; b < blocks; ++b) {
        const int64_t from = b * kBlock, to = std::min(n, from + kBlock);
        for (int64_t i = from; i < to; ++i) em[static_cast<size_t>(b)] += mic[static_cast<size_t>(i)] * mic[static_cast<size_t>(i)];
        er[static_cast<size_t>(b)] = echoingEnergy(ref, from, to, delay);
        maxEr = std::max(maxEr, er[static_cast<size_t>(b)]);
    }
    std::vector<double> ratios;
    for (int64_t b = 0; b < blocks; ++b) {
        if (er[static_cast<size_t>(b)] > 1e-3 * maxEr) ratios.push_back(em[static_cast<size_t>(b)] / er[static_cast<size_t>(b)]);
    }
    std::vector<char> adapt(static_cast<size_t>(blocks), 0);
    if (!ratios.empty()) {
        std::nth_element(ratios.begin(), ratios.begin() + static_cast<long>(ratios.size() / 4), ratios.end());
        const double echoGain = ratios[ratios.size() / 4];  // quiet quarter: echo alone
        for (int64_t b = 0; b < blocks; ++b) {
            const size_t k = static_cast<size_t>(b);
            adapt[k] = er[k] > 1e-3 * maxEr && em[k] < 4.0 * echoGain * er[k];
        }
    }

    std::vector<float> w(kTaps, 0.0f);
    std::vector<float> out(mic.size());
    auto runPass = [&](float mu) {
        for (int64_t i = 0; i < n; ++i) {
            const float* xs = padded.data() + pad + (i - delay + kPre) - (kTaps - 1);
            const float* wr = w.data();
            float estimate = 0.0f;
            for (int k = 0; k < kTaps; ++k) estimate += wr[k] * xs[kTaps - 1 - k];
            const float e = mic[static_cast<size_t>(i)] - estimate;
            out[static_cast<size_t>(i)] = e;
            if (mu <= 0.0f || !adapt[static_cast<size_t>(i / kBlock)]) continue;
            float power = 0.0f;
            for (int k = 0; k < kTaps; ++k) power += xs[k] * xs[k];
            const float g = mu * e / (power + 1e-4f);
            float* wm = w.data();
            for (int k = 0; k < kTaps; ++k) wm[k] += g * xs[kTaps - 1 - k];
        }
    };
    runPass(0.5f);
    runPass(0.25f);
    runPass(0.0f);

    // How much quieter the echo got: median over the echo-alone blocks.
    std::vector<float> db, leftover;
    for (int64_t b = 0; b < blocks; ++b) {
        if (!adapt[static_cast<size_t>(b)]) continue;
        const int64_t from = b * kBlock, to = std::min(n, from + kBlock);
        double ee = 0.0;
        for (int64_t i = from; i < to; ++i) ee += out[static_cast<size_t>(i)] * out[static_cast<size_t>(i)];
        if (ee > 0) db.push_back(static_cast<float>(10.0 * std::log10(em[static_cast<size_t>(b)] / ee)));
        leftover.push_back(static_cast<float>(ee / er[static_cast<size_t>(b)]));
    }
    reductionDb = median(db);
    // The louder half of the leftover, so the gate below errs towards guitar.
    if (!leftover.empty()) {
        std::sort(leftover.begin(), leftover.end());
        leftoverGain = leftover[leftover.size() * 3 / 4];
    }
    return out;
}

// YIN pitch for the frame starting at `start`. Returns Hz, or 0 if unvoiced.
float yinPitch(const std::vector<float>& x, size_t start, std::vector<float>& d) {
    if (start + kWindow + kMaxTau >= x.size()) return 0.0f;
    const float* s = x.data() + start;
    d.assign(kMaxTau + 1, 0.0f);
    for (int tau = 1; tau <= kMaxTau; ++tau) {
        double sum = 0.0;
        for (int j = 0; j < kWindow; ++j) {
            const double diff = s[j] - s[j + tau];
            sum += diff * diff;
        }
        d[static_cast<size_t>(tau)] = static_cast<float>(sum);
    }
    // Cumulative mean normalised difference.
    double running = 0.0;
    d[0] = 1.0f;
    for (int tau = 1; tau <= kMaxTau; ++tau) {
        running += d[static_cast<size_t>(tau)];
        d[static_cast<size_t>(tau)] = running > 0 ? static_cast<float>(d[static_cast<size_t>(tau)] * tau / running) : 1.0f;
    }
    constexpr float kThreshold = 0.15f;
    int tau = -1;
    for (int t = kMinTau; t <= kMaxTau; ++t) {
        if (d[static_cast<size_t>(t)] < kThreshold) {
            while (t + 1 <= kMaxTau && d[static_cast<size_t>(t + 1)] < d[static_cast<size_t>(t)]) ++t;
            tau = t;
            break;
        }
    }
    if (tau < 0) {
        // No clear dip: accept the best one only if it is still fairly periodic.
        tau = static_cast<int>(std::min_element(d.begin() + kMinTau, d.end()) - d.begin());
        if (d[static_cast<size_t>(tau)] > 0.3f) return 0.0f;
    }
    // Parabolic interpolation around the dip.
    double t = tau;
    if (tau > kMinTau && tau < kMaxTau) {
        const double a = d[static_cast<size_t>(tau - 1)], b = d[static_cast<size_t>(tau)], c = d[static_cast<size_t>(tau + 1)];
        const double denom = a - 2 * b + c;
        if (std::fabs(denom) > 1e-12) t += 0.5 * (a - c) / denom;
    }
    return static_cast<float>(kRate / t);
}

float hzToMidi(float hz) { return 69.0f + 12.0f * std::log2(hz / 440.0f); }

float median(std::vector<float> v) {
    if (v.empty()) return 0.0f;
    const size_t mid = v.size() / 2;
    std::nth_element(v.begin(), v.begin() + mid, v.end());
    return v[mid];
}

// Splits a pitch track (MIDI, 0 = unvoiced) into notes.
std::vector<HumNote> segment(const std::vector<float>& pitch, double frameSeconds, double offsetSeconds) {
    constexpr int kMinFrames = 6;   // 60 ms
    constexpr int kMaxGap = 3;      // bridge dropouts up to 30 ms
    constexpr float kSplit = 0.75f; // semitones away from the note to start a new one
    constexpr int kSplitFrames = 4; // ... for this many frames in a row

    std::vector<HumNote> notes;
    std::vector<float> current;  // pitches of the note being built
    int startFrame = -1, lastVoiced = -1, awayCount = 0;

    auto finish = [&](int endFrame) {
        if (startFrame >= 0 && static_cast<int>(current.size()) >= kMinFrames) {
            notes.push_back({offsetSeconds + startFrame * frameSeconds,
                             offsetSeconds + (endFrame + 1) * frameSeconds, median(current)});
        }
        current.clear();
        startFrame = -1;
        awayCount = 0;
    };

    for (int i = 0; i < static_cast<int>(pitch.size()); ++i) {
        const float p = pitch[static_cast<size_t>(i)];
        if (p <= 0.0f) {
            if (startFrame >= 0 && i - lastVoiced > kMaxGap) finish(lastVoiced);
            continue;
        }
        if (startFrame < 0) {
            startFrame = i;
            current.assign(1, p);
            lastVoiced = i;
            continue;
        }
        // Compare with the recent part of the note, so slow glides follow along.
        const size_t from = current.size() > 8 ? current.size() - 8 : 0;
        const float ref = median(std::vector<float>(current.begin() + static_cast<long>(from), current.end()));
        if (std::fabs(p - ref) > kSplit) {
            if (++awayCount >= kSplitFrames) {
                // The pitch has moved: end the note where it started moving.
                const int moveStart = i - awayCount + 1;
                current.resize(current.size() - static_cast<size_t>(awayCount - 1));
                finish(moveStart - 1);
                startFrame = moveStart;
                current.clear();
                for (int k = moveStart; k <= i; ++k) {
                    if (pitch[static_cast<size_t>(k)] > 0) current.push_back(pitch[static_cast<size_t>(k)]);
                }
            } else {
                current.push_back(p);
            }
        } else {
            awayCount = 0;
            current.push_back(p);
        }
        lastVoiced = i;
    }
    if (startFrame >= 0) finish(lastVoiced);
    return notes;
}

}  // namespace

bool guitarCreptIn(const std::vector<HumNote>& notes, bool echoCancelled, float echoReductionDb) {
    if (notes.empty()) return false;
    if (echoCancelled && echoReductionDb < kWeakRemovalDb) return true;
    const auto blips = std::count_if(notes.begin(), notes.end(),
                                     [](const HumNote& n) { return n.end - n.start < kBlipSeconds; });
    return blips >= kMinBlips && blips >= kBlipShare * static_cast<double>(notes.size());
}

// How common each melodic interval (0..12 semitones) is in a hummed line,
// roughly: mostly steps, fewer leaps, an octave rarely. Shared with the tests.
const float kIntervalOdds[13] = {0.12f, 0.18f, 0.22f, 0.10f, 0.08f, 0.08f, 0.01f,
                                 0.06f, 0.02f, 0.02f, 0.005f, 0.005f, 0.01f};

// Pitch trackers often land an octave off (a weak fundamental reads an
// octave up, a "subharmonic" reads an octave down), while a hummed line moves
// mostly by steps. So pick, for every note, the octave that makes the whole
// phrase the most likely line: a dynamic-programming (Viterbi) pass over
// octave moves of -2..+2, where each leap costs -log(its odds), moving a note
// costs a little, and straying far from the phrase's middle costs a little.
// Octave jumps that are the tracker's mistake come back into line; the
// octave-shift control stays for moving the whole part on purpose.
void foldOctaves(std::vector<HumNote>& notes) {
    if (notes.size() < 2) return;
    constexpr int kMoves = 5;            // -2..+2 octaves
    constexpr float kMoveCost = 2.5f;    // per octave moved
    constexpr float kFreeRange = 9.0f;   // semitones from the middle of the phrase
    constexpr float kRangeCost = 0.25f;  // per semitone beyond that
    auto leapCost = [](float semitones) {
        const long i = std::lround(semitones);
        return -std::log(i <= 12 ? kIntervalOdds[i] : 0.0005f);
    };

    std::vector<float> pitches;
    for (const HumNote& n : notes) pitches.push_back(n.pitch);
    const float middle = median(pitches);
    auto pitchOf = [&](size_t i, int m) { return notes[i].pitch + 12.0f * (m - 2); };
    auto nodeCost = [&](size_t i, int m) {
        const float away = std::fabs(pitchOf(i, m) - middle) - kFreeRange;
        return kMoveCost * std::abs(m - 2) + (away > 0.0f ? kRangeCost * away : 0.0f);
    };

    const size_t n = notes.size();
    std::vector<std::array<float, kMoves>> cost(n);
    std::vector<std::array<int, kMoves>> from(n);
    for (int m = 0; m < kMoves; ++m) cost[0][m] = nodeCost(0, m);
    for (size_t i = 1; i < n; ++i) {
        for (int m = 0; m < kMoves; ++m) {
            float best = 1e30f;
            int bestFrom = 2;
            for (int k = 0; k < kMoves; ++k) {
                const float c = cost[i - 1][k] + leapCost(std::fabs(pitchOf(i, m) - pitchOf(i - 1, k)));
                if (c < best) { best = c; bestFrom = k; }
            }
            cost[i][m] = best + nodeCost(i, m);
            from[i][m] = bestFrom;
        }
    }
    int m = static_cast<int>(std::min_element(cost[n - 1].begin(), cost[n - 1].end()) - cost[n - 1].begin());
    for (size_t i = n; i-- > 0;) {
        notes[i].pitch = pitchOf(i, m);
        if (i > 0) m = from[i][m];
    }

    // A wrong stretch inside a held note split it in two: join the halves.
    std::vector<HumNote> joined;
    for (const HumNote& note : notes) {
        if (!joined.empty() && note.start - joined.back().end < 0.02 &&
            std::fabs(note.pitch - joined.back().pitch) < 0.5f) {
            HumNote& last = joined.back();
            const double a = last.end - last.start, b = note.end - note.start;
            last.pitch = static_cast<float>((last.pitch * a + note.pitch * b) / (a + b));
            last.end = note.end;
        } else {
            joined.push_back(note);
        }
    }
    notes = joined;
}

// Drops the notes that are the guitar, not the voice:
// - a note no louder than the guitar left over after echo removal. A hum
//   normally sits well above that leftover, so clean hums lose nothing.
// - if the guitar crept in (see guitarCreptIn), the short blips it leaves.
// A held hummed note the guitar cut in two is joined up again.
static void removeGuitar(std::vector<HumNote>& notes, const std::vector<float>& overGuitar, double offset,
                         HumAnalysis& result) {
    const size_t frames = overGuitar.size();
    auto ratioOf = [&](const HumNote& n) {
        if (!result.echoCancelled) return 1e6f;
        const double first = (n.start - offset) / result.frameSeconds + 0.5;
        const size_t from = static_cast<size_t>(std::max(0.0, first));
        const size_t to = std::min(frames, static_cast<size_t>(std::max(0.0, first + (n.end - n.start) / result.frameSeconds)));
        if (to <= from) return 1e6f;
        return median(std::vector<float>(overGuitar.begin() + static_cast<long>(from), overGuitar.begin() + static_cast<long>(to)));
    };
    std::vector<char> quiet(notes.size(), 0);
    bool anyQuiet = false, anyHeldVoice = false;
    for (size_t i = 0; i < notes.size(); ++i) {
        quiet[i] = ratioOf(notes[i]) < kVoiceOverGuitar;
        anyQuiet = anyQuiet || quiet[i];
        anyHeldVoice = anyHeldVoice || (!quiet[i] && notes[i].end - notes[i].start >= kBlipSeconds);
    }
    const bool crept = anyQuiet || guitarCreptIn(notes, result.echoCancelled, result.echoReductionDb);
    // Never throw away a whole line of short notes just for being short.
    const bool dropBlips = crept && anyHeldVoice;

    std::vector<HumNote> kept;
    for (size_t i = 0; i < notes.size(); ++i) {
        const HumNote& n = notes[i];
        if (quiet[i] || (dropBlips && n.end - n.start < kBlipSeconds)) {
            result.guitarBleed = true;
            // The guitar cut into the note before: the next one may be its other half.
            if (!kept.empty()) kept.back().cutByGuitar = true;
            continue;
        }
        if (!kept.empty()) {
            HumNote& last = kept.back();
            const double gap = n.start - last.end;
            if (std::fabs(n.pitch - last.pitch) < 0.5f && (gap < 0.06 || (last.cutByGuitar && gap < 0.4))) {
                const double a = last.end - last.start, b = n.end - n.start;
                last.pitch = static_cast<float>((last.pitch * a + n.pitch * b) / (a + b));
                last.end = n.end;
                last.cutByGuitar = false;
                continue;
            }
        }
        kept.push_back(n);
        kept.back().cutByGuitar = false;
    }
    notes = kept;
}

HumAnalysis analyzeHum(const std::vector<float>& mic, const std::vector<float>& reference, int sampleRate,
                       const HumOptions& options) {
    HumAnalysis result;
    result.frameSeconds = static_cast<double>(kHop) / kRate;
    if (mic.empty()) return result;
    const int factor = std::max(1, static_cast<int>(std::lround(static_cast<double>(sampleRate) / kRate)));

    const std::vector<float> mic16 = decimate(mic, factor);
    std::vector<float> ref16 = decimate(reference, factor);
    ref16.resize(mic16.size(), 0.0f);

    std::vector<float> clean16 = mic16;
    int delay = 0;
    float leftoverGain = 0.0f;
    const double refEnergy = energy(ref16, 0, ref16.size());
    if (options.cancelEcho && refEnergy > 1e-6 * ref16.size()) {
        delay = findDelay(mic16, ref16);
        result.delayMs = delay * 1000.0f / kRate;
        clean16 = cancelEcho(mic16, ref16, delay, result.echoReductionDb, leftoverGain);
        result.echoCancelled = true;
    }

    // Pitch track with a loudness gate.
    const size_t frames = clean16.size() > static_cast<size_t>(kWindow + kMaxTau)
                                  ? (clean16.size() - kWindow - kMaxTau) / kHop
                                  : 0;
    std::vector<float> rms(frames);
    float loudest = 0.0f;
    for (size_t f = 0; f < frames; ++f) {
        rms[f] = static_cast<float>(std::sqrt(energy(clean16, f * kHop, f * kHop + kWindow) / kWindow));
        loudest = std::max(loudest, rms[f]);
    }
    const float gate = std::max(1e-3f, loudest * std::pow(10.0f, -options.silenceDb / 20.0f));
    // How much louder each frame is than the guitar still left after echo
    // removal (energy ratio; 0 = no estimate).
    std::vector<float> overGuitar(frames, 0.0f);
    if (result.echoCancelled && leftoverGain > 0.0f) {
        for (size_t f = 0; f < frames; ++f) {
            const int64_t from = static_cast<int64_t>(f * kHop), to = from + kWindow;
            const double leftover = leftoverGain * echoingEnergy(ref16, from, to, delay);
            const double e = energy(clean16, f * kHop, f * kHop + kWindow);
            overGuitar[f] = leftover > 0 ? static_cast<float>(std::min(1e6, e / leftover)) : 1e6f;
        }
    }

    result.pitchTrack.assign(frames, 0.0f);
    std::vector<float> scratch;
    for (size_t f = 0; f < frames; ++f) {
        if (rms[f] < gate) continue;
        const float hz = yinPitch(clean16, f * kHop, scratch);
        if (hz > 0) result.pitchTrack[f] = hzToMidi(hz);
    }
    // Remove single-frame octave jumps and blips with a 5-frame median.
    std::vector<float> smooth = result.pitchTrack;
    for (size_t f = 2; f + 2 < frames; ++f) {
        if (result.pitchTrack[f] <= 0) continue;
        std::vector<float> win;
        for (size_t k = f - 2; k <= f + 2; ++k) {
            if (result.pitchTrack[k] > 0) win.push_back(result.pitchTrack[k]);
        }
        if (win.size() >= 3) smooth[f] = median(win);
    }
    result.pitchTrack = smooth;

    // A frame's pitch belongs to the middle of its window.
    const double offset = 0.5 * kWindow / kRate;
    result.notes = segment(result.pitchTrack, result.frameSeconds, offset - 0.5 * result.frameSeconds);
    removeGuitar(result.notes, overGuitar, offset, result);
    foldOctaves(result.notes);

    result.cleaned = interpolate(clean16, factor, mic.size());
    return result;
}

}  // namespace riffley
