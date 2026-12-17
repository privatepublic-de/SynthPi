#!/usr/bin/env python3
"""Generates the Granular engine's bundled samples (src/main/resources/audio/samples/).

Four short mono files, 16-bit, 48 kHz, each a different kind of material for
grains to read:

  Voice.wav    a sung vowel on C3 with vibrato, moving a - e - i - o - u:
               Position walks through the vowels (the fallback sample)
  Strings.wav  a C major chord of detuned saws, a low-pass opening and closing
  Bells.wav    a pentatonic bell phrase in C, inharmonic partials
  Wind.wav     noise through a slowly sweeping resonant band-pass, no pitch

All but Wind carry a sampler chunk with root key 48 (C3), the default of the
Root fader, so the reader's root path and the fader's are both exercised.
Each file fades in and out over 10 ms: grains read the sample as a loop.
Deterministic (seeded noise), pure Python, about half a minute.

    python3 tools/gen_samples.py [OUT_DIR]
"""
import math
import os
import random
import struct
import sys

SR = 48000
ROOT = 48
C3 = 440.0 * 2 ** ((48 - 69) / 12)


def write_wav(path, data, root):
    peak = max(1e-9, max(abs(v) for v in data))
    g = 10 ** (-1 / 20) / peak  # -1 dBFS
    fade = int(SR * 0.01)
    n = len(data)
    pcm = bytearray()
    for i, v in enumerate(data):
        f = min(1.0, i / fade, (n - 1 - i) / fade)
        pcm += struct.pack('<h', max(-32767, min(32767, round(v * g * f * 32767))))
    chunks = b'fmt ' + struct.pack('<IHHIIHH', 16, 1, 1, SR, SR * 2, 2, 16)
    if root is not None:
        smpl = struct.pack('<9I', 0, 0, round(1e9 / SR), root, 0, 0, 0, 0, 0)
        chunks += b'smpl' + struct.pack('<I', len(smpl)) + smpl
    chunks += b'data' + struct.pack('<I', len(pcm)) + pcm
    with open(path, 'wb') as fh:
        fh.write(b'RIFF' + struct.pack('<I', 4 + len(chunks)) + b'WAVE' + chunks)


VOWELS = [  # F1..F3 (Hz) and bandwidths, a male voice
    ((730, 1090, 2440), (90, 110, 170)),   # a
    ((530, 1840, 2480), (70, 100, 160)),   # e
    ((270, 2290, 3010), (60, 100, 170)),   # i
    ((570, 840, 2410), (70, 90, 160)),     # o
    ((300, 870, 2240), (60, 90, 150)),     # u
]


def voice(seconds=5.0):
    n = int(SR * seconds)
    hmax = int(7000 / C3)
    phases = [0.0] * (hmax + 1)
    out = [0.0] * n
    per = seconds / len(VOWELS)
    step = max(1, SR // 400)  # spectral envelope at 400 Hz control rate
    amps = [0.0] * (hmax + 1)
    rnd = random.Random(1)
    for i in range(n):
        t = i / SR
        if i % step == 0:
            pos = min(len(VOWELS) - 1.0001, max(0.0, t / per - 0.5))
            k = int(pos)
            x = pos - k
            x = x * x * (3 - 2 * x)
            (fa, ba), (fb, bb) = VOWELS[k], VOWELS[k + 1]
            fs = [fa[j] + (fb[j] - fa[j]) * x for j in range(3)]
            bs = [ba[j] + (bb[j] - ba[j]) * x for j in range(3)]
            for h in range(1, hmax + 1):
                f = h * C3
                env = sum((1.0 / (1 + ((f - fs[j]) / bs[j]) ** 2)) * (1.0, 0.5, 0.25)[j] for j in range(3))
                amps[h] = env / h ** 0.7
        vib = 1 + 0.006 * math.sin(2 * math.pi * 5.2 * t) * min(1.0, t / 0.6)
        f0 = C3 * vib
        s = 0.0
        for h in range(1, hmax + 1):
            phases[h] += h * f0 / SR
            s += amps[h] * math.sin(2 * math.pi * phases[h])
        out[i] = s + 0.004 * (rnd.random() - 0.5)
    return out


def strings(seconds=5.0):
    n = int(SR * seconds)
    notes = [48, 55, 60, 64]
    oscs = []
    for k, m in enumerate(notes):
        for d in (-7, 0, 6):
            f = 440 * 2 ** ((m - 69) / 12 + d / 1200)
            oscs.append([f / SR, (k * 0.37 + d * 0.013) % 1.0])
    out = [0.0] * n
    lp1 = lp2 = 0.0
    for i in range(n):
        t = i / SR
        s = 0.0
        for o in oscs:
            dt, ph = o
            ph += dt
            if ph >= 1:
                ph -= 1
            v = 2 * ph - 1
            if ph < dt:  # polyBLEP
                x = ph / dt
                v -= x + x - x * x - 1
            elif ph > 1 - dt:
                x = (ph - 1) / dt
                v -= x * x + x + x + 1
            o[1] = ph
            s += v
        cut = 600 + 3400 * (0.5 - 0.5 * math.cos(2 * math.pi * t / seconds))
        a = 1 - math.exp(-2 * math.pi * cut / SR)
        lp1 += a * (s - lp1)
        lp2 += a * (lp1 - lp2)
        out[i] = lp2
    return out


def bells(seconds=5.0):
    n = int(SR * seconds)
    out = [0.0] * n
    phrase = [(0.0, 60), (0.45, 64), (0.9, 67), (1.35, 69), (1.8, 72), (2.5, 67), (2.95, 64), (3.4, 60), (3.85, 55)]
    partials = [(0.5, 0.6, 3.0), (1.0, 1.0, 2.2), (1.19, 0.5, 1.6), (1.5, 0.35, 1.2),
                (2.0, 0.45, 0.9), (2.51, 0.25, 0.6), (2.99, 0.2, 0.45), (4.07, 0.12, 0.3)]
    for start, m in phrase:
        f = 440 * 2 ** ((m - 69) / 12)
        i0 = int(start * SR)
        for ratio, amp, dec in partials:
            fr = f * ratio
            if fr > 15000:
                continue
            w = 2 * math.pi * fr / SR
            for i in range(i0, n):
                t = (i - i0) / SR
                e = amp * math.exp(-t / dec * 3)
                if e < 1e-4:
                    break
                out[i] += e * math.sin(w * (i - i0)) * min(1.0, t / 0.002)
    return out


def wind(seconds=5.0):
    n = int(SR * seconds)
    rnd = random.Random(7)
    out = [0.0] * n
    lo = bp = 0.0
    for i in range(n):
        t = i / SR
        fc = 500 * 2 ** (2.2 * (0.5 - 0.5 * math.cos(2 * math.pi * t / seconds * 1.5)))
        f = 2 * math.sin(math.pi * fc / SR)
        q = 0.12
        x = rnd.random() * 2 - 1
        hi = x - lo - q * bp
        bp += f * hi
        lo += f * bp
        out[i] = bp * (0.6 + 0.4 * math.sin(2 * math.pi * 0.7 * t))
    return out


def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(os.path.abspath(__file__)), '..', 'src', 'main', 'resources', 'audio', 'samples')
    os.makedirs(out_dir, exist_ok=True)
    for name, fn, root in (('Voice', voice, ROOT), ('Strings', strings, ROOT),
                           ('Bells', bells, ROOT), ('Wind', wind, None)):
        write_wav(os.path.join(out_dir, name + '.wav'), fn(), root)
        print('wrote', name + '.wav')


if __name__ == '__main__':
    main()
