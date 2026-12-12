# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

SynthPi is a polyphonic software synthesizer written in Java. It runs as a standalone JVM process that opens an audio device, listens for MIDI, and serves a browser-based control surface over an embedded Jetty + WebSocket server. The engine supports five oscillator modes, named **VA, Table, Additive, Exciter and FM** wherever a user sees them (the OSC page, patch tags, the patch tools and their reports): BLEP virtual analog, wavetable (single-cycle wave sets, mostly AKWF, in `src/main/resources/audio/wt/`, band-limited at startup by `WaveTables`), additive, Karplus-Strong ("exciter"), and 2-operator FM (two modulator → carrier pairs with the OPL3's eight waves). The list has one source: the `P.OscillatorMode` enum and its labels (`P.modeValue`, `PatchTags`, `tools/patches.py` read it) and `OSC_ENGINES` in `layout.js` (`modeKeyOf` turns `/osc/mode` into its key) — add an engine there, at the end, since `/osc/mode` stores `ordinal / (count − 1)` and a new engine needs a patch-format migration.

## Build and run

This is a Maven project targeting Java 21.

```sh
# Fat jar (all platforms)
mvn package
java -jar target/SynthPi-1.0.0-SNAPSHOT-boxed.jar [options]

# macOS DMG — Apple Silicon → dist/arm64/SynthPi.dmg
mvn verify -P macos-arm64

# macOS DMG — Intel Mac → dist/x64/SynthPi.dmg
mvn verify -P macos-x64
```

The `-P macos-*` profiles (defined in `pom.xml`) download the matching Temurin 21 JDK into `target/` on first run, then call `jpackage` to produce a self-contained `.app` bundle wrapped in a DMG. The JDK tarballs are cached so subsequent runs are fast.

There are **no tests** — `mvn test` is a no-op. For robustness there is a parameter fuzzer that plays settings through the real engine offline and fails on exceptions, NaN/∞ output, levels exploding or growing over a 30 s hold, and an engine that no longer plays clean after the defaults are reloaded (single parameters at 0/½/1 per engine, random patches shrunk to their culprits, live parameter jumps, out-of-range and NaN values, long holds): `java -cp target/SynthPi-1.0.0-SNAPSHOT-boxed.jar de.privatepublic.pi.synth.tools.ParamFuzz` (~10 min on a Mac; `--phase`, `--match`, `--set /path=v,...` and `--hold s` to look at one case). Run it after DSP changes. `de.privatepublic.pi.synth.tools.RandomReport [N] [SEED] [--list]` rolls N seeded random patches (`Randomizer`), plays a held note of each and counts silent / blip / decaying / sustained ones by archetype and engine, plus level spread and how often sync, ring, drive and the like come up: run it after changing the random generator.

All dependencies resolve from Maven Central — no manual installation step.

Useful CLI options (parsed in [SynthPi.java](src/main/java/de/privatepublic/pi/synth/SynthPi.java) — commons-cli):

- `-headless` — no Swing window
- `-usejackaudioserver` — use JACK instead of JavaSound
- `-audiobuffersize <N>` (default 64–128, see `P.SAMPLE_BUFFER_SIZE`)
- `-httpport <port>` (default 31415)
- `-midich <1-16>`, `-pitchbendmode 0|1` (use 0 on macOS), `-midifile <path>`
- `-disablewebcache`, `-disablebrowserstart`, `-openbrowsercmd <cmd>`
- `-additivepartials <N>` — sine partials per additive oscillator (default 24, fits the Pi 3B; patches sound different with another count). `-lowbudgetadditive` is deprecated and ignored
- `-help`

User data lives in `~/synthpi/`: `user-patches.json`, `settings.json`, `recent.json` (auto-saved on shutdown). Factory patches ship as `src/main/resources/factory-patches.json`.

## Architecture

### The audio thread is the hot path

`SynthPiAudioClient` registers as a JAudioLibs `AudioClient`; its `process(...)` callback runs in a `MAX_PRIORITY` thread driven by either JavaSound or JACK (selected via `ServiceLoader<AudioServerProvider>` matching `P.AUDIO_SYSTEM_NAME`). For every audio buffer it calls `P.interpolate()` then `synthengine.process(outputs, nframes)` on the single `ISynth` (an `AnalogSynth`).

**Anything reachable from this callback must be allocation-free and lock-free in the steady state.** That's why most parameter access goes through preallocated arrays in `P` rather than getters, why per-voice oscillator instances are created up front for every mode, and why the `RouteFilters` strategies in `AnalogSynthVoice` are anonymous-inner-class instances captured into fields rather than constructed per buffer.

### `P.java` is the global parameter store

[P.java](src/main/java/de/privatepublic/pi/synth/P.java) is the single source of truth for synth state. Parameters are addressed by integer index constants (e.g. `P.FILTER1_FREQ`, `P.OSC1_WAVE`); `PARAM_STORE_SIZE` (339) sizes every parameter array. For each parameter index, `P` precomputes several derived representations so the audio thread doesn't have to:

- `VAL[i]` — raw 0–1
- `VALC[i]` — centered −1..1 (`(VAL-0.5)*2`)
- `VALX[i]` — `VAL^4` (cheap exponential approximation)
- `VALXC[i]` — centered quartic (signed)
- `VALMIXLOW[i]` / `VALMIXHIGH[i]` — equal-power crossfade pair derived from `VALXC`
- `IS[i]` — boolean (`VAL > 0`)
- `VAL_RAW_MIDI[i]` — 0–127

`P.set(index, val)` is the public mutator. Indices listed in `SET_INTERPOLATED` (volume, filter freq/res, mix, etc.) ramp toward `TARGET_VAL` over `TARGET_STEPS` buffers via `P.interpolate()` — this avoids zipper noise on continuous controls. All other indices update immediately. `setDirectly` also dispatches a small set of side effects (filter type/routing enum updates, oscillator-mode switch, reverb re-tuning, combined mod-wheel/LFO amount).

`OSC_PATH[i]` maps each parameter index to an OSC-style path string (e.g. `/filter/1/freq`). This is the bridge to the web UI — see below.

### Synth engine layout

`AnalogSynth` (the only `ISynth` impl) owns:
- a fixed pool of 8 `AnalogSynthVoice` instances (`P.POLYPHONY_MAX`)
- a single chain of FX `IProcessor`s applied to the summed voice output: `DistortionExp → Chorus → Delay → Reverb` (and `Limiter` if `P.LIMITER_ENABLED`); the Chorus is a slow sweep or, with Ensemble (`/fx/chorus/ensemble`, the Chorus module's Type on the FX page), a three-tap string-machine ensemble, both with Rate and Depth (centre = ×1); the reverb is a Room (`Freeverb`) or, with its Type (`/fx/reverb/type`, param 338), a Plate (`PlateReverb`, Mutable Instruments Elements' plate, ported; half the Pi cost, no comb ring; `tools.ReverbAB` A/Bs and benches them), both with Amount, Size, Damp, Width and Pre-delay (patch format 8 split them off the old one knob)
- voice allocation in `onMidiNoteMessage`: prefers a voice already playing the same note, else picks the lowest `captureWeight` (RESTing voices win, then released voices by env value, then by hold time)
- mono/legato handling via the static `Key` list

Modulation sources are the matrix rows: LFO 1 and 2 (`mod/LFO`, a per-voice pair plus a global pair), Env 1 and 2, wheel, pressure, velocity, key, and the Turing machine (`mod/TuringMachine`, one per synth: a looping line of up to 16 step values that a clock (Rate, Sync or each note-on with Key) walks through, changing a step with Chance by Jitter; the step values are parameters 265–280, written by the engine and kept with the patch, but no edit). Each source's depth for a target is a parameter of its own (`MOD_<SOURCE>_<TARGET>_AMOUNT`, centred 0.5), read where the target is computed: the oscillators, `MultiModeFilter` (cutoff, and resonance: Res 1 / 2), the delays, `LFO` (rates), the voice's amp envelope (Attack, and Time = Decay and Release, sampled at note-on and note-off, ±6 octaves; `AnalogSynthVoice.scaleAmpEnv`). The four newest targets (288–323) keep their nine depths in source order and sum them with `P.matrixSum`.

Each `AnalogSynthVoice` carries **every oscillator implementation** (`BlepOscillator`, `WaveTableOscillator`, `AdditiveOscillator`, `ExciterOscillator`, `FmOscillator`) for primary and secondary slots. The active pair is selected per-buffer from `P.VAL_OSCILLATOR_MODE` (an explicit `case` per engine in each of the voice's mode switches). FM (`FmOscillator`, `FmWaves`; params 324–337) bounds its index per buffer so sidebands stay under 0.45·fs and uses its own polynomial sine (`FastCalc.sin2pi`); its scope is drawn in the browser from the parameters (`fm-wave.js`, keep it in step with `FmWaves`). `patches/param-reference.md` §10a has the laws. Two `MultiModeFilter`s are routed via one of nine prebuilt `RouteFilters` strategies (3 routings × 4 on/off combinations) chosen each buffer based on `P.VAL_FILTER_ROUTING` and `FILTERn_ON`.

### Communication layers

Three input sources feed the same parameter store:

1. **MIDI** ([MidiHandler](src/main/java/de/privatepublic/pi/synth/comm/MidiHandler.java)) — auto-discovers transmitters, routes notes/CC/pitchbend to receivers via `IMidiNoteReceiver` / `IPitchBendReceiver`. Supports MIDI learn mode for binding CCs to parameter indices; mappings persist in `settings.json`.
2. **WebSocket OSC-style messages** ([SynthSocket](src/main/java/de/privatepublic/pi/synth/comm/web/SynthSocket.java) + [ControlMessageDispatcher](src/main/java/de/privatepublic/pi/synth/comm/ControlMessageDispatcher.java)) — text frames of the form `/path/to/param=floatvalue` on `ws://host:31415/oscsocket`. The dispatcher parses commands (`/command/...` for randomize/load/save/sequence/learn) vs. parameter updates (matched against `P.OSC_PATH[]`).
   MIDI clock (0xF8 / Start / Continue / Stop / Song Position) is taken in `MidiHandler.PortReceiver` (it knows the port; system messages skip the channel filter) and goes to [ClockInput](src/main/java/de/privatepublic/pi/synth/sync/ClockInput.java): it follows one port, fits the tempo with `ClockEstimator` (median slopes over two beats, tolerant of late, bunched and lost ticks; a dead-banded stable tempo for loops and delay) and publishes an anchor that [TempoClock](src/main/java/de/privatepublic/pi/synth/sync/TempoClock.java) follows on the audio thread (beat position, pulled gently towards the clock, jumps on Start). The Sync switches (params 234-241, off by default) make LFO Rate, the envelopes' loop length (Decay, with Loop on) and the delay times step through `NoteValues`. No clock: the internal tempo (`P.TEMPO_BPM`, settings.json `tempo`, set in the top bar's tempo button / `tempo.js` via `/command/tempo`); a clock always wins (unless Settings' Follow MIDI Clock, `midiclock`, is off: then clock and transport are ignored), and when it is gone its last tempo is held until the user sets the internal tempo again (`/clock/state` 0 internal, 1 following, 2 held). Offline renders run at 120. `tools.ClockSim` feeds the estimator made-up wobbly clocks.
3. **MIDI file playback** ([MidiPlayback](src/main/java/de/privatepublic/pi/synth/comm/MidiPlayback.java)) — for testing without a controller; bundled sequences in `src/main/resources/midiseq/`.

All three converge on `P.set()` (or the voice-level note callbacks). Parameter changes propagate back to all connected websocket clients via `ControlMessageDispatcher.update()` so multiple browser tabs stay in sync.

### Web UI

Served from `src/main/resources/webresources/` via [JettyWebServerInterface](src/main/java/de/privatepublic/pi/synth/comm/web/JettyWebServerInterface.java). Resources are eagerly cached at startup into a `Hashtable` (see `CachedResource.CACHE_FILENAMES` — **add new static assets to that list or they won't be served**, except in `-disablewebcache` mode). Vanilla JS modules, no build step.

Two UIs, **one module layout**: [layout.js](src/main/resources/webresources/layout.js) describes every page, module and control (parameter path, kind, label per oscillator mode, which modes show it, when it's greyed out, filter instances, envelopes, the XY pad, matrix groups). **Rename, move, add or hide controls there, never in the HTML** — [layout-render.js](src/main/resources/webresources/layout-render.js) builds both pages from it:

- Pages (and their tabs) can be bound to oscillator modes (`modes`) and have two rows (`rows: 2`, modules give their `row`): additive mode swaps the OSC tab for its own two-row page with every spectrum control, and in additive mode the matrix "Shape" columns are named after the targets picked there.
- `fader.html` — the Raspberry Pi's 800×480 touch UI: one page per section (tabs), large vertical touch faders, filter 1/2 switched, envelope graphs with their ADSR faders below, an XY pad view for the filter, and an optional note strip under the page (`notestrip.js`, top-bar keyboard button: two rows of pads, octave, Hold, Bend). `?kiosk` (see `kiosk.js`) adds the on-screen keyboard for patch names and `/command/activity` touch pings for the backlight dimmer (`DisplayDimmer`, CLI `-dimdisplay <s>`).
- `index.html` (`body.desk`) — the desktop: the same pages, drawn the same way, in as many panes as the window fits (`deskGrid` in `fader.js`: one column below 1180 px, two up to 2100 px, three beyond; a second row from 940 px height), each with its own tabs (a page shows in one pane at a time; picking a page another pane shows swaps them). Faders also take the mouse wheel and the keyboard (sliders; switches and option lists take Tab / Enter / Space). A fader with `steps` in `layout.js` (FM Ratio, Mod Wave, Car Wave) is stepped: tick marks, equal finger travel per step, the wheel and arrows move one step, a double-tap returns to its `rest` step. While a fader is dragged by touch (any pointer on `fader.html`), one shared bubble over the finger shows its name and value (`dragBubble` in `fader.js`: text and a transform only, no transition). The OSC page and its tab take the engine's colour (`catosc`, `--engine` from `body[data-osc-mode]`, the `--eng-*` set in `fader.css`; VA keeps the old OSC gold), and each Engine button (and the Init picker's) names its engine in its colour: a new engine needs one there too. A pane larger than the Pi page draws it up to 1.5× larger (`wirePaneZoom`, CSS `zoom: var(--pz)`): pointer code that mixes layout sizes with `clientX/Y` must convert by the zoom (`zoomOf` in `fader.js`, the ratio in `envgraph.js`). Envelope switches (Loop, Sync, Velocity) sit as chips in the graph's top right corner (`chips` of the envelope control), so Env 1 / 2 fit as tabs next to the Turing module on the MOD page; tab groups (`switch`) switch only the modules of their own group. The Turing module's header shows its line as bars (`turing.js`, from `/turing/view`, sent by `P`'s meter timer at most ten times a second; no transition, so the Pi repaints them no more often than the level meter). On the Pi the MTX page shows its target groups in two halves (`MATRIX.halves` in `layout.js`: Tone and Level · Time, a row of two tabs under the source tabs (pick a source, then its targets), since the source row needs its full width; 21 columns are too thin to touch), and the routing sheet's Open Matrix shows the half of its column. On the desktop the MTX page is a table of every source × target (`matrixMap` in `fader.js`): target groups and names head the columns, a source's row name picks it (the source tabs are hidden), and the picked source's faders sit below in the same columns. A matrix column is named after its target control's label (Cutoff 1, Ringmod, OSC 1·2, Delay Time), so the matrix, the marks and the routing sheet say what the pages show. The filter routing, the Filter 1·2 mix and Spread live once, in the AMP page's Filters module (the voice's output stage, before the Amp Env); the routing's options sit over a drawing of the signal flow (`routing.js`, layout kind `routing`) that follows the engine's `RouteFilters` cases (off filters dashed and passed by, line weights from Filter 1·2, the outputs fanned onto a stereo bar as wide as Spread makes them, a filter box opens that filter on FLT); redrawn only on parameter changes. Plus the on-screen keyboard (`keyboard.js`) and MIDI learn (`learn.js`). Nothing is desktop-only in `layout-render.js`: a control added for the Pi shows on the desktop too.

`fader.js` is the entry point of both (top bar, Out strip, touch faders, mode wiring; `fitLabels` steps a fader name that is too wide for its column down a font size instead of an ellipsis, measured on the shown pages, since the Pi's font runs wider than the Mac's); `fader.css` holds the shared look, `desk.css` the desktop layout, `styles.css` base components (modals, select/toggle, rotary, keyboard). Shared modules: `socket.js` (use `socket.onLabel` for value text — `onCommand` keeps one subscriber per path; work derived from many parameters (marks, names, graphs) goes through `socket.batched(fn)`, which runs it once after the frame: a patch load is one frame of ~700 messages, and per-message recomputing cost the Pi's kiosk ~1.8 s of JavaScript per load and starved the audio; `?perf` in the page's address logs each full update's cost to the console, on the Pi to the journal), `controls.js` (Rotary/Toggle/Select), `patches.js`, `settings.js`, `envgraph.js`, `fader-scope.js`, `fader-pads.js`, `matrix.js` (the matrix path table), `modsources.js` (which matrix sources route somewhere, the marks on sources and targets) and `modsheet.js` (the routing sheet, the one way into routing outside the MTX page: a tap on a matrix target's label shows every source's depth for it, a second tap on the shown LFO / Env tab or a tap on the Turing title every target's depth for that source, Additive's Mod button or a spectrum label its two matrix columns with their picks; beside the module, depths editable in place; `socket.value(path)` gives controls built late the current value). `addmods.js` only keeps Additive's picks and marks. A module's on/off switches sit as lamps in one dark well, the envelope graph's (`lamps()` in `layout-render.js`, `.lamps` in `fader.css`), wherever they are: in the graph's corner, under its option list (`foot` of a select: LFO Sync / Retrig under Shape, filter On under Type, OSC 2 Key under Wave, delay Sync under Type) or in a column of their own (`stack`: Mono, the Turing clock's Sync / Key), not in the header; only Sync is left there, in OSC 2's (String 2's) header on every engine's page: it acts on OSC 2, and the oscillator has no column for it. A lamp is always a switch you can press, never only an indicator: a filter that is off dims its tab name instead. Modulation marks: a round lamp only means on/off (OSC 2 Sync). Every modulatable control's label is a pill, the button to its routing sheet (every matrix target: the control's `mod` column in `layout.js`, a pad's `xmod`, the Out Volume's `data-mtx`, Additive's spectrum): grey outline while nothing routes there (`.modable`), dashed in colour while only silent sources do (`.modtarget`), tinted while modulated (`.modactive`). Every source name (MTX, LFO / Env tabs, the Turing title) carries a count badge (`.mc`) of the targets it drives: filled when live, outlined when silent (an LFO at Depth 0), a faint 0 when unused. `modsources.js` keeps both and lists the sources with their depths in a target's title. No wave marks: they read like audio waves.

The old mockup under `webresources/controls/` is the ancestor of the previous desktop page; it isn't served.

### Raspberry Pi standalone

`raspi/` holds the Pi setup (Pi 3B + HiFiBerry DAC+ + 7" touchscreen): `setup.sh` (runs on the Pi), `deploy.sh` (build + copy + restart from the Mac), systemd units for the headless synth and the `cage` + cog kiosk (WPE WebKit; Chromium as fallback, `SYNTHPI_BROWSER`), and `tools/convert_mk2_patches.py` for patches from the old `MK2` branch. See `raspi/README.md`.

### macOS app bundle / icon

The app icon lives in `src/main/resources/`:
- `SynthPi.svg` — master vector source (1024×1024 viewBox, editable)
- `SynthPi.icns` — compiled macOS icon set (all 10 required sizes, generated from the SVG)

To use with `jpackage`: `--icon src/main/resources/SynthPi.icns`

To regenerate the ICNS after editing the SVG:
```sh
qlmanage -t -s 1024 -o /tmp/ src/main/resources/SynthPi.svg 2>/dev/null
mkdir -p /tmp/SynthPi.iconset
for SIZE in 16 32 64 128 256 512 1024; do
  sips -z $SIZE $SIZE /tmp/SynthPi.svg.png --out /tmp/SynthPi.iconset/icon_${SIZE}x${SIZE}.png > /dev/null
done
cp /tmp/SynthPi.iconset/icon_32x32.png   /tmp/SynthPi.iconset/icon_16x16@2x.png
cp /tmp/SynthPi.iconset/icon_64x64.png   /tmp/SynthPi.iconset/icon_32x32@2x.png
cp /tmp/SynthPi.iconset/icon_256x256.png /tmp/SynthPi.iconset/icon_128x128@2x.png
cp /tmp/SynthPi.iconset/icon_512x512.png /tmp/SynthPi.iconset/icon_256x256@2x.png
cp /tmp/SynthPi.iconset/icon_1024x1024.png /tmp/SynthPi.iconset/icon_512x512@2x.png
rm /tmp/SynthPi.iconset/icon_64x64.png /tmp/SynthPi.iconset/icon_1024x1024.png
iconutil -c icns /tmp/SynthPi.iconset -o src/main/resources/SynthPi.icns
```

### Persistence

[PresetHandler](src/main/java/de/privatepublic/pi/synth/PresetHandler.java) reads/writes JSON via `org.json` (note: an old version, 20140107). Patch IDs use prefix `f<n>` for factory entries and `u<n>` for user entries. Patches carry `tags` instead of the old fixed `category` ([PatchTags](src/main/java/de/privatepublic/pi/synth/PatchTags.java)): a fixed vocabulary of Type (1–2, the first is the primary type), Character and Behaviour tags, plus engine / Mono / Glide derived from the values and never stored. Patches without `tags` get one Type tag from their old `category` on load. The patch browser's Init button opens the Init picker (`initpicker.js`): an engine and Plain or one of eight styles. It loads that engine's Init (F1·112–116) with the style template's (F1·120–127) style part laid over it (`PatchParts`: the OSC part is `/osc/*` but Mono and Glide, plus matrix depths on oscillator targets; a style's Volume counts relative to Init VA's), named like "Pad FM", not a stored patch (`PresetHandler.initSound`, `/command/initpatch=<engine> <slot>`). Patches sit in banks of 128 slots ([patches/BANKING.md](patches/BANKING.md)): `bank` (factory 1–4, missing = F1; user 1–8) and `slot` (0–127, the program number). MIDI Bank Select (CC 0, latched; CC 32 ignored; neither learnable) picks the bank, 0–3 = F1–F4 and 4–11 = U1–U8; a program change loads the patch in that slot of the current bank (`PresetHandler.loadPatchFromProgramNumber`), an empty slot keeps the sound and sends `/patch/empty=<midibank> <slot>` (shown on the patch button for a moment, like a refused save's `/patch/notice`). Loading or saving a patch makes its bank current, kept in `recent.json` (`midibank`). User patches without a valid slot of their own (older files, clashes) get the first free one from U1 when the file is read (`withUserSlots`, written back); Save as new fills the first free slot of the current user bank (U1 while a factory bank is current), an overwrite keeps the slot. Shown slots count from 1 ("F1·13"), or from 0 with Settings' Program Numbers From 0 (`P.PROGRAM_FROM_0`, `programfrom0`; `slotName` on the server, `slotLabel` in [banks.js](src/main/resources/webresources/banks.js), from `/config/programfrom0` and the raw numbers). `updateAllParams` sends `/patch/slot=<midibank> <slot>` (or `-`) before `/patch/name`: the patch button shows it before the name, and the browser marks the loaded patch by it. The patch browser's Banks source swaps the tag filter and list for `BankGrid` (banks.js: bank tabs, page tabs, one page of 32 slots in four columns of eight, sized for the Pi's dialog; previous / next step through the shown bank); an empty user slot there opens Save for that slot. The save dialog's Choose a Slot view is the same grid over the user banks: an empty slot saves there (`midibank` and `slot` in the save message, refused if it was taken meanwhile), a patch is replaced, ✕ deletes it; `/saveinfo` says where Save as New lands (`newslot`). Lists sort by bank and slot, then primary type, then name (ids are positions in that order). The patch browser filters by source (All / User / Factory) and tags; the filter is per browser (localStorage) and previous/next steps through what it shows. `P.LAST_LOADED_PATCH_ID` tracks the loaded patch (kept in `recent.json`, recomputed after saves and deletes since ids are positions); `/saveinfo` reports it as `loaded` only while the list still has that name at that id, and overwrites carry `overwritename` so a stale list never hits another patch. `P.PATCH_BASELINE` holds the values the sound started from (load, save, init, randomize; after a restart the stored patch named in `recent.json`); `ControlMessageDispatcher` sends `/patch/modified=0|1` when the comparison flips (mod wheel ignored) and the patch button shows a dot. The save dialog (`patches.js`) has three views: main (name, tag summary, Save over the loaded user patch / Save as new, and where it lands), tags, and Choose a Slot. The class also has a `main(...)` method used as a one-off migration tool to strip legacy `description`/`oscmsg` fields from `factory-patches.json`.

### Factory bank

The factory bank is built from `patches/factory/` (one JSON per patch, with tool metadata the synth ignores), not edited in `factory-patches.json`. Edit it with the bank editor, `tools/patches.py editor` (`tools/editor.html`, port 8766, also the old name `audition`): it lists the slots of F1 (up to 128; 112–127 hold the templates and only them, checked: engine Inits 112–116 in `P.OscillatorMode` order, style templates 120–127), edits name, slot, tags, hint, loads a patch into a running synth (Mac or Pi, over its websocket) and takes the sound back after you changed it there, and adds, replaces or deletes factory patches with the user patches of that machine. Every change is checked (`static_problems`: a style template keeps Init VA's OSC part), rolled back on errors, and rebuilds `src/main/resources/factory-patches.json` from the approved patches (sketch and voiced ones stay out of it, with a warning, but can be staged); a new jar (`mvn package`, `raspi/deploy.sh`) bundles it, or `stage` puts the bank on a synth as an override at once. On the command line `tools/patches.py` also pulls user patches in, builds, checks (`--render` renders every patch offline), reports, and `remigrate`s every bank patch to the current patch format after a format change (patch format 11 came with FM; 12 raised the Exciter's output ×4 at the master, `P.EXCITER_OUTPUT_TRIM`, and lowered older Exciter patches' Volume to match). [patches/BRIEF.md](patches/BRIEF.md) is the design of the first 64 slots and the house rules for sounds; `patches/param-reference.md` maps every parameter's raw value to musical units. The 2026-12 triage (old banks, AI recipe sets, the audition sheet and its verdicts, the user patches of both machines before they were cleared) is in `patches/triage-2026-12-04.zip`. The Java side lives in `de.privatepublic.pi.synth.tools` (`PatchReport` renders a fixed phrase and measures it (phrase RMS, peak, loudest 400 ms; `check` lets a peak-limited pluck sit below the level window), `--inits` renders every engine × style of the Init picker; `PatchMigrate` brings patches to the current format); offline renders call `util.Seeds.reset(...)` so the engine's noise, drift and shimmer are repeatable, while live playing stays unseeded; a new `AnalogSynth` also starts the static global LFOs (`LFO.GLOBAL`, `GLOBAL2`), the tempo clock and the held-key list from zero, so a render doesn't depend on what was rendered before it (any new static engine state needs the same). If `~/synthpi/factory-patches.json` exists it replaces the bundled bank (a factory override, logged, re-read when it changes); `stage` / `unstage` (or the editor's button) put it there or remove it.
