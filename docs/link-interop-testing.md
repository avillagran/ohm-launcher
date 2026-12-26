# Omarchy Link interoperability tests

`LinkQrBloodInteropTest` runs the real Kotlin secure client against an Omarchy Link daemon binary, on loopback,
with synthetic identities. It is skipped unless `OHM_LINK_DAEMON_BIN` is set, and it only runs inside `android-sandbox`.
It never uses the desktop's real service or identity.

The binary must be built for the container (Debian 13, x86_64, `libssl.so.3`). Put a copy in its own directory:

```bash
D=$HOME/.cache/ohm-link-interop   # contains omarchy-link
ANDROID_SANDBOX_RO=$D android-sandbox --sh "OHM_LINK_DAEMON_BIN=$D/omarchy-link ./gradlew --no-daemon --offline \
  -I tools/link-interop.init.gradle :app:testDebugUnitTest --tests '*LinkQrBloodInterop*'"
```

The init script gives each class its own JVM, because the TLS version is fixed per process. Do not omit it.
Check the reports in `app/build/test-results/testDebugUnitTest/`: skipped tests also produce a successful build.

Covered on TLS 1.2 and 1.3, with the version 1 QR, the compact version 3 QR and the compact QR on a single port: pairing with a reduced grant, `link.status`,
`link.endpoints`, `link.forget`, an unenrolled certificate, a wrong secret and a wrong server pin.

Also covered, after pairing with the compact QR on a single port: the theme catalog, a background larger than 1 MiB checked by SHA-256,
and the same download completing after the daemon restarts.

Not covered: Android's own TLS provider and Keystore (the tests use the JVM's), a real network, or a phone.
