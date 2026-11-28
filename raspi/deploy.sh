#!/bin/bash
# Build on the Mac and deploy to the Pi.
#   raspi/deploy.sh            build jar, copy, restart synth (+ kiosk reload)
#   raspi/deploy.sh --setup    also copy raspi/ to the Pi and run setup.sh
#   raspi/deploy.sh --nobuild  skip mvn package
set -euo pipefail
HOST="${SYNTHPI_HOST:-pi@synthpi.local}"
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
scp "$JAR" "$HOST:/opt/synthpi/SynthPi.jar.new"
# kiosk launcher and loading page (pi-owned, no sudo needed)
# (via .new + mv: overwriting the script in place breaks a running shell)
scp -q "$ROOT/raspi/files/synthpi-browser" "$HOST:/opt/synthpi/synthpi-browser.new"
scp -q "$ROOT/raspi/files/splash/splash.html" "$ROOT/raspi/files/splash/logo.png" "$ROOT/raspi/files/splash/splash-800x480.png" "$HOST:/opt/synthpi/splash/" 2>/dev/null || true
ssh "$HOST" 'mv /opt/synthpi/SynthPi.jar.new /opt/synthpi/SynthPi.jar &&
  mv /opt/synthpi/synthpi-browser.new /opt/synthpi/synthpi-browser &&
  sudo systemctl restart synthpi.service &&
  sudo systemctl restart synthpi-kiosk.service &&
  sleep 3 && systemctl --no-pager --lines=5 status synthpi.service'
