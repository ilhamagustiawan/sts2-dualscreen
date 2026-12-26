#!/usr/bin/env bash
# Build Godot 4.5.1 and Mono 9.0.7 from source with Sts2MobileLauncher's
# performance patches, stage them over the release's prebuilt pair, and add
# CoreCLR 11 beside Mono: their "dual" build.
#
#   Godot    skips C# callbacks a node lacks, cheaper canvas and scene
#            dispatch, native node pooling help, OpenGL program cache; hosts
#            the runtime STS2_MANAGED_RUNTIME names, coreclr or mono
#   Mono     garbage collection in steps while a screen loads, methods compiled
#            ahead on other threads, a learned list of what to compile
#   CoreCLR  Microsoft's own Android build, staged by stage-coreclr.py
#
# The patches come from upstream's repository at a pinned commit (MIT); its
# scripts are for Linux, so the build steps are repeated here for a Mac. The
# assets and native libraries are gitignored, nothing built here is committed.
#
#   make engine            build (incremental) and stage
#   make apk ENGINE=release   keep the release's prebuilt engine, which runs
#                          Mono only; after a source-built one, run
#                          make runtime first
set -euo pipefail
export LC_ALL=C

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
UPSTREAM_REPO="https://github.com/ModinMobileSTS/Sts2MobileLauncher.git"
UPSTREAM_COMMIT="78802ff16443eaca859206318fe6bc1b1698dcea"
GODOT_REPO="https://github.com/godotengine/godot.git"
GODOT_COMMIT="f62fdbde15035c5576dad93e586201f4d41ef0cb"
MONO_REPO="https://github.com/dotnet/runtime.git"
MONO_COMMIT="3c298d9f00936d651cc47d221762474e25277672"
SWAPPY_URL="https://github.com/godotengine/godot-swappy/releases/download/from-source-2025-01-31/godot-swappy.zip"
SWAPPY_SHA="2dd05484de29a3040106658d6f95915778fd71abc3261130eada6090ed1c153d"
NDK_VERSION="28.1.13356709"
JOBS="${ENGINE_JOBS:-$(sysctl -n hw.ncpu 2>/dev/null || nproc)}"

# The same exported symbols as the engine and Mono these replace (upstream's checks).
GODOT_JNI_SHA="bae7015247dd6205650d29f27e006d689b079a5e350e1ca4324617a018444fa2"
MONO_EXPORTS_SHA="6981bf38bb3972dab18fec3dd2a04661ba87461779d3b190033c9de4a7e42984"

CACHE="$ROOT/.cache/runtime/engine"
UP="$CACHE/upstream"
NATIVE="$UP/tools/android/native"
GODOT="$CACHE/godot"
MONO="$CACHE/runtime"
MONO_BUILD="$CACHE/mono-build"
OUT="$CACHE/out"
APP="$ROOT/launcher/app"
JNI="$APP/src/main/jniLibs/arm64-v8a"
AAR="$APP/libs/godot-lib.template_release.aar"
ASSETS="$APP/src/main/assets"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null || true)}"
DOTNET="${DOTNET:-$(command -v dotnet 2>/dev/null || echo "$HOME/.dotnet/dotnet")}"
NDK="$ANDROID_HOME/ndk/$NDK_VERSION"

GODOT_PATCHES=(godot canvas frame-stages uid material-scan noise-jobs particle-batches tree-trace
  deferred-release particle-variants shader-trace shader-learning coreclr)
# Ours, on top: starts the dual-screen entry, not the compat pack, when staged.
OWN_GODOT_PATCHES=(godot-entry)
MONO_PATCHES=(mono vm-trace prejit gc-schedule jit-trace jit-learning)
# Ours, on top: the ahead-of-time compile takes code from the on-device AOT images.
OWN_MONO_PATCHES=(prejit-aot)
MONO_COMPONENTS=(mono-component-{marshal-ilgen,debugger,hot_reload,diagnostics_tracing})

