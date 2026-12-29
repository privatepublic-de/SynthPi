# SynthPi on Raspberry Pi (standalone)

SynthPi starts with the Pi and needs no desktop, keyboard or mouse. There are two ways to install it:

- **[With the touchscreen](#with-the-touchscreen):** the official 7" display shows a page made for fingers. Two scripts set up everything.
- **[Without a touchscreen](#without-a-touchscreen):** the synth alone, controlled from a browser on a computer or tablet. A few commands by hand, and any sound card.

## What you need

- **A Raspberry Pi 4B** plays all eight voices. A Pi 3B works too, but heavy patches need fewer voices: set Polyphony to 6 in Settings, and use the smaller heap named in `/etc/default/synthpi`.
- **A good power supply.** Under-voltage slows the Pi down, and you hear it.
- **A sound card.** The touchscreen setup expects a HiFiBerry DAC+; see [Another sound card](#another-sound-card).
- **A computer** (Mac or Linux) with this repository, Java 21, Maven, `ssh` and `rsync`: the synth is built there and copied to the Pi.

## Prepare the SD card

The same for both ways:

1. In **Raspberry Pi Imager** choose *Raspberry Pi OS Lite (64-bit)*. Under OS customisation, set hostname `synthpi`, user `pi`, Wi-Fi, and SSH with public-key auth only, pasting your public key (e.g. `~/.ssh/id_ed25519.pub`).
2. Boot the Pi and wait until `ssh pi@synthpi.local` works.

## With the touchscreen

For a HiFiBerry DAC+ and the official 7" DSI display, mounted upside down.

1. On the computer, in the repository. This copies `raspi/` to the Pi, runs `setup.sh` there, then builds and installs the synth:
   ```sh
   raspi/deploy.sh --setup
   ```
2. Restart the Pi:
   ```sh
   ssh -t pi@synthpi.local sudo reboot
   ```

The Pi now boots into the touch page. If it doesn't, see [Things to verify on first boot](#things-to-verify-on-first-boot).

`deploy.sh` looks for the Pi at `synthpi.local`, then at `synthpi.fritz.box`, the name a Fritz!Box gives it. For another user or host name, set `SYNTHPI_HOST` (e.g. `SYNTHPI_HOST=me@mysynth.local raspi/deploy.sh`).

### Display the right way up

If your display isn't mounted upside down:

1. In `/boot/firmware/config.txt`, change `dtoverlay=vc4-kms-dsi-7inch,invx,invy` to `dtoverlay=vc4-kms-dsi-7inch`.
2. In `/etc/default/synthpi`, add `SYNTHPI_DISPLAY_TRANSFORM=normal`.
3. For the boot logo, set `ROTATE = 0;` in `/usr/share/plymouth/themes/synthpi/synthpi.script`, then run `sudo update-initramfs -u -k "$(uname -r)"`. `setup.sh` sets this one back.

### Another sound card

`setup.sh` switches the Pi's own audio off and sends all sound to the HiFiBerry DAC+. With another card, change `sndrpihifiberry` in `/etc/asound.conf` to its name from `aplay -l` (the word after `card 0:`). A card on the GPIO header may also need its `dtoverlay=` line in `/boot/firmware/config.txt`. Running `setup.sh` again puts `/etc/asound.conf` back.

### What runs

- `synthpi.service`: the synth (`java -jar /opt/synthpi/SynthPi.jar -headless -disablebrowserstart`) at boot, with the CPU governor set to performance. `synthpi-rt` gives realtime scheduling to the two threads that render audio (`AudioServerRunner` and `VoiceWorker`, `SCHED_FIFO` 70) and to the JVM's `VM Thread` (80), so its pauses stay short. The rest of the JVM runs at nice −15.
- `synthpi-kiosk.service`: `cage` (a single-app Wayland compositor) on tty1 running the touch fader page `fader.html?kiosk` full-screen in `cog` (WPE WebKit, a lightweight embedded browser). Chromium is the fallback: set `SYNTHPI_BROWSER=chromium` in `/etc/default/synthpi`, and the launcher also switches to it if cog fails to start. A loading page shows until the synth answers.
- ALSA default device: the HiFiBerry (`files/asound.conf`). Onboard and HDMI audio are disabled.
- Tuning: `/etc/default/synthpi` holds the JVM options, the backlight dimming timeout (`-dimdisplay 900`, 15 minutes) and the kiosk URL. The buffer size and the output device are in Settings → Sound.

## Without a touchscreen

Only the synth and its service, nothing else on the Pi is changed. Don't use `setup.sh` or `deploy.sh` here: both expect the display and the HiFiBerry.

1. On the computer, in the repository, build the synth and copy it with its three files:
   ```sh
   mvn package
   ```
   ```sh
   ssh pi@synthpi.local mkdir -p synthpi-setup
   ```
   ```sh
   scp target/SynthPi-1.0.0-SNAPSHOT-boxed.jar raspi/files/synthpi.service raspi/files/synthpi.default raspi/files/synthpi-rt pi@synthpi.local:synthpi-setup/
   ```
2. On the Pi (`ssh pi@synthpi.local`), install Java and the files:
   ```sh
   sudo apt update && sudo apt install --no-install-recommends openjdk-21-jre-headless alsa-utils
   ```
   ```sh
   cd ~/synthpi-setup
   sudo install -D -m 644 SynthPi-1.0.0-SNAPSHOT-boxed.jar /opt/synthpi/SynthPi.jar
   sudo install -m 755 synthpi-rt /usr/local/bin/synthpi-rt
   sudo install -m 644 synthpi.default /etc/default/synthpi
   sudo install -m 644 synthpi.service /etc/systemd/system/synthpi.service
   ```
3. Take out the options for the display:
   ```sh
   sudo sed -i 's/^SYNTHPI_OPTS=.*/SYNTHPI_OPTS=""/' /etc/default/synthpi
   ```
4. If your user isn't `pi`, put its name into the service:
   ```sh
   sudo sed -i "s/^User=pi/User=$USER/; s#/home/pi#$HOME#" /etc/systemd/system/synthpi.service
   ```
5. Start it, now and at every boot:
   ```sh
   sudo systemctl daemon-reload && sudo systemctl enable --now synthpi
   ```

Open `http://synthpi.local:31415/` in a browser, or `http://synthpi.local:31415/fader.html` on a small tablet. The first start warms up for a while and shows its progress. Then:

- **Sound:** pick your card in Settings → Sound → Output Device. If it isn't there, check that `aplay -l` lists it.
- **MIDI:** plug a USB keyboard into the Pi and play. A new one is on, on all channels; Settings → MIDI Inputs switches it off or picks a channel.
- **Switch off** with `sudo poweroff` before you pull the plug: the synth stores its last sound then.

**Update:** build and copy the jar as in step 1, then on the Pi:

```sh
sudo install -m 644 ~/synthpi-setup/SynthPi-1.0.0-SNAPSHOT-boxed.jar /opt/synthpi/SynthPi.jar && sudo systemctl restart synthpi
```

These steps were tried in a clean Debian 13 (arm64) system, but not yet on a Pi without the display.

## Touch UI

`fader.html` shows one page per section (OSC, FLT, AMP, FX, MOD, MTX) with large vertical faders.
- A drag moves a fader relative to its current value, so a touch never makes it jump.
- A double tap resets a bipolar fader to the centre.
- `?kiosk` hides the mouse pointer, adds an on-screen keyboard for names and passwords, and keeps the backlight on while you touch the screen.

The desktop page `index.html` works from any browser at `http://synthpi.local:31415/`.

## Day-to-day

```sh
raspi/deploy.sh                                  # touchscreen setup: rebuild, copy the jar, restart synth and kiosk
ssh pi@synthpi.local journalctl -u synthpi -f    # synth log
ssh pi@synthpi.local journalctl -u synthpi-kiosk -f
```

Patches, samples and settings are in `~/synthpi/` on the Pi. Settings → Backup saves the patches and samples to your computer.

## Network MIDI from the Mac (RTP-MIDI)

Optional, for both ways. Install once from the Mac:

```sh
rsync -a --exclude legacy-backup raspi/ pi@synthpi.local:synthpi-setup/
ssh -t pi@synthpi.local 'sudo ~/synthpi-setup/setup-rtpmidi.sh'
```

Without the touchscreen setup, the Pi's own audio may hold sound card number 1, which the script needs: if `aplay -l` shows a `card 1`, set `dtparam=audio=off` and `dtoverlay=vc4-kms-v3d,noaudio` in `/boot/firmware/config.txt` (replacing the lines there) and reboot first.

Then on the Mac, open Audio MIDI Setup → Window → Show MIDI Studio → Network:
1. Under My Sessions, create a session and enable it.
2. Select **synthpi** under Sessions and Directories and click Connect.
3. Play into that session (e.g. "RTP Session 1") from any app.

The Mac never reconnects by itself, so after a Pi reboot you'd have to click Connect again. To have the Pi connect instead:
1. On the Mac, in the same Network window, set "Who may connect to me" to **Anyone**.
2. On the Pi, add the Mac's name to `/etc/default/synthpi`, then restart rtpmidid:
   ```sh
   SYNTHPI_RTPMIDI_CONNECT="MyMac.local"
   ```
   ```sh
   sudo systemctl restart rtpmidid
   ```

The Pi then connects to the Mac whenever both are up, and retries every 30 s while the Mac is asleep or off. Don't also click Connect on the Mac: two sessions would play every note twice.

How it works:
- `rtpmidid` (installed from its GitHub release, with config `files/rtpmidid.ini`) announces the Pi as `synthpi` and creates one ALSA sequencer port per connection.
- Java on Linux only sees raw MIDI devices, so `snd-virmidi` (card 1) provides one. The synth listens on `VirMIDI [hw:1,0,0]`, which `setup-rtpmidi.sh` switches on in its settings.
- `synthpi-midi-bridge.service` links every rtpmidid connection port to the VirMIDI port. It also watches the sessions through rtpmidid's control socket and sends All Notes Off (CC 123, all channels) when one ends, since rtpmidid sends nothing then. `deploy.sh` updates the script.
- rtpmidid 26.01 doesn't really recover lost packets: it ignores RTP sequence numbers, and its recovery-journal note-offs go to the wrong note. A note-off lost while the session stays up still hangs: use the Panic button (top bar), or fix the network (Mac AWDL off / Ethernet).
- Automatic export and discovery in rtpmidid are off on purpose, because a second path would play every note twice.

Logs:
```sh
ssh pi@synthpi.local 'journalctl -u synthpi-midi-bridge -u rtpmidid -f'
```

## MK2 patches

The old install ran the `MK2` branch, whose parameter layout differs from master. `tools/convert_mk2_patches.py` maps every MK2 parameter onto master's VA engine. The script's docstring lists what can't be carried over.

```sh
python3 raspi/tools/convert_mk2_patches.py raspi/legacy-backup/home-synthpi/mk2-user-patches.json > /tmp/mk2-converted.json
ssh pi@synthpi.local 'mkdir -p ~/synthpi && sudo systemctl stop synthpi'
scp /tmp/mk2-converted.json pi@synthpi.local:synthpi/user-patches.json   # only on a fresh Pi: replaces the file
ssh pi@synthpi.local sudo systemctl start synthpi
```

To add the patches to an existing `user-patches.json`, use `--merge <file>` instead. It skips patches whose names already exist.

## Things to verify on first boot

For the touchscreen setup:

- `aplay -l` shows only `sndrpihifiberry`, and `speaker-test -c2 -t sine` plays.
- Display orientation and touch match. If touch is mirrored, edit `invx,invy` in `/boot/firmware/config.txt`.
- `vcgencmd get_throttled` reports `0x0`. Anything else means under-voltage, so use a better PSU.
- Audio dropouts: pick a larger Buffer Size in Settings → Sound.
- Memory: run `free -h` with the browser and the synth both running.

## Network connections

This is about the touchscreen setup; without it the Pi's network stays as Raspberry Pi OS made it.

`setup.sh` turns NetworkManager's netplan connections (`/etc/netplan/90-NM-*.yaml`) into plain keyfiles in `/etc/NetworkManager/system-connections/`. With netplan, NetworkManager regenerated the YAML and reloaded systemd four times per boot (about 26 s for NetworkManager to start on the Pi 3B). The YAML is backed up to `/var/backups/synthpi-netplan`. On the next boot, `synthpi-netplan-check` restores it and reboots if the network doesn't come up within 3 minutes.

NetworkManager still ran `netplan generate` (plus a systemd reload) once per start, even with no YAML left. It waited about 8 s for that. A drop-in (`files/synthpi-nm-netplan.conf`) puts its own `netplan` first in NetworkManager's `PATH`. That wrapper skips `generate` while `/etc/netplan` holds no YAML and runs the real netplan otherwise.

`nmcli device wifi connect …` stores new networks as netplan YAML again. Run `setup.sh` again afterwards to convert them.

The simpler way to add a network is on the touchscreen: Settings → Wi-Fi → Change …. It lists the networks in reach and the saved ones (with Forget), and Other Network takes a hidden one by name. Passwords are typed on the on-screen keyboard; #+= gives every symbol, and ⇧ is a caps lock there. A root helper (`files/synthpi-wifi`, installed to `/usr/local/lib/synthpi/` with its own sudoers entry, `092_synthpi_wifi`) writes the keyfile itself, so no netplan YAML comes back. If the new network doesn't come up within ~40 s, the helper removes it again and the Pi goes back to the network it had. Only the Pi's own screen can change the network: other browsers see which network the Pi is on, nothing more. The synth logs each join and forget (`journalctl -u synthpi`), never the password.

`legacy-backup/` (git-ignored) holds the files copied from the old Jessie install.

Planned: MIDI back to the Mac and easy updates, see [ROADMAP.md](ROADMAP.md).
