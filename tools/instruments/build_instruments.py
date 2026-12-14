#!/usr/bin/env python3
"""Builds Riffley's sampled instruments from free sample libraries.

For each instrument a few notes across its range are taken at one or two
dynamics, mixed to mono, resampled to 32 kHz, trimmed with a fade and written
to app/src/main/assets/instruments/<name>/<n>.wav, with a manifest.txt of
"file root_midi layer" lines. The root pitch is measured from the sample
itself (YIN), so naming conventions don't matter.

Sources (clone each with git; see CREDITS.txt for licences):
  piano    https://github.com/sfzinstruments/SalamanderGrandPiano        CC BY 3.0
  strings  https://github.com/sgossner/VSCO-2-CE                         CC0
  bass     https://github.com/sfzinstruments/karoryfer.growlybass        CC0
  guitar   https://github.com/sfzinstruments/karoryfer.black-and-green-guitars  CC0
  upright  https://github.com/sfzinstruments/karoryfer.meatbass         CC0
  softbass the growlybass clone again, soft notes through a low-pass (no extra download)
  synthbass made here from sine waves (no download, nothing to credit)

Usage: python3 tools/instruments/build_instruments.py <dir with the clones> [instrument ...]
With instrument names, only those are rebuilt (e.g. upright softbass synthbass).
"""
import math
import os
import re
import sys

import numpy as np
import soundfile as sf
from scipy.signal import butter, resample_poly, sosfilt

from even_levels import even_folder

RATE = 32000
OUT = os.path.join(os.path.dirname(__file__), "../../app/src/main/assets/instruments")


def piano(root):
    files = []
    for name in sorted(os.listdir(os.path.join(root, "SalamanderGrandPiano/Samples"))):
        m = re.match(r"([A-G]#?)(\d)v(\d+)\.flac$", name)
        if m and m.group(1) in ("C", "F#") and m.group(3) in ("6", "12"):
            files.append((f"SalamanderGrandPiano/Samples/{name}", 0 if m.group(3) == "6" else 1))
    return files, 3.0


def strings(root):
    files = []
    # Violin first so it wins where sections overlap (see the dedupe in main).
    for folder in ("Strings/Violin Section/susVib", "Strings/Viola Section/susvib", "Strings/Cello Section/susvib"):
        for name in sorted(os.listdir(os.path.join(root, "VSCO-2-CE", folder))):
            if re.search(r"_v(2|3)(_1)?\.wav$", name):
                files.append((f"VSCO-2-CE/{folder}/{name}", 0))
    return files, 3.0


def bass(root):
    files = []
    for name in sorted(os.listdir(os.path.join(root, "karoryfer.growlybass/sustain"))):
        m = re.match(r"(\w+?)_(p|f)_rr1\.wav$", name)
        if m:
            files.append((f"karoryfer.growlybass/sustain/{name}", 0 if m.group(2) == "p" else 1))
    return files, 2.5


def guitar(root):
    files = []
    for name in sorted(os.listdir(os.path.join(root, "karoryfer.black-and-green-guitars/Samples/green/ord"))):
        m = re.match(r"twang_(a|c|eb|gb)(\d)_(mf|f)_rr1\.wav$", name)
        if m:
            files.append((f"karoryfer.black-and-green-guitars/Samples/green/ord/{name}", 0 if m.group(3) == "mf" else 1))
    return files, 2.5


def upright(root):
    """Meatbass: a double bass played pizzicato. Layer 2 of 4 for soft, layer 4 for loud."""
    files = []
    for name in sorted(os.listdir(os.path.join(root, "karoryfer.meatbass/Samples/pizz"))):
        m = re.match(r"([a-g]b?\d)_vl(2|4)_rr1\.wav$", name)
        if m:
            files.append((f"karoryfer.meatbass/Samples/pizz/{name}", 0 if m.group(2) == "2" else 1))
    return files, 2.5


