#!/usr/bin/env python3
"""Cuts Granular's bundled samples made from the author's own recordings.

Fire, Lift Rattle, Lift Squeak, Coffee Sputter and Kitchen, and Lueh and Kazoo
(a sung G3, then a kazoo's A2, each at its own pitch): what SampleBuild
can't do is done here (low cut, a look-ahead peak limiter for crackles and
bangs far above the rest, and Kitchen, nine short hits in a row); it then
builds the bundled files from these (tools/samples.json).

The recordings aren't in the repository: SRC_DIR (default
samples-audition/noisy/src, git-excluded) needs feuer-grillkohle-48k.wav,
klapperfahrstuhl.wav, "Kaffee kaputt.wav", Kitchen's hits,
lues_pitch_corrected.aif and 1-a.aif (the kazoo). Needs ffmpeg,
numpy and scipy.

    python3 tools/cut_foley.py [SRC_DIR [OUT_DIR]]
"""
import os
import subprocess
import sys
import wave

import numpy as np
from scipy.ndimage import maximum_filter1d, uniform_filter1d
from scipy.signal import butter, resample, sosfiltfilt

SR = 48000
SRC = sys.argv[1] if len(sys.argv) > 1 else "samples-audition/noisy/src"
OUT = sys.argv[2] if len(sys.argv) > 2 else "samples-audition/noisy"
KITCHEN = "ICE1 GLAS1 KRONK1 METAL2 CLICK1 GLAS2 SNAP01 RUELPS1 KORK1".split()


def read(name):
    """The first channel at 48 kHz."""
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", os.path.join(SRC, name), "-af", "pan=mono|c0=c0",
                          "-ar", str(SR), "-f", "f32le", "-"], capture_output=True, check=True).stdout
    return np.frombuffer(raw, np.float32).astype(float)


def low_cut(x, hz):
    return sosfiltfilt(butter(2, hz, "hp", fs=SR, output="sos"), x)


def limit(x, over):
    """Peaks held at `over` dB above the RMS, the gain moving over 3 ms."""
    ceiling, n = np.sqrt((x ** 2).mean()) * 10 ** (over / 20), int(.003 * SR)
    gain = np.minimum(1, ceiling / np.maximum(maximum_filter1d(np.abs(x), 2 * n + 1), 1e-9))
    return x * uniform_filter1d(gain, n)


def fade(x, a, b):
    x, a, b = x.copy(), int(a * SR), int(b * SR)
    x[:a] *= np.linspace(0, 1, a)
    x[-b:] *= np.linspace(1, 0, b)
    return x


def trim(x, db):
    """From the first to the last 10 ms within `db` of the peak."""
    n = SR // 100
    env = np.array([np.abs(x[i:i + n]).max() for i in range(0, len(x), n)])
    loud = np.where(env > env.max() * 10 ** (-db / 20))[0]
    return x[loud[0] * n:(loud[-1] + 1) * n]


def cut(name, start, end, hz, over):
    return fade(limit(low_cut(read(name)[int(start * SR):int(end * SR)], hz), over), .01, .2)


def kitchen():
    """The hits one after another, 10 ms overlapped, the dense ones turned down."""
    out, lap = np.zeros(SR // 100), SR // 100
    for hit in KITCHEN:
        x = trim(low_cut(read(hit + ".wav"), 30), 38)
        x = fade(x / np.abs(x).max(), .001, .012)
        x *= min(1, .22 / np.sqrt((x ** 2).mean()))
        out = np.concatenate([out[:-lap], out[-lap:] + x[:lap], x[lap:]])
    return out


def note(name, start, end, faster):
    """One note, trimmed by its RMS, played `faster` to sit on its pitch, at RMS 1."""
    x = low_cut(read(name), 60)[int(start * SR):int(end * SR)]
    n = SR // 100
    env = np.array([np.sqrt((x[i:i + n] ** 2).mean()) for i in range(0, len(x), n)])
    loud = np.where(env > env.max() * 10 ** (-26 / 20))[0]
    x = x[loud[0] * n:(loud[-1] + 1) * n]
    padded = np.concatenate([x, np.zeros(len(x) // 10)])
    x = resample(padded, int(round(len(padded) / faster)))[:int(len(x) / faster)]
    return x / np.sqrt((x ** 2).mean())


def lueh_and_kazoo():
    """The sung G3 (196 Hz), over 30 ms into the kazoo's A2 (110 Hz); the factors are measured (YIN, median)."""
    sung, kazoo = note("lues_pitch_corrected.aif", 5.8, 8.8, 1.001788), note("1-a.aif", 0, 9, 1.000100)
    n = int(.03 * SR)
    w = np.sin(np.linspace(0, np.pi / 2, n))
    return np.concatenate([sung[:-n], sung[-n:] * w[::-1] + kazoo[:n] * w, kazoo[n:]])


def write(name, x):
    x = x / np.abs(x).max() * 10 ** (-1 / 20)
    with wave.open(os.path.join(OUT, name + ".wav"), "wb") as w:
        w.setparams((1, 2, SR, 0, "NONE", ""))
        w.writeframes(np.round(x * 32767).astype("<i2").tobytes())
    print(f"{name:15} {len(x) / SR:5.2f} s")


write("Fire", cut("feuer-grillkohle-48k.wav", 30.6, 40.8, 120, 12))
write("Lift Rattle", cut("klapperfahrstuhl.wav", 223.5, 230.6, 50, 13))
write("Lift Squeak", cut("klapperfahrstuhl.wav", 281.5, 293, 50, 13))
write("Coffee Sputter", fade(low_cut(read("Kaffee kaputt.wav"), 30)[31 * SR:int(39.95 * SR)], .005, .15))
write("Kitchen", kitchen())
write("Lueh and Kazoo", fade(lueh_and_kazoo(), .005, .12))
