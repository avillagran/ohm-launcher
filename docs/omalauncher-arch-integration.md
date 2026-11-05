# Optional Arch guest: verified Omalauncher reference

## Corrected scope

Optional Arch Linux is a target for both Ohm Direct and Play, not an inherently
Direct-only feature. Omalauncher's Google Play listing explicitly advertises Arch
Linux ARM under proot, Linux application windows, and terminal widgets. The listing
was observed with an update date of October 8, 2026. This is evidence of the
upstream product offering, not a correspondence between its published artifact
and a specific source commit or approval of a future Ohm artifact.

Ohm has not implemented or installed an Arch guest yet. Its current Direct-only
Herdr/SSH tools and remote-control restrictions are separate from this local guest.
The existing launcher, menu, Omi, Link, HOME, settings and ordinary OWL widgets
must continue working without the guest. No remote write grant follows from
installing or selecting a local Linux environment.

## Audited implementation

Reference revision: `73d981290037819870743f8b1be3fbc4604cc031` of
`SimonSchubert/omalauncher`.

- `scripts/fetch-proot.sh` downloads hash-pinned Termux builds of proot, talloc
  and libandroid-shmem. It packages proot and its loader as `lib*.so` under
  `jniLibs/arm64-v8a` and adjusts the talloc dependency name.
- `app/build.gradle.kts` uses extractable legacy JNI packaging; the manifest
  enables native-library extraction. `linux/Proot.kt` executes `libproot.so`
  from `applicationInfo.nativeLibraryDir`, with its loader and library search path
  rooted there. The rootfs resides separately in private application files.
- `linux/Bootstrap.kt` owns optional installation stages and a step journal;
  `Runtime.kt` coordinates installing, retrying, starting and removing Linux while
  the launcher remains available. Removal leaves launcher themes/widgets outside
  the guest rather than resetting the launcher.
- `Runtime.kt` integrates the Wayland server, Linux application windows and
  terminal tiles. This is a real guest/compositor design, not a decorative Arch
  wallpaper and not merely a terminal parser.
- The manifest declares a non-exported `LinuxService` with foreground-service
  type `specialUse` and a subtype describing a user-started Linux environment.
  `docs/RELEASING.md` includes a foreground-service declaration recording and the
  proot-fetch step in the Play release workflow.
- The audited upstream app is arm64-only and minSdk 29. Ohm's minSdk 24 and other
  ABIs must remain; guest eligibility needs its own device/API check.

## Adaptation boundaries

Reusing this implementation does not mean copying its entire Compose launcher or
all optional bridges. Adapt the guest lifecycle and execution/packaging boundary
into Ohm's native host, keeping the same shared configuration and explicit user
installation control.

The audited bootstrap uses a rolling cleartext rootfs URL and unbounded tar-entry
writes with symlink/hardlink handling. These need a separate transport, integrity,
path-confinement, size and atomic-publication review before adoption. The upstream
`killAll()` selects processes by executable argv0; Ohm should retain ownership of
its exact launched children instead of assuming a matching process name proves
ownership. Do not bind Ohm's identity, pairing or provider credential stores into
the guest by default. Do not auto-install coding agents or enable microphone,
clipboard, notification or remote-command access with guest installation.

PRoot, talloc and libandroid-shmem are not covered by Omalauncher's MIT license:
its `THIRD_PARTY.md` identifies GPL-2.0, LGPL-3.0 and BSD-3-Clause respectively.
Retain their attribution, source/version correspondence and distribution terms.
Upstream agent logos and fonts require their own review.

## Evidence still required

A working integration requires the actual signed APK packaging, explicit optional
installation, a real guest process and widget/terminal output on the physical
phone, bounded cancellation/recovery and exact-child shutdown, persistence across
launcher recreation, removal confined to the guest, and verification in both
compiled distributions. Source inspection, a policy flag, or another app's Play
listing does not satisfy those runtime gates.

The reference-only audit did not install a guest or change permissions, Play
Console state or publication. Subsequent native preparation is described below;
it does not establish a running Arch environment.

## Native preparation checkpoint

`tools/prepare_arch_runtime.py` now downloads the three hash-pinned Termux Debian
packages into a new private scratch directory and retains only four reviewed
AArch64 payloads: proot, its loader, talloc and android-shmem. It never executes or
installs them and never downloads the rootfs. Fixed payload extraction rejects
duplicate/path-traversal/cyclic-link inputs and preserves the pinned talloc
dependency/SONAME rename without changing binary length.

