# Google Play Data safety — OhmLauncher

Working candidate, updated 2026-11-04. This is source documentation, not a saved
Play Console declaration or evidence of Google approval. Recheck the exact signed
artifact and live Console form before any submission. No publication is authorized.

## Independent device connection

Omarchy Link is independent of Flux. The native Link QR client owns its Android
Keystore identity, pinned desktop certificate, foreground session and per-device
permissions. It talks directly to the approved desktop over mutual TLS. Only
operations covered by that peer's grants are allowed. Installing or updating the
app does not approve a peer or grant a capability.

The phone exchanges its connection/identity metadata, authenticated status,
permitted catalogs and supported theme data with the selected PC. A real existing
connection to the user's PC was verified without adding trust or grants. This is
not evidence that all Link operations or all device/network combinations work.

OmaBridge is a planned optional transport using its own authenticated peers and
service grants, not a Flux dependency or authority shortcut. It is not integrated
or enabled by this candidate. The current SDK HTTP request API is not a drop-in
replacement for Link's length-prefixed TLS protocol.

Separate legacy compatibility code still includes Flux/CMS documents and optional
signed replies. Those are not the default Omi UI or the native Link dependency.
If used, reply text goes to the user's selected PC and may then reach that user's
AI provider. The legacy journal retains IDs/metadata and bounded unsent drafts;
attempted reply bodies are removed. Audit any reachable legacy UI before submission;
hiding advanced Omi views is not a reason to omit a data flow from review.

Optional legacy HTTP pairing/theme routes and directly configured HTTP t3 routes
are authenticated but unencrypted. Do not claim all traffic is encrypted while
these remain available. TLS/HTTPS protections apply to their respective routes.

## Omi: local o3 job notifications

Omi shows current o3 work notices grouped by the types o3 already declares:
attention, finished, and work status. Tapping a notice opens o3's launcher activity;
Ohm does not execute notification actions or embed an o3 conversation/terminal.

- Notification access is a separate, optional Android special-access grant, with
  an in-app disclosure and a user-controlled Settings step. It is not accessibility
  access and is never automatically enabled.
- Android's grant exposes notifications broadly. The Play listener filters to
  `dev.avillagran.ot3android` before reading/displaying job text; summary notices,
  unrelated groups and all other apps' notices are excluded from this feature.
- At most 50 current notices are held in memory, with bounded title/body text.
  Removal, expiry and listener disconnection remove them. No disk history is kept.
- Titles and bodies are not transmitted to Link, Flux, OmaBridge, an AI provider
  or a developer server. The feature introduces no notification upload or analytics.
- The broader legacy app-badge behavior remains Direct-only; this does not enable
  arbitrary notification forwarding in Play.
- Revocation stops Omi's notice feed. Opening o3 and the launcher remain available.

## Accessibility and other local data

The optional navigation AccessibilityService performs Android Recents only after
a direct user press; it cannot read windows, type, tap, inject gestures or accept
network actions. The selected component is stable between editions. Android's
saved authorization is read separately from the live service connection: an
unbound service must not be treated as a revoked permission. No permission is
restored by a local boolean or privileged Settings write.

Installed-app metadata supports the HOME app list/search/open function. Optional
microphone samples support on-device audio-reactive visuals, without audio
recording/upload. Camera access is optional for QR scanning. Selected wallpapers,
launcher settings and widgets stay in app-specific storage. Pairing credentials
and trust state remain private; clearing app storage or uninstalling deletes them.
Closing a foreground session is not the same as deleting stored pairing data.

The optional OWL widget importer reads only the document selected by the user
through Android's document picker, without broad storage access or persisting a
URI grant. Compatible declarative text is copied into private app storage (64 KiB
per source, up to 64 imports) and retained in the local widget catalog. Removing
a desktop tile leaves its imported source available to reuse; clearing app storage
or uninstalling removes the catalog. Imported sources are not uploaded or forwarded
to a desktop. Unsupported host capabilities are rejected before publication.

## Play Console answers still require review

- There are no developer-operated analytics, ads, accounts or data-upload backend.
  User-directed PC/provider flows must still be evaluated against the actual form;
  do not default every collection/sharing category to No without reviewing them.
- The local o3 notification feature does not send notification content off-device.
  Document its special access, purpose, in-app disclosure and deletion behavior.
- Encryption-in-transit answers must account for remaining cleartext HTTP routes.
- Confirm optional microphone/camera, installed-app visibility and accessibility
  declarations against the exact merged manifest and listing.
- App-local data can be deleted by clearing storage or uninstalling; the user's PC,
  o3 and any separately configured provider retain their own data independently.

## Artifact and runtime gates

- `allowBackup=false`, min24/target36; no broad-storage/SMS grants or inbound LAN
  server enabled by Play, and no new foreground service in this change.
- Play includes the minimal navigation service and the optional o3-filtered
  notification listener. Do not repeat the old claim that it has no listener.
- Inspect the manifest diff explicitly. QR camera and the notification listener
  are declared features, not reasons to assert an unchanged old manifest.
- Test enabled-but-unbound navigation, owner replacement, revocation and edition
  changes; settings permission is not inferred from an in-process singleton.
- Test o3-only filtering, grouping, removals/expiry, process/listener recreation,
  opening o3 and denial/revocation without enabling permissions on the user's behalf.
- Native view tests do not prove hardware permission retention or notification
  delivery. Those checks still need an authorized test installation and human grants.

Primary policy references checked 2026-11-01:
[User data](https://support.google.com/googleplay/android-developer/answer/10144311),
[Accessibility](https://support.google.com/googleplay/android-developer/answer/10964491),
[Permissions and sensitive APIs](https://support.google.com/googleplay/android-developer/answer/16558241).
