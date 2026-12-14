"""Chord detection accuracy on GuitarSet (Xi et al., ISMIR 2018; CC BY 4.0):
360 acoustic guitar excerpts recorded with a mic, with chord, beat and tempo
annotations. Downloads nothing itself: point it at unzipped folders.

  python3 tools/chords/bench_guitarset.py BENCH_BINARY audio_mono-mic/ annotation/ [--limit N]

Scores every comping ("_comp") take from its first downbeat on, against the
lead-sheet ("instructed") chords, and prints root and major/minor accuracy
per style and overall. Writes a Markdown table to $GITHUB_STEP_SUMMARY if set.
"""
import argparse
import json
import os
import statistics
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from chord_score import Tally, parse_harte, run_bench  # noqa: E402

STYLES = {"BN": "Bossa nova", "Funk": "Funk", "Jazz": "Jazz", "Rock": "Rock", "SS": "Singer-songwriter"}


def annotations(jams_path):
    with open(jams_path) as f:
        j = json.load(f)
    chords = [a for a in j["annotations"] if a["namespace"] == "chord"]
    beats = [a for a in j["annotations"] if a["namespace"] == "beat_position"]
    return chords, beats[0] if beats else None


def chord_at(chord_ann, t):
    for d in chord_ann["data"]:
        if d["time"] <= t < d["time"] + d["duration"]:
            return parse_harte(d["value"])
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("bench")
    ap.add_argument("audio_dir")
    ap.add_argument("annotation_dir")
    ap.add_argument("--limit", type=int, default=0)
    args = ap.parse_args()

    per_style = {k: Tally() for k in STYLES}
    takes = {k: 0 for k in STYLES}
    total = Tally()
    files = sorted(f for f in os.listdir(args.annotation_dir) if f.endswith("_comp.jams"))
    if args.limit:
        files = files[: args.limit]
    done = 0
    for name in files:
        base = name[: -len(".jams")]
        wav = os.path.join(args.audio_dir, base + "_mic.wav")
        if not os.path.exists(wav):
            continue
        chords, beat_ann = annotations(os.path.join(args.annotation_dir, name))
        if not chords or beat_ann is None:
            continue
        # Lead-sheet chords are the first chord annotation in GuitarSet.
        ref = chords[0]
        times = [d["time"] for d in beat_ann["data"]]
        downbeats = [d["time"] for d in beat_ann["data"] if d["value"].get("position") == 1]
        if len(times) < 4 or not downbeats:
            continue
        beat_sec = statistics.median(b - a for a, b in zip(times, times[1:]))
        bpb = int(beat_ann["data"][0]["value"].get("num_beats", 4))
        start = downbeats[0]
        got = run_bench(args.bench, wav, 60.0 / beat_sec, bpb, start)
        t = Tally()
        for i, g in enumerate(got):
            # The reference chord at the middle of each beat of the grid.
            t.add(g, chord_at(ref, start + (i + 0.5) * beat_sec))
        style = next((k for k in STYLES if f"_{k}" in base), None)
        if style:
            per_style[style].merge(t)
            takes[style] += 1
        total.merge(t)
        done += 1

    rows = [("Style", "Takes", "Root", "Major/minor")]
    for k, label in STYLES.items():
        r, m = per_style[k].pct()
        rows.append((label, str(takes[k]), f"{r:.1f}%", f"{m:.1f}%"))
    r, m = total.pct()
    rows.append(("**All**", str(done), f"**{r:.1f}%**", f"**{m:.1f}%**"))
    table = "\n".join("| " + " | ".join(row) + " |" for row in [rows[0], ("---",) * 4, *rows[1:]])
    report = f"### Chord detection on GuitarSet (mic, comping takes)\n\nBeats right, per beat:\n\n{table}\n"
    print(report)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as f:
            f.write(report)
    if done == 0:
        sys.exit("no takes scored: check the folders")


if __name__ == "__main__":
    main()
