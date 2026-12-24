#!/usr/bin/env bash
# Candidate native ARM64 build; run on a dedicated Linux builder, not SteamOS.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="$(realpath "${1:?Usage: build-arm64.sh /path/to/NuvioDesktop}")"
case "$(uname -m)" in aarch64|arm64) ;; *) echo "Native Linux ARM64 builder required." >&2; exit 2;; esac
cd "$src"
test "$(git rev-parse HEAD)" = 1d282e566d35438e20906bf5e71ac8cabef03797 || { echo "Incorrect source revision." >&2; exit 2; }
for p in mpv webkit2gtk-4.1 gtk+-3.0 x11 xcomposite xext gstreamer-1.0 gstreamer-app-1.0 gstreamer-video-1.0; do
  pkg-config --exists "$p" || { echo "Missing $p" >&2; exit 3; }
done
java -version
if git apply --check "$here/gradle-arm64.patch"; then
  git apply "$here/gradle-arm64.patch"
elif ! git apply --reverse --check "$here/gradle-arm64.patch"; then
  echo "Patch does not match checkout." >&2; exit 4
fi
# Never overwrite local build settings.
[[ -e local.properties ]] || printf '# Local test build; no service credentials.\n' > local.properties
./gradlew :composeApp:createReleaseDistributable -Pcompose.desktop.packaging.checkJdkVendor=false --no-configuration-cache --no-daemon --max-workers=4
app="$src/composeApp/build/compose/binaries/main-release/app/Nuvio"
[[ ! -d "$app/Nuvio" ]] || app="$app/Nuvio"
test -x "$app/bin/Nuvio"
file "$app/bin/Nuvio" | grep -E 'ARM aarch64|ARM64'
file "$src/composeApp/build/native/linux/libplayer_bridge.so" | grep -E 'ARM aarch64|ARM64'
echo "Candidate app image: $app"
echo "Run the independent test checklist before distributing."
