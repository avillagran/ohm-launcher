# Quake / exact Herdr session: native bridge checkpoint

## Implemented and exercised

The native composition now resolves the exact source catalog target, reads its
explicit profile/session mapping, verifies its synthetic active lease against the
actual disposable PTY process, retains `NativeOwnerBoundConnection`, and transfers
only its prepared socket to a copied/hash-pinned protected CLI. Parent descriptors
keep CLOEXEC; remapping occurs only in the child. The source API never dispatches
input.

`secure-link-sources/src/native_cli_records.rs` in the companion repository provides
a bounded live stdout-record reader. It validates native ANSI frame geometry,
canonical base64, unsigned sequences and exact receipt/close shapes. It does not
launch a process or authorize a peer; the caller must supply IO deadlines,
cancellation and current source/owner authority. The isolated composed fixture
uses it to deliver the first full frame before releasing stdin commands.

Five exact native cases pass: positive owner-bound CLI/retained PTY, lease-loss
refusal before a second input, and the three existing source-selection/source-loss/
explicit-cancellation cases. Lease restoration does not reopen the connection.
The copied CLI and PTY children are reaped. An interrupted early relay regression
exposed a fixture cleanup defect: after CLI failure, a parent's retained socket
alias could keep the native reader blocked. The fixture now explicitly shuts down
that exact connection before joining its reader. The interrupted attempt remains
in the evidence and is not counted as a completed test.

Actual captured stdout from the positive Rust CLI fixture is retained test-only in
`app/src/test/resources/herdr/native-cli-owner-bound.jsonl`; its origin and hash are
recorded in `third_party/herdr/native-cli-corpus-provenance.json`. Fresh Kotlin tests
feed that exact corpus through the strict codec and Termux emulator/Canvas. This is
captured-native-output compatibility, not simultaneous TLS or physical-device
interoperation. No remote terminal content was taken from production.

The staged Android surface now binds output and IME to one immutable channel and
latches the first full frame until drawing. It confirms its exact sequence and
SHA-256 of the original raw CLI record (including newline), never a normalized
JSON reconstruction. Subsequent output is queued under byte/count limits. Input
stays closed before confirmation, on hidden/detached windows, clipped geometry,
source replacement or uncertainty. Surface-size changes currently close the
channel instead of pretending that protected resize has completed. These checks
run against real emulator/Canvas APIs in Robolectric; `onDraw` completion is not
proof of GPU presentation or physical phone paint, and grants remain independent.

## Final verification

- Canonical source crate: 67 passed, one explicitly ignored, no failures; true
  all-targets Clippy with `-D warnings` passes.
- Isolated native composition: five unique exact cases passed, no ignored cases in
  their explicit executions; true all-targets Clippy passes. Its inherited build
  script contributor-policy advisory remains recorded.
- Android Direct and Play: each has 1,120 cases, 1,115 passed, five optional external
  interoperability skips, and no failures/errors. Play lint has no errors and 177
  inherited warnings.
- The frozen native source/dependency closure contains 3,176 files and matches
  its post-run inventory. No process executing either owned native binary remains.
- Detailed logs, source inventories, hashes and the portable native fixture patch
  are under `/home/node/.hermes/cache/scratch/actual-owner-bound-cli-20261012/`;
  `verification.json` is the summary.

## Reusable process broker candidate (2026-10-12)

An isolated reusable `ProtectedCliBroker` now runs the actual copied native CLI
against the owned native server and retained PTY. It is not promoted to the
canonical companion or connected to network dispatch. The initial real fixture
failed because `File::try_clone` shares the executable's file offset: hashing the
clone after the first hash read produced a false digest mismatch. The corrected
pin uses offset-independent reads. Child execution uses the retained executable
FD, not a fresh lookup of its original pathname; socket and executable remapping
occurs only in `pre_exec`, with parent CLOEXEC preserved.

The candidate exposes live records, exact raw-line sequence/digest confirmation,
single-flight byte input, correlated `pty_written` receipts, release, cancellation
and owned process reaping. Nonblocking pipe IO uses one monotonic budget, including
partial records. Quiet live waiting is separate from pending operation expiry.
Trusted source/policy callback latency is not itself forcibly interruptible.

