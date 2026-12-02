#!/usr/bin/env python3
"""Convert SynthPi MK2 user patches to the current (master) patch format.

    python3 raspi/tools/convert_mk2_patches.py mk2-user-patches.json > converted.json
    python3 raspi/tools/convert_mk2_patches.py mk2-user-patches.json --merge ~/synthpi/user-patches.json

MK2 patches ("p": [[index, value], ...], 84-slot layout) are mapped onto the
master parameter layout (180 slots, "params": [{index, val}], version 3), which
runs MK2's engine as the BLEP ("VA") oscillator mode. Parameter NAMES mostly
survived the port but INDEX numbers did not, and several value curves changed —
so every parameter goes through an explicit transform below. Nothing is copied
by raw index.

Derivation (per-parameter evidence in both branches) was done 2026-11-28 by
reading MK2 (`git show MK2:...`) against master. Not reproducible in master and
therefore dropped: LFO delay, velocity→attack time, ACID filter
type (mapped to LP12 with recomputed cutoff), continuous velocity→volume
(becomes on/off), envelope loops with sustain > 0.

Output loudness: MK2's absolute output level isn't meaningful in master
(different final gain, limiter, FX order), so patch levels are normalised so
that the median converted patch has master's typical OSC_GAIN (0.8) and
VOLUME (0.79), while relative loudness between converted patches is kept.
"""
import argparse
import json
import math
import statistics
import sys

PATCH_VERSION = 3
MASTER_TYPICAL_GAIN = 0.75 * 0.8 ** 4  # linear osc gain of a typical factory patch
# MK2 category -> Type tag (PatchTags.java); MISC gets no tag
TYPE_FOR_CATEGORY = {"POLY": "Synth", "PAD": "Pad", "LEAD": "Lead", "BASS": "Bass",
                     "KEYS": "Keys", "VOX": "Voice", "FX": "FX", "EFFECTS": "FX",
                     "PERC": "Perc", "PLUCKED": "Pluck"}

# ---- value-curve helpers (P.java representations) ---------------------------
def q(v):            # VALX: v^4
    return v ** 4

def xc(v):           # VALXC: signed quartic of the centred value
    c = 2 * v - 1
    return math.copysign(c ** 4, c)

def c_inv(x):        # value whose VALXC equals x (clamped to ±1)
    x = max(-1.0, min(1.0, x))
    return 0.5 + 0.5 * math.copysign(abs(x) ** 0.25, x)

def clamp01(v):
    return max(0.0, min(1.0, v))

def env_attack(v):   # MK2 30 s max / peak shape  ->  master 16 s
    return clamp01(0.984 * v)

def env_dr(v):       # decay / release: (30/16)^(1/4) = 1.1702
    return clamp01(1.1702 * v)

def delay_time(v, digital):
    # seconds in MK2, then master digital delay: T = 2 * (0.001 + 0.999 * VALX)
    t = 131071 * (1 - v) / 48000 if digital else 2048 / (1500 + 22500 * q(v))
    t = min(t, 2.0)
    return clamp01(max(0.0, (t / 2 - 0.001) / 0.999) ** 0.25)


def loudness_terms(m):
    """Return (r, kr): MK2 oscillator level and level incl. delay/chorus make-up."""
    a1, a2 = q(m.get(18, 0)), q(m.get(35, 0))
    r = math.hypot(a1, a2)
    w = q(m.get(71, 0))
    c = m.get(65, 0)
    c_new = chorus(c)
    kr = r * (2 + w) / 2 * (1 - 0.7 * c) / (1 - 0.5 * c_new)
    return r, kr


def chorus(c):
    return clamp01(0.7 * c / (1 - 0.35 * c))


def warnings(m):
    """Human-readable notes on what this patch loses or approximates."""
    g = m.get
    w = []
    if g(37, 0) > 0.02:
        w.append("LFO delay dropped")
    if g(48, 0) > 0.02:
        w.append("velocity->attack dropped")
    if round(g(9, 0) * 5) == 5:
        w.append("ACID filter -> LP12")
    if (g(70, 0) > 0 and g(16, 1) > 0) or (g(67, 0) > 0 and g(55, 1) > 0):
        w.append("env loop with sustain>0 behaves differently")
    if 0.02 < g(24, 0) < 0.98:
        w.append("partial velocity->volume -> %s" % ("on" if g(24, 0) >= 0.5 else "off"))
    if abs(g(45, 0.5) - 0.5) > 0.02:
        w.append("LFO->pitch2 approximated")
    if g(27, 0) > 0:
        w.append("ring mod")
    if abs(g(13, 0.5) - 0.5) > 0.02 or abs(g(72, 0.5) - 0.5) > 0.02:
        w.append("osc2 level mod is a crossfade now")
    if g(36, 0) > 0 and g(18, 0) == 0:
        w.append("sub dropped (needs osc1)")
    return w


