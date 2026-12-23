# Factory bank brief

> **History (2026-12-04):** the rebuild is done and the triage is archived in `triage-2026-12-04.zip` next to this file: `PLAN.md`, `patches/ai/…` and the audition sheet named below are in there. The bank is edited with `tools/patches.py editor` now. The slot table and the house rules below still hold.

Draft, 2026-12-04, for you to edit. It replaces the showcase list in PLAN.md (in the zip) §3 as the plan for what goes into the 64 slots. PLAN.md's decisions still hold (64 slots, tags, a fixed slot per patch grouped by primary type, the house rules, the Pi budget); this brief changes what the bank is *for*.

## Why a restart

The first triage (126 verdicts on old and AI-drafted patches, 2026-12-02) and the AI drafts produced competent, ordinary sounds: the drafts got rework at best, none got keep. The "go wild" pilot (`patches/ai/wild.py`, 12 patches) got 6 keeps on the first listen and 12 of 12 after one round of short notes. So the bank is built the pilot's way. The old verdicts stay as hints: the keeps and the promising reworks are **seeds** below, nothing more.

## Character

A few strong standards, then mostly sounds with space, dirt, motion and strangeness. Each territory gets 12 slots, the 4 inits are the rest:

| Territory | Slots | What it means |
|---|---|---|
| Init | 4 | `Init VA`, `Init Table`, `Init Additive`, `Init Exciter`: neutral starting points, rebuilt last against the bank's level |
| Standards | 12 | The plain, playable version of a classic, plus **one** twist that makes it this synth's. These are what a new owner reaches for first. |
| Space | 12 | Big reverbs and delays as part of the sound, drones, sounds that ring into each other, very long tails. |
| Dirt | 12 | Drive, ring mod, sync, noise, Shape at the edges. **One notch below the extreme** (review notes on Rust Engine and Broken Speaker). |
| Motion | 12 | Sounds that keep moving while a key is held. **Slow and irregular rather than fast and looping** (review note on Grinder): rates that wander, LFOs modulating LFOs, envelopes out of step. |
| Strange | 12 | Inharmonic, broken, uncanny: things no other synth in the room makes. Playable, though: every one has a hint for how to play it. |

## House rules

PLAN.md §2's rules (wheel does something, velocity on everything but pads, 6 voices on the Pi below 65 %, level within ±2 dB, names ≤ 16 characters, a play hint per patch), plus what the pilot review taught:

- **The wheel takes the patch further**, and you can hear it: more brightness, more chaos, faster motion. No polite vibrato-only wheels except on the standards.
- **Dirt a notch below the extreme.** Leave room for the wheel and velocity to push it over.
- **Motion drifts.** Slow, irregular modulation beats fast repetitive loops; a loop needs something that varies it.
- **Effects never swamp a playable lead.** Space belongs to pads, drones and plucks; leads get a little.
- **Instrument names keep their promise.** A patch called piano behaves like one (strike and decay), however wrong it sounds.
- **Check with the wheel at full**, not only at rest: level and Pi load (the additive patches above all).

## Coverage

Counted from the slot list below (inits included in the type count, not in the engine count):

| Engine | Patches | | Type tag | Patches (primary) |
|---|---|---|---|---|
| VA | 23 + init | | Pad | 13 (7) |
| Table | 11 + init | | FX | 10 (7) |
| Additive | 13 + init | | Bass | 8 (7) |
| Exciter | 13 + init | | Lead | 8 (4) |
| | | | Pluck | 7 (4) |
| | | | Synth | 6 (4) |
| | | | Keys | 7 (6) |
| | | | Bell | 5 (4) |
| | | | Organ | 4 (4) |
| | | | Perc | 5 (2) |
| | | | Template | 4 (4) |
| | | | Brass | 4 (4) |
| | | | Strings | 3 (3) |
| | | | Voice | 4 (4) |

