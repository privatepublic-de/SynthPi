# Factory sound bank: plan

Status: decisions made 2026-12-02; nothing implemented yet. Inventory details are in [inventory.md](inventory.md).

## 1. What exists today

| Source | Where | Patches | State |
|---|---|---|---|
| Factory bank | `src/main/resources/factory-patches.json` | 61 | 2016–17, all format v1. 48 wavetable, 10 exciter, 3 additive, **0 BLEP** |
| Mac user | `~/synthpi/user-patches.json` | 18 | 2024–26 experiments, v1/v3. 8 BLEP, 8 WT, 1 ADD, 1 EXC |
| Pi user | `pi@synthpi.local:~/synthpi/user-patches.json` | 36 | 35 MK2 patches converted to BLEP (v3, with the Pi-side drive fix) plus 1 test patch |
| Pi backup | `~/synthpi/user-patches.json.before-drive-fix` | 35 | Identical to `raspi/legacy-backup/converted-user-patches.json`, so it's redundant |
| MK2 factory | `git show MK2:src/main/resources/factory-patches.json` | 66 | Never converted. Only 4 names overlap with the Pi set |
| MK2 user | `raspi/legacy-backup/home-synthpi/mk2-user-patches.json` | 35 | The source of the Pi set |
| Old factory revisions | `7cc7e76`, `09c7ed0` | +14 | Mostly early names of current patches. "EP: Another Rhodes" and "EP: Enother" were dropped |

The Mac and Pi user sets don't overlap at all. Each machine holds work the other doesn't have.

### Every existing patch has drifted from how it was voiced

Since the existing patches were voiced, these engine changes have landed. None of them converted patches:

- **Wavetable sets replaced** (`7d8ebdb`, Dec 1). 32 of the 48 factory WT patches now play *Gap Saw* on both oscillators. They were voiced on the removed "Basic analog" set. The old 5-set values 0.2/0.4/0.6/0.8 now land on different sets in the 7-set scale. This was confirmed by loading every patch through `PresetHandler`.
- **Additive redesigned** without backwards compatibility (3 factory patches, 1 Mac patch).
- **Filter unification** (`9ead236`). One cutoff scale for every type, SVF at unity gain, and the ladder's 2.3× factor removed. This touches every patch that uses a filter.
- **4-point PolyBLEP, band-limited sub, slower drift, overdrive edge fix, bass-boost trim.** These touch all BLEP patches, including the 35 MK2 conversions.
- **Exciter v4** (per-string Excite/Damping) is migrated on load, but the result has never been checked by ear.

**Conclusion:** this is a rebuild, not a merge. Treat existing patches as sketches to triage by ear, not as a bank to tidy up.

### Gaps against what the synth can do

- No factory patch uses BLEP, the engine the Pi plays best.
- No patch uses **LFO 2**, the **new wave sets** (Hollow, Metal, Octave, FM, Vowels, Keys), the **additive spectrum** controls (Formant, Focus, Stretch, Comb, Decay, Shimmer), **per-oscillator filter routing**, **envelope loop**, or the second exciter string with its own Excite/Damping.
- There are no **PERC** patches, only 3 BASS, and no init templates.
- Housekeeping: "Distorted" appears twice. Name prefixes ("EP:", "OR:") are applied inconsistently.

## 2. Proposed bank shape

**64 factory slots.** Program change 0–63 already maps to factory patches (`loadPatchFromProgramNumber`), so a 64-patch bank fills that range exactly and every patch can be reached from a MIDI controller.

**No fixed engine split.** Each engine gets at least 8 patches, plus the 4 inits. That fills 36 slots; the other 28 go to whatever sounds best. The counts below are the draft showcase list's numbers, not quotas:

| Engine | Draft | Role |
|---|---|---|
| BLEP | 22 | Bread and butter: basses, brass, leads, pads, keys. The successor to the old "Basic analog" sounds |
| Wavetable | 14 | At least one showcase per wave set, plus morphing patches |
| Additive | 12 | Organs, bells, choirs, spectral motion |
| Exciter | 12 | Plucked, struck and hybrid sounds |
| Init | 4 | `Init BLEP` / `Init Wavetable` / `Init Additive` / `Init Exciter`: neutral starting points |