def convert(m, k0):
    g = m.get
    o = {}

    # -- engine / routing defaults that make master behave like MK2
    o[72] = 0.0    # OSC_MODE = BLEP
    o[38] = 0.0    # FILTER2_ON
    o[51] = 0.0    # FILTER_PARALLEL = serial
    o[76] = 0.0    # SPREAD
    o[75] = 0.0    # REVERB_ONE_KNOB (MK2 had no reverb)
    o[84] = 1.0    # DELAY_TYPE = digital (independent L/R like both MK2 delays)
    o[114] = 0.0   # MOD_ENV1_VEL_SENS
    o[115] = 0.0   # MOD_ENV2_VEL_SENS
    o[25] = 0.0    # FILTER1_ENV_VELOCITY_SENS
    for i in (57, 59, 60, 79, 121, 112, 37, 47, 77):
        o[i] = 0.5  # unused modulation depths at neutral

    # -- oscillators
    o[1] = g(1, 0)
    o[2] = g(2, 0.5)
    o[3] = g(3, 1.0)
    keytrack = g(51, 1) > 0
    o[113] = 1.0 if keytrack else 0.0
    if keytrack:
        o[4] = g(4, 0.5)
        o[46] = g(46, 0.5)
    else:
        # fixed-frequency OSC2 (ring-mod tricks): master holds C4 and applies tuning
        f = (0.1189 + 12000 * q(g(4, 0.5))) * (1 + (2 * g(46, 0.5) - 1) * 0.05946)
        cents = max(-2500, min(2500, 1200 * math.log2(f / 261.63)))
        semis = max(-24, min(24, round(cents / 100)))
        o[4] = 0.5 + semis / 48
        o[46] = c_inv((cents - 100 * semis) / 100)
    o[26] = g(26, 0)
    o[27] = 0.25 if g(27, 0) > 0 else 0.0
    o[31] = g(31, 0)
    o[32] = g(32, 0)
    o[102] = g(33, 0.5)
    o[103] = g(34, 0.5)
    o[105] = g(38, 0)
    o[106] = g(39, 0)

    # -- osc mix / gain / volume / noise / sub
    a1, a2 = q(g(18, 0)), q(g(35, 0))
    r, kr = loudness_terms(m)
    k = k0 * kr / r if r > 0 else k0
    if r > 0:
        cv = (a2 * a2 - a1 * a1) / (r * r)
        o[18] = 0.5 + 0.5 * math.copysign(1 - (1 - abs(cv)) ** 0.25, cv)
        gain = min(k0 * kr, 0.75)
        o[73] = (gain / 0.75) ** 0.25
        k_eff = gain / r
    else:
        o[18], o[73], k_eff = 0.5, 0.0, k
    o[23] = clamp01(0.79 * (k / k_eff) ** 0.25)
    o[5] = clamp01(g(5, 0) * k_eff ** 0.25)
    o[104] = clamp01(q(g(36, 0)) / a1) if a1 > 0 else 0.0

    # -- filter 1
    ftype = g(9, 0)
    acid = round(ftype * 5) == 5
    if acid:
        f0 = -7639 * math.log(1 - min(q(g(6, 1)), 0.99))
        o[9] = 0.2  # LP12, closest 2-pole response
    else:
        f0 = 40 + 11960 * q(g(6, 1))
        o[9] = ftype
    o[6] = clamp01(f0 / 12000) ** 0.25
    o[7] = g(7, 0)
    env_scale = 0.64 if acid else 1.0
    o[8] = c_inv(env_scale * xc(g(10, 0.5)))           # amp env -> cutoff
    o[96] = c_inv(env_scale * xc(g(8, 0.5)))           # env2 -> cutoff
    o[20] = g(20, 0.5)
    o[28] = g(28, 0)
    o[50] = g(50, 0)
    # Filter drive: same saturation curve, but MK2's pre-gain is 1 + 2*VALX and
    # master's 1 + 4*VALX -> VALX_new = VALX_old / 2 (copying 1:1 sounded
    # distorted on the Pi; matched by ear on "Decent Piano").
    o[82] = g(82, 0) * 0.5 ** 0.25
    o[111] = g(42, 0.5)
    o[154] = c_inv(16 * xc(g(25, 0.5)) * f0 / 12000)  # velocity -> cutoff

    # -- amp envelope, copied to filter 1 env and mod env 1 (MK2 used one env)
    a, d, s, rel = env_attack(g(14, 0)), env_dr(g(15, 0)), g(16, 1), env_dr(g(17, 0))
    loop = g(70, 0)
    for base, loop_idx in ((14, 70), (10, 68), (53, 67)):
        o[base], o[base + 1], o[base + 2], o[base + 3] = a, d, s, rel
        o[loop_idx] = loop
    o[24] = 1.0 if g(24, 0) >= 0.5 else 0.0
    o[58] = g(12, 0.5)      # amp env -> pitch 2
    o[100] = g(68, 0.5)     # amp env -> PW1
    o[101] = g(69, 0.5)     # amp env -> PW2

    # -- mod envelope 2
    o[87], o[88], o[89], o[90] = env_attack(g(53, 0)), env_dr(g(54, 0)), g(55, 1), env_dr(g(56, 0))
    o[91] = g(67, 0)
    o[92] = g(57, 0.5)
    o[93] = c_inv(xc(g(57, 0.5)) + xc(g(58, 0.5)))
    o[94] = g(59, 0.5)
    o[95] = g(52, 0.5)
    o[97] = c_inv(0.2 * xc(g(11, 0.5)))
    o[98] = g(13, 0.5)
    o[99] = c_inv(k_eff * xc(g(60, 0.5)))

    # -- LFO
    o[61] = g(61, 0)
    o[62] = g(62, 0)
    rate_hz = 0.03 + 99.97 * q(g(22, 0.5))
    if int(o[61] * 5) == 5:
        rate_hz *= 2
    o[22] = clamp01(math.log(rate_hz / 0.03) / 9.7212)
    o[66] = g(66, 0)
    o[30] = g(30, 0.5)
    o[45] = c_inv(-2 * xc(g(45, 0.5)))
    o[107] = g(47, 0.5)
    o[108] = g(77, 0.5)
    o[116] = g(72, 0.5)
    o[78] = c_inv(g(78, 0))
    o[86] = c_inv(2 * xc(g(76, 0.5)))
    o[177] = 1.0                                         # wheel adds to LFO amount
    o[176] = c_inv(g(83, 0))                             # pressure -> LFO amount

    # -- pressure
    o[109] = g(43, 0.5)
    o[110] = c_inv(xc(g(43, 0.5)) + xc(g(44, 0.5)))

    # -- FX
    # Overdrive: MK2 saturated each voice with gain 1 + 5*VALX; master saturates
    # the summed mix with gain 1 + 5*VAL. Match the gain (VAL_new = VALX_old);
    # per-voice vs. mix (intermodulation in chords) can't be matched, which the
    # lower gain keeps small.
    o[29] = g(29, 0) ** 4
    o[65] = chorus(g(65, 0))
    w = q(g(71, 0))
    o[71] = w / (2 + w)
    digital = g(21, 0) > 0.5
    o[80] = delay_time(g(80, 0.5), digital)
    o[85] = delay_time(g(40, g(80, 0.5)), digital)
    o[81] = g(81, 0)
    o[180] = g(41, 0)    # BASS_BOOSTER_LEVEL (ported to master, same 80 Hz band-pass)
    # The booster's band-pass peaks at ~4x, so full boost roughly doubles a
    # chord's peaks (measured on the Pi: 1.25 -> 2.6). The loudness terms above
    # ignore it, and such patches clipped at chord onsets. Lower the master
    # volume (linear) by 1/(1 + 0.6*boost): -4 dB at full boost.
    if o[180] > 0:
        o[23] = clamp01(o[23] * (1 / (1 + 0.6 * o[180])) ** 0.25)

    return o


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("mk2_file")
    ap.add_argument("--merge", metavar="USER_PATCHES",
                    help="append converted patches to this master user-patches.json (written in place)")
    args = ap.parse_args()

    mk2 = json.load(open(args.mk2_file))
    params = [{int(i): float(v) for i, v in p["p"]} for p in mk2]
    levels = [loudness_terms(m)[1] for m in params if loudness_terms(m)[0] > 0]
    k0 = MASTER_TYPICAL_GAIN / statistics.median(levels) if levels else 1.0

    out = []
    for patch, m in zip(mk2, params):
        conv = convert(m, k0)
        notes = warnings(m)
        if notes:
            print(f"{patch['name']}: " + "; ".join(notes), file=sys.stderr)
        out.append({
            "date": patch.get("date", 0),
            "name": patch["name"],
            "tags": [TYPE_FOR_CATEGORY[c]] if (c := patch.get("category")) in TYPE_FOR_CATEGORY else [],
            "version": PATCH_VERSION,
            "params": [{"index": i, "val": round(conv[i], 6)} for i in sorted(conv)],
        })

    if args.merge:
        existing = json.load(open(args.merge))
        names = {p["name"] for p in existing}
        added = [p for p in out if p["name"] not in names]
        json.dump(existing + added, open(args.merge, "w"), indent=2)
        print(f"added {len(added)} patches, skipped {len(out) - len(added)} with existing names", file=sys.stderr)
    else:
        json.dump(out, sys.stdout, indent=2)
        print(f"converted {len(out)} patches", file=sys.stderr)


if __name__ == "__main__":
    main()