Every engine has at least 8 (PLAN.md's floor), every type at least 4 except Strings (3 since Singing Saw left the exciter; one Strings idea still to find). VA leads because the standards lean on it.

## Slot list

One idea per slot. **Status:** *pilot* = done and kept, *batch N* = built in that batch, *seed* = an old keeper to re-voice, *new* = to design, *redo* = rebuild at the end. Seeds are pool ids (`tools/patches.py audition`); a seed is a starting point to mine, not a patch to port. Slot numbers are assigned when the bank is complete, grouped by primary type (PLAN.md decision 5); the first type tag is the primary one.

### Init

| Name | Engine | Types | Idea | Seed | Status |
|---|---|---|---|---|---|
| Init VA | VA | Template | neutral starting point |  | inits |
| Init Table | Table | Template | neutral starting point |  | inits |
| Init Additive | Additive | Template | neutral starting point |  | inits |
| Init Exciter | Exciter | Template | neutral starting point |  | inits |

### Standards

| Name | Engine | Types | Idea | Seed | Status |
|---|---|---|---|---|---|
| Dented Bell | VA | Bell, Synth | ring-mod sine bell with a long echo | mk2-05 dented-bell (keep) | batch 1 |
| Tremopad | VA | Pad | lush tremolo pad, heavy chorus | mk2-39 tremopad (keep) | batch 1 |
| Low Saw Bass | VA | Bass | mono saw + sub, plucky ladder. Twist: velocity opens the double saw (Shape) | mac-00 pluck-synth-bass | batch 1 |
| Solo Lead | VA | Lead | glide saw/pulse lead. Twist: pressure and wheel push it into sync growl | fac-15 classic-sync, mk2-58 sync-scream | batch 1 |
| Brass Section | VA | Brass | filter-env brass, velocity bite, slight scoop. Twist: wheel = growl | fac-42 analog-brass-section, pi-27 big-brass | batch 1 |
| String Machine | VA | Strings, Pad | 70s divide-down strings (Solina, Eminent): 4' saw + 8' saw from its Sub, high-passed, full Ensemble (re-voiced 2026-12-24) | fac-31 string-machine, mk2-37 string-phase | batch 1 |
| Stage Tines | VA | Keys | Mk1-style tine e-piano (wish): sine bent by velocity (the bark), a tine ping. Twist: tremolo on the wheel | mac-03 ep-strong, pi-08 mellow-ep, ai-27 | batch 1 |
| Upright Piano | Exciter | Keys | an upright that tries hard and slightly fails (wish): two strings per note, a damper. Twist: the wheel is the felt | ai-44 stretched-piano | batch 1 |
| Jazz Organ | VA | Organ | jazz drawbars 16' 5 1/3' 8' (wish), key click. Twist: two fake rotors, the wheel speeds them up | ai-37 | batch 1 |
| Marimba | Additive | Perc, Bell | wooden mallet, partial decay. Twist: wheel stretches it into gamelan | ai-38 gamelan | batch 1 |
| Finger Bass | Exciter | Bass, Pluck | plucked string bass, velocity = brightness. Twist: the wheel opens the tone | ai-54 muted-bass | batch 1 |
| Steel Guitar | Exciter | Pluck | bright steel strings, strummed. Twist: wheel = slide up | fac-39 steely-strings, ai-50 | batch 1 |

### Space

| Name | Engine | Types | Idea | Seed | Status |
|---|---|---|---|---|---|
| Cathedral Ghost | Additive | Voice, Pad | additive formants a fifth apart drifting against each other, huge digital space | `patches/ai/wild.py` | pilot |
| Frozen Lake | Exciter | FX, Pad | exciter strings that never stop ringing, tape echo with wow, a wall of reverb | `patches/ai/wild.py` | pilot |
| Event Horizon | VA | Pad, Bass | double saw (Shape) phasing under an LFO, a resonant ladder swept over a minute | `patches/ai/wild.py` | pilot |
| Deep Sky | VA | Pad | detuned pulses an octave down, 40 Hz LFO shimmer on the width, endless tail | pi-12 deep-sky, mk2-32 phalanx | batch 3 |
| Ice Cave | Table | Pad | glass set scanned slowly, ping-pong delay into a cold reverb | fac-23/mac-06 icy-plain, mac-11 spacy-fours | batch 2 |
| Starfield | Exciter | Bell, Pluck | noise-excited high strings, sparkles that hang in the reverb |  | batch 2 |
| Whale Song | Additive | Voice, FX | mono formant voice, long glide, slow pitch drift, ocean-sized reverb |  | batch 2 |
| Tape Memory | Table | Keys | keys set into a tape echo whose time wanders; feedback near the edge |  | batch 2 |
| Bowed Glass | Exciter | Strings, Pad | strings that never decay, slow swell, a high glassy damping |  | batch 2 |
| Aurora | Additive | Pad | bright shimmering partials, slow comb sweep, wide |  | batch 2 |
| Otherworldly | VA | Synth | sine fifths, ring, a ladder at the edge of oscillation, deep delay | pi-31 otherworldly | batch 3 |
| Distant Horns | VA | Brass, Pad | slow brass swells far away in the hall | pi-27 big-brass | batch 3 |

### Dirt

| Name | Engine | Types | Idea | Seed | Status |
|---|---|---|---|---|---|
| Rust Engine | VA | Bass, Lead | ring mod at a non-integer ratio, overdriven ladder, octave zap | `patches/ai/wild.py` | pilot |
| Broken Speaker | Table | Keys, Perc | LFO 1 at audio rate as FM, its depth from a velocity envelope; band-pass and drive | `patches/ai/wild.py` | pilot |
| Grinder | VA | Lead | hard sync swept by a looping envelope, S&H on the double saw, drive into overdrive | `patches/ai/wild.py` | pilot |
| Fuzz Organ | Additive | Organ | odd-only drawbars into the overdrive, wheel = rotary |  | batch 3 |
| Ring Bass | Table | Bass | low Sync against Bits, ring mod on velocity, drive |  | batch 3 |
| Fuzz Guitar | Exciter | Pluck, Lead | power-chord strings into overdrive, wheel = wah | fac-34 distorted, fac-35 distorted-5th, fac-41 wah-guitar-dist | batch 3 |
| Squelch | VA | Bass, Lead | resonant ladder, looping filter env, glide | mk2-20 squelchy-bubbles, mk2-06 dirty-resonance | batch 3 |
| Electric Mayhem | VA | FX | S&H pulses two octaves down, drive | pi-01 electric-mayhem | batch 4 |
| Gritty Brass | Table | Brass | low-Sync brass, a touch of audio-rate FM on velocity |  | batch 3 |
| Junk Drums | Exciter | Perc | noise-excited, short damped strings with ring mod: scrap-metal kit across the keys | mac-08 scary-strange-noise | batch 3 |
| Grind Pad | Additive | Pad | comb + odd partials, driven, slow |  | batch 4 |
| Voltage | VA | Bass, Synth | triangle/pulse two octaves down, ring, overdriven | mk2-21 voltage | batch 4 |

### Motion

| Name | Engine | Types | Idea | Seed | Status |
|---|---|---|---|---|---|
| Clockwork Bugs | VA | FX, Perc | looping amp envelope as a clock, S&H on pitch 2 and a screaming band-pass, skewed triangle | `patches/ai/wild.py` | pilot |
| Pulse Garden | Table | Synth, Pad | looping amp and filter envelopes out of step, LFO 2 morphing the vowel tables | `patches/ai/wild.py` | pilot |
| Seasick | Additive | Pad, Keys | free-running per-voice LFO 2 on pitch, LFO 1 warping the partial stretch, tape wow | `patches/ai/wild.py` | pilot |
| Insectoids | VA | FX | sync + S&H band-pass chatter | mk2-61 insectoids-talking (keep) | batch 1 |
| Two-Note Box | Table | Synth, Pluck | looping amp env + square LFO on pitch 2: each key plays its own little riff |  | batch 4 |
| Vortex | VA | FX | screaming high-pass, looping mod env, deep delay | mk2-62 into-da-vortex | batch 4 |
| Tremolo Harp | Exciter | Pluck | harp strings, LFO 2 tremolo drifting in rate, ping-pong | ai-51 harp | batch 4 |
| Breathing Organ | Additive | Organ | odd/even morphing at different rates on the two oscillators |  | batch 4 |
| Wobble Bass | VA | Bass | LFO on the ladder, the wheel sets the wobble speed |  | batch 4 |
| Morse Choir | Additive | Voice | formant choir gated by S&H on the formant per voice |  | batch 4 |
| Spinning Top | Table | FX | wave position under a fast LFO whose rate drifts: a whirring top |  | batch 4 |
| Tidal Strings | Exciter | Strings | sustained strings swelling with a slow LFO on volume | ai-57 bowed-cello | batch 4 |

### Strange

| Name | Engine | Types | Idea | Seed | Status |
|---|---|---|---|---|---|
| Glass Lung | Additive | Bell, FX | stretched and compressed partials, a looping envelope breathing through the comb | `patches/ai/wild.py` | pilot |
| Wrong Piano | Exciter | Keys | two exciter strings a detuned tritone apart, ring mod, S&H excitation per note | `patches/ai/wild.py` | pilot |
| Robot Babble | Table | Voice, Lead | S&H on the vowel tables and a band-pass, glide, pitch scoop | `patches/ai/wild.py` | pilot |
| Ghost Harmonium | Table | Organ | reeds a hair apart beating slowly, hollow |  | batch 2 |
| DTMF | VA | Lead, FX | sine/tri ring through a ringing band-pass | mk2-54 dtmf | batch 3 |
| Something Broken | VA | Synth | S&H chatter on a ring-modded sine | mk2-18 something-broken | batch 3 |
| Prepared Harp | Exciter | Pluck, Perc | muted thunks and buzzes from extreme pluck points |  | batch 2 |
| Underwater Piano | Table | Keys | keys set, slow low-pass sweep, pitch wobble, deep chorus |  | batch 2 |
| Singing Saw | Additive | Lead | an almost pure sine, mono glide, eerie vibrato (additive: legato re-plucks the exciter string, which clicks) |  | batch 2 |
| Alien Brass | Additive | Brass | brass envelope on odd/even with inharmonic stretch |  | batch 2 |
| Sunken Bells | Exciter | Bell | bells sinking in pitch under a dark delay |  | batch 2 |
| Spectral Ghost | Additive | FX | partials scattered by shimmer and decay, whispering |  | batch 3 |

## Process

1. **You edit this brief**: strike ideas, add your own, move slots between territories. Names are working titles.
2. **Batches of 12**, mixed across territories, as recipes in `patches/ai/` (the pilot's tooling: `tools/ai_patches.py`, levelled, Pi-checked with the wheel at rest and at full). For ideas where the right amount is unclear, I write two or three variants from tame to wild and you pick.
3. **You listen** in the audition sheet and on the synth: keep / rework / drop plus a word. One round of reworks, then the keeps go into `patches/factory/` (`tools/patches.py pull`).
4. **The four inits last**, then slots are numbered, the gate runs and the bank is staged on the Pi for a full listen.

Order of batches: the seeds and the standards first (they set the bank's reference level and the house sound), then Space and Strange, then Dirt and Motion.

## Decisions (review of this brief, 2026-12-04)

- **Engine freeze:** "We'll stay at this engine for now. No more feature creep." The engine is frozen from batch 1 on.
- **Standards:** 12 are enough, "could even be less, cause standards are just common ground to start on."
- **Wishes,** built in batch 1: "One decent rhodes mk1 like e-piano. one upright piano sound, that desperately tries to sound like one, but slightly can fail. a decent jimmy smith like hammond organ (mostly lower drawbars) with fake rotary effect." They replace the standards Tine Piano, Vox Organ and Drawbar Organ (Stage Tines, Upright Piano, Jazz Organ).

## Batches

- **Batch 1** (2026-12-04, `patches/ai/batch1.py`, pool source "Bank batch 1"): the three seeds and the ten other standards. The seeds keep their sound and only get the bank's level and velocity (Insectoids also a wheel: its old one did next to nothing). Pi 3B at most 55 %.
  - Review 1: 5 keep (the seeds, Low Saw Bass, Brass Section), 8 rework, all reworked: Solo Lead less delay and grit; String Machine less phasing; Stage Tines mellower (gentler bark, tine ping an octave lower and quieter, darker); Upright Piano softer hammer and strings that ring on when held; Jazz Organ a much quieter key click; Marimba's wheel now brightens as well as stretches (at Bright .3 there was little to stretch); Finger Bass mellow with more fundamental; Steel Guitar rings longer.
  - Review 2: 11 keep. Upright Piano got bass boost and a little drive.
  - Review 3: 12 keep. Steel Guitar turns duller after the pluck (damping, a closing filter). Upright Piano "still sounds more like a guitar, not hammered": two takes, A (noise hammer, a short and a long string decay, a hammer flash on the filter, a knock) and B (felt hammer on damped strings, darker, honky-tonk detune), to pick one.
  - Review 4: all kept, B as the Upright Piano (A dropped).
- **Batch 2** (2026-12-04, `patches/ai/batch2.py`, pool source "Bank batch 2"): the twelve new Space and Strange ideas for the three engines short of their 8 (4 Table, 3 Additive, 5 Exciter). The VA and seed ideas of Space and Strange follow in batch 3 with Dirt and Motion. Every wheel takes the patch further (faster drift, brighter, deeper, the second string in). Pi 3B at most 55 % (Aurora; it lost its second filter for that), wheel at full included; Underwater Piano and Prepared Harp trim their level on the wheel. Prepared Harp is a peak-limited pluck (−26.8 dB), like the batch 1 plucks.
  - Review 1: 5 keep (Ice Cave, Starfield, Bowed Glass, Underwater Piano, Alien Brass), 7 rework, and "in almost all cases the wheel is too subtle". Every wheel got stronger, most with two or three targets (checked by rendering at rest and at full: spectra now differ by 6–34 dB, or the wheel moves pitch, drift or vibrato), levels kept within about 3 dB. Softer echoes on Tape Memory, Prepared Harp and Sunken Bells; Whale Song closes as a note is held; Aurora dawns from dull; Ghost Harmonium lost its low end (high-pass at 250 Hz); Singing Saw clicked on legato notes (mono legato re-plucks the exciter's string: engine behaviour, frozen), so it is now an additive near-sine.
  - Review 2: all 12 keep.
- **Batch 3** (2026-12-04, `patches/ai/batch3.py`, pool source "Bank batch 3"): the rest of Space and Strange (Deep Sky, Otherworldly, Distant Horns, DTMF, Something Broken from their seeds' ideas, not ported; Spectral Ghost) and the first six of Dirt (Fuzz Organ, Ring Bass, Fuzz Guitar, Squelch, Gritty Brass, Junk Drums). Every wheel has two to four targets and changes the spectrum by 7–29 dB at full (Fuzz Organ's is the rotor speed); the level at full wheel stays within about 2.5 dB (wheel → volume trims where a wheel opened or closed a filter a lot). Pi 3B at most 59 % (Distant Horns), wheel at full included. Junk Drums is a peak-limited percussion patch (−29.3 dB); in the exciter, ring mode multiplies two short strings into near silence, so it uses a detuned tritone instead.
  - Review 1: 11 keep, Spectral Ghost rework ("softer noise": breath noise down to a third, less on the wheel). Review 2: keep.
- **Batch 4** (2026-12-04, `patches/ai/batch4.py`, pool source "Bank batch 4"): the rest of Dirt (Electric Mayhem, Grind Pad, Voltage) and all eight of Motion (Two-Note Box, Vortex, Tremolo Harp, Breathing Organ, Wobble Bass, Morse Choir, Spinning Top, Tidal Strings). Every loop has something slower varying it (a drifting LFO rate, a second LFO out of step). Wheels: 7–20 dB of spectral change at full, or speed and depth of the motion (Wobble Bass, Tremolo Harp); levels at full wheel within about 2 dB. Pi 3B at most 59 % (Grind Pad), wheel at full included; the first patches of a Pi run can read 15–30 points high (Otherworldly, Grind Pad), so a high reading gets re-measured on its own. Tremolo Harp is a peak-limited pluck (−28 dB).
  - Review 1: 9 keep, 2 rework. Tremolo Harp "should not sound like played with a pick": sine-like excitation nearer the middle of the string, an 8 ms attack, darker (now −24.5 dB). Morse Choir "should sound more vocal": now real formant synthesis, a shimmering additive source through two fixed band-passes in parallel (F1 700 Hz, F2 1150 Hz, an "ah", no key tracking so the formants stay put), the S&H pushing F1 and F2 in opposite directions (vowel changes); the additive formant control follows the pitch, so it could not do this.
  - Review 2: Tremolo Harp keep. Morse Choir: "the s&h modulation produces clicks" (an artifact: the engine's S&H steps unsmoothed, so a step on the level or on a resonant filter clicks). Two takes: A keeps S&H on the formants only, smaller steps, less resonance, none on the level; B glides the formants with a triangle per voice at a drifting rate (no steps, cannot click).
  - Review 3: B dropped. A: "chatting should start without wheel up ... should be duller with wheel down": the S&H at full amount and deeper (F1 ×0.6–1.4, F2 the other way) at rest, a duller source (Bright .5), the wheel speeds the chatter and brightens it (centroid 1045 → 2424 Hz). Review 4: A kept, in the bank as Morse Choir.
- **Inits** (2026-12-04, `patches/ai/inits.py`, pool source "Bank inits"): Init VA, Init Table, Init Additive, Init Exciter. One oscillator (OSC 2 at mix 0, paused), filter 1 on and open at 12 kHz with no envelope, a plain envelope (full sustain), velocity on, no effects; the wheel is a gentle vibrato (0.25 semitones), the only polite wheel in the bank. Levelled to the bank: −22 dB, Init Exciter −25.2 dB (a pluck; a soft sine/saw burst a fifth along the string). Pi 3B 25–33 %, wheel at full included.
  - Review 1: Init VA, Init Table, Init Exciter keep (slots 60–62). Init Additive "should be more additive sounding initially": as a saw it was the VA init again; now rounder (Bright .45), odd partials favoured (Odd/Even −.5, the 2nd and 4th harmonic 11–16 dB under the VA saw's) and a touch of shimmer (.25). Review 2: Init Additive keep (slot 63). **The bank is complete: 64 voiced patches.**

## In the bank

2026-12-04: the 12 pilot, 13 batch 1, 12 batch 2, 12 batch 3 and 11 batch 4 keepers and the 4 inits are in `patches/factory/`: all 64 slots, status *voiced*.

**Slots (final, 2026-12-04)**, the MIDI program numbers: grouped by primary type in the tag vocabulary's order, each group opening with its standard, then by territory (Space, Dirt, Motion, Strange), the inits last so program 0 is a real sound.

| Slots | Type | Patches |
|---|---|---|
| 0–6 | Bass | Low Saw Bass, Finger Bass, Rust Engine, Ring Bass, Squelch, Voltage, Wobble Bass |
| 7–10 | Lead | Solo Lead, Grinder, DTMF, Singing Saw |
| 11–17 | Pad | Tremopad, Event Horizon, Deep Sky, Ice Cave, Aurora, Grind Pad, Seasick |
| 18–21 | Synth | Otherworldly, Pulse Garden, Two-Note Box, Something Broken |
| 22–27 | Keys | Stage Tines, Upright Piano, Tape Memory, Broken Speaker, Wrong Piano, Underwater Piano |
| 28–31 | Organ | Jazz Organ, Fuzz Organ, Breathing Organ, Ghost Harmonium |
| 32–35 | Pluck | Steel Guitar, Fuzz Guitar, Tremolo Harp, Prepared Harp |
| 36–39 | Bell | Dented Bell, Starfield, Glass Lung, Sunken Bells |
| 40–41 | Perc | Marimba, Junk Drums |
| 42–45 | Brass | Brass Section, Distant Horns, Gritty Brass, Alien Brass |
| 46–48 | Strings | String Machine, Bowed Glass, Tidal Strings |
| 49–52 | Voice | Cathedral Ghost, Whale Song, Morse Choir, Robot Babble |
| 53–59 | FX | Frozen Lake, Electric Mayhem, Clockwork Bugs, Insectoids, Vortex, Spinning Top, Spectral Ghost |
| 60–63 | Template | Init VA, Init Table, Init Additive, Init Exciter (moved to 112–115 on 2026-12-12 with Init FM at 116, [BANKING.md](BANKING.md); 60–64 are free) |
 `tools/patches.py check --render` passes with known warnings: the plucked and struck patches sit 2.5–7 dB below the level target because their attacks hit the peak limit, so a patch below the window with a peak within 2 dB of full scale is a note, not a warning, and the note gives its loudest 400 ms against the bank median (settled 2026-12-04: the nine such patches, Junk Drums and Init Exciter included, read −3.4 to +1.2 dB there, so they are not quiet to the ear; Wrong Piano got +2.6 dB of OSC gain); Pulse Garden stays 2.9 dB under with volume and gain at full and a peak of 0.5 (louder would need drive, which would change the sound); the space pads have long tails and no velocity by design (Cathedral Ghost, Frozen Lake, Event Horizon); String Machine, Jazz Organ, Fuzz Organ, Breathing Organ, Whale Song, Bowed Glass, Ghost Harmonium, Tidal Strings and Vortex have no velocity by design (Whale Song, Otherworldly and Vortex also long tails); Morse Choir has no velocity by design too. Engines: VA 24, Additive 14, Exciter 14, Table 12 (inits included). Strings has 3 (the floor is 4): a fourth would have to replace a patch.
