#!/usr/bin/env python3
"""AI-designed patch drafts: recipes in musical units -> a patch list.

The recipes live in patches/ai/recipes.py, written in units (Hz, ms,
semitones, modulation depths) through the helpers below, so they read like
a patch sheet and can be edited by hand. This tool turns them into
patches/ai/ai-patches.json (full v4 patches, defaults filled in by the
synth's own PatchMigrate), renders them and sets each patch's master
volume so the phrase lands on the level target. The audition pool
(tools/patches.py audition) picks the file up as the "AI draft" source.

  tools/ai_patches.py            build, render, level, write
  tools/ai_patches.py --name X   only these (repeatable), for quick iteration
  tools/ai_patches.py --no-level keep the recipe volumes
  tools/ai_patches.py --set NAME another set: patches/ai/NAME.py ->
                                 NAME-patches.json (recipes.py's helpers too),
                                 e.g. wild (the pilot), batch1, ...

Add new patches at the end of a set: audition ids carry the position
(batch1-09-jazz-organ), and the triage verdicts hang on the ids.

A recipe can start from an audition candidate: pool("mk2-05-dented-bell")
gives that candidate's parameters as a path dict (from the pool, built if
target/audition/pool.json is missing).
"""
import argparse
import importlib.util
import json
import math
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import patches as T  # noqa: E402

AI_DIR = T.REPO / "patches" / "ai"
RECIPES = AI_DIR / "recipes.py"


def set_files(name):
    """recipe file and output of a set; "drafts" is recipes.py -> ai-patches.json"""
    if name == "drafts":
        return RECIPES, AI_DIR / "ai-patches.json"
    return AI_DIR / f"{name}.py", AI_DIR / f"{name}-patches.json"
TARGET_DB = -22.0     # phrase RMS (PatchReport), about the middle of the existing patches
LEVEL_TOL_DB = 0.5
PEAK_MAX = 0.95


# ---- units -> raw 0..1 (formulas from P / FancyParam / the engine) --------

def clamp(v, lo=0.0, hi=1.0):
    return max(lo, min(hi, v))


def hz(f):
    """filter cutoff: max(20, 21600 v^4)"""
    return clamp((max(20.0, f) / 21600.0) ** 0.25)


def ms(t):
    """envelope A/D/R: max(2, 16000 v^4) ms (decay/release run to -80 dB: they
    sound about a quarter to half as long)"""
    return clamp((max(2.0, t) / 16000.0) ** 0.25)


def sec(t):
    return ms(t * 1000.0)


def lfo_hz(f):
    """LFO rate: 0.03 (500/0.03)^v Hz"""
    return clamp(math.log(f / 0.03) / math.log(500 / 0.03))


def delay_ms(t):
    """delay time: 2000 (0.001 + 0.999 v^4) ms"""
    return clamp(((t / 2000.0 - 0.001) / 0.999) ** 0.25)


def semis(n):
    """OSC 2 tuning, -24..+24 semitones"""
    return clamp(0.5 + n / 48.0)


def xc(d):
    """a signed depth -1..1 on a VALXC (quartic) control"""
    d = clamp(d, -1.0, 1.0)
    return 0.5 + math.copysign(abs(d) ** 0.25, d) / 2


def c(d):
    """a signed depth -1..1 on a VALC (linear) control"""
    return 0.5 + clamp(d, -1.0, 1.0) / 2


def cents(n):
    """OSC 2 fine tune, VALXC x 100 cents"""
    return xc(n / 100.0)


def x(v):
    """a VALX (v^4) control from its effective value"""
    return clamp(v) ** 0.25


def on(b=True):
    return 1.0 if b else 0.0


MODES = {"blep": 0.0, "wt": 1 / 3, "add": 2 / 3, "exc": 1.0}
BLEP_WAVES = {"sine": 0.125, "tri": 0.375, "saw": 0.625, "pulse": 0.875}
WAVESETS = ["gapsaw", "hollow", "metal", "octave", "fm", "vowels", "keys"]
FILTERS = ["lp24", "lp12", "bp", "hp", "notch", "allpass"]
LFO_SHAPES = ["sine", "tri", "rampup", "rampdown", "square", "sh"]  # LFO.WAVE_NAMES; square is 0..1
ROUTINGS = ["serial", "parallel", "perosc"]


def mode(m):
    return MODES[m]


def wave(w):
    return BLEP_WAVES[w]


def waveset(s):
    return (WAVESETS.index(s) + 0.5) / len(WAVESETS)


def level_db(db):
    """a v^4 level (sustain, volume, gain) from dB"""
    return clamp(10 ** (db / 20)) ** 0.25


def vib(semitones):
    """pitch depth for +/- semitones (VALXC ~ 2^(s/12) - 1); negative flips"""
    d = 2 ** (abs(semitones) / 12) - 1
    return xc(math.copysign(d, semitones))


def fenv(hz_):
    """filter env / key / vel / wheel / pressure -> cutoff: + Hz (linear, 21600 full)"""
    return xc(hz_ / 21600.0)


def ring(ratio):
    """/osc/2/am: OSC2 at ratio x note (x0..x4) and multiplied with OSC1"""
    return clamp(ratio / 4.0)


def ftype(t):
    return FILTERS.index(t) / (len(FILTERS) - 1)


def lfo_shape(s):
    """(int)(v*5) truncates; S&H only at exactly 1"""
    return [0.1, 0.3, 0.5, 0.7, 0.9, 1.0][LFO_SHAPES.index(s)]


def routing(r):
    return ROUTINGS.index(r) / (len(ROUTINGS) - 1)


def exc_decay(s):
    """exciter string decay: 0.05 * 600^v seconds (1 = infinite)"""
    return clamp(math.log(s / 0.05) / math.log(600))


