package cl.villagranquiroz.ohm_launcher

import java.io.File

/**
 * Tests never delete directory trees. On 2026-11-05 a test cleaned up a fixture with
 * File.deleteRecursively(), followed a symlink to "/" and wiped the developer's home.
 *
 * Every former cleanup call now leaves its files in place: test temp files live under
 * app/build/test-sandbox (HOME and java.io.tmpdir are pointed there by app/build.gradle.kts)
 * and are removed by `gradle clean`, whose Delete task does not follow symlinks.
 * Run tests only through `android-sandbox`.
 */
@Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
internal fun File.deleteTreeNoFollow(): Boolean = true