**Tags replace categories** (see section 2a). Each *Type* tag should have at least 4 factory patches. The inits carry the `Template` tag.

**House rules for every factory patch** (also checked automatically, see section 4):

- **Mod wheel does something musical.** Velocity matters on every non-pad patch.
- **Plays cleanly with 6 voices on the Pi.** The overload guard must never trip in the audition phrase.
- **Loudness** is within ±2 dB of the bank target. Peak is below the soft-clip knee.
- **Names:** ≤ 16 characters and unique. No engine or category prefix: the browser already groups by category. Rename "EP:"/"OR:" patches accordingly.
- **Notes:** each patch carries a one-line *play hint* (for example "hold, then open the mod wheel") and the feature it shows off.

## 2a. Tags instead of categories (vocabulary agreed 2026-12-02, implemented)

Implemented in `PatchTags.java`, `PresetHandler.java` and `patches.js`. Details that differ from or add to the outline below:

- **Glide threshold:** 20 ms glide time (`PatchTags.GLIDE_MIN_SECONDS`), still to be checked by ear.
- **Hidden chips:** a filter chip is hidden when no patch in the chosen source has that tag. It is dimmed when the other filters leave 0 matches.
- **Type cap:** picking a third Type replaces the second; the primary stays.
- **Previous/next** steps through the filtered list.
- **Lazy migration:** old patches keep `category` in the file until they are saved again.

### Data model

- A patch has `"tags": ["Bass", "Dirty", "Mono"]`. Tags are metadata only, so no parameter migration and no version bump.
- **Loading old patches:** if `tags` is missing, the patch's `category` becomes one tag: POLY → Synth, PAD → Pad, LEAD → Lead, BASS → Bass, KEYS → Keys, VOX → Voice, EFFECTS → FX, PERC → Perc, PLUCKED → Pluck. WHATEVER gives no tag. Saving writes only `tags`. This applies to user patches, `recent.json` and MK2 conversions alike.
- **Parameter facts are derived, never stored.** The server computes them from the patch values after migration, so they can't be wrong, forgotten or stale after an edit:
  - Engine: BLEP / Wavetable / Additive / Exciter from `OSC_MODE`
  - Mono from `OSC_MONO`
  - Glide from `OSC_GLIDE_RATE` > 0 (this glides in poly too, see `OscillatorBase`). The threshold should be checked by ear, because tiny rates are inaudible.

  Rule of thumb: if a parameter decides the tag, it's automatic. If it takes listening to decide, it's manual.
- **Closed vocabulary.** It's defined in one place (Java, sent to the UI with the patch list) and grouped into facets. Free text on the 800×480 touch screen with an on-screen keyboard means typos and drift ("pad", "Pads", "pads!").
- **Primary type:** the first *Type* tag drives the list colour and the sort order, so the browser still looks like today's grouped list.

### Vocabulary

| Facet | Tags | Rule |
|---|---|---|
| **Type**: what it is | Bass, Lead, Pad, Synth, Keys, Organ, Pluck, Bell, Perc, Brass, Strings, Voice, FX, Template | 1–2, first = primary |
| **Character**: how it sounds | Bright, Dark, Warm, Clean, Dirty, Metallic, Airy, Hollow | free |
| **Behaviour**: how it plays | Punchy, Slow, Evolving, Expressive | free |
| **Engine & voice**: automatic | BLEP, Wavetable, Additive, Exciter · Mono · Glide | derived, filter only |

"Expressive" marks patches where the mod wheel, pressure or velocity is the point. Every factory patch uses the mod wheel (house rule), so a plain "Mod Wheel" tag would sit on all of them and tell you nothing.

### Browser

- Top: `All · Factory · User`.
- One chip row for **Type**. A second row (on the Pi behind a "More" chip) for Character, Behaviour and Engine.
- **Logic:** OR inside a facet, AND across facets. "Pad + Keys" shows both; "Pad + Dark" shows dark pads. Each chip shows a count, and chips with 0 matches are dimmed. A "Clear" chip resets everything.
- The filter is remembered per browser (localStorage). It is a view setting, not synth state.
- List: grouped by primary type as today. Each row shows small engine and character marks.

