#!/usr/bin/env python3
"""Factory bank tooling (patches/PLAN.md section 4).

The bank lives in patches/factory/, one JSON file per patch. The synth's
factory-patches.json is generated from it. The voicing loop:

  1. Tweak a sound in the synth UI, save it as a user patch.
  2. tools/patches.py pull mac "Acid Line" --slot 4     (or: pull pi ...)
     Re-pulling the same name later updates the sound and keeps the bank
     metadata (slot, hint, showcases, origin, status).
  3. tools/patches.py stage pi        audition the draft bank on the Pi
  4. tools/patches.py check --render  the gate (static + rendered checks)
  5. tools/patches.py build --release write src/main/resources/factory-patches.json

Commands:
  pull SOURCE NAME [--slot N] [--as NAME]  copy a patch into the bank; SOURCE is
                                           mac, pi, pool (NAME may be a candidate id)
                                           or a patch list file
  list                                     the bank, by slot
  build [--release] [--out FILE]           assemble the bank (default: target/factory-draft.json)
  check [--render] [--pi] [--target DB]    static checks, plus rendered ones with --render
  report [--file LIST] [--pi] [--wav]      render a patch list (default: the bank) and
                                           print levels, tails, load, controllers
  audition [--render] [--serve]            candidate pool from patches/archive (old
                                           wavetable patches ported), rendered, and
                                           the triage sheet; decisions go to
                                           patches/triage.json
  stage mac|pi / unstage mac|pi            draft bank as factory override on that machine
                                           (~/synthpi/factory-patches.json, no restart needed)

Rendered checks use PatchReport from target/SynthPi-*-boxed.jar (mvn package)
or, with --pi, the deployed jar on the Pi (raspi/deploy.sh first). Load
figures only mean something on the Pi.
"""
import argparse
import json
import math
import os
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
BANK = REPO / "patches" / "factory"
SRC = REPO / "src" / "main" / "java" / "de" / "privatepublic" / "pi" / "synth"
RELEASE_FILE = REPO / "src" / "main" / "resources" / "factory-patches.json"
DRAFT_FILE = REPO / "target" / "factory-draft.json"
REPORT_FILE = REPO / "target" / "patch-report.json"
AUDITION_DIR = REPO / "target" / "audition"
WAV_DIR = REPO / "target" / "wav"
PI = os.environ.get("SYNTHPI_HOST", "pi@synthpi.local")
PI_JAR = "/opt/synthpi/SynthPi.jar"
REPORT_CLASS = "de.privatepublic.pi.synth.tools.PatchReport"
MIGRATE_CLASS = "de.privatepublic.pi.synth.tools.PatchMigrate"
MAC_USER = Path.home() / "synthpi" / "user-patches.json"
OVERRIDE = "synthpi/factory-patches.json"  # relative to the home directory

SLOTS = 64            # program change 0-63
NAME_MAX = 16
ENGINE_MIN = 8
LEVEL_WINDOW_DB = 2.0
PEAK_LIMITED = 0.8  # below the level window with a peak within 2 dB of full scale: a note, not a warning
TAIL_MAX_S = 8.0
LOAD_MAX_PCT = 65.0   # offline render, 6 voices, on the Pi
META_KEYS = ["slot", "name", "tags", "status", "hint", "showcases", "origin", "version", "date"]
STATUSES = ["sketch", "voiced", "approved"]


# ---- facts read from the Java sources (one source of truth) ---------------

def _java_array(src, name):
    m = re.search(r"\b%s\s*=\s*\{([^}]*)\}" % name, src)
    return re.findall(r'"([^"]+)"', m.group(1)) if m else []


def vocabulary():
    src = (SRC / "PatchTags.java").read_text()
    v = {k: _java_array(src, k.upper()) for k in ("type", "character", "behaviour")}
    v["maxtypes"] = int(re.search(r"MAX_TYPES\s*=\s*(\d+)", src).group(1))
    return v


def current_version():
    src = (SRC / "PresetHandler.java").read_text()
    return int(re.search(r"CURRENT_PATCH_VERSION\s*=\s*(\d+);", src).group(1))


def osc_paths():
    src = (SRC / "P.java").read_text()
    consts = {n: int(i) for n, i in re.findall(r"public static final int (\w+)\s*=\s*(\d+);", src)}
    return {consts[n]: p for n, p in re.findall(r'OSC_PATH\[(\w+)\]\s*=\s*"([^"]+)"', src) if n in consts}


# ---- bank files -----------------------------------------------------------

def slug(name):
    return re.sub(r"(^-|-$)", "", re.sub(r"[^a-z0-9]+", "-", name.lower())) or "patch"


def load_bank():
    bank = []
    for f in sorted(BANK.glob("*.json")):
        try:
            p = json.loads(f.read_text())
        except json.JSONDecodeError as e:
            sys.exit(f"{f.relative_to(REPO)}: {e}")
        p["_file"] = f
        bank.append(p)
    return sorted(bank, key=lambda p: (p.get("slot", 999), p.get("name", "")))


