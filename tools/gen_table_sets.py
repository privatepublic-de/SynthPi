#!/usr/bin/env python3
"""Generates six of the Table wave sets (src/main/resources/audio/wt/<set>/):
Sync, Reso, Bits, Glass and Vowels by formula, Scan from the AKWF collection
(CC0, https://www.adventurekid.se/akrt/waveforms).

Each set is one continuous change, so a Wave sweep transforms one timbre
instead of crossfading unrelated ones: the spectra's correlation between
neighbours is printed as "match" and should stay near 0.8 or above (Scan is
meant to jump: 24 very different waves, ordered by likeness and turned to fit
each other). Frames that would lose level to WaveTables' peak ceiling show as
"level loss".

Cycles are 600 samples, 16-bit mono, harmonics 1..299 (all WaveTables keeps).
A different frame count needs the same number in WaveTables.SET_FILES.

    python3 tools/gen_table_sets.py OUT_DIR AKWF_DIR
"""
import cmath, glob, math, os, struct, sys
from multiprocessing import Pool

CYCLE, H = 600, 299
TAU = 2 * math.pi
COS = [math.cos(TAU * i / CYCLE) for i in range(CYCLE)]
SIN = [math.sin(TAU * i / CYCLE) for i in range(CYCLE)]

# ---- spectra: list c[k-1], x(t) = sum Re(c_k e^{i k t})

def from_jumps(jumps):
    """Exact series of a piecewise function of equal slopes: (position 0..1, jump)."""
    return [sum(2 * j / (1j * TAU * k) * cmath.exp(-1j * TAU * k * t) for t, j in jumps) for k in range(1, H + 1)]

def from_func(f, n=1 << 14):
    a = [complex(f(i / n)) for i in range(n)]
    fft(a)
    return [a[k] * 2 / n for k in range(1, H + 1)]

def fft(a):
    n = len(a); j = 0
    for i in range(1, n):
        bit = n >> 1
        while j & bit: j ^= bit; bit >>= 1
        j |= bit
        if i < j: a[i], a[j] = a[j], a[i]
    size = 2
    while size <= n:
        half = size // 2
        w = [cmath.exp(-1j * TAU * k / size) for k in range(half)]
        for s in range(0, n, size):
            for k in range(half):
                t = w[k] * a[s + k + half]
                a[s + k + half] = a[s + k] - t
                a[s + k] += t
        size *= 2

# ---- the sets

def sync_frame(r, master=0.35):
    """Saw restarted every cycle at r times its pitch, plus some of the master
    saw, which keeps the fundamental where the ratio is whole."""
    jumps = []
    m = 1
    while m / r < 1 - 1e-9: jumps.append((m / r, -2.0)); m += 1
    jumps.append((0.0, -2.0 * (r - (m - 1)) - 2.0 * master))
    return from_jumps(jumps)

def reso_frame(r):
    """Casio CZ resonance: a wave at r times the pitch under a falling ramp."""
    return from_func(lambda t: (1 - t) * (1 - math.cos(TAU * r * t)))

def bits_frame(w):
    """A bending sine held for fewer and fewer steps and levels."""
    n = 40 * (5.2 / 40) ** w
    levels = 12 * (3 / 12) ** w
    bend = 1.5 * w
    def v(i):
        t = TAU * i / n
        return round(math.sin(t + bend * math.sin(t)) * levels) / levels
    steps = [v(i) for i in range(math.ceil(n - 1e-9))]
    jumps = [(i / n, steps[i] - steps[i - 1]) for i in range(len(steps))]
    return from_jumps(jumps)

def path(points, w):
    x = w * (len(points) - 1); i = min(int(x), len(points) - 2); f = x - i
    f = f * f * (3 - 2 * f)
    return points[i] + (points[i + 1] - points[i]) * f

def glass_frame(w):
    """Fundamental and three lone partials that wander over the harmonics."""
    lines = [(path([3, 8, 5, 10, 4], w), .75), (path([7, 13, 19, 12, 23], w), .6), (path([15, 24, 31, 38, 29], w), .42)]
    c = []
    for k in range(1, H + 1):
        a = 1.0 if k == 1 else 0.0
        for p, g in lines: a += g * math.exp(-((k - p) / .62) ** 2)
        c.append(a * cmath.exp(1j * (k * k * 2.399963)))
    return c

