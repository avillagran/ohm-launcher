# Omarchy System Themes Implementation Plan

> **For Hermes:** Use the `subagent-driven-development` skill to implement this plan task-by-task. Use TDD for every code-producing task and verify both distribution channels independently.

**Goal:** Extend OhmLauncher so a selected Omarchy theme remains exact inside the launcher and also drives Android's public Material You/dynamic-color surfaces as closely as the platform permits, while preserving the safe Google Play build and the feature-complete direct APK build.

**Architecture:** Add one shared, public-API-only system-theme bridge that maps `OmarchyThemePalette` roles into Android wallpaper colors. Both distributions use the same bridge. Static wallpapers continue through `WallpaperManager`; the existing TTFX live wallpaper reports explicit theme colors through `WallpaperService.Engine.onComputeColors()` and calls `notifyColorsChanged()` after a real palette change. Direct-APK-only privileged/root/Shizuku overlays are intentionally excluded from this implementation and may be added later behind `DistributionPolicy` without changing the Play path.

**Tech stack:** Kotlin, Android SDK 24–36, `WallpaperManager`, `WallpaperColors` (API 27+), `WallpaperService`, existing `OmarchyThemePalette`, existing `LauncherSettings`, JUnit, Android instrumentation tests, Gradle build types `release` and `playRelease`.

---

## Product boundaries

### Supported in both Play and direct APK

- Exact Omarchy palette, geometry, backgrounds, TTFX, menus, bars, widgets, and terminal styling inside OhmLauncher.
- HOME wallpaper synchronization through public Android APIs.
- Material You color influence through Android wallpaper colors.
- Explicit wallpaper colors from the Ohm TTFX live wallpaper on API 27+.
- A localized `Apply Omarchy colors to Android` preference.
- Dark/light icon behavior derived from the selected Omarchy mode.
- No root, custom ROM, platform signature, secure-settings mutation, runtime resource overlay management, or privileged permission.

### Direct APK remains feature-complete

The direct APK retains authenticated Omarchy Link, LAN services, clipboard/file/screen integrations, remote control, plugins, and terminal functionality. These existing capabilities remain separate from system theme coloring.

### Not part of this plan

- Forcing arbitrary colors into applications that do not support Material You.
- Changing Android system fonts, icon shapes, corner geometry, or SystemUI resources through overlays.
- Writing `Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES`.
- Root, Shizuku, ADB, OEM-private APIs, or custom-ROM installation.
- Adding a second theme implementation for the direct APK.

---

## Acceptance criteria

1. Selecting an Omarchy theme still applies its exact palette and background inside OhmLauncher immediately and offline.
2. When system theme synchronization is enabled, Android HOME wallpaper remains synchronized as it does today.
3. When the Ohm TTFX live wallpaper is active on API 27+, Android receives primary, secondary, and tertiary colors derived from the selected Omarchy palette.
4. Changing between two distinct themes causes exactly one wallpaper-color notification after the new palette is loaded; reloading an identical palette causes none.
5. Static image/video backgrounds preserve their visible pixels. The implementation must not add hidden color strips, markers, or overlays merely to manipulate Android color extraction.
6. API 24–26 devices continue to load and run the live wallpaper without referencing unavailable framework classes on an executed path.
7. The preference is persisted losslessly, defaults to enabled to preserve current wallpaper-sync behavior, and is localized in all 19 resource sets.
8. Disabling the preference stops future Android wallpaper/color mutations but does not change the selected Omarchy theme inside OhmLauncher.
9. The Play merged manifest gains no restricted permission or non-Play component.
10. `release` and `playRelease` build from the same theme bridge and pass their complete test/lint suites.
11. HyperOS validation proves the launcher remains stable, the wallpaper changes once, the Activity is not recreated in a loop, and Material You-compatible system surfaces react when supported by the OEM.
12. No upload is attempted against the already consumed Play artifact. Any future Play upload uses a new internal `versionCode`; `versionName` changes only with explicit user approval.

---

### Task 1: Define the pure Omarchy-to-Android color policy

**Objective:** Create a deterministic, framework-independent color mapping that can be unit tested on the JVM.