def write_patch(p, paths):
    """One patch file: metadata first, one parameter per line (readable diffs)."""
    lines = ["{"]
    for k in META_KEYS:
        if k in p:
            lines.append(f"  {json.dumps(k)}: {json.dumps(p[k], ensure_ascii=False)},")
    lines.append('  "params": [')
    params = sorted(p["params"], key=lambda q: q["index"])
    for i, q in enumerate(params):
        entry = {"index": q["index"], "val": round(float(q["val"]), 6)}
        if q["index"] in paths:
            entry["path"] = paths[q["index"]]
        lines.append("    " + json.dumps(entry) + ("," if i < len(params) - 1 else ""))
    lines += ["  ]", "}"]
    f = p.get("_file") or BANK / f"{slug(p['name'])}.json"
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text("\n".join(lines) + "\n")
    return f


def built_patch(p):
    """A bank patch as the synth stores it (tool metadata dropped)."""
    out = {"name": p["name"], "slot": p["slot"], "tags": p.get("tags", []),
           "version": p.get("version", 1), "date": p.get("date", 0)}
    if p.get("hint"):
        out["hint"] = p["hint"]
    out["params"] = [{"index": q["index"], "val": q["val"]} for q in p["params"]]
    return out


# ---- sources --------------------------------------------------------------

def read_source(source):
    if source == "mac":
        return json.loads(MAC_USER.read_text()), f"mac user"
    if source == "pi":
        with tempfile.TemporaryDirectory() as d:
            subprocess.run(["scp", "-q", f"{PI}:synthpi/user-patches.json", f"{d}/u.json"], check=True)
            return json.loads(Path(d, "u.json").read_text()), "pi user"
    if source == "pool":
        if not POOL_FILE.exists():
            sys.exit("No candidate pool yet: tools/patches.py audition --render")
        return json.loads(POOL_FILE.read_text()), "pool"
    path = Path(source)
    return json.loads(path.read_text()), path.name


def normalise_tags(tags, vocab):
    """Known tags only, Type tags first (at most maxtypes), like PatchTags."""
    canon = {t.lower(): t for k in ("type", "character", "behaviour") for t in vocab[k]}
    types, other = [], []
    for t in tags:
        c = canon.get(str(t).strip().lower())
        if c is None:
            continue
        if c in vocab["type"]:
            if c not in types and len(types) < vocab["maxtypes"]:
                types.append(c)
        elif c not in other:
            other.append(c)
    return types + other


CATEGORY_TYPE = {"POLY": "Synth", "PAD": "Pad", "LEAD": "Lead", "BASS": "Bass", "KEYS": "Keys",
                 "VOX": "Voice", "EFFECTS": "FX", "FX": "FX", "PERC": "Perc", "PLUCKED": "Pluck"}


def source_tags(p, vocab):
    if "tags" in p:
        return normalise_tags(p["tags"], vocab)
    t = CATEGORY_TYPE.get(p.get("category"))
    return [t] if t else []


# ---- commands -------------------------------------------------------------

def cmd_pull(a):
    vocab, paths = vocabulary(), osc_paths()
    patches, origin = read_source(a.source)
    want = a.name.strip().lower()
    hits = [p for p in patches if p.get("id") == a.name] or \
        [p for p in patches if p.get("name", "").strip().lower() == want]
    if len(hits) > 1 and a.source == "pool":
        sys.exit(f'"{a.name}" is ambiguous in the pool; use its id: ' + ", ".join(p["id"] for p in hits))
    if not hits:
        close = [p["name"] for p in patches if want in p.get("name", "").lower()]
        sys.exit(f'No patch "{a.name}" in {origin}.' + (f" Similar: {', '.join(close)}" if close else ""))
    src = migrate(hits[-1])
    bank = load_bank()
    target_name = a.as_name or src["name"]
    existing = next((p for p in bank if p["name"].lower() == target_name.lower()), None)
    tags = source_tags(src, vocab)
    if existing:
        p = existing
        if a.slot is not None and a.slot != p["slot"]:
            clash = next((q for q in bank if q.get("slot") == a.slot and q is not p), None)
            if clash:
                sys.exit(f'Slot {a.slot} is taken by "{clash["name"]}".')
            p["slot"] = a.slot
        if tags:
            p["tags"] = tags
        what = "Updated"
    else:
        used = {q.get("slot") for q in bank}
        slot = a.slot
        if slot is None:
            slot = next((s for s in range(SLOTS) if s not in used), None)
            if slot is None:
                sys.exit("All 64 slots are taken; pass --slot.")
        elif slot in used:
            sys.exit(f'Slot {slot} is taken by "{next(q["name"] for q in bank if q.get("slot") == slot)}".')
        p = {"slot": slot, "name": target_name, "tags": tags, "status": "sketch", "hint": src.get("hint", ""),
             "showcases": src.get("showcases", ""), "origin": f'{src.get("source", origin)}: {src["name"]}'
             + (f' ({"; ".join(src["notes"])})' if src.get("notes") else "")}
        what = "Added"
    p["version"] = src["version"]
    p["date"] = src.get("date", int(time.time() * 1000))
    p["params"] = src["params"]
    f = write_patch(p, paths)
    print(f'{what} slot {p["slot"]:2d} "{p["name"]}" {p["tags"]} -> {f.relative_to(REPO)}')
    if src["_from_version"] != src["version"]:
        print(f'  migrated from format v{src["_from_version"]} to v{src["version"]}')


