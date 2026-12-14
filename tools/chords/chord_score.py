"""Shared scoring for the chord benchmarks: runs native-tests' chord_bench on
a WAV and compares its chord per beat with reference labels.

Scores (MIREX-style, per beat):
  root:   the root is right (beats where the reference has a chord)
  majmin: root and major/minor family right (7ths count as their triad;
          references that are neither, e.g. dim or sus, are skipped)
"""
import subprocess

NOTE = {"C": 0, "B#": 0, "C#": 1, "Db": 1, "D": 2, "D#": 3, "Eb": 3, "E": 4, "Fb": 4, "F": 5, "E#": 5,
        "F#": 6, "Gb": 6, "G": 7, "G#": 8, "Ab": 8, "A": 9, "A#": 10, "Bb": 10, "B": 11, "Cb": 11}
# Detector quality codes (core/ChordDetector.h): 0 maj, 1 min, 2 7, 3 m7, 4 maj7, 5 sus2, 6 sus4, 7 dim, 8 power
CODE_FAMILY = {0: "maj", 1: "min", 2: "maj", 3: "min", 4: "maj"}
HARTE_FAMILY = {"maj": "maj", "min": "min", "7": "maj", "maj7": "maj", "min7": "min", "maj6": "maj",
                "min6": "min", "9": "maj", "maj9": "maj", "min9": "min", "minmaj7": "min", "": "maj"}


def parse_harte(label):
    """'A:min7' -> (9, 'min'); 'N' -> None; unknown family -> (root, None)."""
    if label in ("N", "X", None):
        return None
    root, _, rest = label.partition(":")
    quality = rest.split("/")[0].split("(")[0]
    if root not in NOTE:
        return None
    return NOTE[root], HARTE_FAMILY.get(quality)


def run_bench(binary, wav, bpm, beats_per_bar, start=0.0, drones=()):
    out = subprocess.run([binary, wav, str(bpm), str(beats_per_bar), str(start), *map(str, drones)],
                         check=True, capture_output=True, text=True).stdout
    beats = []
    for line in out.splitlines():
        p = line.split()
        if p[0] == "key":
            continue
        root, code = int(p[0]), int(p[1])
        beats.append(None if root < 0 else (root, CODE_FAMILY.get(code)))
    return beats


class Tally:
    def __init__(self):
        self.root = self.majmin = self.n_root = self.n_majmin = 0

    def add(self, got, want):
        """got/want: (root, family) or None."""
        if want is None:
            return
        self.n_root += 1
        if got is not None and got[0] == want[0]:
            self.root += 1
        if want[1] is not None:
            self.n_majmin += 1
            if got is not None and got == want:
                self.majmin += 1

    def merge(self, other):
        self.root += other.root
        self.majmin += other.majmin
        self.n_root += other.n_root
        self.n_majmin += other.n_majmin

    def pct(self):
        r = 100.0 * self.root / self.n_root if self.n_root else 0.0
        m = 100.0 * self.majmin / self.n_majmin if self.n_majmin else 0.0
        return r, m