**Files:**
- Create: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/OmarchySystemTheme.kt`
- Create: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/OmarchySystemThemeTest.kt`
- Read: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/OmarchyTheme.kt`

**Mapping rules:**

- `primary`: `accent`, then `foreground`, then a stable Ohm fallback.
- `secondary`: `lighter_background`, then `bright_foreground`, then `foreground`, then `primary`.
- `tertiary`: `muted`, then `dark_background`, then `background`, then `secondary`.
- `background`: `background`, then `dark_background`, then a stable Ohm fallback.
- `darkTheme`: `palette.mode == OmarchyThemeMode.DARK`.
- Invalid/missing color strings never throw and always resolve to deterministic fallbacks.
- Preserve alpha only where Android accepts it; wallpaper color roles must be normalized to opaque ARGB.

**Step 1: Write failing tests**

Cover:

- Tokyo Night role mapping.
- Light theme mapping.
- Missing optional roles.
- Invalid values.
- Three- and four-digit hex expansion.
- Opaque normalization.
- Equality/fingerprint behavior for notification deduplication.

**Step 2: Run the focused test and verify RED**

```bash
./gradlew testDebugUnitTest --tests cl.villagranquiroz.ohm_launcher.OmarchySystemThemeTest
```

Expected: FAIL because `OmarchySystemTheme` does not exist.

**Step 3: Implement the minimal pure model**

Create a small immutable result such as:

```kotlin
data class OmarchySystemThemeColors(
    val primary: Int,
    val secondary: Int,
    val tertiary: Int,
    val background: Int,
    val darkTheme: Boolean,
) {
    val fingerprint: String
        get() = listOf(primary, secondary, tertiary, background, darkTheme).joinToString(":")
}
```

Keep all Android framework classes out of this file so JVM tests remain fast.

**Step 4: Run the focused test and verify GREEN**

Expected: all `OmarchySystemThemeTest` cases pass.

**Step 5: Commit**

```bash
git add app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/OmarchySystemTheme.kt \
  app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/OmarchySystemThemeTest.kt
git commit -m "feat: map Omarchy themes to Android system colors"
```

---

### Task 2: Persist the system-theme synchronization preference

**Objective:** Add one lossless setting controlling Android wallpaper/color side effects without altering launcher-local theming.

**Files:**
- Modify: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/LauncherSettings.kt`
- Modify: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/LauncherSettingsStoreTest.kt`
- Modify or create focused tests in: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/LauncherSettingsTest.kt`

**Setting:**

```text
applyOmarchyThemeToSystem: Boolean
```

Default: `true`, preserving the current automatic HOME wallpaper synchronization.

**Step 1: Write failing tests**

Prove:

- Missing JSON defaults to `true`.
- Explicit `false` round-trips.
- Explicit `true` round-trips.
- Unknown future fields remain untouched.
- Existing `omarchyTheme` JSON remains untouched.

**Step 2: Run the focused settings tests and verify RED**

```bash
./gradlew testDebugUnitTest --tests '*LauncherSettings*Test'
```

**Step 3: Add the typed field, parse default, and `toJson()` entry**

Do not mutate unrelated settings defaults.

**Step 4: Run focused tests and verify GREEN**

**Step 5: Commit**

```bash
git add app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/LauncherSettings.kt \
  app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/
git commit -m "feat: persist Android theme synchronization setting"
```

---

### Task 3: Expose the preference in the native settings UI

**Objective:** Let users enable or disable Android Material You synchronization while keeping Omarchy-local theming active.

**Files:**
- Modify: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/LauncherSettingsDialog.kt`
- Modify: `app/src/main/res/values/strings.xml`
- Modify: all 18 localized `app/src/main/res/values-*/strings.xml`
- Modify: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/LocalizationResourcesTest.kt`
- Modify or create: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/LauncherSettingsDialogTest.kt`

**UI requirements:**

- Add a checkbox near the existing wallpaper control.
- English label: `Apply Omarchy colors to Android`.
- Spanish label: `Aplicar colores Omarchy a Android`.
- Add a short localized explanation that only compatible Material You surfaces and apps will follow the colors.
- The checkbox previews no destructive wallpaper action while the dialog is open.
- `Cancel` restores the original typed setting.
- `Save` persists once and allows the normal settings application path to synchronize the current theme.
- Keep the existing `Set TTFX as system wallpaper` action separate.

**Step 1: Write failing localization/parity tests**

Require the new keys in all 19 resource files with matching placeholders.

**Step 2: Run tests and verify RED**

```bash
./gradlew testDebugUnitTest --tests cl.villagranquiroz.ohm_launcher.LocalizationResourcesTest
```

**Step 3: Add resources and UI wiring**

Use resource-backed text only; no inline user-facing strings.

**Step 4: Run tests and verify GREEN**

**Step 5: Commit**

```bash
git add app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/LauncherSettingsDialog.kt \
  app/src/main/res app/src/test/kotlin/cl/villagranquiroz/ohm_launcher
