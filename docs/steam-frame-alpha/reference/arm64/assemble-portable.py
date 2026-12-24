"""Assemble development distribution by adapting verified source build.
No release signing or deployment. Native ARM libraries already built and tested.
"""
from pathlib import Path
import shutil, re, zipfile, struct, hashlib, json
base=Path(__file__).resolve().parent.parent
arm=base/'arm64'
src=base/'upstream/composeApp/build/compose/binaries/main-release/app/Nuvio'
out=arm/'Nuvio-Frame-dev'
assert (src/'lib/app/Nuvio.cfg').is_file()
assert not out.exists(), "Output already exists; preserve prior build and choose a fresh path."
dest=out/'lib/app'; dest.mkdir(parents=True)
shutil.copytree(src/'lib/app',dest,dirs_exist_ok=True)
shutil.copy2(src/'lib/Nuvio.png',out/'lib/Nuvio.png')
shutil.copytree(arm/'jdk25',out/'jdk',symlinks=True)
shutil.copy2(base/'upstream/LICENSE',out/'LICENSE')
# Rewrite our locally-produced JARs only, never signed upstream binaries.
def patchjar(path, replacements, remove):
    tmp=path.with_suffix('.new')
    with zipfile.ZipFile(path) as original, zipfile.ZipFile(tmp,'w',compression=zipfile.ZIP_DEFLATED) as result:
        assert not any(x.upper().startswith('META-INF/') and x.upper().endswith(('.RSA','.DSA','.SF','.EC')) for x in original.namelist())
        assert remove <= set(original.namelist()), (path,remove-set(original.namelist()))
        for item in original.infolist():
            if item.filename in remove or item.filename in replacements: continue
            result.writestr(item,original.read(item))
        for n,p in replacements.items():result.write(p,n)
    tmp.replace(path)
appjar=next(dest.glob('composeApp-desktop-*.jar'))
gstreamer=next(dest.glob('composeMediaPlayer-jvm-*.jar'))
patchjar(appjar,{'native/linux/libplayer_bridge.so':arm/'cross-native/libplayer_bridge.so'}, {'native/linux/libnuvio_engine.so','native/linux/nuvio-usenet'})
patchjar(gstreamer,{'composemediaplayer/native/linux-aarch64/libNativeVideoPlayer.so':arm/'cross-native/libNativeVideoPlayer.so'}, {'composemediaplayer/native/linux-x86-64/libNativeVideoPlayer.so'})
for p in dest.glob('libskiko-linux-x64.so*'):p.unlink()
with zipfile.ZipFile(arm/'skiko-awt-runtime-linux-arm64-0.156.1.jar') as z:
    for n in ['libskiko-linux-arm64.so','libskiko-linux-arm64.so.sha256']:
        (dest/n).write_bytes(z.read(n))
assert hashlib.sha256((dest/'libskiko-linux-arm64.so').read_bytes()).hexdigest()==(dest/'libskiko-linux-arm64.so.sha256').read_text().strip()
old=next(dest.glob('sherpa-onnx-native-lib-linux-x64-*.jar'))
sherpa=arm/'sherpa-onnx-native-lib-linux-aarch64-1.13.8.jar'
shutil.copy2(sherpa,dest/sherpa.name); old.unlink()
cfg=dest/'Nuvio.cfg'
s=cfg.read_text().replace(old.name,sherpa.name)
cfg.write_text(s)
# Exact classpath order from the upstream generated app-image configuration.
cp=[i.split('=',1)[1] for i in s.splitlines() if i.startswith('app.classpath=')]
for p in cp:
    assert p.startswith('$APPDIR/') and (dest/p.removeprefix('$APPDIR/')).exists(), p
(out/'bin').mkdir()
main=next(l.split('=',1)[1] for l in s.splitlines() if l.startswith('app.mainclass='))
assert main=='com.nuvio.app.MainKt'
# Only native ARM64 launchers and resource selection; no x64 runtime bundled.
launcher='''#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
case "$(uname -m)" in aarch64|arm64) ;; *) echo "This build is for ARM64 Linux." >&2; exit 2;; esac
APPDIR="$ROOT/lib/app"
export APPDIR
classpath=""
while IFS= read -r line; do
  case "$line" in
    app.classpath=*) p="${line#app.classpath=}"; p="${p#\$APPDIR/}"; classpath="${classpath:+$classpath:}$APPDIR/$p" ;;
  esac
done < "$APPDIR/Nuvio.cfg"
exec "$ROOT/jdk/bin/java" \
  -Djpackage.app-version=1.1.45 \
  "-Dcompose.application.resources.dir=$APPDIR/resources" \
  -Dcompose.application.configure.swing.globals=true -Djdk.gtk.version=0 \
  --add-opens=java.desktop/java.awt=ALL-UNNAMED --add-opens=java.desktop/java.awt.event=ALL-UNNAMED \
  --add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED --enable-native-access=ALL-UNNAMED \
  -Xms256m -Xmx2g -XX:MinHeapFreeRatio=15 -XX:MaxHeapFreeRatio=50 \
  -XX:G1PeriodicGCInterval=15000 -XX:+ExplicitGCInvokesConcurrent \
  "-Dskiko.library.path=$APPDIR" -cp "$classpath" com.nuvio.app.MainKt "$@"
'''
(out/'bin/Nuvio').write_text(launcher); (out/'bin/Nuvio').chmod(0o755)
(out/'README.txt').write_text('Nuvio Frame developer build, pinned public NuvioDesktop 0.1.45-beta.\nNative ARM64 Java runtime and playback bridges. Requires compatible Linux ARM64 system libraries (mpv GTK WebKitGTK GStreamer X11).\nNo service credentials supplied; cloud integrations not configured. Torrent and native Usenet engines omitted on ARM64 until supported upstream.\nCross-compiled development artifact, not an official Nuvio release and not yet validated in the Frame graphical runtime.\nGNU GPLv3 source: https://github.com/NuvioMedia/NuvioDesktop/tree/0.1.45-beta; local changes recorded in the build workspace.\n')
def machine(h):
    return struct.unpack('<H' if h[5]==1 else '>H',h[18:20])[0] if h[:4]==b'\x7fELF' else None
assert machine((out/'jdk/bin/java').read_bytes()[:20])==183
assert machine((dest/'libskiko-linux-arm64.so').read_bytes()[:20])==183
for p,n in [(appjar,'native/linux/libplayer_bridge.so'),(gstreamer,'composemediaplayer/native/linux-aarch64/libNativeVideoPlayer.so'),(dest/sherpa.name,'sherpa-onnx/native/linux-aarch64/libsherpa-onnx-jni.so')]:
    with zipfile.ZipFile(p) as z: assert machine(z.read(n)[:20])==183
print(f"ARM64 development distribution assembled; {len(cp)} classpath entries verified. Actual graphical launch remains untested.")
