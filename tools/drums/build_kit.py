#!/usr/bin/env python3
"""Builds Riffley's bundled drum kit from Karoryfer's Big Rusty Drums (CC0).

Picks a few velocity layers per drum, mixes the close and overhead mics to
mono, trims the tail and writes 16-bit 48 kHz WAVs to
app/src/main/assets/drums/kit/<piece>_<layer>.wav.

Usage: git clone https://github.com/sfzinstruments/karoryfer.big-rusty-drums kit
       python3 tools/drums/build_kit.py kit
"""
import os
import sys

import numpy as np
import soundfile as sf
from scipy.signal import resample_poly

RATE = 48000
OUT = os.path.join(os.path.dirname(__file__), "../../app/src/main/assets/drums/kit")

# piece: (folder, file prefix, {mic: gain}, velocity layers soft..hard, max seconds)
PIECES = {
    "kick": ("kick_24/kick", "k", {"kick": 1.0, "oh": 0.5}, [5, 9, 13], 1.2),
    "snare": ("snare_14/center", "sn_center", {"top": 1.0, "btm": 0.35, "oh": 0.6}, [3, 6, 9], 1.2),
    "sidestick": ("snare_14/sidestick", "sn_ss", {"top": 1.0, "oh": 0.6}, [2, 4], 0.6),
    "hihat_closed": ("hihat_14/tc", "ht_tc", {"cl": 1.0, "oh": 0.6}, [3, 5, 7], 0.6),
    "hihat_open": ("hihat_14/open", "ht_open", {"cl": 1.0, "oh": 0.6}, [2, 4, 6], 1.8),
    "hihat_pedal": ("hihat_14/footspl", "ht_footspl", {"cl": 1.0, "oh": 0.6}, [2, 4], 0.5),
    "tom_high": ("tom_14/center", "t14", {"cl": 1.0, "oh": 0.5}, [2, 4, 6], 1.5),
    "tom_mid": ("tom_18/center", "t18", {"cl": 1.0, "oh": 0.5}, [3, 5, 7], 1.6),
    "tom_low": ("tom_22/center", "t22", {"cl": 1.0, "oh": 0.5}, [2, 4, 6], 1.8),
    "crash": ("crash_17/cr", "cr", {"cl": 0.7, "oh": 1.0}, [2, 4, 5], 2.8),
    "ride": ("ride_22/rd", "rd", {"cl": 1.0, "oh": 0.6}, [3, 6, 9], 2.0),
    "ride_bell": ("ride_22/bl", "rd_bl", {"cl": 1.0, "oh": 0.6}, [2, 4], 2.0),
}


def load(path):
    data, rate = sf.read(path, always_2d=True, dtype="float32")
    mono = data.mean(axis=1)
    if rate != RATE:
        mono = resample_poly(mono, RATE, rate).astype(np.float32)
    return mono


def main(kit):
    os.makedirs(OUT, exist_ok=True)
    peak_all = 0.0
    rendered = {}
    for piece, (folder, prefix, mics, layers, max_s) in PIECES.items():
        for i, vl in enumerate(layers):
            mix = None
            for mic, gain in mics.items():
                x = load(os.path.join(kit, "Samples", folder, mic, f"{prefix}_vl{vl}_rr1.flac")) * gain
                if mix is None:
                    mix = x
                else:
                    n = max(len(mix), len(x))
                    mix = np.pad(mix, (0, n - len(mix))) + np.pad(x, (0, n - len(x)))
            n = min(len(mix), int(max_s * RATE))
            mix = mix[:n]
            fade = min(n, int(0.15 * RATE))
            mix[n - fade:] *= np.linspace(1, 0, fade) ** 2
            rendered[f"{piece}_{i}"] = mix
            peak_all = max(peak_all, float(np.abs(mix).max()))
    # One gain for the whole kit, so the pieces keep their natural balance.
    gain = 0.9 / peak_all
    total = 0
    for name, mix in rendered.items():
        path = os.path.join(OUT, name + ".wav")
        sf.write(path, mix * gain, RATE, subtype="PCM_16")
        total += os.path.getsize(path)
    print(f"{len(rendered)} samples, {total / 1e6:.1f} MB")


if __name__ == "__main__":
    main(sys.argv[1])
