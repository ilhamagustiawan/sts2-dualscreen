#!/usr/bin/env bash
# AOT-compile the assemblies a dev build has staged on its device, for
# development only (docs/NATIVE.md).
#
# Pulls .godot/mono/publish/arm64 from the device (run-as), compiles each
# assembly with Mono's own AOT compiler (mono-aot-cross 9.0.7, android-arm64,
# from NuGet), links it with the NDK into <name>.dll.so, and pushes the images
# back beside their DLLs, where the dev build's libsts2ds points Mono at them.
# Images of the game's assemblies are made from the game: like make compat's
# output they stay on this machine and that device, never in git or an APK.
#
#   make aot                     every staged assembly
#   make aot AOT_ONLY="STS2Mobile.dll STS2DualScreen.dll"
#   make aot AOT_LLVM=1          with Mono's LLVM backend (slower to build)
#   make aot AOT_LOG=1           and turn on Mono's AOT log (logcat tag Mono;
#                                every method, so not while measuring)
#   make aot-remove              delete every image on the device
#
#   AOT_JOBS   compiles at once (default: CPU count)
#
# An image is checked against the exact DLL it was made from; after a new APK
# or game update restages one, Mono refuses its old image (run make aot again).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
MONO_VERSION="9.0.7"
PACKAGE="dev.sts2ds"
DEVICE_DIR="files/.godot/mono/publish/arm64"
# Read by GamePrep before Mono starts; keep the name in step.
LOG_FLAG="files/mono_aot_log"
TRIPLE="aarch64-linux-android"
CACHE="$ROOT/.cache/aot"
# Exported to the per-assembly runs below.
WORK="${AOT_WORK:-$CACHE/work}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

die() { echo "make-aot: $*" >&2; exit 1; }

# Compile one assembly (run by xargs, below) ----------------------------------
# Prints "ok <name>" or "skip <name>: <reason>".
if [[ "${1:-}" == "--one" ]]; then
  name="$2"
  tmp="$WORK/tmp/$name"
  rm -rf "$tmp" && mkdir -p "$tmp"
  aot="asmonly,mtriple=$TRIPLE,outfile=$tmp/$name.s,temp-path=$tmp"
  flags=()
  objects=("$tmp/$name.o")
  if [[ "${AOT_LLVM:-}" == 1 ]]; then
    aot="$aot,llvm,llvm-path=$CROSS,llvm-outfile=$tmp/$name.llvm.o"
    flags=(--llvm)
    objects+=("$tmp/$name.llvm.o")
  fi

  # References resolve against the pulled dir: what the device loads.
  if ! (cd "$WORK/publish" && MONO_PATH="$WORK/publish" "$CROSS/mono-aot-cross" ${flags[@]+"${flags[@]}"} \
        "--aot=$aot" "$name" >"$tmp/log" 2>&1); then
    # Native Windows DLLs from the depot are staged too; they are not IL.
    echo "skip $name: $(grep -m1 -iE 'error|not a|cannot|unable' "$tmp/log" || tail -1 "$tmp/log")"
    rm -rf "$tmp"
    exit 0
  fi
  "$NDK_BIN/clang" --target=$TRIPLE -c -o "$tmp/$name.o" "$tmp/$name.s" 2>"$tmp/as.log" ||
    { echo "skip $name: assembler: $(head -1 "$tmp/as.log")"; rm -rf "$tmp"; exit 0; }
  "$NDK_BIN/ld.lld" -shared -z noexecstack -soname "$name.so" -o "$WORK/images/$name.so" "${objects[@]}" 2>"$tmp/ld.log" ||
    { echo "skip $name: linker: $(head -1 "$tmp/ld.log")"; rm -rf "$tmp"; exit 0; }
  rm -rf "$tmp"
  echo "ok $name"
  exit 0
fi

command -v adb >/dev/null || die "missing adb"
[[ "$(adb get-state 2>/dev/null)" == device ]] || die "no device on adb"
adb shell run-as "$PACKAGE" true 2>/dev/null ||
  die "run-as $PACKAGE failed: install a dev or debug build (make dev-apk / make debug-apk)"
adb shell run-as "$PACKAGE" test -d "$DEVICE_DIR" ||
  die "nothing staged yet: launch the game once, then run make aot"

# Remove ----------------------------------------------------------------------
if [[ "${1:-}" == "remove" ]]; then
  adb shell run-as "$PACKAGE" sh -c "'rm -f $DEVICE_DIR/*.dll.so $LOG_FLAG'"
  echo "Removed the AOT images; the next launch runs on the JIT alone."
  exit 0