git commit -m "feat: add Omarchy system color preference"
```

---

### Task 4: Gate existing static wallpaper synchronization with the preference

**Objective:** Preserve the existing safe HOME wallpaper synchronization while honoring the new setting.

**Files:**
- Modify: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/MainActivity.kt:1776-1794`
- Modify: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/SystemWallpaperSync.kt`
- Modify: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/SystemWallpaperSyncTest.kt`

**Behavior:**

- If `applyOmarchyThemeToSystem == false`, return before reading/writing the system wallpaper preference or calling `WallpaperManager`.
- If enabled, preserve current file fingerprint and color fallback behavior.
- Continue using `WallpaperManager.FLAG_SYSTEM`; never alter the lock wallpaper.
- Keep bitmap/video decoding off the main thread through the existing `MainActivity.io` path. If the current caller can invoke `syncSystemWallpaper()` on the main thread, move only decoding/writing to the executor and guard the Activity callback with `isDestroyed`.
- Do not add tint bands or alter the selected wallpaper bitmap.
- Keep duplicate-write suppression.

**Step 1: Add failing policy tests**

Cover enabled, disabled, file success, file failure/color fallback, and stable-key deduplication.

**Step 2: Run focused tests and verify RED**

```bash
./gradlew testDebugUnitTest --tests cl.villagranquiroz.ohm_launcher.SystemWallpaperSyncTest
```

**Step 3: Implement the preference gate and any minimal pure helper needed for tests**

**Step 4: Run focused tests and verify GREEN**

**Step 5: Commit**

```bash
git add app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/MainActivity.kt \
  app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/SystemWallpaperSync.kt \
  app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/SystemWallpaperSyncTest.kt
git commit -m "feat: gate system wallpaper sync by user preference"
```

---

### Task 5: Add the API 27+ WallpaperColors adapter

**Objective:** Convert the pure Omarchy system colors into Android `WallpaperColors` without breaking API 24–26.

**Files:**
- Create: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/OmarchyWallpaperColors.kt`
- Create: `app/src/androidTest/kotlin/cl/villagranquiroz/ohm_launcher/OmarchyWallpaperColorsTest.kt`
- Modify if needed: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/OmarchySystemThemeTest.kt`

**Implementation constraints:**

- Keep all `WallpaperColors` construction behind `Build.VERSION.SDK_INT >= 27`.
- Annotate API-specific functions with `@RequiresApi(27)`.
- Return `null` below API 27.
- Use opaque `android.graphics.Color` values for primary, secondary, and tertiary.
- Do not use hidden APIs or reflection.
- Confirm the class-loading strategy on API 24; if a direct method signature referencing `WallpaperColors` fails there, isolate the adapter in an API-specific class loaded only inside the guarded branch.

**Step 1: Write failing pure and instrumentation tests**

Prove exact ARGB mapping on API 27+ and safe `null` behavior on lower APIs.

**Step 2: Run tests and verify RED**

```bash
./gradlew testDebugUnitTest connectedDebugAndroidTest
```

Use an API 24 emulator and an API 31+ emulator for the instrumentation matrix.

**Step 3: Implement the minimal adapter**

**Step 4: Run both API levels and verify GREEN**

**Step 5: Commit**

```bash
git add app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/OmarchyWallpaperColors.kt \
  app/src/androidTest/kotlin/cl/villagranquiroz/ohm_launcher/OmarchyWallpaperColorsTest.kt
git commit -m "feat: expose Omarchy wallpaper colors to Android"
```

---

### Task 6: Report colors from the TTFX live wallpaper

**Objective:** Make the existing Ohm live wallpaper provide Android with the selected Omarchy color seed and update it only when needed.

**Files:**
- Modify: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/TtfxWallpaperService.kt`
- Create: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/TtfxWallpaperColorPolicyTest.kt`
- Modify: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/TtfxWallpaperConfigTest.kt`

**Behavior:**

- Store the latest `OmarchySystemThemeColors` and fingerprint in `TtfxEngine`.
- `onComputeColors()` returns the mapped `WallpaperColors` on API 27+ when synchronization is enabled.
- If synchronization is disabled, return `null` and do not notify.
- During `loadState()`, compute the new palette after reading `LauncherSettings`.
- Call `notifyColorsChanged()` only when:
  - API is 27+;
  - synchronization is enabled;
  - the engine has a valid palette;
  - the new fingerprint differs from the last reported fingerprint.
- Post notification on the main handler.
- Do not notify on every TTFX animation frame, visibility change, file-observer duplicate, or identical settings reload.
- Continue forcing live-wallpaper audio off.

**Step 1: Write failing deduplication tests**

Model the decision as a pure policy so tests prove first load, identical reload, changed palette, disabled sync, and re-enabled sync.

**Step 2: Run focused tests and verify RED**

```bash
./gradlew testDebugUnitTest --tests '*TtfxWallpaper*Test'
```

**Step 3: Implement color reporting and notification deduplication**

**Step 4: Run tests and verify GREEN**

**Step 5: Commit**

```bash
git add app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/TtfxWallpaperService.kt \
  app/src/test/kotlin/cl/villagranquiroz/ohm_launcher
