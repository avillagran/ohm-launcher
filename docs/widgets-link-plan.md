# Widgets and desktop communication

> Current direction (2026-11-01): Omi is now only grouped local o3 work notices
> opening o3; embedded Omi views are hidden. Accessibility reliability is the
> priority. See [current implementation and evidence](omi-notifications-accessibility.md).
> Earlier Herdr-view acceptance steps below are historical and do not define the
> current Omi UX. Link remains independent of Flux; OmaBridge is not yet integrated.

## Integration increment — 2026-11-04

The user explicitly supports integrating both MIT projects, retaining Ohm's menu
and existing elements. OmaLauncher is not limited to a visual reference. The
remaining feature gaps belong to the current host implementation, not a license
or blanket Google Play restriction.

The new local import path uses Android's document picker to read a selected `.owl`
file (strict UTF-8, at most 64 KiB), compiles/validates it, and stores a private
immutable copy under its SHA-256 ID. The persistent catalog combines bundled
clock/battery with up to 64 imported sources. Source hashes are verified on load;
publication syncs the file and directory. Widget placement reads the declared
size/minimum size and preserves existing grid tiles without overlap. No external
catalog/network/download or new dependency is required.

The picker target survives Activity recreation while the document picker is open;
cancellation does nothing. If Activity destruction happens after the URI result
while import IO runs, the old callback does not place a tile into the new Activity;
the durable source remains selectable from its catalog. There is no automatic
retry or duplicate tile insertion.

This is broader than the earlier two-entry catalog, but still not full OWL feature
compatibility. The renderer currently supports display nodes and clock/battery
sources. State/events, reusable components/lists, Canvas, animation, other data
sources and Linux/terminal widgets need real host/runtime support. Imports name
unsupported capabilities instead of silently simulating them or citing Play as a
reason to reject the feature. The upstream language/compiler stays pinned and
unchanged, with MIT notices retained.

The Xiaomi is now available over existing wireless ADB; only read-only diagnosis
was performed. The import/render-lifecycle candidate passed full offline Play
compilation/packaging/signing and 281 tests (zero failures/errors, one unrelated
Rust fixture skip). The six new store tests cover durable re-open/idempotence,
invalid text/size/syntax, capability diagnostics, hash integrity and publication
sync; placement and native-view tests also cover imported sources.

APK SHA-256:
`8f990b1dbb8c593dfdb6e1d27e8517a492fdf6050916c92c0ca7fe4ec4c892b6`.
Signature matches the current phone installation and no requested permission
changed. This new candidate is **not installed**; widget-picker/import/recreation
and screen-off behavior still need a specifically authorized hardware update. See
[the live accessibility diagnosis](omi-notifications-accessibility.md).

## Earlier verification — 2026-11-04, before this increment

This is a partial native integration, not all of OmaLauncher. The pinned MIT OWL
compiler and packaged clock/battery are integrated into Ohm's own desktop/menu;
Android provider widgets use the independent native AppWidget host. The local
catalog contains exactly those two OWL widgets. No general OmaLauncher importer,
external catalog, interactive OWL/Linux widgets or full guest runtime is available.

The declared build dependencies were recovered with authorization on 2026-11-01;
full Play compilation succeeded. The latest correction APK `110528f6…` was installed
and read back on 2026-11-02. It contains both OWL assets and the MIT notice; all
11 provenance hashes match. Existing test reports contain 84 passing cases for
OWL/AppWidget/language within the 234-case gate (233 pass, 1 unrelated Rust skip).
This checkpoint inspects those reports/artifacts without a routine rebuild.

Still pending on hardware: add clock/battery and an Android provider widget,
move/resize, hide/resume desktop, and recreate Activity during binding approval or
cancellation. Confirm exactly one durable widget after approval and none after
cancellation. The installed APK and successful Omi/open-o3 test do not validate
these widget flows. No phone is attached through ADB on 2026-11-04.

The implementation increments below are chronological records. Their old cache,
compilation and installation blockers have been superseded by this checkpoint;
hardware widget checks remain open.


## Scope agreed on 2026-11-01

