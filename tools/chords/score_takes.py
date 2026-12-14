"""Chord detection accuracy on takes exported from the phone: Joey's own
test set. Every time a chart is fixed in the app, Riffley copies the take
there (Android/data/com.riffley.app/files/chord-takes/<idea>-<time>/ with
take.wav, detected.txt, corrected.txt, meta.txt). Copy that folder to a
computer and run:

  python3 tools/chords/score_takes.py BENCH_BINARY path/to/chord-takes

It prints, per take and overall, how many beats the phone got right when
it listened (detected.txt) and how many the current detector gets right
(running BENCH_BINARY on take.wav), both against the corrected chart. The
second number shows whether a change to the detector helps on real takes.
It scores the factory detector: what the phone learned stays on the phone.
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from chord_score import CODE_FAMILY, Tally, run_bench  # noqa: E402

TUNING_STRINGS = {  # data/GuitarTuning.kt, open tunings only (they drone)
    "Dadgad": [38, 45, 50, 55, 57, 62], "OpenG": [38, 43, 50, 55, 59, 62], "OpenD": [38, 45, 50, 54, 57, 62],
    "OpenE": [40, 47, 52, 56, 59, 64], "OpenC": [36, 43, 48, 55, 60, 64],
}


def read_chart(path):
    """Per-beat (root, family) from a riffley-chords file."""
    lines = [l.split() for l in open(path).read().splitlines() if l.strip()]
    beats = []
    for p in lines[2:]:
        start, n, root, code = int(p[0]), int(p[1]), int(p[2]), int(p[3])
        beats += [None if root < 0 else (root, CODE_FAMILY.get(code))] * n
    return beats


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    bench, root = sys.argv[1], sys.argv[2]
    phone, now = Tally(), Tally()
    for name in sorted(os.listdir(root)):
        d = os.path.join(root, name)
        if not os.path.exists(os.path.join(d, "corrected.txt")):
            continue
        meta = dict(l.split(" ", 1) for l in open(os.path.join(d, "meta.txt")).read().splitlines() if " " in l)
        want = read_chart(os.path.join(d, "corrected.txt"))
        p, n = Tally(), Tally()
        if os.path.exists(os.path.join(d, "detected.txt")):
            for g, w in zip(read_chart(os.path.join(d, "detected.txt")), want):
                p.add(g, w)
        detune, capo = int(meta.get("detune", 0)), int(meta.get("capo", 0))
        drones = sorted({(s + detune + capo) % 12 for s in TUNING_STRINGS.get(meta.get("tuning", ""), [])})
        got = run_bench(bench, os.path.join(d, "take.wav"), meta["bpm"], meta["beatsPerBar"], 0.0, drones)
        for g, w in zip(got, want):
            n.add(g, w)
        phone.merge(p)
        now.merge(n)
        print(f"{name}: phone {p.pct()[1]:.0f}%, detector now {n.pct()[1]:.0f}% (major/minor, {n.n_majmin} beats)")
    print(f"All: phone {phone.pct()[1]:.1f}%, detector now {now.pct()[1]:.1f}% (root {now.pct()[0]:.1f}%)")


if __name__ == "__main__":
    main()