def migrate(patch):
    """The patch as the synth would save it: current format, every
    performance parameter (PatchMigrate, the synth's own migration)."""
    with tempfile.TemporaryDirectory() as d:
        Path(d, "in.json").write_text(json.dumps([patch]))
        subprocess.run(["java", "-Djava.awt.headless=true", f"-Duser.home={d}", "-cp", str(local_jar()),
                        MIGRATE_CLASS, f"{d}/in.json", f"{d}/out.json"], check=True, stdout=subprocess.DEVNULL)
        out = json.loads(Path(d, "out.json").read_text())[0]
    out["_from_version"] = patch.get("version", 1)
    return out


def cmd_list(a):
    bank = load_bank()
    report = {r["name"]: r for r in json.loads(REPORT_FILE.read_text())} if REPORT_FILE.exists() else {}
    for p in bank:
        r = report.get(p["name"], {})
        print(f'{p.get("slot", "?"):>3}  {p["name"]:<{NAME_MAX + 2}} {r.get("engine", ""):<10} '
              f'{p.get("status", ""):<9} {", ".join(p.get("tags", []))}')
    print(f"{len(bank)} patches, {SLOTS - len(bank)} slots free" + ("" if report else " (engines: run report)"))


def static_problems(bank, release):
    vocab, version = vocabulary(), current_version()
    known = set(vocab["type"] + vocab["character"] + vocab["behaviour"])
    errors, warnings = [], []
    names, slots = {}, {}
    for p in bank:
        n = p.get("name", "")
        where = f'"{n}" ({p["_file"].name})'
        if not n:
            errors.append(f"{p['_file'].name}: no name")
        if n.lower() in names:
            errors.append(f"{where}: name also used by {names[n.lower()]}")
        names[n.lower()] = p["_file"].name
        if len(n) > NAME_MAX:
            errors.append(f"{where}: name longer than {NAME_MAX} characters")
        s = p.get("slot")
        if not isinstance(s, int) or not 0 <= s < SLOTS:
            errors.append(f"{where}: slot must be 0-{SLOTS - 1}")
        elif s in slots:
            errors.append(f'{where}: slot {s} also used by "{slots[s]}"')
        else:
            slots[s] = n
        tags = p.get("tags", [])
        types = [t for t in tags if t in vocab["type"]]
        if not types:
            errors.append(f"{where}: no Type tag")
        elif tags[0] not in vocab["type"]:
            errors.append(f"{where}: the first tag must be the primary Type")
        if len(types) > vocab["maxtypes"]:
            errors.append(f"{where}: more than {vocab['maxtypes']} Type tags")
        for t in tags:
            if t not in known:
                errors.append(f'{where}: unknown tag "{t}"')
        if p.get("version") != version:
            errors.append(f"{where}: format v{p.get('version')}, current is v{version} (pull it again)")
        if not p.get("params"):
            errors.append(f"{where}: no parameters")
        if p.get("status") not in STATUSES:
            warnings.append(f'{where}: status "{p.get("status")}" (one of {", ".join(STATUSES)})')
        elif release and p.get("status") != "approved":
            errors.append(f'{where}: status "{p.get("status")}", not approved')
        if not p.get("hint"):
            warnings.append(f"{where}: no play hint")
    return errors, warnings


def build(out, release=False):
    bank = load_bank()
    errors, warnings = static_problems(bank, release)
    for w in warnings if release else []:
        print("warning:", w)
    if errors:
        for e in errors:
            print("error:", e)
        sys.exit(f"{len(errors)} error(s): not built")
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps([built_patch(p) for p in bank], indent=1) + "\n")
    return bank


def cmd_build(a):
    out = RELEASE_FILE if a.release else Path(a.out) if a.out else DRAFT_FILE
    bank = build(out, a.release)
    print(f"{len(bank)} patches -> {out.relative_to(REPO) if out.is_relative_to(REPO) else out}")


def local_jar():
    jars = sorted((REPO / "target").glob("SynthPi-*-boxed.jar"))
    if not jars:
        sys.exit("No target/SynthPi-*-boxed.jar: run mvn package first.")
    jar = jars[-1]
    newest_src = max(f.stat().st_mtime for f in (REPO / "src" / "main" / "java").rglob("*.java"))
    if jar.stat().st_mtime < newest_src:
        print(f"warning: {jar.name} is older than the Java sources (mvn package?)")
    return jar