Use OmaLauncher as the reference for the widget system. Keep Ohm's native menu,
desktop navigation, Omi, settings and Omarchy-link integration. Do not replace
the launcher with upstream's UI. A local Linux guest is a separate optional
project and is not required for ordinary widgets or desktop communication.

## Existing implementation

- The pinned OmaLauncher OWL language lives in `dev/omalauncher/widgets/lang`.
  `third_party/omalauncher/provenance.json` records the revision, hashes and MIT
  attribution. The native Ohm adapter currently offers packaged clock and battery
  widgets; arbitrary upstream widgets and interactive/Linux widgets are not yet
  supported.
- Android AppWidgets use Ohm's `AndroidAppWidgetHostController` independently of
  OWL. Both types live in the existing desktop and menu.
- Omarchy-link uses the existing QR, pinned identity, peer store, foreground
  authority and mTLS client. Widget installation does not pair a desktop or
  change its grants. t3 content continues using its separate direct connection.

## First implementation increment

Pending Android widget permission requests now save their ID, provider and target
desktop in Activity state. The recreated host restores its coordinator before
Activity result delivery, reuses the original allocation and checks the binding
on completion. Cancellation releases the allocation. Regression coverage checks
completion, cancellation, duplicate completion and invalid/conflicting restoration.

Offline source validation without a prior Android build:

```sh
python3 tools/validate_widgets_link.py
```

On this machine the production BC 1.86 jars are absent. The explicitly selected
cached certificate fixture version allows the JVM gate to run:

```sh
python3 tools/validate_widgets_link.py --fixture-bc-version 1.79
```

Result on 2026-11-01: **91 JUnit tests passed**. This compiles the actual OWL,
binding coordinator and Link core sources; it does not compile MainActivity or
the Android view host. TLS fixtures use ephemeral synthetic identities and local
sockets, without contacting the paired desktop or reading phone data.

## Remaining acceptance checks

1. Restore the Gradle cache for the declared dependencies. The first offline
   Gradle run stops at missing Kotlin Gradle plugin/API 2.2.10; no complete list
   of missing dependencies is established. Keep dependency versions unchanged.
2. Compile Android bindings and run view/layout tests. Build the intended APK
   only after these pass.
3. On an authorized test installation, add clock, battery and Android provider
   widgets from the existing menu. Move/resize them; hide/resume the desktop;
   recreate the Activity while the Android binding permission is open. Confirm
   exactly one saved widget after approval and none after cancellation.
4. Verify Omarchy-link on the phone against the running desktop: existing peer
   restoration, authenticated status, disconnect/reconnect, theme catalog and
   granted reads. Record the observed result rather than infer connectivity from
   ADB or a successful TLS fixture. Pairing/grants remain explicit user choices.
5. Check that menu, navigation, Omi and settings retain their behavior with and
   without widgets or a desktop connection.

No APK installation, new pairing/grant, desktop service restart, app publication
or project push was performed in this increment.

## Native view verification increment (2026-11-01)

Android AppWidgets now fill their actual desktop tile, and the host updates the
provider's size options after layout and resize without replacing the parent's
layout parameters. Tests also exposed a pre-existing API 24 crash: the sizing
API modifies the supplied options, so it needs `Bundle()` instead of immutable
`Bundle.EMPTY`. Both sizing paths now receive a mutable bundle.

The icon font loader is shared in `NerdFont.kt`, keeping the widget adapter
independent of the menu implementation; its asset and behavior are unchanged.

An isolated, offline gate compiles the real native host, OWL views/compiler,
icon loader and aapt2-linked strings/assets. Its minimal manifest is a view
fixture, not the complete app manifest. It runs the host tests on SDK 24 and
36 plus the existing OWL clock/battery visibility and receiver lifecycle tests.
**Eight tests passed** using local JDK 21 and cached instrumented framework jars.

Reproduce using local caches only (select your installed JDK 21 directory):

```sh
./gradlew -p tools/android-widget-gate --offline --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs=-Xmx512m -PcachedFixtureDependencies=true \
  -PclasspathOutput=/var/tmp/ohm-widget-host-gate/classpath.txt widgetClasspath
python3 tools/validate_android_widgets.py \
  --runtime-classpath /var/tmp/ohm-widget-host-gate/classpath.txt \
  --java-home /path/to/jdk-21
```

