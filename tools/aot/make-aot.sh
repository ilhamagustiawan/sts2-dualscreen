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
#   make aot                     every staged assembly but AOT_SKIP
#   make aot AOT_ONLY="STS2Mobile.dll STS2DualScreen.dll"
#   make aot AOT_LLVM=1          with Mono's LLVM backend (slower to build)
#   make aot AOT_LOG=1           and turn on Mono's AOT log (logcat tag Mono;
#                                every method, so not while measuring)
#   make aot AOT_SELFTEST=1      and have the game Harmony-patch a method of
#                                STS2DualScreen.dll (aborts if that is AOT code)
#   make aot-remove              delete every image on the device
#
#   AOT_JOBS   compiles at once (default: CPU count)
#   AOT_SKIP   assemblies left to the JIT (default: none)
#   AOT_NOINLINE  assemblies compiled without inlining. Harmony detours a
#              method's code; a copy inlined into a caller would skip the patch.
#              The default is the assemblies the game's patches touch (the dev
#              build logs them at the main menu: "AOT: Harmony patches in ...").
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
DEFAULT_NOINLINE="sts2.dll STS2AndroidPortCompat.dll 0Harmony.dll MonoMod.Utils.dll System.Private.CoreLib.dll"
SELFTEST_FLAG="files/aot_selftest"
TRIPLE="aarch64-linux-android"
CACHE="$ROOT/.cache/aot"
# Exported to the per-assembly runs below.
WORK="${AOT_WORK:-$CACHE/work}"
# The device's DLLs, kept between runs so only changed ones are pulled.
PUBLISH="$CACHE/publish"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

die() { echo "make-aot: $*" >&2; exit 1; }

# Some USB links drop under long transfers: files go one at a time, each
# checked by MD5 and tried again once the device is back.
RETRIES=5
retry() {
  local i
  for ((i = 1; i <= RETRIES; i++)); do
    adb wait-for-device
    "$@" && return 0
    echo "  retrying after a dropped connection ($i/$RETRIES)..." >&2
    sleep 2
  done
  return 1
}
md5of() { if command -v md5sum >/dev/null; then md5sum "$1" | cut -d' ' -f1; else md5 -q "$1"; fi; }

# "<md5>  <name>" for each file matching $2 in the publish dir, into $1.
# exec-out passes quotes through literally: one string each.
list_device() {
  adb exec-out "run-as $PACKAGE sh -c 'cd $DEVICE_DIR && md5sum $2 2>/dev/null; echo END'" | tr -d '\r' >"$1.part" &&
    [[ "$(tail -1 "$1.part")" == END ]] && sed '$d' "$1.part" >"$1"
}
pull_one() {
  adb exec-out "run-as $PACKAGE cat $DEVICE_DIR/$1" >"$PUBLISH/$1.part" &&
    [[ "$(md5of "$PUBLISH/$1.part")" == "$2" ]] && mv "$PUBLISH/$1.part" "$PUBLISH/$1"
}
# Written as .part (which Mono never looks for), checked, then renamed.
# adb shell, not exec-in: exec-in returns before the device has written.
push_one() {
  adb shell "run-as $PACKAGE sh -c 'cat > $DEVICE_DIR/$1.part'" <"$WORK/images/$1" &&
    [[ "$(adb exec-out "run-as $PACKAGE md5sum $DEVICE_DIR/$1.part" | cut -d' ' -f1)" == "$(md5of "$WORK/images/$1")" ]] &&
    adb shell run-as "$PACKAGE" mv "$DEVICE_DIR/$1.part" "$DEVICE_DIR/$1"
}

# Compile one assembly (run by xargs, below) ----------------------------------
# Prints "ok <name>" or "skip <name>: <reason>".
if [[ "${1:-}" == "--one" ]]; then
  name="$2"
  tmp="$WORK/tmp/$name"
  rm -rf "$tmp" && mkdir -p "$tmp"
  aot="asmonly,mtriple=$TRIPLE,outfile=$tmp/$name.s,temp-path=$tmp"
  flags=()
  objects=("$tmp/$name.o")
  if [[ " ${AOT_NOINLINE-$DEFAULT_NOINLINE} " == *" $name "* ]]; then
    flags+=(-O=-inline)
  fi
  if [[ "${AOT_LLVM:-}" == 1 ]]; then
    aot="$aot,llvm,llvm-path=$CROSS,llvm-outfile=$tmp/$name.llvm.o"
    flags+=(--llvm)
    objects+=("$tmp/$name.llvm.o")
  fi

  # References resolve against the pulled dir: what the device loads.
  if ! (cd "$PUBLISH" && MONO_PATH="$PUBLISH" "$CROSS/mono-aot-cross" ${flags[@]+"${flags[@]}"} \
        "--aot=$aot" "$name" >"$tmp/log" 2>&1); then
    # Native Windows DLLs from the depot are staged too; they are not IL.
    echo "skip $name: $(grep -m1 -iE 'error|not a|cannot|unable' "$tmp/log" || tail -1 "$tmp/log")"
    rm -rf "$tmp"
    exit 0
  fi
  "$NDK_BIN/clang" --target=$TRIPLE -c -o "$tmp/$name.o" "$tmp/$name.s" 2>"$tmp/as.log" ||
    { echo "skip $name: assembler: $(head -1 "$tmp/as.log")"; rm -rf "$tmp"; exit 0; }
  # --no-relax: Mono rewrites the PLT entries at run time and expects them
  # as emitted (adrp, add, ldr); lld would turn adrp+add into nop+adr.
  "$NDK_BIN/ld.lld" -shared --no-relax -z noexecstack -soname "$name.so" -o "$WORK/images/$name.so" "${objects[@]}" 2>"$tmp/ld.log" ||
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