Four explicit native subprocess cases pass against a frozen test executable:

- First live full frame, exact executed inode, process reaping and private HOME
  removal before fixture teardown.
- Premature input refusal, then Unicode, carriage return, escape/arrow and control
  bytes on the unchanged PTY/PID, two correlated syscall receipts, and quarantined
  release. This does not attest an application-level result or owner handback.
- Lease removal after the first actual write, second-input refusal, no extra PTY
  bytes, and irreversible closure after restoring the same synthetic lease.
- Synthetic local-policy withdrawal after the first actual write, second-input
  refusal, no extra PTY bytes and owned CLI reaping.

The candidate source suite has 69 passing cases and one explicit ignored helper;
source and native all-targets strict Clippy and the native normal-binary build
pass. The frozen public compile/runtime input superset has 2,316 unchanged
files. Source claims, registry lease and local policy remain visibly synthetic.
The candidate's private HOME IO/cleanup still needs descriptor-relative directory
replacement hardening before promotion; none of these local passes establishes
human consent, a peer grant, atomic lease/peer admission at the writer, TLS or
physical phone acceptance.

Implementation and retained failures/final evidence:
`/home/node/.hermes/cache/scratch/broker-process-real-20261012/`.
The final report is `final-gate/verification.json`. No production process,
executable, enrollment or phone APK changed in this process-broker slice.

## Retained HOME follow-up (2026-10-12)

The isolated successor at
`/home/node/.hermes/cache/scratch/broker-home-fd-20261012/` retains the private
parent directory and creates HOME with `mkdirat`/`openat`. Literal dot/parent/empty
components are rejected before filesystem access; every traversal component uses
no-follow directory descriptors. Only the child receives directory FD 5 and uses
`fchdir`; HOME/XDG/TMPDIR reference that retained FD instead of the original name.

Real regressions reproduced an orphaned HOME after parent replacement, accepted
input after replacing only the broker's HOME root while native owner observation
remained valid, and a child without the intended retained HOME descriptor. The
corrected broker fences input on the replacement, cleans the original owned HOME
through its retained parent, and leaves the replacement's sentinel unchanged.
The copied CLI's actual FD 5 and cwd match the owned directory inode. The earlier
source compile/lifetime failure and strict Clippy refusal are preserved separately
from the corrected successful gate.

Fresh results: 72 source cases pass with one explicit ignored helper; six actual
CLI/server/PTY cases pass with no skips in their explicit execution. Both
all-targets strict Clippy gates and the normal native build pass. The 2,316 public
inputs remain unchanged through the final frozen executable rerun; no owned test
or CLI process remains. Evidence is `corrected-gate/verification.json`.

This fixes parent-path replacement selection; it is not a proof of atomic unlink
against replacement of the final HOME name inside that same parent. Failure after
`mkdirat` but before retaining the new directory can still leave an empty private
directory. These cleanup bounds and trusted callback latency remain explicit
before production promotion. No network writer, installed runtime, APK, consent
or grant was changed, and phone Quake still uses the preview path.

## Authenticated Gateway control boundary (2026-10-12)

The isolated parent implementation at
`/home/node/.hermes/cache/scratch/gateway-control-parent-20261012/` now exercises
real `Gateway`/`RunningService` enrolled API mTLS against a separately injected
`ProtectedBackend`. The earlier delegated copy only added unused declarations;
its compile-only result is not this implementation or functional evidence.

The protected route never calls generic `DataSource.call`. A backend is absent by
default and can be installed only through a trusted local mutable Gateway before
service ownership. `herdr.read` is a discovery prerequisite, not write authority.
The backend must independently enforce source-local temporary permission and
native owner/runtime/lease/epoch fences. Context is minted from the authenticated
certificate/pin and registered TLS connection ID, not caller parameters, and is
checked before and after dispatch. Disconnect invalidates the stored context and
notifies that exact backend context.