fi

# 1. Tools: mono-aot-cross for this host, the NDK's clang and ld.lld ---------
case "$(uname -s)-$(uname -m)" in
  Darwin-arm64) host=osx-arm64 ;;
  Darwin-x86_64) host=osx-x64 ;;
  Linux-x86_64) host=linux-x64 ;;
  Linux-aarch64) host=linux-arm64 ;;
  *) die "no mono-aot-cross for $(uname -s) $(uname -m)" ;;
esac
pkg="microsoft.netcore.app.runtime.aot.$host.cross.android-arm64"
CROSS="$CACHE/$pkg.$MONO_VERSION/tools"
if [[ ! -x "$CROSS/mono-aot-cross" ]]; then
  echo "Downloading mono-aot-cross $MONO_VERSION ($host)..."
  mkdir -p "$CACHE"
  curl -fL --progress-bar -o "$CACHE/$pkg.nupkg.part" \
    "https://api.nuget.org/v3-flatcontainer/$pkg/$MONO_VERSION/$pkg.$MONO_VERSION.nupkg"
  rm -rf "$CACHE/$pkg.$MONO_VERSION"
  unzip -q "$CACHE/$pkg.nupkg.part" 'tools/*' -d "$CACHE/$pkg.$MONO_VERSION"
  rm "$CACHE/$pkg.nupkg.part"
  chmod +x "$CROSS"/mono-aot-cross "$CROSS"/llc "$CROSS"/opt
fi

ndk_version="$(sed -n 's/.*ndkVersion = "\(.*\)".*/\1/p' "$ROOT/launcher/app/build.gradle.kts")"
NDK_BIN="$(ls -d "$ANDROID_HOME/ndk/$ndk_version"/toolchains/llvm/prebuilt/*/bin 2>/dev/null | head -1)"
[[ -x "$NDK_BIN/clang" ]] || die "no NDK $ndk_version under $ANDROID_HOME/ndk (Gradle installs it with the first build)"

# 2. The assemblies the device loads ----------------------------------------
echo "Pulling the staged assemblies..."
rm -rf "$WORK" && mkdir -p "$WORK/publish" "$WORK/images" "$WORK/tmp"
adb exec-out run-as "$PACKAGE" sh -c "'cd $DEVICE_DIR && tar -cf - *.dll'" | tar -xf - -C "$WORK/publish"

if [[ -n "${AOT_ONLY:-}" ]]; then
  names=($AOT_ONLY)
  for name in "${names[@]}"; do
    [[ -f "$WORK/publish/$name" ]] || die "$name is not staged on the device"
  done
else
  names=()
  for dll in "$WORK/publish"/*.dll; do names+=("$(basename "$dll")"); done
fi

# 3. Compile, biggest first so the long ones start early ----------------------
jobs="${AOT_JOBS:-$(getconf _NPROCESSORS_ONLN)}"
echo "Compiling ${#names[@]} assemblies, $jobs at a time$([[ "${AOT_LLVM:-}" == 1 ]] && echo ", LLVM on")..."
started=$SECONDS
export AOT_WORK="$WORK" CROSS NDK_BIN AOT_LLVM
(cd "$WORK/publish" && ls -S "${names[@]}") |
  xargs -P "$jobs" -I{} "$0" --one {} | tee "$WORK/result.txt" | grep -v '^ok ' || true
built=$(grep -c '^ok ' "$WORK/result.txt" || true)
[[ "$built" -gt 0 ]] || die "no image built"
echo "Built $built images in $((SECONDS - started)) s ($(du -sh "$WORK/images" | cut -f1))."

# 4. Push beside the DLLs ---------------------------------------------------
echo "Pushing..."
tar -cf - -C "$WORK/images" . | adb exec-in run-as "$PACKAGE" sh -c "'tar -xf - -C $DEVICE_DIR'"
if [[ "${AOT_LOG:-}" == 1 ]]; then
  adb shell run-as "$PACKAGE" touch "$LOG_FLAG"
else
  adb shell run-as "$PACKAGE" rm -f "$LOG_FLAG"
fi
pushed=$(adb shell run-as "$PACKAGE" sh -c "'ls $DEVICE_DIR/*.dll.so 2>/dev/null | wc -l'" | tr -d '\r ')
echo "Done: $pushed images on the device. Start the game again to use them."