def softbass(root):
    """Growlybass soft notes only (both layers), so the low-pass in SHAPE has less pick to hide."""
    files = []
    for name in sorted(os.listdir(os.path.join(root, "karoryfer.growlybass/sustain"))):
        m = re.match(r"(\w+?)_p_rr1\.wav$", name)
        if m:
            files.append((f"karoryfer.growlybass/sustain/{name}", 0))
    return files, 2.5


SYNTH_NAMES = ["c", "db", "d", "eb", "e", "f", "gb", "g", "ab", "a", "bb", "b"]


def synthbass(root):
    """A round synth bass, rendered here: a few sine harmonics whose top end
    closes over the first ~0.2 s (a soft pluck), then a steady tone that the
    engine loops while a note is held."""
    out = os.path.join(root, "riffley-synthbass")
    os.makedirs(out, exist_ok=True)
    rate = 48000
    t = np.arange(int(2.5 * rate)) / rate
    files = []
    for midi in range(28, 65, 4):  # E1 .. E4, a zone every major third
        hz = 440.0 * 2 ** ((midi - 69) / 12)
        x = np.zeros_like(t)
        for k in range(1, 9):
            if k * hz > 4000:
                break
            # Steady level falls fast with k (round); the pluck adds the upper ones briefly.
            steady = 1.0 / k ** 2.2
            pluck = (0.5 / k ** 1.2) * np.exp(-t * 14 * (k - 1)) if k > 1 else 0.0
            x += (steady + pluck) * np.sin(2 * np.pi * k * hz * t)
        env = np.minimum(1.0, t / 0.004) * (0.75 + 0.25 * np.exp(-t / 0.25))
        x = (x * env).astype(np.float32)
        name = f"synth_{SYNTH_NAMES[midi % 12]}{midi // 12 - 1}_0.wav"
        sf.write(os.path.join(out, name), x, rate, subtype="FLOAT")
        files.append((f"riffley-synthbass/{name}", 0))
    return files, 2.5


INSTRUMENTS = {"piano": piano, "strings": strings, "bass": bass, "guitar": guitar,
               "upright": upright, "softbass": softbass, "synthbass": synthbass}


def soften(x, rate):
    """Soft bass: take the string rattle and pick click off the Growlybass."""
    x = sosfilt(butter(4, 650, "lowpass", fs=rate, output="sos"), x)
    attack = min(len(x), int(0.012 * rate))
    x[:attack] *= np.linspace(0, 1, attack)
    return x.astype(np.float32)


def deboom(x, rate):
    """Upright: trim the sub rumble the room mics caught under the lowest notes."""
    return sosfilt(butter(2, 35, "highpass", fs=rate, output="sos"), x).astype(np.float32)


# The extra bass sounds are levelled to the original bass (median RMS of the
# first 0.5 s of its samples, measured on the committed assets).
MATCH_BASS = ("upright", "softbass", "synthbass")
BASS_RMS_DB = -20.4

# Optional per-instrument shaping, applied at 32 kHz after trimming.
SHAPE = {"softbass": soften, "upright": deboom}


NOTE_PC = {"c": 0, "c#": 1, "db": 1, "d": 2, "d#": 3, "eb": 3, "e": 4, "f": 5, "f#": 6, "gb": 6,
           "g": 7, "g#": 8, "ab": 8, "a": 9, "a#": 10, "bb": 10, "b": 11}


def name_midi(path):
    """MIDI note from a file name such as C1v6.flac, a2_f_rr1.wav or twang_eb3_mf_rr1.wav."""
    m = re.search(r"(?:^|[_/])([a-gA-G](?:#|b)?)(\d)(?=v\d|_)", os.path.basename(path))
    return (int(m.group(2)) + 1) * 12 + NOTE_PC[m.group(1).lower()]


