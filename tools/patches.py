#!/usr/bin/env python3
"""Factory bank tooling.

The bank lives in patches/factory/, one JSON file per patch. The synth's
src/main/resources/factory-patches.json is generated from it.

  tools/patches.py editor             the bank editor in the browser (port 8766): edit
                                      name, slot, tags, hint; load a patch into a running
                                      synth (Mac or Pi), change it there, take it back; add,
                                      replace or delete factory patches with that machine's
                                      user patches. Every change rebuilds the release list.

Commands:
  editor [--port N] [--nobrowser]          the bank editor ("audition" is its old name)
  pull SOURCE NAME [--slot N] [--as NAME]  copy a user patch into the bank; SOURCE is
                                           mac, pi or a patch list file
  list                                     the bank, by slot
  build [--release] [--out FILE]           assemble the bank (default: target/factory-draft.json)
  check [--render] [--pi] [--target DB]    static checks, plus rendered ones with --render
  report [--file LIST] [--pi] [--wav]      render a patch list (default: the bank) and
                                           print levels, tails, load, controllers
  stage mac|pi / unstage mac|pi            the bank as factory override on that machine
                                           (~/synthpi/factory-patches.json, no restart needed)
  remigrate                                bring every bank patch to the current patch format
                                           (after a format step; the sound stays the same)

A new jar carries the release list: mvn package, raspi/deploy.sh. Rendered
checks use PatchReport from target/SynthPi-*-boxed.jar or, with --pi, the
deployed jar on the Pi. Load figures only mean something on the Pi.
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
WAV_DIR = REPO / "target" / "wav"
PI = os.environ.get("SYNTHPI_HOST", "pi@synthpi.local")
PI_JAR = "/opt/synthpi/SynthPi.jar"
REPORT_CLASS = "de.privatepublic.pi.synth.tools.PatchReport"
MIGRATE_CLASS = "de.privatepublic.pi.synth.tools.PatchMigrate"
MAC_USER = Path.home() / "synthpi" / "user-patches.json"
OVERRIDE = "synthpi/factory-patches.json"  # relative to the home directory

BANK_SLOTS = 128      # slots of one factory bank = program numbers (patches/BANKING.md)
SLOTS = 4 * BANK_SLOTS  # the tool counts through the banks: 0-127 = F1, 128-255 = F2, ... F4; files store bank (missing = 1) and slot
TEMPLATE_SLOTS = range(112, 128)  # engine Inits 112-119 (Off has none), style templates 120-127
# The banks by musical role (patches/BANKING.md): where each group starts, counted through.
# The patch browser's page tabs name them too: PAGE_NAMES in webresources/banks.js.
# Named after a patch's first Type tag, but Motion: what plays a pattern or pulse by itself, of any type.
GROUPS = [(0, "Keys"), (32, "Pluck"), (64, "Bell"), (80, "Perc"), (96, "Organ"), (112, "Template"),
          (128, "Bass"), (160, "Lead"), (192, "Brass"), (208, "Synth"),
          (256, "Pad"), (288, "Strings"), (320, "Voice"), (384, "Motion"), (416, "FX")]
NAME_MAX = 16
ENGINE_MIN = 8
LEVEL_WINDOW_DB = 2.0
PEAK_LIMITED = 0.8  # below the level window with a peak within 2 dB of full scale: a note, not a warning
TAIL_MAX_S = 8.0
LOAD_MAX_PCT = 65.0   # offline render, 6 voices, on the Pi
META_KEYS = ["slot", "name", "tags", "status", "hint", "showcases", "origin", "version", "date", "samples"]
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


def modes():
    """The engines in P.OscillatorMode order, named as in the synth UI."""
    src = (SRC / "P.java").read_text()
    body = re.search(r"enum OscillatorMode\s*\{(.*?);", src, re.S).group(1)
    return re.findall(r'\w+\("([^"]+)"\)', body)


MODES = modes()
# patch format 11 appended FM: older patches store the mode in four steps (n/3)
MODES_BEFORE_11 = MODES[:4]
# patch format 18 appended Granular: formats 11-17 store it in five steps (n/4)
MODES_BEFORE_18 = MODES[:5]
# patch format 22 appended West: formats 18-21 store it in six steps (n/5)
MODES_BEFORE_22 = MODES[:6]
# patch format 24 appended Modal: formats 22-23 store it in seven steps (n/6)
MODES_BEFORE_24 = MODES[:7]
# patch format 25 appended Off: format 24 stores it in eight steps (n/7)
MODES_BEFORE_25 = MODES[:8]
# engines the bank is voiced for later (no warning while it has none)
ENGINES_LATER = {"FM", "Granular", "West", "Modal", "Off"}  # Off: no engine of its own


def osc_part():
    """Whether a parameter path is the OSC part (PatchParts.java): what an
    engine's Init keeps under a style template in the Init picker. The
    modulation slots are the OSC part's by their target: osc_slot_target."""
    src = (SRC / "PatchParts.java").read_text()
    style_osc = set(_java_array(src, "STYLE_OSC_PATHS"))

    def is_osc(path):
        return bool(path) and path.startswith("/osc/") and path not in style_osc
    return is_osc


