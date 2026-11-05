package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SecurePairUriTest {
    private val id = "a".repeat(32)

    @Test fun canonicalUriParses() {
        val hint = SecurePairUri.parse("omarchy://secure-pair/v1?id=$id&host=192.168.1.31&port=1716&protocol=flux")
        assertEquals(SecurePairUri.Hint(id, "192.168.1.31", 1716), hint)
    }

    @Test fun ipv6HostParsesBracketlessAfterUriDecode() {
        val hint = SecurePairUri.parse("omarchy://secure-pair/v1?id=$id&host=fd12::1&port=1764&protocol=flux")
        assertEquals(SecurePairUri.Hint(id, "fd12::1", 1764), hint)
        val bracketed = SecurePairUri.parse("omarchy://secure-pair/v1?id=$id&host=%5Bfd12::1%5D&port=1764&protocol=flux")
        assertEquals(SecurePairUri.Hint(id, "fd12::1", 1764), bracketed)
    }

    @Test fun rejectsAnythingButAnExactLanBootstrap() {
        for (bad in listOf(
            // Wrong scheme/host/path/protocol.
            "https://secure-pair/v1?id=$id&host=192.168.1.31&port=1716&protocol=flux",
            "omarchy://pair/v1?id=$id&host=192.168.1.31&port=1716&protocol=flux",
            "omarchy://secure-pair/v2?id=$id&host=192.168.1.31&port=1716&protocol=flux",
            "omarchy://secure-pair/v1?id=$id&host=192.168.1.31&port=1716&protocol=kde",
            // Identity or port out of contract.
            "omarchy://secure-pair/v1?id=short&host=192.168.1.31&port=1716&protocol=flux",
            "omarchy://secure-pair/v1?id=$id&host=192.168.1.31&port=80&protocol=flux",
            "omarchy://secure-pair/v1?id=$id&host=192.168.1.31&port=99999&protocol=flux",
            // Non-LAN or non-literal hosts: loopback, link-local, public, hostname.
            "omarchy://secure-pair/v1?id=$id&host=127.0.0.1&port=1716&protocol=flux",
            "omarchy://secure-pair/v1?id=$id&host=169.254.1.1&port=1716&protocol=flux",
            "omarchy://secure-pair/v1?id=$id&host=8.8.8.8&port=1716&protocol=flux",
            "omarchy://secure-pair/v1?id=$id&host=fe80::1&port=1716&protocol=flux",
            "omarchy://secure-pair/v1?id=$id&host=example.invalid&port=1716&protocol=flux",
            // Query shape: missing, extra or repeated keys never parse.
            "omarchy://secure-pair/v1?id=$id&host=192.168.1.31&port=1716",
            "omarchy://secure-pair/v1?id=$id&host=192.168.1.31&port=1716&protocol=flux&token=x",
            "omarchy://secure-pair/v1?id=$id&id=$id&host=192.168.1.31&port=1716&protocol=flux",
        )) {
            assertNull(bad, SecurePairUri.parse(bad))
        }
    }

    @Test fun detectionIsCheapAndStrict() {
        assert(SecurePairUri.isSecurePair("omarchy://secure-pair/v1?id=$id&host=192.168.1.31&port=1716&protocol=flux"))
        assert(!SecurePairUri.isSecurePair("omarchy://192.168.1.31:8753?id=x&token=y"))
    }
}
