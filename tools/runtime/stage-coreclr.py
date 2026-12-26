#!/usr/bin/env python3
"""Stage CoreCLR 11 beside the Mono runtime make-runtime.sh and make-engine.sh left.

Follows Sts2MobileLauncher's coreclr_runtime.py (MIT) and uses its helpers and
pins. Theirs needs a Linux host and moves Mono's files aside; here Mono's set
stays as it was, so this can run again over its own result:

  assets/dotnet_bcl/            Mono's assemblies, and those both runtimes share
  assets/dotnet_coreclr/        what CoreCLR adds or replaces
  jniLibs/libSystem.*.so        CoreCLR's native half
  jniLibs/libmono9_System.*.so  Mono's, preloaded in its place (GameRuntime.kt)
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

RUNTIME_VERSION = '11.0.1'
RUNTIME = ('microsoft.netcore.app.runtime.android-arm64', RUNTIME_VERSION,
           '1dff3d2fe49fbcfc298399eaee44dd4e7c19a47bebcdcfd701831f2cc30f5a71')
MONOMOD_CORE = ('monomod.core', '1.4.0-prerelease.4',
                '14de8d972957c285916a6243dd93ab01d205ed295d6c6c9c92fb6b966905b36a')
MONOMOD_UTILS = ('monomod.utils', '25.1.0-prerelease.4',
                 'a548d9d0b6defe4e62a7ee72a465d0e05ea776601736dfcb94ecbbb5bceace41')
MONOMOD_LICENSE = '0b64833222e3c6a426ad29362d26334619fe02eaf2b89ea9c37805521896c920'
# MonoMod's exception helper, built against Bionic instead of glibc.
HELPER = 'libsts2_monomod_arm64.so'
HELPER_SOURCES = {
    'asm.i': 'f3c362e88a7bb48b387089fe4b6f3e844c0326006de4063f4305d6426aeac17d',
    'exhelper_linux_macos_arm64.S': '010c739255583bce68031728b6b937ab3f2b45dce91988d6aed9efb9696b67b6',
    'helper_linux_clearcache.c': 'f8f98d464972b48aa4688e461649b38f28fb2d028933a90de9b1c595bb1227f9',
}
MONO_PREFIX = 'libmono9_'
CORELIB = 'System.Private.CoreLib.dll'
# The game's own dependency, not part of the framework.
NOT_FRAMEWORK = {'System.IO.Hashing.dll'}
JAVA_CRYPTO = 'net/dot/'


def stage_managed(up, args, packages, bcl, out):
    """CoreCLR's framework and MonoMod builds, minus files identical to Mono's."""
    with zipfile.ZipFile(packages['runtime']) as pkg:
        managed = {Path(e).name: e for e in pkg.namelist()
                   if e.startswith(up.RID + 'lib/net11.0/') and e.endswith('.dll')}
        framework = {p.name for p in bcl.glob('System.*.dll')} - NOT_FRAMEWORK
        missing = framework - managed.keys()
        if missing or CORELIB not in managed:
            raise ValueError(f'Incomplete runtime pack: {sorted(missing)}')
        for name, entry in managed.items():
            content = pkg.read(entry)
            shared = bcl / name
            if not shared.is_file() or shared.read_bytes() != content:
                (out / name).write_bytes(content)

    # Their tool rewrites MonoMod.Core for Android; its project looks for
    # Mono.Cecil where their launcher keeps it.
    cecil = args.upstream / 'android/assets/dotnet_bcl/Mono.Cecil.dll'
    cecil.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(bcl / 'Mono.Cecil.dll', cecil)
    stock = args.cache / 'MonoMod.Core.dll'
    with zipfile.ZipFile(packages['core']) as pkg:
        up.extract(pkg, 'lib/net11.0/MonoMod.Core.dll', stock)
    subprocess.run([os.environ['DOTNET_BIN'], 'run', '--project', up.HERE / 'CoreClrAndroid',
                    '-c', 'Release', '--', stock, out / 'MonoMod.Core.dll'], check=True)
    with zipfile.ZipFile(packages['utils']) as pkg:
        up.extract(pkg, 'lib/net11.0/MonoMod.Utils.dll', out / 'MonoMod.Utils.dll')


def stage_native(up, args, packages, jni):
    for name in HELPER_SOURCES:
        up.fetch(args.cache, name, f'{up.ARM64}/{name}', HELPER_SOURCES[name])
    subprocess.run([args.clang, '-shared', '-fPIC', '-O2',
                    '-Wl,-z,defs,-z,max-page-size=16384,-soname,' + HELPER,
                    'exhelper_linux_macos_arm64.S', 'helper_linux_clearcache.c', '-lunwind',
                    '-o', jni / HELPER], cwd=args.cache, check=True)

    # Both runtimes look for the same names. Mono's move aside once; their
    # SONAME stays, so a preloaded one answers to the plain name.
    for name in up.NATIVE:
        alias = jni / (MONO_PREFIX + name[len('lib'):])
        if name.startswith('libSystem.') and not alias.exists():
            (jni / name).rename(alias)
    with zipfile.ZipFile(packages['runtime']) as pkg:
        for name in up.NATIVE:
            up.extract(pkg, up.RID + 'native/' + name, jni / name)


def stage_java(up, args, packages, runtime_jar):
    """The TLS classes both native halves call: CoreCLR's, with their two-way trust manager."""
    crypto = args.cache / up.CRYPTO_JAR
    with zipfile.ZipFile(packages['runtime']) as pkg:
        up.extract(pkg, up.RID + 'native/' + up.CRYPTO_JAR, crypto)
    up.stage_crypto_bridge(crypto)
    with tempfile.TemporaryDirectory(dir=runtime_jar.parent) as tmp:
        merged = Path(tmp) / runtime_jar.name
        with zipfile.ZipFile(runtime_jar) as old, zipfile.ZipFile(crypto) as new, \
                zipfile.ZipFile(merged, 'w', zipfile.ZIP_DEFLATED) as jar:
            for name in old.namelist():
                if not name.startswith(JAVA_CRYPTO) and not name.endswith('/'):
                    jar.writestr(name, old.read(name))
            for name in new.namelist():
                jar.writestr(name, new.read(name))
        merged.replace(runtime_jar)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--upstream', type=Path, required=True, help="Sts2MobileLauncher's checkout")
    parser.add_argument('--cache', type=Path, required=True)
    parser.add_argument('--app', type=Path, required=True, help='launcher/app')
    parser.add_argument('--clang', type=Path, required=True)
    args = parser.parse_args()

    sys.dont_write_bytecode = True
    sys.path.insert(0, str(args.upstream / 'tools/android/native'))
    import coreclr_runtime as up

    packages = {'runtime': up.package(args.cache, *RUNTIME),
                'core': up.package(args.cache, *MONOMOD_CORE),
                'utils': up.package(args.cache, *MONOMOD_UTILS)}
    assets = args.app / 'src/main/assets'
    stage_native(up, args, packages, args.app / 'src/main/jniLibs/arm64-v8a')
    stage_java(up, args, packages, args.app / 'libs/runtime-java.jar')

    # Replaced as a whole: a half-staged set would start and then fail.
    dest = assets / 'dotnet_coreclr'
    shutil.rmtree(dest, ignore_errors=True)
    with tempfile.TemporaryDirectory(dir=args.cache) as tmp:
        out = Path(tmp) / dest.name
        out.mkdir()
        stage_managed(up, args, packages, assets / 'dotnet_bcl', out)
        shutil.copytree(out, dest)

    licenses = assets / 'native-licenses'
    licenses.mkdir(exist_ok=True)
    shutil.copyfile(up.fetch(args.cache, 'LICENSE-MonoMod', up.UPSTREAM + '/LICENSE', MONOMOD_LICENSE),
                    licenses / 'MonoMod.txt')
    with zipfile.ZipFile(packages['runtime']) as pkg:
        up.extract(pkg, 'LICENSE.TXT', licenses / 'CoreCLR.txt')
        up.extract(pkg, 'THIRD-PARTY-NOTICES.TXT', licenses / 'CoreCLR-third-party.txt')

    manifest = assets / 'runtime_manifest.json'
    data = json.loads(manifest.read_text())
    data['coreclr'] = RUNTIME_VERSION
    manifest.write_text(json.dumps(data, indent=2) + '\n')
    print(f'CoreCLR {RUNTIME_VERSION}: {len(list(dest.iterdir()))} assemblies beside Mono\'s, in {dest}')


if __name__ == '__main__':
    main()
