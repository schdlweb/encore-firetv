#!/bin/bash
# Installs (or updates) Encore on a Fire TV over Wi-Fi.
#   ./install.sh 192.168.1.50            install the APK
#   ./install.sh 192.168.1.50 "https://…/manifest.json"   …and send the manifest URL to it
set -e
cd "$(dirname "$0")"
source ./env.sh
IP="${1:?Usage: ./install.sh <fire-tv-ip> [manifest-url]}"
[ -f build/Encore-FireTV.apk ] || ./build.sh
adb connect "$IP:5555"
echo "If the TV shows 'Allow USB debugging?', choose Allow (tick 'Always allow'), then press Enter here."
read -r
adb -s "$IP:5555" install -r build/Encore-FireTV.apk
# Compile the whole app ahead of time: sideloaded apps otherwise start out interpreted, which
# makes the first sessions noticeably choppier on a Fire TV stick.
echo "Optimizing for this Fire TV (about a minute)…"
adb -s "$IP:5555" shell cmd package compile -m speed -f app.encore.tv >/dev/null
if [ -n "$2" ]; then
  adb -s "$IP:5555" shell am start -n app.encore.tv/.MainActivity --es manifest "'$2'"
else
  adb -s "$IP:5555" shell am start -n app.encore.tv/.MainActivity
fi
echo "Done. Encore is in Apps (Settings → Applications → Manage Installed Applications, or the Apps row)."
