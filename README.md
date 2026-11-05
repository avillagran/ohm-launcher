# OhmLauncher

OhmLauncher is a native Android home-screen launcher inspired by Omarchy, with synchronized themes, TTFX backgrounds, widgets, a Quake terminal, configurable edge boxes, and direct integration with Omarchy Linux.

[Watch OhmLauncher videos on X](https://x.com/avillagran/status/2101107848898044190).

## Download and install

- **Google Play edition:** the store build is being prepared with authenticated
  QR pairing and user-approved Omarchy Link features. Its listing URL will be
  added here after publication.
- **Full GitHub edition:** use the release APK below for the complete integration,
  including advanced local administration and remote-control capabilities that
  are not distributed through Google Play.
- [Download the latest full release APK](https://github.com/avillagran/ohm-launcher/releases/latest)
- [View release notes and previous versions](https://github.com/avillagran/ohm-launcher/releases)

Install or update the downloaded APK with ADB:

```bash
adb install -r OhmLauncher-0.0.6-full.apk
```

Install Omarchy Link on Omarchy Linux, then restart the shell:

```bash
git clone https://github.com/avillagran/omarchy-link.git \
  ~/.config/omarchy/plugins/cl.villagranquiroz.omarchy-link
omarchy-restart-shell
```

Update an existing Omarchy Link installation:

```bash
git -C ~/.config/omarchy/plugins/cl.villagranquiroz.omarchy-link pull --ff-only
omarchy-restart-shell
```

After installation, enable **Omarchy Link** in Omarchy's plugin manager, add its
widget to the bar, and scan its QR code from the phone.

- Android package: `cl.villagranquiroz.ohm_launcher`
- Minimum Android version: Android 7.0 / API 24
- Compile and target SDK: 36
- UI: native Android Views and Canvas
- Native terminal backend: Kotlin + JNI PTY
- TTFX backend: the real Rust TTFX binaries, using framed `--parity-dump --pace-dump` output

## Highlights

### Native launcher

- Android HOME and LAUNCHER activity.
- Fast, pre-indexed application search by label and package name.
- Favorites and edge boxes with persistent JSON configuration.
- Favorite applications can be reordered directly inside the Fav Apps menu.
- Swipe up from the lower half opens the same Fav Apps menu as the bar button.
- Multiple desktops with animated horizontal transitions.
- Direct widget editing with drag, four-corner resize handles, and grid-aware persistence.
- Android `AppWidgetHost` integration for real system widgets.
- Unified Omarchy menu with searchable nested sections and native application icons.
- Gesture arbitration between desktops, app drawer, and Quake terminal.

### TTFX

- Real TTFX effects rendered through the bundled Rust binaries.
- Official Omarchy 81×19 wordmark and five-band final gradient.
- Live effect, text, size, resolution, speed, position, audio intensity, and reactivity controls.
- Full-screen live editing plus an embedded preview using the same runtime as the desktop.
- Compact floating TTFX editor for cycling effects and adjusting size and X/Y without opening settings, with per-desktop visibility control.
- Changes to X/Y and audio parameters update without restarting the process; engine-input changes are restarted and coalesced safely.
- Audio-reactive coloring through Android's audio spectrum APIs.

### Widgets and plugins

- Lossless parsing of the public widget configuration.
- Native clock, particle/hourglass clock, text, battery, app grid, container, tiling, plugin, runtime, and Android system widgets.
- The particle clock keeps stable per-character particle pools, so only changed digits reorganize.
- Omarchy plugin discovery, validation, enable/disable, deletion, installation, and desktop insertion.
- QML tokenizer, parser, expression runtime, render model, and Android Views renderer for the supported Omarchy subset.
- Recursive installation and validation of local QML and JavaScript dependencies.
- Invalid or incomplete plugins remain visible with diagnostics instead of silently rendering an empty widget.

### Quake terminal and local API

- Persistent native PTY shell session.
- Ctrl, Alt, Esc, Tab, and arrow controls.
- Keyboard-aware panel sizing using Android window insets.
- Swipe-up dismissal without accidentally opening the app drawer.
- Local HTTP and WebSocket API for health, commands, widgets, terminal control, clipboard, files, input, themes, and screen sharing.

Quake now has separate Phone shell and Herdr / Hosts workspaces. The full edition
can explicitly launch the bundled phone Herdr client or connect to a saved SSH
host using Dropbear, optionally opening that host's default Herdr workspace.
Host metadata contains no passwords or Link grants; host-key verification and
authentication remain in the real SSH terminal. These are independent terminal
connections, not an attachment to an Omi-selected agent. The Play edition omits
the bundled runtimes and rejects these launches while retaining authenticated
Link reads. Native Link-to-Herdr interactive control is still incomplete.
See [Quake host-session boundaries](docs/quake-host-sessions.md).

Secure Link endpoint validation accepts literal RFC1918 IPv4, IPv6 ULA and
shared-network IPv4 addresses in `100.64.0.0/10`, allowing an explicitly paired
host to be reached through an existing private overlay route. This does not
install an overlay client, create a route, enroll a peer or grant access.
Certificate pinning and explicit approval still apply. Public IPs, hostnames,
loopback, link-local addresses and scoped IPv6 literals remain rejected.

### Omarchy integration

- `omarchy://` deep links.
- `_ohm._tcp` mDNS advertisement and discovery.
- BLE discovery fallback.
- Clipboard and theme synchronization.
- MediaProjection screen capture.
- Canonical Omarchy theme palette support, including live application to launcher chrome, TTFX, widgets, and allowed Android system-bar appearance.
- Companion desktop plugin under [`omarchy-link/`](omarchy-link/).

The direct edition also connects to Flux desktops with mutual TLS and persisted
certificate pins. Its Omarchy menu offers explicit text, file and battery
actions, desktop media, phone screen mirroring, and negotiated theme, original wallpaper and
touchpad controls. Theme selection applies its background on both devices. The
Background menu shows the active album’s cards followed by Custom, which opens
the file picker. Theme/wallpaper selection and touchpad approval require the desktop
Ohm extensions; stock Flux capabilities are negotiated separately. Flux is available
while the launcher Activity runs and is excluded from the Play edition. See
[Flux interoperability and validation](docs/flux-interoperability.md).

The Google Play and full GitHub editions share the launcher experience, bundled
themes, and authenticated Omarchy pairing. Features that require broad storage,
continuous background access, Accessibility remote control, or developer
administration remain exclusive to the full GitHub edition. See
[`docs/play-omarchy-link-plan.md`](docs/play-omarchy-link-plan.md) for the exact
distribution boundary.

## Public data

OhmLauncher uses this public data root:

```text
/sdcard/OhmLauncher/
```

Supported files and directories include:

```text
widgets_config.json
settings.json
favorites.json
runtime_widgets.json
plugins/
plugins.disabled/
```

Unknown JSON fields are preserved when configuration is edited.

## Project layout

```text
app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/
  MainActivity.kt             Launcher lifecycle and Android integrations
  NativeLauncherView.kt       Desktops, widgets, bars, drawer, gestures, and menus
  NativeTtfxView.kt           Framed TTFX process and Canvas renderer
  TtfxSettingsDialog.kt       Full live TTFX editor and preview
  TtfxMiniControlsView.kt     Compact on-desktop TTFX editor
  QuakeTerminalView.kt        Terminal UI and persistent session
  NativePtySession.kt         JNI PTY wrapper
  LocalApiServer.kt           Local REST and WebSocket server
  PluginRepository.kt         Plugin discovery, validation, and lifecycle
  qml/                        QML parser, runtime, model, and renderer

app/src/main/cpp/
  pty.cpp                     Native PTY implementation

app/src/test/                 JVM unit tests
app/src/androidTest/          Android instrumentation tests
omarchy-link/                 Omarchy desktop companion plugin
docs/                         Project documentation
```

## Build

Requirements:

- JDK 17
- Android SDK 36
- Android NDK `28.2.13676358`
- CMake 3.22.1

Build and run unit tests:

```bash
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install it on a connected Android device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Set OhmLauncher as the HOME activity during development:

```bash
adb shell cmd package set-home-activity \
  cl.villagranquiroz.ohm_launcher/.MainActivity
adb shell input keyevent HOME
```

## Verification

Run the JVM suite:

```bash
./gradlew testDebugUnitTest
```

Build the APK:

```bash
./gradlew assembleDebug
```

Run connected instrumentation tests when an emulator or device is available:

```bash
./gradlew connectedDebugAndroidTest
```

OhmLauncher has been exercised on both an Android emulator and a physical Xiaomi device. Features that affect touch routing, AppWidgets, the soft keyboard, TTFX rendering, and launcher behavior should still be validated on a real device before release.

## Local integration verification checkpoint (2026-10-12)

- The complete Direct and Play unit inventories each contain 1,103 cases: 1,098
  passed, no failures, and five optional Go/Rust interoperability cases were skipped
  because their explicit external helpers were not configured. These results are
  not a claim that the omitted interoperability or device flows passed.
- Play lint completes without errors; 177 warnings remain. The 51 additional XML
  files cover 17 locale directories, preserving resource order, positional format
  arguments, newline escapes and Android string escaping.
- Both signed APK variants build. Native Play identity negotiation accepts the
  bounded Herdr capability in both directions, rejects legacy identities and does
  not enable text sharing or other Direct capabilities. Foreground Omi reads retain
  exact target/owner and lease checks; non-transient security/schema failures do
  not automatically retry a preview.
- The latest Direct APK was updated in place on the Xiaomi and read back with an
  exact APK/signing match. HOME, UID, first installation time, granted permissions
  and active configuration bytes were preserved. Post-update physical verification
  now also passes on the installed Direct APK: the OWL clock advances, the battery
  tile matches Android (68%), both tiles are readable without clipping, and active
  configuration bytes still match the pre-update baseline. This verification is
  limited to the clock/battery slice; it does not validate Arch, remote PTY control
  or the entire home-screen layout. The widget picker flow was not repeated.

## Companion Omarchy plugin

The desktop-side companion is maintained separately at:

[github.com/avillagran/omarchy-link](https://github.com/avillagran/omarchy-link)

The copy under `omarchy-link/` documents and implements the desktop side of discovery, linking, theme synchronization, clipboard exchange, and remote launcher operations. See [Install Omarchy Link on Omarchy](#install-omarchy-link-on-omarchy) for installation and update commands.

## Third-party acknowledgements and provenance

Ohm's original launcher integration and adapters are authored by Andrés Villagrán.
Third-party code, runtimes and artwork are not presented as our own:

- [Omalauncher](https://github.com/SimonSchubert/omalauncher), by Simon Schubert,
  is integrated through its widget language, with further engine integration and
  its optional Arch environment planned. Ohm links it as a git submodule
  (`third_party/omalauncher/upstream`, release 0.19.0, revision
  `54f7228003c5c7c1ae9330f68727b0d6262801f0`) instead of copying files: the app
  build compiles upstream's `owl` module (OWL language level 18 and the store
  catalog model) and runs its tests directly from the submodule. Clone with
  `git clone --recurse-submodules` or run `git submodule update --init`.
  Its root code license is MIT, copyright 2026 Simon Schubert and contributors;
  files listed in upstream `THIRD_PARTY.md` are excluded from that grant.
  The packaged clock and battery definitions in `app/src/main/assets/owl/` adapt
  its examples. Ohm's `OwlWidgetProgram`, `OwlWidgetRuntime` and `OwlWidgetView` provide a
  native Android host using the existing launcher palette and widget grid.
  Find these tiles through **Add → OWL · Omalauncher**; existing menu, Omi and
  Link configuration remain in place. This is not full OWL feature compatibility:
  **Import .owl file** accepts compatible local definitions through Android's
  document picker, without broad storage access. Sources are copied privately by
  SHA-256 (1 MiB per file, upstream's store limit; up to 64 imports) and persist in the widget catalog;
  declared size/minimum size guide placement in Ohm's grid. `OwlWidgetRuntime`
  implements upstream's `Host` contract natively (no Compose): state (optionally
  persisted), clock/battery/HTTP sources (1 MiB, redirects by hand, headers only
  to the original origin), history, triggers, `for` lists, components, tap/long
  press handlers, a detail screen, Box/Button and gradients. Actions are limited
  to user-started Android ones (url, open app, copy, share, haptic, media keys,
  settings); timers cannot open activities. **Gallery** browses upstream's store
  (`omarchy-widgets`), checks each file against the catalog SHA-256 and Ohm's
  host, and installs the compatible ones (16 of 278 at release 0.19.0). Canvas,
  images, animations, inputs, other Android sources and everything that needs
  the Linux guest are not implemented yet; unsupported capabilities are
  identified before an import is
  saved. No Arch runtime, Compose renderer, fonts, logos or
  wallpapers are incorporated. `third_party/omalauncher/provenance.json` records
  the linked revision and paths. Original
  copyright and MIT terms ship in `app/src/main/assets/licenses/omalauncher-MIT.txt`.
  The clock/battery slice has been exercised on the physical Xiaomi, including
  persisted tiles after app recreation, advancing clock output and a battery
  reading matching Android. This acceptance is limited to those tiles; it does
  not establish full OWL compatibility, Arch runtime or remote terminal control.
  Optional Arch is an integration target for both Direct and Play: the upstream
  Play listing explicitly offers an optional Arch Linux ARM guest under proot.
  Ohm's current Direct-only Herdr/SSH tools do not imply a Direct-only guest.
  The guest (Arch Linux ARM under PRoot, arm64 only) is installed only from
  **Add → OWL · Omalauncher → Install Linux environment** after confirmation; see
  `docs/omalauncher-arch-integration.md` for packaging, installer and remaining device gates.
  The arm64-v8a APK libraries `libproot.so`, `libproot-loader.so`, `libtalloc.so`
  and `libandroid-shmem.so` are third-party PRoot 5.1.107.96 (Termux fork, GPL-2.0,
  with Omalauncher's getresuid patch), talloc 2.5.0 (LGPL-3.0-or-later) and
  libandroid-shmem 0.7 (BSD-3-Clause), not Ohm-authored code. They are built from
  the hash-verified upstream sources with the NDK by `tools/build_arch_runtime.py`;
  sources, flags and binary hashes are in `third_party/arch-runtime/provenance.json`
  and the notices ship in `app/src/main/assets/licenses/`. The Arch Linux ARM rootfs
  is not bundled: it is downloaded only after explicit confirmation, from a pinned
  build verified by SHA-256. A complete redistribution review is not claimed.
- [Termux](https://github.com/termux/termux-app/tree/v0.118.3) supplies the pinned
  terminal-view and terminal-emulator libraries used by Quake. These libraries
  have Apache-2.0 exceptions to the repository's general license. Our terminal
  wrapper and host-launch selection are separate adaptations, not ownership of
  the Termux emulator or renderer.
- [Dropbear](https://github.com/mkj/dropbear) supplies the dbclient SSH runtime,
  packaged for Android through the Termux project and included only in the full
  edition's embedded tools. The new host UI invokes that client; it does not
  implement SSH or claim authorship of it.
- [Herdr](https://github.com/herdrdev/herdr) supplies the full edition's bundled
  terminal workspace runtime. Its Android-specific launcher adaptations do not
  change upstream authorship. Herdr is not an Ohm-authored multiplexer.

Source comments must identify reused or adapted third-party components and their
authors, and original notices must remain intact. This list is attribution, not
a substitute for a complete binary, transitive-library or artwork license audit.

## License

No license has been declared for the native rewrite yet. Add the intended license before publishing binary releases or accepting external contributions.