The actual prepared ELF files were checked with `readelf`: their required
non-system dependencies are present and all LOAD segments have 16 KiB alignment.
Eleven extraction/hash/alias/provenance regressions pass. Package and original/final
payload hashes, declared licenses, dependencies and ELF reports are retained in
the preparation directory. Version-matched upstream source archives were fetched
and verified against the source checksums in pinned Termux recipes. Recipes and
license texts are retained under `third_party/arch-runtime/`, with their hashes in
`provenance.json`. The Termux talloc recipe declares GPL-3.0 while the upstream
library notice explicitly states LGPLv3-or-later; both are recorded without
inferring a blanket license for the complete package or Ohm.

No exact binary rebuild has been reproduced and no complete redistribution review
is claimed. The prepared libraries have not been added to either APK.

## OWL Linux module checkpoint (2026-11-05)

Decision: the guest for OWL widgets is this Arch Linux ARM under PRoot, in both Direct
and Play, AArch64 only, installed only by explicit user action. Ohm's Direct tools
(tmux, dropbear, herdr under `filesDir/bin`, `/system/bin/sh`) are **not** used as a
guest: they are not a Linux userland (no bash, coreutils or pacman) and would run
store-widget commands directly in Ohm's sandbox, next to its identity, pairing and
credential stores, contrary to the boundaries above.

Kotlin side, implemented and JVM-tested (`OwlLinux*Test`):

- `LinuxGuest.kt`: `LinuxGuest` interface, `LinuxGuestLayout` status from file checks
  only (arm64-v8a, the four `lib*.so` payloads in `nativeLibraryDir`, `filesDir/linux/arch`
  rootfs plus a `filesDir/linux/rootfs.ready` marker outside the guest's view),
  `ProotLinuxGuest` command line (clean `env -i`, binds only `/dev`, `/proc`, a `/sys`
  stand-in, CPU info and the guest's own tmp; nothing of Ohm's data), and guest path
  resolution that follows links as guest paths and cannot name host files outside
  the rootfs/tmp. Reads re-check the opened file through `/proc/self/fd`.
- `LinuxGuestShell.kt`: Omalauncher's marker protocol for long-lived guest bash shells
  (pool of 3 for sources, one for actions), stdout/stderr caps, host watchdog, and
  exact-child process-tree kill (no process matching by name).
- `OwlLinuxSources.kt`, `OwlLinuxBackend.kt`, `OwlLinuxModule.kt`: `cmd` (every,
  timeout, json, status, optional, null-argument pause, rerun when a built command
  changes, 1 s de-duplication), `stream` (one process per command, at most 4, 5 s linger,
  restart 5 s after exit), `file` (1 MiB, 2 s stat polling), `x = run(...)` and `run(...)`
  (30 s, never retried), `terminal(...)` through a host hook, and `requires` status and
  pacman installation API. `runsLinux` is a cached flag, false until a ready guest is
  detected; `optional` sources validate without a guest and read null.

Still missing (no guest runs yet): the PRoot payloads in the APK, a verified rootfs
installer (transport, hash, path confinement, size, atomic publication, then the ready
marker), host wiring (`OwlLinuxModule.attach`, terminal hook, `tile("linux")`, refresh
after `run`, report sink, store/install UI calling `installRequirements`), `app(...)`
(needs a Wayland compositor), the in-tile `Terminal` element, `/proc` stand-ins, and
every runtime gate listed under "Evidence still required".

## Runtime packaging and installer checkpoint (2026-11-05)

Native runtime. `tools/build_arch_runtime.py` fetches the three source archives pinned in
`prepare_arch_runtime.SOURCE_ARCHIVES` (sha256 checked before unpacking), and builds them
with NDK 28.2.13676358 for API 24 following the Termux recipes: libandroid-shmem with its
Makefile (stock NDK headers need `-include fcntl.h` and a `_PATH_TMP`, set to Ohm's guest
tmp), talloc with waf and the recipe's cross answers (SONAME renamed to `libtalloc.so`), and
PRoot 5.1.107.96 with Omalauncher's `0001-getresuid-32-bit-ids.patch` (pinned by hash),
loader unbundled and the pokedata offset computed with the NDK's readelf, as upstream's
`scripts/fetch-proot.sh`. Two builds in different directories are byte-identical. The four
`lib*.so` in `app/src/main/jniLibs/arm64-v8a` have 16 KiB LOAD alignment and only system or
packaged dependencies; hashes are in `third_party/arch-runtime/provenance.json`, notices in
`app/src/main/assets/licenses/`. The Termux `.deb` path of `prepare_arch_runtime.py` remains
for comparison but is not what ships.

Packaging decision. `packaging.jniLibs.useLegacyPackaging = true` (AGP then sets
`extractNativeLibs=true`): Android extracts every JNI library to `nativeLibraryDir`, the only
place an API 29+ target may exec from, and PRoot runs `libproot.so`/`libproot-loader.so` there.
Trade-offs: all JNI libraries are stored compressed in the APK and extracted at install, so the
installed footprint grows by their uncompressed size and the app's own `.so` files are no longer
mmapped from the APK. 16 KiB page size stays valid: compressed entries are not subject to zip
page alignment, and every ELF keeps 16 KiB LOAD segments. No permission, service or
foreground-service type was added; the manifest is unchanged.

Rootfs installer (`LinuxGuestInstaller.kt`). Only after the user confirms "Install Linux
environment" in the OWL picker (size, source and disk use are shown first):

- Source: `ArchLinuxARM-aarch64-latest.tar.gz` build of 2026-08-05 from the HTTPS mirrors
  `fl.us.mirror.archlinuxarm.org` and `ca.us.mirror.archlinuxarm.org`, pinned by size
  (829367415 bytes) and SHA-256 `42a4eeaa038994ffd31fa173256ef2f0ef511358eeb41b9ea1f8626391b9b319`.
  When pinned, its md5 matched the published `.md5` and its `.sig` verified against the Arch
  Linux ARM Build System key `68B3537F39A313B3E574D06777193F152BDBE6A6`. Upstream downloads the
  rolling URL over cleartext without a hash; Ohm refuses a plain-HTTP transport and any other
  build. When the mirrors publish a new "latest", installation fails verification until the pin
  is updated (no dated archive of Arch Linux ARM images exists).
- Download into `filesDir/linux/download`, streamed with progress and cancel, resumable with a
  Range request; size and hash are checked before anything is unpacked.
- Extraction into `filesDir/linux/arch.staging` with a bounded streaming tar reader (ustar, GNU
  long names, pax): absolute names, `..` and NUL are rejected; relative link targets may not
  climb above the rootfs (absolute targets are guest paths); every parent must be a real
  directory, so no entry is written through a link; files replace links rather than following
  them; hard links become copies of already unpacked regular files; setuid bits are dropped;
  boot, firmware, kernel modules and `/dev` are skipped, as upstream. The pinned image (49104
  entries, 1833 hard links, 10994 links) contains no rejected entry.
- First boot, as upstream's `configure`: resolv.conf, hosts, locale, a mirror list (HTTPS
  mirrors first) and the PRoot pacman.conf settings, written without following links. The
  staging directory is then renamed to `arch`, a fork check, `pacman-key --init/--populate
  archlinuxarm` and removal of the kernel/firmware packages run under PRoot, and
  `rootfs.ready` is written last. `OwlLinuxModule.refresh()` then sets `runsLinux`.
