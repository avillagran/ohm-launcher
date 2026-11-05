# Omi notifications and navigation reliability

Current user requirements, 2026-11-01:

- Omi opens a short list of o3 work notifications grouped by type. A notice opens
  o3. Embedded project/session/terminal/reply views are hidden from this entry.
- Fix repeated accessibility setup. Android's saved authorization and a live
  service instance are different states, not one permission boolean.
- Keep the menu and existing launcher elements. Link remains independent of Flux;
  OmaBridge is the desired optional device transport, not a reason to merge identities.

## Accessibility diagnosis and correction

### Live Xiaomi diagnosis — 2026-11-04, 22:40 UTC

After the user enabled wireless debugging, the existing authorized Xiaomi became
available. Read-only ADB observations now distinguish the actual failure:

- `enabled_accessibility_services` still contains `.OmarchyNavigationService`.
- Android's accessibility dump lists the same component in **Enabled services**
  and **Crashed services**, with no own bound or binding service.
- Global `accessibility_enabled` is `0`. The saved component was not forgotten in
  this capture; Android considers the service failed/inactive.
- The app's exit history records repeated `ScreenOffCPUCheckKill` terminations
  after roughly 24–29% CPU use over 10–25 minutes, other excessive-CPU exits, and
  several 5-second input-dispatch ANRs. The current APK is still 0.0.8/c14,
  installed on 2026-11-02. No update, restart or permission change was performed.

The minimal service shares the app process. Losing that process is consistent
with a disconnected/failed accessibility service, but this snapshot/history does
not establish which exact exit caused the current crashed marker. ANR stack traces
were not retrieved, so the precise UI-blocking call remains unknown. The official
[AOSP service connection](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/accessibility/java/com/android/server/accessibility/AccessibilityServiceConnection.java)
also marks a service crashed after binder death; the word does not by itself
prove an exception in Ohm's navigation callback.

Source review identified a concrete background-rendering defect: `NativeTtfxView`
kept its native renderer alive while attached even if hidden; submit/resize could
also start it while hidden. Its previous lifecycle did not stop the child on
screen-off. This is a plausible contributor to the recorded CPU terminations,
not proof of their only cause. The correction gates process/audio by visibility,
interactive screen state and wallpaper ownership; cancels a child arriving after
visibility loss; and suspends wallpaper rendering/ticks without a visible surface.

The accessibility reader now checks global active state without discarding saved
selection. The UI reports selected-but-inactive rather than claiming a stale
singleton is connected or indefinitely promising a connection is merely pending.
Direct's blocked-input prompt also consults the gesture component's selection.
Minimal service lifecycle logs contain state only, no screen content.

Evidence, with only own service/process metadata:
`/var/tmp/ohm-launcher-correction-check/navigation-nov04.json`.
The new corrections passed an offline full Play build (1m14s), including
lintVital/signing, and 281 tests with zero failures/errors (1 separate Rust fixture
test skipped). Six accessibility cases and three renderer lifecycle cases pass.
Candidate APK 0.0.8/c14: SHA-256
`8f990b1dbb8c593dfdb6e1d27e8517a492fdf6050916c92c0ca7fe4ec4c892b6`,
87,499,229 bytes. Its signature matches the APK freshly read from the phone;
apksigner and ZIP alignment checks pass. Requested permissions are identical.
This candidate has **not been installed**; a specific authorization is still needed
before updating. Sleep/wake CPU consumption and recovery from Android's crashed
service state are not yet verified on the corrected hardware build. No permissions
were changed to recover the crashed service. Artifact verification:
`/var/tmp/ohm-launcher-correction-check/candidate-nov04.json`.

### Analysis checkpoint — 2026-11-04

The user describes the accessibility access as the permission which hides system
navigation. Those are separate mechanisms: window immersion uses
`WindowInsetsControllerCompat`; the minimal accessibility service supplies the
replacement Recents action. Ohm deliberately shows system navigation whenever
that service is disconnected, even if its Android authorization remains selected.
`MainActivity.applyCompactSystemNavigation` and `CompactNavigationPolicy` implement
this fallback. Seeing the bar again alone cannot establish that a permission was
revoked. Android can also temporarily reveal immersive bars following an edge swipe.

The installed correction already separates selected/connected states, fences old
service owners and preserves the minimal component in every edition. The existing
2026-11-02 reports show 4 accessibility, 2 compact-navigation and 8 bar-mode tests
passing; they were inspected, not rerun for this analysis. The APK still hashes to
the installed authorized `110528f6…` artifact. No new APK or phone update was made.