def run_report(patch_list, on_pi=False, wav=False, names=(), wav_dir=None):
    """Runs PatchReport on a patch list file; returns its JSON."""
    extra = []
    for n in names:
        extra += ["--name", n]
    if on_pi:
        if wav:
            print("note: --wav renders locally only")
        remote = "/tmp/synthpi-report"
        subprocess.run(["ssh", PI, f"mkdir -p {remote}"], check=True)
        subprocess.run(["scp", "-q", str(patch_list), f"{PI}:{remote}/in.json"], check=True)
        print(f"Rendering on {PI} (nice, next to the running synth); this takes a while ...")
        cmd = (f"cd {remote} && nice -n 10 java -Xmx256m -Djava.awt.headless=true -Duser.home={remote} "
               f"-cp {PI_JAR} {REPORT_CLASS} {' '.join(map(quote, extra))} in.json out.json")
        subprocess.run(["ssh", PI, cmd], check=True, stdout=subprocess.DEVNULL)
        subprocess.run(["scp", "-q", f"{PI}:{remote}/out.json", str(REPORT_FILE)], check=True)
    else:
        jar = local_jar()
        if wav_dir:
            extra += ["--wav", str(wav_dir)]
        elif wav:
            shutil.rmtree(WAV_DIR, ignore_errors=True)
            extra += ["--wav", str(WAV_DIR)]
        with tempfile.TemporaryDirectory() as home:  # no ~/synthpi side effects
            subprocess.run(["java", "-Djava.awt.headless=true", f"-Duser.home={home}", "-cp", str(jar),
                            REPORT_CLASS, *extra, str(patch_list), str(REPORT_FILE)],
                           check=True, stdout=subprocess.DEVNULL)
    return json.loads(REPORT_FILE.read_text())


def quote(s):
    return "'" + s.replace("'", "'\\''") + "'"


def print_report(rows, on_pi):
    print(f"{'slot':>4}  {'name':<22} {'engine':<10} {'rms':>6} {'chord':>6} {'peak':>5} {'tail':>5} "
          f"{'load':>6}  wheel / velocity / pressure")
    for r in rows:
        ctl = " / ".join(",".join(r[k]) or "-" for k in ("wheel", "velocity", "pressure"))
        print(f"{r.get('slot', ''):>4}  {r['name'][:22]:<22} {r['engine']:<10} {r['rmsDb']:6.1f} "
              f"{r['chordRmsDb']:6.1f} {r['peak']:5.2f} {r['tailS']:5.1f} {r['loadPct']:5.1f}%  {ctl}")
    if not on_pi:
        print("(load: this machine; only the Pi's figures (--pi) count for the budget)")


def cmd_report(a):
    if a.file:
        patch_list = Path(a.file)
    else:
        build(DRAFT_FILE)
        patch_list = DRAFT_FILE
    rows = run_report(patch_list, a.pi, a.wav, a.name or ())
    print_report(rows, a.pi)
    if a.wav and not a.pi:
        print(f"WAVs: {WAV_DIR}")


def cmd_check(a):
    bank = load_bank()
    errors, warnings = static_problems(bank, release=False)
    notes = []
    if a.render and not errors:
        build(DRAFT_FILE)
        rows = run_report(DRAFT_FILE, a.pi)
        vocab = vocabulary()
        target = a.target if a.target is not None else statistics.median(r["rmsDb"] for r in rows)
        loud_median = statistics.median(r.get("loudDb", 0) for r in rows)
        print(f"Level target {target:.1f} dB RMS (+-{LEVEL_WINDOW_DB:.0f}): "
              f"{'given' if a.target is not None else 'bank median'}")
        engines = {}
        for r in rows:
            n = f'"{r["name"]}"'
            engines[r["engine"]] = engines.get(r["engine"], 0) + 1
            if r["rmsDb"] < target - LEVEL_WINDOW_DB and r["peak"] >= PEAK_LIMITED:
                # a pluck or hit: its attacks are at the peak limit, so it can't get louder
                # without being limited; its phrase RMS counts the decays, while the loudest
                # 400 ms (loudDb) shows it doesn't sound quiet
                loud = f", loudest 400 ms {r['loudDb'] - loud_median:+.1f} dB" if "loudDb" in r else ""
                notes.append(f"{n}: level {r['rmsDb']:.1f} dB, peak-limited (peak {r['peak']:.2f}{loud})")
            elif abs(r["rmsDb"] - target) > LEVEL_WINDOW_DB:
                warnings.append(f"{n}: level {r['rmsDb']:.1f} dB, target {target:.1f}")
            if r["peak"] > 1.0 or r["clippedSamples"]:
                warnings.append(f"{n}: peak {r['peak']:.2f} (soft clip)")
            if r["tailS"] > TAIL_MAX_S:
                warnings.append(f"{n}: release tail {r['tailS']:.1f} s" + (" or more" if r["tailCapped"] else ""))
            if not r["wheel"]:
                warnings.append(f"{n}: the mod wheel does nothing")
            primary = r["tags"][0] if r["tags"] else ""
            if not r["velocity"] and primary not in ("Pad", "Template"):
                warnings.append(f"{n}: no velocity response")
            if a.pi and r["loadPct"] > LOAD_MAX_PCT:
                warnings.append(f"{n}: Pi render load {r['loadPct']:.0f} % (budget {LOAD_MAX_PCT:.0f} %)")
        for e in ("VA", "Table", "Additive", "Exciter"):
            if engines.get(e, 0) < ENGINE_MIN:
                warnings.append(f"bank: {engines.get(e, 0)} {e} patches, at least {ENGINE_MIN} planned")
        types = {}
        for p in bank:
            if p.get("tags"):
                types[p["tags"][0]] = types.get(p["tags"][0], 0) + 1
        print("Engines: " + ", ".join(f"{k} {v}" for k, v in sorted(engines.items())))
        print("Main types: " + ", ".join(f"{t} {types[t]}" for t in vocab["type"] if t in types))
    for x in notes:
        print("note:", x)
    for w in warnings:
        print("warning:", w)
    for e in errors:
        print("error:", e)
    print(f"{len(bank)} patches: {len(errors)} error(s), {len(warnings)} warning(s)")
    sys.exit(1 if errors else 0)


