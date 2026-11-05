#!/usr/bin/env python3
"""Build Ohm's AArch64 PRoot runtime from the hash-pinned upstream sources.

Fetches the three source archives pinned in prepare_arch_runtime.SOURCE_ARCHIVES (sha256
verified before anything is unpacked) into a new private directory, builds them with the
Android NDK pinned below following the Termux recipes in third_party/arch-runtime/recipes,
and leaves libproot.so, libproot-loader.so, libtalloc.so and libandroid-shmem.so plus a
manifest.json there. With --install they are copied to app/src/main/jniLibs/arm64-v8a.

Build steps follow Omalauncher's scripts/fetch-proot.sh (Simon Schubert and contributors,
MIT, revision 54f7228003c5c7c1ae9330f68727b0d6262801f0), including its PRoot patch
0001-getresuid-32-bit-ids.patch, read from the pinned submodule and hash checked. PRoot
(GPL-2.0), talloc (LGPL-3.0-or-later) and libandroid-shmem (BSD-3-Clause) keep their own
licenses; this script is Ohm integration code by Andres Villagran.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import prepare_arch_runtime as pinned  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
NDK_VERSION = "28.2.13676358"  # app/build.gradle.kts ndkVersion
API = 24  # Ohm's minSdk, as Termux builds these packages
PROOT_VERSION = "5.1.107.96"
PATCH = ROOT / "third_party/omalauncher/upstream/patches/proot/0001-getresuid-32-bit-ids.patch"
PATCH_SHA256 = "1cc965895476af8c82fab7399c94b1fe6763c0be440f1be2c855da5984935353"
PATCH_REVISION = "54f7228003c5c7c1ae9330f68727b0d6262801f0"
# libandroid-shmem's key symlinks; Termux's own build points at its prefix. Ohm's guest tmp.
SHMEM_TMP = "/data/data/cl.villagranquiroz.ohm_launcher/files/linux/tmp/"
HARDENING_CFLAGS = "-fstack-protector-strong -Oz"
HARDENING_LDFLAGS = "-Wl,-z,relro,-z,now -Wl,-z,max-page-size=16384"
OUTPUTS = ("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so")
ALLOWED_NEEDED = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libtalloc.so", "libandroid-shmem.so"}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def safe_member(name: str) -> str:
    """A relative archive path without empty, '.' or '..' components."""
    name = name.rstrip("/")
    parts = name.split("/")
    if not name or name.startswith("/") or "\\" in name or any(p in ("", ".", "..") for p in parts):
        raise ValueError(f"Unsafe archive member: {name!r}")
    return name


def unpack(archive: bytes, kind: str, into: Path) -> None:
    into.mkdir()
    if kind == "zip":
        with zipfile.ZipFile(io.BytesIO(archive)) as z:
            for info in z.infolist():
                name = safe_member(info.filename)
                mode = (info.external_attr >> 16) & 0o170000
                if mode == 0o120000:
                    raise ValueError("Links are not expected in the source zip")
                target = into / name
                if info.is_dir():
                    target.mkdir(parents=True, exist_ok=True)
                    continue
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(z.read(info))
                if (info.external_attr >> 16) & 0o111:
                    target.chmod(0o755)
    else:
        with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tar:
            for member in tar.getmembers():
                safe_member(member.name)
            tar.extractall(into, filter="data")


def run(argv: list[str], cwd: Path, env: dict[str, str], log: Path) -> None:
    with log.open("a") as out:
        out.write("$ " + " ".join(argv) + "\n")
        out.flush()
        result = subprocess.run(argv, cwd=cwd, env=env, stdout=out, stderr=subprocess.STDOUT, timeout=900)
    if result.returncode != 0:
        tail = log.read_text(errors="replace").splitlines()[-30:]
        raise RuntimeError("Build step failed: " + " ".join(argv[:3]) + "\n" + "\n".join(tail))


def rename_talloc_soname(data: bytes) -> bytes:
    """libtalloc.so.2 -> libtalloc.so, same length: Android only extracts lib*.so (fetch-proot.sh)."""
    updated, count = pinned.patch_talloc(data)
    if count != 1:
        raise ValueError("Expected exactly one talloc SONAME")
    return updated


def elf_report(path: Path, readelf: str) -> dict:
    data = path.read_bytes()
    if len(data) < 64 or data[:6] != b"\x7fELF\x02\x01" or int.from_bytes(data[18:20], "little") != 183:
        raise ValueError(f"{path.name} is not a little-endian AArch64 ELF64")
    text = subprocess.run([readelf, "-W", "-h", "-l", "-d", str(path)], capture_output=True, check=True,
                          timeout=30, env=dict(os.environ, LC_ALL="C")).stdout.decode()
    needed = re.findall(r"Shared library: \[(.*?)\]", text)
    if set(needed) - ALLOWED_NEEDED:
        raise ValueError(f"{path.name}: unpackaged dependency {set(needed) - ALLOWED_NEEDED}")
    alignments = [int(line.split()[-1], 16) for line in text.splitlines() if line.lstrip().startswith("LOAD ")]
    if not alignments or any(a < 0x4000 for a in alignments):
        raise ValueError(f"{path.name}: LOAD segments are not 16 KiB aligned")
    soname = re.findall(r"Library soname: \[(.*?)\]", text)
    return {"name": path.name, "bytes": len(data), "sha256": sha256(data), "needed": needed,
            "soname": soname[0] if soname else None, "load_alignments": alignments}


def build(output: Path, sdk: Path) -> dict:
    output.mkdir(mode=0o700, parents=False, exist_ok=False)
    ndk = sdk / "ndk" / NDK_VERSION
    tc = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin"
    cc = str(tc / f"aarch64-linux-android{API}-clang")
    if not Path(cc).is_file():
        raise FileNotFoundError(f"NDK {NDK_VERSION} not found under {sdk}")
    patch = PATCH.read_bytes()
    if sha256(patch) != PATCH_SHA256:
        raise ValueError("Pinned Omalauncher PRoot patch changed")
    log = output / "build.log"
    src = output / "src"
    src.mkdir()
    sources = {}
    for name, item in pinned.SOURCE_ARCHIVES.items():
        data = pinned.fetch(item["url"])
        if sha256(data) != item["sha256"]:
            raise ValueError(f"{name}: source archive sha256 mismatch")
        kind = "zip" if item["url"].endswith(".zip") else "tar"
        (output / f"{name}.{kind}").write_bytes(data)
        unpack(data, kind, src / name)
        sources[name] = {"url": item["url"], "sha256": item["sha256"], "bytes": len(data)}

    env = dict(os.environ, LC_ALL="C", PYTHONHASHSEED="1", SOURCE_DATE_EPOCH="0")
    env.pop("LD_PRELOAD", None)
    deps = output / "deps"
    (deps / "include/sys").mkdir(parents=True)
    (deps / "lib").mkdir()
    out = output / "arm64-v8a"
    out.mkdir()

    # libandroid-shmem: its Makefile, as Termux builds it. Stock NDK headers lack Termux's
    # _PATH_TMP and the transitive fcntl.h include.
    shmem = src / "libandroid-shmem" / "libandroid-shmem-0.7"
    shmem_env = dict(env, CFLAGS=f'{HARDENING_CFLAGS} -include fcntl.h -D_PATH_TMP=\\"{SHMEM_TMP}\\"',
                     LDFLAGS=f"{HARDENING_LDFLAGS} -Wl,-soname,libandroid-shmem.so")
    run(["make", "libandroid-shmem.so", f"CC={cc}", f"AR={tc / 'llvm-ar'}"], shmem, shmem_env, log)
    shutil.copy2(shmem / "libandroid-shmem.so", deps / "lib/libandroid-shmem.so")
    shutil.copy2(shmem / "shm.h", deps / "include/sys/shm.h")

    # talloc: waf with the Termux recipe's cross answers.
    talloc = src / "libtalloc" / "talloc-2.5.0"
    recipe = (ROOT / "third_party/arch-runtime/recipes/libtalloc/build.sh").read_text()
    answers = re.search(r"cat <<EOF > cross-answers.txt\n(.*?)\nEOF", recipe, re.S)
    if not answers:
        raise ValueError("cross answers missing from the pinned talloc recipe")
    (talloc / "cross-answers.txt").write_text(answers.group(1) + "\n")
    talloc_env = dict(env, CC=cc, AR=str(tc / "llvm-ar"), CFLAGS=HARDENING_CFLAGS, LDFLAGS=HARDENING_LDFLAGS,
                      PYTHON=sys.executable, JOBS="2")
    run(["sh", "./configure", "--prefix=/usr", "--disable-rpath", "--disable-python", "--cross-compile",
         "--cross-answers=cross-answers.txt"], talloc, talloc_env, log)
    run([sys.executable, "./buildtools/bin/waf", "build"], talloc, talloc_env, log)
    talloc_lib = rename_talloc_soname((talloc / "bin/default/libtalloc.so").resolve().read_bytes())
    (deps / "lib/libtalloc.so").write_bytes(talloc_lib)
    shutil.copy2(talloc / "talloc.h", deps / "include/talloc.h")

    # PRoot: Termux's recipe plus Omalauncher's patch, loader unbundled (PROOT_LOADER is always set).
    proot = src / "proot" / f"proot-{PROOT_VERSION}"
    run(["patch", "-p1", "--forward", "-i", str(PATCH)], proot, env, log)
    proot_env = dict(env, CFLAGS=f"{HARDENING_CFLAGS} -Wno-error=implicit-function-declaration",
                     CPPFLAGS=f'-I{deps / "include"} -DARG_MAX=131072 -DVERSION=\\"{PROOT_VERSION}\\"',
                     LDFLAGS=f"-L{deps / 'lib'} -Wl,--as-needed {HARDENING_LDFLAGS}",
                     PROOT_UNBUNDLE_LOADER="/unused")
    make = ["make", "-C", "src", "-j2", "PROOT_WITH_LIBANDROID_SHMEM=true", f"CC={cc}", f"LD={cc}",
            f"STRIP={tc / 'llvm-strip'}", f"OBJCOPY={tc / 'llvm-objcopy'}", f"OBJDUMP={tc / 'llvm-objdump'}"]
    run(make + ["loader/loader"], proot, proot_env, log)
    # The makefile needs the host's GNU awk for this offset; compute it with the NDK's readelf.
    symbols = subprocess.run([str(tc / "llvm-readelf"), "-s", str(proot / "src/loader/loader")],
                             capture_output=True, check=True, timeout=30).stdout.decode()
    table = {}
    for row in symbols.splitlines():
        cols = row.split()
        if len(cols) >= 8 and re.fullmatch(r"[0-9a-f]+", cols[1]):
            table[cols[7]] = int(cols[1], 16)
    offset = table["pokedata_workaround"] - table["_start"]
    if offset <= 0:
        raise ValueError("pokedata_workaround not found in the loader")
    (proot / "src/loader/loader-info.c").write_text(
        f"#include <unistd.h>\nconst ssize_t offset_to_pokedata_workaround={offset};\n")
    run(make + ["proot"], proot, proot_env, log)

    shutil.copy2(proot / "src/proot", out / "libproot.so")
    shutil.copy2(proot / "src/loader/loader", out / "libproot-loader.so")
    shutil.copy2(deps / "lib/libtalloc.so", out / "libtalloc.so")
    shutil.copy2(deps / "lib/libandroid-shmem.so", out / "libandroid-shmem.so")
    for name in ("libproot.so", "libtalloc.so", "libandroid-shmem.so"):
        run([str(tc / "llvm-strip"), "--strip-unneeded", str(out / name)], output, env, log)
    readelf = str(tc / "llvm-readelf")
    libraries = []
    for name in OUTPUTS:
        (out / name).chmod(0o755)
        libraries.append(elf_report(out / name, readelf))
    clang = subprocess.run([cc, "--version"], capture_output=True, check=True, timeout=30).stdout.decode().splitlines()[0]
    report = {
        "abi": "arm64-v8a", "api": API, "ndk": NDK_VERSION, "clang": clang, "sources": sources,
        "patches": [{"path": str(PATCH.relative_to(ROOT)), "sha256": PATCH_SHA256, "revision": PATCH_REVISION}],
        "shmem_tmp": SHMEM_TMP, "loader_pokedata_offset": offset, "libraries": libraries,
    }
    (output / "manifest.json").write_text(json.dumps(report, indent=2) + "\n")
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="new private scratch directory; must not exist")
    parser.add_argument("--sdk", type=Path, default=Path(os.environ.get("ANDROID_HOME", Path.home() / ".android-sdk")))
    parser.add_argument("--install", action="store_true", help="copy the libraries to app/src/main/jniLibs/arm64-v8a")
    args = parser.parse_args()
    os.umask(0o077)
    report = build(args.output, args.sdk)
    if args.install:
        target = ROOT / "app/src/main/jniLibs/arm64-v8a"
        for name in OUTPUTS:
            shutil.copyfile(args.output / "arm64-v8a" / name, target / name)
            (target / name).chmod(0o644)
    print(json.dumps({"output": str(args.output.resolve()), "libraries": report["libraries"],
                      "installed_into_jniLibs": args.install}, indent=2))


if __name__ == "__main__":
    main()
