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
                                           mac, pi or a patch list file
  list                                     the bank, by slot
  build [--release] [--out FILE]           assemble the bank (default: target/factory-draft.json)
  check [--render] [--pi] [--target DB]    static checks, plus rendered ones with --render
  report [--file LIST] [--pi] [--wav]      render a patch list (default: the bank) and
                                           print levels, tails, load, controllers
  stage mac|pi / unstage mac|pi            draft bank as factory override on that machine
                                           (~/synthpi/factory-patches.json, no restart needed)

Rendered checks use PatchReport from target/SynthPi-*-boxed.jar (mvn package)
or, with --pi, the deployed jar on the Pi (raspi/deploy.sh first). Load
figures only mean something on the Pi.
"""
import argparse
import json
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
    hits = [p for p in patches if p.get("name", "").strip().lower() == want]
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
        p = {"slot": slot, "name": target_name, "tags": tags, "status": "sketch", "hint": "",
             "showcases": "", "origin": f'{origin}: {src["name"]}'}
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


def run_report(patch_list, on_pi=False, wav=False, names=()):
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
        if wav:
            shutil.rmtree(AUDITION_DIR, ignore_errors=True)
            extra += ["--wav", str(AUDITION_DIR)]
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
        print(f"WAVs: {AUDITION_DIR}")


def cmd_check(a):
    bank = load_bank()
    errors, warnings = static_problems(bank, release=False)
    if a.render and not errors:
        build(DRAFT_FILE)
        rows = run_report(DRAFT_FILE, a.pi)
        vocab = vocabulary()
        target = a.target if a.target is not None else statistics.median(r["rmsDb"] for r in rows)
        print(f"Level target {target:.1f} dB RMS (+-{LEVEL_WINDOW_DB:.0f}): "
              f"{'given' if a.target is not None else 'bank median'}")
        engines = {}
        for r in rows:
            n = f'"{r["name"]}"'
            engines[r["engine"]] = engines.get(r["engine"], 0) + 1
            if abs(r["rmsDb"] - target) > LEVEL_WINDOW_DB:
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
        for e in ("BLEP", "Wavetable", "Additive", "Exciter"):
            if engines.get(e, 0) < ENGINE_MIN:
                warnings.append(f"bank: {engines.get(e, 0)} {e} patches, at least {ENGINE_MIN} planned")
        types = {}
        for p in bank:
            if p.get("tags"):
                types[p["tags"][0]] = types.get(p["tags"][0], 0) + 1
        print("Engines: " + ", ".join(f"{k} {v}" for k, v in sorted(engines.items())))
        print("Main types: " + ", ".join(f"{t} {types[t]}" for t in vocab["type"] if t in types))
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
    p.add_argument("--wav", action="store_true", help=f"write WAVs to {AUDITION_DIR.relative_to(REPO)}")
    p.add_argument("--name", action="append", help="only this patch (repeatable)")
    p.set_defaults(fn=cmd_report)
    for name, fn in (("stage", cmd_stage), ("unstage", cmd_unstage)):
        p = sub.add_parser(name)
        p.add_argument("where", choices=["mac", "pi"])
        p.set_defaults(fn=fn)
    a = ap.parse_args()
    a.fn(a)


if __name__ == "__main__":
    main()
