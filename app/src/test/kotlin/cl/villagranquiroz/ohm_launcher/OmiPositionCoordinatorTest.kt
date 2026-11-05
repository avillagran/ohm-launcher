package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OmiPositionCoordinatorTest {
    private val start = OmiPosition(.10, .20)
    private val first = OmiPosition(.31, .42)
    private val newest = OmiPosition(.73, .84)

    @Test fun onlyTheLatestIssuedRestoreCanApply() {
        val fence = OmiPlacementRestoreFence()
        val stale = fence.issue(interactionRevision = 4)
        val current = fence.issue(interactionRevision = 4)

        assertFalse(fence.accepts(stale, interactionRevision = 4))
        assertTrue(fence.accepts(current, interactionRevision = 4))
    }

    @Test fun durableRestoreOutranksAndPermanentlyFencesPendingSnapshots() {
        val fence = OmiPlacementRestoreFence()
        val snapshotBefore = fence.issue(interactionRevision = 4)
        val durable = fence.issueDurable(interactionRevision = 4)

        assertFalse("a newer durable request must outrank an older snapshot",
            fence.accepts(snapshotBefore, interactionRevision = 4))
        val snapshotDuring = fence.issue(interactionRevision = 4)
        assertFalse("snapshots issued while durable recovery is pending are blocked",
            fence.accepts(snapshotDuring, interactionRevision = 4))
        assertTrue(fence.accepts(durable, interactionRevision = 4))
        fence.complete(durable)

        assertFalse("completion must not revive a snapshot captured during the barrier",
            fence.accepts(snapshotDuring, interactionRevision = 4))
        val freshSnapshot = fence.issue(interactionRevision = 4)
        assertTrue("ordinary snapshots are allowed again after durable completion",
            fence.accepts(freshSnapshot, interactionRevision = 4))
    }

    @Test fun rejectedOrInteractionInvalidatedAuthorityReleasesItsBarrier() {
        val fence = OmiPlacementRestoreFence()
        val superseded = fence.issueDurable(interactionRevision = 4)
        val current = fence.issueDurable(interactionRevision = 4)

        fence.reject(superseded, interactionRevision = 4)
        assertTrue("rejecting an older durable token must leave the current one pending",
            fence.accepts(current, interactionRevision = 4))
        fence.complete(current)

        val rejected = fence.issueDurable(interactionRevision = 4)
        fence.reject(rejected, interactionRevision = 4)
        val afterRejection = fence.issue(interactionRevision = 4)
        assertTrue("a rejected authority must not strand lower-priority placement",
            fence.accepts(afterRejection, interactionRevision = 4))

        val interrupted = fence.issueDurable(interactionRevision = 4)
        fence.interactionChanged(interactionRevision = 5)
        assertFalse(fence.accepts(interrupted, interactionRevision = 5))
        val afterInteraction = fence.issue(interactionRevision = 5)
        assertTrue("new user interaction must release the obsolete authority barrier",
            fence.accepts(afterInteraction, interactionRevision = 5))
    }

    @Test fun userInteractionInvalidatesQueuedRestoreWithoutChangingRestoreOrdering() {
        val fence = OmiPlacementRestoreFence()
        val request = fence.issue(interactionRevision = 4)

        assertFalse(fence.accepts(request, interactionRevision = 5))
    }

    @Test fun queuedWriteAfterRecreationCompletesIntoCurrentOwner() {
        val coordinator = OmiPositionCoordinator()
        val oldDelivered = mutableListOf<OmiPosition>()
        val oldOwner = coordinator.registerOwner("root-a", start, oldDelivered::add) {}
        val write = checkNotNull(coordinator.beginWrite(oldOwner, first))
        val queuedDiskWrite = { coordinator.complete(write, first) }

        val currentDelivered = mutableListOf<OmiPosition>()
        coordinator.registerOwner("root-a", start, currentDelivered::add) {}
        assertEquals(listOf(first), currentDelivered)
        queuedDiskWrite()
        assertTrue("destroyed owner must not receive the completion", oldDelivered.isEmpty())
        assertEquals("write completion must target the recreated Activity", first, currentDelivered.last())
    }

    @Test fun completedWriteQueuedForUiBeforeRecreationStillReachesNewOwner() {
        val coordinator = OmiPositionCoordinator()
        val oldDelivered = mutableListOf<OmiPosition>()
        val oldOwner = coordinator.registerOwner("root-a", start, oldDelivered::add) {}
        val write = checkNotNull(coordinator.beginWrite(oldOwner, first))
        // Disk work finishes before recreation, while its main-thread completion is still queued.
        val queuedUiCompletion = { coordinator.complete(write, first) }

        val currentDelivered = mutableListOf<OmiPosition>()
        coordinator.registerOwner("root-a", first, currentDelivered::add) {}
        queuedUiCompletion()
        assertTrue("queued callback must not target the replaced owner", oldDelivered.isEmpty())
        assertEquals(listOf(first), currentDelivered)
    }

    @Test fun staleCompletionCannotOverwriteANewerPositionIntent() {
        val coordinator = OmiPositionCoordinator()
        val delivered = mutableListOf<OmiPosition>()
        val owner = coordinator.registerOwner("root-a", start, delivered::add) {}
        val stale = checkNotNull(coordinator.beginWrite(owner, first))
        val current = checkNotNull(coordinator.beginWrite(owner, newest))

        coordinator.complete(stale, first)
        assertTrue("stale completion must not publish", delivered.isEmpty())
        coordinator.complete(current, newest)
        assertEquals(listOf(newest), delivered)
    }

    @Test fun failedLatestWriteReportsFailureAndRestoresLastDurablePosition() {
        val coordinator = OmiPositionCoordinator()
        val delivered = mutableListOf<OmiPosition>()
        val failures = mutableListOf<Throwable>()
        val owner = coordinator.registerOwner("root-a", start, delivered::add, failures::add)
        val write = checkNotNull(coordinator.beginWrite(owner, first))

        coordinator.fail(write, IllegalStateException("disk full"))
        assertEquals(listOf(start), delivered)
        assertEquals("disk full", failures.single().message)
    }

    @Test fun newOwnerUsesFreshDiskPositionWhenNoWriteIsPending() {
        val coordinator = OmiPositionCoordinator()
        val oldOwner = coordinator.registerOwner("root-a", start, {}) {}
        val completed = checkNotNull(coordinator.beginWrite(oldOwner, first))
        coordinator.complete(completed, first)

        val freshDiskPosition = newest
        val freshDeliveries = mutableListOf<OmiPosition>()
        val newOwner = coordinator.registerOwner("root-a", freshDiskPosition, freshDeliveries::add) {}
        assertTrue("an idle process cache must not replay over the fresh disk read", freshDeliveries.isEmpty())

        val failed = checkNotNull(coordinator.beginWrite(newOwner, start))
        coordinator.fail(failed, IllegalStateException("disk full"))
        assertEquals("rollback must use the new owner's durable disk read", listOf(freshDiskPosition), freshDeliveries)
    }

    @Test fun staleSuccessfulWriteUpdatesDurableValueWithoutPublishingBeforeNewestFailure() {
        val coordinator = OmiPositionCoordinator()
        val delivered = mutableListOf<OmiPosition>()
        val owner = coordinator.registerOwner("root-a", start, delivered::add) {}
        val olderSuccess = checkNotNull(coordinator.beginWrite(owner, first))
        val newestFailure = checkNotNull(coordinator.beginWrite(owner, newest))

        coordinator.complete(olderSuccess, first)
        assertTrue("stale success must not publish a UI position", delivered.isEmpty())
        coordinator.fail(newestFailure, IllegalStateException("disk full"))

        assertEquals("rollback must reflect the last successful disk write", listOf(first), delivered)
    }

    @Test fun detachedOwnerCannotEnqueueAndNewOwnerUsesSuccessfulDiskValue() {
        val coordinator = OmiPositionCoordinator()
        val delivered = mutableListOf<OmiPosition>()
        val owner = coordinator.registerOwner("root-a", start, delivered::add) {}
        val write = checkNotNull(coordinator.beginWrite(owner, first))
        coordinator.releaseOwner(owner)

        assertNull("detached owner must not enqueue a late detach write", coordinator.beginWrite(owner, newest))
        coordinator.complete(write, first)
        assertTrue(delivered.isEmpty())

        val recreated = mutableListOf<OmiPosition>()
        coordinator.registerOwner("root-a", first, recreated::add) {}
        assertTrue("the new owner already read the successful disk position", recreated.isEmpty())
    }

    @Test fun completionsAreFencedByTheActiveConfigRoot() {
        val coordinator = OmiPositionCoordinator()
        val oldRootDelivered = mutableListOf<OmiPosition>()
        val oldOwner = coordinator.registerOwner("root-a", start, oldRootDelivered::add) {}
        val write = checkNotNull(coordinator.beginWrite(oldOwner, first))
        val otherRootDelivered = mutableListOf<OmiPosition>()
        coordinator.registerOwner("root-b", newest, otherRootDelivered::add) {}

        coordinator.complete(write, first)
        assertTrue("root-a completion must not cross into root-b", otherRootDelivered.isEmpty())
        val rootAAgain = mutableListOf<OmiPosition>()
        coordinator.registerOwner("root-a", first, rootAAgain::add) {}
        assertTrue("new root-a owner starts from its fresh disk read", rootAAgain.isEmpty())
        assertFalse(oldRootDelivered.contains(first))
    }
}