The explicit cached fixture mode substitutes Guava 33.3.1-jre and
annotation-jvm 1.9.1 only in this isolated test project. The app build and its
declared dependencies stay unchanged. Robolectric's own BC 1.81 dependency is
used here, separately from the synthetic Link certificate gate above.

Read-only SSH inspection of the existing Omarchy desktop found
`omarchy-link-secure.service` and `omarchy-link-server.service` active/running,
with listeners on 8754/8755. No restart, trust change or authenticated phone
exchange was performed; this establishes desktop service availability only.

Full MainActivity/NativeLauncherView compilation and phone E2E are still pending.
Permission to recover the declared Gradle dependencies was requested because
the project requires avoiding implicit downloads; no answer has been received.

## Full Android verification after dependency recovery (2026-11-01)

The user explicitly authorized downloading dependencies in the declared versions.
Gradle recovered them without editing dependency declarations. With local JDK 21
and SDK/NDK, `compilePlayReleaseKotlin` and the selected debug unit tests completed
successfully against the actual application sources and resources.

- 27 test classes: 192 cases, **191 passed, zero failures/errors, one skipped**.
  The skipped `LinkQrRustInteropTest` requires an explicitly frozen Rust fixture
  executable; the real Kotlin/Rust integration is not established by this run.
- Coverage includes OWL language, placement and view lifecycle, Android AppWidget
  binding and sizing on API 24/36, menu behavior/dynamic entries, and Link QR,
  peer restoration, identity fencing and real loopback mTLS.
- `assemblePlayRelease`: **BUILD SUCCESSFUL**, including Java/Kotlin, resources,
  native builds, dex, lintVital, signing and packaging. No AAB was built.
- MainActivity/NativeLauncherView compilation is now verified. Hardware interaction
  and authenticated phone-to-desktop E2E remain pending.

Artifact: `app/build/outputs/apk/playRelease/app-playRelease.apk`, package
`cl.villagranquiroz.ohm_launcher`, version **0.0.8/c14**, min 24/target 36.

- Size: 87,490,161 bytes.
- SHA-256: `ab2e1f2f7f244223e8805ad3ea2e83a69eef32738240d41f79618a5815ce1b8c`.
- Signing certificate SHA-256: `5ca383d6cf8eb6458c4727274773af3ed59ff7cb33bcf5a3dd4b3a927b774140`.
- `apksigner verify` passed; certificate matches the installed phone APK
  extracted read-only from the observed Xiaomi ADB transport.
- `zipalign -c -P 16 4` passed (ZIP alignment, not a complete ELF/runtime audit).
- The APK includes the OWL clock/battery assets, OmaLauncher MIT notice and
  `libt3jni.so` for all four configured ABIs.
- The build reports duplicate `libtermux.so` inputs and explicitly selects the
  app's rebuilt native library under AGP 9.0.1; this was a warning, not a failure.

The phone reports an existing 0.0.8/c14 installation. No APK installation, new
pairing/grant, permission change, desktop restart, Console change or publication
was performed. Authorization to update the Xiaomi with this exact APK while
retaining data/HOME and test widgets/menu/Link has been requested separately.

Reproduce the full validation with JDK 21 and the populated SDK/cache:

```sh
./gradlew --offline --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs='-Xmx1536m -Dfile.encoding=UTF-8' \
  :app:compilePlayReleaseKotlin :app:testDebugUnitTest \
  --tests '*Owl*' --tests '*AppWidget*' \
  --tests 'dev.omalauncher.widgets.lang.*' --tests '*OmarchyMenu*' --tests '*LinkQr*'
CMAKE_BUILD_PARALLEL_LEVEL=1 ./gradlew --offline --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs='-Xmx1536m -Dfile.encoding=UTF-8' :app:assemblePlayRelease
```

The completed runs used online resolution under the explicit dependency-download
authorization. These offline commands reuse that cache; they have not been run
again merely to repeat the successful verification. This project exposes only
`testDebugUnitTest`; it has no `testPlayReleaseUnitTest` task. Play source and APK
builds were verified separately from the debug unit-test runtime.