SLOT_FIRST, SLOT_FIELDS, SLOTS_N, CODE_MAX = 391, 5, 12, 1023
OSC1_BASE, GLOBAL_BASE = 128, 896


def osc_slot_target():
    """Whether a slot's target code is the OSC part's (PatchParts.isOscTarget)."""
    src = (SRC / "PatchParts.java").read_text()
    m = re.search(r"\bOSC_SLOT_TARGETS\s*=\s*\{([^}]*)\}", src)
    codes = {int(x) for x in re.findall(r"\d+", m.group(1))} if m else set()
    return lambda code: OSC1_BASE <= code < GLOBAL_BASE or code in codes


def slots_of(vals):
    """A patch's modulation slots (index -> value dict): (source, target, depth, via, invert) per slot."""
    out = []
    for s in range(SLOTS_N):
        f = [vals.get(SLOT_FIRST + SLOT_FIELDS * s + k) for k in range(SLOT_FIELDS)]
        out.append((round((f[0] or 0) * CODE_MAX), round((f[1] or 0) * CODE_MAX), f[2] if f[2] is not None else .5,
                    round((f[3] or 0) * CODE_MAX), 1 if (f[4] or 0) >= .5 else 0))
    return out


STYLE_SLOTS = range(120, 128)  # style templates: their OSC part is Init VA's (slot 112)


def osc_paths():
    src = (SRC / "P.java").read_text()
    consts = {n: int(i) for n, i in re.findall(r"public static final int (\w+)\s*=\s*(\d+);", src)}
    return {(int(n) if n.isdigit() else consts[n]): p
            for n, p in re.findall(r'OSC_PATH\[(\w+)\]\s*=\s*"([^"]+)"', src) if n.isdigit() or n in consts}


# ---- bank files -----------------------------------------------------------

def slug(name):
    return re.sub(r"(^-|-$)", "", re.sub(r"[^a-z0-9]+", "-", name.lower())) or "patch"


def slot_name(s):
    """As the tool counts, with the bank past F1: 61, "F2:3"."""
    return str(s) if not isinstance(s, int) or s < BANK_SLOTS else f"F{s // BANK_SLOTS + 1}:{s % BANK_SLOTS}"