def cmd_stage(a):
    build(DRAFT_FILE)
    if a.where == "mac":
        dest = Path.home() / OVERRIDE
        tmp = dest.with_suffix(".json.new")
        shutil.copy(DRAFT_FILE, tmp)
        tmp.replace(dest)
    else:
        subprocess.run(["scp", "-q", str(DRAFT_FILE), f"{PI}:{OVERRIDE}.new"], check=True)
        subprocess.run(["ssh", PI, f"mv {OVERRIDE}.new {OVERRIDE}"], check=True)
    print(f"Draft bank staged on {a.where} (~/{OVERRIDE}); the synth uses it from the next list or load.")


def cmd_unstage(a):
    if a.where == "mac":
        (Path.home() / OVERRIDE).unlink(missing_ok=True)
    else:
        subprocess.run(["ssh", PI, f"rm -f {OVERRIDE}"], check=True)
    print(f"Factory override removed on {a.where}: the bundled bank is back.")


# ---- audition: candidate pool, port, sheet --------------------------------

ARCHIVE = REPO / "patches" / "archive"
TRIAGE_FILE = REPO / "patches" / "triage.json"
POOL_FILE = AUDITION_DIR / "pool.json"
SHEET = Path(__file__).resolve().parent / "audition.html"
MK2_CONVERTER = REPO / "raspi" / "tools" / "convert_mk2_patches.py"
# 7d8ebdb (2026-12-01 14:50 UTC) replaced the wave sets; wavetable patches
# saved before it were voiced on the old five (the first is "Basic analog")
WAVESET_CHANGE_MS = 1796136656000
VA_SHAPE_MS = 1796257177000  # 97b828a: Width shapes sine, triangle and saw (was pulse only)
VA_PW_MODS = ("MOD_PW{o}_AMOUNT", "MOD_LFO2_PW{o}_AMOUNT", "MOD_ENV1_PW{o}_AMOUNT", "MOD_ENV2_PW{o}_AMOUNT",
              "MOD_PRESS_PW{o}_AMOUNT", "MOD_KEY_PW{o}_AMOUNT", "MOD_VEL_PW{o}_AMOUNT", "MOD_WHEEL_PW{o}_AMOUNT")
OLD_SETS = ["Basic analog", "Overtones", "Strings", "Keyboards", "Voices"]
NEW_SETS = ["Gap Saw", "Hollow", "Metal", "Octave", "FM", "Vowels", "Keys"]
# old set -> closest new set, for Table patches that can't go to VA
OLD_TO_NEW_SET = {0: 0, 1: 1, 2: 0, 3: 6, 4: 5}
# wave modulation -> pulse width modulation, per oscillator: (wave depth, PW depth, PW curve)
WAVE_TO_PW = {
    1: [("MOD_WAVE1_AMOUNT", "MOD_PW1_AMOUNT", "xc"), ("MOD_ENV1_WAVE_AMOUNT", "MOD_ENV1_PW1_AMOUNT", "c"),
        ("MOD_ENV2_WAVE1_AMOUNT", "MOD_ENV2_PW1_AMOUNT", "c"), ("MOD_PRESS_WAVE1_AMOUNT", "MOD_PRESS_PW1_AMOUNT", "xc"),
        ("MOD_KEY_WAVE1_AMOUNT", "MOD_KEY_PW1_AMOUNT", "xc"), ("MOD_VEL_WAVE1_AMOUNT", "MOD_VEL_PW1_AMOUNT", "xc"),
        ("MOD_LFO2_WAVE1_AMOUNT", "MOD_LFO2_PW1_AMOUNT", "xc"), ("MOD_WHEEL_WAVE1_AMOUNT", "MOD_WHEEL_PW1_AMOUNT", "xc")],
    2: [("MOD_WAVE2_AMOUNT", "MOD_PW2_AMOUNT", "xc"), ("MOD_ENV1_WAVE2_AMOUNT", "MOD_ENV1_PW2_AMOUNT", "c"),
        ("MOD_ENV2_WAVE2_AMOUNT", "MOD_ENV2_PW2_AMOUNT", "c"), ("MOD_PRESS_WAVE2_AMOUNT", "MOD_PRESS_PW2_AMOUNT", "xc"),
        ("MOD_KEY_WAVE2_AMOUNT", "MOD_KEY_PW2_AMOUNT", "xc"), ("MOD_VEL_WAVE2_AMOUNT", "MOD_VEL_PW2_AMOUNT", "xc"),
        ("MOD_LFO2_WAVE2_AMOUNT", "MOD_LFO2_PW2_AMOUNT", "xc"), ("MOD_WHEEL_WAVE2_AMOUNT", "MOD_WHEEL_PW2_AMOUNT", "xc")],
}
MODES = ["VA", "Table", "Additive", "Exciter"]  # P.OscillatorMode order, named as in the synth UI