### Save dialog

- Same chips, pre-selected from the loaded patch. Saving a tweaked factory patch keeps its tags.
- One or two Type tags are required; the first is the primary. Character and Behaviour have no limit. The automatic tags (engine, Mono, Glide) are shown but can't be edited; they follow the parameters.
- Always saves to User (unchanged). The "overwrite existing" list shows the primary type instead of the category.

### Code touch points

`PresetHandler` (enum, sort, save, list JSON, `recent.json`), `P.LAST_LOADED_PATCH_CATEGORY`, `Randomizer`, the warm-up in `SynthPiAudioClient`, `patches.js` (list, colours, save form), `fader.html` / `index.html` (save form markup), `fader.css` / `desk.css` (chips), and `convert_mk2_patches.py`.

## 3. Showcase list (draft, for discussion)

> Superseded 2026-12-04 by [BRIEF.md](BRIEF.md): the bank is being rebuilt the "go wild" way. The list below stays for reference.

This is the creative part. Each entry names the feature it exists to demonstrate. ★ marks material from existing patches worth re-voicing. Names are working titles.

### BLEP (22)

| Patch | Cat | Shows off |
|---|---|---|
| Init BLEP | — | Template |
| Fat Saw Stack | POLY | OSC 2 fine detune, chorus, Spread |
| PWM Strings ★ (Fat PWM, String Machine) | PAD | LFO 1 → PW 1 and LFO 2 → PW 2 at different rates |
| Sync Scream ★ (MK2) | LEAD | Hard sync, Mod Env 2 → Pitch 2, mod wheel → sync depth |
| Acid Line | BASS | Mono, glide, LP24 resonance, filter env + drive, velocity → env amount |
| Deep Sub ★ (Deeper) | BASS | Sub −2 oct, square sub, Bass booster |
| Pluck Bass ★ (Pluck Synth Bass) | BASS | Short filter env, keytrack |
| Big Brass ★ | POLY | Filter env with velocity, slow attack swell |
| JuneKeys ★ | KEYS | Classic poly keys, chorus |
| Mellow EP ★ | KEYS | Velocity → filter, tape delay |
| Two Filters Sing ★ | VOX | Parallel BP + BP, Filter 1·2 mix, XY pad |
| Split Personality | POLY | **Per-oscillator routing**: OSC 1 → LP, OSC 2 → HP |
| Ring Bell ★ (Belle Bell) | PERC | Ringmod with non-integer OSC 2 tuning |
| Noise Hat & Snare | PERC | Noise, HP filter, short amp env, velocity |
| Zap Kick | PERC | Pitch via mod env, fast decay |
| Loop Gate | EFFECTS | **Amp env loop** as a rhythmic gate, delay synced by ear |
| S&H Bleeps | EFFECTS | LFO S&H → filter, LFO 2 → LFO 1 rate |
| Theremin ★ (MK2) | LEAD | Glide, vibrato on the mod wheel, pressure → volume |
| Tape Echo Lead ★ (Melodic Delay) | LEAD | Tape delay, Delay Time modulated by LFO 2 |
| Pressure Pad | PAD | Aftertouch → filter and volume, slow LFO 2 drift |
| Satin ★ | PAD | Long release, big reverb |
| Hollow Sweep ★ | PAD | Mod Env 1 loop slowly sweeping the filter |

### Wavetable (14) — one per set, then motion

| Patch | Cat | Shows off |
|---|---|---|
| Init Wavetable | — | Template |
| Gap Saw Drift | PAD | Gap Saw, wave position slowly moved by LFO 2 |
| Hollow Clarinet | LEAD | Hollow (odd-only), breath via pressure → filter |
| Metal Mallets | PERC | Metal set, Mod Env → Wave (bright strike, dark tail) |
| Octave Organ | KEYS | Octave set, Wave on the mod wheel like drawbars |
| FM Tine Piano | KEYS | FM set, velocity → wave (harder = more bark) |
| Talking Vowels | VOX | Vowels set, Mod Env 2 → Wave walks u-o-a-e-i |
| Clavinet-ish | KEYS | Keys set, short env, BP filter |
| Vowel × Metal | EFFECTS | Cross-set: OSC 1 Vowels, OSC 2 Metal, ringmod |
| Wave Sequencer | POLY | Looping mod env → Wave (rhythmic timbre steps) |
| Spacy Fours ★ | POLY | Re-voiced old favourite on a new set |
| Scary Organ Pad ★ | PAD | Keys set (already re-pointed) |
| Octave Bass | BASS | Octave set, no fundamental → punchy on small speakers |
| Alien Radio ★ | VOX | FM + Vowels, S&H on wave |