- Cancel removes the download, staging directory and unpublished rootfs. Guest trees are
  deleted without following links (`LinuxGuestFs.deleteTree`, also used for the guest's /tmp).

Host wiring in `MainActivity`: `OwlLinuxModule.attach(applicationContext)` in `onCreate`; the
terminal host opens `terminal(...)` as a `QuakeSessionTarget.LinuxGuest` in Quake's runtime
pane with the guest's clean environment, replacing only an earlier guest terminal.

Remaining gaps: installation runs on a background thread of the launcher process (no foreground
service, so the process being killed interrupts it; the download resumes); no removal UI yet;
`app(...)`, the in-tile terminal and `/proc` stand-ins are not implemented; the device runtime
gates above remain until verified on the phone.

## Primary references

- https://play.google.com/store/apps/details?id=dev.omalauncher
- https://github.com/SimonSchubert/omalauncher/tree/73d981290037819870743f8b1be3fbc4604cc031
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/scripts/fetch-proot.sh
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/app/build.gradle.kts
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/app/src/main/AndroidManifest.xml
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/app/src/main/kotlin/dev/omalauncher/linux/Proot.kt
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/app/src/main/kotlin/dev/omalauncher/linux/Bootstrap.kt
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/app/src/main/kotlin/dev/omalauncher/Runtime.kt
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/docs/RELEASING.md
- https://raw.githubusercontent.com/SimonSchubert/omalauncher/73d981290037819870743f8b1be3fbc4604cc031/THIRD_PARTY.md
