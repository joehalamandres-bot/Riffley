#!/usr/bin/env python3
"""Builds Riffley's groove library from the Groove MIDI Dataset (CC BY 4.0).

Each 4/4 beat performance is cut into 2-bar windows on a 16th-note grid.
Every hit keeps its exact timing (as a fraction of a 16th) and velocity, so
the drummer's feel survives. Windows with the same kick and snare pattern in
the same performance are kept once, and fill-like windows are skipped.

Output: app/src/main/assets/drums/grooves.bin, little endian:
  "RGRV", u16 version (1), u8 piece count, u8 style count,
  style names (u8 length + UTF-8 each),
  u16 groove count, then per groove:
    u8 style, u16 bpm, u8 drummer, u16 performance, u8 hit count,
    hits: u8 step (0..31), i8 offset (1/100 of a 16th), u8 piece, u8 velocity (1..127)

Usage: curl -LO https://storage.googleapis.com/magentadata/datasets/groove/groove-v1.0.0-midionly.zip
       unzip groove-v1.0.0-midionly.zip && python3 tools/drums/build_grooves.py groove
"""
import csv
import os
import struct
import sys

import mido

OUT = os.path.join(os.path.dirname(__file__), "../../app/src/main/assets/drums/grooves.bin")

# Riffley's drum pieces, in the order the app and engine use (see Drums.h).
PIECES = ["kick", "snare", "sidestick", "hihat_closed", "hihat_open", "hihat_pedal",
          "tom_high", "tom_mid", "tom_low", "crash", "ride", "ride_bell"]
# Roland TD-11 notes in the dataset -> piece index.
NOTE_TO_PIECE = {
    36: 0, 38: 1, 40: 1, 37: 2, 42: 3, 22: 3, 46: 4, 26: 4, 44: 5,
    48: 6, 50: 6, 45: 7, 47: 7, 43: 8, 58: 8, 49: 9, 55: 9, 57: 9, 52: 9, 51: 10, 59: 10, 53: 11,
}
STEPS = 32  # two bars of 16ths
MAX_PER_PERFORMANCE = 8


def read_hits(path):
    """(position in 16ths from the start, piece, velocity) for every hit."""
    midi = mido.MidiFile(path)
    tpb = midi.ticks_per_beat
    ticks = 0
    hits = []
    for msg in mido.merge_tracks(midi.tracks):
        ticks += msg.time
        if msg.type == "note_on" and msg.velocity > 0 and msg.note in NOTE_TO_PIECE:
            hits.append((ticks / tpb * 4.0, NOTE_TO_PIECE[msg.note], msg.velocity))
    return hits


def bar_phase(hits):
    """Which beat (0..3) bar 1 starts on: kick on 1, snare on 2 and 4 wins."""
    scores = [0.0] * 4
    for pos, piece, vel in hits:
        step = round(pos)
        if step % 4:
            continue
        beat = (step // 4) % 4
        for p in range(4):
            b = (beat - p) % 4
            if piece == 0 and b == 0:
                scores[p] += 1
            elif piece == 1 and b in (1, 3):
                scores[p] += 1
            elif piece == 1 and b in (0, 2):
                scores[p] -= 0.5
    return max(range(4), key=lambda p: scores[p])


def windows(hits):
    phase = bar_phase(hits) * 4
    end = max(pos for pos, _, _ in hits)
    start = phase
    while start + STEPS <= end + 1:
        window = []
        for pos, piece, vel in hits:
            rel = pos - start
            step = round(rel)
            if 0 <= step < STEPS:
                window.append((step, rel - step, piece, vel))
        yield window
        start += 16  # one bar on


def is_groove(window):
    kicks = sum(1 for h in window if h[2] == 0)
    snares = sum(1 for h in window if h[2] in (1, 2))
    toms = sum(1 for h in window if h[2] in (6, 7, 8))
    crashes = sum(1 for h in window if h[2] == 9 and h[0] not in (0, 16))
    timekeeping = sum(1 for h in window if h[2] in (3, 4, 5, 10, 11))
    return kicks >= 2 and snares >= 1 and toms <= 2 and crashes == 0 and timekeeping >= 4


def main(root):
    with open(os.path.join(root, "info.csv")) as f:
        rows = [r for r in csv.DictReader(f) if r["beat_type"] == "beat" and r["time_signature"] == "4-4"]
    styles = []
    grooves = []
    for perf, row in enumerate(rows):
        style = row["style"].split("/")[0]
        if style not in styles:
            styles.append(style)
        seen = set()
        kept = 0
        for window in windows(read_hits(os.path.join(root, row["midi_filename"]))):
            if not is_groove(window):
                continue
            key = (tuple(sorted({h[0] for h in window if h[2] == 0})),
                   tuple(sorted({h[0] for h in window if h[2] in (1, 2)})))
            if key in seen:
                continue
            seen.add(key)
            grooves.append((styles.index(style), int(row["bpm"]), int(row["drummer"].replace("drummer", "")), perf, window))
            kept += 1
            if kept >= MAX_PER_PERFORMANCE:
                break
    out = bytearray(b"RGRV")
    out += struct.pack("<HBB", 1, len(PIECES), len(styles))
    for s in styles:
        b = s.encode()
        out += struct.pack("<B", len(b)) + b
    out += struct.pack("<H", len(grooves))
    for style, bpm, drummer, perf, window in grooves:
        window = sorted(window)[:255]
        out += struct.pack("<BHBHB", style, bpm, drummer, perf, len(window))
        for step, offset, piece, vel in window:
            out += struct.pack("<BbBB", step, max(-50, min(50, round(offset * 100))), piece, max(1, min(127, vel)))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as f:
        f.write(out)
    print(f"{len(grooves)} grooves from {len(rows)} performances, {len(styles)} styles, {len(out) / 1e3:.0f} kB")


if __name__ == "__main__":
    main(sys.argv[1])