git commit -m "feat: report Omarchy colors from live wallpaper"
```

---

### Task 7: Make the capability explicit in both distribution policies

**Objective:** Document and test that public Material You integration is allowed in Play and direct distributions, while leaving room for future direct-only privileged integration.

**Files:**
- Modify: `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/DistributionPolicy.kt`
- Modify: `app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/DistributionPolicyTest.kt`

**Policy fields:**

```kotlin
val allowPublicSystemThemeIntegration: Boolean get() = true
val allowPrivilegedSystemThemeIntegration: Boolean get() = !playStore
```

Only the first field is used by this implementation. The second is an explicit boundary and must not activate root/Shizuku/overlay behavior.

**Step 1: Update tests first**

Require public integration for both distributions and privileged integration only for direct APK.

**Step 2: Run and verify RED**

```bash
./gradlew testDebugUnitTest --tests cl.villagranquiroz.ohm_launcher.DistributionPolicyTest
```

**Step 3: Add the policy fields**

**Step 4: Run and verify GREEN**

**Step 5: Commit**

```bash
git add app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/DistributionPolicy.kt \
  app/src/test/kotlin/cl/villagranquiroz/ohm_launcher/DistributionPolicyTest.kt
git commit -m "test: define system theme distribution boundary"
```

---

### Task 8: Validate theme changes without Activity or wallpaper loops

**Objective:** Prove that Android configuration changes emitted by wallpaper updates do not recreate or repeatedly initialize the launcher.

**Files:**
- Review: `app/src/main/AndroidManifest.xml`
- Review: `app/src/playRelease/AndroidManifest.xml`
- Modify only if missing: Activity `android:configChanges` entry for assets paths and relevant wallpaper-triggered configuration changes.
- Add focused instrumentation diagnostics only if existing logs are insufficient.

**Verification procedure:**

1. Build and install a debug/direct APK on the real Redmi.
2. Record the launcher PID and Activity initialization marker.
3. Select a dark theme with a distinctive accent.
4. Wait for wallpaper and colors to settle.
5. Select a light theme with a different accent.
6. Confirm:
   - one wallpaper write per distinct theme;
   - one color notification per distinct theme when live wallpaper is active;
   - stable process and no repeated Activity initialization;
   - `dumpsys wallpaper` reports a changed wallpaper ID/colors when supported;
   - HOME and Recents use the intended wallpaper;
   - SystemUI icon contrast remains readable.
7. Re-select the same theme and require zero additional wallpaper write/color notification.

**Commands:**

```bash
adb devices -l
adb -t <transport-id> shell pidof cl.villagranquiroz.ohm_launcher
adb -t <transport-id> shell dumpsys wallpaper
adb -t <transport-id> shell dumpsys activity activities | grep cl.villagranquiroz.ohm_launcher
adb -t <transport-id> logcat -d | grep -E 'OhmSystemTheme|MainActivity'
```

Do not claim success from screenshots alone. Pair visual evidence with PID, logs, settings readback, and wallpaper state.

**Commit only if code or manifest changes are required.**

---

### Task 9: Verify the user preference end to end

**Objective:** Prove the toggle controls only Android-side synchronization and never disables Omarchy styling inside the launcher.

**Test matrix:**

1. Enable preference, select theme A:
   - Ohm palette/background changes.
   - Android wallpaper changes.
   - live wallpaper reports theme A colors.
2. Disable preference, select theme B:
   - Ohm palette/background changes to B.
   - Android wallpaper/colors remain at the previous applied state.
3. Restart the process:
   - preference remains disabled;
   - Ohm still renders theme B.
4. Re-enable preference:
   - current theme B synchronizes once without requiring theme re-selection.
5. Cancel a settings-dialog change:
   - original preference and wallpaper behavior remain unchanged.

**Automation:**

Add unit coverage for state transitions and use ADB/JEV for every device UI action. Capture sanitized screenshots of launcher, Quick Settings, and a Material You-compatible system surface where HyperOS exposes one.

---

### Task 10: Full build, policy, and artifact verification

**Objective:** Confirm the feature is safe and identical at the shared-core level in both channels.

**Files:**
- Review: `app/src/main/AndroidManifest.xml`
- Review: `app/src/playRelease/AndroidManifest.xml`
- Review: `app/build.gradle.kts`
- Review: `app/src/main/res/xml/ttfx_wallpaper.xml`
- Update docs only after implementation behavior is verified.

**Step 1: Run complete checks**

```bash
./gradlew testDebugUnitTest lintPlayRelease :app:assembleRelease :app:assemblePlayRelease :app:bundlePlayRelease
```

Expected: exit 0 with no new warnings.

**Step 2: Inspect the Play merged manifest**

Require:

- no `WRITE_SECURE_SETTINGS`;
- no overlay-management permission;
- no root/Shizuku service;
- existing Play-only accessibility service remains unchanged and limited to Recents;
- `SET_WALLPAPER` remains the only required wallpaper mutation permission;
- TTFX wallpaper service remains non-exported except as required by the standard wallpaper service contract.

**Step 3: Verify APK/AAB contents and signatures**

Check both APKs install, package/version metadata are correct, and the Play AAB is release-signed.

**Step 4: Run the real-device matrix**

- Direct APK on Redmi/HyperOS.
- Play APK on Redmi/HyperOS.
- API 24 emulator for compatibility.
- API 31+ emulator for Material You behavior.

**Step 5: Verify no channel regression**

- Play: no LAN server, clipboard sync, all-files access, notification access, or remote accessibility control.
- Direct: all existing authenticated integrations continue working.
- Both: identical local Omarchy palette/background and public Android dynamic-color behavior.

**Step 6: Do not upload automatically**

The current Play release already consumed internal code 10. Before any new Play upload:

1. obtain explicit authorization;
2. increment only `versionCode` to an unused value;
3. preserve or change `versionName` only according to the user's explicit release decision;
4. rebuild and repeat the Play release audit;
5. upload only the newly verified AAB.

---

## Phase 2: Optional Ohm-managed static/video live wallpaper

Implement this only after Phase 1 is stable and the user approves the additional scope.

**Goal:** Let the Ohm live wallpaper render static images and videos as well as TTFX, so Android can receive the explicit Omarchy palette even when TTFX animation is disabled.

**Likely files:**

- `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/TtfxWallpaperService.kt`
- New renderer abstraction under `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/wallpaper/`
- `app/src/main/kotlin/cl/villagranquiroz/ohm_launcher/TtfxWallpaperConfig.kt`
- Focused unit and instrumentation tests.

**Constraints:**

- User must explicitly set Ohm as live wallpaper through the system picker.
- Render exactly the selected image/video; do not tint it to manipulate color extraction.
- Pause video/TTFX rendering while invisible.
- Bound decode size, frame rate, and memory.
- Keep lockscreen behavior explicit and user-controlled.
- Preserve the same public API implementation in Play and direct APK.

Phase 2 is not required for Phase 1 acceptance. Static wallpapers in Phase 1 continue using Android's native color extraction, while TTFX live wallpaper supplies the exact Omarchy-derived seed colors.

---

## Risks and mitigations

- **OEM palette differences:** HyperOS may derive tones differently from Pixel Android. Verify behavior, but do not add OEM-private APIs. Document the result as an approximation.
- **Unsupported third-party apps:** Apps without Dynamic Color will not change. State this in the setting description.
- **API 24 class verification:** Isolate API 27 framework types and run an API 24 install/launch test before merging.
- **Wallpaper update loop:** Deduplicate both wallpaper writes and `notifyColorsChanged()` by stable fingerprints; verify Activity initialization count and PID.
- **Visible wallpaper distortion:** Never alter image pixels solely to bias Monet extraction.
- **Setting disabled after prior sync:** Do not restore an unknown historical wallpaper automatically. Stop future writes and leave the current system wallpaper unchanged.
- **Live wallpaper not selected:** `onComputeColors()` only affects Android while the Ohm live wallpaper is active. Static wallpaper sync remains the fallback.
- **Play policy regression:** Use public wallpaper APIs only and inspect the merged Play manifest before every upload.
- **Release collision:** Code 10 is already consumed by Play; use a new internal code for any later artifact.

---

## Completion evidence

The implementation is complete only when all of the following are preserved together:

- focused TDD evidence for palette mapping, settings persistence, wallpaper gating, and notification deduplication;
- complete Gradle test/lint/build output;
- Play merged-manifest audit;
- signed direct APK and Play APK/AAB metadata;
- API 24 launch evidence;
- API 31+ Material You evidence;
- real Redmi/HyperOS before/after screenshots plus `dumpsys wallpaper` and stable-PID logs;
- preference enabled/disabled/re-enabled behavior across process restart;
- no regression in direct-only integrations;
- no Play upload or publication without a separate explicit authorization.
