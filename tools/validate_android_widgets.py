#!/usr/bin/env python3
"""Compile and test native widget views offline, using an explicit Robolectric classpath.

Uses real widget sources, packaged OWL assets and aapt2-linked string resources.
The isolated manifest is for view fixtures; this is not a full app/APK build.
Requires JDK 21, cached Robolectric 4.16.1 and instrumented Android 24/36 jars.
Never fetches dependencies, starts an emulator or accesses a phone.
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

from validate_widgets_link import CACHE, PACKAGE, ROOT, jar


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime-classpath", type=Path, required=True,
                        help="File containing the resolved Robolectric runtime classpath, separated by os.pathsep")
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--sdk-root", type=Path,
                        default=Path(os.environ.get("ANDROID_HOME", str(Path.home() / ".android-sdk"))))
    parser.add_argument("--robolectric-sdks", type=Path,
                        default=Path.home() / ".m2/repository/org/robolectric/android-all-instrumented")
    parser.add_argument("--scratch-root", type=Path, default=Path("/var/tmp"))
    args = parser.parse_args()
    java = args.java_home / "bin/java" if args.java_home else Path(shutil.which("java") or "java").resolve()
    javac = java.with_name("javac")
    version = subprocess.run([str(java), "-version"], capture_output=True, text=True, check=True)
    if 'version "21.' not in version.stderr + version.stdout:
        raise SystemExit("JDK 21 is required; select its directory with --java-home")
    android = args.sdk_root / "platforms/android-36/android.jar"
    aapt = args.sdk_root / "build-tools/36.0.0/aapt2"
    sdks = []
    for version in ["7.0.0_r1-robolectric-r1-i7", "16-robolectric-13921718-i7"]:
        path = args.robolectric_sdks / version / f"android-all-instrumented-{version}.jar"
        if not path.is_file():
            raise SystemExit(f"Missing cached Robolectric SDK: {path}")
        sdks.append(path)
    archives = [Path(p) for p in args.runtime_classpath.read_text().strip().split(os.pathsep)]
    for artifact in ["core", "core-ktx"]:
        matches = list((CACHE / "androidx.core" / artifact / "1.17.0").glob("*/*.aar"))
        if len(matches) != 1:
            raise SystemExit(f"Missing/ambiguous cached AndroidX AAR: {artifact} 1.17.0")
        archives += matches
    for path in [android, aapt, javac, *archives]:
        if not path.is_file():
            raise SystemExit(f"Missing local input: {path}")
    stdlib = jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.2.20")
    annotations = jar("org.jetbrains", "annotations", "13.0")
    compiler = [jar("org.jetbrains.kotlin", "kotlin-compiler-embeddable", "2.2.20"), stdlib, annotations,
                jar("org.jetbrains.kotlin", "kotlin-script-runtime", "2.2.20"),
                jar("org.jetbrains.kotlin", "kotlin-reflect", "2.0.21"),
                jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0")]
    def run(command):
        subprocess.run(list(map(str, command)), check=True, cwd=ROOT / "app", timeout=120)

    with tempfile.TemporaryDirectory(prefix="ohm-android-widgets-", dir=args.scratch_root) as directory:
        scratch = Path(directory)
        output = scratch / "classes"
        output.mkdir()
        classpath = [output, stdlib, annotations, android]
        for index, path in enumerate(archives):
            if path.suffix == ".aar":
                extracted = scratch / f"dependency-{index}.jar"
                with zipfile.ZipFile(path) as archive:
                    extracted.write_bytes(archive.read("classes.jar"))
                classpath.append(extracted)
            else:
                classpath.append(path)
        manifest = scratch / "AndroidManifest.xml"
        manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
                            'package="cl.villagranquiroz.ohm_launcher"><uses-sdk android:minSdkVersion="24" '
                            'android:targetSdkVersion="36"/><application/></manifest>')
        resources = ROOT / "app/src/main/res"
        assets = ROOT / "app/src/main/assets"
        run([aapt, "compile", "-o", scratch / "res.zip", resources / "values/strings.xml",
             resources / "values/owl_widgets.xml"])
        run([aapt, "link", "-I", android, "--manifest", manifest, "--java", scratch / "gen",
             "-A", assets, "-o", scratch / "resources.ap_", scratch / "res.zip"])
        run([javac, "-d", output, scratch / "gen" / PACKAGE / "R.java"])
        config = output / "com/android/tools/test_config.properties"
        config.parent.mkdir(parents=True)
        config.write_text(f"android_merged_manifest={manifest}\nandroid_merged_assets={assets}\n"
                          f"android_merged_resources={resources}\nandroid_resource_apk={scratch / 'resources.ap_'}\n"
                          "android_custom_package=cl.villagranquiroz.ohm_launcher\n")
        source = ROOT / "app/src/main/kotlin"
        sources = [source / PACKAGE / (name + ".kt") for name in
                   ["AppWidgetContract", "AndroidAppWidgetHostController", "OwlWidgetProgram", "OwlWidgetStore", "OwlWidgetView", "NerdFont"]]
        sources += sorted((source / "dev/omalauncher/widgets/lang").glob("*.kt"))
        tests = ["AndroidAppWidgetHostControllerTest", "OwlWidgetViewTest"]
        sources += [ROOT / "app/src/test/kotlin" / PACKAGE / (name + ".kt") for name in tests]
        run([java, "-Xmx512m", "-cp", os.pathsep.join(map(str, compiler)),
             "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17",
             "-classpath", os.pathsep.join(map(str, classpath)), "-d", output, *sources])
        sdk_directory = scratch / "sdks"
        sdk_directory.mkdir()
        for path in sdks:
            (sdk_directory / path.name).symlink_to(path.resolve())
        run([java, "-Xmx768m", "--add-opens=java.base/java.net=ALL-UNNAMED", "-Drobolectric.offline=true",
             f"-Drobolectric.dependency.dir={sdk_directory}", "-cp", os.pathsep.join(map(str, classpath)),
             "org.junit.runner.JUnitCore", *[PACKAGE.replace("/", ".") + "." + name for name in tests]])
    print("Native widget view gate passed; MainActivity, full packaging and hardware E2E remain unverified.")


if __name__ == "__main__":
    main()