def p_consts():
    src = (SRC / "P.java").read_text()
    return {n: int(i) for n, i in re.findall(r"public static final int (\w+)\s*=\s*(\d+);", src)}


def _xc(v):      # P.VALXC: signed quartic of the centred value
    c = (v - 0.5) * 2
    return math.copysign(c ** 4, c)


def _xc_inv(x):
    x = max(-1.0, min(1.0, x))
    return 0.5 + math.copysign(abs(x) ** 0.25, x) / 2


def _c_inv(c):   # P.VALC
    return 0.5 + max(-1.0, min(1.0, c)) / 2


def _mode(v, C):
    return MODES[round(v[C["OSC_MODE"]] * (len(MODES) - 1))]


# old "Basic analog" frames: sine, triangle, saw, square, pulse 25 %, 12.5 %, 1.6 %
_PULSE = [(3, 0.5), (4, 0.25), (5, 0.125), (6, 0.05)]  # 1.6 % is below BLEP's 5 % clamp


def _analog_to_blep(v, C, osc, notes):
    """One oscillator's old analog wave position as BLEP wave + pulse width."""
    pos = max(0.0, min(6.0, v[C[f"OSC{osc}_WAVE"]] * 6))
    pulse = pos >= 2.5
    if pulse:
        p = max(pos, 3.0)
        for (a, wa), (b, wb) in zip(_PULSE, _PULSE[1:]):
            if p <= b:
                pw = wa + (wb - wa) * (p - a)
                slope = (wb - wa) * 6  # d pw / d wave knob
                break
        v[C[f"OSC{osc}_WAVE"]] = 0.875
        v[C[f"OSC{osc}_PULSE_WIDTH"]] = pw
    else:
        v[C[f"OSC{osc}_WAVE"]] = [0.125, 0.375, 0.625][round(pos)]
        v[C[f"OSC{osc}_PULSE_WIDTH"]] = 0.5
    lost = []
    for wave_k, pw_k, curve in WAVE_TO_PW[osc]:
        d = _xc(v[C[wave_k]])
        if abs(d) < 1e-4:
            continue
        if pulse:
            have = _xc(v[C[pw_k]]) if curve == "xc" else (v[C[pw_k]] - 0.5) * 2
            x = have + d * slope
            v[C[pw_k]] = _xc_inv(x) if curve == "xc" else _c_inv(x)
        else:
            lost.append(wave_k)
        v[C[wave_k]] = 0.5
    if lost:
        notes.append(f"osc {osc} wave sweep lost")


def port_old_wavetable(v, C, notes):
    """A wavetable patch voiced on the old wave sets: to BLEP when every
    oscillator that is heard used "Basic analog", otherwise the old sets mapped
    to the closest new ones. Changes v in place, explains itself in notes."""
    sets = [min(4, int(v[C[f"OSC{o}_WAVE_SET"]] * 5)) for o in (1, 2)]
    mix = v[C["OSC_1_2_MIX"]]
    hear2 = mix > 0.02
    hear1 = mix < 0.98 or (hear2 and v[C["OSC2_AM"]] > 0)  # osc 1 also shapes osc 2 through ring mod
    needed = [s for s, h in zip(sets, (hear1, hear2)) if h]
    if all(s == 0 for s in needed):
        v[C["OSC_MODE"]] = 0.0
        v[C["OSC_SUB_VOLUME"]] = 0.0
        for o in (1, 2):
            _analog_to_blep(v, C, o, notes)
        notes.insert(0, "ported to VA")
        return
    changed = []
    for o, s in zip((1, 2), sets):
        n = OLD_TO_NEW_SET[s]
        v[C[f"OSC{o}_WAVE_SET"]] = (n + 0.5) / len(NEW_SETS)
        if (hear1, hear2)[o - 1]:
            changed.append(f"osc {o} {OLD_SETS[s]} → {NEW_SETS[n]}")
    notes.append("wave sets changed: " + ", ".join(changed))


def neutral_va_shape(v, C, notes):
    """A BLEP patch saved when Width acted on the pulse only: centre Width and
    its routings on sine, triangle and saw oscillators, so it keeps the sound
    it was voiced with."""
    done = []
    for o in (1, 2):
        if v[C[f"OSC{o}_WAVE"]] >= 0.75:  # pulse: unchanged
            continue
        keys = [C[f"OSC{o}_PULSE_WIDTH"]] + [C[k.format(o=o)] for k in VA_PW_MODS]
        if any(abs(v[k] - 0.5) > 1e-6 for k in keys):
            for k in keys:
                v[k] = 0.5
            done.append(str(o))
    if done:
        notes.append(f"Shape centred on osc {' and '.join(done)} (it didn't act on this wave then)")


