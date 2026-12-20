#!/usr/bin/env python3
"""Format-22 test patches with modulation-grid cells on every column for
every engine (patches/fixtures/matrix-v22.json): the before / after renders
of the slot migration (patch format 23, patches/MODMATRIX.md) play each
mapping once. Not bank patches. Each patch has at most 10 cells, so the
migration keeps them all (12 slots)."""
import json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# grid cells by column, sources LFO 1, LFO 2, Env 1, Env 2, Wheel, Pressure, Velocity, Key, Turing
COLS = [
    [30, 205, 57, 92, 160, 109, None, 138, 248],   # 0 Pitch All
    [45, 206, 58, 93, 161, 110, None, 139, 249],   # 1 Pitch 2
    [107, 207, 100, 94, 162, 129, 150, 140, 250],  # 2 PW 1
    [108, 208, 101, 95, 163, 130, 151, 141, 251],  # 3 PW 2
    [47, 209, 59, 125, 164, 131, 152, 142, 252],   # 4 Wave 1
    [77, 210, 120, 126, 165, 132, 153, 143, 253],  # 5 Wave 2
    [20, 211, 121, 96, 166, 111, 154, 144, 254],   # 6 Cutoff 1
    [37, 212, 122, 127, 167, 133, 155, 145, 255],  # 7 Cutoff 2
    [118, 213, 60, 99, 171, 136, 158, 148, 256],   # 8 Noise
    [117, 214, 79, 128, 170, 135, 157, 147, 257],  # 9 Ring
    [86, 215, None, None, 173, 137, None, None, 258],  # 10 Delay Time
    [None, 216, 174, 175, 177, 176, 179, 178, 259],    # 11 LFO 1 Depth
    [119, 217, 124, 97, 172, 112, None, 149, 260],     # 12 LFO 1 Rate
    [116, 218, 123, 98, 169, 134, 156, 146, 261],      # 13 OSC 1·2
    [78, 219, None, None, 168, None, None, None, 262], # 14 Level
    [221, None, 222, 223, 224, 225, 226, 227, 263],    # 15 LFO 2 Depth
    [228, 220, 229, 230, 231, 232, None, 233, 264],    # 16 LFO 2 Rate
    list(range(288, 297)), list(range(297, 306)), list(range(306, 315)), list(range(315, 324)),
]
ENGINES = ["VA", "Table", "Additive", "Exciter", "FM", "Granular", "West"]  # P.OscillatorMode order
DEPTHS = [0.8, 0.25, 0.7, 0.35, 0.9, 0.15, 0.65, 0.3, 0.75]  # per source row: both signs, mixed sizes

def main():
    bank = json.load(open(os.path.join(ROOT, "src/main/resources/factory-patches.json")))
    inits = {p["slot"]: p for p in bank if p.get("bank", 1) == 1 and 112 <= p.get("slot", -1) <= 118}
    p_java = open(os.path.join(ROOT, "src/main/java/de/privatepublic/pi/synth/P.java")).read()
    import re
    def idx(name):
        return int(re.search(r"\b" + name + r"\s*=\s*(\d+);", p_java).group(1))
    m1, m2 = idx("OSC_MODE"), idx("OSC2_MODE")
    wet, l1base, l2base = idx("DELAY_WET"), idx("MOD_AMOUNT_BASE"), idx("LFO2_AMOUNT_BASE")
    turing_chance = idx("TURING_CHANCE")
    mix = idx("OSC_1_2_MIX")
    picks = [idx("ADD1_WAVE_DEST"), idx("ADD1_PW_DEST"), idx("ADD2_WAVE_DEST"), idx("ADD2_PW_DEST")]
    allcells = [c for col in COLS for c in col if c is not None]
    out = []

    def patch(name, e1, e2, cells, extra=None):
        base = inits[112 + e1]
        vals = {q["index"]: q["val"] for q in base["params"]}
        for c in allcells:
            vals[c] = 0.5
        vals[m1] = e1 / 6
        vals[m2] = e2 / 6
        vals[l1base] = 0.6
        vals[l2base] = 0.5
        vals[turing_chance] = 0.5  # a moving line
        vals[mix] = 0.5  # both oscillators heard (the Inits have OSC 2 at 0)
        for c, v in cells:
            vals[c] = v
        for k, v in (extra or {}).items():
            vals[k] = v
        out.append({"name": name, "version": 22, "tags": ["Template"], "samples": ["", ""],
                    "params": [{"index": k, "val": v} for k, v in sorted(vals.items())]})

    def column(ci):
        return [(c, DEPTHS[r]) for r, c in enumerate(COLS[ci]) if c is not None]

    # the Shape columns, per engine on both oscillators
    for e, en in enumerate(ENGINES):
        for ci in (2, 3, 4, 5):
            extra = {}
            if en == "Additive":
                extra = {picks[0]: 2 / 5, picks[1]: 5 / 5, picks[2]: 3 / 5, picks[3]: 4 / 5}
            patch(f"Fix {en} col {ci}", e, e, column(ci), extra)
    # Additive: both columns on one control
    patch("Fix Additive same pick", 2, 2, column(2)[:5] + column(4)[:5],
          {picks[0]: 1 / 5, picks[1]: 1 / 5, picks[2]: 0, picks[3]: 0})
    # the other columns, with a VA pair (OSC 2's short Pitch All) and an FM pair
    for e in (0, 4):
        for ci in [0, 1] + list(range(6, 21)):
            cells = column(ci)
            extra = {}
            if ci == 10:
                extra = {wet: 0.5}
            if ci in (11, 12):
                cells = cells + [(20, 0.75)]   # LFO 1 -> Cutoff 1, so its depth and rate are heard
            if ci in (15, 16):
                cells = cells + [(211, 0.75)]  # LFO 2 -> Cutoff 1
            patch(f"Fix {ENGINES[e]} col {ci}", e, e, cells, extra)
    # mixed engines on the pitch and ring columns
    for e1, e2 in ((1, 0), (0, 1), (3, 6), (6, 3), (5, 2)):
        for ci in (0, 1, 9):
            patch(f"Fix {ENGINES[e1]}+{ENGINES[e2]} col {ci}", e1, e2, column(ci))
    # a few patches with no pitch cells at all, many columns at once
    patch("Fix VA mix", 0, 0, [(20, 0.8), (78, 0.3), (107, 0.7), (166, 0.85), (174, 0.6), (306, 0.7), (315, 0.3), (118, 0.65)])
    patch("Fix FM mix", 4, 4, [(47, 0.8), (108, 0.3), (164, 0.75), (211, 0.2), (216, 0.7), (261, 0.8), (288, 0.7)])
    json.dump(out, open(os.path.join(ROOT, "patches/fixtures/matrix-v22.json"), "w"), indent=0)
    print(len(out), "fixture patches")

main()
