# Patch banking

Agreed 2026-12-12. All three steps are built. The eight style templates are in the factory bank (approved 2026-12-12). This replaces the old scheme, where program changes 0–63 picked factory slots and 64–127 picked user patches by list position. Everything here is settled; the names of the styles and of picked Inits may still change once they are heard.

## Why

- The FM patches pushed the factory bank past slot 63: Init FM sits at 64 and FM patches fill 65–78. Program changes cannot reach any of them, because 64 and up go to user patches.
- Program changes 64–127 load user patch `(n − 64) % count`, and user ids are positions in a list sorted by name. So every save or delete changes which program number plays which patch, and the modulo wraps, so no number is ever empty.
- The synth ignores Bank Select.
- More factory patches are planned (the rework into four families, see `fm-factory-patches`), so the bank needs room to grow.

## Banks

A bank holds 128 slots. MIDI Bank Select (CC 0) picks the bank:

| CC 0 | Bank | Contents |
|---|---|---|
| 0 | F1 | Factory, **Keys & Mallets**: Keys from slot 0, Pluck 32, Bell 64, Perc 80, Organ 96; templates 112–127 (below) |
| 1 | F2 | Factory, **Bass & Lead**: Bass from slot 0, Lead 32, Brass 64, Synth 80 |
| 2 | F3 | Factory, **Pads & Voices**: Pad from slot 0, Strings 32, Voice 64 |
| 3 | F4 | Factory, **Motion & FX**: Motion from slot 0, FX 32 |
| 4–11 | U1–U8 | User |
| 12–127 | — | none: a program change there is treated like an empty slot |

- **Factory banks go by musical role** (2026-12-21; until then in the order the patches were made). The engine is a filter in the patch browser already, and a bank should make a slot's neighbours useful. Each group starts on a page or half page of the browser's 32-slot grid with room to grow, playable standards first, stranger ones after. A patch's group is its first Type tag, except Motion: sounds that play a pattern or a pulse by themselves, whatever their type (Wobble Bass stays with the basses: it is played like one). A new patch goes to the first free slot of its group (`GROUPS` in `tools/patches.py`). The patch browser's page tabs carry the groups' names in place of slot numbers (`PAGE_NAMES` in `banks.js`); the bank tabs stay F1 to F4, since the full names don't fit the Pi.
- Factory banks come first, so a fresh synth answers program changes even with no user patches. User bank numbers never move when the factory grows.
- **Bank Select latches.** CC 0 alone loads nothing. It sets the bank used by the following program changes, as the MIDI spec intends. A program change without a Bank Select before it stays in the current bank.
- **The current bank** is the bank of the patch loaded last. It survives a restart through `recent.json`, and loading a patch from the browser sets it too.
- **CC 32** (Bank Select LSB) is accepted and ignored. Controllers that send both CCs send 0 there.
- **CC 0 and 32 are reserved.** MIDI learn skips them, and they are never parameters. Neither is mapped in the current `settings.json`.
- Program changes from MIDI file playback take the same path.

## Slots

- **Every patch has a fixed bank and slot.** A program change looks the patch up by bank and slot, never by list position. The browser may still sort by name or type. Patch ids (`f<n>`, `u<n>`) stay internal to the browser.
- **Factory patches:** they keep their `slot` (0–127) and gain `bank` (1–4, missing = 1). `tools/patches.py` and the bank editor count through the banks (0–127 = F1, 128–255 = F2, up to 511 = F4·127, shown as `F2:3`); the files store `bank` and `slot`.
- **User patches** gain `bank` (1–8 = U1–U8) and `slot` (0–127).
  - **Migration:** user patches without a slot get the free slots of U1 in their current list order (type, then name) when the file is first read. On the Mac that is Orchestra Pad, FM Bell, FM Tine and VP Choir at U1·1–4. The Pi's patches are migrated the same way when it first runs. Two patches in one slot are repaired the same way: the second moves to the first free slot.
