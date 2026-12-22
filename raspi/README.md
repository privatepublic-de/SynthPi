# SynthPi on Raspberry Pi (standalone)

Runs on a Raspberry Pi 4B (eight voices) with a HiFiBerry DAC+ and the official 7" DSI touchscreen, mounted upside down. A Pi 3B works too, but heavy patches need fewer voices: set Polyphony to 6 in Settings.

The setup runs with no desktop environment:

- `synthpi.service`: the synth (`java -jar /opt/synthpi/SynthPi.jar -headless -disablebrowserstart`) at boot, with the CPU governor set to performance. `synthpi-rt` gives only the audio thread (`AudioServerRunner`) realtime scheduling (`SCHED_FIFO` 70); the rest of the JVM runs at nice −15.
- `synthpi-kiosk.service`: `cage` (a single-app Wayland compositor) on tty1 running the touch fader page `fader.html?kiosk` full-screen in `cog` (WPE WebKit, a lightweight embedded browser). Chromium is the fallback: set `SYNTHPI_BROWSER=chromium` in `/etc/default/synthpi`, and the launcher also switches to it if cog fails to start. It starts once the synth's web server answers.
- ALSA default device: the HiFiBerry (`files/asound.conf`). Onboard and HDMI audio are disabled.
- Tuning: `/etc/default/synthpi` holds the JVM heap, buffer size, the backlight dimming timeout (`-dimdisplay 900`, 15 minutes) and the kiosk URL.

## Touch UI

`fader.html` shows one page per section (OSC, FLT, AMP, FX, MOD, MTX) with large vertical faders.
- A drag moves a fader relative to its current value, so a touch never makes it jump.
- A double tap resets a bipolar fader to the centre.
- `?kiosk` hides the on-screen piano (on `index.html` too) and sends touch keep-alives for the backlight dimmer.

The desktop page `index.html` works from any browser at `http://synthpi.local:31415/`.

## Fresh install

1. **Raspberry Pi Imager**: choose *Raspberry Pi OS Lite (64-bit)*. Under OS customisation, set hostname `synthpi`, user `pi`, Wi-Fi, and SSH with public-key auth only, pasting `~/.ssh/id_ed25519.pub`.
2. Boot the Pi and wait until `ssh pi@synthpi.local` works.
3. From the Mac:
   ```sh
   raspi/deploy.sh --setup     # copies raspi/, runs setup.sh, builds and deploys the jar
   ssh pi@synthpi.local sudo reboot
   ```

## Day-to-day

```sh
raspi/deploy.sh                                  # rebuild, copy the jar, restart synth and kiosk
ssh pi@synthpi.local journalctl -u synthpi -f    # synth log
ssh pi@synthpi.local journalctl -u synthpi-kiosk -f
```

User data stays in `~/synthpi/` on the Pi, as on the Mac.

## Network MIDI from the Mac (RTP-MIDI)

Optional. Install once from the Mac:

```sh
rsync -a --exclude legacy-backup raspi/ pi@synthpi.local:synthpi-setup/
ssh -t pi@synthpi.local 'sudo ~/synthpi-setup/setup-rtpmidi.sh'
```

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

The old install ran the `MK2` branch, whose parameter layout differs from master. `tools/convert_mk2_patches.py` maps every MK2 parameter onto master's BLEP ("VA") oscillator mode. The script's docstring lists what can't be carried over.

```sh
python3 raspi/tools/convert_mk2_patches.py raspi/legacy-backup/home-synthpi/mk2-user-patches.json > /tmp/mk2-converted.json
ssh pi@synthpi.local 'mkdir -p ~/synthpi && sudo systemctl stop synthpi'
scp /tmp/mk2-converted.json pi@synthpi.local:synthpi/user-patches.json   # only on a fresh Pi: replaces the file
ssh pi@synthpi.local sudo systemctl start synthpi
```

To add the patches to an existing `user-patches.json`, use `--merge <file>` instead. It skips patches whose names already exist.

## Things to verify on first boot

- `aplay -l` shows only `sndrpihifiberry`, and `speaker-test -c2 -t sine` plays.
- Display orientation and touch match. If touch is mirrored, edit `invx,invy` in `/boot/firmware/config.txt`.
- `vcgencmd get_throttled` reports `0x0`. Anything else means under-voltage, so use a better PSU.
- Audio dropouts: raise or lower `-audiobuffersize` in `/etc/default/synthpi`.
- Memory: run `free -h` with the browser and the synth both running.

## Network connections

`setup.sh` turns NetworkManager's netplan connections (`/etc/netplan/90-NM-*.yaml`) into plain keyfiles in `/etc/NetworkManager/system-connections/`. With netplan, NetworkManager regenerated the YAML and reloaded systemd four times per boot (about 26 s for NetworkManager to start on the Pi 3B). The YAML is backed up to `/var/backups/synthpi-netplan`. On the next boot, `synthpi-netplan-check` restores it and reboots if the network doesn't come up within 3 minutes.

NetworkManager still ran `netplan generate` (plus a systemd reload) once per start, even with no YAML left. It waited about 8 s for that. A drop-in (`files/synthpi-nm-netplan.conf`) puts its own `netplan` first in NetworkManager's `PATH`. That wrapper skips `generate` while `/etc/netplan` holds no YAML and runs the real netplan otherwise.

`nmcli device wifi connect …` stores new networks as netplan YAML again. Run `setup.sh` again afterwards to convert them.

The simpler way to add a network is on the touchscreen: Settings → Wi-Fi → Change …. It lists the networks in reach and the saved ones (with Forget), and Other Network takes a hidden one by name. Passwords are typed on the on-screen keyboard; #+= gives every symbol, and ⇧ is a caps lock there. A root helper (`files/synthpi-wifi`, installed to `/usr/local/lib/synthpi/` with its own sudoers entry, `092_synthpi_wifi`) writes the keyfile itself, so no netplan YAML comes back. If the new network doesn't come up within ~40 s, the helper removes it again and the Pi goes back to the network it had. Only the Pi's own screen can change the network: other browsers see which network the Pi is on, nothing more. The synth logs each join and forget (`journalctl -u synthpi`), never the password.

`legacy-backup/` (git-ignored) holds the files copied from the old Jessie install.

Planned next features (network MIDI to the Mac, easy updates): see [ROADMAP.md](ROADMAP.md).
