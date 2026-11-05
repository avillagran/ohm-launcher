#!/usr/bin/env python3
"""Offline Kotlin/Rust mTLS gate using an explicitly supplied cached Kotlin harness.

This runs disposable library Gateway fixtures, not an installed daemon or phone.
The Kotlin harness must compile the requested test classes and use real variant
BuildConfig. No production state, grants, service installation or dependency fetch.
"""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
CLASSES = ["LinkQrRustInteropTest", "LinkQrRouteTlsTest", "LinkQrEndpointPersistenceTest",
           "LinkQrEndpointMetadataTest", "LinkQrHostRoutingTest", "QuakeManagedTerminalViewTest",
           "QuakeHostManagerViewTest", "QuakeHostStoreTest", "QuakeCommandCenterViewTest"]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inventory(link, harness):
    paths = {harness, Path(__file__).resolve()}
    for crate in [link / "secure-link", link / "secure-link-sources"]:
        paths.update(p for p in crate.rglob("*") if p.is_file() and "target" not in p.parts
                     and (p.suffix in {".rs", ".json"} or p.name in {"Cargo.toml", "Cargo.lock"}))
    paths.update((ROOT / "app/src/main/kotlin").rglob("*.kt"))
    paths.update(ROOT / "app/src/test/kotlin/cl/villagranquiroz/ohm_launcher" / (name + ".kt") for name in CLASSES)
    return {str(p): sha(p) for p in sorted(paths)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin-harness", type=Path, required=True)
    parser.add_argument("--link-root", type=Path, default=ROOT.parent / "omarchy-link")
    args = parser.parse_args()
    harness = args.kotlin_harness.resolve(strict=True)
    link = args.link_root.resolve(strict=True)
    scratch = Path(os.environ["TMPDIR"]).resolve(strict=True)
    gate = Path(tempfile.mkdtemp(prefix="ohm-rust-interop-gate-", dir=scratch))
    before = inventory(link, harness)
    (gate / "inputs.json").write_text(json.dumps(before, indent=2))
    cargo = str(Path.home() / ".cargo/bin/cargo")
    manifest = str(link / "secure-link/Cargo.toml")
    with (scratch / "ohm-link-build.lock").open("a") as lock:
        deadline = time.monotonic() + 120
        while True:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if time.monotonic() >= deadline:
                    raise TimeoutError("Build lock refused before Cargo")
                time.sleep(0.1)
        build = subprocess.run([cargo, "test", "--offline", "--locked", "-j1", "--manifest-path", manifest,
                                "--lib", "--no-run", "--message-format=json"], capture_output=True, text=True, timeout=120)
        (gate / "cargo-build.jsonl").write_text(build.stdout)
        (gate / "cargo-build.stderr").write_text(build.stderr)
        build.check_returncode()
        artifacts = [json.loads(line) for line in build.stdout.splitlines() if line.startswith("{")]
        executable, = [Path(a["executable"]) for a in artifacts if a.get("executable") and
                       a.get("target", {}).get("name") == "omarchy_link_secure" and a["profile"]["test"]]
        subprocess.run([cargo, "build", "--offline", "--locked", "-j1", "--manifest-path", manifest], check=True, timeout=120)
        shutil.copy2(executable, gate / "rust-fixture")
        shutil.copy2(link / "secure-link/target/debug/omarchy-link-secure", gate / "rust-admin")
    binaries = {name: sha(gate / name) for name in ["rust-fixture", "rust-admin"]}
    assert before == inventory(link, harness), "Source changed during build"
    env = os.environ.copy()
    env.update(OHM_RUST_INTEROP_BIN=str(gate / "rust-fixture"), OHM_RUST_ADMIN_BIN=str(gate / "rust-admin"),
               OHM_RUST_INTEROP_SHA256=binaries["rust-fixture"], OHM_RUST_ADMIN_SHA256=binaries["rust-admin"])
    tests = ROOT / "app/src/test/kotlin/cl/villagranquiroz/ohm_launcher"
    expected = sum(len(re.findall(r"@Test\s+fun\s+", (tests / (name + ".kt")).read_text())) for name in CLASSES)
    report = {"scope": "synthetic loopback Kotlin client to Rust library Gateway", "binaries": binaries,
              "expected_tests_per_variant": expected, "variants": {}}
    for variant in ["debug", "playRelease"]:
        env["QUAKE_BUILD_VARIANT"] = variant
        result = subprocess.run(["python3", str(harness), *CLASSES], env=env, cwd=ROOT,
                                capture_output=True, text=True, timeout=180)
        output = result.stdout + result.stderr
        (gate / (variant + ".log")).write_text(output)
        result.check_returncode()
        assert f"OK ({expected} tests)" in output, "Unexpected JUnit total"
        progress, = re.findall(r"^([.IE]+)$", output, re.MULTILINE)
        assert progress == "." * expected, "Skipped, missing or failed JUnit cases"
        assert before == inventory(link, harness), "Source changed during fixture run"
        assert all(sha(gate / name) == value for name, value in binaries.items()), "Frozen executable changed"
        report["variants"][variant] = {"tests": expected, "skipped": 0, "log_sha256": sha(gate / (variant + ".log"))}
    (gate / "report.json").write_text(json.dumps(report, indent=2))
    print(json.dumps({"evidence_directory": str(gate), **report}, indent=2))


if __name__ == "__main__":
    main()
