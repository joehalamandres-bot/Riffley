#!/usr/bin/env python3
"""Evens out the loudness of a sampled instrument's notes, in place.

Some sample libraries record neighbouring notes at very different levels
(VSCO's string sections mix dynamics and players), and some notes take most
of a second to swell in. Played at one velocity they then come out patchy:
a few notes all but vanish, short ones most of all. For each sample this:
  - measures its steady level (median loudness of the held part),
  - starts it where the sound has nearly arrived, keeping a short attack,
  - scales it so every sample of a layer sits at the level of the layer's
    louder notes (75th percentile), so the quiet ones come up rather than
    the whole instrument going down.

Usage: python3 tools/instruments/even_levels.py app/src/main/assets/instruments/strings
(build_instruments.py runs it on the strings after building them.)
"""
import os
import sys
import wave

import numpy as np

WINDOW_S = 0.05      # loudness measured in 50 ms windows
ARRIVED = 0.5        # a note has arrived once it reaches half its steady level
KEEP_ATTACK_S = 0.06 # sound kept before that point, so the bow still bites in
FADE_IN_S = 0.01
PEAK_LIMIT = 0.97


def read(path):
    with wave.open(path) as w:
        rate = w.getframerate()
        x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768
    return x, rate


def write(path, x, rate):
    pcm = np.clip(np.round(x * 32767), -32768, 32767).astype(np.int16)
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(pcm.tobytes())


def windows(x, rate):
    n = int(WINDOW_S * rate)
    count = max(1, len(x) // n)
    return np.sqrt(np.mean(x[: count * n].reshape(count, n) ** 2, axis=1)), n


def steady_level(x, rate):
    """Median loudness of the held part: from 0.3 s in up to the fade at the end."""
    rms, _ = windows(x, rate)
    a = int(0.3 / WINDOW_S)
    b = max(a + 1, len(rms) - int(0.4 / WINDOW_S))
    return float(np.median(rms[a:b])) if b > a else float(np.median(rms))


def trim_slow_start(x, rate):
    rms, n = windows(x, rate)
    level = steady_level(x, rate)
    arrived = int(np.argmax(rms >= ARRIVED * level)) * n
    start = max(0, arrived - int(KEEP_ATTACK_S * rate))
    if start == 0:
        return x
    y = x[start:].copy()
    fade = int(FADE_IN_S * rate)
    y[:fade] *= np.linspace(0, 1, fade)
    return y


def even_folder(folder):
    lines = [l.split() for l in open(os.path.join(folder, "manifest.txt")) if l.strip()]
    samples = {}
    for name, root, layer in lines:
        x, rate = read(os.path.join(folder, name))
        x = trim_slow_start(x, rate)
        samples[name] = (x, rate, layer, steady_level(x, rate))
    for layer in sorted({s[2] for s in samples.values()}):
        group = {k: v for k, v in samples.items() if v[2] == layer}
        target = float(np.percentile([v[3] for v in group.values()], 75))
        for name, (x, rate, _, level) in group.items():
            gain = target / max(level, 1e-6)
            gain = min(gain, PEAK_LIMIT / max(float(np.abs(x).max()), 1e-6))
            write(os.path.join(folder, name), x * gain, rate)
            print(f"{name}: steady {level:.3f} -> {level * gain:.3f}, gain {gain:.2f}, {len(x) / rate:.2f} s")


if __name__ == "__main__":
    for folder in sys.argv[1:]:
        even_folder(folder)
