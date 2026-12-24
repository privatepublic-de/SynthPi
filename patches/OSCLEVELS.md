# Oscillator levels

Built 2026-12-23 as planned here (`OscLevels.java`); "As built" at the end has the measurements and what differs. Level 1 and Level 2 replace OSC 1·2 (`/osc/mix`) and Gain (`/osc/gain`); the crossfade stays as a matrix target.

## Why

- Turning one oscillator up turns the other down. Putting it back takes Gain, which also moves the VA subs and how hard the filters' Drive is hit.
- Since each oscillator has its own engine, their raw loudness differs more, and a level each is the direct way to balance them.
- Mix and Gain are already two values for two levels, so stored sounds convert without loss.

## Parameters

| | Path | Index | Law | Default |
|---|---|---|---|---|
| Level 1 | `/osc/1/level` | 469 | `0.75 · v⁴`, Gain's law | .7336 |
| Level 2 | `/osc/2/level` | 470 | the same | .7336 |

- The default is today's: mix .5 at Gain .8, −10.8 dB below the fader's top.
- Both ramp (`SET_INTERPOLATED`). `PARAM_STORE_SIZE` becomes 471.
- 18 (mix) and 73 (Gain) keep their index for the migrations, without a stored path.
- The label reads dB below the top: `80 · log10(v)`, "Off" at 0 (until 2026-12-25 it said `40 · log10(v)`, half the real dB).
- Noise is unchanged: it never followed the mix or Gain.
- The Exciter's ×4 trim in a mixed pair is applied after the level, as now.

## Crossfade (matrix)

OSC 1·2 keeps its code (3), so stored slots stay as they are. It turns the balance the two levels set. With `a`, `b` the two gains and `t = π/2 · Σ`, Σ limited to just inside ±1:

```
x = max(0, a·cos t − b·sin t)
y = max(0, a·sin t + b·cos t)
k = √(a² + b²) / (√(x² + y²) + 1e-20)      gains: x·k, y·k
```

This is today's equal-power crossfade, written without a branch. Σ must stop short of ±1 (1e-6): at exactly ±1, with one level at zero, both parts vanish and the result is wrong.

New voice targets **Level 1** (28) and **Level 2** (29): the fader plus Σ, limited to 0..1, then the law, before the crossfade. They need two new rows in `ModMatrix`, read once per chunk.

## VA subs

The sub joins after the mix at `Sub · Gain`, so without Gain it needs a level of its own.

- **Law:** `0.75 · v⁴`, the same as the levels, so equal fader positions mean equal gain. Neither oscillator's level moves it.
- **Conversion:** `v = (Sub · Gain⁴)^¼`, exact for the sub one hears.
- **Ring carrier:** OSC 1's sub is also part of the ring carrier, there without Gain. It becomes `min(1, v⁴ / 0.4096)`, which is exact at the default Gain of .8.
- **A slot on Sub** can't convert exactly, since the fader's law changes. No factory patch has one; a user patch might.

## Migration (format 27)

Runs last, since the steps for formats 15 and 19 read the mix:

```
Level 1 = Gain · cos(π/2 · mix)^¼      Level 2 = Gain · sin(π/2 · mix)^¼      (exactly 0 at the mix's ends)
```

Checked in a script with these formulas (not the engine) on all 173 factory patches, with the crossfade moved from −1.5 to +1.5: the largest difference from today is −112 dB relative to Gain. No level goes above the fader's top.

| Factory patches | Count | Result |
|---|---|---|
| All, static levels | 173 | same |
| A slot on OSC 1·2 | 36 | same |
| of these, mix fully on one side | 10 | same; one level reads Off while the slot fades that oscillator in |
| A VA sub | 15 | the sub itself is the same |
| of these, with Ringmod up | 3 | Voltage and Something Broken same; **Tremopad** (Gain .50) gets less sub in its ring: check by ear |

## UI

- **Mix module:** Level 1 and Level 2 on top, Ringmod and Noise below. Still four faders, so neither page needs more room.
- **Colour:** each level takes its engine's (`--engine1`, `--engine2`). The blended cap rules for `/osc/mix` in `fader.css` go.
- **Routing sheet:** Level 1's label lists slots on Level 1 and OSC 1·2, Level 2's those on Level 2 and OSC 1·2, as Semi does with Pitch and Pitch 1.
- **Range marks:** a slot on OSC 1·2 marks both faders (`ModView` repeats the crossfade). This is what explains a level that reads Off but is faded in.
- **Off oscillator:** its level is a ghost, and a slot on it counts as idle.

## MIDI

- **CC 8** (MIDI's Balance) stays a crossfade: it sets both levels at once and keeps their combined power. This is a control without a stored value of its own, so it moves two faders.
- A CC learned on OSC 1·2 becomes that same control.
- A CC learned on Gain is dropped with a log line, as old grid cells were.
- Level 1 and Level 2 can be learned. They get no default CC.

## Everything else that reads the mix or Gain

- `Randomizer`: keep its draws, convert at the end with the migration's formulas. An Off oscillator's partner gets the full level.
- `PatchParts`: the levels are under `/osc/`, so already the OSC part; add 28 and 29 to `OSC_SLOT_TARGETS`.
- `SynthPiAudioClient`: the warm-up's mix ends (`:513`) and the slot tour's targets.
- `FancyParam`, `ModView`, `slots.js`, `layout.js`: names, texts, laws, marks.
- `RandomReport`, `GrainCheck`, `ModalCheck`, `gen_matrix_fixtures.py`: they set or read the mix directly.
- `param-reference.md`, `README.md` (CC table), `CLAUDE.md`.

## Decisions

1. CC 8 stays a crossfade that moves both levels.
2. The VA sub has a level of its own, so it can sound with its oscillator turned down.
3. The labels are dB.

## As built

- **Null test:** the whole bank rendered with `PatchReport --perform` before and after, once migrated on load and once with the bank stored as format 27. 172 of 173 patches differ by −70 dB or less from themselves before, the closest because the first 12 buffers ramp along another curve. Tremopad differs by −29 dB with its level unchanged: less sub in its ring, as expected.
- **Random patches** roll as before (`RandomReport 150 7`: the same table).
- **The cap leaves out "dB"**, which ran into the range mark in the narrow columns; the drag bubble has it. The Sub's level reads in dB too.
- **CC 8** remembers the levels' power while it moves them, since one level alone can't reach the power of two at the top.
- **CC 8 can't be learned again** once it has been given to something else: OSC 1·2 has no control to learn it on. Settings' Controller Assignments brings it back.
- **Off:** in random patches the level of the oscillator that is Off is 0.
