package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test

class QuakeSessionPolicyTest {
    @Test fun runtimeCapabilitiesAreExplicitAndSeparatedFromSecureReads() {
        for (play in listOf(true, false)) {
            val policy = DistributionPolicy(play)
            for (property in listOf("AllowLocalHerdrRuntime", "AllowDirectHostTerminal")) {
                val getter = policy.javaClass.methods.firstOrNull { it.name == "get$property" }
                assertNotNull("Missing granular Quake capability: $property", getter)
                assertEquals(!play, getter!!.invoke(policy))
            }
            assertTrue(policy.allowSecureLink)
            assertTrue(policy.allowHerdr)
            assertTrue(policy.allowSecureThemes)
        }
    }
}