def migrate_list(patches):
    """migrate() for a whole list in one JVM."""
    with tempfile.TemporaryDirectory() as d:
        Path(d, "in.json").write_text(json.dumps(patches))
        subprocess.run(["java", "-Djava.awt.headless=true", f"-Duser.home={d}", "-cp", str(local_jar()),
                        MIGRATE_CLASS, f"{d}/in.json", f"{d}/out.json"], check=True, stdout=subprocess.DEVNULL)
        return json.loads(Path(d, "out.json").read_text())


AI_SET_LABELS = {"ai": "AI draft", "wild": "AI wild", "batch1": "Bank batch 1", "batch2": "Bank batch 2", "batch3": "Bank batch 3", "batch4": "Bank batch 4", "inits": "Bank inits"}


def ai_set_files():
    """(prefix, file) of every set tools/ai_patches.py built: patches/ai/NAME-patches.json.
    Bank batches first (newest first), then the others; "ai" is the drafts."""
    sets = {f.name[:-len("-patches.json")]: f for f in (REPO / "patches" / "ai").glob("*-patches.json")}
    batches = sorted((p for p in sets if p.startswith("batch")), key=lambda p: -int(p[5:] or 0))
    return [(p, sets[p]) for p in batches + sorted(p for p in sets if not p.startswith("batch"))[::-1]]


def pool_sources():
    """(prefix, label, patches) for every candidate source, from the archive."""
    fac = json.loads((ARCHIVE / "factory-2026-12-02.json").read_text())
    names = {p["name"] for p in fac}
    f16 = [p for p in json.loads((ARCHIVE / "factory-2016-09c7ed0.json").read_text()) if p["name"] not in names]
    mk2 = json.loads(subprocess.run([sys.executable, str(MK2_CONVERTER), str(ARCHIVE / "mk2-factory.json")],
                                    check=True, capture_output=True, text=True).stdout)
    ai_sets = [(prefix, AI_SET_LABELS.get(prefix, f"AI {prefix}"), json.loads(f.read_text()))
               for prefix, f in ai_set_files()]
    return ai_sets + [
            ("fac", "old factory", fac),
            ("f16", "factory 2016", f16),
            ("mac", "Mac user", json.loads((ARCHIVE / "mac-user-2026-12-02.json").read_text())),
            ("pi", "Pi user", json.loads((ARCHIVE / "pi-user-2026-12-02.json").read_text())),
            ("mk2", "MK2 factory", mk2)]


def build_pool():
    vocab, C = vocabulary(), p_consts()
    ai_prefixes = {p for p, _ in ai_set_files()}
    raw = []
    for prefix, label, patches in pool_sources():
        for i, p in enumerate(patches):
            q = dict(p)
            q["id"] = f"{prefix}-{i:02d}-{slug(p.get('name', ''))}"
            q["source"] = label
            q["_from_version"] = p.get("version", 1)
            raw.append(q)
    pool = []
    for p in migrate_list(raw):
        v = {q["index"]: q["val"] for q in p["params"]}
        notes = []
        if p["source"] == "MK2 factory":
            notes.append("MK2 conversion")
        old = math.inf if p["id"].split("-")[0] in ai_prefixes else p.get("date", 0)  # AI sets: current engine, no date
        if _mode(v, C) == "Table" and old < WAVESET_CHANGE_MS:
            port_old_wavetable(v, C, notes)
        if _mode(v, C) == "Additive" and old < WAVESET_CHANGE_MS:
            notes.append("additive redesign: rebuild by ear")
        if _mode(v, C) == "VA" and old < VA_SHAPE_MS:
            neutral_va_shape(v, C, notes)
        pool.append({"id": p["id"], "name": p["name"], "source": p["source"], "tags": source_tags(p, vocab),
                     "hint": p.get("hint", ""), "showcases": p.get("showcases", ""),
                     "version": p["version"], "date": p.get("date", 0), "notes": notes,
                     "params": [{"index": i, "val": round(v[i], 6)} for i in sorted(v)]})
    return pool


def read_triage():
    return json.loads(TRIAGE_FILE.read_text()) if TRIAGE_FILE.exists() else {}


def write_triage(t):
    tmp = TRIAGE_FILE.with_suffix(".tmp")
    tmp.write_text(json.dumps(dict(sorted(t.items())), indent=1, ensure_ascii=False) + "\n")
    tmp.replace(TRIAGE_FILE)


