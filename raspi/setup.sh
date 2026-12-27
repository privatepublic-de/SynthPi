#!/bin/bash
# One-time setup of a fresh Raspberry Pi OS Lite (64-bit) for SynthPi.
# Run ON THE PI from the copied raspi/ folder:  sudo ./setup.sh
# Safe to re-run. Reboot afterwards.
set -euo pipefail

[ "$(id -u)" = 0 ] || { echo "run with sudo"; exit 1; }
HERE="$(cd "$(dirname "$0")" && pwd)"
F="$HERE/files"
SYNTH_USER="${SUDO_USER:-pi}"
BOOT=/boot/firmware; [ -d "$BOOT" ] || BOOT=/boot

[ "$(dpkg --print-architecture)" = arm64 ] || { echo "expected a 64-bit (arm64) OS"; exit 1; }
. /etc/os-release; echo "OS: $PRETTY_NAME"

echo "== packages"
apt-get update
apt-get install -y --no-install-recommends cage wlr-randr curl alsa-utils fonts-dejavu-core fonts-dejavu-extra
# cog (WPE WebKit) is the kiosk browser; Chromium stays as the fallback
# (SYNTHPI_BROWSER=chromium in /etc/default/synthpi, or if cog fails to start).
apt-get install -y --no-install-recommends cog
apt-get install -y --no-install-recommends chromium || apt-get install -y --no-install-recommends chromium-browser

echo "== boot splash (Plymouth) and kiosk loading page"
apt-get install -y --no-install-recommends plymouth imv
install -d /usr/share/plymouth/themes/synthpi
install -m 644 "$F/splash/synthpi.plymouth" "$F/splash/synthpi.script" "$F/splash/splash-800x480.png" /usr/share/plymouth/themes/synthpi/
install -d -o "$SYNTH_USER" -g "$SYNTH_USER" /opt/synthpi/splash
install -m 644 -o "$SYNTH_USER" -g "$SYNTH_USER" "$F/splash/splash.html" "$F/splash/logo.png" "$F/splash/splash-800x480.png" /opt/synthpi/splash/
# The whole DSI display chain into the initramfs, so vc4 comes up there and
# Plymouth draws ~4 s after kernel start. Without tc358762 (DSI bridge) and
# i2c-mux-pinctrl (the panel's I2C bus) the panel probe deferred until udev
# ran on the root fs: vc4 bound at ~14.6 s, ~15 s of black screen before the logo.
for m in i2c-bcm2835 i2c-mux i2c-mux-pinctrl rpi-panel-attiny-regulator tc358762 panel-simple vc4; do
  grep -qx "$m" /etc/initramfs-tools/modules || echo "$m" >> /etc/initramfs-tools/modules
done
plymouth-set-default-theme synthpi
# Rebuild for the running kernel: a plain "-u" picked the newest installed
# kernel (the Pi 5 one, -2712) and left the Pi 3's initramfs8 unchanged.
update-initramfs -u -k "$(uname -r)"

echo "== java 21"
# (grep without -q: with pipefail, -q closing the pipe early fails the pipeline)
if java -version 2>&1 | grep -E 'version "(2[1-9]|[3-9][0-9])' >/dev/null; then
  echo "java already present"
elif apt-cache policy openjdk-21-jre-headless | grep 'Candidate: [0-9]' >/dev/null; then
  apt-get install -y --no-install-recommends openjdk-21-jre-headless
else
  echo "openjdk-21 not in apt for $VERSION_CODENAME, installing Temurin 21 JRE to /opt/jre21"
  tmp=$(mktemp -d)
  curl -fL -o "$tmp/jre.tgz" "https://api.adoptium.net/v3/binary/latest/21/ga/linux/aarch64/jre/hotspot/normal/eclipse"
  rm -rf /opt/jre21 && mkdir -p /opt/jre21
  tar -xzf "$tmp/jre.tgz" -C /opt/jre21 --strip-components=1
  ln -sf /opt/jre21/bin/java /usr/local/bin/java
  rm -rf "$tmp"
fi
java -version

echo "== journald: no broadcasts onto the kiosk's tty; keep logs across reboots"
# Raspberry Pi OS keeps the journal in RAM only (Storage=volatile), so after
# a hang and power cycle the cause is gone. Persistent, capped at 32 MB.
mkdir -p /etc/systemd/journald.conf.d
printf '[Journal]\nForwardToWall=no\n' > /etc/systemd/journald.conf.d/synthpi.conf
printf '[Journal]\nStorage=persistent\nSystemMaxUse=32M\n' > /etc/systemd/journald.conf.d/zz-synthpi-persistent.conf
mkdir -p /var/log/journal

