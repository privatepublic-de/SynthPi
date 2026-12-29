# SynthPi

A polyphonic software synthesizer in Java, played over MIDI and controlled from any web browser. It runs on a Mac or PC, and as a standalone instrument on a Raspberry Pi, with or without a touchscreen. Why Java? Because my C++ is worse than my piano playing, and because I wanted to know whether Java can do real-time DSP at all. It can, as long as you never let the garbage collector take a solo.

**[User manual](https://github.com/privatepublic-de/SynthPi/wiki)**: how to play it, make sounds and set it up.

![The desktop page on a large window: oscillators, filters, amp, effects, modulation and its routings side by side](screenshots/desktop.png)

## What it does

- **Eight voices, two oscillators each**, and every oscillator has an engine of its own:

  | Engine | Sound |
  |---|---|
  | VA | Virtual analogue: sine, triangle, saw and pulse with variable shape, sync, ring modulation and a sub oscillator |
  | West | Complex oscillator after the Buchla 259: FM, AM and a wavefolder |
  | FM | Two pairs of operators with the eight waves of Yamaha's OPL3; OSC 1 can modulate OSC 2, for four operators |
  | Additive | 24 partials (adjustable) with brightness, formant, comb and stretch |
  | Table | Eight wavetable sets |
  | Granular | Grains from a sample: 23 are built in, or upload your own WAV. On OSC 2 also grains of what OSC 1 plays, live or frozen |
  | Exciter | Plucked strings (Karplus-Strong) |
  | Modal | Struck, blown and bowed resonators after Mutable Instruments Elements |

- **Unison** in mono and in poly, glide, two filters in series, in parallel or one per oscillator, and a lowpass gate
- **Modulation**: 12 free routings from two LFOs, five envelopes, a Turing machine, velocity, pressure (per key where the keyboard sends it), random and more
- **Effects**: overdrive, chorus / ensemble / flanger, tape or digital delay, room, plate or spectral-freeze (Frost) reverb
- **Over 200 factory patches** in four banks, each with a hint on how to play it, starting points for your own, a random patch generator, and your own patches with tags and backup
- **MIDI**: learn, clock sync, bank and program changes, expression pedal, velocity and pressure curves

## Run it

You need Java 21 and Maven.

```sh
mvn package
```

```sh
java -jar target/SynthPi-1.0.0-SNAPSHOT-boxed.jar
```

A small window opens and your browser shows the synth, at `http://localhost:31415/`. The first seconds are a warm-up. Then play the keys on screen, or on a MIDI keyboard: one you plug in plays at once, on all channels (Settings → MIDI Inputs switches it off or picks a channel).

The page is open to every device on your network, without a password.

`-help` lists all options. The most useful:

| Option | |
|---|---|
| `-headless` | No window |
| `-disablebrowserstart` | Don't open the browser |
| `-httpport <port>` | Another port than 31415 |
| `-audiobuffersize <n>` | Smaller: less latency. Larger: fewer dropouts |
| `-usejackaudioserver` | Play through JACK |

Your patches, samples and settings are in `~/synthpi/`.

### Mac app

These build a self-contained app that needs no Java, as `dist/arm64/SynthPi-1.0.0.dmg` or `dist/x64/SynthPi-1.0.0.dmg`:

```sh
mvn verify -P macos-arm64
```

```sh
mvn verify -P macos-x64
```

### Raspberry Pi

![The touchscreen's oscillator page: an additive and a granular oscillator](screenshots/touchscreen.png)

On a Raspberry Pi SynthPi is an instrument of its own: it starts when the Pi is switched on, and you play it over USB or network MIDI. A Pi 4 plays all eight voices. There are two ways to set it up:

| | You need | You control it |
|---|---|---|
| [With the touchscreen](raspi/README.md#with-the-touchscreen) | The official 7" display and a HiFiBerry DAC+ | On the Pi, with a page made for fingers, and from any browser |
| [Without a touchscreen](raspi/README.md#without-a-touchscreen) | Any sound card Linux knows, USB ones too | From any browser on your network, a tablet's too |

Both start from a fresh Raspberry Pi OS Lite and are described step by step in [raspi/README.md](raspi/README.md), with network MIDI from a Mac.

## MIDI controllers

What a MIDI keyboard moves without any setup. MIDI Learn (desktop page) puts any control on another CC; Settings → MIDI → Controller Assignments goes back to this list.

| CC | Moves | CC | Moves |
|---|---|---|---|
| 1 | Mod wheel | 74 | Filter 1 Cutoff |
| 5 | Glide | 75 | Amp Decay |
| 7 | Volume | 76 | LFO 1 Rate |
| 8 | Crossfade between OSC 1 and OSC 2 (both Levels) | 77 | LFO 1 Depth |
| 11 | Expression pedal | 79 | Amp Sustain |
| 12 | Drive | 80 | Sync 2 |
| 13 | Delay Feedback | 91 | Reverb Amount |
| 16, 17 | Depth of matrix slots 1, 2 | 93 | Chorus Amount |
| 64 | Sustain pedal | 94 | OSC 2 Fine |
| 71 | Filter 1 Reso | 95 | Delay Amount |
| 72 | Amp Release | 0 | Bank (with a program change) |
| 73 | Amp Attack | 120–123 | All Sound Off, Reset, All Notes Off |

The rest (Filter 2, the envelopes, Unison and more) is in [default.map](src/main/resources/midimaps/default.map).

## For developers

- [CLAUDE.md](CLAUDE.md): how the code is built, from the audio thread to the web pages
- [patches/param-reference.md](patches/param-reference.md): every parameter and what its values mean
- [patches/BANKING.md](patches/BANKING.md): banks, slots and program changes

There are no unit tests; the tools in `de.privatepublic.pi.synth.tools` play the engine offline and check it.

## Licence

Copyright © 2015–2026 Peter Witzel, PrivatePublic

SynthPi is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. It is distributed in the hope that it will be useful, but without any warranty. The full text is in [LICENSE](LICENSE).

This covers the code, the factory patches and SynthPi's own samples. Parts by others keep their licences: the Room reverb ([Freeverb.java](src/main/java/de/privatepublic/pi/synth/modules/fx/Freeverb.java)) is GPL 2 only with a linking exception, the ports from Mutable Instruments are MIT, the recorded instruments are CC0. Notices are in [THIRD-PARTY.md](src/main/resources/THIRD-PARTY.md), licence texts in [licenses](licenses), the samples' sources in [SOURCES.md](src/main/resources/audio/samples/SOURCES.md).

SynthPi builds on the work of many others. They are all named in [credits.json](src/main/resources/webresources/credits.json), which the synth shows in Settings' Credits tab.