def compress_audio(wav_dir):
    """WAV -> AAC (afconvert, macOS) so the sheet stays light; keeps WAV elsewhere."""
    if not shutil.which("afconvert"):
        return "wav"
    from concurrent.futures import ThreadPoolExecutor
    def one(f):
        subprocess.run(["afconvert", "-f", "m4af", "-d", "aac", "-b", "160000", str(f), str(f.with_suffix(".m4a"))],
                       check=True)
        f.unlink()
    with ThreadPoolExecutor(os.cpu_count() or 4) as ex:
        list(ex.map(one, sorted(wav_dir.glob("*.wav"))))
    return "m4a"


def cmd_audition(a):
    if a.render or not POOL_FILE.exists():
        pool = build_pool()
        AUDITION_DIR.mkdir(parents=True, exist_ok=True)
        POOL_FILE.write_text(json.dumps(pool))
        print(f"{len(pool)} candidates; rendering ...")
        audio = AUDITION_DIR / "audio"
        shutil.rmtree(audio, ignore_errors=True)
        rows = {r["id"]: r for r in run_report(POOL_FILE, wav_dir=audio)}
        ext = compress_audio(audio)
        for p in pool:
            r = rows[p["id"]]
            p["report"] = {k: r[k] for k in ("engine", "wavesets", "auto", "peak", "clippedSamples", "rmsDb",
                                             "chordRmsDb", "tailS", "tailCapped", "wheel", "velocity", "pressure")
                           if k in r}
            p["audio"] = f"audio/{slug(p['id'])}.{ext}"
        POOL_FILE.write_text(json.dumps(pool))
    pool = json.loads(POOL_FILE.read_text())
    t = read_triage()
    done = sum(1 for p in pool if p["id"] in t and t[p["id"]].get("verdict"))
    print(f"{len(pool)} candidates, {done} decided ({TRIAGE_FILE.relative_to(REPO)})")
    if a.serve:
        serve_sheet(a.port)


def serve_sheet(port):
    import http.server
    import webbrowser

    paths = osc_paths()

    class Handler(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *args, **kw):
            super().__init__(*args, directory=str(AUDITION_DIR), **kw)

        def log_message(self, *args):
            pass

        def _json(self, obj, code=200):
            body = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            if self.path in ("/", "/index.html"):
                body = SHEET.read_bytes()  # read every time: edit the sheet, reload
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            elif self.path == "/triage":
                self._json(read_triage())
            elif self.path == "/paths":
                self._json(paths)
            else:
                super().do_GET()

        def do_POST(self):
            if self.path != "/triage":
                return self._json({"error": "not found"}, 404)
            d = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            t = read_triage()
            e = t.get(d["id"], {})
            for k in ("verdict", "note"):
                if k in d:
                    e[k] = d[k]
            e["name"], e["source"] = d.get("name", e.get("name")), d.get("source", e.get("source"))
            if not e.get("verdict") and not e.get("note"):
                t.pop(d["id"], None)
            else:
                t[d["id"]] = e
            write_triage(t)
            self._json({"ok": True})

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
    url = f"http://127.0.0.1:{port}/"
    print(f"Audition sheet: {url}  (Ctrl-C to stop; decisions go to {TRIAGE_FILE.relative_to(REPO)})")
    if not os.environ.get("NO_BROWSER"):
        webbrowser.open(url)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("pull", help="copy a patch into the bank")
    p.add_argument("source", help="mac, pi or a patch list file")
    p.add_argument("name")
    p.add_argument("--slot", type=int)
    p.add_argument("--as", dest="as_name", help="bank name, if it differs from the source patch's")
    p.set_defaults(fn=cmd_pull)
    sub.add_parser("list", help="the bank by slot").set_defaults(fn=cmd_list)
    p = sub.add_parser("build", help="assemble the bank")
    p.add_argument("--release", action="store_true", help="write src/main/resources/factory-patches.json")
    p.add_argument("--out")
    p.set_defaults(fn=cmd_build)
    p = sub.add_parser("check", help="the gate")
    p.add_argument("--render", action="store_true")
    p.add_argument("--pi", action="store_true")
    p.add_argument("--target", type=float, help="level target, dB RMS (default: bank median)")
    p.set_defaults(fn=cmd_check)
    p = sub.add_parser("report", help="render and measure")
    p.add_argument("--file", help="any patch list (default: the bank)")
    p.add_argument("--pi", action="store_true")
    p.add_argument("--wav", action="store_true", help=f"write WAVs to {WAV_DIR.relative_to(REPO)}")
    p.add_argument("--name", action="append", help="only this patch (repeatable)")
    p.set_defaults(fn=cmd_report)
    p = sub.add_parser("audition", help="candidate pool, renders and the triage sheet")
    p.add_argument("--render", action="store_true", help="rebuild the pool and render it again")
    p.add_argument("--serve", action="store_true", help="serve the sheet and record decisions")
    p.add_argument("--port", type=int, default=8765)
    p.set_defaults(fn=cmd_audition)
    for name, fn in (("stage", cmd_stage), ("unstage", cmd_unstage)):
        p = sub.add_parser(name)
        p.add_argument("where", choices=["mac", "pi"])
        p.set_defaults(fn=fn)
    a = ap.parse_args()
    a.fn(a)


if __name__ == "__main__":
    main()
