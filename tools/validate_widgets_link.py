#!/usr/bin/env python3
"""Offline JVM gate for OWL, AppWidget binding and Link mTLS; no APK or device access.

Compiles actual sources using cached Kotlin jars and SDK 36, without Gradle or
previously built classes. Android Keystore calls and Android views are not run.
Scratch output stays on disk under /var/tmp (override with --scratch-root).
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CACHE = Path.home() / ".gradle/caches/modules-2/files-2.1"
PACKAGE = "cl/villagranquiroz/ohm_launcher"


def jar(group, artifact, version):
    matches = list((CACHE / group / artifact / version).glob("*/*.jar"))
    if len(matches) != 1:
        raise SystemExit(f"Missing/ambiguous cached dependency: {artifact} {version}")
    return matches[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scratch-root", type=Path, default=Path("/var/tmp"))
    parser.add_argument("--fixture-bc-version", default="1.86",
                        help="Cached Bouncy Castle version for synthetic test certificates only")
    args = parser.parse_args()
    stdlib = jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.2.20")
    annotations = jar("org.jetbrains", "annotations", "13.0")
    compiler = [jar("org.jetbrains.kotlin", "kotlin-compiler-embeddable", "2.2.20"),
                stdlib, annotations,
                jar("org.jetbrains.kotlin", "kotlin-script-runtime", "2.2.20"),
                jar("org.jetbrains.kotlin", "kotlin-reflect", "2.0.21"),
                jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0")]
    sdk = Path(os.environ.get("ANDROID_HOME", str(Path.home() / ".android-sdk")))
    android = sdk / "platforms/android-36/android.jar"
    if not android.is_file():
        raise SystemExit("Existing Android SDK 36 is required")
    dependencies = [stdlib, annotations, android,
                    jar("junit", "junit", "4.13.2"),
                    jar("org.hamcrest", "hamcrest-core", "1.3"),
                    *[jar("org.bouncycastle", name, args.fixture_bc_version)
                      for name in ("bcprov-jdk18on", "bcpkix-jdk18on", "bcutil-jdk18on")]]
    source = ROOT / "app/src/main/kotlin"
    tests = ROOT / "app/src/test/kotlin"
    names = ["AppWidgetContractTest", "OwlWidgetProgramTest", "OwlWidgetStoreTest", "LinkQrRouteTlsTest",
             "LinkQrResumeTest", "LinkQrEndpointMetadataTest", "LinkQrHostRoutingTest"]
    sources = [source / PACKAGE / (name + ".kt") for name in (
        "AppWidgetContract", "OwlWidgetProgram", "OwlWidgetStore", "LinkPairQr", "LinkQrCoreAndroidIdentity",
        "LinkQrCoreAuthority", "LinkQrCoreBase64", "LinkQrCoreEndpoints", "LinkQrCoreEndpointsStore",
        "LinkQrCoreJson", "LinkQrCoreLifecycle", "LinkQrCoreProtocol",
        "LinkQrCoreStorage", "LinkQrCoreTlsClient", "LinkQrT3", "LinkQrT3Env",
        "LinkQrT3DirectClient", "T3ProtocolClient")]
    sources += sorted((source / "dev/omalauncher/widgets/lang").glob("*.kt"))
    sources += [tests / PACKAGE / (name + ".kt") for name in names]
    sources += [tests / "dev/omalauncher/widgets/lang/LangTest.kt"]
    with tempfile.TemporaryDirectory(prefix="ohm-widgets-link-", dir=args.scratch_root) as scratch:
        output = Path(scratch) / "classes"
        subprocess.run(["java", "-Xmx512m", "-cp", os.pathsep.join(map(str, compiler)),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                        "-jvm-target", "17", "-classpath", os.pathsep.join(map(str, dependencies)),
                        "-d", str(output), *map(str, sources)], check=True, cwd=ROOT, timeout=120)
        subprocess.run(["java", "-Xmx256m", "-cp", os.pathsep.join(map(str, [output, *dependencies])),
                        "org.junit.runner.JUnitCore",
                        *[PACKAGE.replace("/", ".") + "." + name for name in names],
                        "dev.omalauncher.widgets.lang.LangTest"], check=True, cwd=ROOT / "app", timeout=120)
    print("JVM gate passed; Android views, APK packaging and phone/desktop E2E remain unverified.")
    print(f"Synthetic certificates used Bouncy Castle {args.fixture_bc_version}; app dependencies unchanged.")


if __name__ == "__main__":
    main()