die() { echo "make-engine: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null || die "missing '$1' (run tools/setup-mac.sh)"; }
need git; need python3; need cmake; need zip; need unzip; need curl
python3 -c 'import sys; sys.exit(sys.version_info < (3, 11))' || die "python3 is older than 3.11"
[[ -d "$NDK" ]] || die "missing NDK $NDK_VERSION (sdkmanager 'ndk;$NDK_VERSION')"
[[ -x "$JAVA_HOME/bin/java" ]] || die "JAVA_HOME has no java: $JAVA_HOME"
[[ -x "$DOTNET" ]] || die "no dotnet at $DOTNET"
[[ -f "$AAR" && -f "$JNI/libmonosgen-2.0.so" ]] || die "no runtime to stage into (run make runtime)"
TOOLS="$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)"
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }

# One commit of a repository, without its history.
fetch() {
  local dir="$1" repo="$2" commit="$3"
  if [[ "$(git -C "$dir" rev-parse HEAD 2>/dev/null)" == "$commit" ]]; then
    return
  fi
  echo "Fetching $repo at ${commit:0:12}..."
  mkdir -p "$dir"
  git -C "$dir" init -q
  git -C "$dir" fetch -q --depth 1 "$repo" "$commit"
  git -C "$dir" checkout -q --force FETCH_HEAD
}

# Upstream's own series tool: a no-op once applied, an error on other edits.
# patch_tree DIR "SUBTREES" PATCH_FILE...
patch_tree() {
  local dir="$1" subtrees="$2"; shift 2
  # shellcheck disable=SC2086
  (cd "$dir" && bash "$NATIVE/apply-series.sh" "$@" ${subtrees:+-- $subtrees})
}

# 1. Sources and tools ---------------------------------------------------------
fetch "$UP" "$UPSTREAM_REPO" "$UPSTREAM_COMMIT"
fetch "$GODOT" "$GODOT_REPO" "$GODOT_COMMIT"
fetch "$MONO" "$MONO_REPO" "$MONO_COMMIT"
if [[ ! -x "$CACHE/venv/bin/scons" || ! -x "$CACHE/venv/bin/ninja" ]]; then
  python3 -m venv "$CACHE/venv"
  "$CACHE/venv/bin/pip" -q install scons ninja
fi
export PATH="$CACHE/venv/bin:$PATH"

SWAPPY="$CACHE/godot-swappy.zip"
if [[ ! -f "$SWAPPY" ]]; then
  curl -fL --progress-bar -o "$SWAPPY.part" "$SWAPPY_URL"
  mv "$SWAPPY.part" "$SWAPPY"
fi
[[ "$(sha "$SWAPPY")" == "$SWAPPY_SHA" ]] || die "unexpected $SWAPPY"
unzip -qo "$SWAPPY" '*/libswappy_static.a' -d "$GODOT/thirdparty/swappy-frame-pacing"
mkdir -p "$OUT"

# 2. Godot ----------------------------------------------------------------------
godot_series=("${GODOT_PATCHES[@]/#/$NATIVE/}" "${OWN_GODOT_PATCHES[@]/#/$ROOT/tools/runtime/engine-patches/}")
patch_tree "$GODOT" "" "${godot_series[@]/%/.patch}"
echo "Building Godot (a few minutes the first time)..."
(cd "$GODOT" && scons -j"$JOBS" platform=android target=template_release arch=arm64 \
  ndk_platform=android-24 module_mono_enabled=yes optimize=speed scu_build=yes scu_limit=6 \
  debug_symbols=no lto=none progress=no swappy=yes \
  'ccflags=-mtune=cortex-a76 -fdata-sections' 'linkflags=-Wl,--icf=safe') > "$CACHE/godot-build.log" 2>&1 ||
  die "Godot build failed, see $CACHE/godot-build.log"
