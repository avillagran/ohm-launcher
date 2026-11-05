package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkQrT3EnvTest {
    private val endpoint = LinkQrT3Endpoint.parse("http://192.168.1.50:3773")!!
    private fun environment(id: String = "env-0123456789abcdef", name: String = "Desktop") =
        LinkQrT3Environment(id, name, endpoint, "t3s_testtoken0123456789abcdef")

    @Test fun jsonRoundTripPreservesEnvironments() {
        val environments = listOf(environment(), environment("env-abcdef0123456789", "Laptop"))
        val decoded = LinkQrT3EnvJson.decode(LinkQrT3EnvJson.encode(environments))
        assertEquals(environments, decoded)
    }

    @Test fun jsonRejectsUnboundedDuplicateOrMalformedLists() {
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3EnvJson.decode(LinkQrT3EnvJson.encode(
                (0..16).map { environment("env-id-$it") }))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3EnvJson.decode(LinkQrT3EnvJson.encode(listOf(environment(), environment())))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3EnvJson.decode("""{"environments":[{"id":"x","name":"n","base_url":"http://192.168.1.50:3773"}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3EnvJson.decode("""{"environments":"nope"}""")
        }
    }

    @Test fun environmentValidatesFields() {
        assertThrows(IllegalArgumentException::class.java) { environment(name = "") }
        assertThrows(IllegalArgumentException::class.java) { environment(name = "x".repeat(65)) }
        assertThrows(IllegalArgumentException::class.java) { environment(name = "bad\u0001name") }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3Environment("bad id!", "n", endpoint, "t3s_testtoken0123456789abcdef")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3Environment("env-x", "n", endpoint, "short")
        }
    }

    @Test fun wireResultsParseWithExactShapes() {
        val list = LinkQrT3EnvJson.parseListResult(mapOf("environments" to
            listOf(environment().toWire())))
        assertEquals(1, list.size)
        val upserted = LinkQrT3EnvJson.parseUpsertResult(mapOf("environment" to environment().toWire()))
        assertEquals("Desktop", upserted.name)
        LinkQrT3EnvJson.parseDeleted(mapOf("deleted" to true))
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3EnvJson.parseListResult(mapOf("environments" to emptyList<Any>(), "extra" to 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3EnvJson.parseDeleted(mapOf("deleted" to false))
        }
    }

    @Test fun qrPayloadDecodesStrictly() {
        val payload = """{"schema":"ohm.t3env.v1","name":"Omarchy PC","base_url":"http://192.168.1.50:3773","token":"t3s_testtoken0123456789abcdef"}"""
        val parsed = LinkQrT3EnvQr.parse(payload)
        assertEquals("Omarchy PC", parsed.name)
        assertEquals("http://192.168.1.50:3773", parsed.base.base)
        assertTrue(parsed.id.startsWith("env-"))

        for (bad in listOf(
            """{"schema":"ohm.t3env.v2","name":"n","base_url":"http://192.168.1.50:3773","token":"t3s_testtoken0123456789abcdef"}""",
            """{"schema":"ohm.t3env.v1","name":"n","base_url":"http://user@192.168.1.50:3773","token":"t3s_testtoken0123456789abcdef"}""",
            """{"schema":"ohm.t3env.v1","name":"n","base_url":"http://192.168.1.50:3773","token":"short"}""",
            """{"schema":"ohm.t3env.v1","name":"","base_url":"http://192.168.1.50:3773","token":"t3s_testtoken0123456789abcdef"}""",
            """{"schema":"ohm.t3env.v1","name":"n","token":"t3s_testtoken0123456789abcdef"}""",
            """{"schema":"ohm.t3env.v1","name":"n","base_url":"http://192.168.1.50:3773","token":"t3s_testtoken0123456789abcdef","extra":1}""",
            "not json")) {
            assertThrows("Expected reject: $bad", IllegalArgumentException::class.java) { LinkQrT3EnvQr.parse(bad) }
        }
    }

    @Test fun storeUpsertSemanticsPreserveEditedNameAndCap() {
        val first = environment()
        val renamed = first.copy(name = "Renamed desktop")
        val upserted = LinkQrT3EnvJson.upserted(listOf(first), renamed)
        assertEquals(listOf(renamed), upserted)
        assertEquals("Renamed desktop", upserted?.single()?.name)
        // Capacity: a 17th environment is refused.
        val full = (0 until LinkQrT3Environment.MAX_ENVIRONMENTS).map { environment("env-cap-$it") }
        assertEquals(LinkQrT3Environment.MAX_ENVIRONMENTS, full.size)
        assertEquals(null, LinkQrT3EnvJson.upserted(full, environment("env-one-more")))
        // Delete filters by id only.
        assertEquals(listOf(first), LinkQrT3EnvJson.deleted(listOf(first, renamed.copy(id = "env-other")), "env-other"))
    }

    @Test fun bandPlanFlattensThreadsWithoutEnvironmentStep() {
        val single = environment()
        val singlePlan = LinkQrT3BandPlan.plan(listOf(single), emptyMap(), emptySet(), emptySet())
        assertEquals(1, singlePlan.size)
        assertEquals(null, singlePlan[0].environment) // no header, no env row step
        assertEquals(LinkQrT3BandState.LOADING, singlePlan[0].state)

        val laptop = environment("env-laptop000000001", "Laptop")
        val desktopThreads = listOf(
            LinkQrT3Thread("thread:kimi:01JABCDEFGH", "Fix", "ohm", "running"),
            LinkQrT3Thread("02jabcdef-uuid-0001", "Docs", "ohm", "done"))
        val plan = LinkQrT3BandPlan.plan(listOf(single, laptop),
            mapOf(single.id to desktopThreads), setOf(laptop.id), emptySet())
        assertEquals(2, plan.size)
        assertEquals(single, plan[0].environment) // headers per environment
        assertEquals(LinkQrT3BandState.READY, plan[0].state)
        assertEquals(desktopThreads, plan[0].threads)
        assertEquals(LinkQrT3BandState.UNAVAILABLE, plan[1].state) // per-env error, others intact
        assertEquals(emptyList<LinkQrT3Thread>(), plan[1].threads)

        // Unauthorized beats failed; loaded beats loading; empty ready list stays READY.
        val authPlan = LinkQrT3BandPlan.plan(listOf(single, laptop),
            mapOf(single.id to emptyList(), laptop.id to desktopThreads),
            setOf(single.id, laptop.id), setOf(single.id))
        assertEquals(LinkQrT3BandState.UNAUTHORIZED, authPlan[0].state)
        assertEquals(LinkQrT3BandState.UNAVAILABLE, authPlan[1].state)
        val readyEmpty = LinkQrT3BandPlan.plan(listOf(single), mapOf(single.id to emptyList()), emptySet(), emptySet())
        assertEquals(LinkQrT3BandState.READY, readyEmpty[0].state)
        assertEquals(emptyList<LinkQrT3Thread>(), readyEmpty[0].threads)

        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3BandPlan.plan(listOf(single, single), emptyMap(), emptySet(), emptySet())
        }
    }

    @Test fun wireOpsValidateThroughProtocol() {
        LinkQrProtocol.validateParams(LinkQrT3EnvOps.OP_LIST, LinkQrT3EnvOps.listParams())
        LinkQrProtocol.validateParams(LinkQrT3EnvOps.OP_UPSERT, LinkQrT3EnvOps.upsertParams(environment()))
        LinkQrProtocol.validateParams(LinkQrT3EnvOps.OP_UPSERT, mapOf(
            "name" to "n", "base_url" to "http://192.168.1.50:3773", "token" to "t3s_testtoken0123456789abcdef"))
        LinkQrProtocol.validateParams(LinkQrT3EnvOps.OP_DELETE, LinkQrT3EnvOps.deleteParams("env-0123456789abcdef"))
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrProtocol.validateParams(LinkQrT3EnvOps.OP_UPSERT, mapOf(
                "id" to "x", "name" to "n", "base_url" to "http://192.168.1.50:3773"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrProtocol.validateParams(LinkQrT3EnvOps.OP_UPSERT, mapOf(
                "name" to "n", "base_url" to "http://127.0.0.1:3773", "token" to "t3s_testtoken0123456789abcdef"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrProtocol.validateParams(LinkQrT3EnvOps.OP_DELETE, mapOf("id" to "bad id!"))
        }
        // Request serialization uses the existing wire and frame bounds.
        val request = LinkQrProtocol.request(LinkQrT3EnvOps.OP_UPSERT, LinkQrT3EnvOps.upsertParams(environment()),
            id = "123e4567-e89b-42d3-a456-426614174000")
        val frame = LinkQrFrameCodec.encodeRequest(request)
        assertTrue(frame.isNotEmpty() && frame.size <= LinkQrProtocol.MAX_FRAME_BYTES)
        // t3.envs list is an idempotent read; upsert/delete are not.
        assertTrue(LinkQrT3EnvOps.OP_LIST in setOf("t3.envs.list"))
        assertFalse(LinkQrT3EnvOps.OP_UPSERT in setOf("t3.envs.list"))
    }
}