The candidate schema uses `herdr.control.start` with exact instance/session/agent
and cols/rows; `herdr.control.step` with stream UUID plus poll, confirm or bounded
base64 input; and `herdr.control.release` with the stream UUID. Confirmation names
the canonical unsigned sequence and raw-record SHA-256. Unknown identity claims,
extra members, positional arrays, invalid geometry and noncanonical encodings are
rejected before backend dispatch. Kotlin has not adopted this schema yet.

Eight explicit real API mTLS cases pass: positive synthetic backend context,
default absence with a permissive read source, denied synthetic local permission,
disconnect cleanup, other-connection refusal, other-peer refusal, strict malformed
request rejection and synthetic release. The full Gateway suite has 31 passes and
one opt-in ignored interoperability fixture; strict all-targets Clippy and the
normal executable build pass. Final frozen rerun and unchanged 36-public-file
inventory are recorded in `final-gate/verification.json`.

This is transport-to-synthetic-backend evidence, not TLS-to-native-CLI/PTY evidence
or human consent. The later fixture composition below adds native broker evidence.
Registration/revocation races, context reuse across Gateway instances, trusted
callback latency and uncertain output require further review before promotion.
The ordinary service's 16-request/30-second limits are preserved, not claimed to
provide an accepted persistent terminal lifecycle. No installed services, grants,
APK or production pairing were changed.

## Actual API mTLS to native CLI/PTY composition (2026-10-12)

The isolated candidate at
`/home/node/.hermes/cache/scratch/native-mtls-composed-20261012/` adds an explicitly
injected `AdmittedNativeBackend`, supplied with an already-admitted retained broker,
exact target and expected client certificate pin. It never calls generic reads,
starts another PTY, obtains human consent or creates network grants. The actual
wire poll shape is `{stream, action: "poll"}`; the earlier shorthand `{stream}`
is rejected by the existing Gateway validator and must not be adopted by Kotlin.

Four actual API mTLS/native CLI/server/PTY cases pass against the copied pinned
CLI. They transmit the live full ANSI record, confirm its sequence and exact raw
newline-inclusive digest, send Unicode/control bytes into the retained PTY, and
read the native correlated `pty_written` receipt. The positive release receives
the actual `quarantined` record. Other cases disconnect or remove synthetic local
permission/source owner lease after the first acknowledged write; no second bytes
reach the PTY. Every case also rejects an enrolled same-certificate second TLS
connection borrowing the stream. PTY PID and exact captured bytes are preserved.

CLI reaping and private HOME removal are observed while Gateway/backend and
retained connection are still alive, before fixture shutdown or Drop can hide
lifecycle failures. The backend irreversibly retires on uncertain broker failure,
release or owner connection loss; it cannot reacquire or replay. Initial start
requires a full native frame matching the selected geometry. This adapter still
needs review for pending/unconfirmed local refusal semantics and callback latency.

The final copied test executable rerun passes all four cases; six retained native
broker cases, the source suite and Gateway suite also pass. Source/Gateway strict
all-targets Clippy and normal Gateway build pass. Native all-targets Clippy is
blocked at its build script because the recorded private Zig 0.16.0 executable is
missing; no download, toolchain upgrade or normal native rebuild was performed.
The exact source closure (6,279 files) is unchanged around the gate. Results,
retained failed attempts, binary hashes and copied executable are recorded in
`verified-gate/verification.json` and `verified-gate/frozen-native-mtls.log`.

Enrollment, owner integration claim and temporary source permission are synthetic
and disposable. This proves concurrent real transport/native IO, not production
consent, atomic peer revocation at the PTY syscall, persistent terminal availability,
phone rendering or application settlement. No candidate was promoted or installed.
Android still needs the exact peer/Omi mapping, TLS stream and Activity wiring.

## Kotlin control client and session adapter (2026-10-12)

The canonical app now carries the matching phone-side layers, still unused by any
production Activity path:

- `LinkQrCoreProtocol.kt` validates `herdr.control.start/step/release` with the same
  strict shapes as the Rust Gateway: exact members, lowercase hex identities,
  canonical stream UUID v4, geometry bounds, unsigned 64-bit sequences, lowercase
  SHA-256, and canonical padded standard Base64 input bounded to 4,096 bytes.
  `LinkQrStandardBase64.decode` takes an explicit decoded-byte bound so native frame
  records (up to the 262,144-byte wire cap) decode while input payloads stay at
  4,096. `readPeer` remains read-only; control operations never route through it.
