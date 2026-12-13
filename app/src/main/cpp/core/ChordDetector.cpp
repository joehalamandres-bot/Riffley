#include "core/ChordDetector.h"

#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdio>
#include <cstdlib>

namespace riffley {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr int kAnalysisRate = 12000;  // plenty for chords (top note ~1.5 kHz)
constexpr int kFft = 4096;            // 0.34 s at 12 kHz, 2.9 Hz per bin
constexpr int kHop = 512;             // 43 ms
constexpr double kLowHz = 60.0;       // just under low E (82 Hz) and drop D
constexpr double kHighHz = 1600.0;
constexpr double kBassHighHz = 200.0;  // the lowest strings live below this

// Chord tones above the root for each quality (ChordQuality order).
const std::vector<std::vector<int>> kQualityTones = {
    {0, 4, 7},      // major
    {0, 3, 7},      // minor
    {0, 4, 7, 10},  // dominant 7
    {0, 3, 7, 10},  // minor 7
    {0, 4, 7, 11},  // major 7
    {0, 2, 7},      // sus2
    {0, 5, 7},      // sus4
    {0, 3, 6},      // diminished
    {0, 7},         // power chord
};
// Beats of a learned chord before it counts as much as the built-in template.
constexpr float kLearnHalfWeight = 8.0f;
// A chord the detector can't find by itself joins the search after this many labelled beats.
constexpr float kLearnNewChordBeats = 4.0f;
// The beat-by-beat search only tells major from minor; sevenths are added
// afterwards per held chord, where there is enough sound to hear them.
constexpr int kTriads = 2;

// Windowed-sinc low-pass, cutoff as a fraction of the sample rate.
std::vector<float> lowpassKernel(int taps, double cutoff) {
    std::vector<float> h(static_cast<size_t>(taps));
    const int mid = taps / 2;
    double sum = 0.0;
    for (int i = 0; i < taps; ++i) {
        const int n = i - mid;
        const double sinc = n == 0 ? 2.0 * cutoff : std::sin(2.0 * kPi * cutoff * n) / (kPi * n);
        const double window = 0.54 - 0.46 * std::cos(2.0 * kPi * i / (taps - 1));
        h[static_cast<size_t>(i)] = static_cast<float>(sinc * window);
        sum += h[static_cast<size_t>(i)];
    }
    for (float& v : h) v = static_cast<float>(v / sum);
    return h;
}

std::vector<float> decimate(const std::vector<float>& x, int factor) {
    if (factor <= 1) return x;
    const std::vector<float> h = lowpassKernel(8 * factor + 1, 0.42 / factor);
    const int mid = static_cast<int>(h.size()) / 2;
    const int64_t n = static_cast<int64_t>(x.size());
    std::vector<float> y(static_cast<size_t>(n / factor));
    for (size_t k = 0; k < y.size(); ++k) {
        const int64_t c = static_cast<int64_t>(k) * factor;
        float acc = 0.0f;
        for (size_t j = 0; j < h.size(); ++j) {
            const int64_t i = c + static_cast<int64_t>(j) - mid;
            if (i >= 0 && i < n) acc += h[j] * x[static_cast<size_t>(i)];
        }
        y[k] = acc;
    }
    return y;
}

// In-place iterative radix-2 FFT; size must be a power of two.
void fft(std::vector<std::complex<float>>& a) {
    const size_t n = a.size();
    for (size_t i = 1, j = 0; i < n; ++i) {
        size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (size_t len = 2; len <= n; len <<= 1) {
        const double ang = -2.0 * kPi / static_cast<double>(len);
        const std::complex<float> wl(static_cast<float>(std::cos(ang)), static_cast<float>(std::sin(ang)));
        for (size_t i = 0; i < n; i += len) {
            std::complex<float> w(1.0f, 0.0f);
            for (size_t k = 0; k < len / 2; ++k) {
                const std::complex<float> u = a[i + k];
                const std::complex<float> v = a[i + k + len / 2] * w;
                a[i + k] = u + v;
                a[i + k + len / 2] = u - v;
                w *= wl;
            }
        }
    }
}

struct Frames {
    std::vector<std::array<float, 12>> chroma;  // per analysis frame
    std::vector<std::array<float, 12>> bass;
    std::vector<float> energy;
    double frameSeconds = static_cast<double>(kHop) / kAnalysisRate;
    double firstCentreSeconds = 0.0;
};

Frames analyseFrames(const std::vector<float>& audio, int sampleRate) {
    Frames f;
    const int factor = std::max(1, sampleRate / kAnalysisRate);
    const double rate = static_cast<double>(sampleRate) / factor;
    const std::vector<float> x = decimate(audio, factor);
    f.frameSeconds = kHop / rate;
    // Frame k covers samples [k*hop - fft/2, k*hop + fft/2): centred on k*hop.
    f.firstCentreSeconds = 0.0;

    std::vector<float> window(kFft);
    for (int i = 0; i < kFft; ++i) window[static_cast<size_t>(i)] = static_cast<float>(0.5 - 0.5 * std::cos(2.0 * kPi * i / kFft));

    // Map every useful bin to a pitch class once.
    struct Bin { int k; int pc; float weight; bool bass; };
    std::vector<Bin> bins;
    for (int k = 1; k < kFft / 2; ++k) {
        const double hz = k * rate / kFft;
        if (hz < kLowHz || hz > kHighHz) continue;
        const double midi = 69.0 + 12.0 * std::log2(hz / 440.0);
        const double nearest = std::round(midi);
        const double dev = std::fabs(midi - nearest);
        if (dev > 0.4) continue;  // between two notes: belongs to neither
        const int pc = ((static_cast<int>(nearest) % 12) + 12) % 12;
        const float w = static_cast<float>(std::pow(std::cos(kPi * dev), 2.0));
        const bool bass = hz <= kBassHighHz;
        bins.push_back({k, pc, w, bass});
    }

    const int64_t n = static_cast<int64_t>(x.size());
    const int64_t frames = n / kHop + 1;
    std::vector<std::complex<float>> buf(kFft);
    std::vector<float> mag(kFft / 2);
    f.chroma.resize(static_cast<size_t>(frames));
    f.bass.resize(static_cast<size_t>(frames));
    f.energy.resize(static_cast<size_t>(frames));
    for (int64_t fr = 0; fr < frames; ++fr) {
        const int64_t start = fr * kHop - kFft / 2;
        double e = 0.0;
        for (int i = 0; i < kFft; ++i) {
            const int64_t s = start + i;
            const float v = (s >= 0 && s < n) ? x[static_cast<size_t>(s)] : 0.0f;
            e += static_cast<double>(v) * v;
            buf[static_cast<size_t>(i)] = std::complex<float>(v * window[static_cast<size_t>(i)], 0.0f);
        }
        f.energy[static_cast<size_t>(fr)] = static_cast<float>(e / kFft);
        fft(buf);
        float peak = 1e-9f;
        for (int k = 0; k < kFft / 2; ++k) {
            mag[static_cast<size_t>(k)] = std::abs(buf[static_cast<size_t>(k)]);
            peak = std::max(peak, mag[static_cast<size_t>(k)]);
        }
        std::array<float, 12> c{};
        std::array<float, 12> b{};
        float bassPeak = 0.0f;
        for (const Bin& bin : bins)
            if (bin.bass) bassPeak = std::max(bassPeak, mag[static_cast<size_t>(bin.k)]);
        bool lowestFound = false;
        for (const Bin& bin : bins) {
            // Only spectral peaks count: a note's skirt shouldn't leak into the
            // next pitch class.
            const float m = mag[static_cast<size_t>(bin.k)];
            if (m < mag[static_cast<size_t>(bin.k - 1)] || m < mag[static_cast<size_t>(bin.k + 1)]) continue;
            // Log compression: quiet strings still count, loud ones don't swamp.
            const float v = std::log1p(1000.0f * m / peak);
            c[static_cast<size_t>(bin.pc)] += bin.weight * v;
            // The lowest clear note (bins run low to high) is the bass note.
            if (bin.bass && !lowestFound && m >= 0.25f * bassPeak && m >= 0.02f * peak) {
                b[static_cast<size_t>(bin.pc)] += bin.weight;
                lowestFound = true;
            }
        }
        f.chroma[static_cast<size_t>(fr)] = c;
        f.bass[static_cast<size_t>(fr)] = b;
    }
    return f;
}

// Mean removed, then unit length: comparing these is a correlation, so a
// broad template (a learned one, full of overtones) gets no head start over
// a sparse one.
std::array<float, 12> centred(std::array<float, 12> v);

template <size_t N>
void normalize(std::array<float, N>& v) {
    double s = 0.0;
    for (float x : v) s += static_cast<double>(x) * x;
    if (s <= 1e-12) return;
    const float inv = static_cast<float>(1.0 / std::sqrt(s));
    for (float& x : v) x *= inv;
}

std::array<float, 12> centred(std::array<float, 12> v) {
    float mean = 0.0f;
    for (float x : v) mean += x / 12.0f;
    for (float& x : v) x -= mean;
    normalize(v);
    return v;
}

// Chord template: chord tones plus the overtones a real string adds (the
// 3rd and 6th harmonics land on the tone's fifth, the 5th on its third).
std::array<float, 12> chordTemplate(int root, int quality) {
    static const int kHarmonicPc[6] = {0, 0, 7, 0, 4, 7};
    std::array<float, 12> t{};
    for (int tone : kQualityTones[static_cast<size_t>(quality)]) {
        float w = 1.0f;
        for (int h = 0; h < 6; ++h) {
            t[static_cast<size_t>((root + tone + kHarmonicPc[h]) % 12)] += w;
            w *= 0.55f;
        }
    }
    normalize(t);
    return t;
}

struct Beats {
    std::vector<std::array<float, 12>> chroma;
    std::vector<std::array<float, 12>> bass;
    std::vector<float> energy;
};

Beats beatsFromFrames(const Frames& f, double beatSeconds, size_t beatCount) {
    Beats b;
    b.chroma.assign(beatCount, {});
    b.bass.assign(beatCount, {});
    b.energy.assign(beatCount, 0.0f);
    std::vector<float> weights(beatCount, 0.0f);
    // A frame counts towards a beat by how much of the middle of its window
    // (where the Hann window has most of its weight) lies inside the beat, so
    // the next strum doesn't leak back into the end of this beat.
    const double half = 0.25 * kFft / kAnalysisRate;
    for (size_t fr = 0; fr < f.chroma.size(); ++fr) {
        const double t = f.firstCentreSeconds + fr * f.frameSeconds;
        const double lo = t - half, hi = t + half;
        const int64_t first = static_cast<int64_t>(std::floor(lo / beatSeconds));
        const int64_t last = static_cast<int64_t>(std::floor(hi / beatSeconds));
        for (int64_t beat = std::max<int64_t>(0, first); beat <= last && beat < static_cast<int64_t>(beatCount); ++beat) {
            const double overlap = std::min(hi, (beat + 1) * beatSeconds) - std::max(lo, beat * beatSeconds);
            if (overlap <= 0.0) continue;
            float w = static_cast<float>(overlap / (hi - lo));
            w *= w;
            const size_t bi = static_cast<size_t>(beat);
            for (int i = 0; i < 12; ++i) {
                b.chroma[bi][static_cast<size_t>(i)] += w * f.chroma[fr][static_cast<size_t>(i)];
                b.bass[bi][static_cast<size_t>(i)] += w * f.bass[fr][static_cast<size_t>(i)];
            }
            b.energy[bi] += w * f.energy[fr];
            weights[bi] += w;
        }
    }
    for (size_t i = 0; i < beatCount; ++i) {
        normalize(b.chroma[i]);
        if (weights[i] > 0) b.energy[i] /= weights[i];
        float m = 0.0f;
        for (float v : b.bass[i]) m = std::max(m, v);
        if (m > 0.0f) for (float& v : b.bass[i]) v /= m;
    }
    return b;
}

size_t beatCountFor(size_t samples, int sampleRate, double beatSeconds) {
    const double seconds = static_cast<double>(samples) / sampleRate;
    return static_cast<size_t>(std::max(0.0, std::ceil(seconds / beatSeconds - 0.25)));
}

// Krumhansl-Kessler key profiles.
const float kMajorProfile[12] = {6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f, 2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f};
const float kMinorProfile[12] = {6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f, 2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f};

}  // namespace

void ChordProfile::add(const std::array<float, 12>& chroma, int root, ChordQuality quality, float weight) {
    const int q = static_cast<int>(quality);
    if (root < 0 || root > 11 || q < 0 || q >= kQualityCount) return;
    const size_t idx = static_cast<size_t>(root * kQualityCount + q);
    if (weight <= 0.0f) return;
    for (int k = 0; k < 12; ++k) sum[idx][static_cast<size_t>(k)] += weight * chroma[static_cast<size_t>(k)];
    beats[idx] += weight;
    totalBeats += weight;
}

std::vector<std::array<float, 12>> beatChroma(const std::vector<float>& audio, int sampleRate,
                                              const ChordOptions& options) {
    const double beatSeconds = 60.0 / std::max(1.0, options.bpm);
    const Frames f = analyseFrames(audio, sampleRate);
    return beatsFromFrames(f, beatSeconds, beatCountFor(audio.size(), sampleRate, beatSeconds)).chroma;
}

ChordAnalysis detectChords(const std::vector<float>& audio, int sampleRate, const ChordOptions& options) {
    ChordAnalysis result;
    if (audio.empty() || sampleRate <= 0) return result;
    const double beatSeconds = 60.0 / std::max(1.0, options.bpm);
    const int bpb = std::max(1, options.beatsPerBar);
    const size_t beatCount = beatCountFor(audio.size(), sampleRate, beatSeconds);
    if (beatCount == 0) return result;
    const Beats beats = beatsFromFrames(analyseFrames(audio, sampleRate), beatSeconds, beatCount);

    // States: the 24 major and minor triads, any other chord this player has
    // taught it, then "no chord". A taught chord's template leans towards how
    // it really sounds on their guitar, more the more beats they labelled.
    struct State {
        int root;
        int quality;
        bool learnedOnly;  // a chord the detector can't find without the player's examples
        std::array<float, 12> tmpl;
        float prior = 0.0f;
    };
    std::vector<State> chordList;
    const ChordProfile* profile = options.profile && !options.profile->empty() ? options.profile : nullptr;
    const float meanBeats = profile ? profile->totalBeats / static_cast<float>(ChordProfile::kChords) : 0.0f;
    for (int r = 0; r < 12; ++r) {
        for (int q = 0; q < kQualityCount; ++q) {
            const size_t idx = static_cast<size_t>(r * kQualityCount + q);
            const float n = profile ? profile->beats[idx] : 0.0f;
            const bool triad = q < kTriads;
            if (!triad && n < kLearnNewChordBeats) continue;
            State st{r, q, !triad, chordTemplate(r, q)};
            if (!options.drones.empty()) {
                for (int d : options.drones) st.tmpl[static_cast<size_t>(((d % 12) + 12) % 12)] += 0.25f;
                normalize(st.tmpl);
            }
            if (n > 0.0f) {
                std::array<float, 12> learned = profile->sum[idx];
                normalize(learned);
                const float w = triad ? n / (n + kLearnHalfWeight) : 1.0f;
                for (int k = 0; k < 12; ++k)
                    st.tmpl[static_cast<size_t>(k)] = (1.0f - w) * st.tmpl[static_cast<size_t>(k)] + w * learned[static_cast<size_t>(k)];
                normalize(st.tmpl);
            }
            st.tmpl = centred(st.tmpl);
            // The chords this player uses most get a small head start.
            if (profile && profile->totalBeats >= 16.0f)
                st.prior = std::clamp(0.015f * std::log((n + 1.0f) / (meanBeats + 1.0f)), -0.015f, 0.03f);
            chordList.push_back(st);
        }
    }
    const int chordStates = static_cast<int>(chordList.size());
    const int noChord = chordStates;
    const int states = chordStates + 1;

    float loudest = 0.0f;
    for (float e : beats.energy) loudest = std::max(loudest, e);
    const float silence = loudest * std::pow(10.0f, -options.silenceDb / 10.0f);

    // Emission scores (higher is better).
    std::vector<std::vector<float>> score(beatCount, std::vector<float>(static_cast<size_t>(states), 0.0f));
    for (size_t i = 0; i < beatCount; ++i) {
        const bool quiet = beats.energy[i] <= silence || loudest <= 0.0f;
        const std::array<float, 12> c = centred(beats.chroma[i]);
        for (int s = 0; s < chordStates; ++s) {
            const State& st = chordList[static_cast<size_t>(s)];
            float dot = st.prior;
            for (int k = 0; k < 12; ++k) dot += c[static_cast<size_t>(k)] * st.tmpl[static_cast<size_t>(k)];
            // The lowest strings usually play the root.
            dot += 0.12f * beats.bass[i][static_cast<size_t>(st.root)];
            score[i][static_cast<size_t>(s)] = quiet ? dot - 1.0f : dot;
        }
        score[i][static_cast<size_t>(noChord)] = quiet ? 1.0f : 0.2f;
    }

    // Viterbi: a chord change costs less on a bar line, a bit more mid-bar,
    // and most on any other beat.
    auto changeCost = [&](size_t beat) -> float {
        const int inBar = static_cast<int>(beat % static_cast<size_t>(bpb));
        if (inBar == 0) return 0.06f;
        if (bpb % 2 == 0 && inBar == bpb / 2) return 0.14f;
        return 0.30f;
    };
    std::vector<float> best(static_cast<size_t>(states)), next(static_cast<size_t>(states));
    std::vector<std::vector<int>> from(beatCount, std::vector<int>(static_cast<size_t>(states), 0));
    for (int s = 0; s < states; ++s) best[static_cast<size_t>(s)] = score[0][static_cast<size_t>(s)];
    for (size_t i = 1; i < beatCount; ++i) {
        int top = 0;
        for (int s = 1; s < states; ++s) if (best[static_cast<size_t>(s)] > best[static_cast<size_t>(top)]) top = s;
        const float cost = changeCost(i);
        for (int s = 0; s < states; ++s) {
            float stay = best[static_cast<size_t>(s)];
            float move = best[static_cast<size_t>(top)] - ((s == noChord || top == noChord) ? 0.02f : cost);
            if (stay >= move || top == s) {
                next[static_cast<size_t>(s)] = stay + score[i][static_cast<size_t>(s)];
                from[i][static_cast<size_t>(s)] = s;
            } else {
                next[static_cast<size_t>(s)] = move + score[i][static_cast<size_t>(s)];
                from[i][static_cast<size_t>(s)] = top;
            }
        }
        best.swap(next);
    }
    int s = 0;
    for (int k = 1; k < states; ++k) if (best[static_cast<size_t>(k)] > best[static_cast<size_t>(s)]) s = k;
    std::vector<int> path(beatCount);
    for (size_t i = beatCount; i-- > 0;) {
        path[i] = s;
        s = from[i][static_cast<size_t>(s)];
    }

    result.beats.resize(beatCount);
    result.chroma = beats.chroma;
    std::array<float, 12> keyChroma{};
    for (size_t i = 0; i < beatCount; ++i) {
        BeatChord& c = result.beats[i];
        const int st = path[i];
        if (st == noChord) continue;
        c.root = chordList[static_cast<size_t>(st)].root;
        c.quality = static_cast<ChordQuality>(chordList[static_cast<size_t>(st)].quality);
        c.confidence = std::clamp(score[i][static_cast<size_t>(st)], 0.0f, 1.0f);
        for (int k = 0; k < 12; ++k) keyChroma[static_cast<size_t>(k)] += beats.chroma[i][static_cast<size_t>(k)];
    }

    // Per held chord (a run of equal beats): sevenths and slash chords.
    for (size_t i = 0; i < beatCount;) {
        size_t j = i;
        while (j < beatCount && path[j] == path[i]) ++j;
        const int root = result.beats[i].root;
        const bool taught = path[i] != noChord && chordList[static_cast<size_t>(path[i])].learnedOnly;
        if (root >= 0 && !taught) {
            std::array<float, 12> chroma{}, bass{};
            for (size_t k = i; k < j; ++k)
                for (int p = 0; p < 12; ++p) {
                    chroma[static_cast<size_t>(p)] += beats.chroma[k][static_cast<size_t>(p)];
                    bass[static_cast<size_t>(p)] += beats.bass[k][static_cast<size_t>(p)];
                }
            const bool minor = result.beats[i].quality == ChordQuality::Minor;
            const int third = (root + (minor ? 3 : 4)) % 12, fifth = (root + 7) % 12;
            const float tones = (chroma[static_cast<size_t>(root)] + chroma[static_cast<size_t>(third)] +
                                 chroma[static_cast<size_t>(fifth)]) / 3.0f;
            // A minor chord's third has the flat seventh as its overtone, so
            // minor needs a stronger seventh before we call it m7.
            const float seventh = chroma[static_cast<size_t>((root + 10) % 12)] / std::max(1e-6f, tones);
            // Open tunings ring extra notes (and their overtones) under every
            // chord, so a seventh has to stand out more there.
            const float need = (minor ? 0.95f : 0.7f) + (options.drones.empty() ? 0.0f : 0.3f);
            const bool isSeventh = seventh > need;
            if (isSeventh) {
                for (size_t k = i; k < j; ++k) result.beats[k].quality = minor ? ChordQuality::Minor7 : ChordQuality::Dominant7;
            }
            float total = 0.0f;
            int low = 0;
            for (int p = 0; p < 12; ++p) {
                total += bass[static_cast<size_t>(p)];
                if (bass[static_cast<size_t>(p)] > bass[static_cast<size_t>(low)]) low = p;
            }
            const bool clearLow = total > 0.0f && bass[static_cast<size_t>(low)] > 0.5f * total &&
                                  bass[static_cast<size_t>(root)] < 0.3f * total;
            if (clearLow && !minor && !isSeventh && low == (root + 9) % 12) {
                // A major triad over the note a sixth up is a minor 7th chord on
                // that note (C E G over A = Am7, G B D over E = Em7).
                for (size_t k = i; k < j; ++k) {
                    result.beats[k].root = low;
                    result.beats[k].quality = ChordQuality::Minor7;
                }
            } else if (clearLow && (low == third || low == fifth || (isSeventh && low == (root + 10) % 12))) {
                // Slash chord: the lowest note is mostly another chord tone (C/E, G/B).
                for (size_t k = i; k < j; ++k) result.beats[k].bass = low;
            }
            if (std::getenv("RIFFLEY_CHORD_DEBUG"))
                std::fprintf(stderr, "run %zu-%zu root %d %s seventh %.2f low %d (%.0f%%) root %.0f%%\n", i, j, root,
                             minor ? "m" : "M", seventh, low, total > 0 ? 100 * bass[static_cast<size_t>(low)] / total : 0.0,
                             total > 0 ? 100 * bass[static_cast<size_t>(root)] / total : 0.0);
        }
        i = j;
    }

    // Key: the major or minor key that holds the most of the chords, with
    // extra weight for its home chord, above all at the start and the end.
    static const int kMajorSteps[7] = {0, 2, 4, 5, 7, 9, 11};
    static const int kMinorSteps[7] = {0, 2, 3, 5, 7, 8, 10};
    float bestKey = -1e9f;
    int firstChord = -1, lastChord = -1;
    for (size_t i = 0; i < beatCount; ++i)
        if (result.beats[i].root >= 0) {
            if (firstChord < 0) firstChord = static_cast<int>(i);
            lastChord = static_cast<int>(i);
        }
    for (int minor = 0; minor < 2; ++minor) {
        const int* steps = minor ? kMinorSteps : kMajorSteps;
        for (int r = 0; r < 12; ++r) {
            float v = 0.0f;
            for (size_t i = 0; i < beatCount; ++i) {
                const BeatChord& c = result.beats[i];
                if (c.root < 0) continue;
                const bool cMinor = c.quality == ChordQuality::Minor || c.quality == ChordQuality::Minor7;
                const int third = (c.root + (cMinor ? 3 : 4)) % 12, fifth = (c.root + 7) % 12;
                int inKey = 0;
                for (int t : {c.root, third, fifth})
                    for (int k = 0; k < 7; ++k) inKey += ((r + steps[k]) % 12) == t;
                v += inKey == 3 ? 1.0f : -0.5f;
                if (c.root == r && cMinor == (minor == 1)) {
                    v += 0.5f;
                    if (static_cast<int>(i) == firstChord || static_cast<int>(i) == lastChord) v += 2.0f;
                }
            }
            for (int k = 0; k < 12; ++k) v += 0.01f * keyChroma[static_cast<size_t>((r + k) % 12)] * (minor ? kMinorProfile : kMajorProfile)[k];
            if (v > bestKey) {
                bestKey = v;
                result.keyRoot = r;
                result.minorKey = minor == 1;
            }
        }
    }
    return result;
}

}  // namespace riffley
