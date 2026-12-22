#SynthPi
Open source virtual analogue, additive organ and Karplus-Strong synthesizer engine in Java.

All documentation and the user manual can be found here: [http://www.privatepublic.de/blog/software/synthpi-synthesizer/](http://www.privatepublic.de/blog/software/synthpi-synthesizer/).

SynthPi builds on the work of many others: Mutable Instruments' Elements, JAudioLibs, Versilian Studios' samples, the AKWF waveforms and more. They are all listed in [credits.json](src/main/resources/webresources/credits.json), which the synth shows while it warms up and in Settings' Credits tab. Notices of third-party code are in [THIRD-PARTY.md](src/main/resources/THIRD-PARTY.md), the samples' sources in [SOURCES.md](src/main/resources/audio/samples/SOURCES.md).

Build with `mvn package`. All dependencies (including JAudioLibs `audioservers` and `jnajack`) resolve from Maven Central — no manual installation step required.

## MIDI controllers

What a MIDI keyboard moves without any setup. MIDI Learn (desktop page) puts any control on another CC; Settings → MIDI → Controller Assignments goes back to this list.

| CC | Moves | CC | Moves |
|---|---|---|---|
| 1 | Mod wheel | 74 | Filter 1 Cutoff |
| 5 | Glide | 75 | Amp Decay |
| 7 | Volume | 76 | LFO 1 Rate |
| 8 | OSC 1·2 | 77 | LFO 1 Depth |
| 11 | Expression pedal | 79 | Amp Sustain |
| 12 | Drive | 80 | Sync 2 |
| 13 | Delay Feedback | 91 | Reverb Amount |
| 16, 17 | Depth of matrix slots 1, 2 | 93 | Chorus Amount |
| 64 | Sustain pedal | 94 | OSC 2 Fine |
| 71 | Filter 1 Reso | 95 | Delay Amount |
| 72 | Amp Release | 0 | Bank (with a program change) |
| 73 | Amp Attack | 120–123 | All Sound Off, Reset, All Notes Off |

The rest (Filter 2, the envelopes, Unison and more) is in [default.map](src/main/resources/midimaps/default.map).
