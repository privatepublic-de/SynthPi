# Granular from OSC 1

Design, 2026-12-25; second version, without a Freeze control. Steps 1 to 3 are built: the engine (`LiveGrains.java`), slots, warm-up and page ("as built" at the end). OSC 2's Granular can take OSC 1's signal instead of a sample: it is recorded into a circular buffer and the grains read from there, live, frozen, fed back or backwards, in the spirit of Mutable Instruments Clouds. Prototype, clips and measurements: `samples-audition/granlive-proto/` (git-excluded).

## Why

- Every engine becomes grain material: a string, a bell, a drum loop or a West strike, with its own envelope, filterless and raw.
- **Freezing** (Movement at 0) turns struck sounds into held ones. A pluck that is at −101 dB after 3 s stays at −30 dB, at its pitch.
- **Feedback** gives shimmer (up an octave each pass), sinking drones and endless notes.
- **Reverse** gives swells and backwards echoes.

**What it is not:** Clouds has one buffer for everything that comes in. Here each voice has its own, so chords stay clean and each note freezes for itself, but notes don't smear into each other, and the grains end with the voice's Amp Env. One buffer for the whole sound would be an effect on the FX page: another project, which could reuse this grain reader.

## Controls

OSC 2 only. Three new parameters, all 0 by default, so old patches stay as they are and no format change is needed.

| | Path | Index | Law | Slot target |
|---|---|---|---|---|
| Source | `/osc/2/gran/source` | 482 | 0 the sample, 1 OSC 1 | – |
| Feedback | `/osc/2/gran/feedback` | 483 | 0 … 120 %, linear, ramped | Feedback 2 (677) |
| Reverse | `/osc/2/gran/reverse` | 484 | share of the grains that play backwards, 0 … 100 % | Reverse 2 (678) |

`PARAM_STORE_SIZE` becomes 485.

Width, Density, Spray, Window, Position, Movement and Tune already do the rest of what Clouds' panel offers. Freeze has no control of its own, since Movement at 0 is one, as with a sample.

What the present controls do with OSC 1 as source:

| Control | With OSC 1 as source |
|---|---|
| Position | `v² · 2.5 s`, shown in ms: how far behind the input, or where in the recording (below) |
| Movement | the playhead's speed through the recording, as with a sample; ×1 follows the input |
| Spray | following: up to that much further back; otherwise ± as with a sample |
| Width, Density, Window | as with a sample |
| Tune, slots on Pitch 2 | transpose the recording |
| Ringmod | as with a sample |
| Once | as with a sample, while Movement is below ×1 |
| Root, Key Follow, Even | rest, not shown |
| Sync 2 | rests: grains are in step with OSC 1's cycles already |

### Movement: following, stretching, freezing

Movement keeps the meaning it has with a sample, the speed through what is recorded:

| Movement | |
|---|---|
| ×1, the default, and above | follows the input |
| between 0 and ×1 | plays the note stretched |
| 0 | frozen: grains hold one place |
| left | runs back through the recording |

- **Following** starts at ×0.95, so small modulation doesn't break it. There is nothing past now to read, so the travel above ×1 does the same; it is hatched, like Width's past its stop.
- **Position while following** is how far behind the input the grains start (`now − Position`).
- **Position otherwise** is a place, counted from the note's start (`start + Position + playhead`), as with a sample. A place not recorded yet reads the newest there is. This is what the prototype's frozen clips did, so their settings carry over.
- **Slowing down in the middle of a note** (the wheel, pressure or an envelope on Movement): the playhead stays where it was and runs on from there at the new speed, and Position goes on measuring back from it. So nothing jumps when a playing note is frozen. Back at ×1 it follows the input again. The jump falls between grains, under their windows.
- **The recording** runs while a note follows, and in any case through the note's first 2.5 s; then it stands still, so nothing the grains read is overwritten. The input fades out and in over 5 ms there, against clicks.
- **At its ends** the playhead wraps, or stops with Once. Running back past the start, it goes on from the newest frame.

Freezing each note at a set time after its start takes a slot: Env 1 on Movement. That is the price of having no Freeze fader.

### Reverse

"Reverse motion into the incoming buffer" can mean two things, and both are here:

- **Reverse:** the grain itself plays backwards, from its start into the past. Attacks swell instead of striking.
- **Movement left:** the playhead walks back while each grain still plays forwards, as with a sample.

