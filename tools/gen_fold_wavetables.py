#!/usr/bin/env python3
"""Generates the Fold wave set (src/main/resources/audio/wt/fold/).

A sine through a triangle wavefolder, tri(g·sin(x) + b), where
tri(u) = 2/π · asin(sin(π/2 · u)) passes -1..1 unchanged and reflects
everything beyond. The Wave fader walks the frames in order:

  frames 01-17  symmetric fold, gain 1 (pure sine) to 9 in steps of 0.5:
                odd harmonics, the ripple moving up the spectrum as the
                folds multiply
  frames 18-24  gain keeps rising to 10.75 while a bias pushes the fold
                off centre (up to 1, the most lopsided): even harmonics
                come in, nasal and gritty

Each cycle is computed on a fine grid (16384 points, aliasing far below
16 bits), cut to the harmonics a 600-sample cycle holds (1..299, all
WaveTables keeps) and resynthesised as 600 samples, 16-bit mono, the format
of the AKWF waves next to it. WaveTables removes DC and levels every frame.

    python3 tools/gen_fold_wavetables.py [OUT_DIR]
"""
import cmath
import math
import os
import struct
import sys

GRID = 16384
CYCLE = 600
HARMONICS = 299

# (gain, bias) per frame, in Wave-fader order. Neighbouring frames must stay
# alike, or a Wave sweep crossfades two timbres instead of folding: a gain
# step of 0.5 keeps the spectra's correlation near 0.8 at any depth, a bias
# step of 0.15 near 0.97.
FRAMES = [(1 + 0.5 * i, 0.0) for i in range(17)] + [
    (9.25, 0.15), (9.5, 0.30), (9.75, 0.45), (10.0, 0.60), (10.25, 0.75), (10.5, 0.90), (10.75, 1.0),
]


def tri(u):
    return 2 / math.pi * math.asin(math.sin(math.pi / 2 * u))


def fft(a):
    """In-place iterative radix-2 FFT of a list of complex numbers."""
    n = len(a)
    j = 0
    for i in range(1, n):
        bit = n >> 1
        while j & bit:
            j ^= bit
            bit >>= 1
        j |= bit
        if i < j:
            a[i], a[j] = a[j], a[i]
    size = 2
    while size <= n:
        w = cmath.exp(-2j * math.pi / size)
        half = size // 2
        for start in range(0, n, size):
            wk = 1
            for k in range(half):
                t = wk * a[start + k + half]
                a[start + k + half] = a[start + k] - t
                a[start + k] += t
                wk *= w
        size *= 2
    return a


def frame(gain, bias):
    fine = [complex(tri(gain * math.sin(2 * math.pi * i / GRID) + bias)) for i in range(GRID)]
    spec = fft(fine)
    coef = [spec[k] * 2 / GRID for k in range(1, HARMONICS + 1)]
    out = []
    for i in range(CYCLE):
        ph = 2 * math.pi * i / CYCLE
        s = 0.0
        for k, c in enumerate(coef, 1):
            s += c.real * math.cos(k * ph) - c.imag * math.sin(k * ph)
        out.append(s)
    mean = sum(out) / CYCLE
    out = [x - mean for x in out]
    peak = max(abs(x) for x in out)
    return [x / peak * 0.95 for x in out]


def write_wav(path, samples, rate=44100):
    data = b"".join(struct.pack("<h", max(-32767, min(32767, round(x * 32767)))) for x in samples)
    with open(path, "wb") as f:
        f.write(b"RIFF" + struct.pack("<I", 36 + len(data)) + b"WAVE")
        f.write(b"fmt " + struct.pack("<IHHIIHH", 16, 1, 1, rate, rate * 2, 2, 16))
        f.write(b"data" + struct.pack("<I", len(data)) + data)


def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(__file__), "..", "src", "main", "resources", "audio", "wt", "fold")
    os.makedirs(out_dir, exist_ok=True)
    for n, (g, b) in enumerate(FRAMES, 1):
        name = f"{n:02d}_fold.wav"
        write_wav(os.path.join(out_dir, name), frame(g, b))
        print(f"{name}  gain {g:5.2f}  bias {b:.2f}")


if __name__ == "__main__":
    main()