echo "== WiFi power saving off (network MIDI timing)"
# The Pi's WiFi chip sleeps between beacons by default: pings jitter up to
# ~100 ms and packets get lost — late notes and stuck notes over RTP-MIDI.
mkdir -p /etc/NetworkManager/conf.d
printf '[connection]\nwifi.powersave = 2\n' > /etc/NetworkManager/conf.d/synthpi-wifi-powersave.conf
iw dev wlan0 set power_save off 2>/dev/null || true

echo "== synthpi.local: announced over IPv4 only"
# When the Wi-Fi got its IPv6 addresses during the boot, avahi announced itself
# again, took its own name for another device's and was synthpi-2.local until
# the next restart (2026-12-27).
if [ -f /etc/avahi/avahi-daemon.conf ]; then
  # the second: else it still announces the IPv6 addresses, over IPv4
  sed -i -E -e 's/^#?use-ipv6=.*/use-ipv6=no/' -e 's/^#?publish-aaaa-on-ipv4=.*/publish-aaaa-on-ipv4=no/' /etc/avahi/avahi-daemon.conf
fi

echo "== network: NetworkManager keyfiles instead of netplan"
# Raspberry Pi OS stores NetworkManager's connections as netplan YAML
# (/etc/netplan/90-NM-*.yaml). At every start, Raspberry Pi's NetworkManager
# patch (1.52.1-1+rpt4, "synchronization with netplan") deletes and rewrites
# them, and each write runs "netplan generate" plus a full systemd
# daemon-reload (~4 s of PID 1 on the Pi 3B), four times per boot: NetworkManager needed ~26 s to
# start, Wi-Fi came up ~45 s after power-on, and the reloads competed with
# the JVM warm-up and the kiosk browser. Native keyfiles in
# /etc/NetworkManager/system-connections avoid all of that.
# Converted from what netplan generated for NetworkManager (same UUIDs, Wi-Fi
# password included); the YAML is backed up to /var/backups/synthpi-netplan.
# Safety net for the first boot afterwards: synthpi-netplan-check puts the
# YAML back and reboots if the network doesn't come up.
# Note: "nmcli connection add" / "nmcli device wifi connect" store new
# connections as netplan YAML again; re-run setup.sh after adding a network
# that way. Settings' Wi-Fi (synthpi-wifi, below) writes keyfiles itself.
install -m 755 "$F/synthpi-netplan-check" /usr/local/bin/synthpi-netplan-check
install -m 644 "$F/synthpi-netplan-check.service" /etc/systemd/system/synthpi-netplan-check.service
if ls /etc/netplan/90-NM-*.yaml >/dev/null 2>&1; then
  RUNC=/run/NetworkManager/system-connections
  KEYD=/etc/NetworkManager/system-connections
  ok=1
  for f in "$RUNC"/netplan-*.nmconnection; do
    [ -f "$f" ] || { echo "   no netplan connections in $RUNC, leaving netplan in place"; ok=0; break; }
    # A secured Wi-Fi connection must carry its password, or we'd lose the network.
    if grep -q '^\[wifi-security\]' "$f" && ! grep -q '^psk=' "$f"; then
      echo "   $f has no psk, leaving netplan in place"; ok=0
    fi
  done
  if [ $ok = 1 ]; then
    BK=/var/backups/synthpi-netplan
    mkdir -p "$BK" && chmod 700 "$BK"
    cp -a /etc/netplan/90-NM-*.yaml "$BK/"
    # safety net first, the YAML goes last (set -e stops before that on errors)
    systemctl enable synthpi-netplan-check.service
    : > "$BK/created-keyfiles"
    for f in "$RUNC"/netplan-*.nmconnection; do
      name=$(basename "$f" .nmconnection); name=${name#netplan-}
      dst="$KEYD/$name.nmconnection"
      sed -e "s/^id=netplan-/id=/" "$f" > "$dst"
      chmod 600 "$dst"
      echo "$dst" >> "$BK/created-keyfiles"
      echo "   $(basename "$f") -> $dst"
    done
    rm -f /etc/netplan/90-NM-*.yaml
    echo "   done; takes effect at the next boot"
  fi
fi
# Even without netplan connections, NetworkManager runs "netplan generate"
# (+ daemon-reload) at every start and waits ~8 s for it. Its own netplan in
# PATH skips that while /etc/netplan has no YAML (files/synthpi-nm-netplan).
install -d /usr/local/lib/synthpi/nm-bin
install -m 755 "$F/synthpi-nm-netplan" /usr/local/lib/synthpi/nm-bin/netplan
install -d /etc/systemd/system/NetworkManager.service.d
install -m 644 "$F/synthpi-nm-netplan.conf" /etc/systemd/system/NetworkManager.service.d/synthpi-nm-netplan.conf

echo "== Wi-Fi from Settings (the Pi's own screen; comm/web/WifiHttp.java)"
# A root helper that scans, joins (writing a keyfile itself, not netplan
# YAML) and forgets networks; the synth may run it and nothing else as root.
install -d /usr/local/lib/synthpi
install -m 755 -o root -g root "$F/synthpi-wifi" /usr/local/lib/synthpi/synthpi-wifi
cat > /etc/sudoers.d/092_synthpi_wifi <<EOF
$SYNTH_USER ALL=(root) NOPASSWD: /usr/local/lib/synthpi/synthpi-wifi
EOF
chmod 440 /etc/sudoers.d/092_synthpi_wifi
visudo -cf /etc/sudoers.d/092_synthpi_wifi

echo "== cloud-init: only needed for the Imager's first boot"
[ -d /etc/cloud ] && touch /etc/cloud/cloud-init.disabled

echo "== trim services that compete with the audio thread"
for s in bluetooth hciuart ModemManager triggerhappy apt-daily.timer apt-daily-upgrade.timer man-db.timer; do
  systemctl disable --now "$s" 2>/dev/null || true
done

echo "== boot config ($BOOT)"
CFG="$BOOT/config.txt"
if grep -q 'SynthPi begin' "$CFG" && ! grep -q '^avoid_warnings=' "$CFG"; then
  sed -i 's/^# --- SynthPi end ---/avoid_warnings=1\n# --- SynthPi end ---/' "$CFG"   # older installs
fi
# older installs: 384 MB CMA (see config.txt.synthpi)
sed -i 's/^dtoverlay=vc4-kms-v3d,noaudio$/dtoverlay=vc4-kms-v3d,noaudio,cma-384/' "$CFG"
if ! grep -q 'SynthPi begin' "$CFG"; then
  cp "$CFG" "$CFG.pre-synthpi"
  # disable stock lines that conflict with ours
  sed -i -E 's/^(dtparam=audio=on|dtoverlay=vc4-kms-v3d$|display_auto_detect=1)/#&  # disabled by SynthPi/' "$CFG"
  printf '\n[all]\n' >> "$CFG"
  cat "$F/config.txt.synthpi" >> "$CFG"
fi
CMD="$BOOT/cmdline.txt"
# Keep the screen free of text: kernel and systemd messages go to tty3
# (invisible; logs are in the journal), no systemd status lines.
if ! grep -q 'systemd.show_status=false' "$CMD"; then
  sed -i -e 's/console=tty1/console=tty3/' \
         -e 's/$/ systemd.show_status=false rd.systemd.show_status=false udev.log_level=3 rd.udev.log_level=3/' "$CMD"
fi
# No text console on the panel at all (fbcon mapped to a non-existent
# framebuffer): Plymouth and cage draw via DRM and don't need it, and it keeps
# stray messages (e.g. under-voltage, released by Plymouth on hand-over to the
# kiosk) off the screen. Diagnose over SSH / journalctl instead.
if ! grep -q 'fbcon=map:9' "$CMD"; then
  sed -i -e 's/$/ fbcon=map:9/' "$CMD"
fi
if ! grep -q 'plymouth.ignore-serial-consoles' "$CMD"; then
  sed -i -e 's/$/ splash plymouth.ignore-serial-consoles/' "$CMD"
fi
if ! grep -q 'video=DSI-1' "$CMD"; then
  cp "$CMD" "$CMD.pre-synthpi"
  sed -i -e 's/$/ video=DSI-1:800x480@60 consoleblank=0 quiet loglevel=3 logo.nologo vt.global_cursor_default=0/' "$CMD"
fi
# No kernel display rotation (older installs had video=DSI-1:...,rotate=180):
# it rotates the display plane only when the kernel's fbdev restores the
# console, and cage inherits whatever the plane was last set to, so the UI
# came up upside down or not depending on the boot. The compositor rotates
# instead (synthpi-browser, wlr-randr); Plymouth rotates its image itself.
sed -i -e 's/\(video=DSI-1:[^ ]*\),rotate=180/\1/' "$CMD"

echo "== audio"
install -m 644 "$F/asound.conf" /etc/asound.conf
# HiFiBerry DAC+ (PCM512x): de-emphasis (a treble cut for pre-emphasised
# CDs) is on by default; switch it off and keep the 0 dB digital volume.
# alsactl store makes alsa-restore apply this at every boot.
if amixer -c sndrpihifiberry sget Deemphasis >/dev/null 2>&1; then
  amixer -q -c sndrpihifiberry sset Deemphasis off
  amixer -q -c sndrpihifiberry sset Digital 100%
  alsactl store
fi
usermod -aG audio,video,render,input "$SYNTH_USER"
cat > /etc/security/limits.d/90-synthpi.conf <<EOF
@audio - rtprio 95
@audio - memlock unlimited
EOF

echo "== backlight: off at boot until the UI is drawn, writable by group video"
install -m 644 "$F/90-synthpi-backlight.rules" /etc/udev/rules.d/90-synthpi-backlight.rules
# systemd-backlight would restore the last saved brightness at boot and undo
# the rule above; the synth manages the backlight instead.
systemctl mask systemd-backlight@.service

# The kiosk's PAM session waits for the user manager, which waits for
# systemd-user-sessions, which waits for network.target. NetworkManager only
# gets there after ~35 s on the Pi 3B (it runs the netplan generator several
# times), which held the touchscreen UI back by ~25 s. The network ordering
# only matters for remote/NFS logins at shutdown, so drop it.
sed -e '/^After=/s/ network\.target//' \
  /usr/lib/systemd/system/systemd-user-sessions.service \
  > /etc/systemd/system/systemd-user-sessions.service
systemctl daemon-reload

echo "== synthpi files"
install -d -o "$SYNTH_USER" -g "$SYNTH_USER" /opt/synthpi
[ -f /etc/default/synthpi ] || install -m 644 "$F/synthpi.default" /etc/default/synthpi
install -m 755 -o "$SYNTH_USER" -g "$SYNTH_USER" "$F/synthpi-browser" /opt/synthpi/synthpi-browser
rm -rf /opt/synthpi/cursors && cp -r "$F/cursors" /opt/synthpi/cursors && chown -R "$SYNTH_USER:$SYNTH_USER" /opt/synthpi/cursors
install -m 755 "$F/synthpi-rt" /usr/local/bin/synthpi-rt
install -m 755 "$F/synthpi-plymouth-handoff" /usr/local/bin/synthpi-plymouth-handoff
install -m 644 "$F/pam-cage" /etc/pam.d/cage
sed "s/^User=pi/User=$SYNTH_USER/" "$F/synthpi.service" > /etc/systemd/system/synthpi.service
sed "s/^User=pi/User=$SYNTH_USER/" "$F/synthpi-kiosk.service" > /etc/systemd/system/synthpi-kiosk.service
sed -i "s#WorkingDirectory=/home/pi#WorkingDirectory=/home/$SYNTH_USER#" /etc/systemd/system/synthpi.service

# deploy.sh restarts the services over non-interactive ssh
cat > /etc/sudoers.d/090_synthpi <<EOF
$SYNTH_USER ALL=(root) NOPASSWD: /usr/bin/systemctl start synthpi.service, /usr/bin/systemctl stop synthpi.service, /usr/bin/systemctl restart synthpi.service, /usr/bin/systemctl start synthpi-kiosk.service, /usr/bin/systemctl stop synthpi-kiosk.service, /usr/bin/systemctl restart synthpi-kiosk.service, /usr/bin/systemctl poweroff, /usr/bin/systemctl reboot
EOF
chmod 440 /etc/sudoers.d/090_synthpi
visudo -cf /etc/sudoers.d/090_synthpi

systemctl daemon-reload
systemctl set-default graphical.target
systemctl disable getty@tty1.service 2>/dev/null || true
systemctl enable synthpi.service synthpi-kiosk.service

[ -f /opt/synthpi/SynthPi.jar ] || echo "NOTE: no /opt/synthpi/SynthPi.jar yet — run raspi/deploy.sh from the Mac."
echo "Done. Reboot: sudo reboot"
