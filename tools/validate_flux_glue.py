#!/usr/bin/env python3
"""Small offline Kotlin checks against existing debug classes; no Gradle/APK/device work.

Requires the already populated Gradle/Android caches and a prior debug build.
This validates changed source bindings, not a fresh full Android build.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CACHE = Path.home() / ".gradle/caches/modules-2/files-2.1"


def jar(group, artifact, version):
    matches = list((CACHE / group / artifact / version).glob("*/*.jar"))
    if len(matches) != 1:
        raise SystemExit(f"Missing/ambiguous cached dependency: {artifact} {version}")
    return matches[0]


def run_checked(command, timeout):
    result = subprocess.run(command, capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        print((result.stdout + result.stderr)[:5000])
        raise SystemExit(result.returncode)
    print(result.stdout)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bindings", action="store_true", help="Also compile the changed Android bindings with a 384 MiB JVM heap cap")
    args = parser.parse_args()
    kotlin = "2.2.20"
    stdlib = jar("org.jetbrains.kotlin", "kotlin-stdlib", kotlin)
    annotations = jar("org.jetbrains", "annotations", "13.0")
    coroutines = jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0")
    compiler = [jar("org.jetbrains.kotlin", "kotlin-compiler-embeddable", kotlin), stdlib,
                jar("org.jetbrains.kotlin", "kotlin-script-runtime", kotlin),
                jar("org.jetbrains.kotlin", "kotlin-reflect", "2.0.21"), coroutines, annotations]
    tests = [jar("org.json", "json", "20180813"), jar("junit", "junit", "4.13.2"),
             jar("org.hamcrest", "hamcrest-core", "1.3")]
    bc = jar("org.bouncycastle", "bcprov-jdk18on", "1.86")
    built = ROOT / "app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
    java = ROOT / "app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
    if not built.is_dir() or not java.is_dir():
        raise SystemExit("Existing debug classes are required; this helper will not build them")
    zxing = jar("com.google.zxing", "core", "3.5.4")
    classpath = [stdlib, annotations, bc, jar("org.bouncycastle", "bcpkix-jdk18on", "1.86"), jar("org.bouncycastle", "bcutil-jdk18on", "1.86"), zxing, built, java, *tests]
    sdk = Path(os.environ.get("ANDROID_HOME") or Path.home() / ".android-sdk")
    android = sdk / "platforms/android-36/android.jar"
    if not android.is_file():
        raise SystemExit("Existing SDK 36 is required for source binding validation")
    classpath.append(android)
    package = "cl/villagranquiroz/ohm_launcher"
    source = ROOT / "app/src/main/kotlin" / package
    test_source = ROOT / "app/src/test/kotlin" / package
    test_names = ("LinkSecureTest", "HerdrIntentTest", "FluxBasicPacketTest", "FluxOfficialShareCompatibilityTest", "FluxIncomingShareTest", "OmarchyQrTest", "FluxHerdrTest", "FluxControlFramesTest", "HerdrStoreTest", "HerdrJournalFileTest", "HerdrJournalDescriptorOwnershipTest", "DesktopConfigEditorTest", "PeerConfigEditorTest", "LauncherSettingsTest", "OmarchyPeerClientTest", "OmarchyHttpLinkTest", "LocalApiServerTest")
    source_names = ("LinkSecure.kt", "OmarchyTheme.kt", "DistributionPolicy.kt", "FluxBasicPacket.kt", "FluxWire.kt", "FluxIncomingFile.kt", "FluxIncomingShare.kt", "OmarchyPeer.kt", "OmarchyQr.kt", "FluxHerdr.kt", "FluxControlFrames.kt", "HerdrStore.kt", "HerdrJournalIo.kt", "DesktopConfigEditor.kt", "PeerConfigEditor.kt", "LauncherSettings.kt", "LauncherSettingsStore.kt", "OmarchyPeerClient.kt", "OmarchyHttpLink.kt", "LocalApiServer.kt")
    with tempfile.TemporaryDirectory(prefix="ohm-flux-glue-check-") as directory:
        output = Path(directory) / "classes"
        command = ["java", "-Xmx256m", "-cp", os.pathsep.join(map(str, compiler)),
                   "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17",
                   "-Xfriend-paths=" + str(built), "-classpath", os.pathsep.join(map(str, classpath)),
                   "-d", str(output), *[str(source / name) for name in source_names],
                   *[str(test_source / (name + ".kt")) for name in test_names]]
        run_checked(command, timeout=60)
        run_checked(["java", "-Xmx128m", "-cp", os.pathsep.join(map(str, [output, *classpath])),
                        "org.junit.runner.JUnitCore", *["cl.villagranquiroz.ohm_launcher." + name for name in test_names]],
                       timeout=30)
        if args.bindings:
            resource = ROOT / "app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar"
            if not android.is_file() or not resource.is_file():
                raise SystemExit("Existing SDK 36 and debug resource jar are required")
            # Reuse only local cached AAR classes and normal dependency jars.
            aar = list((Path.home() / ".gradle/caches/9.1.0/transforms").glob("*/transformed/*/jars/classes.jar"))
            normal = [jar("org.jetbrains.kotlinx", "kotlinx-coroutines-android", "1.9.0"),
                      jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.9.0"),
                      jar("androidx.lifecycle", "lifecycle-common", "2.7.0"),
                      jar("androidx.arch.core", "core-common", "2.2.0"),
                      jar("androidx.annotation", "annotation-jvm", "1.9.1"),
                      jar("androidx.collection", "collection-jvm", "1.4.2"),
                      jar("com.google.zxing", "core", "3.5.4"),
                      jar("org.bouncycastle", "bcpkix-jdk18on", "1.86"),
                      jar("org.bouncycastle", "bcutil-jdk18on", "1.86")]
            changed = [source / name for name in (*source_names, "FluxIdentity.kt", "FluxSession.kt", "FluxLanResponder.kt", "OmarchyQrActivity.kt", "MainActivity.kt", "NativeLauncherView.kt", "OmiAvatarView.kt", "ClipboardMonitorService.kt")]
            command[1] = "-Xmx384m"
            command[command.index("-classpath") + 1] = os.pathsep.join(map(str, [android, resource, *classpath, *aar, *normal]))
            command = command[:command.index("-d") + 2] + list(map(str, changed))
            run_checked(command, timeout=60)
            print("Changed Android bindings compiled against existing cached debug classes (no APK built).")


if __name__ == "__main__":
    main()
