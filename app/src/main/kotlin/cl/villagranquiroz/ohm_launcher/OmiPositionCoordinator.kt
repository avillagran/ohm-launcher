package cl.villagranquiroz.ohm_launcher

/** Omi's persisted screen-fraction position, independent of a settings snapshot. */
internal data class OmiPosition(val dx: Double, val dy: Double)

internal enum class OmiPlacementRestoreSource { SNAPSHOT, DURABLE }

internal class OmiPlacementRestoreToken internal constructor(
    val source: OmiPlacementRestoreSource,
    val generation: Long,
    val interactionRevision: Long,
    internal val durableGenerationAtIssue: Long,
    internal val issuedDuringDurableRestore: Boolean,
)

/** Arbitrates lower-priority snapshots separately from durable position recovery. */
internal class OmiPlacementRestoreFence {
    private var snapshotGeneration = 0L
    private var durableGeneration = 0L
    private var pendingDurableGeneration: Long? = null
    private var observedInteractionRevision: Long? = null

    fun issue(interactionRevision: Long): OmiPlacementRestoreToken {
        observeInteraction(interactionRevision)
        return OmiPlacementRestoreToken(
            OmiPlacementRestoreSource.SNAPSHOT,
            ++snapshotGeneration,
            interactionRevision,
            durableGeneration,
            pendingDurableGeneration != null,
        )
    }

    fun issueDurable(interactionRevision: Long): OmiPlacementRestoreToken {
        observeInteraction(interactionRevision)
        val generation = ++durableGeneration
        pendingDurableGeneration = generation
        return OmiPlacementRestoreToken(
            OmiPlacementRestoreSource.DURABLE,
            generation,
            interactionRevision,
            durableGeneration,
            issuedDuringDurableRestore = false,
        )
    }

    fun accepts(token: OmiPlacementRestoreToken, interactionRevision: Long): Boolean {
        observeInteraction(interactionRevision)
        if (token.interactionRevision != interactionRevision) return false
        return when (token.source) {
            OmiPlacementRestoreSource.SNAPSHOT ->
                token.generation == snapshotGeneration &&
                    token.durableGenerationAtIssue == durableGeneration &&
                    !token.issuedDuringDurableRestore &&
                    pendingDurableGeneration == null
            OmiPlacementRestoreSource.DURABLE ->
                token.generation == durableGeneration && pendingDurableGeneration == token.generation
        }
    }

    fun complete(token: OmiPlacementRestoreToken) {
        if (token.source == OmiPlacementRestoreSource.DURABLE &&
            pendingDurableGeneration == token.generation
        ) {
            pendingDurableGeneration = null
        }
    }

    fun reject(token: OmiPlacementRestoreToken, interactionRevision: Long) {
        observeInteraction(interactionRevision)
        if (token.source == OmiPlacementRestoreSource.DURABLE &&
            pendingDurableGeneration == token.generation
        ) {
            pendingDurableGeneration = null
        }
    }

    fun interactionChanged(interactionRevision: Long) {
        observeInteraction(interactionRevision)
    }

    fun invalidateAll() {
        snapshotGeneration++
        durableGeneration++
        pendingDurableGeneration = null
    }

    private fun observeInteraction(interactionRevision: Long) {
        val observed = observedInteractionRevision
        if (observed != null && observed != interactionRevision) pendingDurableGeneration = null
        observedInteractionRevision = interactionRevision
    }
}

/**
 * Process-lifetime Omi-only owner and write completion routing.
 * Position writes are identified by config root and sequence; they never carry
 * a full LauncherSettings snapshot across an Activity recreation.
 */
internal class OmiPositionCoordinator {
    internal class Owner internal constructor(
        internal val rootKey: String,
        internal val deliverPosition: (OmiPosition) -> Unit,
        internal val reportFailure: (Throwable) -> Unit,
    )

    internal class WriteRequest internal constructor(
        val rootKey: String,
        val generation: Long,
        val position: OmiPosition,
    )

    private data class RootState(
        var durablePosition: OmiPosition? = null,
        var latestWriteGeneration: Long = 0L,
        var pendingPosition: OmiPosition? = null,
    )

    private val roots = mutableMapOf<String, RootState>()
    private var nextWriteGeneration = 0L
    private var activeOwner: Owner? = null

    fun registerOwner(
        rootKey: String,
        initialPosition: OmiPosition,
        deliverPosition: (OmiPosition) -> Unit,
        reportFailure: (Throwable) -> Unit = {},
    ): Owner {
        require(rootKey.isNotBlank()) { "Omi config root must not be blank" }
        val owner = Owner(rootKey, deliverPosition, reportFailure)
        val replay = synchronized(this) {
            activeOwner = owner
            val state = roots.getOrPut(rootKey) { RootState() }
            if (state.pendingPosition == null) state.durablePosition = initialPosition
            state.pendingPosition?.takeIf { it != initialPosition }
        }
        replay?.let(deliverPosition)
        return owner
    }

    fun isCurrentOwner(owner: Owner): Boolean = synchronized(this) { activeOwner === owner }

    /** Returns null for a detached/replaced Activity; otherwise records latest intent. */
    fun beginWrite(owner: Owner, position: OmiPosition): WriteRequest? = synchronized(this) {
        if (activeOwner !== owner) return@synchronized null
        val state = roots.getOrPut(owner.rootKey) { RootState() }
        val generation = ++nextWriteGeneration
        state.latestWriteGeneration = generation
        state.pendingPosition = position
        WriteRequest(owner.rootKey, generation, position)
    }

    /** Called on the UI thread after the scoped disk write succeeds. */
    fun complete(request: WriteRequest, durablePosition: OmiPosition) {
        val delivery = synchronized(this) {
            val state = roots[request.rootKey] ?: return
            // A successful older write still becomes the actual durable rollback value,
            // but only the newest intent is allowed to reach the current UI owner.
            state.durablePosition = durablePosition
            if (state.latestWriteGeneration != request.generation || state.pendingPosition != request.position) {
                return@synchronized null
            }
            state.pendingPosition = null
            activeOwner?.takeIf { it.rootKey == request.rootKey }?.let { it.deliverPosition to durablePosition }
        }
        delivery?.first?.invoke(delivery.second)
    }

    /** Failed latest writes restore the last known durable value and report to the current owner. */
    fun fail(request: WriteRequest, failure: Throwable) {
        val delivery = synchronized(this) {
            val state = roots[request.rootKey] ?: return
            if (state.latestWriteGeneration != request.generation || state.pendingPosition != request.position) return
            state.pendingPosition = null
            activeOwner?.takeIf { it.rootKey == request.rootKey }?.let {
                Triple(it.deliverPosition, state.durablePosition, it.reportFailure)
            }
        }
        delivery?.first?.invoke(checkNotNull(delivery.second))
        delivery?.third?.invoke(failure)
    }

    fun releaseOwner(owner: Owner) {
        synchronized(this) {
            if (activeOwner === owner) activeOwner = null
        }
    }
}