Both together are tape played backwards (clips 12e, 15). Reverse has its own fader because it also works while following the input: backwards echoes and shimmer (12c, 13, 14) need it. A share rather than a switch, because half and half is a sound of its own (clips 12d, 16). On FM the two directions partly cancel, a level swing of about 6 dB against 1 dB one way; accepted as character.

### Feedback

The grains' sum, normalised by overlap and window, goes through a DC blocker, a lowpass and a soft limit back into the recording, while that runs. Each pass is transposed again. The lowpass has no control: 10.6 kHz at the recording's pitch or below, `/ rate²` above it, never under 1.5 kHz. That is close to what the shimmer clips needed (about 2.5 kHz at +12 st). A soft limit in the loop only, not on the input.

## Engine

- **Recording:** one per voice, 2^17 frames (2.73 s) in three octave levels, enough for grains up to ×4 (+24 st), where the speed is capped. As floats 896 KB, about 7.2 MB for eight voices. The prototype also stored OSC 1's cycle for every frame, which made it 2 MB a voice; here one mark per 64 frames is enough (24 KB).
- **Allocated up front, never cleared.** A note-on only notes where it starts; no grain reads before that. The prototype cleared 2 MB per note, which the audio thread can't afford.
- **Life of the recording:** from note-on. A legato note goes on in the same one, glide included. A change of engine or source under a held note starts a new one.
- **Early in a note** grains start at its beginning until Position's distance has been recorded; otherwise short notes are silent. Backward grains start as late as they need to fit, and are shorter at first.
- **Never past the writer:** faster grains start far enough back for their length. Backward ones can't meet it, but fall back quickly, so with long grains far up Position's range is cut (500 ms at +24 st: to 0.2 s).
- **In step:** each grain is moved by up to one cycle of OSC 1, from its sync marks, so that grains add up. With it the pitch is within 1 cent from −12 to +24 st; without it up to 77 cents off. Backward grains are set half a cycle on, so a sine-like fundamental adds to the forward ones.
- **Pitch:** only OSC 2's Tune and slots on Pitch 2. Key, bend, glide, vibrato, unison detune and slots on Pitch are in the recording already. `R_PITCH2` can't be read, since Pitch lands there too, so Pitch 2 also fills a row of its own (`ROW_B`). A grain takes its speed when it starts and keeps it.
- **OSC 1's level:** its raw signal, whatever Level 1 says, times `1 / carrierTrim` as FM, West and Modal take it. With Level 1 at Off only the grains are heard.
- **Grain level:** about 5 dB below the sample mode's gain, which made live grains that much louder than OSC 1 at the same fader. To be set by measurement.
- **Source switch:** the old grains fade out over one buffer, then the new source starts.

### On the audio thread

- **Per chunk:** the feedback is the previous chunk's grain sum, 16 frames late. So the recording is written first and the grain loop stays apart from it, as in the sample mode. The prototype went sample by sample.
- **Without rare branches:** the writer always writes; standing still multiplies its step by 0. The note's start, the shorter first grains and the limits are `min` / `max`. The soft limit is a rational function, not `Math.tanh`.
- **Warm-up:** Source on for one pair in the settle tours, as West's OSC 1 switch; following, slowing down and catching up, Movement left, all three mixes of direction and Feedback in Granular's own section; the three new matrix rows in the slot tour.
- **Voice threads:** everything belongs to the voice; nothing is shared.

### Matrix

The oscillators' 32 rows are all taken. Feedback, Reverse and the Pitch 2 row need three more: `OSC_ROWS` 35, 99 rows in all. The two targets exist on OSC 2 only (as FM's OSC 1 In, `OSC2_ONLY`), and are idle while the source is a sample.

## UI

- **Picking it:** "OSC 1" is the first entry in OSC 2's sample list, with a line under it, and is what the chip on the display then says. Picking a sample goes back. Nothing else changes: Movement's default, ×1, already follows the input.
- **The extra beside it:** "Sample" (Root, Even, Key Follow, Once) becomes "Buffer": Feedback, Reverse, Once. Three columns in both cases, so nothing moves. A module shown by a parameter's value is new in `layout.js`; body `data-gran2`, like `data-osc2`.
- **Display:** the recording as a time line of 2.5 s: while following, now at the right edge; otherwise the note's start at the left. A line where grains start, Spray's reach as a band, an arrow for the direction. On the desktop the sounding grains as bars, as today. The Pi moves only the line, which stands still while following or frozen, unless a slot moves it. No waveform at first: a live one costs the Pi's kiosk too much.
- **OSC 1 Off:** nothing to record. The entry in the list is dimmed, and the Buffer faders are ghosts (`osc1-only`).
- **Marks:** ranges on the two new faders. Sync 2 is dimmed.

