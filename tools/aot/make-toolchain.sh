#!/usr/bin/env bash
# The AOT toolchain the app runs on the device (docs/NATIVE.md, "AOT on the
# device"): Mono's AOT compiler for linux-musl-arm64 hosts, GNU as and ld, and
# the musl libraries they need, all from pinned, checksummed packages.
#
# Android only executes files from the APK's native library directory, and
# only extracts lib*.so there, so each file is renamed:
#
#   libaotld.so        musl's loader, which runs the tools below
#   libaotcross.so     mono-aot-cross       (NuGet, MIT)
#   libaotas.so        as                   (Alpine binutils, GPL-3.0)
#   libaotlink.so      ld.bfd               (Alpine binutils, GPL-3.0)
#   libaotlib-<soname>.so   their shared libraries; the app links each back
#                      to <soname> (AotToolchain.kt)
#
# Output: .cache/aot-toolchain/jniLibs/arm64-v8a, which Gradle packs as a
# second jniLibs dir. Alpine drops a package from its CDN once a newer
# revision replaces it: then update the pin and its checksum below.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
CACHE="$ROOT/.cache/aot-toolchain"
OUT="$CACHE/jniLibs/arm64-v8a"
MONO_VERSION="9.0.7"
CROSS_PKG="microsoft.netcore.app.runtime.aot.linux-musl-arm64.cross.android-arm64"
CROSS_SHA="43616a10cc57406e0553dc3709fdd249d92ba908a197ee5526287b272cba32be"
ALPINE="https://dl-cdn.alpinelinux.org/alpine/v3.21/main/aarch64"
# <package>-<version> <sha256>
ALPINE_PKGS=(
  "musl-1.2.5-r12 f37e73d41880bbc653b771c7d8962c8739bff773503f5155c14fab1bd7c4d52f"
  "libgcc-14.2.0-r4 7cfdc00f102d3b98fe563b31e7a59a7b7ab61850c1751915f34e419e83ef2653"
  "binutils-2.43.1-r3 38be9d348884643c4e8dcd96e4f84180989fc8fc871c0dc4916049a5b5f5ea23"
  "zlib-1.4-r0 05b5663e2559dcd4b0914b946e358f34830c6897ed73404cdfa958ea3b0d0b46"
  "zstd-libs-1.6.0-r1 139aa97b7eb459a70f97f59ad7072b1cddd2ca607e4950d4f9b4b9c2f581a226"
  "jansson-2.14-r4 ed1a63e5cd4f89403272bd145e085acd631cf84d09944e81a7add95883f9e301"
)
# What as, ld.bfd and mono-aot-cross load (NEEDED), by soname.
LIBS=(
  "libc++.so.1" "libc++abi.so.1" "libgcc_s.so.1" "libbfd-2.43.1.so" "libopcodes-2.43.1.so"
  "libctf.so.0" "libsframe.so.1" "libz.so.1" "libzstd.so.1" "libjansson.so.4"
)

die() { echo "make-toolchain: $*" >&2; exit 1; }
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }

# Download $1 to $2 unless it is there, and check it against $3.
fetch() {
  if [[ ! -f "$2" ]]; then
    echo "Downloading $(basename "$2")..."
    curl -fsSL -o "$2.part" "$1" || die "could not download $1 (gone from the CDN? update the pin)"
    mv "$2.part" "$2"
  fi
  [[ "$(sha "$2")" == "$3" ]] || { rm -f "$2"; die "checksum mismatch: $(basename "$2")"; }
}

mkdir -p "$CACHE/dl"
root="$CACHE/root"
rm -rf "$root" "$OUT" && mkdir -p "$root" "$OUT"

# 1. Packages into one root ----------------------------------------------------
fetch "https://api.nuget.org/v3-flatcontainer/$CROSS_PKG/$MONO_VERSION/$CROSS_PKG.$MONO_VERSION.nupkg" \
  "$CACHE/dl/$CROSS_PKG.$MONO_VERSION.nupkg" "$CROSS_SHA"
unzip -q -o "$CACHE/dl/$CROSS_PKG.$MONO_VERSION.nupkg" 'tools/mono-aot-cross' 'tools/opt' 'tools/llc' 'tools/libc++*' -d "$root"
for entry in "${ALPINE_PKGS[@]}"; do
  read -r pkg pin <<<"$entry"
  fetch "$ALPINE/$pkg.apk" "$CACHE/dl/$pkg.apk" "$pin"
  # An .apk is gzipped tar segments; the metadata files are skipped.
  tar xzf "$CACHE/dl/$pkg.apk" -C "$root" --exclude '.*' 2>/dev/null
done

# 2. Renamed into the jniLibs dir ----------------------------------------------
cp "$root/lib/ld-musl-aarch64.so.1" "$OUT/libaotld.so"
cp "$root/tools/mono-aot-cross" "$OUT/libaotcross.so"
cp "$root/tools/opt" "$OUT/libaotopt.so"
cp "$root/tools/llc" "$OUT/libaotllc.so"
cp "$root/usr/bin/as" "$OUT/libaotas.so"
cp "$root/usr/bin/ld.bfd" "$OUT/libaotlink.so"
for soname in "${LIBS[@]}"; do
  src="$(find "$root/tools" "$root/usr/lib" -maxdepth 1 -name "$soname*" | sort | tail -1)"
  [[ -n "$src" ]] || die "no $soname in the packages"
  cp -L "$src" "$OUT/libaotlib-$soname.so"
done
chmod 755 "$OUT"/*
echo "AOT toolchain: $(ls "$OUT" | wc -l | tr -d ' ') files, $(du -sh "$OUT" | cut -f1) in $OUT"
