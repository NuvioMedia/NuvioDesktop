#!/usr/bin/env bash
# Rebuilds the bundled macOS libavformat.61.dylib: FFmpeg 7.0.1 plus
# macos-libavformat-fmp4-hls-seek.patch, linked against the other bundled libraries.
# Usage: scripts/build-macos-libavformat.sh <arm64|x86_64> <output dir>
# Needs only the Xcode command line tools. Nothing is installed.
set -euo pipefail

arch="${1:?arm64 or x86_64}"
mkdir -p "${2:?output dir}"
out="$(cd "$2" && pwd)"
scripts="$(cd "$(dirname "$0")" && pwd)"
runtime="$scripts/../composeApp/src/desktopMain/native/macos/runtime/$arch"
case "$arch" in
  arm64) minos=12.0; cross=() ;;
  x86_64) minos=10.15; cross=(--enable-cross-compile --target-os=darwin --disable-x86asm) ;;
  *) echo "unknown arch: $arch" >&2; exit 1 ;;
esac

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cd "$work"
mkdir -p bin include/gnutls include/libbluray lib build

git clone -q --depth 1 --branch n7.0.1 https://github.com/FFmpeg/FFmpeg.git ffmpeg 2>/dev/null
git -C ffmpeg apply "$scripts/macos-libavformat-fmp4-hls-seek.patch"

# Headers matching the bundled GnuTLS 3.8.4, libbluray 1.3.4 and ZeroMQ 4.3.5.
fetch() {
  curl -fsSL "$1" -o "$3.tar"
  echo "$2  $3.tar" | shasum -a 256 -c - >/dev/null
  mkdir "$3" && tar xf "$3.tar" -C "$3" --strip-components 1
}
fetch https://www.gnupg.org/ftp/gcrypt/gnutls/v3.8/gnutls-3.8.4.tar.xz 2bea4e154794f3f00180fa2a5c51fe8b005ac7a31cd58bd44cdfa7f36ebc3a9b gnutls
fetch https://download.videolan.org/pub/videolan/libbluray/1.3.4/libbluray-1.3.4.tar.bz2 478ffd68a0f5dde8ef6ca989b7f035b5a0a22c599142e5cd3ff7b03bbebe5f2b bluray
fetch https://github.com/zeromq/libzmq/releases/download/v4.3.5/zeromq-4.3.5.tar.gz 6653ef5910f17954861fe72332e68b03ca6e4d9c7160eb3a8de5a5a913bfab43 zmq
cp gnutls/lib/includes/gnutls/*.h include/gnutls/
sed -e 's/@VERSION@/3.8.4/; s/@MAJOR_VERSION@/3/; s/@MINOR_VERSION@/8/; s/@PATCH_VERSION@/4/' \
  -e 's/@NUMBER_VERSION@/0x030804/; s/@DEFINE_IOVEC_T@/typedef struct iovec giovec_t;/' \
  gnutls/lib/includes/gnutls/gnutls.h.in > include/gnutls/gnutls.h
find bluray/src \( -path '*/libbluray/*' -o -name log_control.h -o -name filesystem.h \) -name '*.h' -exec cp {} include/libbluray/ \;
cp zmq/include/*.h include/
ln -s "$runtime/libgnutls.30.dylib" lib/libgnutls.dylib
ln -s "$runtime/libbluray.2.dylib" lib/libbluray.dylib
ln -s "$runtime/libzmq.5.dylib" lib/libzmq.dylib

# FFmpeg's configure finds libraries through pkg-config; answer for the ones above.
cat > bin/pkg-config <<SH
#!/bin/bash
case "\$*" in
  *--version*) echo 0.29; exit ;;
  *gnutls*) lib=gnutls ;;
  *libbluray*) lib=bluray ;;
  *libzmq*) lib=zmq ;;
  *libxml-2.0*) lib=xml2 ;;
  *) exit 1 ;;
esac
case "\$*" in
  *--cflags*) [ \$lib = xml2 ] && echo "-I$(xcrun --show-sdk-path)/usr/include/libxml2" || echo "-I$work/include" ;;
  *--libs*) echo "-L$work/lib -l\$lib" ;;
esac
SH
chmod +x bin/pkg-config

# Same libavformat feature set as the bundled build. The flags end up inside the
# library, so keep local paths out of them.
flags="-arch $arch -mmacosx-version-min=$minos"
cd build
PATH="$work/bin:$PATH" ../ffmpeg/configure --arch="$arch" ${cross[@]+"${cross[@]}"} --cc=clang \
  --extra-cflags="$flags" --extra-ldflags="$flags" \
  --enable-shared --enable-static --enable-pic --enable-pthreads --enable-gpl --enable-version3 \
  --enable-gnutls --enable-libbluray --enable-libxml2 --enable-libzmq \
  --enable-videotoolbox --enable-audiotoolbox --disable-programs --disable-doc --disable-debug >configure.log
make -j"$(sysctl -n hw.ncpu)" libavformat/libavformat.a >make.log 2>&1 || { tail -30 make.log >&2; exit 1; }

# Export exactly what the current library exports.
nm -gU "$runtime/libavformat.61.dylib" | grep -oE '_av[a-z0-9_]+' | sort -u > exports.txt
clang -dynamiclib $flags -Wl,-dead_strip -Wl,-headerpad_max_install_names \
  -install_name @rpath/libavformat.61.dylib -compatibility_version 61.0.0 -current_version 61.1.100 \
  -exported_symbols_list exports.txt -Wl,-force_load,libavformat/libavformat.a \
  "$runtime"/lib{avcodec.61,swresample.5,avutil.59,bluray.2,gnutls.30,zmq.5}.dylib \
  -lxml2 -lbz2 -lz -liconv -framework CoreFoundation -o "$out/libavformat.61.dylib"
strip -x "$out/libavformat.61.dylib"
codesign -f -s - "$out/libavformat.61.dylib"
echo "Built $out/libavformat.61.dylib"