_POOL = {}


def pool(cid):
    """an audition candidate's parameters as {path: value}, to start a recipe from"""
    if not _POOL:
        f = T.POOL_FILE
        cands = json.loads(f.read_text()) if f.exists() else T.build_pool()
        paths = T.osc_paths()
        for p in cands:
            _POOL[p["id"]] = {paths[q["index"]]: q["val"] for q in p["params"] if q["index"] in paths}
    if cid not in _POOL:
        sys.exit(f"pool: no candidate {cid}")
    return dict(_POOL[cid])


def exc_position(fraction):
    """pluck point as a share of the string: 0..0.5 (0 = off)"""
    return clamp(fraction * 2)


HELPERS = {k: v for k, v in globals().items() if callable(v) and not k.startswith("_")
           and k not in ("main", "load_recipes", "build", "level")}


# ---- build ------------------------------------------------------------------

def _load(path, names):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    mod = importlib.util.module_from_spec(spec)
    for k, v in names.items():
        setattr(mod, k, v)
    spec.loader.exec_module(mod)
    return mod


def load_recipes(path=RECIPES):
    """a recipe file; other sets than recipes.py also get its helpers (base, blep, P, ...)"""
    names = dict(HELPERS)
    if path != RECIPES:
        names.update({k: v for k, v in vars(_load(RECIPES, HELPERS)).items()
                      if not k.startswith("_") and k != "PATCHES"})
    return _load(path, names).PATCHES


def build(recipes):
    """recipes -> full v4 patches (PatchMigrate fills every default)"""
    paths = T.osc_paths()
    index = {p: i for i, p in paths.items()}
    raw = []
    for r in recipes:
        params = []
        for path, val in r["params"].items():
            if path not in index:
                sys.exit(f'{r["name"]}: unknown path {path}')
            if not 0.0 <= val <= 1.0:
                sys.exit(f'{r["name"]}: {path} = {val} outside 0..1')
            params.append({"index": index[path], "val": float(val)})
        raw.append({"name": r["name"], "tags": r["tags"], "hint": r.get("hint", ""),
                    "showcases": r.get("showcases", ""), "version": T.current_version(),
                    "date": 0, "params": params})
    return T.migrate_list(raw)


def render(patch_list):
    with tempfile.TemporaryDirectory() as d:
        f = Path(d, "in.json")
        f.write_text(json.dumps(patch_list))
        return T.run_report(f)


def volume_index():
    return {p: i for i, p in T.osc_paths().items()}["/amp/volume"]


def level(patch_list, rounds=4):
    """Moves /amp/volume until the phrase RMS sits on TARGET_DB (and the peak
    stays below PEAK_MAX). The volume is applied after the voices, so dB per
    step is predictable; still, re-render to confirm."""
    vi = volume_index()
    gi = {p: i for i, p in T.osc_paths().items()}["/osc/gain"]
    for rnd in range(rounds):
        rows = render(patch_list)
        off = []
        for p, r in zip(patch_list, rows):
            want = TARGET_DB - r["rmsDb"]
            if r["peak"] * 10 ** (want / 20) > PEAK_MAX:
                want = 20 * math.log10(PEAK_MAX / max(r["peak"], 1e-6))
            if abs(want) > LEVEL_TOL_DB:
                off.append((p["name"], round(r["rmsDb"], 1)))
                v = next(q for q in p["params"] if q["index"] == vi)
                new = v["val"] * 10 ** (want / 20 / VOLUME_DB_EXPONENT)
                if new > 1.0:  # out of master volume: the rest from the oscillator gain (also v^4)
                    rest_db = 20 * VOLUME_DB_EXPONENT * math.log10(new)
                    g = next(q for q in p["params"] if q["index"] == gi)
                    g["val"] = round(clamp(g["val"] * 10 ** (rest_db / 20 / VOLUME_DB_EXPONENT)), 6)
                v["val"] = round(clamp(new), 6)
        print(f"level round {rnd + 1}: {len(off)} off target" + (f": {off}" if off and len(off) < 12 else ""))
        if not off:
            return rows
    return render(patch_list)


# volume law: gain ~ VAL^VOLUME_DB_EXPONENT
VOLUME_DB_EXPONENT = 4.0  # AnalogSynth: gain = VALX[VOLUME] * FINAL_GAIN, after the FX chain


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--name", action="append")
    ap.add_argument("--no-level", action="store_true")
    ap.add_argument("--set", default="drafts")
    a = ap.parse_args()
    src, OUT = set_files(a.set)
    if not src.exists():
        sys.exit(f"no recipe file {src.relative_to(T.REPO)}")
    recipes = load_recipes(src)
    names = [r["name"] for r in recipes]
    dup = {n for n in names if names.count(n) > 1}
    if dup:
        sys.exit(f"duplicate names: {dup}")
    long = [n for n in names if len(n) > T.NAME_MAX]
    if long:
        sys.exit(f"names over {T.NAME_MAX} characters: {long}")
    if a.name:
        recipes = [r for r in recipes if r["name"] in a.name]
    patch_list = build(recipes)
    rows = render(patch_list) if a.no_level else level(patch_list)
    T.print_report(rows, False)
    if a.name and OUT.exists():  # merge into the existing file
        old = {p["name"]: p for p in json.loads(OUT.read_text())}
        old.update({p["name"]: p for p in patch_list})
        patch_list = [old[n] for n in names if n in old]
    for p in patch_list:
        p.pop("_from_version", None)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(patch_list, indent=1, ensure_ascii=False) + "\n")
    print(f"{len(patch_list)} patches -> {OUT.relative_to(T.REPO)}")


if __name__ == "__main__":
    main()
