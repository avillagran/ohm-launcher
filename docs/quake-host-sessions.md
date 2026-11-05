# Quake host sessions and Secure Link routing

## Distinct connection paths

- **Phone shell:** a local Android shell rendered by the third-party Termux terminal libraries. It is not a remote host or an Omi agent.
- **Full edition, local Herdr:** explicit launch of the bundled third-party Herdr runtime. A missing or unusable runtime reports failure; it never falls back to the phone shell.
- **Full edition, direct SSH:** a manually saved host/user/port launched through the bundled third-party Dropbear client. Remote Herdr mode runs the fixed, explicitly selected `exec herdr` command. It opens the remote user's default Herdr workspace, not an Omi-selected owner. Host-key verification and authentication remain in the SSH terminal; saving a host grants no access.
- **Secure Link:** a separately enrolled, pinned mTLS peer. Its existing Herdr catalog/preview path remains read-only. Native interactive control and settled owner delivery are not completed by this routing work.

The Play edition rejects the bundled local Herdr and direct SSH launch paths. Authenticated Secure Link reads and their route metadata use the same narrow policy in both editions. No new grants, permissions, enrollment or automatic SSH fallback are introduced.

The canonical desktop Rust source layer resolves an Omi catalog selection to an immutable local native terminal selection, with fresh source/session/registration checks. Native terminal replacement invalidates the old opaque catalog key instead of silently retargeting a new PTY; ordinary output progress preserves the same selection.

The internal native connection now retains the companion socket's exact FD only after matching its UID/PID/process birth/boot to the selected API process. Missing, substituted, foreign-PID or non-private endpoints cannot trigger a default-session or CLI reconnect. Revalidation shuts down both directions on observed source/owner/socket/privacy loss and cannot resurrect the connection after identity restoration. Shared API/native dialing refuses a saturated Unix accept queue rather than blocking or retrying.

Owned synthetic Unix fixtures verify this transport boundary, including actual peer EOF before cleanup. The canonical source connection itself sends no native handshake or input and creates no controller, consent or write grant; a fixture transport marker is not a native frame or receipt. See the desktop repository's `secure-link/OMI_API.md` for the internal API and remaining controller boundary.

The isolated third-party Herdr candidate now implements the actual Unix `terminal session protected TARGET --socket-fd N` receiver, not merely its argument parser. It consumes an exclusively transferred connected descriptor, restores CLOEXEC, validates the socket, negotiates the published native terminal handshake under one absolute budget, and keeps that connection for the existing protected frame/input/release loop. A supplied invalid descriptor fails without resolving or reconnecting a default socket. Handshake refusal and timeout shut down retained aliases before cleanup.

A disposable native-server/PTY regression removes the socket pathname before negotiation and verifies first-frame output, ordered exact input bytes and the same existing child process over the retained FD. Additional fixtures cover malformed descriptors, non-socket and non-Unix streams, wrong handshakes and slow partial replies. These use synthetic source claims; receiving/hashing a frame and observing `pty_written` do not prove physical rendering, human consent, peer authority or application settlement. The candidate's normal binary and help are built and exercised, but it is not installed or bundled by this change. Peer/owner admission and Android Quake remain pending; this is not an interactive phone connection.

The native candidate also has an explicitly executed opt-in subprocess fixture: it launches the copied SHA-256-pinned normal CLI with an exclusively inherited FD 3, isolated HOME/XDG/environment and bounded stdin/stdout/stderr. With the socket pathname already removed, the child produces the first full-frame envelope, correlated ordered `pty_written` receipts and release output while preserving the collector's existing PID and exact byte stream. The child is waited/reaped before fixture cleanup and the executable hash is checked before/after use. This closes the spawned-CLI inheritance evidence gap, not the peer/owner consent gap; the ordinary suite intentionally ignores this fixture and the gate executes it separately.

An additional opt-in composition fixture now drives the canonical `DesktopSources` catalog, exact native resolver, retained connection and `prepare_child_socket` into the copied native CLI subprocess. The prepared descriptor carries the source-authored terminal target; the parent keeps CLOEXEC, retains the connection and revalidates it while driving the native server. Only the child's explicitly transferred descriptor is made inheritable. Private synthetic JSON metadata and registry rows are clearly separated from the real Unix native client, actor and existing PTY. The test verifies first-full-frame output, ordered exact bytes, unchanged PTY/PID, correlated syscall receipts and quarantined closure, then reaps the child. It does not corroborate an installed source hook, live owner lease, visible owner consent, peer grant, atomic write admission or application settlement.

The composition gate passes 38 source tests, 23 gateway tests and 67 unique focused native cases, including the disposable byte collector. Both native subprocess cases are intentionally ignored by the ordinary suite and successfully executed separately. The independent source subprocess helper and Kotlin/Rust interop fixture retain their ordinary ignored status. Package formatting, strict all-targets Clippy, gateway/native builds and canonical diff checks pass; the upstream native build-script advisory remains. No installed service, phone, pairing or grants were changed. The native candidate's local test dependencies and lock are resolved offline; it is still a non-shipped candidate.

The follow-up revocation regression removes source opt-in after the first exact PTY write, observes the canonical parent's denial and restores the same metadata before attempting a second write. The retained connection remains irreversibly revoked: the second bytes never reach the collector, no sequence-2 syscall receipt is emitted, and preparing another child socket fails. The CLI terminates and is reaped while the original PTY/PID is preserved. This tests observed source revocation, not atomic lease/peer admission or human consent.

