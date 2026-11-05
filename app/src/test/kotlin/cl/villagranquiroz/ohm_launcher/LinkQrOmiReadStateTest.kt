package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException

/** Covers the live reader, not the removed offline-cache state model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkQrOmiReadStateTest {
    private val agent = LinkQrHerdrAgent("key", "instance", "session", "Fixture", "working", false, "owner", 7, emptyList())
    private fun row(value: LinkQrHerdrAgent = agent) = LinkQrHerdrInstance("instance", "Fixture", "#AABBCC", value.session, true, false, false, listOf(value))
    @Test fun freshnessRequiresForegroundExactSessionAndCurrentLease() {
        assertTrue(LinkQrOmiReadGuards.catalogFresh(true, true, true, 100, 100))
        for (flags in listOf(Triple(false, true, true), Triple(true, false, true), Triple(true, true, false))) {
            assertFalse(LinkQrOmiReadGuards.catalogFresh(flags.first, flags.second, flags.third, 100, 100))
        }
        assertFalse(LinkQrOmiReadGuards.catalogFresh(true, true, true, 0, 0))
    }

    @Test fun offlineDirtyAndGapCatalogsCannotResolveTheSelection() {
        for (unavailable in listOf(row().copy(online = false), row().copy(dirty = true), row().copy(gap = true))) {
            assertNull(LinkQrOmiReadGuards.currentAgent(listOf(unavailable), agent))
        }
    }

    @Test fun successfulRemovalAndEveryTargetIdentityChangeRejectTheOldSelection() {
        assertNull(LinkQrOmiReadGuards.currentAgent(emptyList(), agent))
        for (changed in listOf(agent.copy(owner = "other"), agent.copy(key = "other"),
            agent.copy(session = "other"), agent.copy(instance = "other"))) {
            assertFalse(LinkQrOmiReadGuards.sameTarget(agent, changed))
            assertNull(LinkQrOmiReadGuards.currentAgent(listOf(row(changed)), agent))
        }
    }

    @Test fun selectionClearAndReplacementRejectLateTargets() {
        assertFalse(LinkQrOmiReadGuards.sameTarget(null, agent))
        assertFalse(LinkQrOmiReadGuards.sameTarget(agent.copy(key = "replacement"), agent))
        assertTrue(LinkQrOmiReadGuards.sameTarget(agent.copy(title = "New backend title", sequence = 8), agent))
    }

    @Test fun resolvingAnExactAgentDoesNotReorderOrCopyTheBackendCatalog() {
        val other = agent.copy(key = "second", title = "Z urgent")
        val ordered = listOf(row().copy(agents = listOf(other, agent)))
        assertSame(agent, LinkQrOmiReadGuards.currentAgent(ordered, agent))
        assertEquals(listOf("Z urgent", "Fixture"), ordered.single().agents.map { it.title })
        assertNull(LinkQrOmiReadGuards.currentAgent(listOf(row().copy(agents = listOf(agent, agent))), agent))
    }

    @Test fun clockRollbackAndTtlExpiryCannotExtendFreshness() {
        assertFalse(LinkQrOmiReadGuards.catalogFresh(true, true, true, 500, 499))
        assertTrue(LinkQrOmiReadGuards.catalogFresh(true, true, true, 500, 12_500))
        assertFalse(LinkQrOmiReadGuards.catalogFresh(true, true, true, 500, 12_501))
    }

    @Test fun certificateAndMalformedDataErrorsAreNotRetryableNetworkFailures() {
        assertTrue(LinkQrOmiReadGuards.isTransientReadFailure(SocketTimeoutException()))
        assertFalse(LinkQrOmiReadGuards.isTransientReadFailure(IllegalArgumentException("invalid schema")))
        assertFalse(LinkQrOmiReadGuards.isTransientReadFailure(SSLHandshakeException("invalid certificate")))
        assertFalse(LinkQrOmiReadGuards.isTransientReadFailure(SocketTimeoutException().apply { initCause(CertificateException()) }))
        assertFalse(LinkQrOmiReadGuards.isTransientReadFailure(SecurityException()))
    }

    @Test fun cyclicAndUnboundedExceptionChainsFailClosed() {
        val first = SocketTimeoutException()
        val second = RuntimeException(first)
        first.initCause(second)
        assertFalse(LinkQrOmiReadGuards.isTransientReadFailure(first))
        var deep: Throwable = SocketTimeoutException()
        repeat(17) { deep = RuntimeException(deep) }
        assertFalse(LinkQrOmiReadGuards.isTransientReadFailure(deep))
    }

    @Test fun actualPauseClearsCatalogSelectionAndScheduledReadsWithoutOpeningATransport() {
        val controller = Robolectric.buildActivity(LinkQrConnectActivity::class.java).create()
        val activity = controller.get()
        ReflectionHelpers.setField(activity, "nativeCatalog", listOf(row()))
        ReflectionHelpers.setField(activity, "nativeCatalogAt", 100L)
        ReflectionHelpers.setField(activity, "nativeReadAt", 100L)
        ReflectionHelpers.setField(activity, "nativeDetailAgent", agent)
        ReflectionHelpers.setField(activity, "nativePreviewRefresh", Runnable { error("must be cancelled") })
        ReflectionHelpers.setField(activity, "nativeQuakeRefresh", Runnable { error("must be cancelled") })
        ReflectionHelpers.callInstanceMethod<Any?>(activity, "onPause")
        assertTrue(ReflectionHelpers.getField<List<*>>(activity, "nativeCatalog").isEmpty())
        assertEquals(0L, ReflectionHelpers.getField<Long>(activity, "nativeCatalogAt"))
        assertEquals(0L, ReflectionHelpers.getField<Long>(activity, "nativeReadAt"))
        assertNull(ReflectionHelpers.getField<Any?>(activity, "nativeDetailAgent"))
        assertNull(ReflectionHelpers.getField<Any?>(activity, "nativePreviewRefresh"))
        assertNull(ReflectionHelpers.getField<Any?>(activity, "nativeQuakeRefresh"))
        assertTrue(ReflectionHelpers.getField<Long>(activity, "nativePreviewGeneration") > 0)
        assertNull(ReflectionHelpers.getField<Any?>(activity, "session"))
        controller.destroy()
    }
}
