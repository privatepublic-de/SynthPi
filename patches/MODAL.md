# Modal: the eighth engine

**Now (since 4eda6bf, 2026-12-21):** Modal plays on both oscillators again, since the voices render on two threads. "OSC 2 only" below was the state for a few hours before that. Notes are newest first; the code is described in [CLAUDE.md](../CLAUDE.md).

**Init Modal (2026-12-21, later):** the same body on both oscillators, the mix on OSC 1, as the other Inits (level unchanged; until then OSC 1 was Off), both filters off, Volume .91 (−26.7 dB, peak .76).

**Damping turned round (2026-12-21):** up is more damping, a shorter ring (Elements' knob rings longer the further it's turned; the user found that backwards). The engine reads 1 − fader; the default .3 is the old .7. The measurements further down were made before, in Elements' direction (Damping 1 = longest ring).

**OSC 2 only (decided 2026-12-21).** Played live on the Pi 4B, a bowed Modal OSC 1 driving a second Modal body on OSC 2, random notes held over four octaves with a 7.3 s release and the Plate reverb, averaged 55–63 % of the audio core with peaks to 131 %; the overload guard faded voices every few seconds. A never-silent body can't skip modes, and 16 of them are more than the core carries. Modal is now OSC 2's alone (`P.osc1Plays`): one body per voice at most; OSC 1 can still drive it (Exciter: OSC 1). Found on the way, fixed: five pieces of audio code thrown away by the JIT mid-play (branches the warm-up never took: a mode test true on an oscillator's first note only, a bowed note's first silent block, and the overload guard's own fade, which made every overload worse); all branch-free now. The mode filters became the SVF's equivalent two-pole band-pass in double (same transfer function, 3 multiplies and 3 adds instead of 4 and 6).

**Status 2026-12-20: built** (`ModalOscillator`, params 451–466, patch format 24, Init Modal F1·119, UI module and Body extra, display, warm-up, Randomizer, ParamFuzz base "MODAL deep", GrainBench cases, `tools.ModalCheck`). Since then released, with factory patches, and on both oscillators again since voices render on two threads (4eda6bf, `P.VOICE_THREADS`): the "OSC 2 only" above is history. The 122 older bank patches render bit-identical to the engine before it (PatchReport, every patch).

Measured in the engine (GrainBench, Pi 4B, 8 voices low on both oscillators, buffer 64, deadline 1333 µs; Init VA 21 %, FM 28 %):

| case | load | p99.9 |
|---|---|---|
| Mallet, chord held (its tail) | 43 % | 722 µs |
| Mallet / Pluck / Blow, the chord struck again every 250 ms, vibrato | 49–52 % | 825–1050 µs |
| Blow held | 51 % | 873 µs |
| Bow held | 64 % | 1157 µs |
| OSC 1 driving Modal OSC 2 | 34 % | 612 µs |

Two savings: the coefficients are worked out only when what they depend on moved, and while the exciter is silent the modes above the last one still sounding are left out. Tried and dropped: the modes one by one over the block (~10 % slower on the Pi); bow lines sized to their periods (kept, but Bow stayed at 62–64 %: its cost is the 8 waveguides' arithmetic, not memory). **Bow on both oscillators with 8 low voices is the heaviest case the synth has**, 13 % of the deadline left at the 99.9th percentile; the overload guard sheds voices beyond that.

OSC 1 drive: the Q cap (Choke) holds only while the key is down; after note-off the modes ring out by Damping (ModalCheck: 40 dB fall at C3 from 0.2 s at Damping .2 to over 4 s from .8), their output weight kept, so the level doesn't jump. While held, Damping above the cap changes nothing (the cap's purpose).

**Free (2026-12-24, format 29).** Choke at 0 takes the cap away. A Granular beat into a barely damped body rang only after note-off, where Elements' external input rings all the time: its Strike In goes into the resonator past the envelope, with the full Q and no level scaling, and a soft limit at the output. Measured with that beat, C2–C4, no cap: without scaling +9…14 dB, always in the limiter; by 1/Q −31…−38 dB, gone; by 1/√(8.7·Q) 3–6 dB under the 200 ¢ Choke at every Damping. The last one is Free. An in-tune saw still grows, about +12 dB at low Damping, into the limiter, which is what a body with hardly any loss does. Patches stored at 0 moved to .001 (10 ¢).

## Decisions (2026-12-20)

- The name is **Modal**. It is the 8th engine, at the end of `P.OscillatorMode`. Patch format 24 moves the stored engine values from n/6 to n/7 (as `PresetHandler.modeFrom21` did for West).
- **One exciter at a time**, picked on a stepped fader, not Elements' three mixed levels.
- **OSC 2 on Modal can take OSC 1's signal as its exciter**, in the first version (West's `modsrc` path).
- The **Exciter engine is kept** unchanged. Modal covers everything but the plain string.
- **32 modes** (heard against 16, 24, 48 and 64 on low string and plate notes).
- **Bow is in the first version** (heard on bar and string).
- **Pluck and Rain are kept** beside Mallet.
- **No real object mode tables** for now (church bell, marimba bar, wine glass): Geometry's curve only.
- **Each exciter gets its own control** in the extra, beside Contour (see Controls).
- **OSC 1 drive: the modes' Q is capped** for the OSC 1 step, so each mode stays at least ~10 cents wide; the struck, blown and bowed exciters keep the full range. Each mode is still scaled by 1/Q.

