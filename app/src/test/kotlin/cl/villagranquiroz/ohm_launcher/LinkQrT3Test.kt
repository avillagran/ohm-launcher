package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LinkQrT3Test {
    private val endpoint = LinkQrT3Endpoint.parse("http://192.168.1.50:3773")!!
    private val token = "t3s_testtoken0123456789abcdef"

    private class RecordingTransport(private val response: LinkQrT3HttpResponse) {
        val urls = mutableListOf<String>()
        val headerSets = mutableListOf<Map<String, String>>()
        val transport: (String, Map<String, String>) -> LinkQrT3HttpResponse = { url, headers ->
            urls += url
            headerSets += headers
            response
        }
    }

    private fun json(status: Int, body: String) = LinkQrT3HttpResponse(status, "application/json; charset=utf-8", body)

    private val shellBody = """{
        "schemaVersion": 2, "snapshotSequence": 7,
        "threads": [
            {"id": "thread:kimi:01JABCDEFGH", "title": "Fix launcher", "projectId": "ohm", "status": "running", "extra": true},
            {"id": "02jabcdef-uuid-0001", "title": "Docs", "projectId": "", "status": "done"}
        ]
    }"""

    @Test fun sendsProtocolHeaderAndBearerToken() {
        val recording = RecordingTransport(json(200, shellBody))
        val client = LinkQrT3DirectClient(transport = recording.transport)
        val (status, threads) = client.shell(endpoint, token)
        assertEquals(2, status.threads)
        assertEquals("Fix launcher", threads[0].title)
        assertEquals("ohm", threads[0].project)
        assertEquals("running", threads[0].status)
        assertEquals("", threads[1].project)
        val headers = recording.headerSets.single()
        assertEquals("2", headers[LinkQrT3.PROTOCOL_HEADER])
        assertEquals("Bearer $token", headers["Authorization"])
        assertTrue(recording.urls.single().endsWith("/api/orchestration/shell"))
    }

    @Test fun boundedMapsProjectionMessagesAndEncodesThreadId() {
        val recording = RecordingTransport(json(200, """{
            "projection": {"messages": [
                {"role": "user", "text": "hola\nmundo", "id": "m1"},
                {"role": "assistant", "text": "ok"}
            ], "other": 1}
        }"""))
        val client = LinkQrT3DirectClient(transport = recording.transport)
        val messages = client.bounded(endpoint, token, "thread:kimi:01JABCDEFGH")
        assertEquals(2, messages.size)
        assertEquals("user", messages[0].role)
        assertEquals("hola\nmundo", messages[0].text)
        assertTrue(LinkQrT3.render(messages).contains("[assistant]\nok"))
        assertTrue(recording.urls.single().contains("/api/orchestration/threads/thread%3Akimi%3A01JABCDEFGH/bounded"))
    }

    @Test fun rejectsInvalidThreadIdsBeforeAnyRequest() {
        val recording = RecordingTransport(json(200, "{}"))
        val client = LinkQrT3DirectClient(transport = recording.transport)
        for (bad in listOf("", "a", "../escape", "has/slash", "has\\\\slash", "x".repeat(129), "ab..cd")) {
            assertThrows(IllegalArgumentException::class.java) { client.bounded(endpoint, token, bad) }
        }
        assertTrue(recording.urls.isEmpty())
    }

    @Test fun unauthorizedBecomesUnauthorizedException() {
        val client = LinkQrT3DirectClient(
            transport = { _, _ -> LinkQrT3HttpResponse(401, "text/plain", "denied") })
        assertThrows(LinkQrT3Exception.Unauthorized::class.java) { client.shell(endpoint, token) }
        val forbidden = LinkQrT3DirectClient(
            transport = { _, _ -> LinkQrT3HttpResponse(403, "text/html", "forbidden") })
        assertThrows(LinkQrT3Exception.Unauthorized::class.java) { forbidden.shell(endpoint, token) }
    }

    @Test fun spaHtmlWith200IsDetectedAsNotJson() {
        val client = LinkQrT3DirectClient(
            transport = { _, _ -> LinkQrT3HttpResponse(200, "text/html; charset=utf-8", "<html><body>SPA</body></html>") })
        assertThrows(LinkQrT3Exception.NotJson::class.java) { client.shell(endpoint, token) }
        val noType = LinkQrT3DirectClient(
            transport = { _, _ -> LinkQrT3HttpResponse(200, null, "{}") })
        assertThrows(LinkQrT3Exception.NotJson::class.java) { noType.shell(endpoint, token) }
    }

    @Test fun ioFailuresBecomeUnreachable() {
        val failing = LinkQrT3DirectClient(transport = { _, _ -> throw IOException("lan down") })
        assertThrows(LinkQrT3Exception.Unreachable::class.java) { failing.shell(endpoint, token) }
        val serverError = LinkQrT3DirectClient(
            transport = { _, _ -> LinkQrT3HttpResponse(500, "application/json", "{}") })
        assertThrows(LinkQrT3Exception.Unreachable::class.java) { serverError.shell(endpoint, token) }
    }

    @Test fun malformedJsonBecomesMalformed() {
        val client = LinkQrT3DirectClient(
            transport = { _, _ -> json(200, """{"threads": "not-a-list"}""") })
        assertThrows(LinkQrT3Exception.Malformed::class.java) { client.shell(endpoint, token) }
        val broken = LinkQrT3DirectClient(
            transport = { _, _ -> json(200, "{not json") })
        assertThrows(LinkQrT3Exception.Malformed::class.java) { broken.shell(endpoint, token) }
    }

    @Test fun enforcesBoundsOnShellAndBounded() {
        val tooManyThreads = json(200, """{"threads": [${(0..256).joinToString(",") {
            """{"id":"thread:t%02d","title":"t","projectId":"","status":"idle"}""".format(it) }}]}""")
        val client = LinkQrT3DirectClient(transport = { _, _ -> tooManyThreads })
        assertThrows(LinkQrT3Exception.Malformed::class.java) { client.shell(endpoint, token) }

        val tooManyMessages = json(200, """{"projection":{"messages":[${(0..64).joinToString(",") {
            """{"role":"user","text":"x"}""" }}]}}""")
        val bounded = LinkQrT3DirectClient(transport = { _, _ -> tooManyMessages })
        assertThrows(LinkQrT3Exception.Malformed::class.java) { bounded.bounded(endpoint, token, "thread:t:000001") }
    }

    @Test fun shellExtractsUpdatedAtWhenPresent() {
        val millis = LinkQrT3DirectClient(transport = { _, _ -> json(200, """{
            "threads": [{"id":"thread:kimi:01JABCDEFGH","title":"t","projectId":"p",
                "status":"running","updatedAt":1735689600000}]
        }""") })
        val (_, threads) = millis.shell(endpoint, token)
        assertEquals(1735689600000L, threads[0].updatedAt)

        // Epoch seconds are also accepted by the decoder; consumers normalize.
        val seconds = LinkQrT3DirectClient(transport = { _, _ -> json(200, """{
            "threads": [{"id":"thread:kimi:01JABCDEFGH","title":"t","projectId":"p",
                "status":"running","updatedAt":1735689600}]
        }""") })
        assertEquals(1735689600L, seconds.shell(endpoint, token).second[0].updatedAt)

        // Absent / null updatedAt means unknown (0).
        val absent = LinkQrT3DirectClient(transport = { _, _ -> json(200, """{
            "threads": [{"id":"thread:kimi:01JABCDEFGH","title":"t","projectId":"p","status":"running"}]
        }""") })
        assertEquals(0L, absent.shell(endpoint, token).second[0].updatedAt)
    }

    @Test fun shellParsesIsoUpdatedAtAndToleratesGarbage() {
        // The real server reports ISO-8601 strings for updatedAt (verified against
        // 0.0.46-nightly); those must order correctly as millis.
        val iso = LinkQrT3DirectClient(transport = { _, _ -> json(200, """{
            "threads": [{"id":"thread:kimi:01JABCDEFGH","title":"t","projectId":"p",
                "status":"running","updatedAt":"2026-10-13T06:55:54.710Z"}]
        }""") })
        assertTrue(iso.shell(endpoint, token).second[0].updatedAt > 1_790_000_000_000L)

        // A garbage string is "unknown activity", never a malformed document: this
        // field feeds ordering, not validity.
        val bad = LinkQrT3DirectClient(transport = { _, _ -> json(200, """{
            "threads": [{"id":"thread:kimi:01JABCDEFGH","title":"t","projectId":"p",
                "status":"running","updatedAt":"soon"}]
        }""") })
        assertEquals(0L, bad.shell(endpoint, token).second[0].updatedAt)
    }

    @Test fun environmentIdUsesBareBearerWellKnownRoute() {
        val recording = RecordingTransport(json(200, """{"environmentId":"env-abc-123"}"""))
        val client = LinkQrT3DirectClient(transport = recording.transport)
        assertEquals("env-abc-123", client.environmentId(endpoint, token))
        assertTrue(recording.urls.single().endsWith("/.well-known/t3/environment"))
        val headers = recording.headerSets.single()
        assertEquals(null, headers[LinkQrT3.PROTOCOL_HEADER])
        assertEquals("Bearer $token", headers["Authorization"])

        val badId = LinkQrT3DirectClient(transport = { _, _ -> json(200, """{"environmentId":"bad id!"}""") })
        assertThrows(LinkQrT3Exception.Malformed::class.java) { badId.environmentId(endpoint, token) }
        val extra = LinkQrT3DirectClient(transport = { _, _ -> json(200, """{"environmentId":"x","extra":1}""") })
        assertThrows(LinkQrT3Exception.Malformed::class.java) { extra.environmentId(endpoint, token) }
        val denied = LinkQrT3DirectClient(
            transport = { _, _ -> LinkQrT3HttpResponse(401, "application/json", "{}") })
        assertThrows(LinkQrT3Exception.Unauthorized::class.java) { denied.environmentId(endpoint, token) }
    }

    @Test fun validatesEndpointAndToken() {
        assertNotNull(LinkQrT3Endpoint.parse("http://192.168.1.50:3773"))
        assertNotNull(LinkQrT3Endpoint.parse("https://192.168.1.51:8443/"))
        assertEquals("http://192.168.1.50:3773",
            LinkQrT3Endpoint.parse(" http://192.168.1.50:3773/ ")?.base)
        assertEquals("http://192.168.1.50:3773",
            LinkQrT3Endpoint.parse("http://192.168.1.50")?.base) // default t3 port
        for (bad in listOf("", "ftp://x:1", "http://user@192.168.1.50:3773", "http://127.0.0.1:3773",
            "http://localhost:3773", "http://192.168.1.50:3773/x", "http://192.168.1.50:3773?a=1",
            "http://192.168.1.50:70000", "http://[::1]:3773")) {
            assertNull("Expected reject: $bad", LinkQrT3Endpoint.parse(bad))
        }
        assertTrue(LinkQrT3ConfigStore.validToken(token))
        assertFalse(LinkQrT3ConfigStore.validToken("short"))
        assertFalse(LinkQrT3ConfigStore.validToken("has space"))
        assertFalse(LinkQrT3ConfigStore.validToken("line\nbreak"))
        assertThrows(IllegalArgumentException::class.java) {
            LinkQrT3DirectClient(transport = { _, _ -> json(200, shellBody) }).shell(endpoint, "bad token")
        }
    }

    @Test fun threadIdValidationCoversT3Forms() {
        assertTrue(LinkQrT3.validThreadId("thread:kimi:01JABCDEFGH"))
        assertTrue(LinkQrT3.validThreadId("02jabcdef-uuid-0001"))
        // Real provider native-thread ids are 73 chars ("thread:provider:<engine>:native-thread:<uuid>").
        assertTrue(LinkQrT3.validThreadId("thread:provider:codex:native-thread:01a1334d-7554-7a70-a057-856925a93863"))
        assertFalse(LinkQrT3.validThreadId("ab"))
        assertFalse(LinkQrT3.validThreadId(".."))
        assertFalse(LinkQrT3.validThreadId("a/b"))
    }
}