def free_slot(used, tags):
    """The first free slot in the group of the patch's first Type tag, else anywhere past the templates' bank."""
    starts = [g[0] for g in GROUPS]
    for i, (start, name) in enumerate(GROUPS):
        if tags and name == tags[0] and name != "Template":
            end = min(starts[i + 1] if i + 1 < len(GROUPS) else SLOTS, (start // BANK_SLOTS + 1) * BANK_SLOTS)
            slot = next((s for s in range(start, end) if s not in used), None)
            if slot is not None:
                return slot
    return next((s for s in range(BANK_SLOTS, SLOTS) if s not in used), None)


def stored_slot(s):
    """What a patch file and the synth's list hold: bank (left out for F1) and slot."""
    return {"slot": s} if s < BANK_SLOTS else {"bank": s // BANK_SLOTS + 1, "slot": s % BANK_SLOTS}


def load_bank():
    bank = []
    for f in sorted(BANK.glob("*.json")):
        try:
            p = json.loads(f.read_text())
        except json.JSONDecodeError as e:
            sys.exit(f"{f.relative_to(REPO)}: {e}")
        p["_file"] = f
        b = p.pop("bank", 1)
        if isinstance(p.get("slot"), int):
            p["slot"] += BANK_SLOTS * (b - 1)
        bank.append(p)
    return sorted(bank, key=lambda p: (p.get("slot", 999), p.get("name", "")))


def write_patch(p, paths):
    """One patch file: metadata first, one parameter per line (readable diffs)."""
    lines = ["{"]
    for k in META_KEYS:
        if k in p:
            for key, val in (stored_slot(p[k]) if k == "slot" else {k: p[k]}).items():
                lines.append(f"  {json.dumps(key)}: {json.dumps(val, ensure_ascii=False)},")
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
    out = {"name": p["name"], **stored_slot(p["slot"]), "tags": p.get("tags", []),
           "version": p.get("version", 1), "date": p.get("date", 0)}
    if p.get("hint"):
        out["hint"] = p["hint"]
    if p.get("samples"):
        out["samples"] = p["samples"]
    out["params"] = [{"index": q["index"], "val": q["val"]} for q in p["params"]]
    return out


def bundled_samples():
    """The samples in the jar (SampleLibrary.BUNDLED): all a factory patch may use."""
    src = (SRC / "sample" / "SampleLibrary.java").read_text()
    return re.findall(r'"([^"]+\.wav)"', re.search(r"BUNDLED\s*=\s*\{(.*?)\}", src, re.S).group(1))


def take_samples(p, src):
    """A patch's samples (by file name) from its source, or none."""
    if any(src.get("samples") or []):
        p["samples"] = src["samples"]
    else:
        p.pop("samples", None)


# ---- sources --------------------------------------------------------------

def read_source(source):
    if source == "mac":
        return json.loads(MAC_USER.read_text()), f"mac user"
    if source == "pi":
        with tempfile.TemporaryDirectory() as d:
            subprocess.run(["scp", "-q", f"{PI}:synthpi/user-patches.json", f"{d}/u.json"], check=True)
            return json.loads(Path(d, "u.json").read_text()), "pi user"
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
            slot = free_slot(used, tags)
            if slot is None:
                sys.exit(f"All {SLOTS} slots are taken; pass --slot.")
        elif slot in used:
            sys.exit(f'Slot {slot} is taken by "{next(q["name"] for q in bank if q.get("slot") == slot)}".')
        p = {"slot": slot, "name": target_name, "tags": tags, "status": "sketch", "hint": src.get("hint", ""),
             "showcases": src.get("showcases", ""), "origin": f'{src.get("source", origin)}: {src["name"]}'
             + (f' ({"; ".join(src["notes"])})' if src.get("notes") else "")}
        what = "Added"
    p["version"] = src["version"]
    p["date"] = src.get("date", int(time.time() * 1000))
    p["params"] = src["params"]
    take_samples(p, src)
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


def cmd_remigrate(a):
    """Every bank patch through PatchMigrate in one run: the current format,
    metadata kept. Then build: the release list follows."""
    paths, bank, current = osc_paths(), load_bank(), current_version()
    old = [p for p in bank if p.get("version", 1) != current]
    if not old:
        print(f"All {len(bank)} patches are at format v{current}.")
        return
    with tempfile.TemporaryDirectory() as d:
        Path(d, "in.json").write_text(json.dumps([built_patch(p) for p in old]))
        subprocess.run(["java", "-Djava.awt.headless=true", f"-Duser.home={d}", "-cp", str(local_jar()),
                        MIGRATE_CLASS, f"{d}/in.json", f"{d}/out.json"], check=True, stdout=subprocess.DEVNULL)
        out = json.loads(Path(d, "out.json").read_text())
    for p, m in zip(old, out):
        print(f'  {p["name"]}: format v{p.get("version", 1)} -> v{m["version"]}')
        p["version"] = m["version"]
        p["params"] = m["params"]
        write_patch(p, paths)
    print(f"Migrated {len(old)} patches; now: tools/patches.py build --release")


def cmd_list(a):
    bank = load_bank()
    report = {r["name"]: r for r in json.loads(REPORT_FILE.read_text())} if REPORT_FILE.exists() else {}
    for p in bank:
        r = report.get(p["name"], {})
        print(f'{slot_name(p.get("slot", "?")):>5}  {p["name"]:<{NAME_MAX + 2}} {r.get("engine", ""):<10} '
              f'{p.get("status", ""):<9} {", ".join(p.get("tags", []))}')
    print(f"{len(bank)} patches, {SLOTS - len(bank)} slots free" + ("" if report else " (engines: run report)"))


def static_problems(bank, release):
    vocab, version = vocabulary(), current_version()
    bundled = bundled_samples()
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
        if isinstance(s, int) and (s in TEMPLATE_SLOTS) != ("Template" in tags):
            errors.append(f"{where}: slots {TEMPLATE_SLOTS.start}-{TEMPLATE_SLOTS.stop - 1} hold the templates, and only templates"
                          " (Type tag Template)")
        types = [t for t in tags if t in vocab["type"]]
        if not types:
            errors.append(f"{where}: no Type tag")
        elif tags[0] not in vocab["type"]:
            errors.append(f"{where}: the Type tags come first")
        if len(types) > vocab["maxtypes"]:
            errors.append(f"{where}: more than {vocab['maxtypes']} Type tags")
        for t in tags:
            if t not in known:
                errors.append(f'{where}: unknown tag "{t}"')
        if p.get("version") != version:
            errors.append(f"{where}: format v{p.get('version')}, current is v{version} (pull it again)")
        if not p.get("params"):
            errors.append(f"{where}: no parameters")
        for s in p.get("samples") or []:
            if s and s not in bundled:
                errors.append(f'{where}: sample "{s}" is not in the jar (factory patches use {", ".join(bundled)})')
        if p.get("status") not in STATUSES:
            warnings.append(f'{where}: status "{p.get("status")}" (one of {", ".join(STATUSES)})')
        elif release and p.get("status") != "approved":
            warnings.append(f'{where}: status "{p.get("status")}": left out of the release bank until approved')
        if not p.get("hint"):
            warnings.append(f"{where}: no play hint")
    # a style template plays as "that style on VA": its OSC part is Init VA's,
    # and the picker lays only the rest over the other engines' Inits
    init_va = next((p for p in bank if p.get("slot") == TEMPLATE_SLOTS.start), None)
    if init_va:
        is_osc, paths, osc_target = osc_part(), osc_paths(), osc_slot_target()
        va = {x["index"]: x["val"] for x in init_va.get("params", [])}
        va_slots = sorted((s[0], s[1], round(s[2], 6), s[3], s[4]) for s in slots_of(va) if s[1] and osc_target(s[1]))
        for p in bank:
            if p.get("slot") in STYLE_SLOTS:
                own = {x["index"]: x["val"] for x in p.get("params", [])}
                off = [paths[i] for i in sorted(paths) if is_osc(paths[i]) and abs(own.get(i, -1) - va.get(i, -1)) > 1e-6]
                own_slots = sorted((s[0], s[1], round(s[2], 6), s[3], s[4]) for s in slots_of(own) if s[1] and osc_target(s[1]))
                if own_slots != va_slots:
                    off.append("its slots on oscillator targets")
                if off:
                    errors.append(f'"{p.get("name")}" ({p["_file"].name}): a style template keeps Init VA\'s OSC part;'
                                  f" differs at {', '.join(off[:4])}{' …' if len(off) > 4 else ''}")
    return errors, warnings


def released(bank):
    """The patches of the release bank: approved ones only. Sketches and
    voiced patches stay in patches/factory/ for staging and listening."""
    return [p for p in bank if p.get("status") == "approved"]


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
    out.write_text(json.dumps([built_patch(p) for p in (released(bank) if release else bank)], indent=1) + "\n")
    return bank


def cmd_build(a):
    out = RELEASE_FILE if a.release else Path(a.out) if a.out else DRAFT_FILE
    bank = build(out, a.release)
    print(f"{len(released(bank) if a.release else bank)} patches -> {out.relative_to(REPO) if out.is_relative_to(REPO) else out}")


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
            for e in r["engine"].split("+"):  # a mixed patch ("VA+FM") counts for both
                engines[e] = engines.get(e, 0) + 1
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
            if not r["velocity"] and not {"Pad", "Template"} & set(r["tags"]):
                warnings.append(f"{n}: no velocity response")
            if a.pi and r["loadPct"] > LOAD_MAX_PCT:
                warnings.append(f"{n}: Pi render load {r['loadPct']:.0f} % (budget {LOAD_MAX_PCT:.0f} %)")
        for e in MODES:
            if e not in ENGINES_LATER and engines.get(e, 0) < ENGINE_MIN:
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


# ---- editor: the bank in the browser, next to a running synth ---------------

EDITOR_PAGE = Path(__file__).resolve().parent / "editor.html"
WHEEL = 1  # /play/mod/wheel: a performance control, always stored at rest


def engine_of(p, paths):
    """The patch's engine ("VA"), or both where they differ ("VA+FM"), read in
    the patch's own format (a Pi with an older jar still saves its own)."""
    values = {paths.get(q["index"]): q["val"] for q in p["params"]}
    version = p.get("version", 1)
    names = (MODES if version >= 25 else MODES_BEFORE_25 if version >= 24 else MODES_BEFORE_24 if version >= 22 else MODES_BEFORE_22 if version >= 18
             else MODES_BEFORE_18 if version >= 11 else MODES_BEFORE_11)
    osc1 = values.get("/osc/mode", 0)
    # one engine for both before format 16
    osc2 = values.get("/osc/2/mode", osc1) if p.get("version", 1) >= 16 else osc1
    a, b = (names[round(v * (len(names) - 1))] for v in (osc1, osc2))
    return a if a == b else f"{a}+{b}"


def read_user(where):
    """The user patch list of the Mac or the Pi ([] if there is none)."""
    try:
        return read_source(where)[0]
    except (FileNotFoundError, subprocess.CalledProcessError):
        return []


def staged(where):
    if where == "mac":
        return (Path.home() / OVERRIDE).exists()
    r = subprocess.run(["ssh", "-o", "ConnectTimeout=5", PI, f"test -e {OVERRIDE}"])
    return r.returncode == 0


class BankError(Exception):
    pass


class BankEdit:
    """One change to patches/factory/: files are written, the bank is checked,
    and on errors every touched file goes back to what it was. On success the
    release list (src/main/resources/factory-patches.json) is rebuilt."""

    def __init__(self):
        self.saved = {}

    def keep(self, f):
        if f not in self.saved:
            self.saved[f] = f.read_bytes() if f.exists() else None

    def write(self, p, paths):
        f = p.get("_file") or BANK / f"{slug(p['name'])}.json"
        self.keep(f)
        p["_file"] = f
        write_patch(p, paths)

    def remove(self, f):
        self.keep(f)
        f.unlink()

    def rollback(self):
        for f, data in self.saved.items():
            if data is None:
                f.unlink(missing_ok=True)
            else:
                f.write_bytes(data)

    def commit(self):
        bank = load_bank()
        errors, _ = static_problems(bank, release=True)
        if errors:
            self.rollback()
            raise BankError("; ".join(errors))
        RELEASE_FILE.write_text(json.dumps([built_patch(p) for p in released(bank)], indent=1) + "\n")


def bank_patch(file_name):
    f = BANK / Path(file_name).name
    p = next((p for p in load_bank() if p["_file"] == f), None)
    if p is None:
        raise BankError(f"{file_name}: no such bank patch")
    return p


def rename(edit, p, name, paths):
    """New name; the file follows the name (patches/factory/<slug>.json)."""
    p["name"] = name.strip()
    f = BANK / f"{slug(p['name'])}.json"
    if f != p.get("_file"):
        if f.exists():
            raise BankError(f'"{p["name"]}": {f.name} exists already')
        if p.get("_file"):
            edit.remove(p["_file"])
        p["_file"] = f
    edit.write(p, paths)


def set_meta(p, d, vocab):
    for k in ("hint", "showcases"):
        if k in d:
            p[k] = d[k].strip()
    if "tags" in d:
        p["tags"] = normalise_tags(d["tags"], vocab)
    if "slot" in d and d["slot"] != p.get("slot"):
        clash = next((q for q in load_bank() if q.get("slot") == d["slot"] and q["_file"] != p.get("_file")), None)
        if clash:
            raise BankError(f'Slot {d["slot"]} is taken by "{clash["name"]}"')
        p["slot"] = d["slot"]


def stamp(p):
    p["date"] = int(time.time() * 1000)
    p["params"] = [dict(q, val=0.0) if q["index"] == WHEEL else q for q in p["params"]]


def editor_api(path, d, paths, vocab):
    """Every write the editor makes. Returns the answer's JSON."""
    edit = BankEdit()
    try:
        if path == "/meta":            # name, slot, tags, hint, showcases of a bank patch
            p = bank_patch(d["file"])
            set_meta(p, d, vocab)
            rename(edit, p, d.get("name", p["name"]), paths)
            what = f'"{p["name"]}" updated'
        elif path == "/params":        # the sound, as the synth has it now
            p = bank_patch(d["file"])
            missing = [paths[q["index"]] for q in p["params"] if paths.get(q["index"]) not in d["values"]]
            if missing:
                raise BankError("the synth didn't send " + ", ".join(missing[:5]))
            new = [{"index": q["index"], "val": 0.0 if q["index"] == WHEEL else float(d["values"][paths[q["index"]]])}
                   for q in p["params"]]
            # the synth reports both oscillators' samples: kept where one plays Granular
            gran = MODES.index("Granular")
            samples = [name if round(d["values"].get(mode, 0) * (len(MODES) - 1)) == gran else ""
                       for name, mode in zip(d["values"].get("samples") or ["", ""], ("/osc/mode", "/osc/2/mode"))]
            samples = samples if any(samples) else []
            if all(abs(a["val"] - b["val"]) < 1e-6 for a, b in zip(new, p["params"])) and samples == (p.get("samples") or []):
                return {"ok": True, "message": f'"{p["name"]}": the synth has the same sound, nothing changed'}
            p["params"] = new
            take_samples(p, {"samples": samples})
            stamp(p)
            edit.write(p, paths)
            what = f'"{p["name"]}": sound taken from the synth'
        elif path == "/fromuser":      # a user patch into a slot: add (free slot) or replace
            src = migrate(next(u for u in read_user(d["src"]) if u.get("name") == d["name"]))
            target = next((p for p in load_bank() if p.get("slot") == d["slot"]), None)
            if target is None:
                p = {"slot": d["slot"], "name": src["name"], "tags": source_tags(src, vocab), "status": "approved",
                     "hint": src.get("hint", ""), "showcases": "", "origin": f'{d["src"]} user: {src["name"]}'}
                what = f'"{src["name"]}" added in slot {d["slot"]}'
            else:
                p = target
                p["origin"] = f'{d["src"]} user: {src["name"]}'
                what = f'slot {d["slot"]}: "{target["name"]}" replaced by "{src["name"]}"'
                if not d.get("keepmeta"):
                    p["tags"] = source_tags(src, vocab) or p["tags"]
                    if src.get("hint"):
                        p["hint"] = src["hint"]
            p["version"], p["params"] = src["version"], src["params"]
            take_samples(p, src)
            stamp(p)
            if target is None or not d.get("keepmeta"):
                rename(edit, p, src["name"], paths)
            else:
                edit.write(p, paths)
        elif path == "/delete":
            p = bank_patch(d["file"])
            edit.remove(p["_file"])
            what = f'"{p["name"]}" deleted (slot {p["slot"]} is free)'
        elif path in ("/stage", "/unstage"):
            (cmd_stage if path == "/stage" else cmd_unstage)(argparse.Namespace(where=d["where"]))
            return {"ok": True, "message": f'{"staged on" if path == "/stage" else "unstaged on"} {d["where"]}'}
        else:
            return {"error": "not found"}
        edit.commit()
        return {"ok": True, "message": what}
    except BankError as e:
        edit.rollback()
        return {"error": str(e)}
    except StopIteration:
        edit.rollback()
        return {"error": f'no user patch "{d.get("name")}" on {d.get("src")}'}
    except Exception as e:
        edit.rollback()
        raise


def editor_state(paths):
    bank = load_bank()
    errors, warnings = static_problems(bank, release=True)
    out = []
    for p in bank:
        q = {k: p.get(k) for k in META_KEYS if k in p}
        q["file"] = p["_file"].name
        q["engine"] = engine_of(p, paths)
        q["params"] = [{"index": x["index"], "val": x["val"]} for x in p["params"]]
        out.append(q)
    return {"bank": out, "errors": errors, "warnings": warnings, "slots": SLOTS, "groups": GROUPS, "vocab": vocabulary(),
            "paths": paths, "namemax": NAME_MAX}


def cmd_editor(a):
    import http.server
    import threading
    import webbrowser
    from urllib.parse import urlparse, parse_qs

    paths, vocab, lock = osc_paths(), vocabulary(), threading.Lock()

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _send(self, body, ctype, code=200):
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def _json(self, obj, code=200):
            self._send(json.dumps(obj).encode(), "application/json", code)

        def do_GET(self):
            u = urlparse(self.path)
            if u.path in ("/", "/index.html"):
                self._send(EDITOR_PAGE.read_bytes(), "text/html; charset=utf-8")  # read every time
            elif u.path == "/state":
                with lock:
                    self._json(editor_state(paths))
            elif u.path == "/user":
                where = parse_qs(u.query).get("src", ["mac"])[0]
                users = read_user(where)
                self._json({"patches": [{"name": p.get("name", ""), "tags": source_tags(p, vocab),
                                          "date": p.get("date", 0),
                                          "engine": engine_of({"params": p.get("params", []), "version": p.get("version", 1)}, paths),
                                          "params": p.get("params", [])} for p in users],
                            "staged": staged(where)})
            else:
                self._json({"error": "not found"}, 404)

        def do_POST(self):
            d = json.loads(self.rfile.read(int(self.headers["Content-Length"])) or b"{}")
            with lock:
                try:
                    self._json(editor_api(urlparse(self.path).path, d, paths, vocab))
                except Exception as e:
                    self._json({"error": f"{type(e).__name__}: {e}"}, 500)

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", a.port), Handler)
    url = f"http://127.0.0.1:{a.port}/"
    print(f"Factory bank editor: {url}  (Ctrl-C to stop; writes {BANK.relative_to(REPO)} "
          f"and {RELEASE_FILE.relative_to(REPO)})")
    if not os.environ.get("NO_BROWSER") and not a.nobrowser:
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
    p.add_argument("--slot", type=int, help="0-127 = F1, 128-255 = F2, 256-383 = F3, 384-511 = F4; default: the first free one of its type's group")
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
    for name in ("editor", "audition"):  # audition: the old name (the triage sheet it was)
        p = sub.add_parser(name, help="the bank editor in the browser" if name == "editor" else argparse.SUPPRESS)
        p.add_argument("--port", type=int, default=8766)
        p.add_argument("--serve", action="store_true", help=argparse.SUPPRESS)  # the old flag, now always
        p.add_argument("--nobrowser", action="store_true", help="don't open a browser")
        p.set_defaults(fn=cmd_editor)
    sub.add_parser("remigrate", help="every bank patch to the current format").set_defaults(fn=cmd_remigrate)
    for name, fn in (("stage", cmd_stage), ("unstage", cmd_unstage)):
        p = sub.add_parser(name)
        p.add_argument("where", choices=["mac", "pi"])
        p.set_defaults(fn=fn)
    a = ap.parse_args()
    a.fn(a)


if __name__ == "__main__":
    main()
