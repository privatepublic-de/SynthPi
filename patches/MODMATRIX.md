# Modulation slots

Design, 2026-12-20. **Phases 1 to 4 are built** (phase 1: ba98e09, 2bec543, e86ca58, the engine core and patch format 23; phase 2: a25daa6, 6bcfc56, a9799b1, 943dbf2, the slot UI; phase 3: 146adf6, 46108ac, the extra targets; phase 4: 58330a4, 3e5e124, Drift and the random patches); where the build departs from this text, "Phase 1 as built" to "Phase 4 as built" at the end say so. The user's decisions are settled and are not reopened here: 12 slots with a via source, global targets from global sources only, the grid replaced by patch format 23 that sounds the same, depth on today's curve, five new sources, the Pi's MTX page as a list of slots, idle slots on another engine's controls, and the fifteen answers in "Decisions" at the end. Everything else is the proposed design.

Line numbers are from 33968f9. Java paths are relative to `src/main/java/de/privatepublic/pi/synth/`, web paths to `src/main/resources/webresources/`.

## Why

- **The grid is mostly empty.** It has 174 depth parameters (9 sources × 21 targets, 15 cells missing). The 115 factory patches use 4 routings at the median and 9 at most (Feedback Brass); together they use 80 of the 174 cells. The Mac's user patches use 0, 0, 3 and 10 (Orchestra Pad).
- **The grid can't reach most engine controls.** Each oscillator gets two "Shape" columns, Wave n and PW n, and every engine squeezes into them: VA reads only PW, Table only Wave, FM Amount and Feedback, West Timbre and Index. Additive's Mod picks (`/osc/n/add/wavedest`, `pwdest`) work around the limit by letting the two columns point at one of six controls.
- **It costs a page of the Pi.** 21 columns are too thin to touch, so the Pi shows them in two halves (`MATRIX.halves`, `layout.js:647`).
- **Every new target is a new column of nine parameters**, and every read site sums nine depths by hand (`P.matrixSum`, `P.java:1005`; the rest inline).

## Slots

A patch has **12 slots**. Each slot is five parameters:

| Field | Path | Stored | Meaning |
|---|---|---|---|
| Source | `/mtx/n/source` | code ÷ 1023 | what moves the target (codes below), 0 = none |
| Target | `/mtx/n/target` | code ÷ 1023 | the control it moves (codes below), 0 = none |
| Depth | `/mtx/n/depth` | 0..1, centre 0.5 | bipolar, quartic as today (`VALXC`) |
| Via | `/mtx/n/via` | code ÷ 1023 | a second source that scales the depth, 0 = none (full depth) |
| Invert | `/mtx/n/invert` | 0 or 1 | the via scales from full to 0 instead of from 0 to full |

