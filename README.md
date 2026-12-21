#SynthPi
Open source virtual analogue, additive organ and Karplus-Strong synthesizer engine in Java.

All documentation and the user manual can be found here: [http://www.privatepublic.de/blog/software/synthpi-synthesizer/](http://www.privatepublic.de/blog/software/synthpi-synthesizer/).

SynthPi builds on the work of many others: Mutable Instruments' Elements, JAudioLibs, Versilian Studios' samples, the AKWF waveforms and more. They are all listed in [credits.json](src/main/resources/webresources/credits.json), which the synth shows while it warms up and in Settings' Credits tab. Notices of third-party code are in [THIRD-PARTY.md](src/main/resources/THIRD-PARTY.md), the samples' sources in [SOURCES.md](src/main/resources/audio/samples/SOURCES.md).

Build with `mvn package`. All dependencies (including JAudioLibs `audioservers` and `jnajack`) resolve from Maven Central — no manual installation step required.
