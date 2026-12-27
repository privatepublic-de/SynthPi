#!/bin/bash
# Build on the Mac and deploy to the Pi.
#   raspi/deploy.sh            build jar, copy, restart synth (+ kiosk reload)
#   raspi/deploy.sh --setup    also copy raspi/ to the Pi and run setup.sh
#   raspi/deploy.sh --nobuild  skip mvn package
set -euo pipefail
# SYNTHPI_HOST, else the first of these that answers: the name the Pi announces
# itself, then the one a Fritz!Box gives it
HOST="${SYNTHPI_HOST:-}"
if [ -z "$HOST" ]; then
  for h in synthpi.local synthpi.fritz.box; do
    if nc -z -w 3 "$h" 22 2>/dev/null; then HOST="pi@$h"; break; fi
  done
  [ -n "$HOST" ] || { echo "No Pi at synthpi.local or synthpi.fritz.box. Name it: SYNTHPI_HOST=pi@<address> raspi/deploy.sh"; exit 1; }
  echo "Pi: $HOST"
fi
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SETUP=0; BUILD=1
for a in "$@"; do
  case "$a" in --setup) SETUP=1 ;; --nobuild) BUILD=0 ;; *) echo "unknown option $a"; exit 1 ;; esac
done

if [ $SETUP = 1 ]; then
  rsync -a --delete --exclude legacy-backup "$ROOT/raspi/" "$HOST:synthpi-setup/"
  ssh -t "$HOST" 'sudo ~/synthpi-setup/setup.sh'
fi

if [ $BUILD = 1 ]; then (cd "$ROOT" && mvn -q package); fi
JAR="$ROOT/target/SynthPi-1.0.0-SNAPSHOT-boxed.jar"
# Stop browser and synth first: the transfer then runs on an idle Pi, and the
# restarts below happen one after the other (no under-voltage seen this way).
ssh "$HOST" 'sudo systemctl stop synthpi-kiosk.service; sudo systemctl stop synthpi.service; true'
scp "$JAR" "$HOST:/opt/synthpi/SynthPi.jar.new"
# kiosk launcher and loading page (pi-owned, no sudo needed)
# (via .new + mv: overwriting the script in place breaks a running shell)
scp -q "$ROOT/raspi/files/synthpi-browser" "$HOST:/opt/synthpi/synthpi-browser.new"
# network MIDI bridge + session watchdog (only where setup-rtpmidi.sh installed it)
ssh "$HOST" 'test -x /opt/synthpi/synthpi-midi-bridge' &&
  scp -q "$ROOT/raspi/files/synthpi-midi-bridge" "$HOST:/opt/synthpi/synthpi-midi-bridge.new" &&
  ssh "$HOST" 'chmod 755 /opt/synthpi/synthpi-midi-bridge.new &&
    mv /opt/synthpi/synthpi-midi-bridge.new /opt/synthpi/synthpi-midi-bridge &&
    sudo systemctl restart synthpi-midi-bridge.service' || true
scp -q "$ROOT/raspi/files/splash/splash.html" "$ROOT/raspi/files/splash/logo.png" "$ROOT/raspi/files/splash/splash-800x480.png" "$HOST:/opt/synthpi/splash/" 2>/dev/null || true
# sync: the Pi 3B can brown out under the restart load; an unsynced rename
# left a corrupt SynthPi.jar after such a crash. Restart the synth first and
# the browser only once the synth runs: starting both at once (JVM warm-up on
# all cores + cog) is the biggest load peak and dipped into under-voltage.
ssh "$HOST" 'sync /opt/synthpi/SynthPi.jar.new /opt/synthpi/synthpi-browser.new &&
  mv /opt/synthpi/SynthPi.jar.new /opt/synthpi/SynthPi.jar &&
  mv /opt/synthpi/synthpi-browser.new /opt/synthpi/synthpi-browser &&
  sync /opt/synthpi &&
  S=$(date "+%Y-%m-%d %H:%M:%S") &&
  sudo systemctl restart synthpi.service &&
  timeout 90 sh -c "until journalctl -u synthpi --since \"$S\" -o cat --no-pager | grep -q \"up and running\"; do sleep 1; done" ;
  sudo systemctl restart synthpi-kiosk.service &&
  systemctl --no-pager --lines=3 status synthpi.service'
