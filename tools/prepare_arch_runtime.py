#!/usr/bin/env python3
"""Prepare (never execute/install) pinned Arch host libraries in a private directory.

Packaging reference: Omalauncher, Simon Schubert and contributors, MIT,
73d981290037819870743f8b1be3fbc4604cc031/scripts/fetch-proot.sh.
The downloaded components retain their own GPL/LGPL/BSD licenses. This tool
is Ohm integration code by Andres Villagran, not the author of those runtimes.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import re
from pathlib import Path, PurePosixPath
import subprocess
import tarfile
import urllib.request

REFERENCE = "73d981290037819870743f8b1be3fbc4604cc031"
REPOSITORY = "https://packages.termux.dev/apt/termux-main/"
PREFIX = "data/data/com.termux/files/usr/"
MAX_DOWNLOAD = 8 * 1024 * 1024
MAX_CONTENT = 32 * 1024 * 1024
PACKAGES = (
    ("proot", "pool/main/p/proot/proot_5.1.107.96_aarch64.deb",
     "8199dca06dccb693ec09fb1759e3e1ad08b4863f0c11c612f89c20bd9ecdc1a0", "GPL-2.0",
     "https://github.com/termux/proot"),
    ("libtalloc", "pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb",
     "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7", "LGPL-3.0",
     "https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz"),
    ("libandroid-shmem", "pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb",
     "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6", "BSD-3-Clause",
     "https://github.com/termux/libandroid-shmem"),
)
PAYLOADS = {
    "proot": {"libproot.so": PREFIX + "bin/proot", "libproot-loader.so": PREFIX + "libexec/proot/loader"},
    "libtalloc": {"libtalloc.so": PREFIX + "lib/libtalloc.so.2"},
    "libandroid-shmem": {"libandroid-shmem.so": PREFIX + "lib/libandroid-shmem.so"},
}
SOURCE_ARCHIVES = {
    "proot": {
        "url": "https://github.com/termux/proot/archive/v5.1.107.96.zip",
        "sha256": "75f654fe60dea92dabff2bf083ae8bfe4f91baa6a1a374786a6bf391015eebaa",
        "recipe_commit": "de39661946f7e8175b5dd0755121fa28cb0aebd1",
        "recipe_license": "GPL-2.0",
    },
    "libtalloc": {
        "url": "https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz",
        "sha256": "912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007",
        "recipe_commit": "bddd9721910e56bc36412a764b4b4f7bbdbb1eb1",
        "recipe_license": "GPL-3.0",
        "library_notice": "LGPL-3.0-or-later",
    },
    "libandroid-shmem": {
        "url": "https://github.com/termux/libandroid-shmem/archive/refs/tags/v0.7.tar.gz",
        "sha256": "1e5ff8459bc0a8c229dd8a94b27d119987e09ef3414331c2b5ebfff20b98e867",
        "recipe_commit": "b25e257208da6d2e8b558b8a2b51762158a2e806",
        "recipe_license": "BSD-3-Clause",
    },
}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verified_bytes(data: bytes, expected: str) -> bytes:
    if not data or len(data) > MAX_DOWNLOAD or sha256(data) != expected:
        raise ValueError("Pinned package size/hash verification failed")
    return data


def member_name(value: str) -> str:
    if value.startswith("./"):
        value = value[2:]
    parts = value.split("/")
    if not value or value.startswith("/") or any(p in ("", ".", "..") for p in parts):
        raise ValueError("Invalid archive member path")
    return value


def archive_index(data: bytes) -> dict[str, tuple[str, bytes | str]]:
    index: dict[str, tuple[str, bytes | str]] = {}
    total = 0
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:*") as archive:
        for count, info in enumerate(archive, 1):
            if count > 10000 or info.size < 0 or info.size > MAX_CONTENT:
                raise ValueError("Archive entry limit exceeded")
            total += info.size
            if total > MAX_CONTENT:
                raise ValueError("Archive expansion limit exceeded")
            if info.isdir():
                continue
            name = member_name(info.name)
            if name in index:
                raise ValueError("Duplicate archive member")
            # No filesystem extraction occurs: only fixed executable/library members
            # and the talloc alias target are retained as bounded bytes.
            selected = name in {v for paths in PAYLOADS.values() for v in paths.values()}
            selected |= name.startswith(PREFIX + "lib/libtalloc.so.")
            if not selected:
                index[name] = ("ignored", b"")
            elif info.isfile():
                stream = archive.extractfile(info)
                if stream is None:
                    raise ValueError("Missing archive member content")
                content = stream.read(MAX_CONTENT + 1)
                if len(content) != info.size:
                    raise ValueError("Archive member size mismatch")
                index[name] = ("file", content)
            elif info.issym() or info.islnk():
                target = info.linkname
                if info.issym():
                    target = str(PurePosixPath(name).parent / target)
                index[name] = ("link", member_name(target))
            else:
                raise ValueError("Unsupported selected archive member")
    return index


def resolve(index: dict[str, tuple[str, bytes | str]], name: str) -> bytes:
    seen = set()
    for _ in range(8):
        if name in seen:
            raise ValueError("Cyclic archive link")
        seen.add(name)
        kind, value = index[name]
        if kind == "file":
            assert isinstance(value, bytes)
            return value
        if kind != "link" or not isinstance(value, str):
            raise ValueError("Required payload is not a regular file")
        name = value
    raise ValueError("Archive link depth exceeded")


def patch_talloc(data: bytes) -> tuple[bytes, int]:
    original, replacement = b"libtalloc.so.2\0", b"libtalloc.so\0\0\0"
    count = data.count(original)
    updated = data.replace(original, replacement)
    assert len(updated) == len(data)
    return updated, count


def fetch(url: str) -> bytes:
    with urllib.request.urlopen(url, timeout=30) as response:
        if response.geturl().split(":", 1)[0] != "https":
            raise ValueError("Package transport downgraded")
        data = response.read(MAX_DOWNLOAD + 1)
    return data


def prepare(output: Path) -> dict:
    output.mkdir(mode=0o700, parents=False, exist_ok=False)
    archives = output / "archives"
    libraries = output / "arm64-v8a"
    archives.mkdir(mode=0o700)
    libraries.mkdir(mode=0o700)
    report = {"reference": REFERENCE, "abi": "arm64-v8a", "packages": [], "libraries": [],
              "installed": False, "executed": False, "redistribution_license_review_complete": False}
    for package, relative, expected, license_id, source in PACKAGES:
        data = verified_bytes(fetch(REPOSITORY + relative), expected)
        deb = archives / Path(relative).name
        deb.write_bytes(data)
        listing = subprocess.run(["ar", "t", str(deb)], capture_output=True, check=True, timeout=10).stdout.decode().splitlines()
        members = [n for n in listing if n.startswith("data.tar.") or n == "data.tar"]
        if len(members) != 1:
            raise ValueError("Ambiguous Debian payload archive")
        packed = subprocess.run(["ar", "p", str(deb), members[0]], capture_output=True, check=True, timeout=10).stdout
        index = archive_index(packed)
        report["packages"].append({"name": package, "url": REPOSITORY + relative,
                                   "sha256": expected, "bytes": len(data), "license": license_id, "source": source,
                                   "upstream_source": SOURCE_ARCHIVES[package]})
        for filename, member in PAYLOADS[package].items():
            payload = resolve(index, member)
            original_hash = sha256(payload)
            patches = 0
            if filename in ("libproot.so", "libtalloc.so"):
                payload, patches = patch_talloc(payload)
                if not patches:
                    raise ValueError("Expected pinned talloc dependency/SONAME absent")
            if len(payload) < 64 or payload[:6] != b"\x7fELF\x02\x01" or int.from_bytes(payload[18:20], "little") != 183:
                raise ValueError("Payload is not a little-endian AArch64 ELF64")
            target = libraries / filename
            target.write_bytes(payload)
            target.chmod(0o755)
            elf = subprocess.run(["readelf", "-W", "-h", "-l", "-d", str(target)], capture_output=True,
                                 check=True, timeout=10, env=dict(os.environ, LC_ALL="C")).stdout.decode()
            (output / (filename + ".readelf.txt")).write_text(elf)
            if filename == "libproot.so" and "[libtalloc.so.2]" in elf:
                raise ValueError("Unpatched runtime dependency")
            needed = re.findall(r"Shared library: \[(.*?)\]", elf)
            allowed = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
                       "libtalloc.so", "libandroid-shmem.so"}
            if set(needed) - allowed:
                raise ValueError("Unpackaged native runtime dependency: " + ", ".join(set(needed) - allowed))
            alignments = [int(line.split()[-1], 16) for line in elf.splitlines()
                          if line.lstrip().startswith("LOAD ")]
            if not alignments or any(value < 0x4000 for value in alignments):
                raise ValueError("Native payload lacks 16 KiB LOAD alignment")
            report["libraries"].append({"name": filename, "bytes": len(payload), "sha256": sha256(payload),
                                        "original_sha256": original_hash, "talloc_renames": patches,
                                        "needed": needed, "load_alignments": alignments})
    if len(report["libraries"]) != 4:
        raise ValueError("Incomplete native runtime")
    (output / "manifest.json").write_text(json.dumps(report, indent=2) + "\n")
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="new private scratch directory; must not exist")
    args = parser.parse_args()
    os.umask(0o077)
    report = prepare(args.output)
    print(json.dumps({"output": str(args.output.resolve()), "libraries": report["libraries"],
                      "installed": False, "executed": False}, indent=2))


if __name__ == "__main__":
    main()