VOWELS = [  # u o a e i: formant Hz and level
    ((320, 800, 2240, 3300), (1, .55, .16, .10)), ((500, 900, 2500, 3400), (1, .75, .22, .14)),
    ((760, 1200, 2550, 3500), (1, .9, .45, .25)), ((480, 1850, 2550, 3600), (1, .8, .6, .3)),
    ((290, 2250, 3000, 3700), (1, .8, .75, .4))]
def vowel_frame(w):
    """Pulse train through four formants, true to pitch at C3 (131 Hz)."""
    f0 = 130.8; c = []
    F = [math.exp(path([math.log(v[0][j]) for v in VOWELS], w)) for j in range(4)]
    G = [path([v[1][j] for v in VOWELS], w) for j in range(4)]
    for k in range(1, H + 1):
        f = k * f0; s = 0
        for j in range(4):
            bw = (70, 90, 130, 190)[j]
            s += (-1) ** j * G[j] * (bw * F[j]) / complex(F[j] ** 2 - f * f, bw * f) * (1 + j * .4)
        c.append(abs(s + .02 / (1 + k / 12)) * k ** -.35)
    e = math.sqrt(sum(a * a for a in c))
    c[0] = max(c[0], .35 * e)  # some body under the open vowels
    # phases for a low peak, the same in every frame so neighbours add up
    return [a * cmath.exp(1j * (k * k * 2.399963)) for k, a in enumerate(c, 1)]

# ---- Scan