Remaining gaps found by source review:

- `OmarchyDialogBuilder` applies only `SettingsDialogSurface`, which does not apply
  navigation immersion to the dialog window. A focused native dialog may therefore
  reveal system navigation while the Activity's access/connection stays intact.
  This is a localized reproduction hypothesis, not a hardware-confirmed revocation.
- In Direct remote input, `AndroidOmarchyApiAdapter.input` still maps a missing
  gesture singleton to `accessibility_disabled`; `MainActivity.onRemoteInputBlocked`
  prompts without reading the saved selection. That route still needs the same
  selected/connected distinction. It does not explain the Play launcher by itself.
- The older Link Activity updates bars on resume/focus, but does not observe service
  state changes like MainActivity; a late bind may leave its visual state stale.
- MainActivity observes global `ACCESSIBILITY_ENABLED`, but the state reader only
  reads selected components and local instances. Global state and Android's
  bound/crashed-service state are missing diagnostic inputs; a saved component
  alone does not prove a usable service connection.
- Direct's full gesture service and the minimal navigation service are different
  components. Play removes the full gesture service intentionally. A grant to that
  Direct-only component cannot silently migrate to the minimal service; stabilizing
  the latter does not preserve the former across that edition change.

No production call disables these accessibility services, writes their secure
selection, or stops them explicitly. No current evidence identifies an OEM battery
policy as the cause. Nav also lacks lifecycle diagnostics sufficient to identify a
past service failure. On 2026-11-04 `adb devices -l` returned no attached device;
the latest hardware checkpoint (2026-11-02) had no Ohm accessibility selection.
It cannot demonstrate retention of an enabled grant.

The next hardware capture should compare, at the same moment, Android's selected
components/global state, own bound/crashed services, and navigation visibility for
the focused Ohm window. Record before/after sleep and wake, Activity recreation,
and opening/closing a dialog. Keep component selection and service connection
separate; no ADB permission changes or inferred grants are needed. Only attribute
a real revocation after observing the selected component disappear.

Official references checked for this analysis:
[immersive bars](https://developer.android.com/develop/ui/views/layout/immersive),
[system-managed accessibility lifecycle and Recents](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService).

Observed on the Xiaomi: no Ohm accessibility component was selected when checked.
The installed APK before the update and the authorized update both declare the
same navigation component. Accessibility selection was not captured before the
update, so this observation does not prove when or why Android disabled it.
No accessibility permission or system setting was modified by the agent.

Verified code defects:

1. The toolbar used only an in-process singleton to decide that permission was
   missing. An authorized-but-unbound service could therefore show setup again.
2. An old service's onUnbind could clear the instance belonging to a newer owner.
3. The navigation component existed only in Play. Switching to Direct/debug could
   remove that component and invalidate its Android-selected authorization.

`NavigationAccessibilityAccess` now reads Android's own selected components,
keeps unknown/unbound/disabled states separate, and never persists a replacement
permission flag. The toolbar keeps its own menu, offers permission setup only for
actual disabled authorization, and leaves system navigation available while the
service is unavailable. Failed Recents requests do not become permission prompts.
A Settings observer and service lifecycle broadcasts refresh the UI. Owner checks
prevent stale unbind/destroy callbacks from clearing a newer instance.

`OmarchyNavigationService` is declared in the common manifest with the same name
in Play and Direct/debug. Play still excludes the full gesture/input service.
This prevents that edition transition from deleting the minimal navigation
component; it does not promise to override an Android/OEM revocation or preserve
an older Direct-only gesture grant when the full service is intentionally absent.

## Omi data and UI

The existing notification listener gains a narrow Play use: it filters to
`dev.avillagran.ot3android` and o3's actual work groups (`ot3-attention`,
`ot3-finished`, and the `ot3-activity` card). It does not guess a phase from text.
Summary duplicates, unrelated apps/groups, malformed expiry and expired notices
are dropped. Up to 50 current notices remain in memory, with bounded text; there
is no notification history file or network forwarding. Disconnect/removal/expiry
clear the relevant data. The broader existing app-badge path remains Direct-only.

Android notification access is broad and optional. The app explains that fact,
then lets the user open Settings. It never grants access. It reads the existing
selection instead of treating an unbound listener as missing authorization.
The popup stays useful without access: it can open o3 without collecting notices.
The o3 package and launcher component were verified against source and the phone's
activity resolver. Tapping a row launches o3; it never sends a notification action,
command, prompt or approval. Omi's badge now counts only these local o3 notices.
Legacy embedded session code remains hidden from the default Omi and Link UI.