- `QuakeNativeControlClient.kt` implements `QuakeNativeControlTransport` over one
  pinned mTLS connection: start returns the authoritative first full frame matching
  the requested geometry, frame confirmation sends sequence plus exact raw-record
  digest, input is single-flight with expected sequence, poll distinguishes an
  honest idle result from failure, and release consumes the stream once. Any
  refusal, malformed reply or stale state fences the connection irreversibly with
  no retry, reconnect or replay.
- `QuakeNativeControlSession.kt` binds that transport to `QuakeRemoteTerminalView`:
  the first frame is submitted only through the view's own fences, input unlocks
  solely after the view's draw confirmation round-trips, polled frames are decoded
  through the strict codec, receipts stay unreported syscall acknowledgments, a
  source `quarantined` record ends the session without a second release, poll
  failures end without replay, and a normal owner close attempts release exactly
  once. The bound view closes the channel; an unbound session closes it itself.

Seven Robolectric cases pass: three schema/loopback cases (positive
start/confirm/input/release flow, control never routed as reads, wrong-pin never
connecting, malformed boundary values rejected pre-IO) and four session cases
(source-close without release or replay, poll failure without replay plus normal
close releasing exactly once, non-full first frame refused, and a real loopback
mTLS loop confirming the digest, delivering exact Unicode/control input observed
by the fixture, and ending on source close). Full debug unit suite: 1,127 tests,
0 failures, 5 known optional skips.

Remaining before the phone goal: production Activity/Omi wiring that opens this
session from the exact selected agent, promotion of the server-side protected
backend (currently only an isolated candidate), real peer consent, and physical
device validation. This layer alone does not connect Quake to any real Herdr host.

## Activity wiring and production open path (2026-10-12)

`LinkQrConnectActivity` now attempts the interactive native stream when the owner
opens Quake from the exact selected Omi agent. `QuakeNativeControlClient.open`
dials only private-literal routes (plus the endpoint-store addresses) with one
shared deadline; connect-level failures fail over across distinct addresses,
while a valid denial or protocol failure is authoritative and never retried.
`QuakeNativeControlRunner` owns the bounded poll loop, joining its worker before
release so no late record touches a closed view.

On success the Activity binds `QuakeRemoteTerminalView` through
`QuakeNativeControlSession` with the same panel geometry/insets as the preview,
shows the IME, and logs `quake_control_open=true read_only=false`. Every refusal,
stale selection, lease loss or policy gate falls back to the existing read-only
preview (`quake_control_open=false reason=...`); session end from the source or
transport shows the honest unavailable state, and Back/pause closes the runner —
releasing exactly once through the session adapter. No local shell, fake input,
reconnect or replay exists in this path. `Session` now carries the enrolled
identity; the interactive attempt is gated on `allowSecureLink && allowHerdr`
(true in both distribution channels; the server remains the admission boundary).

Four new Robolectric cases pass: runner stops at source close without replay,
closing an idle runner joins and releases exactly once, production `open` rejects
loopback/duplicate/public/non-literal routes before any connection, and loopback
failover reaches the second address only after connect refusal. Full debug unit
suite: 1,131 tests, 0 failures, 5 known optional skips.

Still missing for the goal: the production Gateway has no protected backend
(isolated candidates only), so a real open currently refuses and falls back to
preview; there is no correlated resize, composing-text/deletion IME support, or
physical device evidence. The next step is promoting/reviewing the server-side
backend and broker, then a real phone run against the user's authorized desktop.

## Canonical server-side promotion (2026-10-12)

The reviewed candidate pieces are now in canonical `omarchy-link`
(branch `codex/flux-adapter`):

- `secure-link-sources/src/native_cli_broker.rs`: the retained-FD broker with
  retained-HOME anchoring, promoted with one deliberate change — the executable
  digest is no longer the candidate's frozen-test-binary constant; `CliConfig`
  now requires `expected_sha256` supplied by the deployment. `native_owner.rs`
  gained only the additive `terminal_id()` accessor the broker needs.
