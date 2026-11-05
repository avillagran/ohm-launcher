package cl.villagranquiroz.ohm_launcher

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class QuakeSessionLaunchTest {
    private val bin = File("/private/app/bin")
    private val home = File("/private/app/home")
    private val full = DistributionPolicy(false)
    private val host = QuakeSshHost("192.168.1.70", "kuyen", 22, QuakeSshMode.SHELL)

    @Test fun directSshStartsTheActualClientWithoutShellOrImplicitTrust() {
        val spec = QuakeSessionLaunch.plan(QuakeSessionTarget.Ssh(host), full, bin, home, "/system/bin/sh", "/system/bin/linker64")
        assertEquals("/system/bin/linker64", spec.executable)
        assertEquals(listOf("/system/bin/linker64", bin.resolve("dbclient").path, "-t", "-p", "22", "-l", "kuyen", "192.168.1.70"), spec.arguments)
        assertEquals("dbclient", spec.requiredTool)
        assertFalse(spec.arguments.contains("-y"))
        assertFalse(spec.arguments.contains("-c"))
    }

    @Test fun remoteHerdrIsAnExplicitFixedRemoteCommandNotInferredFromAPreview() {
        val target = QuakeSessionTarget.Ssh(host.copy(mode = QuakeSshMode.HERDR))
        val spec = QuakeSessionLaunch.plan(target, full, bin, home, "/system/bin/sh", "/system/bin/linker64")
        assertEquals("exec herdr", spec.arguments.last())
        assertEquals(listOf("/system/bin/linker64", bin.resolve("dbclient").path, "-t", "-p", "22", "-l", "kuyen", "192.168.1.70", "exec herdr"), spec.arguments)
    }

    @Test fun localHerdrRunsTheBundledRuntimeRatherThanTypingIntoAShell() {
        val spec = QuakeSessionLaunch.plan(QuakeSessionTarget.LocalHerdr, full, bin, home, "/system/bin/sh", "/system/bin/linker64")
        assertEquals("/system/bin/linker64", spec.executable)
        assertEquals(listOf("/system/bin/linker64", bin.resolve("herdr").path), spec.arguments)
        assertEquals("herdr", spec.requiredTool)
    }

    @Test fun playRefusesEveryManagedRuntimeBeforeLaunch() {
        val play = DistributionPolicy(true)
        for (target in listOf(QuakeSessionTarget.LocalHerdr, QuakeSessionTarget.Ssh(host),
            QuakeSessionTarget.Ssh(host.copy(mode = QuakeSshMode.HERDR)))) {
            try {
                QuakeSessionLaunch.plan(target, play, bin, home, "/system/bin/sh", "/system/bin/linker64")
                fail("Play must reject managed runtime $target")
            } catch (_: IllegalStateException) { }
        }
    }

    @Test fun malformedHostsNeverBecomeCommandsOrOptions() {
        for (value in listOf("-proxy", "host;id", "host\nnext", "host/user", " host", "host ", "[::1]", "host..name")) {
            try { QuakeSshHost(value, "user", 22, QuakeSshMode.SHELL); fail("Accepted $value") }
            catch (_: IllegalArgumentException) { }
        }
        for (value in listOf("-u", "a@b", "a b", "user;id", "")) {
            try { QuakeSshHost("host", value, 22, QuakeSshMode.SHELL); fail("Accepted user $value") }
            catch (_: IllegalArgumentException) { }
        }
        for (port in listOf(0, -1, 65536)) {
            try { QuakeSshHost("host", "user", port, QuakeSshMode.SHELL); fail("Accepted port") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun dnsAndIpv6AreRetainedExactlyWithoutTrustInference() {
        for (value in listOf("host.example", "MacBook.local", "100.64.0.1", "::1", "fd00::70")) {
            val target = QuakeSessionTarget.Ssh(host.copy(host = value))
            assertEquals(value, QuakeSessionLaunch.plan(target, full, bin, home, "sh", "linker").arguments.last())
        }
    }
}