## Evidence

- The authorized old APK (`ab2e1f2f7f244223e8805ad3ea2e83a69eef32738240d41f79618a5815ce1b8c`)
  was installed with `adb install -r`. HOME, appId, CE/DE data inodes and camera/
  microphone grant states were verified unchanged. Cold launcher start succeeded.
- The independent Link panel restored the existing pinned PC connection and showed
  its verified-connection label and existing `herdr.read, themes.read` grants.
  No pairing/grant was added. Connection status is hardware evidence; receipt
  delivery, remote control and all Link features were not exercised.
- Animated launcher capture did not yield fresh XML; a task-local capture process
  returned `Killed`. Its temporary device helper was removed. A fresh stock
  UIAutomator capture succeeded on the static native Link panel. No stale capture
  or guessed-coordinate action was used. A queued read-only Herdr navigation
  choice was not executed after the user changed Omi's scope.
- Latest Gradle run: 234 cases, 233 passed,
  zero errors/failures, 1 skipped (explicit Rust fixture absent).
  Includes accessibility state/ownership, menu persistence, notification filtering,
  expiry and grouped popup click behavior, plus widget and Link regressions.
- Full Play Kotlin/Java/native/dex/resources/lintVital/signing build succeeded.
  Debug and Play merged manifests each contain exactly one stable navigation
  component and the notification listener; Play omits full gesture accessibility.
- New candidate: `app/build/outputs/apk/playRelease/app-playRelease.apk`,
  0.0.8/c14, 87496633 bytes, SHA-256 `110528f66210496797531784e4a9fa4a3e17d68903aac4b0b19d52434acf36a9`.
  Signature matches the installed baseline; apksigner and ZIP alignment checks pass.
  **Installed on the Xiaomi on 2026-11-02 after explicit authorization.**
  Readback SHA-256 matches the approved artifact. HOME, appId, CE/DE data inodes,
  camera/microphone runtime grants and accessibility/notification selections were
  identical before and after. Both special-access selections were empty; no grant
  was added during installation.
- 2026-11-02: after the user unlocked the phone and opened Omi, a fresh native
  UI capture showed the simple popup with 5 attention notices and 2 finished
  notices. Only its static title and open button were sent to Jev; job text was
  excluded. One fresh, semantically revalidated tap of `ABRIR O3` brought
  `dev.avillagran.ot3android/.MainActivity` to the foreground. No o3 UI or
  conversations were captured. Ohm was then brought back to the foreground.
  Notification access was already selected at the start of this UI test and
  stayed selected; accessibility was empty before/after. The agent did not enable
  either access. This later observation does not change the empty selections
  recorded immediately after installation. Evidence:
  `/var/tmp/ohm-launcher-ui-control/omi-open-result.json`.

## Remaining runtime checks

The authorized update preserved HOME/data and the selections present at that time.
The user, not an agent/ADB command, enables any desired special access. Omi's real
grouped popup and its open-o3 button are now verified on the phone. New job arrival,
removal/expiry and tapping an individual notice remain separate runtime checks.
With accessibility enabled by the user, test sleep/wake, launcher recreation,
service reconnect and a same-component update without repeated setup. The current
evidence does not establish permanent OEM permission retention; accessibility
was disabled throughout this UI test.

OmaBridge's local source `/home/node/Work/omabridge` is clean at
`b5cd1b504c3a872f41c73b5ec92f851834822602`, matching the inspected mobile SDK source.
Its ABI v1 supports authenticated service HTTP, peer reads, refresh and explicit
management. It currently exposes no generic byte-stream/forward operation in its
mobile JSON API, while native Link uses length-prefixed TLS frames. A real Link
transport integration needs a reviewed stream adapter or an explicit Link HTTP
contract; merely passing Link frames to serviceRequest would not work. No SDK
integration, grant/publication, daemon change or relay setup was deployed here.

References:
- [OmaBridge mobile SDK](https://github.com/avillagran/omabridge/blob/b5cd1b504c3a872f41c73b5ec92f851834822602/mobile-sdk/src/lib.rs)
- [Mobile administration](https://github.com/avillagran/omabridge/blob/b5cd1b504c3a872f41c73b5ec92f851834822602/docs/mobile-administration.md)
- [Android AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)
- [Google Play sensitive APIs](https://support.google.com/googleplay/android-developer/answer/16558241)