def read(p):
    b = open(p, "rb").read(); i = 12; ch = 1; bits = 0; x = None
    while i < len(b) - 8:
        n = struct.unpack("<I", b[i + 4:i + 8])[0]
        if b[i:i + 4] == b"fmt ": ch, = struct.unpack("<H", b[i + 10:i + 12]); bits, = struct.unpack("<H", b[i + 22:i + 24])
        if b[i:i + 4] == b"data": x = b[i + 8:i + 8 + n]
        i += 8 + n + (n & 1)
    if bits != 16 or not x: return None
    return struct.unpack("<%dh" % (len(x) // 2), x[:len(x) // 2 * 2])[::ch]

def spec(x, hmax):
    n = len(x)
    c = [math.cos(TAU * j / n) for j in range(n)]; s = [math.sin(TAU * j / n) for j in range(n)]
    out = []
    for k in range(1, min(hmax, n // 2 - 1) + 1):
        out.append(complex(sum(v * c[t * k % n] for t, v in enumerate(x)), -sum(v * s[t * k % n] for t, v in enumerate(x))) * 2 / n)
    e = math.sqrt(sum(abs(z) ** 2 for z in out)) or 1
    return [z / e for z in out] + [0j] * (hmax - len(out))

def low_spec(p):
    x = read(p)
    if not x or len(x) < 100 or max(map(abs, x)) < 500: return None
    m = sum(x) / len(x); rms = math.sqrt(sum((v - m) ** 2 for v in x) / len(x))
    return None if max(abs(v - m) for v in x) > 2.6 * rms else spec(x, 40)  # spiky: would be turned down

def scan(akwf):
    files = sorted(f for f in glob.glob(glob.escape(akwf) + "/*/*.wav") if "AKWF_bw_" not in f)
    with Pool() as pool: S = pool.map(low_spec, files, 32)
    C = []
    for f, s in zip(files, S):
        if s is None: continue
        cen = sum((k + 1) * abs(z) ** 2 for k, z in enumerate(s))
        if not 1.8 < cen < 14 or abs(s[0]) < .22: continue
        C.append((f, [max(-42, 20 * math.log10(abs(z) + 1e-9)) / (1 + .04 * k) for k, z in enumerate(s)], cen))
    print(f"scan: {len(files)} files, {len(C)} candidates")
    def d(a, b): return math.sqrt(sum((x - y) ** 2 for x, y in zip(a[1], b[1])) / len(a[1]))
    # the most different ones, at most two a folder
    pick = [min(C, key=lambda c: c[2])]; near = [d(c, pick[0]) for c in C]
    while len(pick) < 24:
        order = sorted(range(len(C)), key=lambda i: -near[i])
        for i in order:
            if sum(os.path.dirname(p[0]) == os.path.dirname(C[i][0]) for p in pick) < 2: break
        pick.append(C[i]); near = [min(n, d(c, C[i])) for n, c in zip(near, C)]
    # shortest path from the dullest (nearest neighbour, then 2-opt)
    p = [pick.pop(0)]
    while pick: q = min(pick, key=lambda c: d(p[-1], c)); pick.remove(q); p.append(q)
    better = True
    while better:
        better = False
        for i in range(1, len(p) - 1):
            for j in range(i + 1, len(p)):
                old = d(p[i - 1], p[i]) + (d(p[j], p[j + 1]) if j + 1 < len(p) else 0)
                new = d(p[i - 1], p[j]) + (d(p[i], p[j + 1]) if j + 1 < len(p) else 0)
                if new < old - 1e-6: p[i:j + 1] = reversed(p[i:j + 1]); better = True
    out = []
    for f, _, cen in p:
        s = spec(read(f), H)
        if out:  # turn (and flip) it onto the frame before
            prev = out[-1]; x = [a.conjugate() * b for a, b in zip(prev, s)]
            best = max(((sum((x[k] * cmath.exp(1j * TAU * (k + 1) * t / 600)).real for k in range(60)), t) for t in range(600)), key=lambda b: abs(b[0]))
            sg = 1 if best[0] > 0 else -1
            s = [sg * z * cmath.exp(1j * TAU * (k + 1) * best[1] / 600) for k, z in enumerate(s)]
        out.append(s); print(f"  {os.path.basename(f):32} centroid {cen:4.1f}")
    return out

# ---- output and numbers

def cycle(c): return [sum(z.real * COS[i * k % CYCLE] - z.imag * SIN[i * k % CYCLE] for k, z in enumerate(c, 1)) for i in range(CYCLE)]

def write(a):
    path_, c = a
    x = cycle(c); pk = max(map(abs, x))
    data = b"".join(struct.pack("<h", round(v / pk * .95 * 32767)) for v in x)
    with open(path_, "wb") as f:
        f.write(b"RIFF" + struct.pack("<I", 36 + len(data)) + b"WAVEfmt " + struct.pack("<IHHIIHH", 16, 1, 1, 44100, 88200, 2, 16) + b"data" + struct.pack("<I", len(data)) + data)
    rms = math.sqrt(sum(v * v for v in x) / CYCLE)
    return pk / rms

def main():
    out, akwf = sys.argv[1:3]
    lin = lambda n: [i / (n - 1) for i in range(n)]
    sets = {
        "sync": [sync_frame(1 + 5.5 * w ** 1.2) for w in lin(64)],
        "reso": [reso_frame(1 + 15 * w ** 1.4) for w in lin(48)],
        "bits": [bits_frame(w) for w in lin(40)],
        "glass": [glass_frame(w) for w in lin(48)],
        "scan": scan(akwf),
        "vowels": [vowel_frame(w) for w in lin(33)],
    }
    for name, fr in sets.items():
        os.makedirs(f"{out}/{name}", exist_ok=True)
        for old in glob.glob(f"{glob.escape(out)}/{name}/*.wav"): os.remove(old)
        with Pool() as pool: crest = pool.map(write, [(f"{out}/{name}/{i:02d}_{name}.wav", c) for i, c in enumerate(fr, 1)])
        E = [math.sqrt(sum(abs(z) ** 2 for z in c)) for c in fr]
        co = [sum((a * b.conjugate()).real for a, b in zip(fr[i], fr[i + 1])) / E[i] / E[i + 1] for i in range(len(fr) - 1)]
        h1 = [20 * math.log10(abs(c[0]) / e * 1.0 + 1e-9) for c, e in zip(fr, E)]
        cen = [sum(k * abs(z) ** 2 for k, z in enumerate(c, 1)) / e ** 2 for c, e in zip(fr, E)]
        lvl = [20 * math.log10(min(1, 2.5 / c)) for c in crest]
        print(f"{name:7} n={len(fr)} match mean {sum(co)/len(co):.2f} min {min(co):.2f} | centroid {min(cen):.1f}-{max(cen):.1f} | H1 {min(h1):.1f}..{max(h1):.1f} dB | crest max {max(crest):.2f}, level loss max {min(lvl):.1f} dB")

if __name__ == "__main__": main()
