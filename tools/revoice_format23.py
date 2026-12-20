#!/usr/bin/env python3
"""Re-voices the bank patches the format 23 audit lists (patches/MODMATRIX.md,
Decision 14): extra slots and Tune offsets so the new laws play as the old
ones did. Prints what it does. Run from the repo root."""
import sys, json, math
sys.path.insert(0, 'tools'); import patches as PT
S0, F = 391, 5
LN2 = math.log(2)

def xc(v): c = (v - .5) * 2; return math.copysign(c ** 4, c)
def dv(e): e = max(-1, min(1, e)); return .5 + .5 * math.copysign(abs(e) ** .25, e)
def L(d, u): return math.log2(1 + d * u) / 4  # the old linear Pitch All in octaves/4

class Patch:
    def __init__(self, file):
        self.file = file
        self.p = [p for p in PT.load_bank() if p['_file'].name == file][0]
        self.v = {q['index']: q['val'] for q in self.p['params']}
    def slots(self):
        return [[self.v[S0 + F * s + k] for k in range(F)] for s in range(12)]
    def find(self, src, tgt, via=0):
        for s, sl in enumerate(self.slots()):
            if round(sl[0] * 1023) == src and round(sl[1] * 1023) == tgt and round(sl[3] * 1023) == via:
                return s
        raise KeyError((src, tgt, via))
    def add(self, src, tgt, depth, via=0, inv=0):
        for s, sl in enumerate(self.slots()):
            if round(sl[1] * 1023) == 0:
                for k, x in enumerate([src / 1023, tgt / 1023, depth, via / 1023, inv]):
                    self.v[S0 + F * s + k] = x
                return s
        raise RuntimeError('no free slot')
    def set_depth(self, s, depth): self.v[S0 + F * s + 2] = depth
    def depth(self, s): return self.v[S0 + F * s + 2]
    def tune_cents(self, osc, add):
        semi_ix, fine_ix = (362, 363) if osc == 1 else (4, 46)
        cents = round((self.v[semi_ix] - .5) * 2 * 24) * 100 + xc(self.v[fine_ix]) * 100 + add
        semi = max(-24, min(24, round(cents / 100)))
        fine = max(-100, min(100, cents - semi * 100))
        self.v[semi_ix] = .5 + semi / 48
        self.v[fine_ix] = dv(fine / 100)
        return semi, fine
    def save(self):
        for q in self.p['params']: q['val'] = self.v[q['index']]
        PT.write_patch(self.p, PT.osc_paths())

PITCH, PITCH1 = 1, 27
LFO1, LFO2, ENV1, ENV2, WHEEL, TURING = 1, 2, 3, 4, 5, 9

def uni_fit(p, src, tgt, d, name):
    """Envelope / wheel on Pitch: two slots, a·x + b·x² (the second via the source itself), fitted at x = ½ and 1."""
    s = p.find(src, tgt)
    L1, Lh = L(d, 1), L(d, .5)
    a, b = 4 * Lh - L1, 2 * L1 - 4 * Lh
    p.set_depth(s, dv(a))
    p.add(src, tgt, dv(b), via=src)
    err = max(abs(1200 * 4 * (a * x + b * x * x) - 4800 * L(d, x)) for x in [k / 100 for k in range(101)])
    err0 = max(abs(1200 * 4 * L1 * x - 4800 * L(d, x)) for x in [k / 100 for k in range(101)])
    print(f'  {name}: a {a:+.5f} b {b:+.5f}  largest error {err0:.1f} -> {err:.2f} cents')

def bi_fit(p, src, tgt, d, name):
    """An LFO on Pitch (d: the old depth): its slot plus one via itself, the old curve's ends matched at full amount."""
    s = p.find(src, tgt)
    c1, c2 = (L(d, 1) - L(d, -1)) / 2, (L(d, 1) + L(d, -1)) / 2
    b = 2 * c2
    a = c1 - c2
    p.set_depth(s, dv(a))
    p.add(src, tgt, dv(b), via=src)
    print(f'  {name}: a {a:+.5f} b {b:+.5f} (ends {4800*L(d,1):+.0f} / {4800*L(d,-1):+.0f} cents, before ±{4800*c1:.0f})')