ENGINE_SO="$GODOT/platform/android/java/lib/libs/release/arm64-v8a/libgodot_android.so"
jni="$("$TOOLS/llvm-nm" -D --defined-only -j "$ENGINE_SO" | grep -E '^Java_|^JNI_O|^godot_.*init' | sort | shasum -a 256 | cut -d' ' -f1)"
[[ "$jni" == "$GODOT_JNI_SHA" ]] || die "Godot exports other JNI functions than the release's engine: $jni"
"$TOOLS/llvm-strip" --strip-unneeded -o "$OUT/libgodot_android.so" "$ENGINE_SO"

# 3. Mono -------------------------------------------------------------------------
mono_series=("${MONO_PATCHES[@]/#/$NATIVE/}" "${OWN_MONO_PATCHES[@]/#/$ROOT/tools/runtime/engine-patches/}")
patch_tree "$MONO" "src/mono src/native eng/native" "${mono_series[@]/%/.patch}"
obj="$MONO/artifacts/obj"
mkdir -p "$obj" "$MONO_BUILD"
# CMake alone writes placeholder versions here. Same content, same date: no rebuild.
version_file() {
  cat > "$MONO_BUILD/$1"
  cmp -s "$MONO_BUILD/$1" "$obj/$1" || cp "$MONO_BUILD/$1" "$obj/$1"
}
version_file _version.c <<EOF
static char sccsid[] __attribute__((used)) = "@(#)Version 9.0.7 @Commit: $MONO_COMMIT";
EOF
version_file runtime_version.h <<'EOF'
#define RuntimeFileMajorVersion 9
#define RuntimeFileMinorVersion 0
#define RuntimeFileBuildVersion 725
#define RuntimeFileRevisionVersion 31616
#define RuntimeProductMajorVersion 9
#define RuntimeProductMinorVersion 0
#define RuntimeProductPatchVersion 7
#define RuntimeProductVersion 9.0.7
EOF
flags="-fpic -fstack-protector-strong -DANDROID64 -DL_cuserid=9 -D__POSIX_VISIBLE=201002 -DSK_RELEASE -DNDEBUG -UDEBUG"
flags+=" -ffile-prefix-map=\"$CACHE\"=. -ffile-prefix-map=\"$NDK\"=ndk -mtune=cortex-a710 -moutline-atomics"
echo "Building Mono..."
{
  cmake -G Ninja -S "$MONO/src/mono" -B "$MONO_BUILD" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$MONO_BUILD/install" -DCMAKE_INSTALL_LIBDIR=lib \
    -DGC_SUSPEND=hybrid -DMONO_LIB_NAME=monosgen-2.0 -DMONO_SHARED_LIB_NAME=monosgen-2.0 \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_NDK="$NDK" \
    -DANDROID_STL=none '-DANDROID_CPP_FEATURES=no-rtti no-exceptions' \
    -DANDROID_PLATFORM=android-24 -DANDROID_ABI=arm64-v8a -DENABLE_MINIMAL=ssa,logging \
    -DFEATURE_PERFTRACING_PAL_TCP=1 -DFEATURE_PERFTRACING_DISABLE_DEFAULT_LISTEN_PORT=1 \
    -DMONO_COMPONENTS_RID=android-arm64 -DCLR_CMAKE_HOST_ARCH=arm64 \
    -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags" -DCLR_CMAKE_KEEP_NATIVE_SYMBOLS=true &&
  cmake --build "$MONO_BUILD" -j"$JOBS" --target monosgen-shared "${MONO_COMPONENTS[@]}"
} > "$CACHE/mono-build.log" 2>&1 || die "Mono build failed, see $CACHE/mono-build.log"

