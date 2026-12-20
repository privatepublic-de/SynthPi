# SynthPi parameter reference (read from engine code, 2026-12-02)

What each raw 0..1 parameter value means in musical units, for writing patches by hand or by tool (the 2026-12 recipes used it: `ai/` in `patches/triage-2026-12-04.zip`). Read from the engine at commit `f90e000`; re-check after DSP changes.

Paths relative to `src/main/java/de/privatepublic/pi/synth/`. `v` = raw 0..1 value.
`c = (v−.5)·2` (VALC), `v⁴` (VALX), `sign(c)·c⁴` (VALXC). SR = 48 kHz, `MAXF = 21600` (0.45·SR).

## 0. Gotchas, and defaults that aren't neutral

- **`"version": 17` (the current format) is required in the patch JSON.** A missing version reads as 1. Then `migrate()` remaps `/osc/mode` (v1→v2→v3, v10→v11: four engines in steps of ⅓ become five in steps of ¼, and before v16, where it was both oscillators' engine, copies it to `/osc/2/mode`) and overwrites `EXC2_EXCITE`/`EXC2_DAMPING` with OSC1/OSC2 wave. In Exciter mode it also copies Wave1-LFO depth into Wave2 (PresetHandler.java:80-98, 194-196, 378-389). The patch values are laid over `P.defaultValues()`, not over the current state.
- **LFO Depth (`/mod/1/amount`, `/mod/2/amount`, "Depth" in the UI) defaults to 1.** Every LFO matrix cell defaults to neutral 0.5, so a cell works as soon as it is set. A patch that wants a source (e.g. the wheel) to bring the LFO in sets Depth to 0. Patches written before 2026-12-05 store their Depth, so they are unchanged.
- **Ring is a depth (since patch format v7).** `/osc/2/am` crossfades OSC2 from itself (0) into OSC1·OSC2 (1); the ratio comes from OSC2's Tune. Before v7 it set OSC2's frequency to target·4·amount and switched to the full product; `migrate()` converts (§4.4).
- **Filters 1 and 2 are both off by default.** `/filter/n/enable` = 0. The filter env ADSR is all 0 (2 ms blip), and mod env 1 is all 0 with S = 0.
- **Other non-neutral defaults:**
  - `/osc/2/tuning/fine` = .6667, which is +1.23 cents.
  - `/osc/1/wave` = .333 (BLEP triangle) and `/osc/2/wave` = .5 (BLEP saw).
  - `/filter/n/kbdtracking` = .5, which is 50 % tracking.
  - `/amp/env/3` = 1. Amp A/D/R = 0 means 2 ms, so the release clicks.
  - `/osc/2/keytrack` = 1.
  - `/osc/1/exc/decay` and `/osc/2/exc/decay` = 1 (no extra loss).
  - `/osc/1/add/pwdest` and `/osc/2/add/pwdest` = .2 (Odd/Even).
  - `/fx/delay/rate` and `/fx/delay/rateright` = .66, which is 381 ms.
  - `/mod/2/rate` = .5, which is 3.87 Hz.
- **`/play/mod/wheel` has a path, so it is stored in the patch.** A nonzero value makes every wheel route live at load. PatchReport plays with the wheel at 0.
- **Interpolated parameters** ramp over 12 buffers (~32 ms) on load (P.java:626-655,1261-1276). They are freq, res, mix, am, volume, overdrive, chorus, reverb, parallelmix, noise, gain, delay wet/fb/rateright, sub vol, pw, and the additive formant/focus/stretch/comb/shimmer.

## 1. Defaults after `P.setToDefaults()` (P.java:990-1188)

All `*/depth/*` matrix cells default to **0.5 (neutral)** except the two LFO 1 depths above. Every parameter not listed here is 0.
`CHORUS_LFO_RATE` = 1/12 and `CHORUS_LFO_TYPE` = 0 are fixed, have no path, and can't be set (P.java:1185-1192). `MIDI_VELOCITY_CURVE` has no path either: it is a global setting, default linear.

| path | default | meaning |
|---|---|---|
| /osc/mode · /osc/2/mode | 0 · 0 | BLEP (VA) on both |
| /osc/1/wave · /osc/2/wave | .3333 · .5 | tri · saw (BLEP) |
| /osc/2/tuning · /tuning/fine | .5 · .6667 | 0 st · +1.23 ct |
| /osc/1/tuning · /tuning/fine | .5 · .5 | 0 st · 0 ct (params 362 · 363, from 2026-12-18; older patches have none: untuned) |
| /osc/mix · /osc/gain | .5 · .8 | equal (gains sin / cos of π/2·mix, `P.mixGain`) · 0.307 per-osc scale |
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
| /mod/1/depth/* | .5 | none |
| /mod/2/rate · /mod/2/amount | .5 · 1 | 3.87 Hz, full depth |
| /mod/env/2/3 (env2 S) | 1 | |
| /fx/delay/rate · /rateright | .66 · .66 | 381 ms |
| /osc/n/add/formant, /stretch | .5 | neutral |
| /osc/n/add/pwdest | .2 | Odd/Even (wavedest 0 = Bright) |
| /osc/2/exc/excite · /damping | .3333 · .5 | = string 1 |
| /osc/n/exc/decay | 1 | no extra loss |

The full 227-row table is in the appendix.

## 2. Modulation matrix

Sources (AnalogSynthVoice.java:99-100,116-117; OscillatorBase.java:54-56):

| source | range | notes |
|---|---|---|
| LFO 1 | −1..1 (square 0..1) | per voice, audio rate; × `MOD_AMOUNT_COMBINED` |
| LFO 2 | same | per voice, one value per 16-sample block; × `MOD2_AMOUNT_COMBINED` |
| Mod env 1, Mod env 2 | 0..1 | peak = velocity if `/mod/env/velsens`, `/mod/env/2/velsens` |
| Wheel | 0..1 | `VAL[MOD_WHEEL]` |
| Pressure | 0..1 | smoothed |
| Velocity | 0..1 | linear vel/127 (global curve setting) |
| Key | `keyNorm` = log2(f/440)/4, clamped ±1 | 0 at A4, ±1 at ±4 octaves |
| Turing | −1..1 (the step's value, slewed by Lag) | one line for all voices, one value per 16-sample block, no amount (§7a); targets and signs as LFO 2's |

**LFO amount** ("Depth" in the UI; AnalogSynthVoice.java:533-552):

```
amt1 = clamp01( VAL[/mod/1/amount] + env1·VALXC + env2·VALXC + press·VALXC + wheel·VALXC + key·VALXC + vel·VALXC
                + lfo2·amt2·VALXC[/mod/2/depth/lfoamt] )
```

LFO 2 works the same way with `/mod/2/amount` and the `*/lfo2amt` cells.

- `MOD_AMOUNT_COMBINED` no longer depends on the wheel. The wheel reaches the LFO amount only through `/mod/wheel/depth/lfoamt`.
- Classic wheel vibrato: amount 0, `/mod/wheel/depth/lfoamt` = 1 (VALXC 1, so amount = wheel), then set the pitch depth.

**Depth law:** every cell uses **VALXC**, except these, which use **VALC** (linear):
- `/mod/env/depth/pw/1`, `/pw/2`
- `/mod/env/2/depth/pw/1`, `/pw/2`
- `/mod/env/depth/am`

(BlepOscillator.java:363-364; AdditiveOscillator.java:291-292,323-324,331.)

| target | formula (per-voice) | full depth (abs(VALXC) = 1) | file:line |
|---|---|---|---|
| Pitch All | `f·(1 − lfo1·amt1·d − lfo2·amt2·d + env1·d + env2·d + press·d + key·d + wheel·d)` · bend | LFO: ×0..×2 (inverted: +depth → down while LFO > 0). env: +100 % (+1 oct) at env 1; −depth → toward 0 Hz | WaveTableOscillator.java:126-129 |
| Pitch 2 (OSC2 only, ×Pitch All) | `2^(4·((lfo+1)/2·amt·d + env1·d + env2·d + press·d + key·d + wheel·d))` (`P.PITCH2_OCTAVES`; format 15, was linear `1 + Σ`, +1 oct max) | LFO **unipolar upward**: ×1..×2^(4d). env ±4 oct | WaveTableOscillator.java:247-251 |
| PW n (BLEP Width on every wave; additive pwdest; exciter Position, clamped 0..1) | `pw + Σ src·d`, clamped .05–.95 | ±1 pulse-width units. env uses VALC | BlepOscillator.java:402-405 |
| Wave n (WT position; additive wavedest; exciter Excite) | `wave + Σ src·d`, clamped 0..1 | ±1 of the full travel | WaveTableOscillator.java:130-133 |
| Filter n | `MAXF·(VALX(freq) + fenv·VALXC(envamt) + Σ src·d)` · keytrack · `(1 − lfo1·amt1·d − lfo2·amt2·d)`, clamped 20..21600 | env, key, vel, wheel, press: **+21600 Hz linear** at full. LFOs: **×0..×2 (multiplicative, inverted)** | MultiModeFilter.java:104-118 |
| Noise | `max(0, VALX(noise) + Σ src·d)` | +1.0 level (= noise fader at 1) | AnalogSynthVoice.java:675-684 |
| Ring | `clamp01(VAL(/osc/2/am) + Σ src·d)` | ±1 depth (0 plain OSC2 … 1 OSC1·OSC2) | WaveTableOscillator.java render2nd |
| Delay time | `base·(1 + 0.5·(lfo1·amt1·d + lfo2·amt2·d + press·d + wheel·d))` | ±50 % of time. **Global** LFO, not per voice | TapeDelay.java:44-49 |
| LFO Amt | additive to amount, see above | ±1 | AnalogSynthVoice.java:533-552 |
| LFO Rate | `rateHz + Σ src·d·499.97`, clamped .03..500 Hz | **+500 Hz linear**: tiny values only | LFO.java:228-242 |
| OSC Mix | mix position + Σ src·d (lfo term × amt) | ±1 of the mix travel | AnalogSynthVoice.java:557-565 |
| Vol (LFO1, LFO2, wheel) | amp env × `(1 + lfo·amt·d + wheel·d + lfo2·amt2·d)` | ×0..×2 (tremolo) | AnalogSynthVoice.java:687-689 |
| Res n (all 9 sources) | `clamp01(VAL(/filter/n/resonance) + Σ src·d)`, LFOs × their amount, once per buffer | ±1 of the resonance travel | MultiModeFilter.updateFreqResponse |
| Amp Env Attack (all 9) | tA × 2^(6·clamp(Σ src·d, ±1)), sampled **at note-on**, kept within 2 ms..16 s | ÷64..×64 | AnalogSynthVoice.scaleAmpEnv |
| Amp Env Time (all 9) | tD and tR × 2^(6·clamp(Σ src·d, ±1)): Decay **at note-on**, Release **at note-off** (velocity = the note's); Sustain unchanged | ÷64..×64 | AnalogSynthVoice.scaleAmpEnv |

**Path oddities:**
- `/mod/env/depth/wave` (not `/wave/1`).
- `/mod/env/depth/am` is env1 → ring, and is VALC.
- `/mod/env/2/depth/filter` (not `/filter/1`).
- `/mod/press/depth/filter` (not `/filter/1`).
- **`/osc/mode`** is OSC 1's engine, **`/osc/2/mode`** OSC 2's (patch format 16; one for both before): `values()[round(v·4)]`: 0 VA, .25 Table, .5 Additive, .75 Exciter, 1 FM (since v11; before it 0, ⅓, ⅔, 1 for the first four). Ring and sync work across engines. Each oscillator's sub needs VA on that oscillator; `/osc/add/*` and `/osc/fm/*` without a number act on every oscillator with that engine.
- `/mod/press/depth/lfo` is pressure → **LFO 1 rate**, not amount (LFO.java:207). P.java's comment is wrong.

**Engine coverage:**

| target | BLEP | Wavetable | Additive | Exciter | FM |
|---|---|---|---|---|---|
| Pitch All via env2/press/key/wheel | **OSC1 only**: OSC2 drops them, so they detune (BlepOscillator.java:510-515) | both | both | both | both |
| PW columns | Width (pulse width, sine bend, triangle skew, double-saw offset) | — | `pwdest` control | Position n, all sources, while the string rings (format 17) | Feedback n (Env 1/2 on VALC, the rest VALXC, added to the fader) |
| Wave columns | **—** (BLEP reads `VAL` raw) | frame position | `wavedest` control | Excite sampled **at note-on** from the global LFOs, Turing, Wheel, Velocity and Key; Env 1 / 2 and Pressure ignored (ExciterOscillator.trigger) | Amount n (VALXC, added to the fader before squaring) |
| Ring via matrix | yes | yes | yes | **no**: `/osc/2/am` base only | yes |
| sub, `/osc/2/keytrack` | yes | — | — | — | — |

**Values for typical amounts:**
- **Vibrato ±s semitones:** VALXC ≈ 2^(s/12)−1. Gives ±¼ st .674, ±½ st .707, ±1 st .747, ±2 st .796. Use mirror values (1−v) to flip the phase.
- **Filter LFO ±20 %:** .834. ±40 %: .9.
- **Filter env sweep:** +2 kHz .776, +5 kHz .847, +10 kHz .912.
- **Res:** ±.1 resonance .78, ±.25 .854, ±.5 .92.
- **Amp Env Attack / Time:** octaves o (at source 1) → VALXC = o/6: ×2 .819, ×4 .88, ×8 .92, ×16 .952; mirrored below .5 (÷4 .12). Soft notes slower, hard ones faster: base attack slow, `/mod/vel/depth/attack` < .5. Piano-like low notes longer: `/mod/key/depth/time` < .5 (key is +1 four octaves up).
- **Pitch env:** +1 oct = 1.0, +7 st .92, +1 st .747. Pitch drops use v < .5.
- **Pitch 2** (any source, format 15): semitones s at source 1 → VALXC = s/48: +8 ¢ .6, +¼ st .634, +1 st .69, +3 st .75, +7 st .81, +12 st .854, +24 st .92, +36 st .965, +48 st 1. Pitch drops use v < .5. The fader reads in st.
- **PW:** LFO ±.2 = .834; env ±.2 = .6 (VALC).
- **LFO rate mod:** ±1 Hz .606, ±5 Hz .658.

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
- **Sustain = v⁴** (:196-198): −3 dB .917, −6 dB .841, −9 dB .772, −12 dB .708, −18 dB .596, −24 dB .5.
- **Velocity** `/amp/velocity` > 0: peak = vel and sustain = S·vel (linear, so vel 64 = −6 dB). Off: peak 1.
- **Loop** (`/amp/env/loop`, `/filter/n/env/loop`, `/mod/env/loop`, `/mod/env/2/loop`) > 0: sustain is ignored. Attack → decay to −80 dB over tD → retrigger, repeating while the key is held. Period ≈ 0.78·tA + (audible part of tD). Release as normal (:38-58, 101).
- **Strike** (`/amp/env/strike`, 390, the Amp module's switch; 0 in older patches): every note plays attack and a decay to −80 dB over tD, then ends; Sustain, Release and note-off are ignored, so a tap and a held key sound the same. Not with Loop (Loop wins, note-off then works as usual).
- **Lowpass gate** (`/amp/lpg/*`, 387-389; Mode 0 in older patches: VCA, unchanged): a vactrol follows the amp level (envelope × LFO / wheel volume terms): one pole, rising with τ = 0.5 + 4.5·Response ms, falling with τ = 0.02·30^Response s (20 … 600 ms; .4 = 78 ms), twice as slow near closed (τ / (.5 + .5·level)). Its level L opens a two-pole lowpass (two TPT one-poles, 12 dB/oct, no resonance) on the voice's stereo output after the filters, the voice's last stage (so a resonant filter's ring darkens as the gate closes): fc = 20 Hz · (top / 20 Hz)^L, top = 200 Hz · 100^Color (200 Hz … 20 kHz; .7 = 5 kHz). **Mode** 0 VCA (no gate), ½ **LPG** (L is also the voice's gain, in place of the envelope: the note rings on after the envelope as L falls; the voice ends below −70 dB), 1 **LP** (lowpass only, the envelope's gain). Labels: Response as the fall time, Color as the top in Hz.
- **Sync** (MIDI clock, `/…/env/sync` 234-241, off by default): with Loop on, one loop lasts the Decay fader's note value (`sync.NoteValues`: 24 steps from 1/32T up to 4 bars D, Decay 0 = 1/32T, 1 = 4 bars D) at the stable clock tempo, exactly (sample count, fraction carried); the attack keeps its time, the decay fades to −80 dB in what is left. Without Loop, Sync does nothing.
- **LFO Sync** (`/mod/n/sync`): one cycle = the Rate fader's note value (top = 1/32T, bottom = 4 bars D); the phase comes from the clock's beat position, so all voices agree and Start returns to the bar; Retrig starts the cycle at the note-on instead. Matrix rate modulation is ignored while synced. S&H: one new value per cycle.
- **Delay Sync** (`/fx/delay/sync`): Time / Time R in note values from 1/32T to 1 bar (0 → 1/32T, 1 → 1 bar), halved until they fit the 2.5 s line (a bar below 96 BPM; free times still scale to 2 s). Without a clock: 120 BPM, or the last tempo heard.

### 4.2 Gain staging (AnalogSynthVoice.java:565-570; AnalogSynth.java:172-181)

```
gain    = (/osc/gain)⁴ · 0.75                      (.8 → .307, .9 → .492, .7 → .18)
osc1Vol = √(.5(1−c_mix))·gain,  osc2Vol = √(.5(1+c_mix))·gain   (mix 0 = OSC1 only, 1 = OSC2 only)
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

- **Noise** (`/osc/noiselevel`): uniform ±0.5·v⁴, **not scaled by gain or mix**. It is **added to both osc buses**, so in serial / all-off routing it sums to ±1·v⁴ (AnalogSynthVoice.java:571,677-686).
- **Master:** `(/amp/volume)⁴·1.6` (.79 → .623, .85 → .835, .9 → 1.05), **×4 with the Exciter on both oscillators** (in a mixed pair the ×4 is on the Exciter's own level and, on OSC 1, on the ring's carrier instead) (`P.EXCITER_OUTPUT_TRIM`, +12 dB, since patch format 12: its strings are that much quieter at full Gain; older Exciter patches load with Volume × 4^-¼). Then the limiter, then the soft clip (§11).

### 4.3 Sub oscillators (BLEP, one per oscillator)

- `/osc/sub/volume`: linear VAL, added after the OSC 1·2 mix at OSC 1's full level (Gain, not osc1Vol: 1 = as loud as OSC 1 with the mix on OSC 1), so it stays at any mix. Format 15; before, it was added to OSC1 before osc1Vol and went silent with the mix on OSC 2 (migrated: × √(1 − mix)).
- `/osc/sub/divide`: divisor N = 2 + round(3·VAL): 0 = ÷2 (−1 oct), ⅓ = ÷3 (−19 semitones, an octave and a fifth), ⅔ = ÷4 (−2 oct), 1 = ÷5 (−27.9 semitones, two octaves and a major third). A divider: OSC1's wraps are counted 0..N−1 and the sub's phase is (count + OSC1 phase) / N, so it stays locked to OSC1. Patch format 14; before, `/osc/sub/low` > 0 meant −2 oct (migrated to ⅔).
- `/osc/sub/wave`: 3 steps, VAL < .25 naive triangle ±1, < .75 PolyBLEP saw ±1 (rising, its drop on an OSC1 wrap), else PolyBLEP square ±1. Was `/osc/sub/square` (0 triangle, 1 square, the same values; no format change).
- It follows OSC1's modulated pitch, and it is part of the ring-mod carrier at its fader level (BlepOscillator.java processBuffer1st). With Per-Osc routing it goes through Filter 1 with OSC 1.
- **OSC 2's own:** `/osc/2/sub/volume`, `/divide`, `/wave`, the same laws and values; it needs VA on OSC 2 (OSC 1 can have any engine). It divides OSC 2's cycles, so it follows Tune, Pitch 2 and Key Follow; with `/osc/2/sync` on it divides **OSC 1's** cycles (the pitch one hears) and holds still while OSC 2 is swept. After the mix at OSC 2's full level, **not ring-modulated**, through Filter 2 with Per-Osc routing. New with default 0, no format change.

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
  - **OSC1** untuned takes **v⁴ seconds** whatever the interval: .5 = 62 ms, .6 = 130 ms, .7 = 240 ms, .8 = 410 ms, .9 = 656 ms.
  - A tuned oscillator (OSC2, or OSC1 with `/osc/1/tuning`) starts at the previous note's *undetuned* frequency and uses the step size of the undetuned interval, but travels to its *detuned* target. With a coarse tuning it slides much longer (e.g. ~19× for a 1-semitone step with OSC2 +12 st).
  - A repeated note has step 0 and jumps.
- **Mono** `/osc/mono` > 0: one voice. While other keys are held, a new key is legato (no envelope retrigger). Releasing a key returns to the last held key, legato (AnalogSynth.java:251-305).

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
| `/fx/reverb/type` | 0 **Room** (Freeverb: 8 parallel combs + 4 allpasses a side; its longest comb flutters at ~30 Hz, the metallic ring), > 0 **Plate** (`PlateReverb`, Mutable Instruments Elements' plate: 4 input allpasses, a modulated figure-eight loop, no comb ring). Same Amount, Width, Pre-delay laws and wet level (±1 dB); Size sets the same RT60 but never below 1.4 s (`PlateReverb.decaySeconds`, the label follows the type); Damp sets the loop low-pass, .97 − .67·v at 32 kHz (0 bright, 1 dark). Pi 3B: Plate 1.8 % of a core, Room 3.5 %. Default 0 (older patches unchanged) | Plate for pads, keys, anything long; Room for short rooms |
| `/fx/delay/type` | 0 tape, > 0 digital | |
| `/fx/delay/wet` | wet = v² (format 9 and older: wet = v, migrated as √v); out = in·(1−wet) + delayed·wet. **Line input = L+R** (+6 dB for centred sound). wet 1 = no dry | .39–.55 (wet .15–.3) |
| `/fx/delay/feedback` | linear VAL. Decays for any fb < 1; 1.0 holds forever. Build-up under sustained input: digital 1/(1−fb), tape 1/(1−fb²) | .25–.5 |
| `/fx/delay/rate` | T = 2000·(.001+.999·v⁴) ms: 125 ms .498, 250 ms .594, 375 ms .657, 500 ms .707, 750 ms .782 | |
| `/fx/delay/rateright` | right tap time, **digital only** | |

- **Tape** (TapeDelay.java:44-87): ping-pong. The L line = input + R feedback, the R line = L feedback only, so echoes are L at T, R at 2T, L at 3T. Time changes glide (~290 ms half-time). A patch load glides from the previous patch's time. The time starts at 0 only in a fresh engine or after a delay-type switch or All Sound Off (`initPatch`). PatchReport builds a fresh engine, so its tape renders start with a glide from 0. Ignores rateright.
- **Digital** (DigitalDelay.java:47-92): L/R taps with their own times and self-feedback; both lines get L+R.
- **Limiter** (AnalogSynth.java:90; Limiter.java): threshold 1.0, applied **after** the volume. Attack 2 ms with no look-ahead, release 1 s.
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
- **Global LFO:** a separate synth-wide pair drives delay time and the exciter's note-on Excite. It uses `MOD_AMOUNT_COMBINED` from the last processed voice.
- **Amount:** see §2. `/mod/2/depth/lfoamt` (LFO 2 → LFO 1 amount) and `/mod/1/depth/lfo2amt` cross-modulate.

## 7a. Turing machine (modules/mod/TuringMachine.java)

A looping line of step values; its matrix row has LFO 2's targets (plus LFO 2 amount and rate), scaled the same way but without an amount.

- **Length** `/turing/length`: 2 + round(v·14) steps. Default .4286 = 8.
- **Rate** `/turing/rate`: .05·800^v steps per second. Default .6 = 2.76 Hz. With **Sync** `/turing/sync`: one step per note value (as LFO Rate, `NoteValues.lfoIndex`), counted from beat 0, so step 1 falls on the bar.
- **Key** `/turing/key` > 0: no clock; every note-on (legato too) takes the next step and that voice holds it. The shared value (delay time, Exciter excite) follows the last note.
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
| wavedest, pwdest | `/osc/n/add/wavedest`, `pwdest` | `round(v·5)`: 0 Bright, .2 Odd/Even, .4 Formant, .6 Focus, .8 Stretch, 1 Comb (:281-282,314). Defaults: wave → Bright, pw → Odd/Even |

- With OSC2 volume 0 (mix 0), OSC2 is paused (:559).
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
- The two strings are mixed by `/osc/mix`.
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
- Post-volume peaks above 1.0 hit the limiter: 2 ms attack, no look-ahead, 1 s release, so it pumps.
- Above 0.9 the soft clip bends.
- Keep the **peak < 0.9** (the plan's gate: below the soft-clip knee).
- The ladder at high resonance, additive peaks (up to 3× raw) and pulse waves are the usual culprits.

---

## Appendix: every pathed parameter and its default (generated from P.java:690-946, 990-1188)

| idx | path | name | default |
|---|---|---|---|
| 1 | `/play/mod/wheel` | MOD_WHEEL | 0 |
| 2 | `/osc/1/wave` | OSC1_WAVE | 0.33333 |
| 3 | `/osc/2/wave` | OSC2_WAVE | 0.5 |
| 4 | `/osc/2/tuning` | OSC2_TUNING | 0.5 |
| 5 | `/osc/noiselevel` | OSC_NOISE_LEVEL | 0 |
| 6 | `/filter/1/freq` | FILTER1_FREQ | 0.5 |
| 7 | `/filter/1/res` | FILTER1_RESONANCE | 0 |
| 8 | `/filter/1/env/amount` | FILTER1_ENV_DEPTH | 0.5 |
| 9 | `/filter/1/type` | FILTER1_TYPE | 0 |
| 10 | `/filter/1/env/1` | FILTER1_ENV_A | 0 |
| 11 | `/filter/1/env/2` | FILTER1_ENV_D | 0 |
| 12 | `/filter/1/env/3` | FILTER1_ENV_S | 0 |
| 13 | `/filter/1/env/4` | FILTER1_ENV_R | 0 |
| 14 | `/amp/env/1` | AMP_ENV_A | 0 |
| 15 | `/amp/env/2` | AMP_ENV_D | 0 |
| 16 | `/amp/env/3` | AMP_ENV_S | 1 |
| 17 | `/amp/env/4` | AMP_ENV_R | 0 |
| 18 | `/osc/mix` | OSC_1_2_MIX | 0.5 |
| 20 | `/mod/1/depth/filter/1` | MOD_FILTER1_AMOUNT | 0.5 |
| 22 | `/mod/1/rate` | MOD_RATE | 0.66667 |
| 23 | `/amp/volume` | VOLUME | 0.79 |
| 24 | `/amp/velocity` | AMP_ENV_VELOCITY_SENS | 0 |
| 25 | `/filter/1/velocity` | FILTER1_ENV_VELOCITY_SENS | 0 |
| 26 | `/osc/2/sync` | OSC2_SYNC | 0 |
| 27 | `/osc/2/am` | OSC2_AM | 0 |
| 28 | `/filter/1/kbdtracking` | FILTER1_TRACK_KEYBOARD | 0.5 |
| 29 | `/fx/overdrive` | OVERDRIVE | 0 |
| 30 | `/mod/1/depth/pitch` | MOD_PITCH_AMOUNT | 0.5 |
| 31 | `/osc/gliderate` | OSC_GLIDE_RATE | 0 |
| 32 | `/osc/mono` | OSC_MONO | 0 |
| 33 | `/filter/2/freq` | FILTER2_FREQ | 0.5 |
| 34 | `/filter/2/res` | FILTER2_RESONANCE | 0 |
| 35 | `/filter/2/env/amount` | FILTER2_ENV_DEPTH | 0.5 |
| 36 | `/filter/2/type` | FILTER2_TYPE | 0.16667 |
| 37 | `/mod/1/depth/filter/2` | MOD_FILTER2_AMOUNT | 0.5 |
| 38 | `/filter/2/enable` | FILTER2_ON | 0 |
| 39 | `/filter/2/kbdtracking` | FILTER2_TRACK_KEYBOARD | 0.5 |
| 40 | `/filter/2/env/1` | FILTER2_ENV_A | 0 |
| 41 | `/filter/2/env/2` | FILTER2_ENV_D | 0 |
| 42 | `/filter/2/env/3` | FILTER2_ENV_S | 0 |
| 43 | `/filter/2/env/4` | FILTER2_ENV_R | 0 |
| 44 | `/filter/2/velocity` | FILTER2_ENV_VELOCITY_SENS | 0 |
| 45 | `/mod/1/depth/pitch/2` | MOD_PITCH2_AMOUNT | 0.5 |
| 46 | `/osc/2/tuning/fine` | OSC2_TUNING_FINE | 0.66667 |
| 47 | `/mod/1/depth/wave/1` | MOD_WAVE1_AMOUNT | 0.5 |
| 48 | `/osc/1/waveset` | OSC1_WAVE_SET | 0 |
| 49 | `/osc/2/waveset` | OSC2_WAVE_SET | 0 |
| 50 | `/filter/1/enable` | FILTER1_ON | 0 |
| 51 | `/filter/parallel` | FILTER_PARALLEL | 0 |
| 52 | `/filter/parallelmix` | FILTER_PARALLEL_MIX | 0.5 |
| 53 | `/mod/env/1` | MOD_ENV1_A | 0 |
| 54 | `/mod/env/2` | MOD_ENV1_D | 0 |
| 55 | `/mod/env/3` | MOD_ENV1_S | 0 |
| 56 | `/mod/env/4` | MOD_ENV1_R | 0 |
| 57 | `/mod/env/depth/pitch` | MOD_ENV1_PITCH_AMOUNT | 0.5 |
| 58 | `/mod/env/depth/pitch/2` | MOD_ENV1_PITCH2_AMOUNT | 0.5 |
| 59 | `/mod/env/depth/wave` | MOD_ENV1_WAVE_AMOUNT | 0.5 |
| 60 | `/mod/env/depth/noise` | MOD_ENV1_NOISE_AMOUNT | 0.5 |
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
| 73 | `/osc/gain` | OSC_GAIN | 0.8 |
| 75 | `/fx/reverb/oneknob` | REVERB_ONE_KNOB | 0 |
| 76 | `/fx/spread` | SPREAD | 0 |
| 77 | `/mod/1/depth/wave/2` | MOD_WAVE2_AMOUNT | 0.5 |
| 78 | `/mod/1/depth/vol` | MOD_VOL_AMOUNT | 0.5 |
| 79 | `/mod/env/depth/am` | MOD_ENV1_AM_AMOUNT | 0.5 |
| 80 | `/fx/delay/rate` | DELAY_RATE | 0.66 |
| 81 | `/fx/delay/feedback` | DELAY_FEEDBACK | 0 |
| 82 | `/filter/1/overload` | FILTER1_OVERLOAD | 0 |
| 83 | `/filter/2/overload` | FILTER2_OVERLOAD | 0 |
| 84 | `/fx/delay/type` | DELAY_TYPE | 0 |
| 85 | `/fx/delay/rateright` | DELAY_RATE_RIGHT | 0.66 |
| 86 | `/mod/1/depth/delaytime` | MOD_DELAY_TIME_AMOUNT | 0.5 |
| 87 | `/mod/env/2/1` | MOD_ENV2_A | 0 |
| 88 | `/mod/env/2/2` | MOD_ENV2_D | 0 |
| 89 | `/mod/env/2/3` | MOD_ENV2_S | 1 |
| 90 | `/mod/env/2/4` | MOD_ENV2_R | 0 |
| 91 | `/mod/env/2/loop` | MOD_ENV2_LOOP | 0 |
| 92 | `/mod/env/2/depth/pitch` | MOD_ENV2_PITCH_AMOUNT | 0.5 |
| 93 | `/mod/env/2/depth/pitch/2` | MOD_ENV2_PITCH2_AMOUNT | 0.5 |
| 94 | `/mod/env/2/depth/pw/1` | MOD_ENV2_PW1_AMOUNT | 0.5 |
| 95 | `/mod/env/2/depth/pw/2` | MOD_ENV2_PW2_AMOUNT | 0.5 |
| 96 | `/mod/env/2/depth/filter` | MOD_ENV2_FILTER_AMOUNT | 0.5 |
| 97 | `/mod/env/2/depth/lforate` | MOD_ENV2_LFORATE_AMOUNT | 0.5 |
| 98 | `/mod/env/2/depth/osc2vol` | MOD_ENV2_OSC2_VOL_AMOUNT | 0.5 |
| 99 | `/mod/env/2/depth/noise` | MOD_ENV2_NOISE_AMOUNT | 0.5 |
| 100 | `/mod/env/depth/pw/1` | MOD_ENV1_PW1_AMOUNT | 0.5 |
| 101 | `/mod/env/depth/pw/2` | MOD_ENV1_PW2_AMOUNT | 0.5 |
| 102 | `/osc/1/pw` | OSC1_PULSE_WIDTH | 0.5 |
| 103 | `/osc/2/pw` | OSC2_PULSE_WIDTH | 0.5 |
| 104 | `/osc/sub/volume` | OSC_SUB_VOLUME | 0 |
| 105 | `/osc/sub/divide` | OSC_SUB_DIVIDE | 0 |
| 106 | `/osc/sub/wave` | OSC_SUB_WAVE | 0 |
| 107 | `/mod/1/depth/pw/1` | MOD_PW1_AMOUNT | 0.5 |
| 108 | `/mod/1/depth/pw/2` | MOD_PW2_AMOUNT | 0.5 |
| 109 | `/mod/press/depth/pitch` | MOD_PRESS_PITCH_AMOUNT | 0.5 |
| 110 | `/mod/press/depth/pitch/2` | MOD_PRESS_PITCH2_AMOUNT | 0.5 |
| 111 | `/mod/press/depth/filter` | MOD_PRESS_FILTER_AMOUNT | 0.5 |
| 112 | `/mod/press/depth/lfo` | MOD_PRESS_LFO_AMOUNT | 0.5 |
| 113 | `/osc/2/keytrack` | OSC2_KEYTRACKING | 1 |
| 114 | `/mod/env/velsens` | MOD_ENV1_VEL_SENS | 0 |
| 115 | `/mod/env/2/velsens` | MOD_ENV2_VEL_SENS | 0 |
| 116 | `/mod/1/depth/osc2vol` | MOD_LFO_OSC2VOL_AMOUNT | 0.5 |
| 117 | `/mod/1/depth/ring` | MOD_LFO_RING_AMOUNT | 0.5 |
| 118 | `/mod/1/depth/noise` | MOD_LFO_NOISE_AMOUNT | 0.5 |
| 119 | `/mod/1/depth/lforate` | MOD_LFO_LFORATE_AMOUNT | 0.5 |
| 120 | `/mod/env/depth/wave/2` | MOD_ENV1_WAVE2_AMOUNT | 0.5 |
| 121 | `/mod/env/depth/filter/1` | MOD_ENV1_FILTER1_AMOUNT | 0.5 |
| 122 | `/mod/env/depth/filter/2` | MOD_ENV1_FILTER2_AMOUNT | 0.5 |
| 123 | `/mod/env/depth/osc2vol` | MOD_ENV1_OSC2VOL_AMOUNT | 0.5 |
| 124 | `/mod/env/depth/lforate` | MOD_ENV1_LFORATE_AMOUNT | 0.5 |
| 125 | `/mod/env/2/depth/wave/1` | MOD_ENV2_WAVE1_AMOUNT | 0.5 |
| 126 | `/mod/env/2/depth/wave/2` | MOD_ENV2_WAVE2_AMOUNT | 0.5 |
| 127 | `/mod/env/2/depth/filter/2` | MOD_ENV2_FILTER2_AMOUNT | 0.5 |
| 128 | `/mod/env/2/depth/ring` | MOD_ENV2_RING_AMOUNT | 0.5 |
| 129 | `/mod/press/depth/pw/1` | MOD_PRESS_PW1_AMOUNT | 0.5 |
| 130 | `/mod/press/depth/pw/2` | MOD_PRESS_PW2_AMOUNT | 0.5 |
| 131 | `/mod/press/depth/wave/1` | MOD_PRESS_WAVE1_AMOUNT | 0.5 |
| 132 | `/mod/press/depth/wave/2` | MOD_PRESS_WAVE2_AMOUNT | 0.5 |
| 133 | `/mod/press/depth/filter/2` | MOD_PRESS_FILTER2_AMOUNT | 0.5 |
| 134 | `/mod/press/depth/osc2vol` | MOD_PRESS_OSC2VOL_AMOUNT | 0.5 |
| 135 | `/mod/press/depth/ring` | MOD_PRESS_RING_AMOUNT | 0.5 |
| 136 | `/mod/press/depth/noise` | MOD_PRESS_NOISE_AMOUNT | 0.5 |
| 137 | `/mod/press/depth/delaytime` | MOD_PRESS_DELAY_AMOUNT | 0.5 |
| 138 | `/mod/key/depth/pitch` | MOD_KEY_PITCH1_AMOUNT | 0.5 |
| 139 | `/mod/key/depth/pitch/2` | MOD_KEY_PITCH2_AMOUNT | 0.5 |
| 140 | `/mod/key/depth/pw/1` | MOD_KEY_PW1_AMOUNT | 0.5 |
| 141 | `/mod/key/depth/pw/2` | MOD_KEY_PW2_AMOUNT | 0.5 |
| 142 | `/mod/key/depth/wave/1` | MOD_KEY_WAVE1_AMOUNT | 0.5 |
| 143 | `/mod/key/depth/wave/2` | MOD_KEY_WAVE2_AMOUNT | 0.5 |
| 144 | `/mod/key/depth/filter/1` | MOD_KEY_FILTER1_AMOUNT | 0.5 |
| 145 | `/mod/key/depth/filter/2` | MOD_KEY_FILTER2_AMOUNT | 0.5 |
| 146 | `/mod/key/depth/osc2vol` | MOD_KEY_OSC2VOL_AMOUNT | 0.5 |
| 147 | `/mod/key/depth/ring` | MOD_KEY_RING_AMOUNT | 0.5 |
| 148 | `/mod/key/depth/noise` | MOD_KEY_NOISE_AMOUNT | 0.5 |
| 149 | `/mod/key/depth/lforate` | MOD_KEY_LFORATE_AMOUNT | 0.5 |
| 150 | `/mod/vel/depth/pw/1` | MOD_VEL_PW1_AMOUNT | 0.5 |
| 151 | `/mod/vel/depth/pw/2` | MOD_VEL_PW2_AMOUNT | 0.5 |
| 152 | `/mod/vel/depth/wave/1` | MOD_VEL_WAVE1_AMOUNT | 0.5 |
| 153 | `/mod/vel/depth/wave/2` | MOD_VEL_WAVE2_AMOUNT | 0.5 |
| 154 | `/mod/vel/depth/filter/1` | MOD_VEL_FILTER1_AMOUNT | 0.5 |
| 155 | `/mod/vel/depth/filter/2` | MOD_VEL_FILTER2_AMOUNT | 0.5 |
| 156 | `/mod/vel/depth/osc2vol` | MOD_VEL_OSC2VOL_AMOUNT | 0.5 |
| 157 | `/mod/vel/depth/ring` | MOD_VEL_RING_AMOUNT | 0.5 |
| 158 | `/mod/vel/depth/noise` | MOD_VEL_NOISE_AMOUNT | 0.5 |
| 160 | `/mod/wheel/depth/pitch` | MOD_WHEEL_PITCH1_AMOUNT | 0.5 |
| 161 | `/mod/wheel/depth/pitch/2` | MOD_WHEEL_PITCH2_AMOUNT | 0.5 |
| 162 | `/mod/wheel/depth/pw/1` | MOD_WHEEL_PW1_AMOUNT | 0.5 |
| 163 | `/mod/wheel/depth/pw/2` | MOD_WHEEL_PW2_AMOUNT | 0.5 |
| 164 | `/mod/wheel/depth/wave/1` | MOD_WHEEL_WAVE1_AMOUNT | 0.5 |
| 165 | `/mod/wheel/depth/wave/2` | MOD_WHEEL_WAVE2_AMOUNT | 0.5 |
| 166 | `/mod/wheel/depth/filter/1` | MOD_WHEEL_FILTER1_AMOUNT | 0.5 |
| 167 | `/mod/wheel/depth/filter/2` | MOD_WHEEL_FILTER2_AMOUNT | 0.5 |
| 168 | `/mod/wheel/depth/vol` | MOD_WHEEL_VOL_AMOUNT | 0.5 |
| 169 | `/mod/wheel/depth/osc2vol` | MOD_WHEEL_OSC2VOL_AMOUNT | 0.5 |
| 170 | `/mod/wheel/depth/ring` | MOD_WHEEL_RING_AMOUNT | 0.5 |
| 171 | `/mod/wheel/depth/noise` | MOD_WHEEL_NOISE_AMOUNT | 0.5 |
| 172 | `/mod/wheel/depth/lforate` | MOD_WHEEL_LFORATE_AMOUNT | 0.5 |
| 173 | `/mod/wheel/depth/delaytime` | MOD_WHEEL_DELAY_AMOUNT | 0.5 |
| 174 | `/mod/env/depth/lfoamt` | MOD_ENV1_LFOAMT_AMOUNT | 0.5 |
| 175 | `/mod/env/2/depth/lfoamt` | MOD_ENV2_LFOAMT_AMOUNT | 0.5 |
| 176 | `/mod/press/depth/lfoamt` | MOD_PRESS_LFOAMT_AMOUNT | 0.5 |
| 177 | `/mod/wheel/depth/lfoamt` | MOD_WHEEL_LFOAMT_AMOUNT | 0.5 |
| 178 | `/mod/key/depth/lfoamt` | MOD_KEY_LFOAMT_AMOUNT | 0.5 |
| 179 | `/mod/vel/depth/lfoamt` | MOD_VEL_LFOAMT_AMOUNT | 0.5 |
| 180 | `/amp/bassboost` | BASS_BOOSTER_LEVEL | 0 |
| 181 | `/osc/1/add/formant` | ADD1_FORMANT | 0.5 |
| 182 | `/osc/2/add/formant` | ADD2_FORMANT | 0.5 |
| 183 | `/osc/1/add/focus` | ADD1_FOCUS | 0 |
| 184 | `/osc/2/add/focus` | ADD2_FOCUS | 0 |
| 185 | `/osc/1/add/stretch` | ADD1_STRETCH | 0.5 |
| 186 | `/osc/2/add/stretch` | ADD2_STRETCH | 0.5 |
| 187 | `/osc/1/add/comb` | ADD1_COMB | 0 |
| 188 | `/osc/2/add/comb` | ADD2_COMB | 0 |
| 189 | `/osc/1/add/wavedest` | ADD1_WAVE_DEST | 0 |
| 190 | `/osc/2/add/wavedest` | ADD2_WAVE_DEST | 0 |
| 191 | `/osc/1/add/pwdest` | ADD1_PW_DEST | 0.2 |
| 192 | `/osc/2/add/pwdest` | ADD2_PW_DEST | 0.2 |
| 193 | — (format ≤ 19: `/osc/add/decay`) | ADD_DECAY_V19 | 0 |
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
| 205 | `/mod/2/depth/pitch` | MOD_LFO2_PITCH_AMOUNT | 0.5 |
| 206 | `/mod/2/depth/pitch/2` | MOD_LFO2_PITCH2_AMOUNT | 0.5 |
| 207 | `/mod/2/depth/pw/1` | MOD_LFO2_PW1_AMOUNT | 0.5 |
| 208 | `/mod/2/depth/pw/2` | MOD_LFO2_PW2_AMOUNT | 0.5 |
| 209 | `/mod/2/depth/wave/1` | MOD_LFO2_WAVE1_AMOUNT | 0.5 |
| 210 | `/mod/2/depth/wave/2` | MOD_LFO2_WAVE2_AMOUNT | 0.5 |
| 211 | `/mod/2/depth/filter/1` | MOD_LFO2_FILTER1_AMOUNT | 0.5 |
| 212 | `/mod/2/depth/filter/2` | MOD_LFO2_FILTER2_AMOUNT | 0.5 |
| 213 | `/mod/2/depth/noise` | MOD_LFO2_NOISE_AMOUNT | 0.5 |
| 214 | `/mod/2/depth/ring` | MOD_LFO2_RING_AMOUNT | 0.5 |
| 215 | `/mod/2/depth/delaytime` | MOD_LFO2_DELAY_AMOUNT | 0.5 |
| 216 | `/mod/2/depth/lfoamt` | MOD_LFO2_LFOAMT_AMOUNT | 0.5 |
| 217 | `/mod/2/depth/lforate` | MOD_LFO2_LFORATE_AMOUNT | 0.5 |
| 218 | `/mod/2/depth/osc2vol` | MOD_LFO2_OSC2VOL_AMOUNT | 0.5 |
| 219 | `/mod/2/depth/vol` | MOD_LFO2_VOL_AMOUNT | 0.5 |
| 220 | `/mod/2/depth/lfo2rate` | MOD_LFO2_LFO2RATE_AMOUNT | 0.5 |
| 221 | `/mod/1/depth/lfo2amt` | MOD_LFO_LFO2AMT_AMOUNT | 0.5 |
| 222 | `/mod/env/depth/lfo2amt` | MOD_ENV1_LFO2AMT_AMOUNT | 0.5 |
| 223 | `/mod/env/2/depth/lfo2amt` | MOD_ENV2_LFO2AMT_AMOUNT | 0.5 |
| 224 | `/mod/wheel/depth/lfo2amt` | MOD_WHEEL_LFO2AMT_AMOUNT | 0.5 |
| 225 | `/mod/press/depth/lfo2amt` | MOD_PRESS_LFO2AMT_AMOUNT | 0.5 |
| 226 | `/mod/vel/depth/lfo2amt` | MOD_VEL_LFO2AMT_AMOUNT | 0.5 |
| 227 | `/mod/key/depth/lfo2amt` | MOD_KEY_LFO2AMT_AMOUNT | 0.5 |
| 228 | `/mod/1/depth/lfo2rate` | MOD_LFO_LFO2RATE_AMOUNT | 0.5 |
| 229 | `/mod/env/depth/lfo2rate` | MOD_ENV1_LFO2RATE_AMOUNT | 0.5 |
| 230 | `/mod/env/2/depth/lfo2rate` | MOD_ENV2_LFO2RATE_AMOUNT | 0.5 |
| 231 | `/mod/wheel/depth/lfo2rate` | MOD_WHEEL_LFO2RATE_AMOUNT | 0.5 |
| 232 | `/mod/press/depth/lfo2rate` | MOD_PRESS_LFO2RATE_AMOUNT | 0.5 |
| 233 | `/mod/key/depth/lfo2rate` | MOD_KEY_LFO2RATE_AMOUNT | 0.5 |
| 234 | `/mod/1/sync` | LFO1_SYNC | 0 |
| 235 | `/mod/2/sync` | LFO2_SYNC | 0 |
| 236 | `/mod/env/sync` | MOD_ENV1_SYNC | 0 |
| 237 | `/mod/env/2/sync` | MOD_ENV2_SYNC | 0 |
| 238 | `/filter/1/env/sync` | FILTER1_ENV_SYNC | 0 |
| 239 | `/filter/2/env/sync` | FILTER2_ENV_SYNC | 0 |
| 240 | `/amp/env/sync` | AMP_ENV_SYNC | 0 |
| 241 | `/fx/delay/sync` | DELAY_SYNC | 0 |
| 242 | `/turing/length` | TURING_LENGTH | 0.4286 |
| 243 | `/turing/chance` | TURING_CHANCE | 0 |
| 244 | `/turing/jitter` | TURING_JITTER | 0.5 |
| 245 | `/turing/rate` | TURING_RATE | 0.6 |
| 246 | `/turing/sync` | TURING_SYNC | 0 |
| 247 | `/turing/key` | TURING_KEY | 0 |
| 248 | `/turing/depth/pitch` | MOD_TURING_PITCH_AMOUNT | 0.5 |
| 249 | `/turing/depth/pitch/2` | MOD_TURING_PITCH2_AMOUNT | 0.5 |
| 250 | `/turing/depth/pw/1` | MOD_TURING_PW1_AMOUNT | 0.5 |
| 251 | `/turing/depth/pw/2` | MOD_TURING_PW2_AMOUNT | 0.5 |
| 252 | `/turing/depth/wave/1` | MOD_TURING_WAVE1_AMOUNT | 0.5 |
| 253 | `/turing/depth/wave/2` | MOD_TURING_WAVE2_AMOUNT | 0.5 |
| 254 | `/turing/depth/filter/1` | MOD_TURING_FILTER1_AMOUNT | 0.5 |
| 255 | `/turing/depth/filter/2` | MOD_TURING_FILTER2_AMOUNT | 0.5 |
| 256 | `/turing/depth/noise` | MOD_TURING_NOISE_AMOUNT | 0.5 |
| 257 | `/turing/depth/ring` | MOD_TURING_RING_AMOUNT | 0.5 |
| 258 | `/turing/depth/delaytime` | MOD_TURING_DELAY_AMOUNT | 0.5 |
| 259 | `/turing/depth/lfoamt` | MOD_TURING_LFOAMT_AMOUNT | 0.5 |
| 260 | `/turing/depth/lforate` | MOD_TURING_LFORATE_AMOUNT | 0.5 |
| 261 | `/turing/depth/osc2vol` | MOD_TURING_OSC2VOL_AMOUNT | 0.5 |
| 262 | `/turing/depth/vol` | MOD_TURING_VOL_AMOUNT | 0.5 |
| 263 | `/turing/depth/lfo2amt` | MOD_TURING_LFO2AMT_AMOUNT | 0.5 |
| 264 | `/turing/depth/lfo2rate` | MOD_TURING_LFO2RATE_AMOUNT | 0.5 |
| 265–280 | `/turing/step/1..16` | TURING_STEP_FIRST + i | fixed random line |
| 281 | `/fx/chorus/ensemble` | CHORUS_TYPE | 0 |
| 282 | `/fx/reverb/size` | REVERB_SIZE | 0.5 |
| 283 | `/fx/reverb/damp` | REVERB_DAMP | 0.55 |
| 284 | `/fx/reverb/width` | REVERB_WIDTH | 1 |
| 285 | `/fx/reverb/predelay` | REVERB_PREDELAY | 0 |
| 286 | `/fx/chorus/rate` | CHORUS_RATE | 0.5 |
| 287 | `/fx/chorus/depth` | CHORUS_MOD_DEPTH | 0.5 |
| 288 | `/mod/1/depth/res/1` | MOD_LFO_RES1_AMOUNT | 0.5 |
| 289 | `/mod/2/depth/res/1` | MOD_LFO2_RES1_AMOUNT | 0.5 |
| 290 | `/mod/env/depth/res/1` | MOD_ENV1_RES1_AMOUNT | 0.5 |
| 291 | `/mod/env/2/depth/res/1` | MOD_ENV2_RES1_AMOUNT | 0.5 |
| 292 | `/mod/wheel/depth/res/1` | MOD_WHEEL_RES1_AMOUNT | 0.5 |
| 293 | `/mod/press/depth/res/1` | MOD_PRESS_RES1_AMOUNT | 0.5 |
| 294 | `/mod/vel/depth/res/1` | MOD_VEL_RES1_AMOUNT | 0.5 |
| 295 | `/mod/key/depth/res/1` | MOD_KEY_RES1_AMOUNT | 0.5 |
| 296 | `/turing/depth/res/1` | MOD_TURING_RES1_AMOUNT | 0.5 |
| 297 | `/mod/1/depth/res/2` | MOD_LFO_RES2_AMOUNT | 0.5 |
| 298 | `/mod/2/depth/res/2` | MOD_LFO2_RES2_AMOUNT | 0.5 |
| 299 | `/mod/env/depth/res/2` | MOD_ENV1_RES2_AMOUNT | 0.5 |
| 300 | `/mod/env/2/depth/res/2` | MOD_ENV2_RES2_AMOUNT | 0.5 |
| 301 | `/mod/wheel/depth/res/2` | MOD_WHEEL_RES2_AMOUNT | 0.5 |
| 302 | `/mod/press/depth/res/2` | MOD_PRESS_RES2_AMOUNT | 0.5 |
| 303 | `/mod/vel/depth/res/2` | MOD_VEL_RES2_AMOUNT | 0.5 |
| 304 | `/mod/key/depth/res/2` | MOD_KEY_RES2_AMOUNT | 0.5 |
| 305 | `/turing/depth/res/2` | MOD_TURING_RES2_AMOUNT | 0.5 |
| 306 | `/mod/1/depth/attack` | MOD_LFO_ATTACK_AMOUNT | 0.5 |
| 307 | `/mod/2/depth/attack` | MOD_LFO2_ATTACK_AMOUNT | 0.5 |
| 308 | `/mod/env/depth/attack` | MOD_ENV1_ATTACK_AMOUNT | 0.5 |
| 309 | `/mod/env/2/depth/attack` | MOD_ENV2_ATTACK_AMOUNT | 0.5 |
| 310 | `/mod/wheel/depth/attack` | MOD_WHEEL_ATTACK_AMOUNT | 0.5 |
| 311 | `/mod/press/depth/attack` | MOD_PRESS_ATTACK_AMOUNT | 0.5 |
| 312 | `/mod/vel/depth/attack` | MOD_VEL_ATTACK_AMOUNT | 0.5 |
| 313 | `/mod/key/depth/attack` | MOD_KEY_ATTACK_AMOUNT | 0.5 |
| 314 | `/turing/depth/attack` | MOD_TURING_ATTACK_AMOUNT | 0.5 |
| 315 | `/mod/1/depth/time` | MOD_LFO_TIME_AMOUNT | 0.5 |
| 316 | `/mod/2/depth/time` | MOD_LFO2_TIME_AMOUNT | 0.5 |
| 317 | `/mod/env/depth/time` | MOD_ENV1_TIME_AMOUNT | 0.5 |
| 318 | `/mod/env/2/depth/time` | MOD_ENV2_TIME_AMOUNT | 0.5 |
| 319 | `/mod/wheel/depth/time` | MOD_WHEEL_TIME_AMOUNT | 0.5 |
| 320 | `/mod/press/depth/time` | MOD_PRESS_TIME_AMOUNT | 0.5 |
| 321 | `/mod/vel/depth/time` | MOD_VEL_TIME_AMOUNT | 0.5 |
| 322 | `/mod/key/depth/time` | MOD_KEY_TIME_AMOUNT | 0.5 |
| 323 | `/turing/depth/time` | MOD_TURING_TIME_AMOUNT | 0.5 |
| 324 | `/osc/1/fm/ratio` | FM1_RATIO | 0.105 |
| 325 | `/osc/2/fm/ratio` | FM2_RATIO | 0.105 |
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
| 336 | — (format ≤ 19: `/osc/fm/decay`) | FM_DECAY_V19 | 0 |
| 337 | `/osc/1/fm/key` | FM1_KEY | 0.5 |
| 338 | `/fx/reverb/type` | REVERB_TYPE | 0 |
| 339 | `/osc/2/mode` | OSC2_MODE | 0 |
| 340 | `/osc/1/exc/damping` | EXC1_DAMPING | 0.5 |
| 341 | `/osc/2/sub/volume` | OSC2_SUB_VOLUME | 0 |
| 342 | `/osc/2/sub/divide` | OSC2_SUB_DIVIDE | 0 |
| 343 | `/osc/2/sub/wave` | OSC2_SUB_WAVE | 0 |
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