### Additive (12)

| Patch | Cat | Shows off |
|---|---|---|
| Init Additive | — | Template |
| Drawbar Organ ★ (Little Jimmy) | KEYS | Odd/Even plus Bright as drawbars, LFO 2 as slow rotary |
| Gamelan | PERC | **Stretch** (inharmonic), spectral Decay |
| Choir Formant | VOX | **Formant** + Focus, mod wheel moves the vowel |
| Comb Phaser Pad | PAD | LFO → **Comb** (moving notches) |
| Glass Shimmer | PAD | **Shimmer** + Decay |
| Spectral Pluck | PLUCKED | Fast spectral Decay → plucked without a filter |
| Additive Flute | LEAD | Odd-heavy, a touch of noise, breath on pressure |
| Stretched Piano | KEYS | Slight Stretch, spectral Decay, velocity → Bright |
| Bell Tower | PERC | Stretch + Comb, long reverb |
| Formant Bass | BASS | Low Formant focus, keytrack |
| Spectrum Sweep | EFFECTS | Every spectrum control on the matrix: a demo patch |

### Exciter (12)

| Patch | Cat | Shows off |
|---|---|---|
| Init Exciter | — | Template |
| Nylon Guitar | PLUCKED | Damping, Position mid |
| Twelve String ★ (Steely Strings) | PLUCKED | **String 2 an octave up with its own Excite/Damping** |
| Harp | PLUCKED | Long Decay, soft excite, reverb |
| Koto | PLUCKED | Position near the bridge, slight pitch env |
| Muted Bass ★ (Bass Guitar) | BASS | High damping, short decay |
| Power Chord ★ (Distorted 5th Guitar) | PLUCKED | String 2 a fifth up, overdrive |
| Wah Guitar ★ | PLUCKED | Mod wheel → BP filter |
| Kalimba | PERC | High damping, short Decay, Position |
| Bowed Cello ★ (Synthetic Cello) | POLY | LFO → Excite for sustained "bowing" |
| Resonant String ★ | EFFECTS | SVF resonance on a string (check: SVF res 1 now decays) |
| Sitar Buzz | PLUCKED | Position + drive + BP |

That's 60 showcase patches plus 4 inits. Swap freely: only the minimum of 8 per engine and the house rules are fixed.

## 4. Process: a repeatable pipeline

### 4.1 Source of truth: one file per patch

```
patches/
  factory/          # the bank: one JSON per patch, the only thing edited by hand
    blep-acid-line.json
    ...
  archive/          # read-only snapshots of everything listed in section 1 (see archive/README.md)
  PLAN.md           # this file
  inventory.md
```

Each patch file holds the normal patch JSON plus metadata the synth ignores: `engine`, `hint`, `showcases`, `origin` (for example "MK2 factory: Sole Saw"), `status` (`sketch` / `voiced` / `approved`) and optionally `slot`. Store **all** parameters, not only the ones that differ from defaults, so a later change to a default can't silently alter a patch.

`factory-patches.json` becomes a **generated** file, assembled from `patches/factory/*.json` by `tools/patches.py build` (no Maven change needed). Diffs and reviews then happen per patch.

### 4.2 Tooling (`tools/patches.py`, built 2026-12-02)

Usage is in the script's header (`tools/patches.py -h`). Java helpers in `de.privatepublic.pi.synth.tools`, run from the boxed jar (locally or on the Pi):