- `secure-link/src/core.rs`: the protected boundary (nine additive hunks verified
  by diff against the reviewed candidate): `ProtectedBackend`/`ProtectedContext`,
  `install_protected_backend` on the trusted local builder, `herdr.control.*`
  dispatch with strict validation, context minted from the authenticated
  certificate/pin and registered connection, disconnect invalidation, and
  `protected_context_current` recheck.
- `secure-link/src/native_backend.rs` (`AdmittedNativeBackend`) plus the eight
  `protected_mtls_*` regression tests.

Canonical gates after promotion: secure-link-sources 72 passed / 1 ignored;
secure-link 31 passed (all 8 protected_mtls) / 1 ignored; strict all-targets
Clippy and daemon build green; rustfmt clean.

Production behavior is intentionally unchanged: nothing installs a backend yet,
so `herdr.control.*` still refuses before dispatch. Remaining server work: the
production admission adapter (catalog target -> owner-bound connection -> broker
-> backend) with source-local human consent, a pinned herdr CLI carrying the
protected command, then daemon runtime setup and the authorized physical run.

## Production admission adapter and consent permit (2026-10-12)

Canonical `secure-link` now has the production factory backend
`native_control.rs`. On `herdr.control.start` it arms source-local consent first,
then resolves the exact catalog agent, attaches the owner-bound connection,
spawns the retained-FD broker with the deployment-pinned CLI, requires the first
full frame at the requested geometry, and serves one single-flight stream;
step/release mirror the reviewed synthetic backend, and any failure, release or
owner disconnect retires broker and permit without replay. The permit artifact
(`runtime/native-control.permit.json`, 0600, exclusive create, fsynced, TTL
bounded to one hour) is written only by the same-UID admin boundary via the new
`control.permit` / `control.permit.revoke` ops; the broker revalidates the armed
file's device/inode/digest at every boundary, so deleting or replacing it fences
mid-session, and a retiring session never deletes a newer permit.

The daemon installs the backend only with explicit flags: `serve ...
--native-control PATH --native-control-sha256 HEX64 --native-control-home-root
DIR` (all three required; root must be owned 0700). The real compiled binary was
smoke-tested to refuse partial flags, malformed digests and invalid roots before
any service work. Without flags the gateway keeps refusing control operations —
read-only behavior is unchanged.

Gates: secure-link 37 passed / 1 ignored (six new permit/admin tests, including
replacement-revokes and enrollment/grants preservation), strict all-targets
Clippy, daemon build, rustfmt clean.

The remaining blockers are deployment decisions, not code: which herdr CLI build
supplies the `protected` command and its pinned digest, starting the headless
herdr and the daemon with those flags, issuing a permit for the exact agent, and
the authorized physical phone run with real TLS confirmation.

## Not implemented or not accepted

The phone still opens the preview-only production Quake path. The new renderer,
input adapter and codec are not wired to a peer-owned interactive TLS stream.
The bounded record reader is not a complete production broker/process lifecycle.
No production Herdr executable/service was replaced or restarted, no APK was
installed for this checkpoint, and no grants, pairing or owner consent changed.

Next work must compose a retained production broker with the Rust Gateway and the
exact Omi/peer selection, rather than routing through legacy Flux reply/mailbox or
changing `readPeer` into an implicit writer. Keep every network control denied
until source-local human consent, exact owner/runtime/lease/epoch, a separately
scoped peer permission, and current connection authority are corroborated.
Observation revalidation is not an atomic syscall permit.

The native CLI confirms its own received full frame before exporting ANSI. That
is not confirmation of phone rendering: a broker must independently withhold all
input until the exact current phone viewport/frame is confirmed, and invalidate
that readiness on resize, foreground loss, owner/peer change and disconnect.
Uncommitted IME composition, deletion, viewport/resize correlation and production
Activity lifecycle wiring remain incomplete. There is no automatic reconnect,
input replay, local-shell substitution or assumed handback restoration.

Acceptance remains a real phone path: exact selected Herdr session -> pinned peer
stream -> authenticated source admission -> visible TUI -> keyboard/input/resize
on the retained PTY -> disconnect and revocation with no stale write or resend.
