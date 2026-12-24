#!/usr/bin/env bash
# Isolated cross-build on Debian x86-64; uses pre-extracted official distribution
# development packages and the compiler. No system package installation.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$PWD/arm-sysroot"; cross="$PWD/cross-tools"
export PKG_CONFIG_SYSROOT_DIR="$root"
export PKG_CONFIG_LIBDIR="$root/usr/lib/aarch64-linux-gnu/pkgconfig:$root/usr/share/pkgconfig"
export LD_LIBRARY_PATH="$PWD/native-sysroot/usr/lib/x86_64-linux-gnu:$cross/usr/lib/x86_64-linux-gnu"
jdk="$PWD/gradle-cache/jdks/eclipse_adoptium-25-amd64-linux.2"
mkdir -p arm64/cross-native/link-overrides
ov="$PWD/arm64/cross-native/link-overrides"
# Package extraction does not run ldconfig; relocate the two compiler link inputs.
ln -sfn "$root/usr/lib/aarch64-linux-gnu/libm.so.6" "$ov/libm.so"
sed -E "s@ /((usr/)?lib/)@ $root/\1@g" "$root/usr/lib/aarch64-linux-gnu/libc.so" > "$ov/libc.so"
cxx="$cross/usr/bin/aarch64-linux-gnu-g++"
gcc="$cross/usr/bin/aarch64-linux-gnu-gcc"
"$cxx" --sysroot="$cross" -std=c++17 -shared -fPIC -O2 -I"$jdk/include" -I"$jdk/include/linux" $(pkg-config --cflags mpv webkit2gtk-4.1 gtk+-3.0 x11 xcomposite xext) upstream/composeApp/src/desktopMain/native/linux/player_bridge.cpp -o arm64/cross-native/libplayer_bridge.so -L"$ov" $(pkg-config --libs mpv webkit2gtk-4.1 gtk+-3.0 x11 xcomposite xext) -Wl,-rpath-link,"$root/usr/lib/aarch64-linux-gnu" -lpthread
src="$PWD/upstream/vendor/compose-media-player/mediaplayer/src/jvmMain/native/linux"
"$gcc" --sysroot="$cross" -std=gnu11 -shared -fPIC -O2 -I"$jdk/include" -I"$jdk/include/linux" $(pkg-config --cflags gstreamer-1.0 gstreamer-app-1.0 gstreamer-video-1.0) "$src/NativeVideoPlayer.c" "$src/jni_bridge.c" -o arm64/cross-native/libNativeVideoPlayer.so -L"$ov" $(pkg-config --libs gstreamer-1.0 gstreamer-app-1.0 gstreamer-video-1.0) -Wl,-rpath-link,"$root/usr/lib/aarch64-linux-gnu" -lm -lpthread
"$gcc" --sysroot="$cross" -std=gnu11 -O2 -DNVP_TESTING -I"$src" $(pkg-config --cflags gstreamer-1.0 gstreamer-app-1.0 gstreamer-video-1.0) "$src/tests/frame_copy_test.c" "$src/NativeVideoPlayer.c" -o arm64/cross-native/frame_copy_test -L"$ov" $(pkg-config --libs gstreamer-1.0 gstreamer-app-1.0 gstreamer-video-1.0) -Wl,-rpath-link,"$root/usr/lib/aarch64-linux-gnu" -lm -lpthread
for f in arm64/cross-native/{libplayer_bridge.so,libNativeVideoPlayer.so,frame_copy_test}; do
  file "$f" | grep -F "ARM aarch64"
done
