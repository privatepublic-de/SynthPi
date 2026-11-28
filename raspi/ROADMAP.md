# SynthPi on Raspberry Pi: roadmap

Status of the standalone rework (branch `feat/raspi-standalone`):

| Done (untested on hardware) | Next |
|---|---|
| Fresh OS setup, systemd services, cage + Chromium kiosk | Flash new SD card, run `deploy.sh --setup`, tune on the real screen |
| Touch fader page, kiosk mode, backlight dimming | Optimise layout and touch on the 7" display |
| MK2 patch converter, MK2 bass booster in master | A/B the converted patches against the old Pi by ear |

The two features below come after that.

---

## A) Wireless MIDI to the Mac

**Decided (2026-11-28): RTP-MIDI (network MIDI over Wi-Fi/Ethernet) is the default.** Bluetooth LE MIDI is an optional later extra.

**Status: working (2026-11-28)**, see `setup-rtpmidi.sh` and the README. Results from the spike:
- rtpmidid 26.01 from its GitHub release (`rtpmidid-debian-trixie-arm64`). It isn't in Raspberry Pi OS's package sources.
- The `snd-virmidi` bridge is needed with Java 21: Java lists the device as 16 entries `VirMIDI [hw:1,0,0..15]`, and `hw:1,0,0` is the one fed by the sequencer port.
- rtpmidid's defaults auto-export every hardware port and discover remote sessions. Both are turned off so there's a single path (the Mac connects to "synthpi").
- Network latency as measured by rtpmidid: about 6–9 ms over Wi-Fi.
- Reboot test passed after making rtpmidid wait for avahi and the network. Without that it starts too early and "synthpi" never shows up on the Mac.
- Still open: MIDI back to the Mac (step 3).

**Goal:** the Mac connects to the SynthPi in *Audio MIDI Setup → MIDI Studio → Network*, with no pairing and no extra software on the Mac. Then any DAW on the Mac can play the synth.

### Why RTP-MIDI first
- macOS supports RTP-MIDI natively, and the Pi shows up automatically through Bonjour, which avahi already runs on the Pi.
- On the Pi, `rtpmidid` provides the service and creates an **ALSA sequencer port** for each connected session.
- Timing over local Wi-Fi is usually steadier than Bluetooth LE. Ethernet is better still.
- Bluetooth can stay **disabled**, as `setup.sh` already does. That avoids the Bluetooth/Wi-Fi chip sharing on the Pi 3B.
- The `raveloxmidi` experiment in the old install's `~/build` went in the same direction.

### The Java snag (applies to both RTP-MIDI and BLE)
- Java's MIDI on Linux only sees raw MIDI devices (`/dev/snd/midiC*`), not ALSA sequencer ports.
- The bridge is the kernel module `snd-virmidi`. It provides raw devices that Java sees, plus matching sequencer ports.
- `aconnect` then connects *rtpmidid port ↔ VirMIDI port*.
- The sources for this are old, so confirm in the spike whether the current JDK still behaves this way.

### Plan
1. **Spike, about half a day, on the new install:**
   - Install `rtpmidid`: the Debian package if Raspberry Pi OS has one, otherwise the arm64 `.deb` from its GitHub releases.
   - Check that the Mac sees "SynthPi" under Audio MIDI Setup → Network and can connect.
   - Load `snd-virmidi`, connect it with `aconnect`, and check that the synth lists and plays from the VirMIDI port.
   - Measure note latency and jitter over Wi-Fi, and watch for audio dropouts while MIDI is busy.
2. **Productise:**
   - `setup.sh` gets an optional step (`--rtp-midi`) that installs `rtpmidid` and loads `snd-virmidi` at boot (`/etc/modules-load.d`).
   - A small `synthpi-midi-bridge` unit (or an `rtpmidid` connect hook) connects new sessions to the VirMIDI port automatically.
   - The advertised name is "SynthPi".
   - Settings shows the bridge port like any other MIDI port, so the existing per-port channel filter works.
3. **Optional, MIDI back to the Mac:**
   - Send parameter changes out as CC through the same port, which needs a MIDI *output* path in `MidiHandler`.
   - That lets the Mac DAW record knob moves made on the touchscreen.
4. **Later, optional: Bluetooth LE MIDI.**
   - The Pi has to act as the BLE MIDI *peripheral*, with the Mac as the central.
   - Stock BlueZ on Raspberry Pi OS is built without MIDI support and only acts as the central even with it.
   - Candidates for the GATT server, which advertises the service `03B80E5A-EDE8-4B33-A751-6CE34EC4C700`:
     - BlueALSA `--enable-midi`
     - `btmidi-server` from a BlueZ build with `--enable-midi`
     - PyMIDIGATT
   - It uses the same VirMIDI bridge, and Bluetooth has to be turned back on.

