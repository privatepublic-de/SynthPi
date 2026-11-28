# SynthPi on Raspberry Pi: roadmap

Status of the standalone rework (branch `feat/raspi-standalone`):

| Done (untested on hardware) | Next |
|---|---|
| Fresh OS setup, systemd services, cage + Chromium kiosk | Flash new SD card, run `deploy.sh --setup`, tune on the real screen |
| Touch fader page, kiosk mode, backlight dimming | Optimise layout and touch on the 7" display |
| MK2 patch converter, MK2 bass booster in master | A/B the converted patches against the old Pi by ear |

The two features below come after that.

---

## A) Bluetooth MIDI to the Mac

**Goal:** the Mac connects to the SynthPi wirelessly in *Audio MIDI Setup → MIDI Studio → Configure Bluetooth*. Then any DAW on the Mac can play the synth, and knob movements on the Pi can go back to the Mac.

### What makes it harder than it sounds

1. **The Pi has to act as the BLE MIDI *peripheral*.**
   - The Mac is the "central" and connects to the Pi.
   - Stock BlueZ on Raspberry Pi OS is built without MIDI support, and when it has it, it only acts as the *central* (it connects to BLE keyboards).
   - The Pi needs a BLE MIDI GATT *server* that advertises the MIDI service (`03B80E5A-EDE8-4B33-A751-6CE34EC4C700`). Candidates:
     - `btmidi-server` from a BlueZ build with `--enable-midi`
     - BlueALSA built with `--enable-midi`
     - PyMIDIGATT, a small Python peripheral written for the Pi Zero W
   - All of them expose the connection as an **ALSA sequencer port**.
2. **Java's MIDI on Linux only sees raw MIDI devices (`/dev/snd/midiC*`), not ALSA sequencer ports.**
   - The usual bridge is the kernel module `snd-virmidi`. It provides raw devices that Java sees, plus matching sequencer ports.
   - `aconnect` then connects *BLE port ↔ VirMIDI port*.
   - This bridge applies to anything sequencer-based, so it also matters for RTP-MIDI.
3. **The Pi 3B's onboard Bluetooth shares a chip with Wi-Fi.**
   - BLE MIDI latency is typically 7.5–15 ms with some jitter. That's fine for playing, but not tight.
   - `setup.sh` currently **disables** `bluetooth` and `hciuart`, so this feature turns them back on.

### Plan

1. **Spike, half a day, on the new install:**
   - Load `snd-virmidi` and check that the running synth lists the VirMIDI port (Settings → MIDI ports).
   - Build or install a BLE MIDI peripheral, starting with BlueALSA `--enable-midi` because it's maintained and packaged. Get the Mac to connect to it in Audio MIDI Setup.
   - Measure note latency and jitter, and watch for audio dropouts while BLE and Wi-Fi are both busy.
2. **Decide BLE vs. network MIDI:**
   - If BLE is flaky on the 3B, use **RTP-MIDI over Wi-Fi** (`rtpmidid`) instead.
   - macOS supports it natively (*Audio MIDI Setup → Network*).
   - The Pi shows up automatically through Bonjour, needs no pairing, and usually has lower jitter.
   - The `raveloxmidi` experiment in the old install's `~/build` went in this direction.
   - The same VirMIDI bridge applies.
3. **Productise:**
   - `setup.sh` gets an optional step (`--bt-midi` or `--rtp-midi`) that installs the daemon and loads `snd-virmidi` at boot (`/etc/modules-load.d`).
   - A small `synthpi-midi-bridge.service` re-runs `aconnect` whenever a client connects.
   - The advertised name is "SynthPi".
   - Settings shows the bridge port like any other MIDI port, so the existing per-port channel filter works.
4. **Optional, MIDI back to the Mac:**
   - Send parameter changes out as CC through the same port, which needs a MIDI *output* path in `MidiHandler`.
   - That lets the Mac DAW record knob moves made on the touchscreen.

**Open questions:** BLE or RTP-MIDI as the default? Is MIDI back to the Mac wanted?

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
   - If the repository stays private, the Pi needs a read-only token. Public releases avoid that.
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

**Open questions:** will the repository and its releases be public? Should the Settings dialog also offer rollback to the previous version?

---

### Sources consulted (2026-11-28)
- Apple: [Set up Bluetooth MIDI devices in Audio MIDI Setup](https://support.apple.com/guide/audio-midi-setup/ams33f013765/mac)
- BlueALSA wiki: [Using BlueALSA as BLE MIDI server](https://github.com/arkq/bluez-alsa/wiki/Using-BlueALSA-as-BLE-MIDI-server)
- Blokas forum: [Patchbox as BLE MIDI device?](https://community.blokas.io/t/patchbox-as-ble-midi-device/3327) (BlueZ needs `--enable-midi`, no peripheral service by default)
- [PyMIDIGATT](https://www.github.com/NullMember/PyMIDIGATT): BLE MIDI peripheral for the Pi
- OpenJDK sound-dev: [MidiOutDeviceProvider and ALSA devices](https://mail.openjdk.org/pipermail/sound-dev/2008-June/000057.html), and LAU: [ALSA, Java and MIDI ports](https://lists.linuxaudio.org/pipermail/linux-audio-user/2007-June/046138.html) (Java sees raw MIDI only; `snd-virmidi` bridge). These are old sources, so verify on the current JDK during the spike.