- **Stored** slots are the MIDI program number, 0–127, in patch files, `tools/patches.py` and the bank editor.
- **On screen** a slot counts from 1 by default, like the bank names: `F1·1` to `F1·128`, `U2·7`. A setting, **Program Numbers From 0**, shows the raw MIDI value instead (`F1·0` to `F1·127`) for people who read program numbers off a sequencer. It only changes the display. The setting lives in `settings.json` next to the other MIDI settings.
- Where both matter (the bank view, a slot's title), the other count is shown too, for example "Slot 7 · Program 6".

## Empty slots

A program change on an empty slot (or on a bank that doesn't exist):

- **leaves the sound as it is**: no Init, no nearest patch, no wrapping;
- **shows a short note** in the UI, such as "U2·17 is empty" (counted as the setting says), and logs it;
- **still sets the current bank**, so the next program change finds its patches.

The reason: a sudden sound change or silence in the middle of a set is the worst thing a program change can do. Anyone who wants a clean start on a program number can save an Init patch into that slot.

## No factory copies in user banks

User banks start empty. Factory patches are played from their own banks, and their slots stay the same across releases. Copying them into user banks would leave old duplicates behind whenever the factory bank improves. A factory patch you change is saved as a user patch, as it is now. The factory banks stay read-only, and a factory override in `~/synthpi/` is for developing the bank, not a user feature.

There is no "copy to user" action: "Save as new" on a factory patch is the way to take one over.

## Templates at the end of F1

The last 16 slots of F1 hold starting points, not finished sounds. The sounds of F1 end at 111 at the latest, and the templates start at 112. Templates sit in F1 so that a controller without Bank Select reaches them too.

| Slots | Contents |
|---|---|
| 112–119 | Init VA, Init Table, Init Additive, Init Exciter, Init FM, Init Granular, Init West, Init Modal, in the order of `P.OscillatorMode` |
| 120–127 | style templates |

**Style templates work with any engine.** Each one sets everything except the oscillator part (see below):

- envelopes, filters and their routing, LFOs, the Turing machine;
- matrix routings to engine-neutral targets (wheel → vibrato, velocity → cutoff…);
- Mono/Glide and FX.

Saved as a whole patch, a style template carries the OSC part of Init VA, so on a program change it plays as "that style on VA".

The eight styles follow the Type tags: Pad, Strings, Brass, Keys, Bass, Lead, Pluck, Perc (slots 120–127 in that order).

## Init becomes a picker

The Init button (`/command/initpatch`) stops resetting to hard-coded defaults. It opens a small picker:

- **Engine:** VA, Table, Additive, Exciter, FM, in the engine colours, like the OSC page's Engine buttons. OSC 1's current engine is preselected; a pick sets it on both oscillators.
- **Style:** Plain (just the engine's Init) or one of the eight styles.

Picking loads the engine's Init, then lays the style template's style part over it. Five Inits and eight styles cover 45 starting points without 45 patches.

- **Baseline:** the result counts as the new baseline, like Init today (`P.PATCH_BASELINE`), so the patch button shows no modified dot.
- **Name:** style and engine, such as "Pad FM"; Plain gives "Init FM".
- **Hard-coded defaults:** they stay only as the fallback for a factory bank without Init patches.

### OSC part and style part

Layering needs one place that lists which parameters belong to the oscillator part. I'd put it next to `PatchTags` in Java; the patch tools read the same list, so `static_problems` can check that templates don't cross the line.

- **OSC part:**
  - `/osc/mode`;
  - everything on every engine's OSC page (waves, tuning, the per-engine parameters, FM 324–337);
  - the oscillators' levels, Sync, ring mod;
  - matrix depths for oscillator targets (Shape, pitch per oscillator, FM index…), since those targets mean something different on each engine.
- **Style part:** everything else. That includes velocity and key tracking, Polyphony/Mono/Glide, the clock Sync switches and the FX.
- **Volume** is where the Inits are levelled against each other, so a style's Volume counts relative to Init VA's: the result is `Init volume × style volume ÷ Init VA volume`, capped at 1. Gain is v⁴, so an equal ratio is an equal dB offset. The Exciter had no headroom (Init Exciter at Gain and Volume 1.0), so patch format 12 raised its output ×4 at the master and lowered older Exciter patches' Volume to match (Init Exciter .707, the same sound).
- **Levelling the templates:** each one by its median engine (VA, Table, Additive, FM) to −22 dB, no engine's peak over .85 and Exciter's over 1.0; Pluck and Perc by their peaks only. What stays uneven: Pad and Strings on Exciter (−33 and −28 dB), because the string has died away before the slow attack (its decay is the Init's), and Perc, whose Exciter attack peaks about 6 dB over the other engines and sets its level, so Perc sits low on the others.
- **Level:** the engines differ in output level, so the same style hits a filter or distortion a little differently on each. That's acceptable for starting points, because the Inits are levelled against each other.

Built as `PatchParts` (the split, `layer`), `PresetHandler.initSound` / `initPatch(engine, styleSlot)` (`/command/initpatch=<engine> <slot>`, -1 = Plain; a whole merged value array loaded like a patch, nothing on the audio thread), and `initpicker.js` (the Init button in the patch browser's header). `tools/patches.py` reads the split from `PatchParts.java` and refuses a style template whose OSC part differs from Init VA's. `PatchReport --inits OUT.json` renders every engine × style.

This touches the engine side only through patch loading, not the audio thread. It still falls under the engine freeze, so ask before building it.

## Build steps

Each step can ship on its own.

1. **Banking core** (Java):
   - `bank`/`slot` for user patches, and their migration.
   - Bank Select latching, the program change lookup, the empty-slot note.
   - The current bank in `recent.json`; CC 0/32 excluded from learn.
   - Move the Inits to F1·112–116 in the bank editor; `tools/patches.py` learns banks.
   - Update `CLAUDE.md` (Persistence, Factory bank).
2. **Browser and Save** (web UI):
   - The bank and slot on the patch button; the Program Numbers From 0 setting.
   - A bank view with empty slots as "Save here" targets.
   - "Save as new" fills the first free slot of the current user bank, and "save over another patch" picks any slot.
   - On the Pi, the bank view as 4 pages of 32.
3. **Init picker:**
   - The OSC/style split and loading a patch partially (needs the go-ahead under the engine freeze).
   - The picker replacing `/command/initpatch`.
   - Designing the eight style templates for 120–127, which is sound design of its own.