# Beyond the performance controls, exactly the exports of the Mono it replaces.
exports="$MONO_BUILD/exports.txt"
: > "$exports"
controls=(mono_sts2_{warm_token,cctor_completed,collect_step,prejit_method,jit_profile}_v1)
for target in monosgen-2.0 "${MONO_COMPONENTS[@]}"; do
  lib="lib$target.so"
  "$TOOLS/llvm-strip" --strip-unneeded -o "$OUT/$lib" "$MONO_BUILD/mono/mini/$lib"
  echo "$lib" >> "$exports"
  "$TOOLS/llvm-nm" -D --defined-only -j "$OUT/$lib" | sort > "$MONO_BUILD/lib-exports.txt"
  if [[ "$target" == monosgen-2.0 ]]; then
    for symbol in "${controls[@]}"; do
      grep -Fxq "$symbol" "$MONO_BUILD/lib-exports.txt" || die "Mono lacks $symbol"
    done
    grep -Fxvf <(printf '%s\n' "${controls[@]}") "$MONO_BUILD/lib-exports.txt" >> "$exports"
  else
    cat "$MONO_BUILD/lib-exports.txt" >> "$exports"
  fi
done
[[ "$(sha "$exports")" == "$MONO_EXPORTS_SHA" ]] || die "Mono exports differ from the release's, see $exports"

# 4. Stage ------------------------------------------------------------------------
STAGE="$CACHE/aar-stage"
rm -rf "$STAGE" && mkdir -p "$STAGE/jni/arm64-v8a" "$STAGE/classes"
cp "$OUT/libgodot_android.so" "$STAGE/jni/arm64-v8a/"
LIB_CLASS='org/godotengine/godot/GodotLib.class'
GL_CLASS='org/godotengine/godot/gl/GLSurfaceView$GLThread.class'
unzip -q -o "$AAR" classes.jar -d "$STAGE"
(cd "$STAGE/classes" && unzip -q -o ../classes.jar "$LIB_CLASS" "$GL_CLASS")
if ! grep -q sts2AfterSwap "$STAGE/classes/$LIB_CLASS"; then
  "$JAVA_HOME/bin/java" --add-exports java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED \
    "$ROOT/tools/runtime/godot-swap/PatchSwapHook.java" "$STAGE/classes/$LIB_CLASS" "$STAGE/classes/$GL_CLASS"
  (cd "$STAGE/classes" && zip -q -u ../classes.jar "$LIB_CLASS" "$GL_CLASS")
fi
(cd "$STAGE" && zip -q "$AAR" classes.jar jni/arm64-v8a/libgodot_android.so)
cp "$OUT"/libmono*.so "$JNI/"

LICENSES="$ASSETS/native-licenses"
mkdir -p "$LICENSES"
cp "$GODOT/LICENSE.txt" "$LICENSES/Godot.txt"
cp "$GODOT/COPYRIGHT.txt" "$LICENSES/Godot-third-party.txt"
cp "$GODOT/thirdparty/swappy-frame-pacing/LICENSE" "$LICENSES/Swappy.txt"
cp "$MONO/LICENSE.TXT" "$LICENSES/Mono.txt"
cp "$MONO/THIRD-PARTY-NOTICES.TXT" "$LICENSES/Mono-third-party.txt"

python3 - "$ASSETS/runtime_manifest.json" "$UPSTREAM_COMMIT" \
  "$(sha "$OUT/libgodot_android.so")" "$(sha "$OUT/libmonosgen-2.0.so")" <<'PY'
import json, sys
path, commit, godot, mono = sys.argv[1:]
data = json.load(open(path))
data.update(engine_patches=commit, libgodot_android_sha256=godot, libmonosgen_sha256=mono)
with open(path, "w") as out:
    json.dump(data, out, indent=2)
    out.write("\n")
PY
echo "Engine and Mono from source staged into $AAR and $JNI"

# 5. CoreCLR ------------------------------------------------------------------------
mkdir -p "$CACHE/coreclr"
DOTNET_BIN="$DOTNET" python3 "$ROOT/tools/runtime/stage-coreclr.py" \
  --upstream "$UP" --cache "$CACHE/coreclr" --app "$APP" --clang "$TOOLS/aarch64-linux-android24-clang"