| Command | What it does |
|---|---|
| `pull mac\|pi\|pool\|FILE "Name" [--slot N] [--as NAME]` | Copies a user patch into `patches/factory/` (first free slot unless given), migrated to the current format by `PatchMigrate` (all parameters written). Pulling a name again updates the sound and keeps slot, hint, showcases, origin and status. This is the voicing loop: tweak on the synth, save as user patch, pull |
| `list` | The bank by slot, with status and tags |
| `build [--release]` | Assembles the bank in slot order into `target/factory-draft.json`; `--release` writes `src/main/resources/factory-patches.json` and requires every patch `approved` |
| `check [--render] [--pi]` | Runs the gate below; non-zero exit on failure |
| `report [--file LIST] [--pi] [--wav] [--name N]` | `PatchReport`: renders a fixed phrase (line, low note, held chord, high run, tail) at 6 voices and prints RMS, chord RMS, peak, tail length, load and which wheel / velocity / pressure routings exist. Renders are repeatable (seeded noise, drift and shimmer, `util.Seeds`; live playing stays unseeded). `--wav` writes the renders to `target/wav/` |
| `audition [--render] [--serve]` | Candidate pool, port of the old wavetable patches, renders and the triage sheet (below) |
| `stage mac\|pi` / `unstage mac\|pi` | Copies the draft bank to `~/synthpi/factory-patches.json` on that machine, a **factory override**: while it exists the synth uses it instead of the bundled bank (logged, picked up on the next list or load, no restart) |

Program change 0–63 loads the factory patch with that `slot` (falls back to list position for banks without slots; an empty slot is logged and ignored).

**AI drafts** (a second approach, next to the triage): `patches/ai/recipes.py` holds 60 patches designed by Claude from the engine code, one per showcase entry of section 3 plus a few extras, written in musical units (Hz, ms, semitones, depths). `tools/ai_patches.py` turns them into `patches/ai/ai-patches.json`: it fills in the defaults, renders each patch, and sets the master volume (then the oscillator gain) until the phrase sits at −22 dB RMS with the peak below 0.95. Each draft carries tags, a play hint and what it shows off. The audition pool includes them as the source "AI draft". `patches/ai/param-reference.md` is the parameter reference the recipes are based on. They were designed without listening: the renders were only checked for level, pitch and Pi load.

**"Go wild" pilot** (2026-12-04): the drafts came out competent but tame (15 rework, no keep). The bank work is being rethought: the triage verdicts become hints, and the bank should lean to space, dirt, motion and strange sounds with only a few standards. As a pilot, `patches/ai/wild.py` holds 12 patches, three per territory, using the engine's extremes (audio-rate LFO FM, ring mod at odd ratios, looping envelopes out of step, S&H on vowels and sync, Shape on every wave, huge digital and tape spaces), with the wheel always pushing a patch further. `tools/ai_patches.py --set wild` builds `patches/ai/wild-patches.json`; the pool shows it as the source "AI wild". Compared with the drafts on the held chord of the test phrase, they have twice the brightness movement and more than twice the stereo width. All of them are under the Pi budget (heaviest 58 %).

`audition [--render] [--serve]` is the triage step (phase 4). It builds a **candidate pool** (`target/audition/pool.json`) from the archive and the AI drafts: AI draft (60), old factory (61), the two 2016-only EPs, Mac user (18), Pi user (36) and MK2 factory (66, through `convert_mk2_patches.py`), all migrated to v4. Every candidate has a stable id (`fac-34-distorted`), because names repeat across sources. Wavetable patches saved before 7d8ebdb (the old five wave sets) are ported:

- **To BLEP** when every oscillator that is heard used "Basic analog" (35 patches). Its frames were sine, triangle, saw, square and pulses of 25 %, 12.5 % and 1.6 %. Positions below the square round to sine, triangle or saw. From the square on, it becomes the BLEP pulse with an interpolated width (1.6 % clamps to 5 %), and wave sweeps become pulse-width sweeps of the same size. A sweep on sine, triangle or saw can't be carried over and is noted.
- **Otherwise it stays wavetable** with the old sets mapped to the closest new ones (23 patches): Overtones → Hollow, Strings → Gap Saw, Keyboards → Keys, Voices → Vowels, Basic analog → Gap Saw.
- Old additive patches are flagged for rebuilding by ear (4).