The follow-up native gate passes 69 unique focused cases, including the collector and a deterministic FD-reuse cleanup regression; all three opt-in subprocess cases are executed explicitly. A preserved first gate failed because a cleanup assertion treated a retired FD integer reused by another thread as a leak. The three related fixtures now compare the original socket's device/inode rather than requiring the integer to remain unused, without changing production shutdown. Formatting and strict all-targets Clippy pass. Source/gateway and normal executable builds above are prior results, not reruns in this test-only follow-up.

The canonical connection now exposes idempotent internal `close()` for future broker cancellation on independently corroborated peer/consent loss, without modifying the source catalog. A deterministic concurrent-RPC regression reproduced successful revalidation after close completed; a final revoked-state check now denies that result. The actual CLI subprocess also stops after its first PTY write on explicit close with source metadata unchanged: no second bytes or receipt, no fresh prepared child socket, and no replacement of the PTY/PID. The callback is synthetic and does not implement authenticated broker admission.

The new common gate passes 40 source tests, 23 gateway tests and 70 unique focused native cases, including the collector; all four opt-in native subprocess cases execute separately. Source/gateway/native formatting, strict all-targets Clippy, gateway/native builds and canonical diff checks pass. The independent source helper and interoperability fixture keep their ordinary ignored status. Installed services, Android, pairing and grants remain unchanged.

## Multiple addresses for one identity

`link.endpoints` is an optional read with empty parameters. Its result has exactly these fields:

    schema = omarchy-link.endpoints.v1
    desktop_id, desktop_name, server_pin
    addresses, port, bootstrap

Android validates the exact enrolled desktop identity, certificate pin and ports. At most eight numeric addresses are accepted. Public addresses, hostnames, loopback, link-local, scoped IPv6 and numeric-alias duplicates are rejected. RFC1918, IPv6 ULA and shared IPv4 `100.64.0.0/10` are eligible routes, not evidence of trust or connectivity.

The route sidecar is stored separately at `filesDir/secure-link-endpoints/endpoints-v1.json`; sealed peer trust retains its original `filesDir/secure-link/peer-v1.bin` location. Metadata is bound to the enrollment host and both certificate identities. Another enrollment cannot inherit these routes. Empty advertisements withdraw alternatives while retaining the original enrollment endpoint. Malformed or quarantined state is not silently overwritten; uncertain publication remains fenced.

The Android restore flow reads authenticated status using stored routes and then requests optional endpoint metadata. A valid denial from an older server does not modify the sidecar. Herdr catalog and preview reads also use stored routes. The desktop advertisement is integrated into the canonical Rust daemon and verified with synthetic loopback mTLS, but this does not prove an installed desktop supports it.

The desktop defaults to no advertisement: its authenticated API returns `metadata_not_shared` until the same-UID admin configures `link.endpoints.configure` with an `addresses` array. Configuration is ephemeral and resets on restart. An explicit empty array produces a valid empty descriptor to withdraw alternatives; a denial is not a withdrawal. Neither operation alters peer enrollment or grants.

## Retry boundaries

`LinkQrTlsClient.readPeer` permits only allowlisted reads. All address attempts for one read share one total deadline and the same pinned peer. Only transient connection, routing, timeout or EOF failures may advance to another address. A protocol denial, malformed response, wrong certificate or changed desktop identity stops the operation.

Pairing, forgetting a peer, theme selection and interactive control are not accepted by the retrying read entry point. Their existing single-endpoint paths are not automatically replayed. A failed or uncertain managed Quake launch requires an explicit new selection before retry.

## Verification and remaining acceptance

Focused Kotlin fixtures exercise real loopback mTLS for read failover, pin mismatch reaching handshake, protocol denial, identity replacement, a shared deadline, worker completion, metadata refresh and prevention of stale publication. Persistence fixtures use in-memory storage; namespace tests inspect the production storage target. They do not prove physical Android filesystem behavior or rendered Activity navigation.

The current Android routing and Quake fixtures pass for debug and Play, and Kotlin compilation passes for debug, Play release and full release. This is not a packaged APK install, a physical SSH/Herdr session, a remote-overlay test or phone-to-desktop end-to-end delivery.

`LinkQrRustInteropTest` now exercises the actual Kotlin TLS client against the compiled Rust library Gateway on private loopback listeners. It performs synthetic bootstrap pairing and same-UID approval, authenticated status, default-off metadata denial, endpoint publication, sidecar withdrawal and certificate revocation. It verifies unchanged sealed trust during metadata reads and reaps its child before deleting all temporary identity/runtime state. This uses an in-memory Android store and a test-only Rust source, not AndroidKeyStore, the production `serve` source adapter or physical UI.

Run the frozen interoperability gate from the launcher checkout with the explicitly supplied cached Kotlin harness:

    python3 tools/validate_link_rust_interop.py --kotlin-harness /home/node/.hermes/cache/scratch/check_quake_ui_20261011.py

The gate builds offline under the shared lock, copies and hashes the exact Rust fixture/admin executables, checks source-input stability and runs the combined routing/Quake suites for real debug and Play BuildConfig. The verified run has 35 tests per variant with no omissions. Evidence includes nonsecret binary hashes, input inventory, raw JUnit logs and a report in the printed private scratch directory. The cached harness requires existing compiled variants and resolved offline dependencies; this is not a complete Gradle unit suite or APK build. The Rust fixture is intentionally ignored in ordinary Cargo runs and is executed explicitly by this gate.

Remaining acceptance includes physical session and terminal behavior, narrow native Herdr owner control, revocation and reconnect fencing, and verified delivery results. TLS pairing, installation and grants require their own explicit scope and human gates.

## Provenance

Ohm adapters are distinct from Termux's terminal renderer, Dropbear's SSH implementation and Herdr's workspace runtime. See README's third-party acknowledgements. No Omalauncher widget code or Arch environment is incorporated by this connection work.
