#!/usr/bin/env bash
# Experimental test installer. Only use a fresh app image built from source.
# No sudo, system package changes, or access to existing Nuvio profile.
set -euo pipefail
case "$(uname -m)" in aarch64|arm64) ;; *) echo "ARM64 Linux required." >&2; exit 2;; esac
source_dir="$(realpath "${1:?Usage: install-frame-alpha.sh /path/to/fresh/Nuvio}")"
test -x "$source_dir/bin/Nuvio"
test -f "$source_dir/lib/app/Nuvio.cfg"
flatpak info org.gnome.Platform//51 >/dev/null
mpv="$(flatpak info --show-location io.mpv.Mpv)"
test -d "$mpv/files/lib"
app="$HOME/.local/share/nuvio-frame-alpha"
state="$HOME/.local/state/nuvio-frame-alpha"
launcher="$HOME/.local/bin/nuvio-frame-alpha"
desktop="$HOME/.local/share/applications/nuvio-frame-alpha.desktop"
for target in "$app" "$launcher" "$desktop" "$state"; do
  if [[ -e "$target" || -L "$target" ]]; then
    echo "Refusing to overwrite existing target: $target" >&2; exit 3
  fi
done
mkdir -p "$(dirname "$app")" "$(dirname "$launcher")" "$(dirname "$desktop")"
stage="$(mktemp -d "$(dirname "$app")/.nuvio-frame-alpha.XXXXXX")"
trap 'rm -rf -- "$stage"' EXIT
cp -a "$source_dir/." "$stage/"
mkdir -p "$stage/runtime-mpv"
cp -a "$mpv/files/lib/." "$stage/runtime-mpv/"
find "$stage/runtime-mpv" -name libmpv.so.2 -print -quit | grep -q .
mv -T -- "$stage" "$app"
mkdir -p -m 700 "$state"
mkdir -p -m 700 "$state/config" "$state/cache" "$state/java-prefs"
cat > "$launcher" <<'LAUNCH'
#!/usr/bin/env bash
set -euo pipefail
app="$HOME/.local/share/nuvio-frame-alpha"
state="$HOME/.local/state/nuvio-frame-alpha"
# Frame shelf X11 compatibility workaround; opt-in alpha launcher only.
case "${DISPLAY:-}" in
  :0|:0.0) export _JAVA_AWT_WM_NONREPARENTING=1 ;;
esac
exec flatpak run --app-path="$app" \
  --socket=x11 --socket=pulseaudio --share=ipc --share=network --device=dri \
  --filesystem="$state:rw" \
  --env="XDG_CONFIG_HOME=$state/config" --env="XDG_CACHE_HOME=$state/cache" \
  --env="JAVA_TOOL_OPTIONS=-Dskiko.renderApi=OPENGL -Djava.util.prefs.userRoot=$state/java-prefs" \
  --env=ENABLE_GAMESCOPE_WSI=0 --env=SKIKO_RENDER_API=OPENGL \
  --env=LD_LIBRARY_PATH=/app/runtime-mpv:/app/runtime-mpv/aarch64-linux-gnu \
  --command=/app/bin/Nuvio org.gnome.Platform//51 "$@"
LAUNCH
chmod 755 "$launcher"
printf '[Desktop Entry]\nType=Application\nName=Nuvio (Frame Alpha)\nExec="%s"\nIcon=applications-multimedia\nTerminal=false\nCategories=AudioVideo;Video;Player;\n' "$launcher" > "$desktop"
echo "Installed experimental launcher. Open Nuvio (Frame Alpha) from the Frame app shelf or desktop."
echo "State is under a separate user-local directory; login persistence still needs validation."