Every candidate is rendered (`PatchReport`, AAC via `afconvert`, ~45 MB). `--serve` opens the sheet (`tools/audition.html`, served locally). It has a player with level matching and keyboard shortcuts (↑↓, Space, 1/2/3 keep/rework/drop, N note, S send). Filters cover source, engine, verdict and text. **Send to synth** loads a candidate's parameters into a running synth (this Mac or the Pi) over its websocket, so you can play it with your own keyboard; nothing is saved there. Decisions and notes go to `patches/triage.json` (committed, keyed by id). Keepers come into the bank with `pull pool <id> --slot N`.

### 4.3 Gate (`check`)

- Format version = `CURRENT_PATCH_VERSION`. Unique names of ≤ 16 characters and unique slots 0–63. Tags from the vocabulary, 1–2 types. Valid status.
- Loudness within ±2 dB of the target (default: the bank median, `--target` to fix it). Peak below the soft-clip knee.
- Mod wheel row is not all zero. Velocity is used (non-pad patches).
- Pi budget (`check --render --pi`): load in the 6-voice render stays below 65%. It is measured next to the running synth, so it reads high; this leaves headroom under the guard's 85%.
- Release tail < 8 s (no endless SVF ring).
- At least 8 patches per engine (warn only); engine and type counts are printed.

### 4.4 Phases

1. **Snapshot** (done 2026-12-02). Every source from section 1 is in `patches/archive/`. Nothing can be lost now, and the backups on the Mac and Pi can be cleaned up whenever you like.
2. **Engine freeze (decided 2026-12-02, in force now).** No DSP change that alters existing sounds goes in until the bank ships. Changes that don't alter the sound (performance, crash fixes) are fine. If a sound change is unavoidable, bump the patch version and migrate.
3. **Tooling** (done 2026-12-02): `pull`, `list`, `build`, `check`, `report`, `stage`, the factory override and `audition`, tested on the Mac and the Pi.
4. **Port and triage** (port and sheet built 2026-12-02, listening is next: `tools/patches.py audition --serve`). First, a script ports the old factory wavetable patches that were voiced on the removed "Basic analog" set to BLEP: it maps the wave position to BLEP's waves and carries over filter, envelope, modulation and FX settings. The 10 exciter patches load through the existing v4 migration, and the 3 additive ones are rebuilt by ear (the redesign broke them). Then render an audition sheet for all ~180 candidates: 61 old factory (ported), 35 Pi, 18 Mac, and the 66 MK2 factory patches run through `convert_mk2_patches.py`. The converter predates the drive fix and filter unification, so expect re-voicing anyway. Mark each one keep / rework / drop, and map the keepers onto the showcase list.
5. **Voicing in waves.** First the 4 inits (they set the bank's level and character), then one engine per wave. Do the final level pass and Pi listen at the end of each wave.
6. **Release.** Build, run the gate, play every patch on the Pi with the announced A/B routine, commit and deploy. The original 2016 bank stays in `archive/` unchanged.
7. **User data cleanup** (separate, after release). Merge the remaining Mac and Pi user keepers into one personal bank that both machines use. Remove `.before-drive-fix` and similar copies.

## 5. Quick wins worth considering alongside

- **Patch notes** (`hint`) shown in the browser when a patch is selected.
- **Stable slots.** Ids are currently positions in the category-sorted list, so adding one patch shifts every later program number. An explicit `slot` keeps MIDI program changes stable across releases.

## 6. Decisions (all made 2026-12-02)

| # | Topic | Decision |
|---|---|---|
| 1 | Bank size | **Decided:** 64, matching program change 0–63 |
| 2 | Engine split | **Decided:** no fixed split; at least 8 per engine, plus 4 inits |
| 3 | Old 2016 bank | **Decided:** script-port the old analog-set wavetable patches to BLEP, then triage and fix them by ear |
| 4 | Categories | **Decided:** tags (section 2a). 14 types incl. Synth, only Type capped (1–2), Engine/Mono/Glide automatic |
| 5 | Program order | **Decided:** fixed `slot` per factory patch, grouped by primary type, stable across releases |
| 6 | Engine freeze | **Decided:** freeze now; no sound-changing DSP work until the bank ships |
| 7 | Where to voice | **Decided:** on the Mac UI, with a Pi listen and load check after each batch |
