#!/bin/sh
# Builds the FFmpeg that Phonon ships: every audio decoder, the thumbnail pictures' decoders, and Vorbis and PNG
# output. No networking, since yt-dlp does the downloading.
#
#     ffmpeg/build.sh OUTPUT [windows]
#
# Builds for the machine it runs on, or for 64-bit Windows with MinGW. Run it in Alpine for a static Linux build.
# Needs git, cmake, make, nasm (x86) and a C compiler.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd); mkdir -p "$(dirname "$1")"; OUT=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
TARGET=${2:-native}; WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT; P=$WORK/prefix
JOBS=$(getconf _NPROCESSORS_ONLN)

fetch() { # name, repository, tag, the commit it must be
  git init -q "$WORK/$1"
  git -C "$WORK/$1" fetch -q --depth 1 "https://github.com/$2.git" "refs/tags/$3:refs/tags/$3"
  git -C "$WORK/$1" -c advice.detachedHead=false checkout -q "$3"
  [ "$(git -C "$WORK/$1" rev-parse HEAD)" = "$4" ] || { echo "$2 $3 is not $4"; exit 1; }
}
fetch ogg xiph/ogg v1.3.6 be05b13e98b048f0b5a0f5fa8ce514d56db5f822
fetch vorbis xiph/vorbis v1.3.7 0657aee69dec8508a0011f47f3b69d7538e9d262
fetch zlib madler/zlib v1.3.2 da607da739fa6047df13e66a2af6b8bec7c2a498
# 8.1 to 9.1 reject CAF files whose packet table comes before the audio (libavformat/cafdec.c, read_pakt_chunk)
fetch ffmpeg FFmpeg/FFmpeg n8.0.4 254f19d922331abe208bd4f0b7df0fb0d493fd4a

CMAKE="-DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX=$P -DCMAKE_PREFIX_PATH=$P -DCMAKE_INSTALL_LIBDIR=lib -DBUILD_SHARED_LIBS=OFF -DCMAKE_POLICY_VERSION_MINIMUM=3.5"
CROSS=; LDEXTRA=
case "$TARGET-$(uname -s)" in
  windows-*)
    CMAKE="$CMAKE -DCMAKE_SYSTEM_NAME=Windows -DCMAKE_C_COMPILER=x86_64-w64-mingw32-gcc -DCMAKE_CXX_COMPILER=x86_64-w64-mingw32-g++ -DCMAKE_RC_COMPILER=x86_64-w64-mingw32-windres"
    CROSS="--enable-cross-compile --cross-prefix=x86_64-w64-mingw32- --arch=x86_64 --target-os=mingw32"; LDEXTRA=-static ;;
  *-Darwin) export MACOSX_DEPLOYMENT_TARGET=11.0 ;;
  *) LDEXTRA=-static ;;
esac
build() { cmake -S "$WORK/$1" -B "$WORK/$1-build" $CMAKE $2 -Wno-dev >/dev/null; cmake --build "$WORK/$1-build" -j "$JOBS" --target "$3" >/dev/null; }
build ogg -DBUILD_TESTING=OFF install
build vorbis -DBUILD_TESTING=OFF install
build zlib "-DZLIB_BUILD_TESTING=OFF -DZLIB_BUILD_SHARED=OFF" install
# zlib names its static library after its Windows DLL; FFmpeg asks for -lz
[ -f "$P/lib/libz.a" ] || cp "$(ls "$P"/lib/libz*static*.a "$P"/lib/libzs.a 2>/dev/null | head -1)" "$P/lib/libz.a"

cd "$WORK/ffmpeg"
PKG_CONFIG_LIBDIR="$P/lib/pkgconfig" ./configure $CROSS --pkg-config=pkg-config --pkg-config-flags=--static \
  --extra-cflags="-I$P/include" --extra-ldflags="-L$P/lib $LDEXTRA" \
  --disable-everything --disable-autodetect --disable-network --disable-doc --disable-debug \
  --disable-ffplay --disable-ffprobe --enable-small \
  --enable-libvorbis --enable-zlib --enable-protocol=file \
  --enable-demuxers --enable-parsers --enable-decoder="$(tr -s ' \n' ',,' < "$HERE/decoders.txt" | sed 's/,$//')" \
  --enable-encoder=libvorbis,png --enable-muxer=ogg,image2 \
  --enable-filter=aresample,aformat,anull,atrim,scale,crop,split,palettegen,paletteuse,format,null,trim \
  > configure.log || { tail -40 configure.log ffbuild/config.log; exit 1; }
if grep "did not match anything" configure.log; then exit 1; fi
make -j "$JOBS" ffmpeg > make.log 2>&1 || { tail -40 make.log; exit 1; }
if [ "$TARGET" = windows ]; then cp ffmpeg.exe "$OUT"; else cp ffmpeg "$OUT"; fi
ls -l "$OUT"