## Everything else

- `PresetHandler`, `P.isPatchModified`, sample use counts: with OSC 1 as source the patch stores no sample for OSC 2, so a file nobody hears isn't counted, missed or changed. One helper, "plays a sample", in place of `isGranular` there.
- `FancyParam`: Movement says "Live" from ×0.95 up, and Position's text is in ms; both depend on Source and are sent again when it changes.
- `ModView`, `slots.js`, `ModMatrix`: names, ranges, idle reasons.
- `Randomizer`: from a stream of its own, now and then where OSC 2 is Granular and OSC 1 sounds. `OscLoudness` takes OSC 1's estimate for it.
- `GrainCheck` takes over the prototype's checks (pitch, feedback, frozen level), `GrainBench` gets following, frozen and feedback cases, `ParamFuzz` the three parameters.
- `param-reference.md`, `CLAUDE.md`, `README.md`, a line for Clouds as the model in `credits.json`.

## Measured so far

Prototype, on the Mac, run again on 2026-12-25 after its last changes:

| Check | Result |
|---|---|
| Pitch, forwards or backwards, −12 … +24 st | within 1 cent, level swing under 2 dB |
| Feedback up to 130 % forwards, 120 % with Reverse | bounded, at most 2.3 in the buffer |
| Untransposed feedback at 110 % | holds a pluck from 3 s to 11 s within 2 dB |
| Transposed feedback at 130 % | a pluck still fades within seconds |
| Frozen pluck, 7 s | −31 dB, 0 cents; alone −120 dB |

Not measured: the load on the Pi. Not tried: slowing down from ×1 in the middle of a note, speeds between 0 and ×1, the lowpass law, feedback a chunk late.

## Steps