## What Elements does (from its code, MIT)

- **Resonator** (`elements/dsp/resonator.cc`): 64 stmlib `Svf` band-passes (52 in use), one per mode, summed. Mode *i* sits at `f·(i+1)·stretch`, where `stretch` grows by a stiffness step per mode (`lut_stiffness`, from Geometry). Modes at or above 0.49·fs are dropped, so there is no aliasing, and high notes use fewer modes. The coefficients are recomputed every block of 16: modes 0–24 every block, the rest every second block.
  - **Q** is `1 + f·q`, with `q = 500·10^(3.2·Damping)`: every mode has the same bandwidth and so the same decay time. Brightness then makes each higher mode lose Q faster (`q_loss`).
  - **Position**: mode *i* is weighted by `½ + ½·cos(2π·pos·i)`, a pickup comb applied to the modes' levels.
  - **Bow**: a second set of 8 banded waveguides (a band-pass plus a delay line of one period each), with a friction curve (`BowTable`) closing the loop.
- **Geometry**: the partial ratios it gives (computed from the table):

  | Geometry | partials 1–6 | reads as |
  |---|---|---|
  | 0 | 1, 1.88, 2.64, 3.30, 3.88, 4.37 | squeezed: plate, gong |
  | 0.25–0.3 | 1, 2, 3, 4, 5, 6 | **harmonic: string, tube** |
  | 0.5 | 1, 2.07, 3.22, 4.43, 5.71, 7.05 | stiff string, piano-like |
  | 0.75 | 1, 2.62, 4.84, 7.63, 11.0, 14.9 | free bar (ideal: 2.76, 5.40) |
  | 0.95 | 1, 4.29, 9.81, 17.5, 27.3, 39.0 | glass, bell-like |

  The harmonic point is at 0.25–0.3, not the middle. Real church bells (hum, minor third, partials at 0.5 : 1 : 1.2 : 1.5 : 2) are not on this curve. Elements' "bells" are stretched partials.
- **Tubes**: Position 0.5 nulls every even partial, leaving 1, 3, 5, …: the closed pipe, with no switch needed. Elements' `Tube` is a short reed-like waveguide in the **Blow** exciter that colours the breath before the resonator, not a body.
- **Exciters**:
  - Strike: sample player, Mallet, Plectrum, Particles. The last three are synthesized.
  - Blow: a granular player over a recorded noise sample, plus the tube and a diffuser.
  - Bow: Flow noise into the banded waveguides.
  - Every exciter is lowpassed by its Timbre (32 Hz … 16 kHz).