todo = sys.argv[1:] or ['all']
def want(n): return 'all' in todo or n in todo

if want('rust'):
    p = Patch('rust-engine.json'); print('Rust Engine'); uni_fit(p, ENV1, PITCH, .35, 'Env 1 -> Pitch 35 %'); p.save()
if want('robot'):
    p = Patch('robot-babble.json'); print('Robot Babble'); uni_fit(p, ENV1, PITCH, -.15, 'Env 1 -> Pitch -15 %'); p.save()
if want('tin'):
    p = Patch('tin-kit.json'); print('Tin Kit'); uni_fit(p, ENV1, PITCH, .15, 'Env 1 -> Pitch 15 %'); p.save()
if want('steel'):
    p = Patch('steel-guitar.json'); print('Steel Guitar'); uni_fit(p, WHEEL, PITCH, xc(.7958), 'Wheel -> Pitch 12.2 %'); p.save()
if want('sunken'):
    p = Patch('sunken-bells.json'); print('Sunken Bells'); uni_fit(p, WHEEL, PITCH, xc(.2042), 'Wheel -> Pitch -12.2 %'); p.save()
if want('whale'):
    p = Patch('whale-song.json'); print('Whale Song')
    uni_fit(p, ENV1, PITCH, -.1, 'Env 1 -> Pitch -10 %'); bi_fit(p, LFO2, PITCH, xc(.7742), 'LFO 2 -> Pitch 9.1 %'); p.save()
if want('broken'):
    p = Patch('broken-speaker.json'); print('Broken Speaker'); bi_fit(p, LFO1, PITCH, .25, 'LFO 1 -> Pitch 25 %'); p.save()
if want('perc'):
    p = Patch('style-perc.json'); print('Perc')
    bi_fit(p, LFO1, PITCH, xc(.88), 'LFO 1 -> Pitch 33.4 %'); uni_fit(p, ENV1, PITCH, xc(.95), 'Env 1 -> Pitch 65.6 %'); p.save()
if want('tick'):
    p = Patch('tick-tock.json'); print('Tick Tock')
    # a line of two values (Chance 0): depth and a Tune offset on both oscillators play both exactly
    steps = [(p.v[265 + i] - .5) * 2 for i in range(3)]
    t1, t2 = steps[0], steps[1]
    c1, c2 = 1200 * math.log2(1 - .6 * t1), 1200 * math.log2(1 - .6 * t2)
    e = (c1 - c2) / (4800 * (t1 - t2))
    off = c1 - 4800 * e * t1
    s = p.find(TURING, PITCH)
    p.set_depth(s, dv(e))
    print(f'  steps {t1:+.3f} {t2:+.3f}: {c1:+.1f} / {c2:+.1f} cents; Turing -> Pitch {e:+.5f}, Tune {off:+.1f} cents',
          p.tune_cents(1, off), p.tune_cents(2, off))
    p.save()
if want('tape'):
    p = Patch('tape-memory.json'); print('Tape Memory')
    s = p.find(LFO1, 896)
    # the wheel deepened LFO 1 (0.5 + 0.5 wheel) and with it the delay's wobble: the same depth again, via the wheel
    p.add(LFO1, 896, p.depth(s), via=WHEEL); print(f'  LFO 1 -> Delay Time via Wheel {xc(p.depth(s)):+.4f}'); p.save()
if want('insect'):
    p = Patch('insectoids.json'); print('Insectoids')
    s = p.find(LFO1, 896)
    k = (1 - p.v[66]) / p.v[66]
    p.add(LFO1, 896, dv(xc(p.depth(s)) * k), via=WHEEL)
    print(f'  LFO 1 -> Delay Time via Wheel {xc(p.depth(s))*k:+.5f} (Depth .921 -> 1 with the wheel)'); p.save()