# The entry's name when CoreCLR is staged (GameRuntime.kt); it can't load images.
if [[ "${1:-}" != "remove" ]] && adb shell run-as "$PACKAGE" test -f "$DEVICE_DIR/STS2DsEntry.dll"; then
  die "the game is staged for CoreCLR: set Game runtime to Mono 9, launch once, then run make aot"
fi

# Remove ----------------------------------------------------------------------
if [[ "${1:-}" == "remove" ]]; then
  adb shell run-as "$PACKAGE" sh -c "'rm -f $DEVICE_DIR/*.dll.so $LOG_FLAG $SELFTEST_FLAG'"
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
rm -rf "$WORK" && mkdir -p "$PUBLISH" "$WORK/images" "$WORK/tmp"
retry list_device "$WORK/device.md5" '*.dll' || die "could not list $DEVICE_DIR"
for local in "$PUBLISH"/*; do
  [[ -e "$local" ]] || continue
  grep -q "  $(basename "$local")\$" "$WORK/device.md5" || rm -f "$local"
done
pulled=0
while read -r sum name; do
  [[ -f "$PUBLISH/$name" && "$(md5of "$PUBLISH/$name")" == "$sum" ]] && continue
  retry pull_one "$name" "$sum" || die "could not pull $name"
  pulled=$((pulled + 1))
done <"$WORK/device.md5"
echo "Pulled $pulled changed of $(wc -l <"$WORK/device.md5" | tr -d ' ') assemblies."

if [[ -n "${AOT_ONLY:-}" ]]; then
  names=($AOT_ONLY)
  for name in "${names[@]}"; do
    [[ -f "$PUBLISH/$name" ]] || die "$name is not staged on the device"
  done
else
  names=()
  skip=" ${AOT_SKIP:-} "
  for dll in "$PUBLISH"/*.dll; do
    name="$(basename "$dll")"
    [[ "$skip" == *" $name "* ]] || names+=("$name")
  done
fi

# 3. Compile, biggest first so the long ones start early ----------------------
jobs="${AOT_JOBS:-$(getconf _NPROCESSORS_ONLN)}"
echo "Compiling ${#names[@]} assemblies, $jobs at a time$([[ "${AOT_LLVM:-}" == 1 ]] && echo ", LLVM on")..."
started=$SECONDS
export AOT_WORK="$WORK" CROSS NDK_BIN AOT_LLVM
(cd "$PUBLISH" && ls -S "${names[@]}") |
  xargs -P "$jobs" -I{} "$0" --one {} | tee "$WORK/result.txt" | grep -v '^ok ' || true
built=$(grep -c '^ok ' "$WORK/result.txt" || true)
[[ "$built" -gt 0 ]] || die "no image built"
echo "Built $built images in $((SECONDS - started)) s ($(du -sh "$WORK/images" | cut -f1))."

# 4. Push beside the DLLs ---------------------------------------------------
echo "Pushing..."
retry list_device "$WORK/images.md5" '*.dll.so' || die "could not list $DEVICE_DIR"
for image in "$WORK/images"/*.so; do
  name="$(basename "$image")"
  grep -q "^$(md5of "$image")  $name\$" "$WORK/images.md5" && continue
  retry push_one "$name" || die "could not push $name"
done
# The device-side switches follow this run's options.
for switch in "${AOT_LOG:-}:$LOG_FLAG" "${AOT_SELFTEST:-}:$SELFTEST_FLAG"; do
  if [[ "${switch%%:*}" == 1 ]]; then
    adb shell run-as "$PACKAGE" touch "${switch#*:}"
  else
    adb shell run-as "$PACKAGE" rm -f "${switch#*:}"
  fi
done
pushed=$(adb shell run-as "$PACKAGE" sh -c "'ls $DEVICE_DIR/*.dll.so 2>/dev/null | wc -l'" | tr -d '\r ')
echo "Done: $pushed images on the device. Start the game again to use them."