1. DONE 2026-12-25. **Engine without UI**, `GrainCheck` and `GrainBench`, then the Pi. Go on if FM with live grains and feedback, eight voices at buffer 64 on one thread, stays under 40 % of a core (Granular's defaults are at about 30 %, its worst case at 48 %). Above that, slim it down first.
2. DONE 2026-12-25. Matrix rows and targets, warm-up, a check for deoptimizations on the Pi.
3. DONE 2026-12-25. The page: list entry, Buffer module, display, texts, marks. Judged with the note strip open.
4. Documentation DONE 2026-12-29 (`param-reference.md` §10d, README, credits). Open: random patches.
5. DONE 2026-12-26. Factory patches: sixteen with OSC 1 in OSC 2's grains.

## Open decisions

1. **Mono, a new note after a gap:** a new recording (planned), or keep the old one. Keeping it is nearer to Clouds, but each note would then start with the one before it, late by Position.
2. **Reverse for samples too.** The reader would be the same, and OSC 1 could have it. But the Sample module has no room for a fader, so it is left out here.
3. **Feedback's top at 120 %.** Untransposed it then never dies while the key is held. Planned as is; 100 % would be the tame choice.

## Step 1 as built

`LiveGrains`, a class beside `GranularOscillator`; the sample mode's render is untouched. Source, Feedback and Reverse work over the socket and are stored with a patch.

**Load** (Pi 4B, `GrainBench`, eight voices, buffer 64, one thread, OSC 1 FM unless named):

| | Load | p99.9 of a 1333 µs buffer |
|---|---|---|
| Live | 33.6 % | 709 µs |
| Live, feedback | 33.6 % | 803 µs |
| Live, feedback, +24 st | 33.7 % | 724 µs |
| Frozen | 33.5 % | 907 µs |
| Reverse and feedback | 34.2 % | 794 µs |
| Worst: 8 long grains, +24 st, Spray, both directions | 43.2 % | 869 µs |
| OSC 1 VA, feedback | 29.9 % | 703 µs |
| For comparison: FM and Granular with a sample | 33.1 % | 878 µs |
| Granular with samples on both, 8 long grains | 50.0 % | 982 µs |

So OSC 1 as source costs about what a sample does, under the limit of 40 %.

**Checks** (`GrainCheck --live [1-4]`):

- Pitch within 1.3 cents from −24 to +24 st, forwards and backwards, level swing at most 1.6 dB (VA, FM, Additive, West, Table).
- The grains are as loud as OSC 1 at the same Level, to 0.1 dB, on a held note.
- A pluck that is at −262 dB after 7 s stays at −24.6 dB frozen, the same at 1, 3 and 7 s.
- The wheel freezes a playing note and lets it go again without a larger step in the signal than the note has by itself.
- Feedback up to 120 % stays bounded over 12 s at 0, +12 and −12 st with any Reverse. Untransposed, the level of a held saw wanders by up to about 5 dB as the loop's comb drifts against the oscillator.
- Extremes, out-of-range values and NaN stay finite; renders repeat exactly.
- All 209 factory patches measure the same as before (`PatchReport --perform`).

## Steps 2 and 3 as built

**Slots:** Feedback 2 (677) and Reverse 2 (678), and Pitch 2 transposes the recording through a row of its own (`O_GRAN_PITCH`). A slot on Pitch moves only what OSC 1 plays. `GrainCheck --live 1` checks all four.

**Without rare branches:** what happens once in a note (the recording stopping, the playhead's wrap, Once's stop, a shorter first grain, the fade of a source switch) is arithmetic now, not an `if`.

**Compiled code** (Pi 4B, the jar by hand on two voice threads, silent, with realtime priorities, eight voices at buffer 64): every case played for the first time after the warm-up, the source switched under a chord, a slowed note past its wrap, Once past its stop, the wheel freezing, slots on Pitch 2, Feedback and Reverse, short notes from five engines. No code of the grains or of the voice's rendering was thrown away; no resync and no missed deadline from the first note on; load 22 % on average, 50 % at the peak.

**The page differs from the plan in five places:**

- "OSC 1" stands in the sample list's head line, so the list still fits the Pi without scrolling.
- The Feedback fader is called "Fdbk": the Pi's font has no room for the whole name beside Reverse and Once. Its slot target has the full name.
- The chip with the source's name moves to the left while the grains follow, since now is at the right.
- A note slowed while it is held shows its live line behind the place where it was slowed; the static line shows where the next note will start.
- In Live the line stands at Position from the note's first moment, though the recording doesn't reach that far back yet. At first it slid there from the right, and looked like playing backwards.

**Patches** store no sample for OSC 2 while its source is OSC 1 (`P.playsSample`). A factory bank of 209 patches measures the same as before.

Not judged by ear. Not looked at on the Pi's own panel, and the cost of the moving line there isn't measured.

## The feedback's climb, reworked (2026-12-26)

Played by the author, transposed feedback didn't build up like a shimmer. Measured with a held sine at 100 %, clean tone of pass 2 and 3 against pass 1: +12 st −3 and −7 dB, +7 st −8 and −13 (200 ms grains: −11 and −20), −12 st −25 and −22. Two causes, each confirmed by changing it alone:

- **Grains out of step.** They were lined up with OSC 1's cycle. What has been through the feedback has that cycle only at whole octaves up; at other intervals its phase jumped from grain to grain, so it smeared, and long grains cancelled.
- **The limiter bent too early,** which took 2 to 3 dB from every pass.

Now, with Feedback up, a grain may start up to 8 whole cycles of OSC 1 earlier or later, which leaves the first pass in step, and takes the start whose recording goes on best from the grains' last 20 ms (`LiveGrains.fit`: normalised correlation, 17 candidates × 32 points per grain). The limiter's knee is twice as high. The grain's place moves by up to 8 cycles for it (73 ms at A2).

| Pass 2 and 3 against pass 1 | 50 ms grains | 200 ms grains |
|---|---|---|
| +12 st | −1.4, −3.5 dB | −1.3, −3.0 |
| +7 st | −1.9, −3.9 | −1.6, −3.5 |
| −12 st | −1.5, −4.0 | −1.4, −3.9 |

`GrainCheck --live 3` checks it ("Feedback climbs"). Feedback at 0 is bit-identical (36 renders). It stays bounded over 12 s at 120 %, but untransposed feedback gets louder than before. The loop still belongs to the voice and ends with its note.

Cost on the Pi 4B (`GrainBench`, one thread, eight voices, buffer 64), load and 99.9th percentile:

| Case | Before | Now |
|---|---|---|
| Feedback | 34.2 %, 685 µs | 36.6 %, 771 µs |
| Feedback, +24 st | 34.5 %, 672 µs | 35.6 %, 871 µs |
| Reverse and feedback | 35.2 %, 716 µs | 35.6 %, 954 µs |
| Worst | 45.5 %, 908 µs | 45.6 %, 878 µs |

Live on two threads, with realtime priorities: 23 % on average, 45 % at the peak, no resync and no grain code thrown away while playing. The first version had both, one resync as the source was switched: an `if (feedback > 0)` whose other side the warm-up hardly played. Without Feedback the search now runs with its one candidate instead, and the settle tours play Feedback off and on in turn.
