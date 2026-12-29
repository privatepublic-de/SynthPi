# SynthPi parameter reference (read from engine code, 2026-12-02)

What each raw 0..1 parameter value means in musical units, for writing patches by hand or by tool (the 2026-12 recipes used it: `ai/` in `patches/triage-2026-12-04.zip`). Read from the engine at commit `f90e000`; re-check after DSP changes.

Paths relative to `src/main/java/de/privatepublic/pi/synth/`. `v` = raw 0..1 value.
`c = (v−.5)·2` (VALC), `v⁴` (VALX), `sign(c)·c⁴` (VALXC). SR = 48 kHz, `MAXF = 21600` (0.45·SR).

## 0. Gotchas, and defaults that aren't neutral

- **`"version": 30` (the current format, `PresetHandler.CURRENT_PATCH_VERSION`) is required in the patch JSON.** A missing version reads as 1. Then `migrate()` remaps `/osc/mode` (v1→v2→v3, v10→v11: four engines in steps of ⅓ become five in steps of ¼, and before v16, where it was both oscillators' engine, copies it to `/osc/2/mode`) and overwrites `EXC2_EXCITE`/`EXC2_DAMPING` with OSC1/OSC2 wave. In Exciter mode it also copies Wave1-LFO depth into Wave2 (PresetHandler.java:80-98, 194-196, 378-389). The patch values are laid over `P.defaultValues()`, not over the current state.
- **LFO Depth (`/mod/1/amount`, `/mod/2/amount`, "Depth" in the UI) defaults to 1.** Every slot's depth defaults to neutral 0.5, so a slot works as soon as its depth is set. A patch that wants a source (e.g. the wheel) to bring the LFO in sets Depth to 0. Patches written before 2026-12-05 store their Depth, so they are unchanged.
- **Ring is a depth (since patch format v7).** `/osc/2/am` crossfades OSC2 from itself (0) into OSC1·OSC2 (1); the ratio comes from OSC2's Tune. Before v7 it set OSC2's frequency to target·4·amount and switched to the full product; `migrate()` converts (§4.4).
- **Filters 1 and 2 are both off by default.** `/filter/n/enable` = 0. The filter env ADSR is all 0 (2 ms blip), and mod env 1 is all 0 with S = 0.
- **Other non-neutral defaults:**
  - `/osc/2/tuning/fine` = .6667, which is +1.23 cents.
  - `/osc/1/wave` = .333 (BLEP triangle) and `/osc/2/wave` = .5 (BLEP saw).
  - `/filter/n/kbdtracking` = .5, which is 50 % tracking.
  - `/amp/env/3` = 1. Amp A/D/R = 0 means 2 ms, so the release clicks.
  - `/osc/2/keytrack` = 1.
  - `/osc/1/exc/decay` and `/osc/2/exc/decay` = 1 (no extra loss).
  - `/fx/delay/rate` and `/fx/delay/rateright` = .66, which is 381 ms.
  - `/mod/2/rate` = .5, which is 3.87 Hz.
- **`/play/mod/wheel` has a path, so it is stored in the patch.** A nonzero value makes every wheel route live at load. PatchReport plays with the wheel at 0.
- **Interpolated parameters** ramp over 12 buffers (~32 ms) on load (P.java:626-655,1261-1276). They are freq, res, the oscillators' levels, am, volume, overdrive, chorus, reverb, parallelmix, noise, delay wet/fb/rateright, sub vol, pw, and the additive formant/focus/stretch/comb/shimmer.

## 1. Defaults after `P.setToDefaults()` (P.java:990-1188)

The modulation slots default to empty (depth 0.5), but slot 1 holds LFO 1 → Cutoff 1 and slot 2 LFO 1 → Pitch, both at depth 0.5 (neutral; the default CC map moves them). Every parameter not listed here is 0.
`CHORUS_LFO_RATE` = 1/12 and `CHORUS_LFO_TYPE` = 0 are fixed, have no path, and can't be set (P.java:1185-1192). `MIDI_VELOCITY_CURVE` has no path either: it is a global setting, default linear.

| path | default | meaning |
|---|---|---|
| /osc/mode · /osc/2/mode | 0 · 0 | BLEP (VA) on both |
| /osc/1/wave · /osc/2/wave | .3333 · .5 | tri · saw (BLEP) |
| /osc/2/tuning · /tuning/fine | .5 · .6667 | 0 st · +1.23 ct |
| /osc/1/tuning · /tuning/fine | .5 · .5 | 0 st · 0 ct (params 362 · 363, from 2026-12-18; older patches have none: untuned) |
| /osc/1/level · /osc/2/level | .7336 · .7336 | gain 0.217 each, −5.4 dB below the top (0.75·v⁴) |
| /osc/1/pw · /osc/2/pw | .5 · .5 | the plain wave: square pulse; sine / tri / saw unbent. The fader is "Shape" (bipolar, centre .5) and shapes every VA wave (clamped .05–.95): pulse width, sine phase distortion (peak at pw; steepness limited to 2 samples per half), triangle skew (peak at pw; near the ends a ramp), double saw (plus a copy |pw−.5| of a cycle later, RMS-levelled; ends ≈ octave saw) |
| /osc/2/keytrack | 1 | on |
| /amp/volume | .79 | ×0.623 (−4.1 dB) |
| /amp/env/1..4 | 0,0,1,0 | 2 ms, 2 ms, full, 2 ms |
| /filter/n/freq | .5 | 1350 Hz (inactive: filters off) |
| /filter/1/type · /filter/2/type | 0 · .1667 | LP24 · LP12 |
| /filter/n/env/amount | .5 | none |
| /filter/n/kbdtracking | .5 | 50 % |
| /filter/parallelmix | .5 | equal |
| /mod/1/rate · /mod/1/amount | .6667 · 1 | 19.6 Hz, full depth |
| /mtx/n/* | slot 1 LFO 1 → Cutoff 1, slot 2 LFO 1 → Pitch, depth .5; the rest empty | none |
| /mod/2/rate · /mod/2/amount | .5 · 1 | 3.87 Hz, full depth |
| /mod/env/2/3 (env2 S) | 1 | |
| /fx/delay/rate · /rateright | .66 · .66 | 381 ms |
| /osc/n/add/formant, /stretch | .5 | neutral |
| /osc/2/exc/excite · /damping | .3333 · .5 | = string 1 |
| /osc/n/exc/decay | 1 | no extra loss |

The full table is in the appendix.

## 2. Modulation matrix (slots, patch format 23)

Design and decisions: `patches/MODMATRIX.md`. Engine: `modules/mod/ModMatrix.java`; the old grid and its conversion: `GridSlots.java`.

**12 slots**, five parameters each, slot n at `391 + 5·(n − 1)`:

| field | path | stored | meaning |
|---|---|---|---|
| Source | `/mtx/n/source` | code ÷ 1023 | codes below, 0 none |
| Target | `/mtx/n/target` | code ÷ 1023 | codes below, 0 none (an empty slot) |
| Depth | `/mtx/n/depth` | 0..1, centre .5 | **VALXC** (quartic, centred) for every slot and target; ramps when edited, not on a patch load |
| Via | `/mtx/n/via` | code ÷ 1023 | a second source that scales the depth, 0 none (×1) |
| Invert | `/mtx/n/invert` | 0 / 1 | the via scales from full to 0 |

- Codes are `round(v·1023)`, fixed: a new source or target needs no migration.
- Depth used = `VALXC(depth) · via01`; `via01` = 1 for none, the unipolar sources as they are, the bipolar ones (LFOs, Key, Turing, Random, Drift) as (x + 1) / 2 (an LFO as via: its shape as named, without its Depth knob); Invert: 1 − via01. Read at the chunk's start.
- Two slots on the same source and target add up. A slot with target 0, source 0 or depth .5 does nothing.
- A change of source, target, via or invert fades the slot out over 6 buffers, takes the new codes, fades in over 6 (`ModMatrix.step`); a patch load takes them at once.
- Defaults (P): slot 1 LFO 1 → Cutoff 1 and slot 2 LFO 1 → Pitch, both at depth .5. The default CC map moves those two depths (`SLOT1_DEPTH` 393, CC 16; `SLOT2_DEPTH` 398, CC 17). The Inits and the style templates keep them there; migrated patches list their real routings from slot 1.
- `/command/slot=<n> <source> <target> <depth> <via> <invert>` sets a whole slot.

**Sources** (codes):

| code | source | range | rate |
|---|---|---|---|
| 1 | LFO 1 | −1..1 × its Depth, **as the shape is named** (Down falls); global targets: the global LFO × the Depth knob alone | per sample |
| 2 | LFO 2 | same | per 16-sample chunk |
| 3, 4 | Env 1, Env 2 | 0..1 (peak = velocity with Vel) | Env 1 per sample, Env 2 per chunk |
| 5 | Wheel | 0..1 | as it arrives |
| 6 | Pressure | 0..1, smoothed | per buffer |
| 7 | Velocity | 0..1 after the curve | note-on |
| 8 | Key | `keyNorm` = log2(f/440)/4, clamped ±1 | note-on |
| 9 | Turing | −1..1, **as the bars** (higher bar = up); per voice with Per Note, else the global line | per chunk |
| 10 | Amp Env | 0..1, its value at the chunk's start | per chunk |
| 11 | Random | −1..1, one per note (kept under legato) | note-on |
| 12 | LPG | the lowpass gate's vactrol, 0..1, in every Amp mode (VCA too) | per chunk |
| 13, 14 | Filter Env 1, 2 | 0..1 | per chunk |
| 15 | Drift | −1..1, each voice its own slow wander: eased segments of 2–5 s (0.2–0.5 per second) between random values; runs all the time, the voice playing or not, never restarted at a note | per chunk |

Global sources (the only ones a global target takes): LFO 1, LFO 2, Wheel, Pressure, Turing.

**Targets** (codes; phases 1 and 3). Every target adds `source · depth` (LFOs as named), except where a law multiplies (Cutoff's LFO factor, Level): `1 + Σ`.

| code | target | law | full depth (|VALXC| = 1) |
|---|---|---|---|
| 1 | Pitch | both oscillators, `f · 2^(4·Σ)` (`P.PITCH_OCTAVES`), LFO 1 and Env 1 per sample | ±48 semitones |
| 27 | Pitch 1 | OSC 1 alone, same law | ±48 st |
| 2 | Pitch 2 | OSC 2 alone, same law | ±48 st |
| 28, 29 | Level 1, 2 | the fader + Σ, clamp 0..1, then 0.75·v⁴, before OSC 1·2 | ±1 |
| 3 | OSC 1·2 | turns the balance of the two gains by π/2·Σ, equal power, stopping at one oscillator alone (`OscLevels.shifted`) | ±1: from one alone to the other |
| 4 | Ringmod | `/osc/2/am` + Σ, clamp 0..1 (not read by an Exciter OSC 2) | ±1 |
| 5 | Noise | `max(0, VALX(noise) + Σ)` | +1 level |
| 6, 7 | Cutoff 1, 2 | `MAXF·(VALX(freq) + fenv·VALXC(envamt) + Σ additive) · keytrack · (1 + lfo1·d + lfo2·d + tm·d)`, clamp 20..21600 Hz; the five newer sources join the additive (Hz) part | additive: +21600 Hz linear; LFOs, Turing: ×0..×2 |
| 8, 9 | Reso 1, 2 | knob + Σ, clamp 0..1 | ±1 |
| 10, 12 | LFO 1 / 2 Depth | knob + Σ (the non-LFO sources first; then each LFO × that stage's amount, clamped), clamp 0..1 | ±1 |
| 11, 13 | LFO 1 / 2 Rate | `rateHz + Σ·499.97`, clamp .03..500 Hz; not with Sync | +500 Hz linear |
| 14 | Level | the voice's gain: `env · (1 + Σ)`, no clamp; LFO 1 and Env 1 per sample | ×0..×2 |
| 15 | Amp Attack | `tA · 2^(6·clamp(Σ, ±1))` at note-on | ÷64..×64 |
| 16 | Amp Decay/Release | Decay at note-on, Release at note-off, the same law | ÷64..×64 |
| 17, 18 | Env Amount 1, 2 | `VALXC(envamt) + Σ`, clamp ±1, per chunk | ±1 (the quartic amount) |
| 19, 20 | Drive 1, 2 | knob + Σ, clamp 0..1, then the knob's curves (gain `1 + 4v⁴`, dry / shaped blend), per chunk | ±1 |
| 21 | Filter 1·2 | raw fader + Σ, clamp 0..1, then the equal-power law, per chunk | ±1 |
| 22 | Spread | knob + Σ, clamp 0..1, per chunk | ±1 |
| 23, 24 | LPG Color, LPG Response | the gate's knobs + Σ, clamp 0..1, per chunk | ±1 |
| 25, 26 | Env 1 / 2 Decay/Release | as Amp Decay/Release, on Env 1 / 2's Decay (note-on) and Release (note-off) | ÷64..×64 |
| 128 + 32·e + k | OSC 1's engine targets (e in `P.OscillatorMode` order: VA 0, Table 1, Additive 2, Exciter 3, FM 4, Granular 5, West 6, Modal 7) | below | |
| 512 + 32·e + k | OSC 2's, the same | | |
| 896 | Delay Time | `base · (1 + 0.5·Σ)` from the global sources (LFOs at their Depth knobs) | ±50 % |
| 897, 898 | Delay Feedback, Amount | knob + Σ, clamp 0..1 (Amount then v²), per buffer | ±1 |
| 899–902 | Chorus Amount, Rate, Depth, Feedback | knob + Σ, clamp 0..1, then the knob's law, per buffer | ±1 |
| 903 | Reverb Amount | knob + Σ, clamp 0..1, then wet v², dry 1 − wet/2, per buffer | ±1 |
| 904 | FX Drive | knob + Σ, clamp 0..1, then the knob's curves, per buffer | ±1 |
| 905 | Out Volume | the master: knob + Σ, clamp 0..1, then v⁴, per buffer | ±1 |
| 906–908 | Turing Rate, Chance, Jitter | knob + Σ, clamp 0..1, per buffer (Rate free only) | ±1 |
| 909 | Reverb Freeze | switch + Σ ≥ .25 = frozen, read once a hop (171 ms); Type Frost only | ±1 |

Engine targets (k): VA Shape 0 (Width, clamp .05–.95, per sample); Table Wave 0 (5 ms smoothing of wheel and pressure, the rest ramped per chunk); Additive Bright 0, Odd/Even 1, Formant 2, Focus 3, Stretch 4, Comb 5 (per 32-sample block); Exciter Excite 0 (centred, ±1, **at note-on**, from the global LFOs at their knobs, Turing, Wheel, Velocity, Key, Random, Drift), Position 1 (2 ms one-pole); FM Amount 0, Feedback 1 (ramped, LFO 1 / Env 1 per sample); Granular Position 0 (wraps), Width 1 (at grain start); West Timbre 0, Index 1 (ramped). Phase 3, each knob + Σ clamped 0..1 once per chunk: VA Sub 1 (its level; above 0 the sub plays); Additive Shimmer 6 (the partials' ratios recomputed when it moves); Exciter Damping 2 (≤ .97), Decay 3; FM Fine 2 (`VALXC + Σ`, ±100 cents at full depth); Granular Density 2, Movement 3, Spray 4; West Symmetry 2, AM 3 (ramped like Timbre). Later: Modal Geometry 0, Brightness 1, Damping 2, Position 3, Timbre 4; on OSC 2 only, FM OSC 1 In 3 (§10a) and, with OSC 1 as the source, Granular Feedback 5, Reverse 6 (§10d). A slot on another engine's target is idle and plays again when the engine comes back.

**Values for typical amounts** (depth value v for an effect e: v = .5 + .5·sign(e)·|e|^¼; 1 − v turns it over):
- **Pitch (all three):** semitones s at source 1 → VALXC = s/48: +8 ¢ .6, +¼ st .634, ±25 ¢ vibrato .642, +1 st .69, +3 st .75, +7 st .81, +12 st .854, +24 st .92, +48 st 1. Pitch drops use v < .5.
- **Filter LFO ±20 %:** .834. ±40 %: .9.
- **Filter env sweep (additive Hz):** +2 kHz .776, +5 kHz .847, +10 kHz .912.
- **Res:** ±.1 resonance .78, ±.25 .854, ±.5 .92.
- **Amp Attack / Time:** octaves o (at source 1) → VALXC = o/6: ×2 .819, ×4 .88, ×8 .92, ×16 .952; mirrored below .5 (÷4 .12).
- **Shape:** ±.2 = .834.
- **LFO rate mod:** ±1 Hz .606, ±5 Hz .658.
- **Classic wheel vibrato:** LFO 1 → Pitch at .642, via Wheel.

**From the grid (format 22 and older):** `GridSlots.toSlots` turns every cell with an effect into a slot, in column order (Pitch first, Amp Time last), the 12 deepest kept. LFO depths turn over on every target but Pitch All and the cutoffs, Turing's on Pitch All and the cutoffs; the plain-curve cells (Env 1 / 2 → PW, Env 1 → Ring) go onto the quartic curve; Pitch All (linear) converts by slope for bipolar sources, `e = d/(4 ln 2)`, and exactly at the ends for unipolar ones, `e = log2(1 + d)/4`; Pitch 2's LFOs and Turing (unipolar) become a bipolar slot at half depth and a shift of OSC 2's Tune. A VA OSC 2's Pitch All took only LFO 1, LFO 2, Turing and Env 1: the other cells go to Pitch 1. The old cells keep their indices without a path, for the migration only.

## 3. Filter (modules/fx/MultiModeFilter.java)

- **Type:** `round(v·5)` (P.java:1376-1378).
  - 0 = LP24 (ladder)
  - .2 = LP12
  - .4 = BP
  - .6 = HP
  - .8 = Notch
  - 1 = "Allpass" (in + (1−damp)·band: a dip at cutoff, not a true allpass) (MultiModeFilter.java:169-182).
- **Cutoff and modulation:** formula in §2. All modulation is **additive in linear Hz**, except the LFOs (multiplicative). Cutoff 0.5 = 1350 Hz, .6 = 2.8 kHz, .7 = 5.2 kHz, .4 = 553 Hz, .3 = 175 Hz.
- **Env amount** `/filter/n/env/amount`: + MAXF·filterEnv·VALXC. Full = +21.6 kHz. Neutral .5. Negative closes the filter. Each filter has its own ADSR (`/filter/n/env/1..4`, loop, velocity).
- **Key tracking** `/filter/n/kbdtracking`: cutoff × (f/440)^VAL, linear exponent (:87). 0 = none, 1 = 1 oct/oct, pivot A4. It multiplies the *whole* modulated sum and is set at note-on only.
- **Resonance:**
  - **LP24:** k = 4·VAL (:125). Self-oscillation near VAL → 1. Passband gain ≈ 1/(1+k), the ladder's standard bass loss: res .25 → −6 dB, .5 → −9.5 dB, 1 → −14 dB.
  - **SVF types:** damp = max(2(1−res^¼), 0.0050), Q = 1/damp (:134). res 0 → Q .5, .5 → 3.1, .7 → 5.9, .8 → 9.2, .9 → 19, ≥.99 → ~200 (rings, never self-oscillates). No passband loss; the peak = Q at cutoff.
- **Drive** `/filter/n/overload` (:146-149): x·(1+4·v⁴) → Padé tanh `x(27+x²)/(27+9x²)`. Blend: dry·VALMIXHIGH + wet·VALMIXLOW, a steep curve:
  - v .25: dry .98 / wet .18
  - v .4: .89 / .45
  - v .5: .71 / .71
  - v .6: .45 / .89
  - v .75: .18 / .98
- **Velocity** `/filter/n/velocity` > 0: filter-env peak (and sustain) × velocity (EnvADSR.java:84-101).
- **Enable** `/filter/n/enable`: on if > 0.
- **Routing** `/filter/parallel`: `round(v·2)`: 0 Serial, .5 Parallel, 1 Per Osc (P.java:1330). From AnalogSynthVoice.java:131-353:
  - **Serial:** (osc1+osc2) → F1 → F2. **Mono**: spread is ignored. With one filter off, the on filter gets the sum.
  - **Parallel:** sum → F1·mixHigh + F2·mixLow. **With one filter off, the other osc leaks through dry**: F1 only = F1(a+b)·mixHigh + **b dry**; F2 only = **a dry** + F2(a+b)·mixLow.
  - **Per Osc:** osc1 → F1·mixHigh, osc2 → F2·mixLow. An osc whose filter is off passes dry at unity.
  - **All off:** L = a + b·width, R = a·width + b.
- **Parallel mix** `/filter/parallelmix`: equal power, sine / cosine (`P.mixGain`, format 19; √ before). F1 gain = cos(π/2·v), F2 gain = sin(π/2·v). 0 = F1 only, .5 = .707/.707, 1 = F2 only; at .01 / .99 the far side is −34 dB.

## 4. Amp, oscillator levels, ring, sync, glide

### 4.1 Envelopes (EnvADSR.java)

- **Times:** `t = max(2, 16000·v⁴)` ms.
  - Attack is a parabola that reaches its peak at ≈ **0.78·tA** (overshoot target 1.05·peak, clipped) (:90-98).
  - Decay and release are exponential: decay from peak to S over tD (:102); release from the current level to **−80 dB** (1e-4) over tR (:119). Audible −20 dB ≈ ¼t, −60 dB ≈ ¾t.
  - time→v: 5 ms .133, 10 ms .158, 20 ms .188, 50 ms .236, 100 ms .281, 200 ms .334, 300 ms .37, 500 ms .42, 1 s .5, 2 s .595, 4 s .707, 8 s .841, 16 s 1.
- **Delay** (`/filter/n/env/delay`, `/mod/env/delay`, `/mod/env/2/delay`, 471-474, since 2026-12-23, no format change: 0 = off, older patches play as before; not on the Amp Env): the attack starts 16000·v⁴ ms after the note-on, the envelope at 0 until then. Once a note, not per loop, always in time (Sync doesn't touch it), not scaled by the matrix (Env 1 / 2 Decay/Release). A note let go before it is over never starts the envelope; a legato note doesn't restart it.
- **One Shot** (`/filter/n/env/oneshot`, `/mod/env/oneshot`, `/mod/env/2/oneshot`, 475-478, since 2026-12-23, no format change: 0 = off; not on the Amp Env, which has Strike): every note plays Delay, attack, decay to S over tD and straight on into the release over tR, once, whatever the key does: note-off is ignored, during the Delay too. S is the level where the slope changes; at S = 1 the decay is a hold of tD. The release time and its matrix factor are taken at note-on. The run ends early with its voice (the Amp Env's release). Not with Loop (Loop wins, note-off then works as usual).
- **Sustain = v⁴** (:196-198): −3 dB .917, −6 dB .841, −9 dB .772, −12 dB .708, −18 dB .596, −24 dB .5.
- **Velocity** `/amp/velocity` > 0: peak = vel and sustain = S·vel (linear, so vel 64 = −6 dB). Off: peak 1.
- **Loop** (`/amp/env/loop`, `/filter/n/env/loop`, `/mod/env/loop`, `/mod/env/2/loop`) > 0: sustain is ignored. Attack → decay to −80 dB over tD → retrigger, repeating while the key is held. Period ≈ 0.78·tA + (audible part of tD). Release as normal (:38-58, 101).
- **Strike** (`/amp/env/strike`, 390, the Amp module's switch; 0 in older patches): every note plays attack and a decay to −80 dB over tD, then ends; Sustain, Release and note-off are ignored, so a tap and a held key sound the same. Not with Loop (Loop wins, note-off then works as usual).
- **Lowpass gate** (`/amp/lpg/*`, 387-389; Mode 0 in older patches: VCA, unchanged): a vactrol follows the amp level (envelope × LFO / wheel volume terms): one pole, rising with τ = 0.5 + 4.5·Response ms, falling with τ = 0.02·30^Response s (20 … 600 ms; .4 = 78 ms), twice as slow near closed (τ / (.5 + .5·level)). Its level L opens a two-pole lowpass (two TPT one-poles, 12 dB/oct, no resonance) on the voice's stereo output after the filters, the voice's last stage (so a resonant filter's ring darkens as the gate closes): fc = 20 Hz · (top / 20 Hz)^L, top = 200 Hz · 100^Color (200 Hz … 20 kHz; .7 = 5 kHz). **Mode** 0 VCA (no gate), ½ **LPG** (L is also the voice's gain, in place of the envelope: the note rings on after the envelope as L falls; the voice ends below −70 dB), 1 **LP** (lowpass only, the envelope's gain). Labels: Response as the fall time, Color as the top in Hz. **Make-up gain** (since 2026-12-24, LPG and LP): what the lowpass takes at the level the note is held at (velocity × Sustain, `EnvADSR.heldLevel`; the peak for a strike, a loop or a Sustain below about fader .5) is given back, estimated from the oscillators' sounding pitches × 1.6 (routings and bend in, a synced OSC 2 at OSC 1's, above ~5 kHz counted less) and levels, at most +18 dB: LPG and LP are about as loud as VCA, only darker. Below that level the gain stands still, so the closing is unchanged. Sounds with their energy far above their pitch (bells, highpassed ones) still lose level.
- **Sync** (MIDI clock, `/…/env/sync` 234-241, off by default): with Loop on, one loop lasts the note values of the Attack and Decay faders together, 1/4 + 1/2 = 1/2D (until format 30 Decay's alone, with the attack a time in it; `sync.NoteValues`: 24 steps from 1/32T up to 4 bars D, Decay 0 = 1/32T, 1 = 4 bars D) counted in beats from the note's attack (`EnvADSR.followBeat`), so loops stay with a synced Retrig LFO through tempo changes and clock corrections. The rise to the peak lasts the Attack's (25 steps, `NoteValues.riseIndex`: the bottom one 2 ms and no length of its own, then the same 24); the decay fades to −80 dB in what is left. The matrix (Amp Attack, the Decay / Release targets) doesn't scale either. Without Loop, Sync does nothing.
- **LFO Sync** (`/mod/n/sync`): one cycle = the Rate fader's note value (top = 1/32T, bottom = 4 bars D); the phase comes from the clock's beat position, so all voices agree and Start returns to the bar; Retrig starts the cycle at the note-on instead. Matrix rate modulation is ignored while synced. S&H: one new value per cycle.
- **Delay Sync** (`/fx/delay/sync`): Time / Time R in note values from 1/32T to 1 bar (0 → 1/32T, 1 → 1 bar), halved until they fit the 2.5 s line (a bar below 96 BPM; free times still scale to 2 s). Without a clock: 120 BPM, or the last tempo heard.

### 4.2 Gain staging (AnalogSynthVoice.java:565-570; AnalogSynth.java:172-181)

```
oscNVol = 0.75 · (/osc/n/level)⁴     (.8 → .307 = −3.9 dB below the top, .7336 → .217, .9 → .492, .7 → .18)
```

Before patch format 27 a mix and a Gain: Level 1 = gain·cos(π/2·mix)^¼, Level 2 = gain·sin(π/2·mix)^¼ (`OscLevels.setMix`).

```
sub     = 0.75 · (/osc/sub/volume)⁴   (its own, whatever the oscillator's level)
```

Raw oscillator RMS:

| source | RMS | file:line |
|---|---|---|
| BLEP saw | .577 | |
| BLEP sine | .707 | |
| BLEP triangle | ≈ .577 | |
| **BLEP pulse 50 %** | **1.0 (+4.8 dB vs saw)** | BlepOscillator.java:207-218 |
| Wavetable frame | .5, peak ≤ 1.25 | WaveTables.java:52-53 |
| Additive | .577 (Σa² normalised to .8165); raw peak can reach 3 | AdditiveOscillator.java:55,446-450 |
| Exciter | burst peak ≤ 1, then decays | |

- **Noise** (`/osc/noiselevel`): uniform ±0.5·v⁴, **not scaled by the oscillators' levels**. It is **added to both osc buses**, so in serial / all-off routing it sums to ±1·v⁴ (AnalogSynthVoice.java:571,677-686).
- **Master:** `(/amp/volume)⁴·1.6` (.79 → .623, .85 → .835, .9 → 1.05), **×4 with the Exciter on both oscillators** (in a mixed pair the ×4 is on the Exciter's own level and, on OSC 1, on the ring's carrier instead) (`P.EXCITER_OUTPUT_TRIM`, +12 dB, since patch format 12: its strings are that much quieter at full Gain; older Exciter patches load with Volume × 4^-¼). Then the limiter, then the soft clip (§11).

### 4.3 Sub oscillators (BLEP, one per oscillator)

- `/osc/sub/volume`: 0.75·v⁴, the levels' law, added after OSC 1's level: the same fader position as Level 1 is the same gain, and it stays when OSC 1 is turned down. Format 27; from 15 on linear and times Gain⁴ (migrated: gain·v^¼); before 15 it was added to OSC1 before osc1Vol and went silent with the mix on OSC 2 (migrated: × √(1 − mix)).
- `/osc/sub/divide`: divisor N = 2 + round(3·VAL): 0 = ÷2 (−1 oct), ⅓ = ÷3 (−19 semitones, an octave and a fifth), ⅔ = ÷4 (−2 oct), 1 = ÷5 (−27.9 semitones, two octaves and a major third). A divider: OSC1's wraps are counted 0..N−1 and the sub's phase is (count + OSC1 phase) / N, so it stays locked to OSC1. Patch format 14; before, `/osc/sub/low` > 0 meant −2 oct (migrated to ⅔).
- `/osc/sub/wave`: 3 steps, VAL < .25 naive triangle ±1, < .75 PolyBLEP saw ±1 (rising, its drop on an OSC1 wrap), else PolyBLEP square ±1. Was `/osc/sub/square` (0 triangle, 1 square, the same values; no format change).
- It follows OSC1's modulated pitch, and it is part of the ring-mod carrier at min(1, v⁴ / 0.4096) (BlepOscillator.java processBuffer1st). With Per-Osc routing it goes through Filter 1 with OSC 1.
- **OSC 2's own:** `/osc/2/sub/volume`, `/divide`, `/wave`, the same laws and values; it needs VA on OSC 2 (OSC 1 can have any engine). It divides OSC 2's cycles, so it follows Tune, Pitch 2 and Key Follow; with `/osc/2/sync` on it divides **OSC 1's** cycles (the pitch one hears) and holds still while OSC 2 is swept. At a level of its own, **not ring-modulated**, through Filter 2 with Per-Osc routing. New with default 0, no format change.

### 4.4 Ring (`/osc/2/am`)

Applies to every engine's OSC2 / string 2 (BlepOscillator, WaveTableOscillator, AdditiveOscillator, ExciterOscillator).

- **A depth:** OSC2 slot output = `(OSC2 + sync fade)·(1 − d + d·OSC1raw)·osc2Vol`, d = `clamp01(VAL(am) + Σ src·depth)`. 0 = plain OSC2, 1 = OSC1 (+sub) × OSC2, AM between. OSC1 is still output separately at osc1Vol.
- **The ratio is OSC2's pitch:** Tune / Fine (±24 st), `/osc/2/keytrack` 0 for a fixed carrier (BLEP), Pitch 2 matrix for sweeps. Unison = ×1, −12 st = ×½, +7 st ≈ ×1.5, +12 = ×2, +19 ≈ ×3, +24 = ×4.
- Glide and sync work as without ring (sync is applied before the product).
- Additive: the depth is control rate (one value per 32-sample block). Exciter: only the base knob counts.
- The full product is quieter than plain OSC2 (two saws: about 5 dB).
- **Before patch format v7** it was a frequency setting: any value > 0 (or any ring matrix depth ≠ 0.5) switched to the full product, OSC2's frequency = target·4·amount, no glide, no sync. `PresetHandler.ringFromV6` converts: depth 1, the ratio into Tune / Fine, Sync off, matrix Ring depths moved to Pitch 2 (÷ the old amount) where that cell is free; Velocity (no Pitch 2) stays on Ring.

### 4.5 Sync, keytracking, tuning, glide, mono

- **Sync** `/osc/2/sync` > 0: OSC2 phase is reset at OSC1's cycle start, with an 8-sample anti-click fade. It also works with ring (since v7). To hear it, tune OSC2 above OSC1 or sweep pitch 2. Exciter: tap jump (string keeps ringing).
- **`/osc/2/keytrack`** = 0: OSC2 is fixed at C4 = 261.6 Hz (plus tuning). **BLEP only** (BlepOscillator.java:109-117).
- **`/osc/2/tuning`** `round(c·24)` st, plus fine VALXC·100 ct. Applies to OSC2 / string 2 in all modes (`P.detuneCents`; `OscillatorBase.setTargetFrequency`). **`/osc/1/tuning`** (and `/fine`) the same for OSC1 / string 1, each against the played key, at note-on and on a change (no per-sample cost, no matrix column: Pitch moves both). OSC2 synced follows OSC1's tuned cycles; OSC1's sub divides them.
- **Glide** `/osc/gliderate` > 0: linear in Hz, from the last triggered note (global, also in poly) (OscillatorBase.java:57-79).
  - **OSC1** untuned takes **v⁴ seconds** whatever the interval: .5 = 62 ms, .6 = 130 ms, .7 = 240 ms, .8 = 410 ms, .9 = 656 ms, 1 = 1 s. Label: that time, "Off" below 0.05 ms.
  - A tuned oscillator (OSC2, or OSC1 with `/osc/1/tuning`) starts at the previous note's *undetuned* frequency and uses the step size of the undetuned interval, but travels to its *detuned* target. With a coarse tuning it slides much longer (e.g. ~19× for a 1-semitone step with OSC2 +12 st).
  - A repeated note has step 0 and jumps.
- **Mono** `/osc/mono` > 0: one voice. While other keys are held, a new key is legato (no envelope retrigger). Releasing a key returns to the last held key, legato (AnalogSynth.java:251-305).
- **Unison** `/osc/unison`: n = `1 + round(v·7)` voices play each note, capped by Settings' Polyphony, taken at each note-on. In poly the voices are shared out in groups: `Polyphony / n` notes, rounded down (of 8: 2 → 4 notes, 3 and 4 → 2, from 5 one; of 6: 2 → 3 notes, 3 → 2, from 4 one). **Detune** `/osc/unison/detune`: the outermost voices ±`v²·50` ct (.5 = ±12.5), the inner ones closer together, live. Level 1/√n per voice, so the note keeps its loudness (plucked and struck engines gain up to ~6 dB at the attack). **Spread** places the voices left and right too, in every routing (0 = all in the middle). Voices share Glide, the Turing step, Random and the LFOs' phase; Drift is each voice's own.

## 5. FX

Chain: overdrive → bass boost → chorus → delay → reverb → ×volume → limiter → soft clip (AnalogSynth.java:148-181).

| param | formula | tasteful |
|---|---|---|
| `/fx/overdrive` | gain 1+5·VAL. out = x·dry + (gx/(1+abs(gx)))·wet, steep blend as filter drive. 2× oversampled (DistortionExp.java:34-36,77) | .15–.3 grit, .5 = half dry/half wet, gain 3.5 |
| `/amp/bassboost` | + 80 Hz resonant BP × VAL, then × 1/(1+VAL): +10 dB @80 Hz at .5, +14.6 at 1 (BassBooster.java:35-46) | .2–.4 |
| `/fx/spread` | width = 1−VAL: splits OSC1 → L, OSC2 → R (Parallel with both filters on: F1 → L, F2 → R). Mono in serial routing (AnalogSynthVoice.java:131-353,631) | .3–.7 |
| `/fx/chorus/drywet` | wet = v², dry = 1−wet/2 (format 9 and older: wet = v, migrated as √v). Mono sum HP 100 Hz, 0..25 ms delay swept by a fixed **0.067 Hz** sine. R gets −wet, so wet partly cancels in mono (Chorus.java:37-72) | .45–.63 (wet .2–.4) |
| `/fx/chorus/rate` | factor 8^(2v−1) on the type's LFO rates (×⅛ … ×8, .5 = ×1 = as before): Sweep .067 Hz (bottom clamps at the LFO's .03 Hz), Ensemble .63 / 5.9 Hz, Flanger .2 Hz. Label: the slow rate in Hz | .35–.65 |
| `/fx/chorus/depth` | factor k = 2v on the delay swings (.5 = ×1): Sweep ±12.5 ms (0..50 ms at ×2, centred at half its travel), Ensemble ±1.3 / ±0.12 ms, Flanger from 0.2 ms up to 0.2·10^k ms (2 ms at .5, 20 ms at 1); 0 = a static delay. Label: the slow swing in ms, the Flanger's longest delay | .3–.7 |
| `/fx/chorus/ensemble` (Type) | 0 **Sweep**, .5 **Ensemble**, 1 **Flanger** (`P.ChorusType`; until format 20 a switch, > 0 Ensemble, migrated to .5). Ensemble: three taps around 7 ms, each moved ±1.3 ms at 0.63 Hz and ±0.12 ms at 5.9 Hz, taps 120° apart; L = (t1 + ½t2)·.75·wet, R = (t3 + ½t2)·.75·wet, no inversion (mono-safe). Same level as the sweep within 0.5 dB, same Pi load. Flanger: one tap a side, swept by a triangle exponentially (notches move evenly in pitch) between 0.2 ms and the Depth's top, R 90° behind L; each side feeds its tap back (`/fx/chorus/feedback`); wet × (1 − ½·abs(fb)). Same level as the sweep within ~1.5 dB while it sweeps; static (Depth 0) at full feedback a comb peak can be +15 dB. Same cost as the others. Default 0 | Ensemble for string machines and choirs; Flanger for jets on pads, drums, guitars-ish plucks |
| `/fx/chorus/feedback` | Flanger only (greyed otherwise): fb = (2v−1)·0.9, bipolar, .5 = none. + rings (jet, peaks at multiples of 1/delay), − hollow (peaks at odd multiples of 1/(2·delay)). Label: fb in %. Default .5 | ±.3–.7 |
| `/fx/reverb/oneknob` (Amount) | wet = v², dry = 1−wet/2 (Freeverb.updateSettings; format 8 and older had wet = v^0.7, migrated as v^0.35). Before format 8 it also set the room: v7 patches load with Size = v, Damp = 1−.9v (`PresetHandler.migrate`; a knob at 0 keeps the default room) | .45–.62 (wet .2–.38) |
| `/fx/reverb/size` | comb feedback = .7+.28·(.15+.9v): .742–.994; RT60 ≈ 0.7 s at 0, 1.4 s at .5, 4.1 s at .84, 33 s at 1, from the comb loop only (damping shortens the highs) (label: `Freeverb.decaySeconds`). Default .5 | .3–.7 |
| `/fx/reverb/damp` | comb damping .4·v: 0 bright, 1 dark. Default .55 | .3–.7 |
| `/fx/reverb/width` | Freeverb width: 1 full stereo (default, as before format 8), 0 mono tail | |
| `/fx/reverb/predelay` | 250·v² ms before the tail (0 off, .2 = 10 ms, .5 = 63 ms, 1 = 250 ms); cleared by Panic | .2–.5 |
| `/fx/reverb/type` | 0 **Room** (Freeverb: 8 parallel combs + 4 allpasses a side; its longest comb flutters at ~30 Hz, the metallic ring), ½ **Frost** (next rows), 1 **Plate** (`PlateReverb`, Mutable Instruments Elements' plate: 4 input allpasses, a modulated figure-eight loop, no comb ring). Same Amount, Width, Pre-delay laws and wet level (±1 dB); Size sets the same RT60 but never below 1.4 s (`PlateReverb.decaySeconds`, the label follows the type); Damping sets the loop low-pass, .97 − .67·v at 32 kHz (0 bright, 1 dark). Pi 3B: Plate 1.8 % of a core, Room 3.5 %. Default 0 (older patches unchanged) | Plate for pads, keys, anything long; Room for short rooms |
| Type Frost (`FrostReverb`) | the input's spectra, one per 171 ms, 34 s of them; 17 half-octave bands each play snippets out of it, crossfaded, with random phases. The wet comes .35–.5 s late and has no attacks. Amount as the others; Size is **Memory**: snippets from up to .17·2^(6.3v) s back (.17 s at 0, 1.5 s at .5, 13 s at 1), each .35·2^(5·(.2+.5v)) s long; Damping tilts the tone (.4 − v: neutral at .4, dark above); Width the bands' places; Pre-delay has no effect. Pi 4B: 2 % of a core, on a thread of its own | Memory .3–.8; pads, drones, sparse plucks |
| `/fx/reverb/shimmer` | bipolar, Frost only. Right: snippets an octave up over the first quarter, then + fifth, minor seventh, ninth above that, one a quarter; left: an octave down. ½ off | .55–.7 |
| `/fx/reverb/freeze` | Frost only: stops listening, plays on with what the Memory holds. Takes hold 1 s after the sound began, so a patch stored with it on isn't silent | matrix: Wheel at + depth |
| `/fx/delay/type` | 0 tape, > 0 digital | |
| `/fx/delay/wet` | wet = v² (format 9 and older: wet = v, migrated as √v); out = in·(1−wet) + delayed·wet. **Line input = L+R** (+6 dB for centred sound). wet 1 = no dry | .39–.55 (wet .15–.3) |
| `/fx/delay/feedback` | linear VAL. Decays for any fb < 1; 1.0 holds forever. Build-up under sustained input: digital 1/(1−fb), tape 1/(1−fb²) | .25–.5 |
| `/fx/delay/rate` | T = 2000·(.001+.999·v⁴) ms: 125 ms .498, 250 ms .594, 375 ms .657, 500 ms .707, 750 ms .782 | |
| `/fx/delay/rateright` | right tap time, **digital only** | |

- **Tape** (TapeDelay.java:44-87): ping-pong. The L line = input + R feedback, the R line = L feedback only, so echoes are L at T, R at 2T, L at 3T. Time changes glide (~290 ms half-time). A patch load glides from the previous patch's time. The time starts at 0 only in a fresh engine or after a delay-type switch or All Sound Off (`initPatch`). PatchReport builds a fresh engine, so its tape renders start with a glide from 0. Ignores rateright.
- **Digital** (DigitalDelay.java:47-92): L/R taps with their own times and self-feedback; both lines get L+R.
- **Limiter** (AnalogSynth.java:90; Limiter.java): threshold 1.0, applied **after** the volume. 1.5 ms lookahead: the gain is down when the peak arrives, so nothing passes above the threshold; release 1 s.
- **Soft clip:** linear up to **0.9**, then rounds toward 1 (AnalogSynth.java:49-76).

## 6. LFO (modules/mod/LFO.java)

- **Type:** `(int)(v·5)`, **truncating** (:213,227). Values: 0–.199 SIN, .2–.399 TRI, .4–.599 RAMP UP, .6–.799 RAMP DOWN, .8–.999 SQR, **exactly 1.0 = S&H**. Use .1/.3/.5/.7/.9/1.0.
- **Shapes** (:28-79):
  - Sine is a cosine and triangle peaks at phase 0, so both **start at +1** after reset.
  - Ramp up starts at −1, ramp down at +1.
  - **Square is unipolar 0/1**: 0 for the first half, so it only modulates one way.
  - S&H: lowpassed random values ≈ ±.93, stepping at the rate.
- **Rate:** .03·(500/.03)^v Hz. Default LFO 1 .6667 = 19.6 Hz, LFO 2 .5 = 3.87 Hz. Rate modulation is linear Hz (§2).
- **`/mod/n/reset`** > 0: the voice's LFO (and the global one) restarts at phase 0 on note-on (AnalogSynthVoice.java:430-431; AnalogSynth.java:290-295). Without it, each voice's LFO runs only while that voice sounds, so phases drift apart.
- **Global LFO:** a separate synth-wide pair drives the global targets (Delay Time) and the exciter's note-on Excite, at its Depth knob alone (format 23; before, the last processed voice's modulated amount). Its rate follows the last processed voice's LFO Rate slots.
- **Amount:** see §2 (LFO 1 / 2 Depth targets; either LFO on either Depth).

## 7a. Turing machine (modules/mod/TuringMachine.java)

A looping line of step values; its matrix row has LFO 2's targets (plus LFO 2 amount and rate), scaled the same way but without an amount.

- **Length** `/turing/length`: 2 + round(v·14) steps. Default .4286 = 8.
- **Rate** `/turing/rate`: .05·800^v steps per second. Default .6 = 2.76 Hz. With **Sync** `/turing/sync`: one step per note value (as LFO Rate, `NoteValues.lfoIndex`), counted from beat 0, so step 1 falls on the bar.
- **Per Note** `/turing/key` > 0: no clock; every note-on (legato too) takes the next step and that voice holds it. The shared value (delay time, Exciter excite) follows the last note.
- **Chance** `/turing/chance`: probability that a step changes as the line comes round to it. 0 = the loop repeats exactly.
- **Jitter** `/turing/jitter`: how far a change moves the step towards a fresh random value (uniform −1..1); 1 = a new value. Default .5.
- **Steps** `/turing/step/1..16`: the line itself, 0..1 = −1..1. The engine writes them as it plays (Chance), the patch stores them; they are not an edit (no patch-modified dot). Defaults: a fixed random line (seed 0x7E57).
- **Lag** `/turing/lag` (since 2026-12-19, no format change: 0 = off, older patches play as before): slews the output from step to step, one pole, time constant (to 63 %) 5·1000^v ms for v > 0, so 5 ms … 5 s (.2 = 20 ms, .4 = 79 ms, .6 = 0.32 s, .8 = 1.26 s); a step then takes about 3× that to arrive. Label: "Off", ms, s. At 0 the output only de-clicks (moves ¼ of the way per 16-sample block, ~1.5 ms), bit-identical to before. Against the Rate it rounds the stairs off (lag ≈ step length) and, longer, smooths the line towards its mean, so it swings less: at 2.76 steps/s, .6 swings about ±.55 of ±.9, .8 about ±.2. With **Key** each voice slews its own held value to its note's step, like a glide: a sounding voice (legato, mono, a retrigger) goes on from where it is, one from rest starts where the shared value is; the shared value (delay time) slews too. What is read at note-on takes the note's step at once: the Exciter's Excite (`P.TURING_KEY_STEP`) and the Amp Env's Attack / Time. The header's bars show the stored steps, not the lagged output.
- Without Lag the output glides to a new step over ~1.5 ms (de-click); with Key a note starts on its step.

## 7. Mod envelopes

- **Mod env 1:** `/mod/env/1..4`, loop `/mod/env/loop`, `/mod/env/velsens`.
- **Mod env 2:** `/mod/env/2/1..4`, `/mod/env/2/loop`, `/mod/env/2/velsens`.
- Same law as §4.1. S is v⁴.
- velsens > 0: peak and sustain × velocity (AnalogSynthVoice.java:428-429).
- Defaults: env 1 A=D=S=R=0, so it is a 2 ms blip, useless until set. Env 2 S = 1 (a gate).
- They trigger with every note; the voice queues a retrigger with a 10 ms fade.

## 8. Additive (modules/osc/AdditiveOscillator.java)

24 partials (k = 1..24), faded out at 0.34–0.40·SR. Levels are normalised to Σa² = .8165² with peak Σa ≤ 3 and make-up ≤ 4×. Decay is applied after normalisation (:446-452).

| control | path (OSC1 / OSC2) | law |
|---|---|---|
| Bright | `/osc/n/wave` | level k^−α, α = 6·(1−v)² (:188-191). v = 1 flat, **.592 ≈ saw (α 1)**, .423 α 2 (tri-like slope), 0 ≈ sine |
| Odd/Even | `/osc/n/pw` | b = c. b < 0: even × (1+b), so 0 = **odd only**. b > 0: odd (k ≥ 3) × (1−b), so 1 = **fundamental + evens**. .5 neutral (:194-203) |
| Formant | `/osc/n/add/formant` | peak centre at partial 1 + 23v, linear (format 13; was 2^(5v)): 0 → k 1, .13 → 4, .3 → 8, .5 → 12.5, .65 → 16, 1 → 24 |
| Focus | `/osc/n/add/focus` | 0 = formant **off**. Width (exp(−x²) scale) 6 − 5.55·focus partials: ±6 … 0.45 (one partial alone). Off-peak floor (1−.98·focus), −34 dB at 1 |
| Stretch | `/osc/n/add/stretch` | ratio k^(1+.35c³). .5 harmonic, .75 → k^1.044, 1 → k^1.35 (bell), 0 → k^0.65 (:229-233) |
| Comb | `/osc/n/add/comb` | gain .5+.5cos(2π·i·.5v²), i = k−1, fundamental kept. 1 = even partials notched (:220,229) |
| Contour | `/osc/n/add/contour` | bipolar, format 20 (was the shared Decay, `/osc/add/decay`). **c ≤ .48 decay:** v = c/.48, partial k × 2^(−r·t·log2 k), r = 40·(0.1/40)^v halvings/s per octave of k: c .05 → 22, .14 → 6.6, .24 → 2, .48 → 0.1 (label "↓ 1/r", the halving time of partial 2). **.48–.52 static** (default .5). **c ≥ .52 swell:** partial k × k^(−d), d from 10 (partial 2 at −60 dB) halving log2 10 times per τ, so d = 1 (half open) at τ = 0.01·300^w s, w = (c−.52)/.48: 10 ms … 3 s (label "↑ τ"). Old Decay v → c = .48·v, 0 → .5 |
| Shimmer | `/osc/n/add/shimmer` | fixed random detune per partial ±1 %·v², fundamental exact (:269-270); per oscillator since format 20 |
| wavedest, pwdest | 189–192, no path since the slots | what the old grid's two Additive columns modulated, `round(v·5)`: 0 Bright, .2 Odd/Even, .4 Formant, .6 Focus, .8 Stretch, 1 Comb; read by the format 23 migration only (every Additive control is a slot target of its own) |

- With Level 2 at Off, OSC2 is paused (:559).
- Ring and sync work as in §4.4–4.5.

Starting points (unmeasured; check with PatchReport):
- **Organ:** bright .45–.55, odd/even .15–.3 (odd-heavy), focus 0, stretch .5, comb 0, decay 0, amp S 1.
- **Bell:** bright .6–.7, stretch .85–.95 (k^1.12–1.25), decay .2–.35, shimmer .2, amp A ~.15, S ~.5 (−24 dB), R .6.
- **Choir/vowel:** bright .55, formant .1–.25 (partials 3–7), focus .5–.7, shimmer .3–.5, LFO 1 slow, delay/reverb.

## 9. Exciter (modules/osc/ExciterOscillator.java)

| control | path | law |
|---|---|---|
| Excite string 1 / 2 | `/osc/1/wave` / `/osc/2/exc/excite` | c = VALC: sine (+2nd harmonic) vol max(−c,0), saw 1−abs(c), filtered gaussian noise max(c,0). Faded over one period, DC removed, peak normalised to ≤ 1 (:117-179). 0 sine, .5 saw, 1 noise |
| Damping string 1 / 2 | `/osc/1/exc/damping` (before format 16 `/osc/2/wave`) / `/osc/2/exc/damping` | loop one-pole LP y = (1−d)x + d·y[n−1], d = min(VAL, .97) (:63,252-253,327). 0 bright, .97 dull |
| Decay | `/osc/n/exc/decay` | T60 = 0.05·600^v s; **1 = no extra loss** (:200-202,278). .25 = .25 s, .5 = 1.2 s, .6 = 2.3 s, .7 = 4.4 s, .8 = 8.4 s, .9 = 15.8 s |
| Position | `/osc/n/exc/position` | pluck point β = v/2 (0 off, 1 = middle, notches even harmonics). A notch on the string's output, y = s − s(β·period ago), that fades in over v 0–.04; the level is fixed per note at the fader's value. Modulated by the PW n column: `v + Σ src·d` (Env 1/2 on VALC), followed in 2 ms |

- String 2 is tuned by `/osc/2/tuning` and `/osc/2/tuning/fine`, string 1 by `/osc/1/tuning` and `/osc/1/tuning/fine`. Pitch-2 mods apply to string 2.
- The two strings are mixed by `/osc/1/level` and `/osc/2/level`.
- LFO, Turing, Wheel, Velocity, Key → Wave n shift Excite **once at note-on** (the LFOs and Turing as their global values): a per-note timbre variation, no re-excitation (`ExciterOscillator.trigger`). Env 1 / 2 and Pressure don't reach it. The depth adds to VALC (±1), so a depth d moves Excite by d/2 of the fader travel.
- Velocity has no effect inside the string. Use amp/filter velocity or vel → filter.
- **Damping 0 + Decay 1 = a lossless loop that rings until the amp release.**
- For plucks: amp S = 1, decay < 1 or damping > 0, R ~.3–.45.

## 10. Wavetable (WaveTableOscillator.java, WaveTables.java)

- **Set:** `(int)(v·8)`, **truncating** (7 sets before patch format v6, which rescales), capped at 126/127 (WaveTables.java:246-249; P.java:1199-1201).

| set | frames | bin centre |
|---|---|---|
| Sync | 64 | .0625 |
| Reso | 48 | .1875 |
| Bits | 40 | .3125 |
| Glass | 48 | .4375 |
| Scan | 24 | .5625 |
| Vowels | 33 (u o a e i at 0, .25, .5, .75, 1) | .6875 |
| Keys | 10 | .8125 |
| Fold | 24 | .9375 |

  (Until 2026-12-16 the first six were Gap Saw, Hollow, Metal, Octave, FM and
  a five-wave Vowels.) Every set but Keys is one timbre changing
  (`tools/gen_table_sets.py`, `tools/gen_fold_wavetables.py`):
  - **Sync**: a saw restarted every cycle, slave ratio `1 + 5.5·w^1.2` (1 plain
    saw … 6.5), plus .35 of the master saw, which keeps the fundamental.
  - **Reso**: a Casio CZ resonance, a peak at harmonic `1 + 15·w^1.4` under a
    falling ramp; 0 is near a sine, dull.
  - **Bits**: a bending sine held for 40 → 5.2 steps a cycle and rounded to
    12 → 3 levels; the fundamental stays strong.
  - **Glass**: the fundamental and three lone partials wandering over the
    harmonics (3-10, 7-23, 15-38), turning at 0, .25, .5, .75, 1.
  - **Scan**: 24 very different AKWF waves ordered by likeness, each about
    .043 of Wave apart: the one set that jumps.
  - **Vowels**: four formants per vowel, true at C3 (131 Hz); they move with
    the note, so it talks best from C2 to C4.
  - **Fold**: a sine through a triangle wavefolder: Wave 0 → ~.70 (frames
    1-17) folds deeper, gain 1 → 9 in even steps, odd harmonics only;
    ~.74 → 1 (frames 18-24) bias the fold off centre, even harmonics take
    over. Several depths null the fundamental (gain 2.5, 4.5, 6.5, 8.5:
    Wave ≈ .13, .30, .48, .65), so the low end dips there.
- **Movement:** the Wave fader, wheel and pressure (once an audio buffer) are
  smoothed over 5 ms, and their sum with Env 2, LFO 2 and Turing (once per
  16 samples) ramps: steps hissed. LFO 1 and Env 1 run per sample.
- **Position:** pos = wave·(frames−1). Linear crossfade of the two neighbouring frames, × a level compensation 1+comp·w(1−w) (WaveTableOscillator.java:133-147). Bands are half-octave, band-limited: a band keeps the harmonics below SR − 6 kHz at its top note, so aliasing folds back above 6 kHz (18 kHz before 2026-12-18).
- **Ring and sync** as §4.4–4.5. The sync reset reads phase 0 of the current frame blend. PW has no effect.

## 10a. FM (FmOscillator.java, FmWaves.java; since patch format v11)

Two modulator → carrier pairs: OSC 1 and OSC 2 each one pair; Mix, Ring, OSC 2 Tune / Fine / Pitch 2, Sync (resets both operators of pair 2) and glide work between them as in the other engines. Phase modulation, as on the OPL chips.

| path | law | default |
|---|---|---|
| `/osc/n/fm/ratio` | modulator : carrier, steps `round(v·19)` of 0.25 0.5 1 1.5 2 3 4 5 6 7 8 9 10 12 14 16 20 24 28 32 (step k at k/19) | 2/19 (×1) |
| `/osc/n/fm/fine` | modulator detune, VALXC·100 cents (±100 at the ends, quartic) | .5 |
| `/osc/n/fm/amount` | index = 12 rad · v² (v = fader + Wave n column), × Key × Contour | .35 (1.5 rad) |
| `/osc/n/fm/feedback` | modulator self-modulation, 2.6 rad · v² over the mean of its last two outputs; noise from about .8 | 0 |
| `/osc/n/fm/modwave`, `/carwave` | `round(v·7)`: Sine, Half, Abs, Pulse, Alt, Camel, Square, Log Saw (the OPL3's eight; Log Saw is the OPL's exponential ramp) | 0 |
| `/osc/n/fm/contour` | bipolar, format 20 (was the shared Decay, `/osc/fm/decay`). **c ≤ .48 decay:** index half-life 0.02 s · 500^(c/.48) (20 ms … 10 s). **.48–.52 static.** **c ≥ .52 swell:** index × (1 − 2^(−t/τ)), τ = 0.01·300^w s, w = (c−.52)/.48 (10 ms … 3 s). Restarts at note-on, legato keeps it running. Old Decay v → c = .48·v, 0 → .5 | .5 |
| `/osc/n/fm/key` | index × 2^(−2·VALC·k), k = octaves from A4 / 4 clamped ±1: +1 = ×¼ four octaves up and ×4 four down; 0.5 = off; per oscillator since format 20 | .5 |
| `/osc/2/fm/osc1` | OSC 2 only: OSC 1's raw signal (any engine, before Level 1, an Exciter's ×4 undone, clamped ±2) as a modulator, 12 rad · c², c = 2v − 1 (v = fader + slots on OSC 1 In 2, clamped 0..1): c < 0 into the modulator's phase (the stack M1→C1→M2→C2), c > 0 into the carrier's beside its own modulator. Label "M 3.8" / "C 3.8" in radians. Not scaled by Key or Contour, no cap: it may alias into noise, on purpose. Into the modulator it only sounds with OSC 2's Amount up. OSC 1's Tune is its operators' ratio (+12 = 2:1, +19 and +2 ¢ = 3:1) | .5 (off) |

- **Bounds:** the index is capped per buffer by Carson's rule, the main sidebands under 0.45·fs: `cap = ((MAXF − hc·f0)/(hm·fm) − 1)/hc`, hm = 1 + .35·(mod wave harmonics − 1) + .5·feedback rad, never below **2 rad** (`INDEX_FLOOR`; since 2026-12-18, was a stricter bound with a tail and feedback at full weight, which left high ratios with nearly no index). So high notes and high ratios keep some FM and alias a little; pointy carriers blend to a sine where their harmonics, weighted the same way (1 + .35·(h − 1)), don't fit: from about G7, and wave jumps are spread over their actual phase step.
- **Levels:** carrier waves are DC-free and scaled to the sine's RMS. At defaults about −15.5 dB RMS (VA −14).
- **Scope:** drawn in the browser from the parameters (`fm-wave.js`), not from audio.

## 10b. West (WestOscillator.java; since patch format v22)

A complex oscillator after the Buchla 259, one per oscillator: an internal modulator drives through-zero FM and AM of a sine, which goes through a sine wavefolder, then a DC blocker (one pole, ~5 Hz). Mix, Ring, OSC 2 Tune / Fine / Pitch 2, Sync (restarts the sine and the modulator with OSC 1's cycle, the jump faded over 8 samples) and glide work as in the other engines. OSC 1 marks its sync cycles from the note's own phase, so deep FM doesn't move them.

| path | law | default |
|---|---|---|
| `/osc/n/west/ratio` | 28 steps `round(v·27)`: steps 0–7 **free rates** 0.1 0.25 0.5 1 2 4 8 16 Hz (not key-tracked, no pitch modulation), steps 8–27 the modulator : note ratios of FM's list (0.25 … 32). Step k at k/27 | 10/27 (×1) |
| `/osc/n/west/index` | peak frequency swing = 8 · v² × the note (v = fader + PW n column, Env 1 / 2 on the plain curve); the sine's step is inc·(1 + index·m): beyond 1 it runs backwards through zero | .2 (0.32) |
| `/osc/n/west/modwave` | `round(v·2)`: Sine, Tri (sine-phased, BLAMP corners), Saw (BLEP); above 0.25 of the sample rate the modulator is a sine | 0 |
| `/osc/n/west/timbre` | fold gain g = 1 + 9 · t · contour (t = fader + Wave n column, clamped 0..1); out = sin(π/2 · (g·x + s)) | .3 |
| `/osc/n/west/symmetry` | s = VALC (−1 … +1) added before the fold: even harmonics | .5 (0) |
| `/osc/n/west/am` | x = sine · ((1 − a) + a·m): 0 none, 1 ring (label "Ring") | 0 |
| `/osc/n/west/contour` | as FM's Contour (decay 20 ms … 10 s half-life, static, swell 10 ms … 3 s), on the fold gain's extra above 1 | .5 |
| `/osc/2/west/modsrc` | on: OSC 2's modulator is OSC 1's signal (am_buffer, an Exciter's ×4 undone, clamped ±2), its own Ratio and Mod Wave rest | 0 |

- **Aliasing:** no oversampling and no bound (prototype 2026-12-20: the sine folder with a sine modulator is clean below −85 dB to C6; C7, deep FM and ring at C6+ alias, taken, as in FM). The folder's level stays within ~2 dB over Timbre.
- **Levels:** Init West −22 dB RMS at Volume .6724 (Init FM's .7082 played it 1.8 dB hot).
- **Scope:** drawn in the browser from the parameters (`west-wave.js`): a free rate is drawn with the modulator at its peak, OSC 1 as a sine at the note.

## 10c. Modal (ModalOscillator.java; since patch format v24)

On both oscillators, engine value 7/8 (since format 25, when Off was appended at 8/8). OSC 2 has a sixth exciter, OSC 1's signal.

A modal resonator after Mutable Instruments Elements (design and measurements: `patches/MODAL.md`): an exciter, through its lowpass (Timbre), into 32 band-pass modes (stmlib's SVF, coefficients per block of 16 samples, controls interpolated over the buffer), summed. Mode i sits at f·(i+1)·stretch, stretch growing by Elements' stiffness step per mode; modes at or above 0.45·fs are dropped (no aliasing; high notes use fewer). Mix, Ring, OSC 2 Tune / Fine / Pitch 2 and glide work as in the other engines; Sync does nothing on it (OSC 1 marks its cycles for an OSC 2 of another engine). A note clears the body, a legato note strikes it again at its new pitch, an engine change takes the note over silent.

| path | law | default |
|---|---|---|
| `/osc/n/modal/geometry` | Elements' `lut_stiffness`: below .25 the partials squeeze (plate, gong), .25–.3 harmonic (string, tube), .3–.9 stretched 0.01·10^(2.005·(g−.3)/.6) − .01 (stiff string, bar), above .9 up to 2 (bell, glass). Partials at .6: 1, 2.18, 3.54, 5.07; .75: 1, 2.62, 4.84, 7.63. Label: a name and the value | .6 |
| `/osc/n/modal/brightness` | Q loss per mode: (b(2−b)·.85 + .15), b reduced by up to 20 % near Geometry 0; × the Contour | .6 |
| `/osc/n/modal/damping` | up = more damping (Elements' knob turned round): Q = 1 + f·q, q = 750·10^(3.2·(1 − v)) (every mode the same bandwidth): the fundamental rings 54 s (0) … 6 s (.3) … 34 ms (1) to −60 dB (the label); its matrix row the same way (+ = shorter) | .3 |
| `/osc/n/modal/position` | mode i weighted ½ + ½·cos(2π·pos·i): .5 = odd partials only (label "½ Odd") | .3 |
| `/osc/n/modal/exciter` | OSC 1: `round(v·4)` Mallet, Pluck, Rain, Blow, Bow; OSC 2: `round(v·5)`, the same and OSC 1 (its signal, an Exciter's ×4 undone, clamped ±2) | 0 (Mallet) |
| `/osc/n/modal/timbre` | the exciter's lowpass: 32 Hz · 10^(2.7·t) × √(note / 261.63 Hz) (half key tracking); Bow × (.4 + .6·Brightness) | .6 |
| `/osc/n/modal/contour` | as FM's Contour, on Brightness | .5 |
| `/osc/n/modal/meta` | the exciter's own control: Mallet **Mute** (Damping lowered by up to .25 after note-off), Pluck **Pick** (the pick's drag (4096v² + 64)/32 ms), Rain **Density** (Elements' particle decay 1 − v), Blow **Tube** (the tube's level and brightness), Bow **Pressure** (Flow density, p = .3 + .7v), OSC 1 **Choke** (called Width until 2026-12-24) (no mode narrower than 10·20^v cents while the key is down; 0 = **Free**, no limit, format 29) | .5 |

- **Choke at 0, Free:** Damping rules the ring while the key is held too, as on Elements' external input; weight 1/√(8.7·Q). For beats, noise, plucks: about as loud at every Damping. A held in-tune OSC 1 at low Damping gets ~12 dB louder than with a Choke and into the limiter: turn Level 2 down or Damping up.
- **OSC 1 as exciter:** each mode's output × 1/Q (unity gain at resonance), Q capped by Choke: a held in-tune saw stays −4 dB under Init VA at every Damping, detuned by 5 ¢ or with ±20 ¢ vibrato alike (ModalCheck). Without the cap 5 ¢ off lost ~50 dB at Damping 1 (prototype).
- **Levels:** output × 2, trims Pluck .8, Rain .8, Blow 1.4, Bow 1.4, OSC 1 .7, up to +4 dB for Geometry above .6 (`ModalCheck`: Mallet on the harmonic body at C3 −11 dB against Init VA, peaks to −1 dBFS at C1). Init Modal −26.7 dB RMS, peak .76 at Volume .91, both filters off, as Init Exciter (a struck sound below the level window).
- **Safety:** a govern holds the output under 4 (recovers in ~1 s); states are flushed below 1e-15 each block (no subnormals); a non-finite body starts over.
- **Display:** the partials as lines over a log frequency axis (1 … 64 × the fundamental), each as high as its weight times √ of its Q against the fundamental's (`modal-modes.js`).

## 10d. Granular (GranularOscillator.java, LiveGrains.java, sample/Loudness.java; since patch format v18)

Up to 8 grains per oscillator at once, read from a sample, on OSC 2 also from OSC 1's signal. The sample is no parameter: the patch names its files in `samples` (`[osc1, osc2]`).

| path | law | default |
|---|---|---|
| `/osc/n/gran/position` | where in the sample grains start, 0..1 of its length | 0 |
| `/osc/n/gran/width` | grain length 5·100^v ms (5 … 500 ms). Longer than 8 grains' spacing (8000 / Density Hz ms), a grain is cut by the next one: choppier | .5 (50 ms) |
| `/osc/n/gran/window` | `round(v·3)`: Hann, Tri, Trapezoid, Square | 0 |
| `/osc/n/gran/density` | grains per second, 200^v (1 … 200 Hz) | .65 (31 Hz) |
| `/osc/n/gran/movement` | the playhead's speed, sign(c)·c²·4 (±×4; .5 = 0, frozen; .75 = ×1) | .75 (×1) |
| `/osc/n/gran/spray` | random offset of a grain's start, ± v²·1000 ms | 0 |
| `/osc/n/gran/root` | the sample's root key, MIDI note 12 + round(v·96) (C0 … C8) | .375 (C3) |
| `/osc/n/gran/key` | Key Follow | 1 |
| `/osc/n/gran/once` | the playhead stops at the sample's end (running backwards, at its start) instead of looping | 0 |
| `/osc/n/gran/even` | below | 0 |
| `/osc/2/gran/source` | 0 the sample, 1 **OSC 1**: its raw signal, whatever Level 1 says, recorded by each voice (`patches/GRANLIVE.md`) | 0 |
| `/osc/2/gran/feedback` | only from OSC 1: the grains back into the recording, 120 %·v; each pass is transposed again by OSC 2's Tune | 0 |
| `/osc/2/gran/reverse` | only from OSC 1: the share of grains that play backwards, 0 … 100 % | 0 |

- **From OSC 1:** Movement from ×0.95 up follows the input (label "Live"), and Position is how far behind it grains start, v²·2.5 s; slower, the note plays stretched, 0 freezes it, and Position is a place from the note's start. Root, Key Follow, Even and Sync 2 rest. The patch stores no sample for OSC 2.

- **Sample loudness:** a sample is scaled to peak 1, then raised until its loudest 400 ms have −6.2 dB RMS (plain RMS), at most +12 dB, never lowered. Bundled: Nyunga Nyunga +12, Lueh +2.2, Kazoo +11.0, Broken Beat +9.7, Coffee Sputter +9.3, Didgeridoo +9.3, Dan Tranh +8.8, Vibraphone +6.7, Wind +6.4, Fire +6.4, Violin Tremolo +5.8, Sitar +5.3, Piano and Dan Tranh Glide +5, Kitchen +4.9, Viola +4.2, Contrabass +3, Lift Squeak +2.9, Lift Rattle +2.1, Kalimba +2, Wine Glass +0.4, Voice and Bowed Vibraphone 0 dB.
- **Even** (`/osc/n/gran/even`, 479-480): each grain × min(16, loudest / local RMS)^v, local = what the grain reads (blocks of 10 ms). 0 = as recorded, 1 = every place as loud as the loudest stretch, at most +24 dB; it also raises a tail's noise and takes away the natural decay. Taken when a grain starts; no matrix target.
- **Format 27 → 28** (samples matched in loudness): Level n × boost^-¼; under a Granular OSC 1 also Ringmod with Level 2, Modal's OSC 1 exciter (Level 2) and West's OSC 1 modulator (Index; only about right, and its AM gets stronger). Still sounds are the same; slots on Level 1 / 2 or Ringmod reach differently, and so does one on OSC 1·2 between two samples raised differently (Zither Rain with the wheel played: +1.4 dB).

## 11. Levels: landing near −22 dB RMS

**Per voice (estimate):**

```
oscRMS · oscVol · √2 (two uncorrelated oscs) · ampEnv · filter loss · (/amp/volume)⁴·1.6
```

- Example, BLEP 2 saws, gain .8, mix .5, filters off, vol .79: .577·.217·1.41 = .177 → × .623 = .110, i.e. **−19 dB for one held voice**.
- PatchReport (tools/PatchReport.java:111-178) measures RMS over the whole phrase. The phrase is a line, a low C, a 6-note chord and a fast run, velocity 100 (0.79 linear), gaps included, ((L²+R²)/2).
- How this per-voice figure maps to the phrase RMS is not verified. **Calibrate against `tools/patches.py report`**, not this estimate.

**Level shifters:**
- Pulse +4.8 dB vs saw; WT −0.8 dB.
- LP24 resonance (−6..−14 dB); SVF resonance peaks.
- Velocity-sensitive amp −2 dB at vel 100.
- Delay wet (+6 dB echoes from the L+R feed).
- Spread (L/R split).
- Bass boost (net trimmed 1/(1+v)).
- Overdrive (compresses toward ±1).

**Headroom:**
- Post-volume peaks above 1.0 hit the limiter: 1.5 ms lookahead, 1 s release, so it pumps.
- Above 0.9 the soft clip bends.
- Keep the **peak < 0.9** (the plan's gate: below the soft-clip knee).
- The ladder at high resonance, additive peaks (up to 3× raw) and pulse waves are the usual culprits.

---

## Appendix: every pathed parameter and its default (generated from P: OSC_PATH and defaultValues(); the old grid's 174 cells have no path since format 23)

| idx | path | name | default |
|---|---|---|---|
| 1 | `/play/mod/wheel` | MOD_WHEEL | 0 |
| 2 | `/osc/1/wave` | OSC1_WAVE | 0.33333 |
| 3 | `/osc/2/wave` | OSC2_WAVE | 0.5 |
| 4 | `/osc/2/tuning` | OSC2_TUNING | 0.5 |
| 5 | `/osc/noiselevel` | OSC_NOISE_LEVEL | 0 |
| 6 | `/filter/1/freq` | FILTER1_FREQ | 0.5 |
| 7 | `/filter/1/res` | FILTER1_RESONANCE | 0 |
| 8 | `/filter/1/env/amount` | POLYPHONY_MAX | 0.5 |
| 9 | `/filter/1/type` | FILTER1_TYPE | 0 |
| 10 | `/filter/1/env/1` | FILTER1_ENV_A | 0 |
| 11 | `/filter/1/env/2` | FILTER1_ENV_D | 0 |
| 12 | `/filter/1/env/3` | FILTER1_ENV_S | 0 |
| 13 | `/filter/1/env/4` | FILTER1_ENV_R | 0 |
| 14 | `/amp/env/1` | AMP_ENV_A | 0 |
| 15 | `/amp/env/2` | AMP_ENV_D | 0 |
| 16 | `/amp/env/3` | CONTROL_BUFFER_SIZE | 1 |
| 17 | `/amp/env/4` | AMP_ENV_R | 0 |
| 22 | `/mod/1/rate` | MOD_RATE | 0.66667 |
| 23 | `/amp/volume` | VOLUME | 0.79 |
| 24 | `/amp/velocity` | AMP_ENV_VELOCITY_SENS | 0 |
| 25 | `/filter/1/velocity` | FILTER1_ENV_VELOCITY_SENS | 0 |
| 26 | `/osc/2/sync` | OSC2_SYNC | 0 |
| 27 | `/osc/2/am` | OSC2_AM | 0 |
| 28 | `/filter/1/kbdtracking` | FILTER1_TRACK_KEYBOARD | 0.5 |
| 29 | `/fx/overdrive` | OVERDRIVE | 0 |
| 31 | `/osc/gliderate` | OSC_GLIDE_RATE | 0 |
| 32 | `/osc/mono` | OSC_MONO | 0 |
| 33 | `/filter/2/freq` | FILTER2_FREQ | 0.5 |
| 34 | `/filter/2/res` | FILTER2_RESONANCE | 0 |
| 35 | `/filter/2/env/amount` | FILTER2_ENV_DEPTH | 0.5 |
| 36 | `/filter/2/type` | FILTER2_TYPE | 0.16667 |
| 38 | `/filter/2/enable` | FILTER2_ON | 0 |
| 39 | `/filter/2/kbdtracking` | FILTER2_TRACK_KEYBOARD | 0.5 |
| 40 | `/filter/2/env/1` | FILTER2_ENV_A | 0 |
| 41 | `/filter/2/env/2` | FILTER2_ENV_D | 0 |
| 42 | `/filter/2/env/3` | FILTER2_ENV_S | 0 |
| 43 | `/filter/2/env/4` | FILTER2_ENV_R | 0 |
| 44 | `/filter/2/velocity` | FILTER2_ENV_VELOCITY_SENS | 0 |
| 46 | `/osc/2/tuning/fine` | OSC2_TUNING_FINE | 0.66667 |
| 48 | `/osc/1/waveset` | OSC1_WAVE_SET | 0 |
| 49 | `/osc/2/waveset` | OSC2_WAVE_SET | 0 |
| 50 | `/filter/1/enable` | FILTER1_ON | 0 |
| 51 | `/filter/parallel` | FILTER_PARALLEL | 0 |
| 52 | `/filter/parallelmix` | FILTER_PARALLEL_MIX | 0.5 |
| 53 | `/mod/env/1` | MOD_ENV1_A | 0 |
| 54 | `/mod/env/2` | MOD_ENV1_D | 0 |
| 55 | `/mod/env/3` | MOD_ENV1_S | 0 |
| 56 | `/mod/env/4` | MOD_ENV1_R | 0 |
| 61 | `/mod/1/type` | MOD_LFO_TYPE | 0 |
| 62 | `/mod/1/reset` | MOD_LFO_RESET | 0 |
| 65 | `/fx/chorus/drywet` | CHORUS_DEPTH | 0 |
| 66 | `/mod/1/amount` | MOD_AMOUNT_BASE | 1 |
| 67 | `/mod/env/loop` | MOD_ENV1_LOOP | 0 |
| 68 | `/filter/1/env/loop` | FILTER1_ENV_LOOP | 0 |
| 69 | `/filter/2/env/loop` | FILTER2_ENV_LOOP | 0 |
| 70 | `/amp/env/loop` | AMP_ENV_LOOP | 0 |
| 71 | `/fx/delay/wet` | DELAY_WET | 0 |
| 72 | `/osc/mode` | OSC_MODE | 0 |
| 75 | `/fx/reverb/oneknob` | REVERB_ONE_KNOB | 0 |
| 76 | `/fx/spread` | SPREAD | 0 |
| 80 | `/fx/delay/rate` | DELAY_RATE | 0.66 |
| 81 | `/fx/delay/feedback` | DELAY_FEEDBACK | 0 |
| 82 | `/filter/1/overload` | FILTER1_OVERLOAD | 0 |
| 83 | `/filter/2/overload` | FILTER2_OVERLOAD | 0 |
| 84 | `/fx/delay/type` | DELAY_TYPE | 0 |
| 85 | `/fx/delay/rateright` | DELAY_RATE_RIGHT | 0.66 |
| 87 | `/mod/env/2/1` | MOD_ENV2_A | 0 |
| 88 | `/mod/env/2/2` | MOD_ENV2_D | 0 |
| 89 | `/mod/env/2/3` | MOD_ENV2_S | 1 |
| 90 | `/mod/env/2/4` | MOD_ENV2_R | 0 |
| 91 | `/mod/env/2/loop` | MOD_ENV2_LOOP | 0 |
| 102 | `/osc/1/pw` | OSC1_PULSE_WIDTH | 0.5 |
| 103 | `/osc/2/pw` | OSC2_PULSE_WIDTH | 0.5 |
| 104 | `/osc/sub/volume` | OSC_SUB_VOLUME | 0 |
| 105 | `/osc/sub/divide` | OSC_SUB_DIVIDE | 0 |
| 106 | `/osc/sub/wave` | OSC_SUB_WAVE | 0 |
| 113 | `/osc/2/keytrack` | OSC2_KEYTRACKING | 1 |
| 114 | `/mod/env/velsens` | MOD_ENV1_VEL_SENS | 0 |
| 115 | `/mod/env/2/velsens` | MOD_ENV2_VEL_SENS | 0 |
| 180 | `/amp/bassboost` | BASS_BOOSTER_LEVEL | 0 |
| 181 | `/osc/1/add/formant` | ADD1_FORMANT | 0.5 |
| 182 | `/osc/2/add/formant` | ADD2_FORMANT | 0.5 |
| 183 | `/osc/1/add/focus` | ADD1_FOCUS | 0 |
| 184 | `/osc/2/add/focus` | ADD2_FOCUS | 0 |
| 185 | `/osc/1/add/stretch` | ADD1_STRETCH | 0.5 |
| 186 | `/osc/2/add/stretch` | ADD2_STRETCH | 0.5 |
| 187 | `/osc/1/add/comb` | ADD1_COMB | 0 |
| 188 | `/osc/2/add/comb` | ADD2_COMB | 0 |
| 194 | `/osc/1/add/shimmer` | ADD1_SHIMMER | 0 |
| 195 | `/osc/2/exc/excite` | EXC2_EXCITE | 0.33333 |
| 196 | `/osc/2/exc/damping` | EXC2_DAMPING | 0.5 |
| 197 | `/osc/1/exc/decay` | EXC1_DECAY | 1 |
| 198 | `/osc/2/exc/decay` | EXC2_DECAY | 1 |
| 199 | `/osc/1/exc/position` | EXC1_POSITION | 0 |
| 200 | `/osc/2/exc/position` | EXC2_POSITION | 0 |
| 201 | `/mod/2/rate` | LFO2_RATE | 0.5 |
| 202 | `/mod/2/type` | LFO2_TYPE | 0 |
| 203 | `/mod/2/reset` | LFO2_RESET | 0 |
| 204 | `/mod/2/amount` | LFO2_AMOUNT_BASE | 1 |
| 234 | `/mod/1/sync` | LFO1_SYNC | 0 |
| 235 | `/mod/2/sync` | LFO2_SYNC | 0 |
| 236 | `/mod/env/sync` | MOD_ENV1_SYNC | 0 |
| 237 | `/mod/env/2/sync` | MOD_ENV2_SYNC | 0 |
| 238 | `/filter/1/env/sync` | FILTER1_ENV_SYNC | 0 |
| 239 | `/filter/2/env/sync` | FILTER2_ENV_SYNC | 0 |
| 240 | `/amp/env/sync` | AMP_ENV_SYNC | 0 |
| 241 | `/fx/delay/sync` | DELAY_SYNC | 0 |
| 242 | `/turing/length` | TURING_LENGTH | 0.42857 |
| 243 | `/turing/chance` | TURING_CHANCE | 0 |
| 244 | `/turing/jitter` | TURING_JITTER | 0.5 |
| 245 | `/turing/rate` | TURING_RATE | 0.6 |
| 246 | `/turing/sync` | TURING_SYNC | 0 |
| 247 | `/turing/key` | TURING_KEY | 0 |
| 265 | `/turing/step/1` | TURING_STEP_FIRST | 0.93764 |
| 266 | `/turing/step/2` |  | 0.5874 |
| 267 | `/turing/step/3` |  | 0.34981 |
| 268 | `/turing/step/4` |  | 0.71877 |
| 269 | `/turing/step/5` |  | 0.4215 |
| 270 | `/turing/step/6` |  | 0.82186 |
| 271 | `/turing/step/7` |  | 0.01453 |
| 272 | `/turing/step/8` |  | 0.62498 |
| 273 | `/turing/step/9` |  | 0.84401 |
| 274 | `/turing/step/10` |  | 0.53641 |
| 275 | `/turing/step/11` |  | 0.09401 |
| 276 | `/turing/step/12` |  | 0.55257 |
| 277 | `/turing/step/13` |  | 0.68948 |
| 278 | `/turing/step/14` |  | 0.8433 |
| 279 | `/turing/step/15` |  | 0.60742 |
| 280 | `/turing/step/16` |  | 0.89254 |
| 281 | `/fx/chorus/ensemble` | CHORUS_TYPE | 0 |
| 282 | `/fx/reverb/size` | REVERB_SIZE | 0.5 |
| 283 | `/fx/reverb/damp` | REVERB_DAMP | 0.55 |
| 284 | `/fx/reverb/width` | REVERB_WIDTH | 1 |
| 285 | `/fx/reverb/predelay` | REVERB_PREDELAY | 0 |
| 286 | `/fx/chorus/rate` | CHORUS_RATE | 0.5 |
| 287 | `/fx/chorus/depth` | CHORUS_MOD_DEPTH | 0.5 |
| 324 | `/osc/1/fm/ratio` | FM1_RATIO | 0.10526 |
| 325 | `/osc/2/fm/ratio` | FM2_RATIO | 0.10526 |
| 326 | `/osc/1/fm/fine` | FM1_FINE | 0.5 |
| 327 | `/osc/2/fm/fine` | FM2_FINE | 0.5 |
| 328 | `/osc/1/fm/amount` | FM1_AMOUNT | 0.35 |
| 329 | `/osc/2/fm/amount` | FM2_AMOUNT | 0.35 |
| 330 | `/osc/1/fm/feedback` | FM1_FEEDBACK | 0 |
| 331 | `/osc/2/fm/feedback` | FM2_FEEDBACK | 0 |
| 332 | `/osc/1/fm/modwave` | FM1_MODWAVE | 0 |
| 333 | `/osc/2/fm/modwave` | FM2_MODWAVE | 0 |
| 334 | `/osc/1/fm/carwave` | FM1_CARWAVE | 0 |
| 335 | `/osc/2/fm/carwave` | FM2_CARWAVE | 0 |
| 337 | `/osc/1/fm/key` | FM1_KEY | 0.5 |
| 338 | `/fx/reverb/type` | REVERB_TYPE | 0 |
| 339 | `/osc/2/mode` | OSC2_MODE | 0 |
| 340 | `/osc/1/exc/damping` | EXC1_DAMPING | 0.5 |
| 341 | `/osc/2/sub/volume` | OSC2_SUB_VOLUME | 0 |
| 342 | `/osc/2/sub/divide` | OSC2_SUB_DIVIDE | 0 |
| 343 | `/osc/2/sub/wave` | OSC2_SUB_WAVE | 0 |
| 344 | `/osc/1/gran/position` | GRAN1_POSITION | 0 |
| 345 | `/osc/2/gran/position` | GRAN2_POSITION | 0 |
| 346 | `/osc/1/gran/width` | GRAN1_WIDTH | 0.5 |
| 347 | `/osc/2/gran/width` | GRAN2_WIDTH | 0.5 |
| 348 | `/osc/1/gran/window` | GRAN1_WINDOW | 0 |
| 349 | `/osc/2/gran/window` | GRAN2_WINDOW | 0 |
| 350 | `/osc/1/gran/density` | GRAN1_DENSITY | 0.65 |
| 351 | `/osc/2/gran/density` | GRAN2_DENSITY | 0.65 |
| 352 | `/osc/1/gran/movement` | GRAN1_MOVEMENT | 0.75 |
| 353 | `/osc/2/gran/movement` | GRAN2_MOVEMENT | 0.75 |
| 354 | `/osc/1/gran/spray` | GRAN1_SPRAY | 0 |
| 355 | `/osc/2/gran/spray` | GRAN2_SPRAY | 0 |
| 356 | `/osc/1/gran/root` | GRAN1_ROOT | 0.375 |
| 357 | `/osc/2/gran/root` | GRAN2_ROOT | 0.375 |
| 358 | `/osc/1/gran/key` | GRAN1_KEY | 1 |
| 359 | `/osc/2/gran/key` | GRAN2_KEY | 1 |
| 360 | `/osc/1/gran/once` | GRAN1_ONCE | 0 |
| 361 | `/osc/2/gran/once` | GRAN2_ONCE | 0 |
| 362 | `/osc/1/tuning` | OSC1_TUNING | 0.5 |
| 363 | `/osc/1/tuning/fine` | OSC1_TUNING_FINE | 0.5 |
| 364 | `/osc/1/add/contour` | ADD1_CONTOUR | 0.5 |
| 365 | `/osc/2/add/contour` | ADD2_CONTOUR | 0.5 |
| 366 | `/osc/1/fm/contour` | FM1_CONTOUR | 0.5 |
| 367 | `/osc/2/fm/contour` | FM2_CONTOUR | 0.5 |
| 368 | `/osc/2/add/shimmer` | ADD2_SHIMMER | 0 |
| 369 | `/osc/2/fm/key` | FM2_KEY | 0.5 |
| 370 | `/fx/chorus/feedback` | CHORUS_FEEDBACK | 0.5 |
| 371 | `/turing/lag` | TURING_LAG | 0 |
| 372 | `/osc/1/west/ratio` | WEST1_RATIO | 0.37037 |
| 373 | `/osc/2/west/ratio` | WEST2_RATIO | 0.37037 |
| 374 | `/osc/1/west/index` | WEST1_INDEX | 0.2 |
| 375 | `/osc/2/west/index` | WEST2_INDEX | 0.2 |
| 376 | `/osc/1/west/modwave` | WEST1_MODWAVE | 0 |
| 377 | `/osc/2/west/modwave` | WEST2_MODWAVE | 0 |
| 378 | `/osc/1/west/timbre` | WEST1_TIMBRE | 0.3 |
| 379 | `/osc/2/west/timbre` | WEST2_TIMBRE | 0.3 |
| 380 | `/osc/1/west/symmetry` | WEST1_SYM | 0.5 |
| 381 | `/osc/2/west/symmetry` | WEST2_SYM | 0.5 |
| 382 | `/osc/1/west/am` | WEST1_AM | 0 |
| 383 | `/osc/2/west/am` | WEST2_AM | 0 |
| 384 | `/osc/1/west/contour` | WEST1_CONTOUR | 0.5 |
| 385 | `/osc/2/west/contour` | WEST2_CONTOUR | 0.5 |
| 386 | `/osc/2/west/modsrc` | WEST2_MODSRC | 0 |
| 387 | `/amp/lpg/mode` | LPG_MODE | 0 |
| 388 | `/amp/lpg/response` | LPG_RESPONSE | 0.4 |
| 389 | `/amp/lpg/color` | LPG_COLOR | 0.7 |
| 390 | `/amp/env/strike` | AMP_ENV_STRIKE | 0 |
| 391 | `/mtx/1/source` | slot 1 | code 1 |
| 392 | `/mtx/1/target` | slot 1 | code 6 |
| 393 | `/mtx/1/depth` | slot 1 | 0.5 |
| 394 | `/mtx/1/via` | slot 1 | code 0 |
| 395 | `/mtx/1/invert` | slot 1 | 0 |
| 396 | `/mtx/2/source` | slot 2 | code 1 |
| 397 | `/mtx/2/target` | slot 2 | code 1 |
| 398 | `/mtx/2/depth` | slot 2 | 0.5 |
| 399 | `/mtx/2/via` | slot 2 | code 0 |
| 400 | `/mtx/2/invert` | slot 2 | 0 |
| 401 | `/mtx/3/source` | slot 3 | code 0 |
| 402 | `/mtx/3/target` | slot 3 | code 0 |
| 403 | `/mtx/3/depth` | slot 3 | 0.5 |
| 404 | `/mtx/3/via` | slot 3 | code 0 |
| 405 | `/mtx/3/invert` | slot 3 | 0 |
| 406 | `/mtx/4/source` | slot 4 | code 0 |
| 407 | `/mtx/4/target` | slot 4 | code 0 |
| 408 | `/mtx/4/depth` | slot 4 | 0.5 |
| 409 | `/mtx/4/via` | slot 4 | code 0 |
| 410 | `/mtx/4/invert` | slot 4 | 0 |
| 411 | `/mtx/5/source` | slot 5 | code 0 |
| 412 | `/mtx/5/target` | slot 5 | code 0 |
| 413 | `/mtx/5/depth` | slot 5 | 0.5 |
| 414 | `/mtx/5/via` | slot 5 | code 0 |
| 415 | `/mtx/5/invert` | slot 5 | 0 |
| 416 | `/mtx/6/source` | slot 6 | code 0 |
| 417 | `/mtx/6/target` | slot 6 | code 0 |
| 418 | `/mtx/6/depth` | slot 6 | 0.5 |
| 419 | `/mtx/6/via` | slot 6 | code 0 |
| 420 | `/mtx/6/invert` | slot 6 | 0 |
| 421 | `/mtx/7/source` | slot 7 | code 0 |
| 422 | `/mtx/7/target` | slot 7 | code 0 |
| 423 | `/mtx/7/depth` | slot 7 | 0.5 |
| 424 | `/mtx/7/via` | slot 7 | code 0 |
| 425 | `/mtx/7/invert` | slot 7 | 0 |
| 426 | `/mtx/8/source` | slot 8 | code 0 |
| 427 | `/mtx/8/target` | slot 8 | code 0 |
| 428 | `/mtx/8/depth` | slot 8 | 0.5 |
| 429 | `/mtx/8/via` | slot 8 | code 0 |
| 430 | `/mtx/8/invert` | slot 8 | 0 |
| 431 | `/mtx/9/source` | slot 9 | code 0 |
| 432 | `/mtx/9/target` | slot 9 | code 0 |
| 433 | `/mtx/9/depth` | slot 9 | 0.5 |
| 434 | `/mtx/9/via` | slot 9 | code 0 |
| 435 | `/mtx/9/invert` | slot 9 | 0 |
| 436 | `/mtx/10/source` | slot 10 | code 0 |
| 437 | `/mtx/10/target` | slot 10 | code 0 |
| 438 | `/mtx/10/depth` | slot 10 | 0.5 |
| 439 | `/mtx/10/via` | slot 10 | code 0 |
| 440 | `/mtx/10/invert` | slot 10 | 0 |
| 441 | `/mtx/11/source` | slot 11 | code 0 |
| 442 | `/mtx/11/target` | slot 11 | code 0 |
| 443 | `/mtx/11/depth` | slot 11 | 0.5 |
| 444 | `/mtx/11/via` | slot 11 | code 0 |
| 445 | `/mtx/11/invert` | slot 11 | 0 |
| 446 | `/mtx/12/source` | slot 12 | code 0 |
| 447 | `/mtx/12/target` | slot 12 | code 0 |
| 448 | `/mtx/12/depth` | slot 12 | 0.5 |
| 449 | `/mtx/12/via` | slot 12 | code 0 |
| 450 | `/mtx/12/invert` | slot 12 | 0 |
| 451 | `/osc/1/modal/geometry` | MODAL1_GEOMETRY | 0.6 |
| 452 | `/osc/2/modal/geometry` | MODAL2_GEOMETRY | 0.6 |
| 453 | `/osc/1/modal/brightness` | MODAL1_BRIGHTNESS | 0.6 |
| 454 | `/osc/2/modal/brightness` | MODAL2_BRIGHTNESS | 0.6 |
| 455 | `/osc/1/modal/damping` | MODAL1_DAMPING | 0.3 |
| 456 | `/osc/2/modal/damping` | MODAL2_DAMPING | 0.3 |
| 457 | `/osc/1/modal/position` | MODAL1_POSITION | 0.3 |
| 458 | `/osc/2/modal/position` | MODAL2_POSITION | 0.3 |
| 459 | `/osc/1/modal/exciter` | MODAL1_EXCITER | 0 |
| 460 | `/osc/2/modal/exciter` | MODAL2_EXCITER | 0 |
| 461 | `/osc/1/modal/timbre` | MODAL1_TIMBRE | 0.6 |
| 462 | `/osc/2/modal/timbre` | MODAL2_TIMBRE | 0.6 |
| 463 | `/osc/1/modal/contour` | MODAL1_CONTOUR | 0.5 |
| 464 | `/osc/2/modal/contour` | MODAL2_CONTOUR | 0.5 |
| 465 | `/osc/1/modal/meta` | MODAL1_META | 0.5 |
| 466 | `/osc/2/modal/meta` | MODAL2_META | 0.5 |
| 467 | `/osc/unison` | UNISON | 0 |
| 468 | `/osc/unison/detune` | UNISON_DETUNE | 0.5 |
| 469 | `/osc/1/level` | OSC1_LEVEL | 0.7336 |
| 470 | `/osc/2/level` | OSC2_LEVEL | 0.7336 |
| 471 | `/filter/1/env/delay` | FILTER1_ENV_DELAY | 0 |
| 472 | `/filter/2/env/delay` | FILTER2_ENV_DELAY | 0 |
| 473 | `/mod/env/delay` | MOD_ENV1_DELAY | 0 |
| 474 | `/mod/env/2/delay` | MOD_ENV2_DELAY | 0 |
| 475 | `/filter/1/env/oneshot` | FILTER1_ENV_ONESHOT | 0 |
| 476 | `/filter/2/env/oneshot` | FILTER2_ENV_ONESHOT | 0 |
| 477 | `/mod/env/oneshot` | MOD_ENV1_ONESHOT | 0 |
| 478 | `/mod/env/2/oneshot` | MOD_ENV2_ONESHOT | 0 |
| 479 | `/osc/1/gran/even` | GRAN1_EVEN | 0 |
| 480 | `/osc/2/gran/even` | GRAN2_EVEN | 0 |
| 481 | `/osc/2/fm/osc1` | FM2_OSC1 | 0.5 |
| 482 | `/osc/2/gran/source` | GRAN2_SOURCE | 0 |
| 483 | `/osc/2/gran/feedback` | GRAN2_FEEDBACK | 0 |
| 484 | `/osc/2/gran/reverse` | GRAN2_REVERSE | 0 |
| 485 | `/fx/reverb/shimmer` | REVERB_SHIMMER | 0.5 |
| 486 | `/fx/reverb/freeze` | REVERB_FREEZE | 0 |
