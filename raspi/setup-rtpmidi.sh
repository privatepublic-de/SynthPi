#!/bin/bash
# Optional: network MIDI (RTP-MIDI / AppleMIDI) so a Mac can play the SynthPi
# via Audio MIDI Setup -> MIDI Studio -> Network. Run ON THE PI after setup.sh:
#   sudo ./setup-rtpmidi.sh
# Safe to re-run.
#
# Java on Linux only sees raw MIDI devices, not ALSA sequencer ports, and
# rtpmidid only offers sequencer ports. snd-virmidi bridges the two: it is a
# raw MIDI device (visible to Java) and a sequencer port at the same time;
# synthpi-midi-bridge connects it to rtpmidid's port with aconnect.
set -euo pipefail

[ "$(id -u)" = 0 ] || { echo "run with sudo"; exit 1; }
HERE="$(cd "$(dirname "$0")" && pwd)"
F="$HERE/files"
SYNTH_USER="${SUDO_USER:-pi}"
RTPMIDID_VERSION=26.01
DEB="rtpmidid-debian-trixie-arm64-${RTPMIDID_VERSION}.deb"
URL="https://github.com/davidmoreno/rtpmidid/releases/download/v${RTPMIDID_VERSION}/${DEB}"

echo "== rtpmidid ${RTPMIDID_VERSION}"
if ! dpkg -s rtpmidid >/dev/null 2>&1; then
  tmp=$(mktemp -d)
  curl -fL -o "$tmp/$DEB" "$URL"
  apt-get install -y --no-install-recommends "$tmp/$DEB"
  rm -rf "$tmp"
fi
# our config (one announced endpoint, no auto-export/discovery), via drop-in
install -m 644 "$F/rtpmidid.ini" /etc/rtpmidid/synthpi.ini
# renders /run/rtpmidid/synthpi.ini (+ [connect_to] for SYNTHPI_RTPMIDI_CONNECT)
install -m 755 "$F/synthpi-rtpmidid-config" /usr/local/bin/synthpi-rtpmidid-config
mkdir -p /etc/systemd/system/rtpmidid.service.d
# Start only once avahi and the network are up: rtpmidid doesn't retry its
# Bonjour announcement, so an early start leaves "synthpi" invisible on the
# Mac (seen on the first reboot test).
cat > /etc/systemd/system/rtpmidid.service.d/synthpi.conf <<'EOF2'
[Unit]
After=avahi-daemon.service network-online.target
Wants=avahi-daemon.service network-online.target

[Service]
ExecStartPre=+/usr/local/bin/synthpi-rtpmidid-config
ExecStart=
ExecStart=/usr/bin/rtpmidid --ini=/run/rtpmidid/synthpi.ini
EOF2
systemctl daemon-reload
# The package installs rtpmidid as WantedBy=network.target. A target is
# ordered after what it pulls in, so together with our After=network-online
# that is an ordering cycle; systemd then drops the network wait at boot and
# rtpmidid announces too early again. Pull it in from multi-user.target.
systemctl disable rtpmidid 2>/dev/null || true
systemctl add-wants multi-user.target rtpmidid.service
systemctl restart rtpmidid

echo "== snd-virmidi (one raw MIDI device for Java)"
echo "snd-virmidi" > /etc/modules-load.d/synthpi-virmidi.conf
# index=1 pins the card number, so Java's port name "VirMIDI [hw:1,0,0]"
# (stored in the synth's settings) stays the same across boots. The
# HiFiBerry is addressed by name in asound.conf, so its number doesn't matter.
echo "options snd-virmidi midi_devs=1 index=1" > /etc/modprobe.d/synthpi-virmidi.conf
modprobe snd-virmidi midi_devs=1 index=1 || true

echo "== bridge service"
install -d -o "$SYNTH_USER" -g "$SYNTH_USER" /opt/synthpi
install -m 755 -o "$SYNTH_USER" -g "$SYNTH_USER" "$F/synthpi-midi-bridge" /opt/synthpi/synthpi-midi-bridge
sed "s/^User=pi/User=$SYNTH_USER/" "$F/synthpi-midi-bridge.service" > /etc/systemd/system/synthpi-midi-bridge.service
cat > /etc/sudoers.d/091_synthpi_midi <<EOF
$SYNTH_USER ALL=(root) NOPASSWD: /usr/bin/systemctl restart synthpi-midi-bridge.service, /usr/bin/systemctl restart rtpmidid.service
EOF
chmod 440 /etc/sudoers.d/091_synthpi_midi
visudo -cf /etc/sudoers.d/091_synthpi_midi
rm -f /etc/systemd/system/rtpmidid.service.wants/synthpi-midi-bridge.service
systemctl daemon-reload
systemctl enable synthpi-midi-bridge.service
systemctl restart synthpi-midi-bridge.service

echo "== enable the VirMIDI input in the synth's settings"
SETTINGS="/home/$SYNTH_USER/synthpi/settings.json"
if [ -f "$SETTINGS" ]; then
  systemctl stop synthpi.service
  python3 - "$SETTINGS" <<'EOF2'
import json, sys
p = sys.argv[1]; s = json.load(open(p))
ports = s.setdefault("midiports", [])
key = "VirMIDI [hw:1,0,0] [ALSA (http://www.alsa-project.org)]"
hit = [x for x in ports if x.get("key") == key]
if hit:
    hit[0]["enabled"] = True
else:
    ports.append({"key": key, "name": "VirMIDI [hw:1,0,0]", "vendor": "ALSA (http://www.alsa-project.org)",
                  "enabled": True, "available": True, "channel": 0})
json.dump(s, open(p, "w"), indent=2)
print("enabled", key)
EOF2
  systemctl start synthpi.service
else
  echo "no $SETTINGS yet: enable 'VirMIDI [hw:1,0,0]' in the synth's Settings once it has run"
fi

echo "== ALSA sequencer clients"
aconnect -l
echo "Done. On the Mac: Audio MIDI Setup -> Window -> Show MIDI Studio -> Network,"
echo "create/enable a session under My Sessions, select '$(hostname)' under"
echo "Sessions and Directories and click Connect."