- **Indices:** slot n (1–12) at `391 + 5·(n − 1)` for its source, then target, depth, via, invert. Slot 1 is 391–395, slot 12 is 446–450. `PARAM_STORE_SIZE` goes from 391 to 451.
- **Why parameters and not a JSON field:** everything around a patch works on the dense `float[]`: `PresetHandler.migrate` (`:230`), `P.PATCH_BASELINE` and `isPatchModified` (`P.java:186-230`), `keepEditedSound` / `restoreEditedSound` (`PresetHandler:934-1020`), `P.setAllAtBufferStart`, `PatchParts.layer`, `patches.py` and the bank editor, the websocket (`path=value`) and the full update (`ControlMessageDispatcher.updateAllParams`, `:386`). Slots as parameters get all of it for free: a slot edit marks the patch modified, Back restores it, a patch load swaps all 12 slots in one buffer.
- **Codes, not ordinals.** Source, target and via store a fixed code, `round(VAL · 1023)`, never `ordinal / (count − 1)`. Adding a target or source then needs no migration (unlike the engines: formats 18 and 22). Codes are never reused or renumbered; a retired target keeps its number. With 6 decimals in the patch file, `round(v · 1023)` reads back exactly. 1023 leaves room: the code groups below hold 12 engines of 32 targets per oscillator, and 128 global targets.
- **Depth ramps when it is edited.** The 12 depth parameters join `SET_INTERPOLATED` (`P.java:1037`), so a depth change ramps over 12 buffers like Cutoff (today no matrix depth ramps). A patch load does not ramp them: `setAll` and `setAllAtBufferStart` set slot depths at once (both `VAL` and `TARGET_VAL`), as grid depths are set today. Otherwise every load would start from the old patch's depths, and the before/after renders would differ in their first notes (Amp Attack, Amp Time and Excite are sampled at note-on).
- **An empty slot** has target 0. A slot with target 0, source 0 or depth 0.5 does nothing; the UI shows a slot as empty only when its target is 0. Defaults: source 0, target 0, depth 0.5, via 0, invert 0. Two exceptions, for the default CC map (Decision 9): slot 1 defaults to LFO 1 → Cutoff 1 and slot 2 to LFO 1 → Pitch, both at depth 0.5.
- **Two slots on the same source and target add up**, as two grid cells in one column do today.
- **Changing a slot's source, target, via or invert** never steps the sound. The engine keeps the slot's codes as it plays them (`P.SLOT_LIVE_*`). When the stored codes differ, `P.interpolate()` fades the slot's gain to 0 over 6 buffers, takes the new codes, then fades back in over 6 (`P.SLOT_GAIN[12]`). A patch load (`setAll`) takes the codes at once: the switch is silent for a few buffers anyway.
- **One command builds a whole slot:** `/command/slot=<n> <source> <target> <depth> <via> <invert>` (codes, the depth's 0..1 value, 0 or 1) sets the five fields in one buffer, so the UI never plays a half-built slot. Clearing is `/command/slot=<n> 0 0 0.5 0 0`. The fields also take ordinary `path=value` messages (MIDI learn, the fuzzer).
- **The old grid's 174 indices** (the table in "Grid to slots") stay allocated, without a path after phase 2, read only by the format 23 migration, as `ADD_DECAY_V19` (193) and `FM_DECAY_V19` (336) are for format 20. Additive's picks (189–192) go the same way after phase 2 (through phase 1 they stay as the old UI's view state, see the compatibility layer). Nothing reuses those indices.

## Sources

14 sources plus none. The first nine are today's matrix rows, in the same order.

| Code | Source | Scope | Range | Rate | Read from |
|---|---|---|---|---|---|
| 0 | None | — | — | — | a via of 0 means ×1 |
| 1 | LFO 1 | per voice; global twin | −1..1 × its Depth, **as the shape is named** | per sample (`renderBuffer(nframes)`, `AnalogSynthVoice:619`) | `−lfo.bufferedValueAt(i)·MOD_AMOUNT_COMBINED`; global targets: `−LFO.GLOBAL·VAL[MOD_AMOUNT_BASE]` |
| 2 | LFO 2 | per voice; global twin | −1..1 × its Depth, as named | per chunk (`renderBuffer(1)`, `:620`) | `−lfo2.bufferedValueAt(0)·MOD2_AMOUNT_COMBINED`; global: `−LFO.GLOBAL2·VAL[LFO2_AMOUNT_BASE]` |
| 3 | Env 1 | per voice | 0..1 | per sample (`modEnvBuf`) | `modEnvelope` |
| 4 | Env 2 | per voice | 0..1 | per chunk | `env2.outValue` (chunk start at the filters, chunk end at oscillators and noise, as today) |
| 5 | Wheel | global | 0..1 | as it arrives | `P.VAL[MOD_WHEEL]` |
| 6 | Pressure | per voice; global twin | 0..1 | per buffer, smoothed | `AnalogSynthVoice.pressure`: the channel's or its own key's (polyphonic aftertouch), whichever is higher; global targets: `P.PRESSURE_GLOBAL`, the hardest pressed key's |
| 7 | Velocity | per voice | 0..1 | note-on | `noteVelocity` |
| 8 | Key | per voice | −1..1 (±4 oct around A4) | note-on | `keyNorm` (`OscillatorBase:166`) |
| 9 | Turing | per voice with Key, else global | −1..1 | per chunk | `turingOut` / `P.TURING_GLOBAL` (`AnalogSynthVoice:625-627`) |
| 10 | Amp Env | per voice | 0..1 | per chunk (its value at the chunk's start) | `envelope.outValue` |
| 11 | Random | per voice | −1..1, uniform | note-on | new: drawn in `trigger` |
| 12 | LPG (Gate until 2026-12-23) | per voice | 0..1 | per chunk (the previous chunk's end) | `lpgVactrol` (`AnalogSynthVoice:944-976`), run in every Amp mode |
| 13 | Filter Env 1 | per voice | 0..1 | per chunk | `filter1.filterEnv.outValue` (`MultiModeFilter:53`) |
| 14 | Filter Env 2 | per voice | 0..1 | per chunk | `filter2.filterEnv.outValue` |

- **LFO polarity (Decision 1).** The raw LFO output runs upside down against its shape's name: `lfoview.js` turns it over to draw it, and Pitch and Cutoff take `1 − lfo` so they follow the name. From format 23 the LFO sources *are* the named direction (`SIGN[LFO 1] = SIGN[LFO 2] = −1` in the fill, so the raw LFOs and their per-sample buffers stay as they are), and every target adds `source · depth`. +50 on Shape now rises when the shape rises, as it already does on Pitch and Cutoff. The migration flips the old LFO depths on every other target exactly (`v' = 1 − v`), so patches sound the same.
- **Turing** follows its bars: its value is the step as drawn (`turing.js`), positive up. Today Pitch and Cutoff take it as `1 − tm` (against the bars) and every other target as it is, so the migration flips the Turing depths on Pitch and Cutoff instead. A higher bar raises whatever Turing modulates, on every target (Decision 12).
- **Global sources** are Wheel, Pressure, Turing (its global line, `TURING_GLOBAL`, whatever the Key switch says) and the two LFOs through their global twins (`LFO.GLOBAL`, `GLOBAL2`, `LFO.java:129-133`). **A global twin carries its Depth knob alone** (`MOD_AMOUNT_BASE`, `LFO2_AMOUNT_BASE`), never a voice's modulated Depth (Decision 6): today the delay and the Exciter's Excite take whatever `MOD_AMOUNT_COMBINED` the last active voice left, which goes stale in silence and follows that voice's Depth routings. A global target takes only global sources, as its source and as its via.
- **Random** is a new per-voice value, drawn once per note in `AnalogSynthVoice.trigger` (and the pending trigger, `:174-193`) from a `SplittableRandom` with a fixed seed under `Seeds.repeatable()`, the way `TuringMachine` does it. Drawing from the `Seeds` sequence itself would shift every later consumer's seed and change older reports (`TuringMachine:67-70`). Legato keeps the note's value, as it keeps key and velocity (`triggerFreq`, `:534-546`).
- **Gate** runs in every Amp mode (Decision 5): `lpgVactrol` (`AnalogSynthVoice:944`) no longer returns early in VCA. Its vactrol one-pole follows the amp level per sample as in LPG and LP (one multiply-add per sample per voice); only the lowpass coefficient (`exp2` and the Padé `tan`) and the gain are skipped in VCA. So the source always means the same slow-falling level. Voice end still counts the vactrol in LPG mode only (`lpgLevel`, `isActive`, `captureWeight`), so a VCA voice still ends with its envelope.
- **Filter envelopes** are the filters' own ADSRs (params 10–13 and 40–43). Today they reach only their own cutoff, through Env Amount; as sources they reach anything.
- **Amp Env** is read at the start of each chunk, before the envelope's per-sample loop (`:848`), so a slot from Amp Env to Level sees the level one chunk late. That's acceptable for a control-rate source.
- **A chunk** is the voice's 16-frame control block (`P.CONTROL_BUFFER_SIZE`, `AnalogSynth:236-251`); "per chunk" below means once per 16 frames per voice. The FX run once per audio buffer.

### Via

The via scales the slot's depth by its own source's value, read at the chunk's start:

```
depth used = VALXC[depth] · via01
via01 = 1 for none; unipolar sources as they are (0..1);
        bipolar sources (LFO 1, LFO 2, Key, Turing, Random) as (x + 1) / 2
Invert on: via01 → 1 − via01 (none stays 1)
```

- A via only scales: it never flips the sign, and its result stays within the slot's depth. **Invert** (Decision 3) turns the scale round: full depth with the via at 0, none at its top ("more pressure, less vibrato"). With no via, Invert does nothing and the UI greys its switch.
- Branch-free: `via01 = VIA[c] + inv · (VIAINV[c] − VIA[c])`, two per-voice vectors filled at the chunk's start, `VIAINV[0] = 1`. Wheel as via is the main use: "LFO 1 → Pitch, via Wheel" is the classic vibrato on the wheel, today two cells (LFO 1 → Pitch, Wheel → LFO 1 Depth) that also move every other LFO 1 routing.
- A via is control rate even when its source is LFO 1 or Env 1.
- **An LFO as via is its shape, as named, without its Depth knob** (`−bufferedValueAt(0)`, read after `renderBuffer`). So the vias need nothing computed later in the chunk, and an LFO via on an LFO Depth target has no ordering problem: the via is ready before the Depths are.
- A per-voice via on a per-voice target is per voice. On a global target the via must be global (Wheel, Pressure, Turing, the global LFOs).

## Targets

Each target has a code, a law (unit, curve, clamp), a scope (per voice or global) and a read site. The **depth curve** is the same for every target: `VALXC`, quartic and centred, so ±1 at the ends and fine near zero. What differs is what one unit of depth means, which the target's law says, and what the UI shows: per cent of the control's travel, semitones for pitch, octaves for times. Every target adds `source · depth` (Decision 1); where a law multiplies, as Cutoff's LFO factor, it is `1 + Σ`.

Codes are grouped so the engine and the UI can tell a target's kind from its number alone:

| Codes | Group |
|---|---|
| 1–127 | voice targets shared by every engine |
| 128–511 | OSC 1's engine targets: `128 + 32·engine + k`, engine in `P.OscillatorMode` order (VA 0, Table 1, Additive 2, Exciter 3, FM 4, Granular 5, West 6; room for 12) |
| 512–895 | OSC 2's, the same layout from 512 |
| 896–1023 | global targets |

A slot is **idle** when its target belongs to an engine its oscillator doesn't play now: `(code − 128) % 384 / 32 ≠ engine`. Idle slots stay in the patch and play again when the engine comes back.

**Phase** says when a target arrives: 1 with the engine core (everything today's grid reaches), 3 when the whitelist widens. Phase 1 rows give their read sites by line; a phase 3 row names the class or method, and its step pins the lines when it is built.

### Voice targets

| Code | Target | Law | Read today | Phase |
|---|---|---|---|---|
| 1 | Pitch | both oscillators, **exponential** (Decision 2): `f · 2^(4 · Σ)`, 48 semitones at full depth, every source bipolar as it comes; per sample (LFO 1, Env 1), the rest per chunk; shown in semitones, cents below one (`matrix.js` `pitch2Text`); no clamp. Today linear: `f · (1 − lfo1·d − lfo2·d − tm·d + Σ others·d)` | every engine's `processBuffer1st` / `2nd`: `BlepOscillator:757`, `WaveTableOscillator:140`, `AdditiveOscillator:427` (per 32-sample block), `ExciterOscillator:376`, `FmOscillator:346`, `GranularOscillator:459`, `WestOscillator:345` | 1 |
| 27 | Pitch 1 | OSC 1 only, the same law (Decision 8: an ordinary target). The migration also needs it: today a VA OSC 2 takes Pitch All from LFO 1, LFO 2, Turing and Env 1 only (`BlepOscillator:883-884`), every other engine's OSC 2 from all nine sources, so the Env 2, Wheel, Pressure and Key cells of a patch with a VA OSC 2 reach OSC 1 alone | the same sites, OSC 1 | 1 |
| 2 | Pitch 2 | OSC 2 only, the same law. Today LFO 1, LFO 2 and Turing enter unipolar, `(x + 1)/2`; the migration turns that into a bipolar slot plus a shift of OSC 2's Tune (see "Pitch") | the same sites, OSC 2 | 1 |
| 3 | OSC 1·2 | added to the raw mix fader, clamp 0..1, then the equal-power law `P.mixGain`; per chunk | `AnalogSynthVoice:661-681` | 1 |
| 4 | Ringmod | added to `OSC2_AM`, clamp 0..1; LFO 1 and Env 1 per sample; not read by an Exciter OSC 2 (`ExciterOscillator:314`), shown idle there | `BlepOscillator:869`, `WaveTableOscillator:255`, `FmOscillator:251`, `GranularOscillator:377`, `WestOscillator:284`, `AdditiveOscillator:438` | 1 |
| 5 | Noise | `max(0, VALX[noise] + Σ)`; LFO 1 and Env 1 per sample | `AnalogSynthVoice:686-696`, `833-847` | 1 |
| 6, 7 | Cutoff 1, 2 | linear Hz: `(21600·VALX[freq] + 21600·Σ additive) · keytrack · (1 + lfo1·d + lfo2·d + tm·d)` (LFOs as named, so today's `1 − lfo·d` with the same depths; Turing flipped), clamp 20…21600 Hz; per chunk, LFO 1 at the chunk's first sample; the five new sources join the additive (Hz) part | `MultiModeFilter:116-131` | 1 |
| 8, 9 | Reso 1, 2 | added to the raw knob, clamp 0..1; per chunk | `MultiModeFilter:134` | 1 |
| 10 | LFO 1 Depth | added to the linear Depth knob, clamp 0..1, in two stages: first every non-LFO source (`amount1`), then the LFOs, each as `lfo · clamp(stage-one amount)`: LFO 2 with `amount2` as today, LFO 1 on itself (new) with its own `amount1`. Neither stage reads its own result, so nothing is circular | `AnalogSynthVoice:631-658` | 1 |
| 11 | LFO 1 Rate | linear Hz, ±499.97 Hz at full depth, clamp 0.03…500 Hz, not with Sync | `LFO.java:255-284` | 1 |
| 12, 13 | LFO 2 Depth, Rate | as LFO 1's | as above | 1 |
| 14 | Level | the voice's gain: `env · (1 + Σ)`, no clamp; LFO 1 per sample | `AnalogSynthVoice:747-749`, `848-851` | 1 |
| 15 | Amp Attack | `2^(6 · clamp(Σ, −1, 1))` on the Attack time, sampled at note-on | `AnalogSynthVoice:568-576` | 1 |
| 16 | Amp Decay/Release (Amp Time until 2026-12-23) | the same on Decay and Release, at note-on and note-off | as above | 1 |
| 17, 18 | Env Amount 1, 2 | added to the centred quartic amount, clamp −1..1; per chunk | `MultiModeFilter:116-131` | 3 |
| 19, 20 | Drive 1, 2 | added to the knob, clamp 0..1, then `VALX`; per chunk (read per sample today) | `MultiModeFilter:164-167` | 3 |
| 21 | Filter 1·2 | added to the raw fader, clamp 0..1, then `P.mixGain`; per chunk | the `RouteFilters` cases, `AnalogSynthVoice:697-741` | 3 |
| 22 | Spread | added, clamp 0..1; per chunk | `AnalogSynthVoice:746` | 3 |
| 23 | Color | added, clamp 0..1; per chunk (it costs a `pow` per chunk already) | `lpgVactrol`, `AnalogSynthVoice:944-976` | 3 |
| 24 | Response | as Color | as above | 3 |
| 25, 26 | Env 1 / 2 Decay/Release (Time until 2026-12-23) | as target 16, on Env 1 / 2's Decay and Release | `EnvADSR.noteOn` / `noteOff` | 3 |

Not targets: filter Type and On, the routing, Key Follow (note-on), Glide, the envelopes' Sustain (frozen at note-on, `EnvADSR:154`), Polyphony, Mono.

### Oscillator targets

Listed as `+k`; OSC 1's code is `128 + 32·engine + k`, OSC 2's `512 + 32·engine + k` (Additive's Formant on OSC 2: 512 + 64 + 2 = 578). All are per voice.

| Engine | +k | Target | Law | Read today | Phase |
|---|---|---|---|---|---|
| VA | 0 | Shape | added to Width (102 / 103), clamp 0.05–0.95, per sample | `BlepOscillator:762-765`, `891-894` | 1 |
| VA | 1 | Sub | added to the sub's level (104 / 341), clamp 0..1, per chunk | `BlepOscillator:731`, `839` | 3 |
| Table | 0 | Wave | added to the position (2 / 3), clamp 0..1; Wheel and Pressure smoothed 5 ms, Env 2, Key, Velocity, LFO 2 and Turing ramped over the chunk, LFO 1 and Env 1 per sample | `WaveTableOscillator:124-145`, `241-280` | 1 |
| Additive | 0–5 | Bright, Odd/Even, Formant, Focus, Stretch, Comb | added to each control (2/3, 102/103, 181/182, 183/184, 185/186, 187/188), clamp 0..1, per 32-sample block | `AdditiveOscillator:454-466` | 1 |
| Additive | 6 | Shimmer | as above (194 / 368); a change recomputes 24 ratios | `AdditiveOscillator` `hoist` | 3 |
| Exciter | 0 | Excite | centred base (`VALC` of 2 / 195), clamp ±1; **read at note-on only**, from the global LFOs (at their Depth knobs, as for global targets), Turing, Wheel, Velocity, Key and Random; other sources shown idle | `ExciterOscillator:161-167` | 1 |
| Exciter | 1 | Position | added (199 / 200), clamp 0..1, per sample through the 2 ms one-pole | `ExciterOscillator:324-330`, `419` | 1 |
| Exciter | 2 | Damping | added (340 / 196), clamp 0..0.97, per chunk | `ExciterOscillator:233`, `318` | 3 |
| Exciter | 3 | Decay | added (197 / 198), per chunk (a `pow` when it changes, as under bend) | `ExciterOscillator:358-361` | 3 |
| FM | 0 | Amount | added (328 / 329), clamp 0..1, per-chunk part ramped, LFO 1 and Env 1 per sample; the index cap reads Feedback's per-chunk part | `FmOscillator:260-263`, `361-362` | 1 |
| FM | 1 | Feedback | added (330 / 331), as Amount | `FmOscillator:266-268`, `292-296`, `364` | 1 |
| FM | 2 | Fine | added (326 / 327), ±100 cents, per chunk | `FmOscillator` per buffer | 3 |
| FM | 3 | OSC 1 In (OSC 2 only) | added (481), clamp 0..1, .5 = off; per-chunk part ramped, LFO 1 and Env 1 per sample | `FmOscillator.render` | 2026-12-25 |
| Granular | 0 | Position | added (344 / 345), **wraps** (no clamp), at each grain's start | `GranularOscillator:385-389`, `497-499` | 1 |
| Granular | 1 | Width | added (346 / 347), clamp 0..1, at grain start; the per-chunk part sets the gain and cut length | `GranularOscillator:391-409`, `521` | 1 |
| Granular | 2–4 | Density, Movement, Spray | added, clamp 0..1, per chunk (Density costs a `pow` per chunk already) | `GranularOscillator` `render` | 3 |
| West | 0 | Timbre | added (378 / 379), clamp 0..1, ramped, LFO 1 and Env 1 per sample | `WestOscillator:292-296`, `435` | 1 |
| West | 1 | Index | added (374 / 375), as Timbre | `WestOscillator:297-299`, `436` | 1 |
| West | 2, 3 | Symmetry, AM | added (380/381, 382/383), clamp, ramped like Timbre | `WestOscillator` | 3 |

Not targets: anything stepped (VA Wave, the Sub's Divide and Wave, Table's Wave Set, FM Ratio and waves, Granular Window, Root, Key and Once, West Ratio, Mod Wave and the OSC 1 switch), Exciter Contour and the Contours (cached or per note), Tune (applied only at note-on and on bend, `P.detuneCents`).

### Global targets

Global sources only. Read once per audio buffer in `AnalogSynth.process`.

| Code | Target | Law | Read today | Phase |
|---|---|---|---|---|
| 896 | Delay Time | `base · (1 + 0.5·Σ)`, clamp 1 sample…limit; Tape glides (~290 ms), Digital ramps; the LFOs at their Depth knobs alone (Decision 6) | `TapeDelay:64-70`, `DigitalDelay:65-74` | 1 |
| 897 | Delay Feedback | added (81), clamp 0..1 | `DelayBase` | 3 |
| 898 | Delay Mix | added (71), clamp 0..1, then v² | `DelayBase` | 3 |
| 899–902 | Chorus Mix, Rate, Depth, Feedback | added (65, 286, 287, 370), clamp; Rate costs a `pow` per buffer already | `Chorus:128-136`, `242` | 3 |
| 903 | Reverb Amount | added (75), clamp 0..1 | `Freeverb` / `PlateReverb` | 3 |
| 904 | FX Drive (Overdrive until 2026-12-23) | added (29), clamp 0..1 | `DistortionExp:34-38` | 3 |
| 905 | Out Volume | added to the master (23), clamp 0..1, then `VALX` | `AnalogSynth:289-295` | 3 |
| 906–908 | Turing Rate, Chance, Jitter | added (245, 243, 244), clamp 0..1 | `TuringMachine:136`, `176-191` | 3 |

Not targets: the FX types (a swap empties the lines and is silent for some buffers), Pre-delay (an integer jump: it clicks), Reverb Size, Damping and Width (each change runs `updateSettings` through `P.setDirectly`, `P.java:2087-2099`; they need a per-buffer path of their own first, so they wait), Turing Length and Lag, the Sync switches.

## Engine

### The depth table

Read sites keep their formulas. What changes is where a depth comes from: today `P.VALXC[P.MOD_ENV2_FILTER_AMOUNT]`, from now on `d[CUTOFF_1][ENV2]`, a per-voice table that the slots fill each chunk.

- **Per voice** (`AnalogSynthVoice.depth`): `float[targets][10]`, the targets dense (phase 1: 49 voice and oscillator targets, OSC 1 and 2 counted apart, plus a spare row; a code → dense index table maps them). Columns 0–8 are the depths of today's nine sources, in `matrixSum` order. Column 9 is the **new-source term**: the ready contribution `Σ value·depth·via` of Amp Env, Random, Gate and the two Filter Envs, which hold still over a chunk. Each read site adds it into its additive part, the way envelopes add today.
- **Global** (`AnalogSynth.depthG`): the same for the global targets, with LFO 1, LFO 2, Wheel, Pressure and Turing.
- **Filling** (`AnalogSynthVoice.fillDepths`): zero the cells the 12 slots touched last time, then for each slot s add into `d[ROW[target]][COL[source]]`:

  ```
  SLOT_GAIN[s] · SIGN[source] · VALXC[depth] · via01 · SCALE[source]
  ```

  Three lookup arrays, no branches. `SIGN` is −1 for LFO 1 and LFO 2 (the named direction, Decision 1), +1 for the rest. `COL` maps sources 1–9 to columns 0–8 and the new sources 10–14 to column 9. `SCALE` is a per-voice vector filled at the chunk's start: 1 for sources 1–9 (the site multiplies by the signal), the value for sources 10–14 (column 9 holds their ready contribution). `via01` is read from a second per-voice vector, `VIA`, also filled at the chunk's start: 1 for none, the values as "Via" says.
- **When:** at the start of each chunk, after the LFOs' `renderBuffer` (`AnalogSynthVoice:619-620`) and before the LFO Depths. At note-on in this order: draw Random → `fillDepths` (with the new velocity, key and Random) → `scaleAmpEnv` → the oscillators' `trigger` (Excite reads its depths there) → the envelopes' `noteOn`. At note-off: `fillDepths` → `scaleAmpEnv`.
- **The global table** fills the same way once per buffer, before the FX.
- **No branches on routing.** The slot loop always runs all 12 slots: an empty slot writes 0 into a spare row (dense index 0, never read). A per-voice source on a global target writes into a per-voice row nobody reads, and a global slot's per-voice source reads 0 in the global source vector. Read sites never test "is this routed": they always multiply, as today.
- **Engine targets** go into their oscillator's row whether or not the engine runs; the idle engine simply doesn't read it.
- **Order inside a chunk:** fill depths → LFO Depth (stage 1 with the non-LFO sources, stage 2 the cross term, as `AnalogSynthVoice:631-658`) → everything else.
- **Read sites lose their signs.** Pitch's and Cutoff's `1 − lfo·d − lfo2·d − tm·d` become `+`, and Pitch 2's `(x + 1)/2` goes: with `SIGN` in the table every site adds `signal · d`.
- **Pitch is one `exp2` per sample per oscillator** (`FastCalc.exp2Pitch`): OSC 2 has one today for Pitch 2 and takes Pitch's sum into the same call; OSC 1 gains one (it multiplied a linear factor). Additive's per-block pitch gains one per 32 samples.

### What stays per sample

The audio-rate paths stay exactly where they are: LFO 1 and Env 1 per sample in pitch, Shape, Wave, Amount and Feedback, Timbre and Index, Position, Ringmod, Noise and Level; cutoff reads LFO 1 and Env 1 at the chunk's first sample, as today. The table only carries the depth (`d[t][LFO1]`, `d[t][ENV1]`), and the site multiplies it by the signal per sample. So the migration doesn't move any rate, smoothing or ramp: Table's 5 ms smoothing of Wheel and Pressure, FM's and West's ramps, the Exciter's 2 ms one-pole, Granular's grain-start reads, Additive's 32-sample blocks, the Env 2 sampled at the chunk's start by the filters and at its end by the oscillators and noise, and the per-chunk sums FM's index cap and Granular's gain read without LFO 1 and Env 1.

New sources and new combinations get the target's own rule: control-rate sources into the per-chunk part; a per-sample site reads the new-source term once per chunk.

The grid had 15 holes. The 11 per-voice ones get terms at their sites in phase 1, so every source reaches every target of its scope: Velocity → Pitch, Pitch 2, LFO 1 Rate and LFO 2 Rate; Env 1, Env 2, Pressure, Velocity and Key → Level; LFO 1 → LFO 1 Depth and LFO 2 → LFO 2 Depth. The other four (Env 1, Env 2, Velocity, Key → Delay Time) stay impossible: Delay Time is global.

### What changes in sound

Format 23 makes three laws consistent (LFO polarity, Pitch exponential, global LFOs at their knobs). The migration carries patches across them; what it can't carry exactly is listed here, counted on the bank and the Mac's user patches on 2026-12-20.

- **Exact:** the polarity flips (`v' = 1 − v`), Pitch 2's unipolar LFOs and Turing (bipolar slot plus a Tune shift, below), the plain-curve cells, a VA OSC 2's Pitch All cells (to Pitch 1; none in the bank or the Mac's user patches). Level stays unclamped, Excite and the cutoff's laws stay as they are.
- **Pitch, linear to exponential (Decision 2):** small depths sound the same, deep ones change. 55 of the 115 bank patches route to Pitch; nearly all are vibrato at 0.5–2 % (Inits, templates and many bank patches carry +1.45 %: ±25.1 cents, today +24.9 / −25.3). The ones that will sound different, to be listened to after the migration:
  - Broken Speaker (LFO 1, 25 %), Perc template (LFO 1, 33 %; Env 1, 66 %), Rust Engine (Env 1, 35 %), Robot Babble (Env 1, −15 %), Tin Kit (Env 1, 15 %), Whale Song (LFO 2 9 %, Env 1 −10 %): the envelopes reach the same peak, along a slightly different curve; the LFOs swing evenly instead of further down than up;
  - Steel Guitar and Sunken Bells (Wheel, ±12 %): the same pitch at either end of the wheel, a few cents apart between;
  - **Tick Tock** (Turing 60 % on a two-step line that also moves OSC 1·2): its two pitches move by up to a few semitones. Berlin Sequence (Turing 100 %) is exact: its line feeds only Pitch and never changes (Chance 0), so the migration rewrites its steps.
- **Global LFOs at their knobs (Decision 6):** Delay Time from LFO 1 or 2 no longer follows a voice's modulated Depth, and no longer holds the last voice's value in silence. Two bank patches change: **Tape Memory** and **Insectoids** route the wheel to LFO 1 Depth (cell 177), so today the wheel also deepens their delay wobble; afterwards the wobble stays at the knob's depth. Seasick and Frozen Lake are unchanged (their LFO Depths aren't routed). Excite reads the global LFOs the same way; its four patches (Wrong Piano, Prepared Harp, Starfield, Junk Drums) route nothing to LFO Depth and are unchanged.
- **Pitch 2's unipolar LFOs with a modulated LFO Depth:** exact until that Depth clamps at 0 or 1 (Tremopad, Something Broken, Dented Bell route the wheel to LFO 1 Depth; see "Pitch").

### JIT warm-up

- The slot loop and the read sites have no routing branches, so a patch with no slots compiles the same code as one with twelve. The only new branches are in `P.interpolate()`'s slot fade (stored codes ≠ live codes), which runs on the audio thread once per buffer.
- `SynthPiAudioClient.warmupTuring` (`:904-915`) and the other warm-up tables set grid depths by index today (about 40 references). They become slot settings, and a **slot tour** joins the settle tours (`settleTour`, `:305`): each tour step routes all 12 slots (all 14 sources, LFO 1 and the new sources as vias, every phase-1 target of the engines in the step, a global slot), and changes one slot's target each step so the fade runs. A source, target or via code the tours never fill is a branch C2 never saw.
- Check on the Pi with `-Xlog:deoptimization=debug -Xlog:jit+compilation=debug` (log to `/home/pi`, not `/tmp`): a patch load and slot edits after the warm-up compile nothing and deoptimise nothing.

### Pi cost

- Today a voice chunk reads about 174 `VALXC` cells spread over `P`'s 391-wide arrays. Afterwards it reads the same number of cells from one table of 500 floats per voice (about 2 kB, eight voices 16 kB: within L1 on the Pi 4B), plus 12 slots to fill (a multiply-add and a via each) and 12 cells to zero.
- The global LFOs, envelopes and filters are run already; Random is one draw per note; the Filter Envs are read, not computed.
- New per-sample work: OSC 1's pitch `exp2` (polynomial, the one OSC 2 already pays) and, in VCA mode, the gate's vactrol one-pole. Both are small next to an oscillator; the bench says how small.
- Expected: under one point of one core at 8 voices and buffer 64, most of it OSC 1's `exp2`. Measured, not assumed: `tools.GrainBench` and the live bench (`~/bench/poly`) before and after, the same patches, the slots filled as the grid was.

### `ModView`

`ModView` (`modules/ModView.java`) repeats the engine's laws for `/mod/range` and `/mod/view`. Its output stays as it is (keyed by the target control's path, `Out.put`, `:202-208`), so `modview.js` needn't change. Inside:

- `DEPTH[9][21]` (`:43-80`), `routed`, `depth` (`:100-106`, with the plain-curve exception, which goes), `Sources.sum` (`:124-133`) and `matrixRange` (`:463-477`, which counts on 288–323 being contiguous) are replaced by one pass over the 12 slots per target, reading `P.VAL` of the slot parameters on the meter timer's thread, never the audio thread.
- **Range:** each slot's reach is its source's reach (`readReach`, `:173-184`, the LFOs as named, plus the new sources: Amp Env, Gate and the Filter Envs 0..1, Random −1..1) times its depth times its via's reach, 0..1 for any via, inverted or not. **Live:** the newest voice's value times its via's value. Pitch 2's "only push upwards" (`:333-346`) goes with the unipolar law. Pitch (both oscillators) gets marks for the first time: on both Semi faders, Pitch 1 on OSC 1's, Pitch 2 on OSC 2's.
- Idle slots count for nothing. Global targets keep `delay()`'s path (`:366-372`), with the global LFOs at their Depth knobs.
- The per-target laws (`oscillator()` `:244-293`, `filter()` `:297-316`, `rate()` `:319-325`, `excite()` `:228-242`, Pitch 2 `:333-346`) stay, keyed by target code instead of column; the Shape switch on the engine goes, since a slot names its control.

## Grid to slots (patch format 23)

`CURRENT_PATCH_VERSION` goes to 23. The step runs **last** in `PresetHandler.migrate` (`:230`), after every step that still writes grid cells (4, 7, 13, 15, 17) and after `modeFrom21`, so it reads the grid and the engines as format 22 has them.

1. **Collect** every grid cell whose effective depth isn't 0: `VALXC(v) ≠ 0`, or `VALC(v)` for the five plain cells (Env 1 / 2 → PW 1 / 2: 100, 101, 94, 95; Env 1 → Ring: 79).
2. **Map** the cell to a source code (its row: LFO 1 = 1 … Turing = 9) and a target code (its column, the table below). The Shape columns map through the oscillator's engine in this patch:

   | Column | VA | Table | Additive | Exciter | FM | Granular | West |
   |---|---|---|---|---|---|---|---|
   | Wave n | — | Wave | its wave pick | Excite | Amount | Position | Timbre |
   | PW n | Shape | — | its pw pick | Position | Feedback | Width | Index |

   "—" is a column the engine doesn't read: the cell plays nothing today and is dropped (the bank has none). Additive's picks (`round(VAL · 5)` of 189–192: Bright, Odd/Even, Formant, Focus, Stretch, Comb) name the control; when both columns pick the same one, they become two slots on it, which add as today. Excite drops cells from sources it doesn't read (Env 1 / 2, Pressure).
3. **Depth.** A quartic cell keeps its value. A plain cell becomes the quartic depth with the same effect: `v' = 0.5 + 0.5·sign(c)·|c|^¼`, `c = 2v − 1`, exact to float rounding. Then:
   - **Polarity:** LFO 1 and LFO 2 cells on any target but Pitch All, Pitch 2 and Cutoff 1 / 2, and Turing cells on Pitch All and Cutoff 1 / 2, flip: `v' = 1 − v` (`VALXC` is odd, so the effect is exactly negated, and so is the source).
   - **Pitch All and Pitch 2** convert as "Pitch" below.
4. **More than 12?** Keep the 12 deepest (largest effective depth), drop the rest and log them by name and cell (Decision 7). On load the synth says so with `/patch/notice` ("3 routings didn't fit"), as for a missing sample. The bank's maximum is 9 and the Mac's user patches' 10; the audit below counts after the conversion, which can add slots.
5. **Write** the patch's real routings in plain column order, then row order (so Pitch first, Amp Time last), via 0, invert 0, with no placeholder slots (Decision 13). So the two default CCs, which move slots 1 and 2, may move a different routing in an old patch than they did (whatever comes first in column order), or nothing when the patch has fewer than two routings. Only the Inits, the style templates and `P`'s defaults keep LFO 1 → Cutoff 1 in slot 1 and LFO 1 → Pitch in slot 2 (re-saved in phase 1). Set the 174 cells to their defaults. The picks 189–192 keep their values through phase 1 (the compatibility layer's view state) and go in phase 2.

### Pitch

All three pitch targets take one law, `2^(4 · Σ)` (48 semitones at full depth). The old cells convert by their source's polarity, with `d` the old effective depth (after the polarity step) and `e` the new one, `v' = 0.5 + 0.5·sign(e)·|e|^¼`:

- **Pitch All, bipolar sources** (LFO 1, LFO 2, Key, Turing): `e = d / (4 · ln 2)`, the same slope at the centre. Vibrato stays: at d = 1.45 % the old ±swing is +24.9 / −25.3 cents, the new ±25.1. The linear law bends down harder than up, so deep depths shift: d = 10 % was +165 / −182 cents, now ±173; d = 25 % was +386 / −498, now ±433; d = 100 % reached 0 Hz at one end.
- **Pitch All, unipolar sources** (Env 1, Env 2, Wheel, Pressure): `e = log2(1 + d) / 4`, exact at the source's 0 and its top: an envelope's peak and a wheel's end land on the same pitch. In between the curve differs: d = 35 % peaks at +520 cents either way, at half the envelope +279 cents before, +260 after; d = 15 %: +125 / +121. `d ≤ −1` (the old factor reaching 0) becomes e = −1 and is logged.
- **Turing on a fixed line:** when Chance is 0 and the Turing machine feeds only pitch targets, the migration rewrites its steps (265–280, kept with the patch) so each step plays the ratio it played: `step' = log2(1 − step · d) / 4` at depth +1. Berlin Sequence is exact this way. Otherwise the bipolar rule, logged.
- **Pitch 2, LFOs and Turing** (unipolar today, `(x + 1)/2`): `d·(x + 1)/2 = d/2 · x + d/2`. The `d/2 · x` part is a bipolar slot with half the depth (then flipped for the LFOs' polarity); the constant `d/2` shifts OSC 2's Tune by `24 · A · d` semitones (A: the LFO's Depth knob, 1 for Turing), split into Semi (`round`) and Fine (the rest, `VALXC` ±100 cents), carried and clamped at ±24 semitones + 100 cents (logged). Two-Note Box (LFO 1, square, 14.6 %) then plays its two notes exactly: +3.5 st Tune, ±3.5 st around it.
  - **If something routes to that LFO's Depth** (today: the wheel, in Tremopad, Something Broken and Dented Bell), the shift moves with it: for each such cell the migration adds a slot from that source to Pitch 2 with depth `d/2 · d_amount` (`VALXC`, then back through `|e|^¼`). Exact while the LFO's Depth stays within 0..1.
- **Pitch 2, other sources** were exponential and bipolar already: unchanged.

### Audit before format 23 ships

A one-off check with the patch tools (Decision 7), on the bank, the Mac's user patches and the Pi's (pulled with `patches.py`): `PatchMigrate --audit` (new) reads each patch at format 22 and prints its routing count after the conversion (with the added Pitch 2 slots), anything over 12 and what would drop, the Pitch conversions by size, the Tune shifts and clamps, the Turing step rewrites, and the patches the global-LFO rule touches. The list above comes from the same counts for the bank and the Mac; the Pi's are unknown until then.

The other columns:

| Column (grid) | Target |
|---|---|
| 0 Pitch All | 1 Pitch; 27 Pitch 1 for the Env 2, Wheel, Pressure and Key cells when OSC 2 is VA |
| 1 Pitch 2 | 2 Pitch 2 |
| 6, 7 Filter 1, 2 | 6, 7 Cutoff 1, 2 |
| 8 Noise | 5 Noise |
| 9 Ring | 4 Ringmod |
| 10 Delay Time | 896 Delay Time |
| 11, 12 LFO Depth, Rate | 10, 11 |
| 13 OSC Mix | 3 OSC 1·2 |
| 14 Vol | 14 Level |
| 15, 16 LFO 2 Depth, Rate | 12, 13 |
| 17, 18 Res 1, 2 | 8, 9 Reso 1, 2 |
| 19, 20 Amp Attack, Time | 15, 16 |

The grid's indices, by column (sources LFO 1, LFO 2, Env 1, Env 2, Wheel, Pressure, Velocity, Key, Turing; "–" no cell), are the migration's table. They are scattered, so the migration names them, as `ModView.DEPTH` does:

| Col | Cells |
|---|---|
| 0 | 30, 205, 57, 92, 160, 109, –, 138, 248 |
| 1 | 45, 206, 58, 93, 161, 110, –, 139, 249 |
| 2 | 107, 207, 100, 94, 162, 129, 150, 140, 250 |
| 3 | 108, 208, 101, 95, 163, 130, 151, 141, 251 |
| 4 | 47, 209, 59, 125, 164, 131, 152, 142, 252 |
| 5 | 77, 210, 120, 126, 165, 132, 153, 143, 253 |
| 6 | 20, 211, 121, 96, 166, 111, 154, 144, 254 |
| 7 | 37, 212, 122, 127, 167, 133, 155, 145, 255 |
| 8 | 118, 213, 60, 99, 171, 136, 158, 148, 256 |
| 9 | 117, 214, 79, 128, 170, 135, 157, 147, 257 |
| 10 | 86, 215, –, –, 173, 137, –, –, 258 |
| 11 | –, 216, 174, 175, 177, 176, 179, 178, 259 |
| 12 | 119, 217, 124, 97, 172, 112, –, 149, 260 |
| 13 | 116, 218, 123, 98, 169, 134, 156, 146, 261 |
| 14 | 78, 219, –, –, 168, –, –, –, 262 |
| 15 | 221, –, 222, 223, 224, 225, 226, 227, 263 |
| 16 | 228, 220, 229, 230, 231, 232, –, 233, 264 |
| 17 | 288–296 |
| 18 | 297–305 |
| 19 | 306–314 |
| 20 | 315–323 |

Note 112: `MOD_PRESS_LFO_AMOUNT` is Pressure → LFO 1 **Rate** (its javadoc says depth).

### Around the migration

- **`PatchParts`** (`PatchParts.java:21-25`): the OSC part's matrix depths (`OSC_DEPTH_TARGETS`) become "slots whose target is Pitch 2, OSC 1·2, Ringmod, Noise, Pitch 1 or an oscillator target (128–895)". `layer` merges slot lists: the style's other slots keep their slot numbers (so slots 1 and 2 stay the CC slots), the Init's OSC slots fill the free ones, at most 12 (the templates use few). The Inits and templates hold slots 1 and 2 alike, so an Init picker result keeps them. `tools/patches.py osc_part()` reads the list by regex (`:107-120`): keep it a plain literal.
- **`Randomizer`** writes 26 cells directly (`:348-427`, `wheel()` `:623-689`, `routesNone()` `:691-697`). It gets `route(source, target, depth)`, which takes the next free slot. It keeps today's choices in phase 1; the new sources and targets come into its rolls later (run `RandomReport` then).
- **`PatchReport.routes()`** (`:247-256`) finds Wheel, Velocity and Pressure routings by path for `patches.py check` ("mod wheel does nothing"): it reads slots instead.
- **MIDI.** `default.map` (`midimaps/`, `:39-45`) and `MidiHandler`'s defaults (`:680-681`) map two CCs to `MOD_FILTER1_AMOUNT` and `MOD_PITCH_AMOUNT`. In phase 2 they move slot 1's and slot 2's Depth (Decision 9). The Inits (F1·112–118), the style templates (F1·120–127, so the Init picker's results keep them) and `P`'s defaults hold LFO 1 → Cutoff 1 in slot 1 and LFO 1 → Pitch in slot 2 (the Inits' Pitch at its migrated +1.45 %, Cutoff at 0), so a fresh synth and every Init answer the two CCs as today. Other migrated patches don't (Decision 13): there the CCs move whatever their slots 1 and 2 hold. A CC learned on a grid cell (stored by index in `settings.json`, `PresetHandler:1676-1680`) keeps working through the compatibility layer in phase 1 and is dropped with a log line in phase 2. MIDI learn takes a slot's Depth (one CC per slot number, whatever the patch routes there).
- **Labels.** `FancyParam` names the slot fields ("LFO 1", "Cutoff 1", "+12 %", "+7 st") and its 29 grid names and label cases (`:145-…`, `~:630-657`) go in phase 2.
- **`patches/param-reference.md` §2** (`:60-140`) is rewritten with phase 1 from this file's target tables.

### Checking it sounds the same

1. Build the jar at the commit before phase 1 into the scratchpad. Render the bank with it: `PatchReport --wav OLD/` (renders are seeded, `Seeds.reset`).
2. `tools/patches.py remigrate` brings every bank patch to format 23 (`PatchMigrate`); render again with the new jar into `NEW/`.
3. Compare per patch: phrase RMS, peak and loudest 400 ms equal within 0.01 dB, and a null test of the WAVs: the difference below −90 dBFS. Above that only where the audit says so (the Pitch conversions, the global-LFO patches, a dropped cell); those are re-voiced (next section). The flips, the plain cells, the Tune shifts and the Turing steps are exact to float rounding.
4. The same for `PatchReport --inits` (every engine × style), the Mac's user patches and the Pi's (pulled with `patches.py`), and `recent.json`.
5. A patch file with a cell on every column for every engine (a test fixture, not a bank patch), so each mapping row of the Shape table is rendered once.

### Re-voicing the changed patches

Every bank patch the audit lists as changed by the exponential Pitch law or the global-LFO rule is re-voiced in the bank editor after the migration, so it sounds as before wherever the new laws allow, not only where something is lost (Decision 14). Today's list: Tick Tock, Broken Speaker, Rust Engine, Robot Babble, Tin Kit, Whale Song, the Perc template, Steel Guitar, Sunken Bells, Tape Memory, Insectoids, plus any the audit adds.

- For each: the format 22 render (`PatchReport --wav OLD/ --name …`, the old jar) beside the migrated one, adjusted in the bank editor (depths, a via, an extra slot: Wheel via on Tape Memory's delay slot brings the wheel back into its wobble), rendered again into `NEW/`, compared by ear and by the report's numbers.
- The user's patches on the Mac and the Pi are not re-voiced; the audit's list for them goes to the user.

## Screens

### The routing sheet

`modsheet.js` stays the way into routing outside the MTX page, and becomes the main one.

- **Every modulatable control's label** opens it (the label is already a pill, `.modable`): every phase-1 target, and each new one as its phase lands. It lists the slots aimed at that control: source, depth fader, via with its ↕ (Invert), ✕.
- **The Out Volume's label** opens one sheet with two sections (Decision 10): **Level**, per voice and before the FX, any source; and **Out Volume**, global and after the FX, global sources only. Until phase 3 brings Out Volume, the sheet has Level alone. At the bottom **+ Source**: the 14 sources as chips (global targets: the global ones only; the rest disabled with a word why). A pick takes the first free slot (`/command/slot`) with a small depth and opens its fader.
- **No free slot:** + Source says "All 12 slots are used" and offers **Open Matrix**.
- **A source's sheet** (its count badge, the Turing title, an LFO / Env tab) lists its slots, with **+ Target**: a picker of target groups (as the MTX page's groups), the oscillators' engine targets under their engine's name in its colour.
- Depths are edited in place, with today's cap texts (`depthText`).

### The Pi's MTX page

One page, the 12 slots as a list: two columns of six rows, each row a slot.

- A row, two lines: the slot's number, **Source** and **Target** chips and ✕ on the first; the **Depth** as a horizontal fader with its value, the **Via** chip and a small **↕** toggle (Invert, greyed without a via) on the second. 400 px a column: line 1 about 24 + 150 + 170 + 40 px, line 2 about 230 + 110 + 40 px. Six rows of 56 px fit under the top bar with the note strip open, but the chips are then 26 px tall. The check on the Pi decides (Decision 15); the two fallbacks if they don't touch well: one column of scrolled rows while the note strip is open, or the note strip hidden on the MTX page.
- A tap on a chip opens a picker sheet: sources as 14 chips; targets by group (Pitch, Oscillators, Filter, Level, Mod, Amp Env, FX), each engine's targets in its colour; a target that would be idle now shown dimmed with its engine's name.
- An empty slot shows "+ Route" across its row.
- The source tabs, the two halves (`MATRIX.halves`) and the 174 faders (`buildMatrix`, `fader.js:935-979`) go.

### The desktop's MTX page

The same slot list in its pane, and beside it an **overview**: rows the 14 sources, columns the targets that have a slot (grouped as the picker), each cell a small depth bar (as `matrixMap`, `fader.js:1077-1183`). A tap on a cell opens that slot; a tap on a row's empty space opens + Target for that source. The overview shows only the targets in use (Decision 11), not every possible target: there are about 90.

### Idle slots

A slot is idle when its target is another engine's control, an Exciter's Ringmod, Excite from a source it doesn't read, or a global target with a per-voice source (only reachable by `path=value`, never offered). Gate is never idle: it runs in every Amp mode.

- In the list and the sheets an idle row keeps its values, its target is named with its engine ("Formant 1 · Additive"), and it is drawn dimmed, still editable.
- It counts as silent: an outlined count badge, a dashed pill, no dimension line, as a silent source today.

### Marks

- **Count badges** (`.mc`, `modsources.js`) count a source's slots: filled while live, outlined while silent (an LFO at Depth 0, idle slots), a faint 0 when unused.
- **The pills** on targets (`.modable`, `.modtarget`, `.modactive`) follow the slots aimed at them.
- **Dimension lines** (`modview.js`, `/mod/range`) need nothing new: `ModView` sends the same messages.
- A target's title lists its sources with depths, as now.

## Phases

Each phase ships on its own.

### 1. Engine core and migration

- The slot parameters (391–450), codes, `/command/slot`, the slot fade, `SET_INTERPOLATED`.
- The 14 sources: Random, Gate (its vactrol run in every Amp mode), Amp Env and the Filter Envs read into the voice; via and Invert; LFO polarity (`SIGN`); the global twins at their Depth knobs.
- Pitch, Pitch 1 and Pitch 2 on the exponential law.
- The per-voice and global depth tables; every read site reads them; the grid's 11 per-voice holes filled.
- The audit (`PatchMigrate --audit`) on the bank and both machines' user patches, before the format ships.
- Format 23 (polarity flips, Pitch conversion, Tune shifts, Turing steps); `PatchParts`, `Randomizer`, `PatchReport.routes`, `patches.py`, `param-reference.md`, `CLAUDE.md` (matrix, `ModView`, Persistence, Factory bank); the Inits and templates re-saved with LFO 1 → Cutoff 1 and LFO 1 → Pitch in slots 1 and 2.
- **Re-voicing** every bank patch the audit lists, with before/after WAVs from `PatchReport` (see "Re-voicing the changed patches"); the bank rebuilt and checked (`patches.py check --render`).
- `ModView` from the slots.
- **The old UI through a compatibility layer** (`comm/MatrixCompat`, server side): the 174 grid paths stay as virtual parameters. A write to a cell updates the slot with that source and target (and no via), takes a free slot, or clears it at 0.5; with no slot free it is refused, the old value sent back with `/patch/notice`. After any slot change the server sends the cells' values, the Shape columns through the oscillators' engines and plain cells converted back, so the caps show what they did.
  - **Additive's picks** (189–192) stay live parameters through phase 1, but only as the old UI's view state: the engine no longer reads them. A Shape cell of an Additive oscillator maps to the slot on the control its column picks. A pick change in the old UI moves that column's slots (its source, the old control, no via) to the newly picked control, as a pick change moves the column's routings today. When both columns pick the same control, the PW column shows and edits the first such slot of a source (the lower slot number) and the Wave column the second; the migration writes the PW column's first, since it writes columns in order (2, 3 before 4, 5). The migration therefore keeps the picks' values in phase 1 and resets them in phase 2.
  - The cells aren't stored in patches, compared for the modified dot or kept with the sound. What the grid can't show (new sources, vias, global vias, idle slots) the old UI doesn't show: its badges undercount, which is accepted for one release.
- **Risks:** a law slipping in the move from `P.VALXC` to the table (the plain cells, a missed polarity flip, Env 2's two sample points, FM's cap, Granular's per-chunk gain); the Pitch conversion on deep routings; the warm-up missing a code; the compatibility layer fighting a slot the new commands made. The compatibility layer shows the old grid's numbers, so it converts the flipped LFO and Turing depths and the Pitch depths back for display (Pitch only approximately, by the inverse of its conversion).
- **Checks:** the before/after renders above; the warm-up and JIT logs on the Pi; the live bench; ParamFuzz (run when asked, at the end of the phase) with slot fields among its parameters (random codes, NaN, out of range); `RandomReport` before and after (the same counts with the same seed).

### 2. The new UI

- The routing sheet with + Source / + Target, the Out Volume's two-section sheet, the slot list on both screens (with ↕), the desktop overview, idle drawing, the badges from slots.
- The default CC map moves slots 1 and 2.
- `matrix.js` keeps the cap texts per target code; `PATHS`, `SHAPE_COLUMNS`, `SHAPE_NAMES`, `SHAPE_SOURCES`, `cellRead`, `ADD_MTX_COLUMNS` and `MATRIX` go from `layout.js`; the controls' `mod` fields become target codes; `data-mtx="14"` on the Out Volume (`fader.html:46`, `index.html:42`) becomes Level's code; `addmods.js` and Additive's Mod button go.
- The compatibility layer and the grid's paths go; grid MIDI learn is dropped with a log line.
- Any new file joins `CachedResource.CACHE_FILENAMES` (`JettyWebServerInterface:172-241`).
- **Risks:** the Pi's list at 800×480 with the note strip; the kiosk's repaint cost (no transitions, `socket.batched` for the list).
- **Checks:** the Pi UI at 800×480 on the Mac with the Pi's font and the note strip open, then on the Pi with `?perf`; a patch load's JavaScript time stays near today's ~0.25 s.

### 3. More targets, engine by engine

- One engine (or the FX, or the voice) per step, from the "Phase 3" rows of the target tables: its targets' codes, laws and read sites, the picker and the labels, `ModView`'s laws, the warm-up's slot tour.
- **Risks:** costs that hide behind a control (Additive's Stretch and Shimmer recompute every partial per block when moved; Reverb Size needs its own per-buffer path first); controls with a branch that only modulation takes.
- **Checks per step:** a bench of that engine with its new targets all routed (`GrainBench` style) on the Pi; the JIT logs; ParamFuzz on that engine's targets when asked.

### 4. Drift and the random patches

Picked by the user after phase 3 (2026-12-20), of the three things this file put off: the random patches reach the newer sources and targets (the `Randomizer` bullet in "Around the migration"), and one more kind of Random (Decision 4). Reverb Size, Damping and Width as targets still wait for their per-buffer path.

- **Drift**, source 15: a slow wander of each voice, bipolar, never restarted at a note. The user picked it alone of the kinds proposed (a shared per-note Random that could reach the FX, Random per chord, a unipolar Random: not wanted).
- **`Randomizer`** rolls routings beyond the grid's, checked with `RandomReport` before and after (the same seed, the same counts by class).
- **Risks:** a branch at Drift's segment end that the warm-up rarely sees; a new routing that drowns a patch or plays nothing.

## Decisions (2026-12-20)

The user's answers to the questions of the first two drafts (1–11, then 12–15). The sections above follow them.

1. **LFO polarity:** every target follows the shape's name: Pitch and Cutoff's `1 − x` is the rule everywhere, from format 23. The migration flips the old depths on the other targets exactly, so patches sound the same. ("Sources")
2. **Pitch law:** Pitch becomes exponential in semitones, like Pitch 2, from format 23. Small depths (vibrato) sound the same; deep linear sweeps may change. ("Pitch", "What changes in sound")
3. **Via direction:** an Invert switch per slot, a fifth field: the via then scales from full to 0. Indices 391–450, `PARAM_STORE_SIZE` 451. The Pi's slot row gets a small ↕ beside the via. ("Slots", "Via", "The Pi's MTX page")
4. **Random:** one kind for now: per note, bipolar, kept under legato. Others can come later as new source codes.
5. **Gate in VCA mode:** the vactrol runs in every Amp mode; in VCA it isn't used for gain or the lowpass, so the source always means the same slow-falling level. Voice end counts the vactrol in LPG mode only. ("Sources")
6. **Global LFOs on global targets** use their Depth knob alone, never a voice's modulated Depth. For Delay Time this changes Tape Memory and Insectoids. ("Sources", "What changes in sound")
7. **More than 12 routings:** keep the 12 deepest, with a notice on load; a one-off audit of the bank and the Mac's and Pi's user patches with the patch tools. ("Grid to slots", "Audit")
8. **Pitch, Pitch 1 and Pitch 2** are all ordinary targets in the picker, with one exponential law.
9. **Default CC map:** the two CCs move slot 1's and slot 2's Depth. The Inits (F1·112–118) and the defaults put LFO 1 → Cutoff 1 and LFO 1 → Pitch in those slots, so a fresh synth behaves as today. ("Around the migration"; the style templates too, so the Init picker's results keep them.)
10. **The Out Volume's label** opens one sheet with two sections: Level (per voice, before the FX) and Out Volume (global, after the FX). ("The routing sheet")
11. **The desktop overview** shows only the targets in use.
12. **Turing follows its bars:** a higher bar raises whatever it modulates, on every target; its old depths on Pitch and Cutoff are flipped by the migration. ("Sources")
13. **Slots 1 and 2 only in the Inits and defaults.** Migrated patches list their real routings in plain column order, no placeholder slots, so a default CC may move a different routing in an old patch. ("Grid to slots", "Around the migration")
14. **Re-voice every changed bank patch** after the migration (the deep pitch routings and the global-LFO ones the audit lists), so they sound as before wherever possible, as a step of phase 1 with before/after WAVs. ("Re-voicing the changed patches")
15. **The Pi's slot list with the note strip open** is decided at the check on the Pi; the fallbacks are one scrolled column or the note strip hidden on the MTX page. ("The Pi's MTX page")

## Phase 1 as built (2026-12-20)

Where the build departs from the design above, or settles what it left open:

- **The default CC map** moves slots 1 and 2 already in phase 1 (`P.SLOT1_DEPTH`, `SLOT2_DEPTH`; CC 22 / 25 in code, CC 31 / 79 in `default.map`). The map's other grid CCs (and learned ones) work on through the compatibility layer.
- **Table columns:** 12, not 10: column 10 holds Random alone (what Excite reads at note-on, which ignores Amp Env, Gate and the Filter Envs), column 11 takes what nobody reads.
- **A note table per voice** (`noteDep`) besides the chunk's: note-on and note-off run on the MIDI thread, so what is read then (Excite, Amp Attack and Time) has a table of its own and never races the audio thread's fill.
- **The global LFOs' Rate** reads the last rendered voice's LFO Rate row, as it read that voice's sources before.
- **LFO cells on Pitch 2 turn over** with their bipolar half (the "Pitch" section above; the polarity bullet's list counts Pitch 2 out only because it converts separately).
- **The dead per-sample fallback** (`USE_BUFFER_PATH = false`, `processSample*`) is gone rather than ported.
- **Random patches and the warm-up** still pick on the grid's cells and convert them (`GridSlots.cellsToSlots`), which keeps their random draws: `RandomReport 300 4242` gives the same counts as before.
- **The audit's threshold:** a Pitch All conversion counts as a change of sound when old and new are more than 3 cents apart anywhere in the source's range. It lists the doc's eleven but Steel Guitar (2.9 cents); Steel Guitar was re-voiced anyway.
- **Re-voicing** (`tools/revoice_format23.py`): a second slot from the same source via itself adds the squared term the linear law had (envelopes and the wheel exact at x = ½ and 1, LFOs at both ends of the swing); Tick Tock's two-value line takes a depth and a Tune offset; Tape Memory and Insectoids get LFO 1 → Delay Time via the wheel. By measurement, not by ear.
- **Pi cost** (GrainBench, Pi 4B, 8 voices, buffer 64): +1 to +3 points of one core, most in VCA mode, where the gate's vactrol now runs too (Decision 5).

## Phase 2 as built (2026-12-20)

- **Files.** `slots.js` keeps the slots from `/mtx/n/*` and knows every code's name, group, law and why a slot is idle (`idleWhy`); `slotlist.js` draws a slot's row, the picker and the MTX page (with the desktop's overview); `modsheet.js` and `modsources.js` read the slots; `matrix.js` keeps the depth texts per target code and the curved faders. `layout.js` holds the target codes (`MT`, `oscTarget`); the controls' `mod` fields are codes, a list for the Semi faders (Pitch and Pitch 1 or 2), and the pads' axes have `xmod` / `ymod`. The row class is `mslot` (`.slot` is the patch list's).
- **Decision 15 (the Pi's tightness):** the two columns of six rows stay, with the note strip open too (chips 26 px tall, 30 px without it). On the Pi 4B's screen, with injected touches, every target worked first time: Source and Target chips, the picker, the depth fader, Via and ↕. No fallback needed; the user tried it on the Pi and confirmed it ("works on the pi", 2026-12-20).
- **The picker** groups targets Pitch, OSC 1, OSC 2 (the engine each plays now; the other engines' controls behind a switch, dimmed, named with their engine in its colour, shown at once when the slot's target is one of them), Filter, Level, Mod, Amp Env, FX; Delay Time is disabled for a per-voice source, the per-voice sources for the FX, each with a word why.
- **A new routing's depth:** +6 % (0.75) on most targets, +½ st (0.66) on the pitch targets.
- **The routing sheet** has a section per code where a control has two (Semi), and the Out Volume's Level section titled even alone; with two sections + Source is a button that unfolds its chips. Its rows are slot rows without the end it was opened from. An engine's control is titled with its oscillator ("Shape 2 Modulation").
- **The desktop overview:** columns are the targets in use in the picker's order; a cell's bar is the sum of its slots' depths (fader positions, not the curve); a tap on a cell outlines its slots in the list for 1.5 s (no animation, as on the Pi); an empty cell or a source's name opens + Target; "All 12 slots are used" shows under it when none is free. It is rebuilt only when a routing changes; depths repaint in place.
- **Learned CCs:** a CC stored on a grid cell becomes slot 1's or 2's depth for LFO 1 → Cutoff 1 and LFO 1 → Pitch (the default map's two), any other is dropped with a log line (`PresetHandler.ccTarget`). On the Pi that dropped CC 3, 13, 25, 30 and 85 (the old default map's grid CCs, stored in `settings.json`).
- **Additive's picks** (189–192) lost their paths with the grid's; the random patches and the warm-up still set them before converting, so `RandomReport 300 4242` is identical before and after.
- **Rows redrawn, the overview dropped (2026-12-22):** the chips, ✕, slot number, Via chip and ↕ on every row read as noise. A row is now Source → Target as plain text over a thin Depth fader, with one button at its end (the via, or …) for Via, Invert and Clear Slot; empty slots are quiet frames, the next free one says + Route. The desktop has the same two columns and no overview: it was one more thing to learn and said nothing the list, the count badges and the routing sheets don't (Decision 11 and "The desktop's MTX page" above are history).
- **Checks:** every target code lights exactly its controls' pills; depth texts match the server's labels (one rounding nit: 6.25 shows +6.3 here, +6.2 there); a patch load costs the Pi 4B's kiosk 46–160 ms of JavaScript (`?perf`, ten loads), under the old ~0.25 s.

## Phase 3 as built (2026-12-20)

- **All 33 phase 3 targets in one step**, not engine by engine: the rows (`ModMatrix`: voice rows 17–26, each oscillator 27 rows from `R_OSC` 27, global rows 2–13; a voice table is 81 × 12 floats) and their read sites came in together, since every one follows the same pattern: the knob plus its row, clamped, read once per chunk through `ModMatrix.sum` (the voice fills the chunk's source vector `src` once and shares it with its oscillators), the global ones once per buffer through `ModMatrix.global01`.
- **Laws as the tables say**, with these choices: Env Amount and FM Fine add to the centred quartic value (`VALXC`), so full depth is ±1 of the amount and ±100 cents; Drive's curves, the Overdrive's and the reverb's wet / dry are computed per chunk / buffer from the modulated knob with the same formulas `P.setDirectly` uses, so an unrouted patch is bit-identical; VA's sub plays when its modulated level is above 0; Reverb Amount sets the wet and dry each buffer (Size, Damp, Width still wait for a change).
- **Names follow the page labels:** Delay Amount and Chorus Amount (their faders say Amount), Overdrive, Out Volume.
- **No patch changes:** nothing routed to the new targets before, so the bank, the fixtures, the Pi's user patches and the Inits render bit-identical with the phase 2 build (283 renders, `PatchReport --perform`, peak difference below −120 dBFS). No re-voicing. Each target was checked to move the sound: one test patch per target, Wheel → target, against the unrouted patch.
- **The picker** groups the new targets into Filter, Level (Filter 1·2, Spread, Color, Response with the levels), Mod (Turing Rate, Chance, Jitter with the LFOs), Envelopes and FX (Out Volume last); both oscillators share one row when they play the same engine, and Other Engines sits in the picker's title bar: at 800×480 it fits unscrolled.
- **Out Volume** (Decision 10): its label opens Level and Out Volume, a section each.
- **Pi cost** (GrainBench, Pi 4B, 8 voices, buffer 64, 10 s per case): unrouted, +0.2 to +1.2 points of one core against phase 2 (Init VA 20.5 → 20.8 %, Additive 23.8 → 24.2, Exciter 21.8 → 22.6, FM 26.6 → 27.4, Granular 28.5 → 29.7, West 27.6 → 27.8); with all 12 slots on the new targets from LFO 1 (`, routed` cases), the same as unrouted (Init VA 20.3 %, Additive 24.4, Exciter 22.4, FM 26.9, Granular 27.8, West 27.3).
- **Live bench with JIT logs** (`~/bench/poly/livebench-log.sh 8 64`, Pi 4B, 7 min of the MIDI phrase): no voice, oscillator, filter or FX code deoptimised while playing, as in phase 1. Missed deadlines depend on the page the kiosk shows. AMP page: both builds 6. OSC page (its scopes repaint while notes play): the new build 39, 9, 22 and 15 in four runs, phase 2's 4 and 9 in two. Most fall in the first minute after start, while the kiosk reconnects and loads the page; over the next six minutes 2–4 against 1. Looked into (2026-12-20): the playing minutes' extra misses were the new per-chunk work, two `Math.sin` for Filter 1·2 and Drive's curves on every chunk; computed only when their input moves, they cost ~0.3 points less (GrainBench), level with phase 2, and with the OSC page both builds miss 3 over minutes 2–7. What stays: the resync at start (the first 0.3 s after "Synth is up", before any note, the bench's audio thread not yet real-time, the kiosk reconnecting) is longer in the new build, 18 against 5 buffers on average over six runs. Silent, so left. The warm-up ended at its 4-tour cap in every run, both builds, while the kiosk reconnected and compiled the web side.

## Phase 4 as built (2026-12-20)

- **Drift** (`ModMatrix.S_DRIFT` 15, `AnalogSynthVoice.driftStep`): each voice runs eased segments (smoothstep) from one random value in −1..1 to the next, each segment 2–5 s long (0.2–0.5 per second, drawn with it). It runs all the time, the voice sounding or resting (`process` steps it before its early return), so a voice's next note lands elsewhere; never restarted at a note. A generator of its own per voice (seeded under `Seeds.repeatable()`), so Random's draws and every older render stay as they were. The segment's end is taken without a branch: the next value and rate are drawn every chunk and kept only at the end, the end being `(int) t`. Bipolar, per voice (not a global source: no FX targets), in column `C_NEW` like the other newer sources and in `C_RANDOM` with Random, so Excite reads it at note-on. The source picker and the routing sheet's + Source chips now hold 15 sources in three rows of five; they fit the Pi's 800×480 with the note strip open.
- **Drift's pace and cost:** a segment is 2–5 s, so a full swing from one end to the other and back takes about 4–10 s (the "0.2–0.5" is segments per second, not cycles). Pi 4B, 8 voices, buffer 64 (`GrainBench`, Init VA cases, two runs each against phase 3's jar): 20.6–20.8 % → 20.8 % of one core unrouted, LPG 22.7–22.9 → 22.9–23.1, routed the same; at most +0.5 points, with every voice stepping its Drift whether it sounds or not.
- **The random patches** (`Randomizer.newRoutes`): after the grid's picks are converted, up to two routings (three in half the WILD rolls, a quarter of the others) from a second stream (`EXTRA`, seeded by `seed()` apart from `RANDOM`), so a seeded run rolls the same patches as before and only adds to them. What they add, each now and then and only where it plays: Drift on Pitch or Pitch 2 (2–10 cents, WILD up to 40), each engine's own controls (VA Sub by Key or Shape by Drift, Table Wave by Drift, Additive Shimmer by Wheel, Exciter Damping by Velocity or Excite by Random, FM Fine by Drift or Amount by Velocity, Granular Position by Random or Density by LFO 2 / Drift, West Symmetry by LFO 2 / Drift or AM by Velocity), Velocity on Env Amount 1 and Drive 1, Gate on Cutoff 1 in LPG / LP mode, Key on Amp Time (shorter up high) for struck sounds, Random on Cutoff 1 (±100–430 Hz) and Spread, LFO 2 on Filter 1·2, and the FX from global sources only: Wheel on Delay and Reverb Amount, LFO 2 on Chorus Rate, Pressure on Overdrive. Never on another engine's control, an LFO at Depth 0, a filter or an effect that is off; Level and Out Volume are left alone.
- **`RandomReport`** now counts the slots' sources and targets and the idle ones (another engine's control, a per-voice source on a global target, an LFO at Depth 0 with nothing on its Depth). `RandomReport 300 4242`: the same patches as before by class (3 silent, 16 blips, 50 decaying, 231 sustained, by archetype and engine alike), no clipping, 0 idle slots, 3.7 routings a patch (Drift in 161 of 1105); 131 patches' loudest window moves by more than 0.05 dB, 11 by more than 2 (Drift moving a resonant drone's pitch, Velocity on Drive). Velocity → Drive, Random → Cutoff and Random → Excite were narrowed after the first run, where they moved some patches by 4–6 dB.
- **No patch changes:** nothing routed Drift before, so the bank, the fixtures, the Pi's user patches and the Inits render bit-identical with phase 3 (283 renders, `PatchReport --perform`); a Random → Cutoff 1 / Pitch / Excite / via probe too (Random's draws untouched).
- **Live bench with JIT logs** (`~/bench/poly/livebench-log.sh 8 64`, Pi 4B, OSC page, 7 min): 6 missed deadlines (phase 3: 6 on the AMP page, 3 over the playing minutes on the OSC page after the fix), 4 of them in the first minute; no deopt in the voice, oscillator, filter or FX code after start; the traps there were phase 3's (note-on, the view getters, the output loop's OSR).
