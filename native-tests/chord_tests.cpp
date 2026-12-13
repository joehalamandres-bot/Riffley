// Chord detection tests on synthetic strummed guitar (Joey can't easily
// share phone audio, so the takes are built here from plucked strings).
#include <cmath>
#include <cstdio>
#include <random>
#include <string>
#include <vector>

#include "core/ChordDetector.h"

using namespace riffley;

namespace {

int gChordFailures = 0;
#define CCHECK(cond)                                                                       \
    do {                                                                                   \
        if (!(cond)) {                                                                     \
            std::fprintf(stderr, "%s:%d: CHECK failed: %s\n", __FILE__, __LINE__, #cond); \
            ++gChordFailures;                                                              \
        }                                                                                  \
    } while (0)

constexpr int kRate = 48000;
const char* kNames[12] = {"C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"};

// Open-position and barre voicings as a guitarist plays them (low to high).
struct Voicing {
    int root;
    ChordQuality quality;
    std::vector<int> notes;
};
const Voicing C{0, ChordQuality::Major, {48, 52, 55, 60, 64}};
const Voicing G{7, ChordQuality::Major, {43, 47, 50, 55, 59, 67}};
const Voicing Am{9, ChordQuality::Minor, {45, 52, 57, 60, 64}};
const Voicing F{5, ChordQuality::Major, {41, 48, 53, 57, 60, 65}};
const Voicing Em{4, ChordQuality::Minor, {40, 47, 52, 55, 59, 64}};
const Voicing D{2, ChordQuality::Major, {50, 57, 62, 66}};
const Voicing Dm{2, ChordQuality::Minor, {50, 57, 62, 65}};
const Voicing E7{4, ChordQuality::Dominant7, {40, 47, 50, 56, 59, 64}};
const Voicing A7{9, ChordQuality::Dominant7, {45, 52, 55, 61, 64}};
const Voicing Bm{11, ChordQuality::Minor, {47, 54, 59, 62, 66}};
const Voicing Am7{9, ChordQuality::Minor7, {45, 52, 55, 60, 64}};
const Voicing GoverB{7, ChordQuality::Major, {47, 50, 55, 59, 67}};

// A plucked string: decaying harmonics, a little inharmonicity and detune.
// `seconds`: how long the string rings before the hand damps it (a new
// chord re-frets the strings), with a short release.
void pluck(std::vector<float>& out, size_t at, int midi, float amp, double seconds, std::mt19937& rng) {
    std::uniform_real_distribution<float> cents(-6.0f, 6.0f);
    const double hz = 440.0 * std::pow(2.0, (midi - 69 + cents(rng) / 100.0) / 12.0);
    const size_t ring = static_cast<size_t>(seconds * kRate);
    const size_t release = kRate / 40;
    const size_t len = std::min(out.size() - std::min(out.size(), at), ring + release);
    for (int h = 1; h <= 12; ++h) {
        const double f = hz * h * std::sqrt(1.0 + 0.0001 * h * h);
        if (f > 10000.0) break;
        const double a = amp / std::pow(h, 1.1) * (h == 1 && midi < 48 ? 0.6 : 1.0);
        const double decay = 1.2 + 0.5 * h + hz / 400.0;
        const double w = 6.283185307179586 * f / kRate;
        for (size_t i = 0; i < len; ++i) {
            const double damp = i < ring ? 1.0 : 1.0 - static_cast<double>(i - ring) / release;
            out[at + i] += static_cast<float>(damp * a * std::exp(-decay * i / kRate) * std::sin(w * i));
        }
    }
}

struct Strum {
    double beat;  // when, in beats from bar 1
    const Voicing* chord;
    bool up;
};

// Renders strums with a few ms between strings and some noise.
std::vector<float> render(const std::vector<Strum>& strums, double bpm, double totalBeats, unsigned seed = 1) {
    std::mt19937 rng(seed);
    std::normal_distribution<float> noise(0.0f, 0.002f);
    std::uniform_real_distribution<float> jitter(-0.015f, 0.015f);
    std::uniform_real_distribution<float> vel(0.6f, 1.0f);
    const double beatSec = 60.0 / bpm;
    std::vector<float> out(static_cast<size_t>(totalBeats * beatSec * kRate), 0.0f);
    for (size_t n = 0; n < strums.size(); ++n) {
        const Strum& s = strums[n];
        // Rings until the next strum (an up strum only re-hits the top strings,
        // but the hand moves to the next chord anyway).
        const double ringSec = (n + 1 < strums.size() ? strums[n + 1].beat - s.beat : 2.0) * beatSec + 0.02;
        const double t0 = std::max(0.0, s.beat * beatSec + jitter(rng));
        const float v = vel(rng) * (s.up ? 0.6f : 1.0f);
        std::vector<int> notes = s.chord->notes;
        if (s.up) notes.assign(s.chord->notes.rbegin(), s.chord->notes.rbegin() + std::min<size_t>(3, notes.size()));
        for (size_t k = 0; k < notes.size(); ++k) {
            const size_t at = static_cast<size_t>((t0 + 0.008 * k) * kRate);
            if (at < out.size()) pluck(out, at, notes[k], 0.08f * v, ringSec - 0.008 * k, rng);
        }
    }
    for (float& x : out) x = std::tanh(x + noise(rng));
    return out;
}

// A phone mic across the room: lows rolled off (two 1st-order high-passes
// at 180 Hz), a short room echo and hiss.
void phoneMic(std::vector<float>& x, unsigned seed) {
    std::mt19937 rng(seed);
    std::normal_distribution<float> hiss(0.0f, 0.006f);
    const float a = std::exp(-6.283185307f * 180.0f / kRate);
    for (int pass = 0; pass < 2; ++pass) {
        float prevIn = 0.0f, prevOut = 0.0f;
        for (float& v : x) {
            const float out = a * (prevOut + v - prevIn);
            prevIn = v;
            prevOut = out;
            v = out;
        }
    }
    const size_t d1 = kRate * 23 / 1000, d2 = kRate * 41 / 1000;
    for (size_t i = x.size(); i-- > d2;) x[i] += 0.35f * x[i - d1] + 0.2f * x[i - d2];
    for (float& v : x) v += hiss(rng);
}

// One chord per entry, each lasting `beats` beats, strummed down on every beat
// and up on the "and".
std::vector<Strum> pattern(const std::vector<std::pair<const Voicing*, int>>& chart) {
    std::vector<Strum> s;
    double beat = 0;
    for (const auto& [chord, beats] : chart) {
        for (int b = 0; b < beats; ++b) {
            if (chord) {
                s.push_back({beat + b, chord, false});
                s.push_back({beat + b + 0.5, chord, true});
            }
        }
        beat += beats;
    }
    return s;
}

std::vector<const Voicing*> expected(const std::vector<std::pair<const Voicing*, int>>& chart) {
    std::vector<const Voicing*> e;
    for (const auto& [chord, beats] : chart) for (int b = 0; b < beats; ++b) e.push_back(chord);
    return e;
}

std::string name(int root, ChordQuality q) {
    if (root < 0) return "N";
    static const char* suffix[] = {"", "m", "7", "m7", "maj7", "sus2", "sus4", "dim", "5"};
    return std::string(kNames[root]) + suffix[static_cast<int>(q)];
}

// Fraction of beats whose root and quality match.
double accuracy(const ChordAnalysis& a, const std::vector<const Voicing*>& want, bool print) {
    int ok = 0;
    std::string got, exp;
    for (size_t i = 0; i < want.size(); ++i) {
        const BeatChord c = i < a.beats.size() ? a.beats[i] : BeatChord{};
        const bool match = want[i] ? (c.root == want[i]->root && c.quality == want[i]->quality) : c.root < 0;
        ok += match;
        got += name(c.root, c.quality) + (match ? " " : "* ");
        exp += (want[i] ? name(want[i]->root, want[i]->quality) : std::string("N")) + " ";
    }
    if (print) std::printf("  want: %s\n  got:  %s\n", exp.c_str(), got.c_str());
    return static_cast<double>(ok) / static_cast<double>(want.size());
}

void testPopProgression() {
    // | C | G | Am | F | x2 at 100 bpm
    std::vector<std::pair<const Voicing*, int>> chart;
    for (int r = 0; r < 2; ++r) for (const Voicing* v : {&C, &G, &Am, &F}) chart.push_back({v, 4});
    const auto audio = render(pattern(chart), 100.0, 32);
    ChordOptions o;
    o.bpm = 100.0;
    const ChordAnalysis a = detectChords(audio, kRate, o);
    const double acc = accuracy(a, expected(chart), false);
    CCHECK(acc >= 0.95);
    if (acc < 0.95) accuracy(a, expected(chart), true);
    CCHECK(a.keyRoot == 0 && !a.minorKey);
}

void testHalfBarChangesAndMinorKey() {
    // | Em . . . | C . D . | Em . . . | Am . Bm . |  at 120 bpm
    std::vector<std::pair<const Voicing*, int>> chart = {
        {&Em, 4}, {&C, 2}, {&D, 2}, {&Em, 4}, {&Am, 2}, {&Bm, 2}, {&Em, 4}, {&C, 2}, {&D, 2}, {&Em, 4}};
    auto audio = render(pattern(chart), 120.0, 32, 7);
    phoneMic(audio, 7);
    ChordOptions o;
    o.bpm = 120.0;
    const ChordAnalysis a = detectChords(audio, kRate, o);
    const double acc = accuracy(a, expected(chart), false);
    CCHECK(acc >= 0.9);
    if (acc < 0.9) accuracy(a, expected(chart), true);
    CCHECK(a.keyRoot == 4 && a.minorKey);
}

void testSevenths() {
    // | A7 | Dm | E7 | Am7 |  at 90 bpm
    std::vector<std::pair<const Voicing*, int>> chart = {{&A7, 4}, {&Dm, 4}, {&E7, 4}, {&Am7, 4}};
    const auto audio = render(pattern(chart), 90.0, 16, 3);
    ChordOptions o;
    o.bpm = 90.0;
    const ChordAnalysis a = detectChords(audio, kRate, o);
    const double acc = accuracy(a, expected(chart), false);
    CCHECK(acc >= 0.85);
    if (acc < 0.85) accuracy(a, expected(chart), true);
}

void testSilenceIsNoChordAndThreeFour() {
    // 3/4: one bar of nothing, then | G | D | C | G |
    std::vector<std::pair<const Voicing*, int>> chart = {{nullptr, 3}, {&G, 3}, {&D, 3}, {&C, 3}, {&G, 3}};
    const auto audio = render(pattern(chart), 140.0, 15, 11);
    ChordOptions o;
    o.bpm = 140.0;
    o.beatsPerBar = 3;
    const ChordAnalysis a = detectChords(audio, kRate, o);
    const double acc = accuracy(a, expected(chart), false);
    CCHECK(acc >= 0.9);
    if (acc < 0.9) accuracy(a, expected(chart), true);
}

void testSlashChord() {
    // | C | G/B | Am | G |: the walk-down keeps B in the bass.
    std::vector<std::pair<const Voicing*, int>> chart = {{&C, 4}, {&GoverB, 4}, {&Am, 4}, {&G, 4}};
    const auto audio = render(pattern(chart), 100.0, 16, 5);
    ChordOptions o;
    o.bpm = 100.0;
    const ChordAnalysis a = detectChords(audio, kRate, o);
    CCHECK(accuracy(a, expected(chart), false) >= 0.9);
    CCHECK(a.beats.size() >= 8 && a.beats[5].root == 7 && a.beats[5].bass == 11);
    CCHECK(a.beats[1].bass == -1 && a.beats[13].bass == -1);
    if (a.beats.size() >= 14)
        std::printf("  slash: bar2 bass %d, bar1 bass %d, bar4 bass %d\n", a.beats[5].bass, a.beats[1].bass, a.beats[13].bass);
}

// Barre shapes for any chord: E shape (root on the low E string) or A shape.
Voicing barre(int root, bool minor, bool aShape) {
    const int third = minor ? 3 : 4;
    Voicing v{root, minor ? ChordQuality::Minor : ChordQuality::Major, {}};
    if (aShape) {
        const int r = 45 + (root - 9 + 12) % 12;  // A2..G#3
        v.notes = {r, r + 7, r + 12, r + 12 + third, r + 19};
    } else {
        const int r = 40 + (root - 4 + 12) % 12;  // E2..D#3
        v.notes = {r, r + 7, r + 12, r + 12 + third, r + 19, r + 24};
    }
    return v;
}

// Random diatonic progressions in random keys, strummed in several patterns,
// some changes pushed an eighth early (as players do).
void testRandomProgressions() {
    std::mt19937 rng(2026);
    static const int kMajorSteps[7] = {0, 2, 4, 5, 7, 9, 11};
    static const bool kMinorDegree[7] = {false, true, true, false, false, true, false};
    double sum = 0.0;
    int worst = 100;
    const int songs = 12;
    for (int song = 0; song < songs; ++song) {
        const int key = static_cast<int>(rng() % 12);
        const double bpm = 70.0 + static_cast<double>(rng() % 80);
        std::vector<Voicing> chords;
        std::vector<int> lengths;
        int beats = 0;
        while (beats < 32) {
            int degree = static_cast<int>(rng() % 6);  // no diminished vii
            if (beats == 0) degree = 0;
            const int len = (rng() % 4 == 0) ? 2 : 4;
            chords.push_back(barre((key + kMajorSteps[degree]) % 12, kMinorDegree[degree], rng() % 2 == 0));
            lengths.push_back(len);
            beats += len;
        }
        std::vector<Strum> strums;
        std::vector<const Voicing*> want;
        double at = 0.0;
        const int style = song % 3;  // 0 down-up eighths, 1 quarters, 2 one strum per chord + pushes
        for (size_t c = 0; c < chords.size(); ++c) {
            const bool push = style == 2 && c > 0 && rng() % 2 == 0;
            for (int b = 0; b < lengths[c]; ++b) {
                if (style == 0) {
                    strums.push_back({at + b, &chords[c], false});
                    strums.push_back({at + b + 0.5, &chords[c], true});
                } else if (style == 1) {
                    strums.push_back({at + b, &chords[c], false});
                } else if (b == 0) {
                    strums.push_back({at - (push ? 0.5 : 0.0), &chords[c], false});
                } else if (b == 2) {
                    strums.push_back({at + b, &chords[c], false});
                }
                want.push_back(&chords[c]);
            }
            at += lengths[c];
        }
        auto audio = render(strums, bpm, at, 100 + static_cast<unsigned>(song));
        if (song % 2 == 1) phoneMic(audio, 300 + static_cast<unsigned>(song));
        ChordOptions o;
        o.bpm = bpm;
        const ChordAnalysis a = detectChords(audio, kRate, o);
        const double acc = accuracy(a, want, false);
        if (acc < 0.85) {
            std::printf("  random song %d (style %d, %.0f bpm): %.0f%%\n", song, style, bpm, acc * 100);
            accuracy(a, want, true);
        }
        sum += acc;
        worst = std::min(worst, static_cast<int>(acc * 100));
    }
    std::printf("chords: random progressions %.1f%% beats right (worst song %d%%)\n", 100.0 * sum / songs, worst);
    CCHECK(sum / songs >= 0.9);
    CCHECK(worst >= 75);
}

// A player whose shapes the detector doesn't know: Em7 / G / Dsus4 / Cadd9
// with the top two strings held on D and G (the strummed-acoustic sound).
// They fix the chart on a few takes (labelling Cadd9 as C and Dsus4 as
// Dsus4); the detector should then get their later takes right.
void testLearningFromCorrections() {
    const Voicing em7{4, ChordQuality::Minor7, {40, 47, 52, 55, 62, 67}};
    const Voicing g{7, ChordQuality::Major, {43, 47, 50, 55, 62, 67}};
    const Voicing dsus4{2, ChordQuality::Sus4, {50, 57, 62, 67}};
    const Voicing cadd9{0, ChordQuality::Major, {48, 52, 55, 62, 67}};
    const Voicing* shapes[] = {&em7, &g, &dsus4, &cadd9};
    std::mt19937 rng(77);
    auto song = [&](unsigned seed, double& bpm, std::vector<const Voicing*>& want) {
        std::vector<std::pair<const Voicing*, int>> chart;
        int beats = 0;
        while (beats < 32) {
            const Voicing* v = shapes[rng() % 4];
            if (!chart.empty() && chart.back().first == v) continue;
            const int len = (rng() % 3 == 0) ? 2 : 4;
            chart.push_back({v, len});
            beats += len;
        }
        bpm = 80.0 + static_cast<double>(rng() % 50);
        want = expected(chart);
        auto audio = render(pattern(chart), bpm, beats, seed);
        if (seed % 2) phoneMic(audio, seed);
        return audio;
    };
    // Five fresh takes to measure on, before and after learning.
    struct Take { std::vector<float> audio; double bpm; std::vector<const Voicing*> want; };
    std::vector<Take> tests;
    for (unsigned k = 0; k < 5; ++k) {
        Take t;
        t.audio = song(500 + k, t.bpm, t.want);
        tests.push_back(std::move(t));
    }
    auto measure = [&](const ChordProfile* profile) {
        double sum = 0.0;
        for (const Take& t : tests) {
            ChordOptions o;
            o.bpm = t.bpm;
            o.profile = profile;
            sum += accuracy(detectChords(t.audio, kRate, o), t.want, false);
        }
        return sum / static_cast<double>(tests.size());
    };
    const double before = measure(nullptr);
    ChordProfile profile;
    std::printf("chords: learning, own shapes: %.0f%% before", 100.0 * before);
    for (unsigned take = 0; take < 3; ++take) {
        double bpm;
        std::vector<const Voicing*> want;
        const auto audio = song(900 + take, bpm, want);
        ChordOptions o;
        o.bpm = bpm;
        // The player corrects every beat of the chart: the take's chroma with their labels.
        const ChordAnalysis a = detectChords(audio, kRate, o);
        for (size_t i = 0; i < want.size() && i < a.chroma.size(); ++i)
            profile.add(a.chroma[i], want[i]->root, want[i]->quality);
        std::printf(", %.0f%% after %u corrected take%s", 100.0 * measure(&profile), take + 1, take ? "s" : "");
    }
    const double after = measure(&profile);
    std::printf("\n");
    CCHECK(before < 0.8);  // the factory detector can't know Dsus4 or these shapes
    CCHECK(after >= 0.9);

    // Learning must not hurt the ordinary chords it already knew.
    std::vector<std::pair<const Voicing*, int>> pop;
    for (const Voicing* v : {&C, &G, &Am, &F, &C, &G, &F, &C}) pop.push_back({v, 4});
    const auto audio = render(pattern(pop), 100.0, 32, 4242);
    ChordOptions o;
    o.bpm = 100.0;
    o.profile = &profile;
    const double popAcc = accuracy(detectChords(audio, kRate, o), expected(pop), false);
    std::printf("chords: pop progression with that profile: %.0f%%\n", 100.0 * popAcc);
    CCHECK(popAcc >= 0.9);
    if (popAcc < 0.9) accuracy(detectChords(audio, kRate, o), expected(pop), true);
}

// Open tunings: DADGAD's open D and A strings ring under every chord.
void testDadgadDrones() {
    // DADGAD shapes: D5 (open), G/D (x55400 -> D G B D A D), Asus4-ish A (A over drones), Bm7(11)
    const Voicing d{2, ChordQuality::Major, {38, 45, 50, 54, 57, 62}};      // D A D F# A D
    const Voicing gD{7, ChordQuality::Major, {38, 45, 50, 55, 59, 62}};     // D A D G B D
    const Voicing a{9, ChordQuality::Major, {45, 52, 57, 61, 57, 62}};      // A E A C# A D
    const Voicing bm{11, ChordQuality::Minor, {38, 47, 54, 59, 62, 57}};    // D B F# B D A
    std::vector<std::pair<const Voicing*, int>> chart = {{&d, 4}, {&gD, 4}, {&bm, 4}, {&a, 4}, {&d, 4}, {&gD, 4}, {&a, 4}, {&d, 4}};
    auto audio = render(pattern(chart), 96.0, 32, 31);
    phoneMic(audio, 31);
    ChordOptions o;
    o.bpm = 96.0;
    const double plain = accuracy(detectChords(audio, kRate, o), expected(chart), false);
    o.drones = {2, 9, 7};  // DADGAD: D, A and G
    const ChordAnalysis a2 = detectChords(audio, kRate, o);
    const double tuned = accuracy(a2, expected(chart), false);
    std::printf("chords: DADGAD take %.0f%% without the tuning, %.0f%% with it\n", 100 * plain, 100 * tuned);
    CCHECK(tuned >= plain);
    CCHECK(tuned >= 0.8);
    if (tuned < 0.8) accuracy(a2, expected(chart), true);
}

}  // namespace

int runChordTests() {
    testLearningFromCorrections();
    testDadgadDrones();
    testRandomProgressions();
    testPopProgression();
    testHalfBarChangesAndMinorKey();
    testSevenths();
    testSilenceIsNoChordAndThreeFour();
    testSlashChord();
    return gChordFailures;
}