def yin_midi(x, rate):
    """Pitch of the steady part of a sample, as a MIDI number with cents."""
    start = int(0.15 * rate)
    seg = x[start:start + int(0.2 * rate)]
    w = len(seg) // 2
    max_tau = min(w - 1, int(rate / 30))
    d = np.array([np.sum((seg[:w] - seg[t:t + w]) ** 2) for t in range(max_tau)])
    cmnd = d[1:] * np.arange(1, max_tau) / np.maximum(np.cumsum(d[1:]), 1e-12)
    min_tau = int(rate / 2000)
    tau = None
    for t in range(min_tau, len(cmnd)):
        if cmnd[t] < 0.15:
            while t + 1 < len(cmnd) and cmnd[t + 1] < cmnd[t]:
                t += 1
            tau = t + 1
            break
    if tau is None:
        tau = int(np.argmin(cmnd[min_tau:])) + min_tau + 1
    a, b, c = d[tau - 1], d[tau], d[tau + 1] if tau + 1 < len(d) else d[tau]
    denom = a - 2 * b + c
    t = tau + (0.5 * (a - c) / denom if abs(denom) > 1e-12 else 0.0)
    return 69 + 12 * math.log2(rate / t / 440.0)


def main(root, only=()):
    for inst, pick in INSTRUMENTS.items():
        if only and inst not in only:
            continue
        files, max_s = pick(root)
        out_dir = os.path.join(OUT, inst)
        os.makedirs(out_dir, exist_ok=True)
        rendered = []
        for path, layer in files:
            data, rate = sf.read(os.path.join(root, path), always_2d=True, dtype="float32")
            mono = data.mean(axis=1)
            midi = yin_midi(mono, rate)
            mono = resample_poly(mono, RATE, rate).astype(np.float32)
            # Skip leading silence, keep max_s, fade out the end.
            onset = int(np.argmax(np.abs(mono) > 0.02 * np.abs(mono).max()))
            mono = mono[max(0, onset - 32):][: int(max_s * RATE)]
            if inst in SHAPE:
                mono = SHAPE[inst](mono, RATE)
            fade = min(len(mono), int(0.3 * RATE))
            mono[len(mono) - fade:] *= np.linspace(1, 0, fade) ** 2
            rendered.append((mono, midi, layer, name_midi(path)))
        # File names give the note; libraries disagree on octave numbering and
        # YIN can slip an octave, so take the library's octave offset from the
        # median, and only the fine tuning (cents) from YIN.
        offset = 12 * round(float(np.median([(y - n) / 12 for _, y, _, n in rendered])))
        fixed = []
        for mono, y, layer, n in rendered:
            note = n + offset
            cents = (y - note + 6) % 12 - 6
            fixed.append((mono, note + (cents if abs(cents) < 0.5 else 0.0), layer))
        rendered = fixed
        if inst == "strings":
            # Sections overlap: keep one sample per note, from the section
            # listed first: violin, then viola, then cello for the low notes.
            by_root = {}
            for r in rendered:
                by_root.setdefault(round(r[1]), r)
            rendered = list(by_root.values())
        # Same loudness across the instrument's loud layer, layers kept apart.
        loud = max(np.abs(m).max() for m, _, _ in rendered)
        gain = 0.9 / loud
        if inst in MATCH_BASS:
            # Play about as loud as the original bass (median level of the first
            # half second), so swapping bass sounds doesn't jump the mix.
            rms = float(np.median([np.sqrt(np.mean(m[: RATE // 2] ** 2)) for m, _, _ in rendered]))
            gain = min(10 ** (BASS_RMS_DB / 20) / rms, 0.99 / loud)
        lines = []
        size = 0
        for i, (mono, midi, layer) in enumerate(sorted(rendered, key=lambda r: (r[2], r[1]))):
            name = f"{i}.wav"
            sf.write(os.path.join(out_dir, name), mono * gain, RATE, subtype="PCM_16")
            size += os.path.getsize(os.path.join(out_dir, name))
            lines.append(f"{name} {midi:.2f} {layer}")
        with open(os.path.join(out_dir, "manifest.txt"), "w") as f:
            f.write("\n".join(lines) + "\n")
        if inst == "strings":
            # The sections were recorded at very different levels, some notes swell
            # in slowly: even them out so every note plays at one level.
            even_folder(out_dir)
        print(f"{inst}: {len(lines)} samples, {size / 1e6:.1f} MB, roots {[round(float(l.split()[1])) for l in lines]}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:])