- **Safety**: `part.cc` resets the whole resonator when its level passes 200.
- Everything is tuned for 32 kHz. The prototype scales q, delays and sample counts to 48 kHz.

## The engine

Per oscillator: **exciter → modal bank → mono out**. Elements' stereo side sum and its 0.5 Hz LFO are dropped: the voice is stereo after the filters, and Spread and the FX take care of width.

### Controls

Six faders in the engine's three columns, as West has:

| Control | Range | Matrix target |
|---|---|---|
| Geometry | plate … string (0.27) … bar … glass | yes |
| Brightness | high modes damped … open | yes |
| Damping | thud … rings for tens of seconds | yes |
| Position | where it is struck or picked up; 0.5 = odd partials only (tube) | yes |
| Exciter (stepped) | Mallet, Pluck, Rain, Blow, Bow, and on OSC 2 also OSC 1 | no |
| Timbre | the exciter's brightness (its lowpass); Blow: the tube's | yes |

- **Exciters:**
  - Mallet, Pluck (Elements' Plectrum) and Rain (Particles) are struck at note-on. Pluck on a modal body is not the Exciter engine's string: its partials follow Geometry.
  - Blow (noise, tube) and Bow (Flow noise, banded waveguides) sound while the key is held, with a short ramp at both ends. After note-off the body rings out by Damping, and the Amp Env limits it as for any engine.
- **The extra** (lower half of the selected block), two faders as Additive's Contour and Shimmer:
  - **Contour** on Brightness, as for Additive and FM (left: the high modes die away over the note; centre: static; right: they bloom in).
  - **The exciter's own control** (Elements' "meta"), its name following the Exciter step (a small addition to `layout.js`: a label that depends on another control's value; layout labels are fixed today):

    | Exciter | Name | What it does |
    |---|---|---|
    | Mallet | Mute | how much the body is damped when the key is released (palm mute) |
    | Pluck | Pick | how long the pick drags before it lets go |
    | Rain | Density | how fast the particles thin out over the note |
    | Blow | Tube | how much of the breath goes through the tube (Elements' blow level beyond 1) |
    | Bow | Pressure | the bow's noise density (Elements' Flow) |
    | OSC 1 | Choke | the modes' least width above the ~10 cent cap; at 0 Free, no cap (format 29) |

    Not a matrix target in the first version: Mute is read at release, Pick and Rain at the strike.
  - On OSC 2, the OSC 1 step needs no switch of its own, since it is an Exciter step.
- **Display**: the modes as lines over a log frequency axis, height = level after Position and Brightness, drawn in the browser from the parameters (`modal-wave.js`, kept in step with the engine like `fm-wave.js`).

### Parameters

8 per oscillator (Geometry, Brightness, Damping, Position, Exciter, Timbre, Contour, the exciter's own control) = 16, params **451–466**, so `PARAM_STORE_SIZE` becomes 467. Slot codes: `128 + 32·7 + k` = 352–383 for OSC 1 and 736–767 for OSC 2. Both are free, so the matrix needs no format change. Format 24 only moves the engine values.

### Levels (measured, Mallet, Timbre 0.5, velocity 0.75)

- **Strikes** vary by up to 21 dB in peak (measured before the exciter was halved as in Elements, which lowers every figure by 6 dB and leaves the spread as it is):
  - Over the keys, at Geometry 0.1: +16 dB at C2, +11 at C4, 0 at C6.
  - Over Geometry, at C2: +16 dB at 0.1, +3 dB at 0.95.

  Two causes:
  - Many low modes sum at the strike.
  - A fixed Timbre cutoff lets more of a low note's modes through than a high note's.

  Plan: Timbre's cutoff follows the key by half (so the tone stays similar across the keyboard), and a gain law over pitch and Geometry is fitted from renders the way `PatchReport` measures patches. Target: an Init Modal at −22 dB like the other Inits.
- **OSC 1 as exciter**: with plain band-passes, an in-tune saw grew by **+40 to +60 dB** from Damping 0 to 1 (4 s holds, so the top rows are still understated: at Damping 1 a mode needs ~8 s to build up). Each mode's gain at resonance is its Q.
  - **Fix, measured over 40 s holds:** each mode's output is scaled by 1/Q (stmlib's `BAND_PASS_NORMALIZED`, which Elements already uses for the bowed modes). An in-tune saw then settles at −24 to −28 dB at every Damping, for every Geometry. The one exception is Damping 0 at C2, +0.7 dB, where the wide modes overlap.
  - **What Damping still does under a steady drive:** it sets how selective the body is.
    - Harmonics that land on modes pass at full level. The rest fall further the higher Damping is: at Geometry 0.5, harmonic 2 drops from −51 dB at Damping 0.2 to −82 dB at 0.8. On a stretched body, a held saw ends up mostly its fundamental.
    - Damping also sets how long the body rings on after the drive stops.
  - **The catch, measured:** OSC 1 just 5 cents off the body falls from −9 dB at Damping 0 to **−54 dB at Damping 1** (−59 dB for the bell). A mode at Damping 1 is about 0.04 Hz wide. Drift, vibrato, Fine or Pitch 1 modulation would make high Damping go nearly silent, or pump.
  - **Decided:** cap the modes' Q for the OSC 1 step so each stays at least ~10 cents wide (its ring then lasts a few seconds at most). The exact width is set by ear with vibrato and Fine while building. The struck, blown and bowed exciters keep the full range.
- **Blow and Bow** bound themselves: Blow −11 to +5 dB, Bow −2 to +8 dB at every Damping (40 s holds, the exciter halved before the body as in `voice.cc`).
- **Mode count changes the level**: more modes sum at the strike. On the low-string render the peak goes from −1.5 dB at 16 modes to +13 dB at 64. The gain law needs the count in it, so the count is fixed before the law is fitted.
- A **govern** like the Exciter's (`CEILING_OVER_PLUCK`) catches the rest, in place of Elements' reset at 200, since ParamFuzz fails any engine that grows.

### Cost (Mac M-series, 16 oscillators at C2, every mode live; ns per oscillator-sample)

| modes | 16 | 24 | 32 | 48 | 64 |
|---|---|---|---|---|---|
| Mallet, Position per sample (Elements) | 55 | 69 | 84 | 119 | 155 |
| Mallet, Position per block | **39** | **49** | **58** | **78** | **98** |
| Blow, per block | 45 | 55 | 64 | 84 | 104 |
| Bow, per block | 74 | 86 | 96 | 115 | 136 |

- Working out the Position weights once per block instead of per sample saves 30–40 %. Position is then interpolated per chunk. Elements interpolates it per sample against zipper noise, so this needs to be checked by ear with Position modulated.
- **Bow adds ~35 ns** (the 8 waveguides).
- A decayed tail costs the same as a live note on this Mac. The modes' states really were subnormal (1.6e-43 after 20 s), and Apple's arm64 cores take no penalty for that. The Pi's Cortex-A72 and the Intel DMG are not known, so the engine flushes them anyway, with Chorus's `FLUSH` idiom (`(x + 1e-10f) − 1e-10f`) on each mode's state, or stops a body whose level has stayed below −120 dB for a chunk.
- **Pi 4B, measured 2026-12-20** (the prototype, 16 oscillators at C2 with every mode live, Position per block; the synth idle on another core). The Pi runs ~6.4× slower than this Mac:

  | modes | 16 | 24 | 32 | 48 | 64 |
  |---|---|---|---|---|---|
  | Mallet | 229 ns, 17.6 % | 304 ns, 23.4 % | **374 ns, 28.7 %** | 518 ns, 39.8 % | 661 ns, 50.7 % |
  | Blow | 259 ns, 19.9 % | 335 ns, 25.7 % | **406 ns, 31.2 %** | 551 ns, 42.3 % | 696 ns, 53.4 % |
  | Bow | 479 ns, 36.8 % | 552 ns, 42.4 % | **635 ns, 48.7 %** | 786 ns, 60.3 % | 941 ns, 72.3 % |

  - Working out Position per block saves ~17 % on the Pi (Elements' per-sample Position: 448 ns for Mallet at 32 modes).
  - Bow's 8 waveguides cost +260 ns at 32 modes on the Pi, against +35 ns on the Mac. Moving the bow's cosine out of the sample loop and masking its delay index saved only 5 % (669 → 635 ns). The rest is likely cache misses: 8 lines × 2048 floats per oscillator, 1 MB for 16 oscillators, the size of the Pi's whole L2 cache. In the engine, size each line to the note's period (C2 needs ~730 samples, higher notes far fewer) and keep the 8 lines in one array.
  - A decayed tail costs the same on the Pi too (425 against 423 ns), with the states at 1.6e-43: the A72 takes no penalty for subnormals. The engine flushes them anyway, for the Intel DMG.
  - These are the oscillators alone. For the whole synth (GrainBench on the Pi 4B, 8 voices, buffer 64): Init VA 19–22 %, FM's defaults ~30 %, 8 long grains on all 16 oscillators ~48 %. West cost ~8 % of a core in its prototype and came out at +8 points over Init VA in GrainBench. By the same step:

    | 32 modes | whole synth, estimated |
    |---|---|
    | Mallet on both oscillators | ~50 % |
    | Bow on both oscillators | ~70 % |
    | Modal on one oscillator, the other a cheap engine | Mallet +~14 points, Bow +~24 points |

    The bench is the worst case: a low note, every mode live, all 16 oscillators. A C5 on the harmonic body still has all 32 modes, but a bell's stretched partials run out above the limit sooner. A 70 % whole-synth load leaves too little for the audio thread at buffer 64, so Bow has to come down in the build (shorter interleaved lines first), and GrainBench must confirm both before the engine is done.
- Decided: **32 modes** (Elements uses 52 at 32 kHz), Position per block, Bow in v1.

### Engine integration (as for West)

- `ModalOscillator` in every voice for both oscillators, with an explicit `case` in each of the voice's switches.
- **Note-on**:
  - Strike exciters strike the body as it is, without clearing it: a bar struck again while ringing keeps its ring.
  - A stolen voice's body is cleared (`shed`).
  - A voice that has come to rest clears its body when the next note starts (64 × 2 floats, cheap).
- **`takeOver`**: no new strike. Blow, Bow and OSC 1 drive simply continue on the new engine, so an engine switch under a struck note is silent until the next note.
- **OSC 1 role**: it writes its raw signal and its cycle starts (a phase counter at the fundamental) for ring and sync, as every OSC 1 engine does.
- **Note-on-only reads**: for the struck exciters, Timbre only matters at the strike. `ModView` and the MTX page's `idleWhy` treat it as Excite is treated: read at note-on, from the global sources.
- **ModView laws** for the five targets. Then the warm-up (every exciter on both oscillators, OSC 1 drive, the slot tour's new targets), the `Randomizer` (Modal about one roll in fourteen), a ParamFuzz base "MODAL deep", GrainBench cases, an Init Modal at F1·119, the Init picker, an `--eng-modal` colour, `OSC_ENGINES` and `PatchTags`.

## Open for the user

Nothing for now: every question is decided.

## Renders (`samples-audition/modal-proto/`, each normalized to −3 dBFS)

- `01-mallet-1..5`: the same tune and chord on plate, string, bar, bell, glass.
- `02-bells-chords`
- `03-tube-closed-pos.5` against `03-tube-open-pos.999`: Blow, with odd partials only against all partials.
- `04-blow-bottle`
- `05-bow-bar`, `05-bow-string`
- `06-plectrum-string`
- `07-particles-glass`
- `08-osc1-saw-into-bell`, `08-osc1-saw-into-plate`
- `09-modes-16/24/32/48/64-string-low` and `…-plate-low`