**Open question:** is MIDI back to the Mac wanted?

---

## B) Easy updates of the SynthPi app on the Pi

**Goal:** update the synth on the Pi without a Mac and without SSH. Tap "Update" on the touchscreen, or plug in a USB stick. A failed update must never leave a synth that doesn't start.

### Building blocks

1. **Real version numbers:**
   - Build the version and git commit into the jar manifest, for example with `git-commit-id-maven-plugin`, or set `<version>` from the release tag.
   - The version is logged at startup, shown in Settings, and sent to the UI as `/version`.
2. **Releases:**
   - A GitHub Actions workflow runs on tags `v*`.
   - It runs `mvn package` and attaches `SynthPi.jar` plus a `SHA256SUMS` file to the GitHub Release of `privatepublic-de/SynthPi`.
   - The repository is public, so the Pi downloads releases anonymously and needs no token. Unauthenticated GitHub API calls allow 60 requests per hour, plenty for a manual "check for update".
3. **A side-by-side install with rollback on the Pi:**
   ```
   /opt/synthpi/releases/1.2.0/SynthPi.jar
   /opt/synthpi/releases/1.3.0/SynthPi.jar
   /opt/synthpi/current -> releases/1.3.0     (synthpi.service runs current/SynthPi.jar)
   ```
   The `synthpi-update` script, running as root via the `synthpi-update.service` oneshot, does this:
   1. Ask the GitHub API for the latest release, and stop if it's not newer.
   2. Download the jar into `releases/<ver>/` and check its SHA-256.
   3. Switch the `current` symlink, which is an atomic rename, then restart `synthpi.service`.
   4. **Health check:** within 60 s the web server must answer and `/version` must report the new version. Otherwise switch the symlink back, restart, and report the failure.
   5. Keep the last 3 releases and delete older ones.
   - User data in `~/synthpi/` is never touched. Patch format changes are already handled by `PresetHandler`'s version migrations.
4. **Ways to start an update:**
   - **Touchscreen:** Settings shows "Version 1.2.0 · Update available 1.3.0 · [Update]".
     - The Java server never runs anything as root.
     - It asks systemd to start `synthpi-update.service`. A polkit rule lets user `pi` start that one unit and nothing else.
     - The UI shows the result after the restart.
   - **USB stick, for offline use:** if a stick containing `SynthPi-*.jar` (plus its `.sha256`) is plugged in, a udev rule + systemd unit installs it the same way.
   - **Mac, for development:** `deploy.sh` keeps working. It installs into `releases/dev-<timestamp>/` and switches the symlink, so dev builds also get rollback.
5. **Not included on purpose:**
   - No automatic background updates; an update can restart audio mid-performance.
   - No OS updates (`apt`) from the UI. Those stay a manual SSH step, so the audio setup only changes when you choose.
   - Updates to the setup files (`raspi/files/*`) aren't covered in the first version. Later, a release could include them and the updater could re-run the idempotent parts of `setup.sh`.

### Order of work

1. Version in the jar and the UI, plus the release workflow.
2. The `releases/` + `current` layout, and `deploy.sh` switched over to it.
3. The `synthpi-update` script with health check and rollback, tested by deliberately deploying a jar that fails to start.
4. The UI button with the polkit rule.
5. USB stick install.

**Open question:** should the Settings dialog also offer rollback to the previous version?

---

### Sources consulted (2026-11-28)
- Apple: [Set up Bluetooth MIDI devices in Audio MIDI Setup](https://support.apple.com/guide/audio-midi-setup/ams33f013765/mac)
- BlueALSA wiki: [Using BlueALSA as BLE MIDI server](https://github.com/arkq/bluez-alsa/wiki/Using-BlueALSA-as-BLE-MIDI-server)
- Blokas forum: [Patchbox as BLE MIDI device?](https://community.blokas.io/t/patchbox-as-ble-midi-device/3327) (BlueZ needs `--enable-midi`, no peripheral service by default)
- [PyMIDIGATT](https://www.github.com/NullMember/PyMIDIGATT): BLE MIDI peripheral for the Pi
- OpenJDK sound-dev: [MidiOutDeviceProvider and ALSA devices](https://mail.openjdk.org/pipermail/sound-dev/2008-June/000057.html), and LAU: [ALSA, Java and MIDI ports](https://lists.linuxaudio.org/pipermail/linux-audio-user/2007-June/046138.html) (Java sees raw MIDI only; `snd-virmidi` bridge). These are old sources, so verify on the current JDK during the spike.
