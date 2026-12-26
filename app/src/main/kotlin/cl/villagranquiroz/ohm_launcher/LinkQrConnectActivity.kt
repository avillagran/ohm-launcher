package cl.villagranquiroz.ohm_launcher

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Explicit, foreground-only native entry for the independent pinned Link protocol. */
open class LinkQrConnectActivity : AppCompatActivity() {
    private data class Session(val store: LinkQrPeerStore, val authority: LinkQrForegroundAuthority,
        val client: LinkQrTlsClient, val pin: String, val routes: LinkQrEndpointStore,
        val identity: LinkQrClientIdentity)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var panel: LinkQrMenuPanel
    private lateinit var frameRoot: FrameLayout
    @Volatile private var generation = 0L
    @Volatile private var foreground = false
    private var session: Session? = null
    private var lease: LinkQrForegroundLease? = null
    private var savedPeer: LinkQrPeerRecord? = null
    private var qr: LinkPairQr? = null
    private var scanAfterPermission = false
    private var busy = false
    private var hideOmiBackdrop = false
    private var nativeStatusDialog: androidx.appcompat.app.AlertDialog? = null
    private var deadline: Runnable? = null
    private var nativeOmiDialog: OmiProjectsDialog? = null
    private var nativeDetailDialog: androidx.appcompat.app.AlertDialog? = null
    private var nativeDetailAgent: LinkQrHerdrAgent? = null
    private var nativeCatalog: List<LinkQrHerdrInstance> = emptyList()
    private var nativeCatalogAt = 0L
    private var nativeReadAt = 0L
    private var nativePresentation = 0L
    @Volatile private var nativePreviewGeneration = 0L
    private val nativePreviewGuard = Any()
    private var nativePreviewCall: LinkQrForegroundCall? = null
    private var nativePreviewRefresh: Runnable? = null
    private var nativeQuakeView: QuakeHerdrSessionView? = null
    private var nativeQuakeRefresh: Runnable? = null
    private var nativeControlView: QuakeRemoteTerminalView? = null
    private var nativeControlSession: QuakeNativeControlSession? = null
    private var nativeControlRunner: QuakeNativeControlRunner? = null
    private var nativeT3Threads: Map<String, List<LinkQrT3Thread>> = emptyMap()
    private var nativeT3Failed = setOf<String>()
    private var nativeT3Unauthorized = setOf<String>()
    private val nativeT3ReadAt = mutableMapOf<String, Long>()
    private var nativeT3Detail: LinkQrT3Thread? = null
    private var nativeT3DetailEnv: LinkQrT3Environment? = null
    private var nativeT3DetailGeneration = 0L
    private var nativeT3DetailRefresh: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.link_qr_title)
        panel = LinkQrMenuPanel(this)
        frameRoot = FrameLayout(this).apply {
            addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        setContentView(frameRoot)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (nativeQuakeView != null || nativeControlView != null) backToNativeProjects()
                else if (panel.visibility == android.view.View.VISIBLE) panel.onBack()
                else finish()
            }
        })
        message(R.string.link_qr_preparing)
        applyOmiSystemBars(window)
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        android.util.Log.i("OhmLinkQr", "lifecycle=resume")
        applyOmiSystemBars(window)
        initialize()
    }

    override fun onPause() {
        foreground = false
        android.util.Log.i("OhmLinkQr", "lifecycle=pause")
        invalidate()
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    private fun invalidate() {
        generation++
        nativePresentation++
        clearNativeQuake()
        cancelNativePreview()
        cancelNativeT3Detail()
        nativeStatusDialog?.dismiss(); nativeStatusDialog = null
        val previousOmiDialog = nativeOmiDialog
        nativeOmiDialog = null
        previousOmiDialog?.dismiss()
        nativeDetailDialog?.dismiss(); nativeDetailDialog = null
        nativeDetailAgent = null
        nativeCatalog = emptyList(); nativeCatalogAt = 0L; nativeReadAt = 0L
        nativeT3Threads = emptyMap()
        nativeT3Failed = emptySet(); nativeT3Unauthorized = emptySet()
        nativeT3ReadAt.clear()
        t3SyncState = OmiT3EnvironmentsPanel.SyncState.OFFLINE
        t3Panel?.dismiss()
        deadline?.let(handler::removeCallbacks)
        deadline = null
        session?.authority?.leaveForeground()
        lease = null
        qr?.close()
        qr = null
        busy = false
    }

    private fun initialize() {
        invalidate()
        message(R.string.link_qr_preparing, back = ::finish)
        val appFiles = filesDir
        work("initialize", {
            val blob = AndroidPrivateLinkQrBlobStorage(appFiles)
            // This cache preserves an already-reviewed store, not a boolean bypassing durable fences.
            val store = sharedStore ?: LinkQrPeerStore(blob, AndroidKeyStoreLinkQrSealer()).also { sharedStore = it }
            val existing = store.inspectForReconciliation()
            val identity = AndroidKeyStoreLinkQrIdentity({ blob.read() != null },
                AndroidKeyStoreLinkQrIdentity.aliasForPeer(existing?.clientPin))
            android.util.Log.i("OhmLinkQr", "previous_identity_tls_digest=${AndroidKeyStoreLinkQrIdentity.previousIdentitySupportsTls()}")
            val pin = LinkQrTlsClient.fingerprint(identity.certificate())
            check(identity.verifyTlsSigning())
            android.util.Log.i("OhmLinkQr", "native_tls_signing_verified=true")
            val routes = LinkQrEndpointStore(AndroidPrivateLinkQrBlobStorage(appFiles, namespace = "secure-link-endpoints"))
            Session(store, LinkQrForegroundAuthority(store, pin), LinkQrTlsClient(identity), pin, routes, identity) to existing
        }) { (created, existing) ->
            session = created
            lease = created.authority.enterForeground()
            savedPeer = existing
            val scan = scanAfterPermission
            scanAfterPermission = false
            if (existing != null) restore(existing, reconcile = false)
            else if (scan) capture()
            else home()
        }
    }

    private fun home() {
        if (intent.getBooleanExtra(EXTRA_OPEN_HERDR, false)) {
            startActivity(Intent(this, LinkQrConnectActivity::class.java))
            finish()
            return
        }
        message(R.string.link_qr_disclosure, back = ::finish, dismissable = true)
        val record = savedPeer
        if (record != null) {
            peerDetails(record)
            button(NerdGlyph.SYNC, R.string.link_qr_restore) { restore(record) }
            button(NerdGlyph.TRASH, R.string.link_qr_forget) { confirmForget(record) }
        } else button(NerdGlyph.QR, R.string.link_qr_scan) { capture() }
    }

    /** Frames stay in memory; only a strict Link payload leaves the scanner. */
    private fun capture() {
        if (busy || !foreground) return
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), CAMERA_PERMISSION)
            return
        }
        message(R.string.link_qr_live_hint, back = ::home)
        val scanner = LinkQrLiveScannerView(this, onResult = ::reviewQr).apply {
            onInvalid = {
                android.widget.Toast.makeText(this@LinkQrConnectActivity, R.string.invalid_omarchy_link,
                    android.widget.Toast.LENGTH_SHORT).show()
            }
            onCameraFailed = { failed("camera") }
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        panel.embed(scanner, 340)
        scanner.start()
    }

    private fun reviewQr(text: String) {
        val parsed = runCatching { LinkPairQr.parse(text) }.getOrNull() ?: return failed()
        qr?.close()
        qr = parsed
        message(R.string.link_qr_review)
        label(getString(R.string.link_qr_endpoint, parsed.host, parsed.serverPin))
        val themes = grantCheck(R.string.link_qr_themes)
        val herdr = grantCheck(R.string.link_qr_herdr)
        val t3envs = grantCheck(R.string.link_qr_t3_envs_grant)
        button(NerdGlyph.LINK, R.string.link_qr_begin) {
            if (qr !== parsed || busy) return@button
            val grants = buildList {
                if (themes()) add("themes.read")
                if (herdr()) add("herdr.read")
                if (t3envs()) add(LinkQrT3EnvOps.GRANT)
            }
            begin(parsed, grants)
        }
    }

    private fun begin(parsed: LinkPairQr, grants: List<String>) {
        val owner = session ?: return
        val currentLease = lease ?: return
        val phoneName = Build.MODEL.take(64)
        message(R.string.link_qr_connecting)
        work("pair_begin", {
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            val begun = owner.client.beginPairing(call, parsed, phoneName, grants)
            android.util.Log.i("OhmLinkQr", "pair_begin_response_ok=${begun.response.ok}")
            check(owner.authority.recordPairBegin(currentLease, parsed, begun))
            begun.response
        }) { response ->
            val attempt = response.result["attempt"] as String
            val code = response.result["code"] as String
            val seconds = (response.result["expires_in"] as LinkQrStrictJson.NumberToken).raw.toLong()
            message(R.string.link_qr_compare)
            panel.code(code)
            val epoch = generation
            deadline = Runnable { if (foreground && generation == epoch) failed("pairing_expired") }.also {
                handler.postDelayed(it, seconds * 1000)
            }
            poll(owner, currentLease, parsed, attempt, epoch)
        }
    }

    private fun poll(owner: Session, currentLease: LinkQrForegroundLease, parsed: LinkPairQr,
        attempt: String, epoch: Long) {
        if (!foreground || generation != epoch || session !== owner || !owner.authority.isCurrent(currentLease)) return
        work("pair_status", {
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            val response = owner.client.pairStatus(call, parsed.host, parsed.bootstrapPort, parsed.serverPin, attempt)
            check(response.ok)
            if (response.result["state"] == "pending") null else {
                val approval = owner.authority.acceptPairStatus(currentLease, response) ?: error("not approved")
                val candidate = LinkQrPeerRecord(parsed.host, parsed.port, parsed.bootstrapPort, parsed.serverPin,
                    owner.pin, approval.desktopId, approval.desktopName, approval.grants)
                val status = LinkQrAuthenticatedStatus.fromLinkStatus(owner.client.linkStatus(call, candidate))
                check(owner.authority.persistVerified(currentLease, parsed, approval, status) == LinkQrPersistResult.PERSISTED)
                candidate
            }
        }) { peer ->
            if (peer == null) handler.postDelayed({ poll(owner, currentLease, parsed, attempt, epoch) }, 2000)
            else {
                deadline?.let(handler::removeCallbacks); deadline = null
                qr?.close(); qr = null
                savedPeer = peer
                connected(peer)
            }
        }
    }

    private fun restore(record: LinkQrPeerRecord, reconcile: Boolean = true) {
        val owner = session ?: return
        val currentLease = lease ?: return
        message(R.string.link_qr_connecting, back = ::finish, dismissable = true)
        work("restore", {
            if (reconcile) check(owner.authority.reconcileStoredPeer(currentLease, record))
            else if (!owner.authority.resumeStoredPeer(currentLease, record)) return@work null
            check(owner.store.load() == record)
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            val status = LinkQrAuthenticatedStatus.fromLinkStatus(owner.client.readPeer(record, "link.status", emptyMap(),
                call, owner.routes.addressesFor(record)))
            check(status.desktopId == record.desktopId && status.desktopName == record.desktopName &&
                status.clientPin == record.clientPin && status.grants == record.grants)
            owner.client.refreshEndpointRoutes(call, record, owner.routes, { owner.store.load() })
            record
        }) { verified ->
            if (verified == null) home() else connected(verified)
        }
    }

    private fun connected(record: LinkQrPeerRecord) {
        message(R.string.link_qr_connected, back = ::finish, dismissable = true)
        peerDetails(record)
        if ("themes.read" in record.grants) {
            button(NerdGlyph.THEME, R.string.menu_sync_style) {
                startActivity(Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_SYNC_SECURE_LINK_STYLE, true))
                finish()
            }
        }
        button(NerdGlyph.SYNC, R.string.link_qr_refresh) { restore(record) }
        button(NerdGlyph.TRASH, R.string.link_qr_forget) { confirmForget(record) }
        if (intent.getBooleanExtra(EXTRA_OPEN_HERDR, false)) {
            if ("herdr.read" in record.grants) openNativeHerdr(record)
            else label(getString(R.string.link_qr_herdr_not_allowed))
        }
    }

    private fun openNativeHerdr(record: LinkQrPeerRecord) {
        val owner = session ?: return
        val currentLease = lease ?: return
        if (busy || "herdr.read" !in record.grants || !owner.authority.isCurrent(currentLease)) return
        nativePresentation++
        val presentation = nativePresentation
        nativeReadAt = 0L
        requestNativeHerdr(owner, currentLease, record, presentation)
    }

    private fun requestNativeHerdr(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, presentation: Long) {
        if (busy || presentation != nativePresentation || !foreground || session !== owner ||
            !owner.authority.isCurrent(currentLease)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (nativeReadAt != 0L && now - nativeReadAt < 5_000L) return
        nativeReadAt = now
        work("herdr_catalog", {
            check(owner.store.load() == record)
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            val routes = owner.routes.addressesFor(record)
            val status = LinkQrAuthenticatedStatus.fromLinkStatus(owner.client.readPeer(record, "link.status", emptyMap(), call, routes))
            check(status.clientPin == record.clientPin && status.desktopId == record.desktopId &&
                status.desktopName == record.desktopName && status.grants == record.grants && "herdr.read" in status.grants)
            LinkQrHerdrCatalog.parse(owner.client.readPeer(record, "herdr.catalog", emptyMap(), call, routes))
        }) { catalog ->
            if (presentation != nativePresentation || !owner.authority.isCurrent(currentLease)) return@work
            nativeDetailAgent?.let { shown ->
                val current = LinkQrOmiReadGuards.currentAgent(catalog, shown)
                if (current == null) {
                    cancelNativePreview()
                    nativeDetailAgent = null
                    showNativeSessionUnavailable(record, shown)
                } else nativeDetailAgent = current
            }
            nativeCatalog = catalog
            stampHerdrLastSeen(catalog)
            nativeCatalogAt = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i("OhmLinkQr", "herdr_instances=${catalog.size} herdr_agents=${catalog.sumOf { it.agents.size }}")
            if (nativeOmiDialog == null) {
                lateinit var dialog: OmiProjectsDialog
                dialog = OmiProjectsDialog(this, { intent.getDoubleExtra("panel_opacity", 0.96).coerceIn(0.35, 1.0) },
                    refreshHosts = {
                        requestNativeHerdr(owner, currentLease, record, presentation)
                        requestNativeT3Threads(owner, currentLease, record, presentation)
                        nativeHerdrRows(owner, currentLease, record)
                    },
                    onWindowReady = ::applyOmiSystemBars,
                    dismissOnSelection = false,
                    onConfigureHerdr = {
                        startActivity(Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra(MainActivity.EXTRA_OPEN_HERDR_MANAGEMENT, true))
                    },
                    onDismiss = {
                        if (nativeOmiDialog === dialog) {
                            nativeOmiDialog = null
                            nativePresentation++
                            clearNativeQuake()
                            cancelNativePreview()
                            cancelNativeT3Detail()
                            nativeDetailAgent = null
                            nativeDetailDialog?.dismiss(); nativeDetailDialog = null
                            if (foreground && intent.getBooleanExtra(EXTRA_OPEN_HERDR, false)) finish()
                        }
                    }).apply {
                        setFlatMode(flatListEnabled())
                        flatRows = { nativeFlatRows(owner, currentLease, record) }
                        onViewModeChanged = { enabled ->
                            setFlatListEnabled(enabled)
                            refresh()
                        }
                    }
                nativeOmiDialog = dialog
                dialog.show()
                if (intent.getBooleanExtra(EXTRA_OPEN_HERDR, false)) panel.clear()
            } else nativeOmiDialog?.refresh()
            nativeDetailAgent?.let { selected ->
                scheduleNativeSession(owner, currentLease, record, selected, nativePreviewGeneration, 0)
            }
            requestNativeT3Threads(owner, currentLease, record, presentation)
            if (intent.getBooleanExtra(EXTRA_OPEN_QUAKE, false)) {
                intent.removeExtra(EXTRA_OPEN_QUAKE)
                OmiQuakeSelection(this).resolve(record, nativeCatalog)?.let { selected ->
                    selectNativeSession(owner, currentLease, record, selected)
                    openNativeQuake(owner, currentLease, record, selected, nativePreviewGeneration)
                }
            }
        }
    }

    private fun selectNativeSession(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, agent: LinkQrHerdrAgent) {
        if (!OmiQuakeSelection(this).remember(record, agent)) {
            android.widget.Toast.makeText(this, R.string.quake_terminal_failed, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        cancelNativePreview()
        val selection = nativePreviewGeneration
        nativeDetailAgent = agent
        nativeOmiDialog?.showReadOnlySession(agent.title, getString(R.string.link_qr_session_loading), ::backToNativeProjects,
            { openNativeQuake(owner, currentLease, record, agent, selection) })
        requestNativeSession(owner, currentLease, record, agent, selection)
    }

    private fun backToNativeProjects() {
        val wasQuake = nativeQuakeView != null
        clearNativeQuake()
        cancelNativePreview()
        cancelNativeT3Detail()
        nativeDetailAgent = null
        if (wasQuake) nativeOmiDialog?.restoreAfterQuake() else nativeOmiDialog?.showProjects()
    }

    private fun cancelNativePreview() {
        val previous = synchronized(nativePreviewGuard) {
            nativePreviewGeneration++
            nativePreviewCall.also { nativePreviewCall = null }
        }
        previous?.cancel()
        nativePreviewRefresh?.let(handler::removeCallbacks); nativePreviewRefresh = null
    }

    private fun clearNativeQuake() {
        nativeQuakeRefresh?.let(handler::removeCallbacks); nativeQuakeRefresh = null
        nativeControlRunner?.close()
        nativeControlRunner = null
        nativeControlSession = null
        nativeControlView?.let(frameRoot::removeView)
        nativeControlView = null
        nativeQuakeView?.let { pane ->
            pane.onClose = null
            pane.clearSession()
            frameRoot.removeView(pane)
        }
        nativeQuakeView = null
    }

    private fun openNativeQuake(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, agent: LinkQrHerdrAgent, selection: Long) {
        if (nativeQuakeView != null || nativeOmiDialog == null || selection != nativePreviewGeneration ||
            session !== owner || savedPeer != record || !nativeHerdrFresh(owner, currentLease) ||
            !sameNativeTarget(nativeDetailAgent, agent) || "herdr.read" !in record.grants) return
        cancelNativePreview()
        val policy = DistributionPolicy(BuildConfig.PLAY_STORE_DISTRIBUTION)
        if (policy.allowSecureLink && policy.allowHerdr && !busy) {
            openInteractiveQuake(owner, currentLease, record, agent, selection)
            return
        }
        openNativeQuakePreview(owner, currentLease, record, agent, selection)
    }

    /** Attempts the interactive native control stream; every refusal falls back to the
     * honest read-only preview. No local shell, fake input or silent retry is used. */
    private fun openInteractiveQuake(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, agent: LinkQrHerdrAgent, selection: Long) {
        work("herdr_control", {
            check(owner.store.load() == record)
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            check(selection == nativePreviewGeneration && foreground && session === owner) { "stale" }
            try {
                QuakeNativeControlClient.open(owner.identity, owner.routes.addressesFor(record), record.apiPort,
                    record.serverPin, call, 12_000, agent, 80, 24)
            } finally { call.cancel() }
        }, onError = { error ->
            android.util.Log.i("OhmLinkQr", "quake_control_open=false reason=${error.javaClass.simpleName.take(64)}")
            if (selection == nativePreviewGeneration && sameNativeTarget(nativeDetailAgent, agent) && foreground &&
                session === owner && owner.authority.isCurrent(currentLease)) {
                openNativeQuakePreview(owner, currentLease, record, agent, selection)
            }
        }) { (client, first) ->
            attachInteractiveQuake(owner, currentLease, record, agent, selection, client, first)
        }
    }

    private fun attachInteractiveQuake(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, agent: LinkQrHerdrAgent, selection: Long,
        client: QuakeNativeControlClient, first: QuakeNativeTerminalRecord.Frame) {
        if (selection != nativePreviewGeneration || nativeQuakeView != null || nativeControlView != null ||
            nativeOmiDialog == null || session !== owner || savedPeer != record || !foreground ||
            !owner.authority.isCurrent(currentLease) || !sameNativeTarget(nativeDetailAgent, agent)) {
            client.close(); return
        }
        cancelNativePreview()
        val poster: (Runnable) -> Unit = { runnable ->
            if (Looper.myLooper() == Looper.getMainLooper()) runnable.run() else handler.post(runnable)
        }
        val pane = QuakeRemoteTerminalView(this)
        val adapter = QuakeNativeControlSession(client, pane, poster) { reason ->
            handler.post { onInteractiveQuakeEnded(pane, record, agent, reason) }
        }
        if (!adapter.begin(first)) return
        nativeControlView = pane
        nativeControlSession = adapter
        frameRoot.addView(pane, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            QuakePanelGeometry.height(resources.displayMetrics.heightPixels, 0, 0), Gravity.TOP))
        ViewCompat.setOnApplyWindowInsetsListener(pane) { view, insets ->
            val statusBar = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            view.setPadding(0, statusBar, 0, 0)
            val height = QuakePanelGeometry.height(resources.displayMetrics.heightPixels, statusBar, 0)
            if (view.layoutParams.height != height) view.layoutParams = view.layoutParams.apply { this.height = height }
            insets
        }
        nativeOmiDialog?.hideForQuake()
        pane.requestFocus()
        pane.bringToFront()
        ViewCompat.requestApplyInsets(pane)
        WindowInsetsControllerCompat(window, pane).show(WindowInsetsCompat.Type.ime())
        nativeControlRunner = QuakeNativeControlRunner(adapter)
        android.util.Log.i("OhmLinkQr", "quake_control_open=true read_only=false")
    }

    private fun onInteractiveQuakeEnded(pane: QuakeRemoteTerminalView, record: LinkQrPeerRecord,
        agent: LinkQrHerdrAgent, reason: QuakeNativeControlSession.EndReason) {
        if (nativeControlView !== pane) return
        clearNativeQuake()
        if (reason == QuakeNativeControlSession.EndReason.RELEASED) backToNativeProjects()
        else {
            android.util.Log.i("OhmLinkQr", "quake_control_end=$reason")
            showNativeSessionUnavailable(record, agent)
        }
    }

    private fun openNativeQuakePreview(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, agent: LinkQrHerdrAgent, selection: Long) {
        val pane = QuakeHerdrSessionView(this).apply {
            onClose = ::backToNativeProjects
            showLoading(record.desktopName, agent.title)
            isFocusableInTouchMode = true
        }
        nativeQuakeView = pane
        frameRoot.addView(pane, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            QuakePanelGeometry.height(resources.displayMetrics.heightPixels, 0, 0), Gravity.TOP))
        ViewCompat.setOnApplyWindowInsetsListener(pane) { view, insets ->
            val statusBar = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            view.setPadding(0, statusBar, 0, 0)
            val height = QuakePanelGeometry.height(resources.displayMetrics.heightPixels, statusBar, 0)
            if (view.layoutParams.height != height) view.layoutParams = view.layoutParams.apply { this.height = height }
            insets
        }
        nativeOmiDialog?.hideForQuake()
        WindowInsetsControllerCompat(window, frameRoot).hide(WindowInsetsCompat.Type.ime())
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(window.decorView.windowToken, 0)
        pane.requestFocus()
        pane.bringToFront()
        ViewCompat.requestApplyInsets(pane)
        val presentation = nativePresentation
        nativeQuakeRefresh = object : Runnable {
            override fun run() {
                if (!foreground || nativeQuakeView !== pane || session !== owner || !owner.authority.isCurrent(currentLease)) return
                requestNativeHerdr(owner, currentLease, record, presentation)
                handler.postDelayed(this, 5000)
            }
        }.also { handler.postDelayed(it, 5000) }
        android.util.Log.i("OhmLinkQr", "quake_remote_open=true read_only=true")
        requestNativeSession(owner, currentLease, record, agent, nativePreviewGeneration)
    }

    private fun showNativeSessionUnavailable(record: LinkQrPeerRecord, agent: LinkQrHerdrAgent) {
        val pane = nativeQuakeView
        if (pane != null) pane.showUnavailable(record.desktopName, agent.title)
        else nativeOmiDialog?.showReadOnlySession(agent.title, getString(R.string.link_qr_session_unavailable), ::backToNativeProjects)
    }

    private fun sameNativeTarget(first: LinkQrHerdrAgent?, second: LinkQrHerdrAgent): Boolean =
        LinkQrOmiReadGuards.sameTarget(first, second)

    private fun scheduleNativeSession(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, agent: LinkQrHerdrAgent, selection: Long, delay: Long) {
        nativePreviewRefresh?.let(handler::removeCallbacks)
        nativePreviewRefresh = Runnable { requestNativeSession(owner, currentLease, record, agent, selection) }.also {
            handler.postDelayed(it, delay)
        }
    }

    private fun requestNativeSession(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, agent: LinkQrHerdrAgent, selection: Long) {
        if (selection != nativePreviewGeneration || !sameNativeTarget(nativeDetailAgent, agent) ||
            nativeOmiDialog == null || !foreground || session !== owner || !owner.authority.isCurrent(currentLease)) return
        if (!nativeHerdrFresh(owner, currentLease)) {
            showNativeSessionUnavailable(record, agent)
            return
        }
        if (busy) {
            scheduleNativeSession(owner, currentLease, record, agent, selection, 350)
            return
        }
        work("herdr_preview", {
            check(owner.store.load() == record && "herdr.read" in record.grants)
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            synchronized(nativePreviewGuard) {
                check(selection == nativePreviewGeneration && foreground && session === owner) { "stale" }
                nativePreviewCall = call
            }
            try {
                val response = owner.client.readPeer(record, "herdr.preview",
                    mapOf("instance" to agent.instance, "session" to agent.session, "agent" to agent.key), call,
                    owner.routes.addressesFor(record))
                LinkQrHerdrPreview.parse(response, agent.instance, agent.session, agent.key)
            } finally {
                synchronized(nativePreviewGuard) { if (nativePreviewCall === call) nativePreviewCall = null }
                call.cancel()
            }
        }, onError = { error ->
            if (selection == nativePreviewGeneration && sameNativeTarget(nativeDetailAgent, agent)) {
                if (LinkQrOmiReadGuards.isTransientReadFailure(error)) {
                    showNativeSessionUnavailable(record, agent)
                    scheduleNativeSession(owner, currentLease, record, agent, selection, 3000)
                } else failed("herdr_preview:${error.javaClass.simpleName.take(64)}")
            }
        }) { preview ->
            if (selection != nativePreviewGeneration || !sameNativeTarget(nativeDetailAgent, agent) ||
                !nativeHerdrFresh(owner, currentLease)) return@work
            val pane = nativeQuakeView
            if (pane != null) pane.submitPreview(record.desktopName, preview)
            else {
                val text = preview.text.ifEmpty { getString(R.string.link_qr_session_empty) }
                nativeOmiDialog?.showReadOnlySession(preview.title,
                    if (preview.truncated) text + "\n\n" + getString(R.string.link_qr_session_truncated) else text,
                    ::backToNativeProjects, { openNativeQuake(owner, currentLease, record, agent, selection) })
            }
            android.util.Log.i("OhmLinkQr", "herdr_preview_ready=true")
            scheduleNativeSession(owner, currentLease, record, agent, selection, 2500)
        }
    }

    private fun nativeHerdrFresh(owner: Session, currentLease: LinkQrForegroundLease): Boolean =
        LinkQrOmiReadGuards.catalogFresh(foreground, session === owner,
            owner.authority.isCurrent(currentLease), nativeCatalogAt, android.os.SystemClock.elapsedRealtime())

    /**
     * t3 runs DIRECTLY against each configured environment's t3-code server;
     * Omarchy Link never mediates those messages. The environment list itself
     * syncs with Omarchy Link (t3.envs grant on the existing LinkQr mTLS
     * channel): the PC is the store, the phone is an editable mirror that
     * keeps a private offline copy. Tokens are never logged.
     */
    private val t3EnvStore by lazy { LinkQrT3EnvStore(this) }
    private val t3Client by lazy { LinkQrT3DirectClient() }
    private var t3SyncState = OmiT3EnvironmentsPanel.SyncState.OFFLINE
    private var t3Panel: OmiT3EnvironmentsPanel? = null

    /**
     * t3 reads are plain direct HTTP to the environment's t3-code server: they
     * run on their own serialized lane so the 5s Herdr catalog refresh (which
     * owns the shared `work()`/`busy` pipeline) can never swallow a user tap.
     */
    private val t3Executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4),
        { task -> Thread(task, "ohm-native-t3-io").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())

    private fun <T> t3Work(stage: String, block: () -> T, onError: (Throwable) -> Unit, done: (T) -> Unit) {
        if (!foreground) return
        val epoch = generation
        android.util.Log.i("OhmLinkQr", "stage=$stage queued")
        try {
            t3Executor.execute {
                if (!foreground || generation != epoch) return@execute
                val result = runCatching(block)
                handler.post {
                    if (!foreground || isDestroyed || generation != epoch) return@post
                    result.fold(done, onError)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            onError(IllegalStateException("t3 operation capacity exhausted"))
        }
    }

    private fun resetNativeT3() {
        nativeT3Threads = emptyMap()
        nativeT3Failed = emptySet(); nativeT3Unauthorized = emptySet()
        nativeT3ReadAt.clear()
        cancelNativeT3Detail()
        nativeOmiDialog?.refresh()
    }

    /** t3 is all-in-one: every environment's threads load flat, without a selection step. */
    private fun requestNativeT3Threads(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, presentation: Long) {
        if (presentation != nativePresentation || !foreground || session !== owner ||
            !owner.authority.isCurrent(currentLease)) return
        val now = android.os.SystemClock.elapsedRealtime()
        t3EnvStore.list().forEach { environment ->
            val last = nativeT3ReadAt[environment.id] ?: 0L
            if (last != 0L && now - last < 5_000L) return@forEach
            nativeT3ReadAt[environment.id] = now
            android.util.Log.i("OhmLinkQr", "stage=t3_threads env=${environment.id}")
            t3Work("t3_threads", {
                t3Client.shell(environment.base, environment.token)
            }, onError = { error ->
                if (presentation == nativePresentation && owner.authority.isCurrent(currentLease)) {
                    nativeT3Threads = nativeT3Threads - environment.id
                    if (error is LinkQrT3Exception.Unauthorized) {
                        nativeT3Unauthorized = nativeT3Unauthorized + environment.id
                        nativeT3Failed = nativeT3Failed - environment.id
                    } else {
                        nativeT3Failed = nativeT3Failed + environment.id
                        nativeT3Unauthorized = nativeT3Unauthorized - environment.id
                    }
                    // Never log the token or the URL beyond the host class of error.
                    android.util.Log.i("OhmLinkQr",
                        "t3_error env=${environment.id} ${error.javaClass.simpleName.take(64)}")
                    nativeOmiDialog?.refresh()
                }
            }) { (_, threads) ->
                if (presentation != nativePresentation || !owner.authority.isCurrent(currentLease)) return@t3Work
                nativeT3Threads = nativeT3Threads + (environment.id to threads)
                nativeT3Failed = nativeT3Failed - environment.id
                nativeT3Unauthorized = nativeT3Unauthorized - environment.id
                android.util.Log.i("OhmLinkQr", "t3_threads env=${environment.id} count=${threads.size}")
                nativeOmiDialog?.refresh()
            }
        }
    }

    private fun t3AgentStatus(status: String): String = when (status.lowercase()) {
        "running", "working", "in_progress" -> "working"
        "done", "completed", "finished" -> "done"
        "blocked", "error", "failed" -> "blocked"
        else -> "idle"
    }

    // ---- Flat activity list -------------------------------------------------

    private val omiViewPrefs by lazy { getSharedPreferences("ohm_omi_view", MODE_PRIVATE) }
    // Herdr's catalog has no wall time (only a monotonic seq): this stamps the
    // local time of the last snapshot fetch per agent. "Last seen", honestly,
    // not "last changed".
    private val herdrLastSeen = mutableMapOf<String, Long>()

    private fun flatListEnabled() = omiViewPrefs.getBoolean("flat_list", false)

    private fun setFlatListEnabled(value: Boolean) {
        omiViewPrefs.edit().putBoolean("flat_list", value).commit()
    }

    private fun stampHerdrLastSeen(catalog: List<LinkQrHerdrInstance>) {
        val now = System.currentTimeMillis()
        catalog.forEach { instance ->
            instance.agents.forEach { agent ->
                val key = instance.id + ":" + agent.key
                herdrLastSeen[key] = maxOf(herdrLastSeen[key] ?: 0L, now)
            }
        }
    }

    private fun relativeTime(millis: Long): String {
        if (millis <= 0L) return "—"
        val delta = (System.currentTimeMillis() - millis).coerceAtLeast(0L)
        if (delta < 45_000L) return getString(R.string.link_qr_flat_now)
        val minutes = delta / 60_000L
        if (minutes < 60L) return getString(R.string.link_qr_flat_minutes, minutes)
        val hours = minutes / 60L
        if (hours < 24L) return getString(R.string.link_qr_flat_hours, hours)
        return getString(R.string.link_qr_flat_days, hours / 24L)
    }

    /** Flat list content: bare rows (no host/instance wrappers), shell pinned last. */
    private fun nativeFlatRows(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord): List<OmiAgentDialogRow> {
        val herdrItems = mutableListOf<Pair<OmiAgentDialogRow, Long>>()
        if (nativeHerdrFresh(owner, currentLease)) {
            nativeCatalog.forEach { instance ->
                instance.agents.forEach { agent ->
                    val seen = herdrLastSeen[instance.id + ":" + agent.key] ?: 0L
                    herdrItems += OmiAgentDialogRow(
                        "flat-h-" + instance.id + "-" + agent.key,
                        agent.title, agent.status, agent.attention,
                        detail = instance.name + " · " + agent.status + " · " + relativeTime(seen),
                        leadingIcon = NerdGlyph.DESKTOP,
                        onSelect = {
                            val current = nativeCatalog.firstOrNull { it.id == instance.id }
                            if (nativeHerdrFresh(owner, currentLease) && current?.online == true &&
                                !current.dirty && !current.gap && current.agents.any { it == agent }) {
                                selectNativeSession(owner, currentLease, record, agent)
                                true
                            } else false
                        }) to seen
                }
            }
        }
        val t3Items = mutableListOf<Pair<OmiAgentDialogRow, Long>>()
        val environments = t3EnvStore.list()
        LinkQrT3BandPlan.plan(environments, nativeT3Threads, nativeT3Failed, nativeT3Unauthorized)
            .forEach { section ->
                val environment = section.environment ?: environments.singleOrNull() ?: return@forEach
                val stateLabel = when (section.state) {
                    LinkQrT3BandState.LOADING -> getString(R.string.link_qr_t3_loading)
                    LinkQrT3BandState.UNAVAILABLE -> getString(R.string.link_qr_t3_unavailable)
                    LinkQrT3BandState.UNAUTHORIZED -> getString(R.string.link_qr_t3_unauthorized)
                    LinkQrT3BandState.READY -> ""
                }
                if (section.state != LinkQrT3BandState.READY) {
                    t3Items += OmiAgentDialogRow("flat-t3s-" + environment.id, environment.name,
                        "idle", false, detail = stateLabel,
                        leadingIcon = NerdGlyph.SYNC, leadingColor = 0xFF9D7CD8.toInt()) to 0L
                } else section.threads.forEach { thread ->
                    val at = OmiFlatList.normalizeEpoch(thread.updatedAt)
                    t3Items += OmiAgentDialogRow("flat-t-" + environment.id + "-" + thread.id,
                        thread.title, t3AgentStatus(thread.status), false,
                        detail = thread.project + " · " + thread.status + " · " + relativeTime(at),
                        leadingIcon = NerdGlyph.SYNC, leadingColor = 0xFF9D7CD8.toInt(),
                        onSelect = {
                            if (owner.authority.isCurrent(currentLease) && foreground) {
                                selectNativeT3Thread(owner, currentLease, record, environment, thread)
                                true
                            } else false
                        }) to at
                }
            }
        val rows = OmiFlatList.mergeByActivity(herdrItems, t3Items).map { it.first }.toMutableList()
        if (rows.isEmpty()) rows += OmiAgentDialogRow("flat-empty",
            getString(R.string.link_qr_flat_empty), "idle", false)
        rows += OmiAgentDialogRow("t3-manage", getString(R.string.link_qr_t3_manage),
            "idle", false, actionIcon = NerdGlyph.SETTINGS,
            onAction = { openNativeT3Environments() })
        // Phone shell stays pinned at the end; it does not join activity ordering.
        rows += OmiAgentDialogRow("phone-shell", getString(R.string.quake_phone_shell),
            "", false, leadingIcon = NerdGlyph.HOME,
            onSelect = {
                if (foreground && !isDestroyed && OmiQuakeSelection(this).rememberPhone()) {
                    startActivity(Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(MainActivity.EXTRA_OPEN_PHONE_QUAKE, true))
                    true
                } else false
            })
        return rows.toList()
    }

    private fun openUrl(url: String): Boolean = runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    }.isSuccess

    /** Opens the thread in the phone browser: {base}/#{environmentId}/{threadId}. */
    private fun openT3ThreadInBrowser(environment: LinkQrT3Environment, thread: LinkQrT3Thread) {
        t3Work("t3_env_id", {
            t3Client.environmentId(environment.base, environment.token)
        }, onError = {
            android.util.Log.i("OhmLinkQr", "t3_env_id_error=${it.javaClass.simpleName.take(64)}")
            openT3BaseInBrowser(environment, warn = true)
        }) { id ->
            val url = environment.base.base + "/#" + id + "/" + thread.id
            if (!openUrl(url)) openT3BaseInBrowser(environment, warn = true)
        }
    }

    private fun openT3BaseInBrowser(environment: LinkQrT3Environment, warn: Boolean) {
        if (warn) android.widget.Toast.makeText(this, R.string.link_qr_t3_open_fallback,
            android.widget.Toast.LENGTH_LONG).show()
        if (!openUrl(environment.base.base)) android.widget.Toast.makeText(this,
            R.string.link_qr_t3_open_failed_browser, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun nativeT3HostRow(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord): OmiHostDialogRow {
        val environments = t3EnvStore.list()
        val agents = mutableListOf<OmiAgentDialogRow>()
        if (environments.isEmpty()) {
            // Requirement: nothing but the text and a settings icon on the right.
            agents += OmiAgentDialogRow("t3-empty", getString(R.string.link_qr_t3_band_empty),
                "idle", false, actionIcon = NerdGlyph.SETTINGS,
                onAction = { openNativeT3Environments() })
        } else {
            LinkQrT3BandPlan.plan(environments, nativeT3Threads, nativeT3Failed, nativeT3Unauthorized)
                .forEach { section ->
                    val environment = section.environment
                    if (environment != null) {
                        agents += OmiAgentDialogRow("t3-envhdr-" + environment.id, environment.name,
                            "idle", false)
                    }
                    val keyPrefix = "t3-" + (environment?.id ?: "single")
                    when (section.state) {
                        LinkQrT3BandState.LOADING ->
                            agents += OmiAgentDialogRow(keyPrefix + "-loading",
                                getString(R.string.link_qr_t3_loading), "idle", false)
                        LinkQrT3BandState.UNAVAILABLE ->
                            agents += OmiAgentDialogRow(keyPrefix + "-unavailable",
                                getString(R.string.link_qr_t3_unavailable), "idle", false)
                        LinkQrT3BandState.UNAUTHORIZED ->
                            agents += OmiAgentDialogRow(keyPrefix + "-unauthorized",
                                getString(R.string.link_qr_t3_unauthorized), "idle", false)
                        LinkQrT3BandState.READY -> {
                            if (section.threads.isEmpty()) agents += OmiAgentDialogRow(
                                keyPrefix + "-empty", getString(R.string.link_qr_t3_no_threads), "idle", false)
                            section.threads.forEach { thread ->
                                agents += OmiAgentDialogRow(keyPrefix + "-thread-" + thread.id, thread.title,
                                    t3AgentStatus(thread.status), false,
                                    detail = getString(R.string.link_qr_t3_thread_line, thread.project, thread.status),
                                    onSelect = {
                                        val host = section.environment ?: environments.single()
                                        if (owner.authority.isCurrent(currentLease) && foreground) {
                                            selectNativeT3Thread(owner, currentLease, record, host, thread)
                                            true
                                        } else false
                                    })
                            }
                        }
                    }
                }
            agents += OmiAgentDialogRow("t3-manage", getString(R.string.link_qr_t3_manage),
                "idle", false, actionIcon = NerdGlyph.SETTINGS,
                onAction = { openNativeT3Environments() })
        }
        val available = environments.isNotEmpty()
        val availability = if (available) OmiProjectAvailability.CURRENT else OmiProjectAvailability.OFFLINE
        val project = OmiProjectDialogRow("t3", getString(R.string.link_qr_t3_title), "#9D7CD8", availability, agents)
        return OmiHostDialogRow("t3:" + record.desktopId, getString(R.string.link_qr_t3_title),
            available, listOf(project), emptyList())
    }

    private fun openNativeT3Environments() {
        if (!foreground || isDestroyed || t3Panel?.isShowing() == true) return
        val panel = OmiT3EnvironmentsPanel(this, { intent.getDoubleExtra("panel_opacity", 0.96) },
            object : OmiT3EnvironmentsPanel.T3EnvSync {
                override fun environments() = t3EnvStore.list()
                override fun syncState() = t3SyncState
                override fun onSyncNow() = syncT3Environments()
                override fun onSave(id: String, name: String, baseUrl: String, token: String) =
                    saveT3Environment(id, name, baseUrl, token)
                override fun onDelete(id: String) = deleteT3Environment(id)
                override fun onScanned(payload: String) = scanT3Environment(payload)
                override fun onOpenThreads(environment: LinkQrT3Environment) {
                    t3Panel?.dismiss()
                }
            })
        panel.onDismissed = { if (t3Panel === panel) t3Panel = null }
        t3Panel = panel
        panel.show()
        syncT3Environments()
    }

    private fun syncT3Environments() {
        val owner = session; val currentLease = lease; val record = savedPeer
        if (owner == null || currentLease == null || record == null ||
            LinkQrT3EnvOps.GRANT !in record.grants) {
            t3SyncState = OmiT3EnvironmentsPanel.SyncState.OFFLINE
            t3Panel?.refresh()
            return
        }
        if (busy) return
        t3SyncState = OmiT3EnvironmentsPanel.SyncState.SYNCING
        t3Panel?.refresh()
        work("t3_envs_list", {
            check(owner.store.load() == record)
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            val response = owner.client.readPeer(record, LinkQrT3EnvOps.OP_LIST,
                LinkQrT3EnvOps.listParams(), call, owner.routes.addressesFor(record))
            check(response.ok) { "denied" }
            LinkQrT3EnvJson.parseListResult(response.result)
        }, onError = {
            t3SyncState = OmiT3EnvironmentsPanel.SyncState.OFFLINE
            t3Panel?.refresh()
        }) { environments ->
            t3EnvStore.replaceAll(environments)
            t3SyncState = OmiT3EnvironmentsPanel.SyncState.SYNCED
            nativeT3ReadAt.clear()
            nativeOmiDialog?.refresh()
            t3Panel?.refresh()
        }
    }

    private fun saveT3Environment(id: String, name: String, baseUrl: String, token: String) {
        val current = t3EnvStore.list().firstOrNull { it.id == id }
        val base = LinkQrT3Endpoint.parse(baseUrl)
        val resolvedToken = token.ifEmpty { current?.token.orEmpty() }
        val parsed = if (base == null) null else runCatching {
            LinkQrT3Environment(id, name, base, resolvedToken)
        }.getOrNull()
        if (parsed == null || !LinkQrT3ConfigStore.validToken(resolvedToken)) {
            android.widget.Toast.makeText(this, R.string.link_qr_t3_env_invalid,
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (!t3EnvStore.upsert(parsed)) {
            android.widget.Toast.makeText(this, R.string.link_qr_t3_env_save_failed,
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        nativeT3ReadAt.remove(id)
        t3WriteRemote(LinkQrT3EnvOps.OP_UPSERT, LinkQrT3EnvOps.upsertParams(parsed))
        t3Panel?.refresh()
        nativeOmiDialog?.refresh()
    }

    private fun deleteT3Environment(id: String) {
        if (!t3EnvStore.delete(id)) {
            android.widget.Toast.makeText(this, R.string.link_qr_t3_env_save_failed,
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        nativeT3Threads = nativeT3Threads - id
        nativeT3Failed = nativeT3Failed - id
        nativeT3Unauthorized = nativeT3Unauthorized - id
        nativeT3ReadAt.remove(id)
        if (nativeT3DetailEnv?.id == id) cancelNativeT3Detail()
        t3WriteRemote(LinkQrT3EnvOps.OP_DELETE, LinkQrT3EnvOps.deleteParams(id))
        t3Panel?.refresh()
        nativeOmiDialog?.refresh()
    }

    private fun scanT3Environment(payload: String) {
        val environment = runCatching { LinkQrT3EnvQr.parse(payload) }.getOrNull()
        if (environment == null) {
            android.widget.Toast.makeText(this, R.string.link_qr_t3_env_invalid,
                android.widget.Toast.LENGTH_LONG).show()
            t3Panel?.refresh()
            return
        }
        if (!t3EnvStore.upsert(environment)) {
            android.widget.Toast.makeText(this, R.string.link_qr_t3_env_save_failed,
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        t3WriteRemote(LinkQrT3EnvOps.OP_UPSERT, LinkQrT3EnvOps.upsertParams(environment))
        t3Panel?.refresh()
        nativeOmiDialog?.refresh()
    }

    /** Best-effort mirror write; the local copy already changed. A later list sync reconciles. */
    private fun t3WriteRemote(operation: String, params: Map<String, Any?>) {
        val owner = session; val currentLease = lease; val record = savedPeer
        if (owner == null || currentLease == null || record == null ||
            LinkQrT3EnvOps.GRANT !in record.grants) return
        if (busy) {
            android.util.Log.i("OhmLinkQr", "t3_envs_write_skipped=busy")
            return
        }
        work("t3_envs_write", {
            check(owner.store.load() == record)
            val call = owner.authority.foregroundCall(currentLease) ?: error("stale")
            owner.client.exchange(record.host, record.apiPort, record.serverPin, operation, params, call).ok
        }, onError = {
            android.util.Log.i("OhmLinkQr", "t3_envs_write_error=${it.javaClass.simpleName.take(64)}")
        }) { acknowledged ->
            if (!acknowledged) android.widget.Toast.makeText(this,
                R.string.link_qr_t3_envs_sync_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectNativeT3Thread(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, environment: LinkQrT3Environment, thread: LinkQrT3Thread) {
        cancelNativeT3Detail()
        val selection = nativeT3DetailGeneration
        nativeT3Detail = thread
        nativeT3DetailEnv = environment
        nativeOmiDialog?.showReadOnlySession(thread.title, getString(R.string.link_qr_session_loading),
            ::backToNativeProjects)
        requestNativeT3Thread(owner, currentLease, record, environment, thread, selection)
    }

    private fun scheduleNativeT3Thread(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, environment: LinkQrT3Environment, thread: LinkQrT3Thread,
        selection: Long, delay: Long) {
        if (selection != nativeT3DetailGeneration) return
        nativeT3DetailRefresh?.let(handler::removeCallbacks)
        nativeT3DetailRefresh = Runnable {
            requestNativeT3Thread(owner, currentLease, record, environment, thread, selection)
        }.also { handler.postDelayed(it, delay) }
    }

    private fun cancelNativeT3Detail() {
        nativeT3DetailGeneration++
        nativeT3DetailRefresh?.let(handler::removeCallbacks)
        nativeT3DetailRefresh = null
        nativeT3Detail = null
        nativeT3DetailEnv = null
    }

    private fun requestNativeT3Thread(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord, environment: LinkQrT3Environment, thread: LinkQrT3Thread,
        selection: Long) {
        if (selection != nativeT3DetailGeneration || nativeT3Detail != thread || nativeOmiDialog == null ||
            !foreground || session !== owner || !owner.authority.isCurrent(currentLease)) return
        android.util.Log.i("OhmLinkQr", "stage=t3_thread env=${environment.id}")
        t3Work("t3_thread", {
            t3Client.bounded(environment.base, environment.token, thread.id)
        }, onError = { error ->
            if (selection == nativeT3DetailGeneration && nativeT3Detail == thread) {
                android.util.Log.i("OhmLinkQr", "t3_thread_error=${error.javaClass.simpleName.take(64)}")
                nativeOmiDialog?.showReadOnlySession(thread.title,
                    getString(R.string.link_qr_t3_thread_unavailable), ::backToNativeProjects)
                if (error is LinkQrT3Exception.Unreachable)
                    scheduleNativeT3Thread(owner, currentLease, record, environment, thread, selection, 3000)
            }
        }) { messages ->
            if (selection != nativeT3DetailGeneration || nativeT3Detail != thread ||
                !owner.authority.isCurrent(currentLease)) return@t3Work
            val text = LinkQrT3.render(messages).ifEmpty { getString(R.string.link_qr_t3_thread_empty) }
            nativeOmiDialog?.showReadOnlySession(thread.title, text, ::backToNativeProjects, null,
                actionLabel = getString(R.string.link_qr_t3_open_thread),
                onOpenAction = { openT3ThreadInBrowser(environment, thread) })
            scheduleNativeT3Thread(owner, currentLease, record, environment, thread, selection, 4000)
        }
    }

    private fun nativeHerdrRows(owner: Session, currentLease: LinkQrForegroundLease,
        record: LinkQrPeerRecord): List<OmiHostDialogRow> {
        val fresh = nativeHerdrFresh(owner, currentLease)
        if (!fresh) {
            nativeDetailDialog?.dismiss(); nativeDetailDialog = null
            nativeDetailAgent?.let { selected ->
                showNativeSessionUnavailable(record, selected)
            }
        }
        val projects = nativeCatalog.map { instance ->
            val available = OmiProjectsDialogPolicy.availability(fresh, instance.online, instance.dirty, instance.gap)
            OmiProjectDialogRow(instance.id, instance.name, instance.color, available,
                instance.agents.sortedWith(compareByDescending<LinkQrHerdrAgent> { it.attention }.thenBy { it.title }).map { agent ->
                    OmiAgentDialogRow(agent.key, agent.title, agent.status, agent.attention,
                        onSelect = if (available == OmiProjectAvailability.CURRENT) {
                            {
                                val current = nativeCatalog.firstOrNull { it.id == instance.id }
                                if (nativeHerdrFresh(owner, currentLease) && current?.online == true &&
                                    !current.dirty && !current.gap && current.agents.any { it == agent }) {
                                    selectNativeSession(owner, currentLease, record, agent)
                                    true
                                } else false
                            }
                        } else null)
                })
        }
        val phone = OmiHostDialogRow("phone", getString(R.string.quake_phone_shell), true,
            listOf(OmiProjectDialogRow("phone", getString(R.string.quake_phone_shell), "#66E0FF",
                OmiProjectAvailability.CURRENT, listOf(OmiAgentDialogRow("phone-shell", getString(R.string.quake_phone_shell),
                    "", false, onSelect = {
                        if (foreground && !isDestroyed && OmiQuakeSelection(this).rememberPhone()) {
                            startActivity(Intent(this, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                .putExtra(MainActivity.EXTRA_OPEN_PHONE_QUAKE, true))
                            true
                        } else false
                    })))), emptyList())
        return listOf(OmiHostDialogRow("native:" + record.desktopId, record.desktopName, fresh, projects, emptyList()),
            nativeT3HostRow(owner, currentLease, record), phone)
    }

    private fun peerDetails(record: LinkQrPeerRecord) {
        label(record.desktopName, prominent = true)
        label(getString(R.string.link_qr_endpoint, record.host, record.serverPin))
        label(getString(R.string.link_qr_grants, record.grants.joinToString(", ").ifEmpty { getString(R.string.link_qr_none) }))
    }

    private fun failed(diagnostic: String = "cancelled") {
        android.util.Log.w("OhmLinkQr", "failure=$diagnostic")
        invalidate()
        if (!foreground || isDestroyed) return
        if (intent.getBooleanExtra(EXTRA_OPEN_HERDR, false)) {
            panel.clear()
            nativeStatusDialog = OmarchyDialogBuilder(this) { intent.getDoubleExtra("panel_opacity", 0.96) }
                .setTitle(R.string.omi_projects_title)
                .setMessage(getString(R.string.link_qr_failure) + "\n" + getString(R.string.link_qr_diagnostic, diagnostic))
                .setPositiveButton(R.string.link_qr_retry) { _, _ -> initialize() }
                .setNegativeButton(R.string.action_close) { _, _ -> finish() }
                .create().also {
                    it.setOnCancelListener { finish() }; it.show()
                    it.window?.let(::applyOmiSystemBars)
                }
            return
        }
        message(R.string.link_qr_failure, back = ::finish, dismissable = true)
        label(getString(R.string.link_qr_diagnostic, diagnostic))
        button(NerdGlyph.SYNC, R.string.link_qr_retry) { initialize() }
        savedPeer?.let { record -> button(NerdGlyph.TRASH, R.string.link_qr_forget) { confirmForget(record) } }
    }

    private fun confirmForget(record: LinkQrPeerRecord) {
        message(R.string.link_qr_forget_message)
        label(record.desktopName, prominent = true)
        button(NerdGlyph.TRASH, R.string.link_qr_forget) { forget(record) }
        button(NerdGlyph.LEFT, R.string.link_qr_t3_env_cancel) { initialize() }
    }

    /** Without this, a phone the PC has already forgotten could never scan another QR. */
    private fun forget(record: LinkQrPeerRecord) {
        val owner = session ?: return
        if (!foreground || busy) return
        message(R.string.link_qr_preparing)
        val current = owner.authority.enterForeground()
        lease = current
        work("forget", {
            // The PC may be off, or may have forgotten this phone first; the local record goes either way.
            runCatching { owner.client.forget(owner.authority.foregroundCall(current) ?: error("stale"), record) }
            val handle = owner.authority.forgetLocal(current) ?: error("stale")
            check(handle.deletion.get(5, TimeUnit.SECONDS)) { "not deleted" }
        }) {
            savedPeer = null
            initialize()
        }
    }

    private fun <T> work(stage: String, block: () -> T, onError: ((Throwable) -> Unit)? = null, done: (T) -> Unit) {
        if (!foreground || busy) {
            android.util.Log.i("OhmLinkQr", "stage=$stage ignored foreground=$foreground busy=$busy")
            return
        }
        android.util.Log.i("OhmLinkQr", "stage=$stage queued")
        busy = true
        val epoch = generation
        val timeout = Runnable { if (foreground && generation == epoch && busy) failed("$stage:timeout") }
        handler.postDelayed(timeout, 20_000)
        try {
            worker.execute {
                if (!foreground || generation != epoch) return@execute
                val result = runCatching(block)
                android.util.Log.i("OhmLinkQr", "stage=$stage completed=${result.isSuccess}")
                handler.post {
                    handler.removeCallbacks(timeout)
                    if (!foreground || isDestroyed || generation != epoch) return@post
                    busy = false
                    result.fold(done) { error ->
                        if (onError != null) {
                            onError(error)
                            return@post
                        }
                        // Only local exception type names; never messages, QR values, or stack traces.
                        val chain = generateSequence(error) { it.cause }.take(4).toList()
                        val types = chain.map { it.javaClass.simpleName.take(64) }.joinToString("/")
                        val knownTlsErrors = listOf("SSLV3_ALERT_HANDSHAKE_FAILURE", "SSLV3_ALERT_BAD_CERTIFICATE",
                            "SSLV3_ALERT_CERTIFICATE_UNKNOWN", "SSLV3_ALERT_UNSUPPORTED_CERTIFICATE",
                            "SSLV3_ALERT_ILLEGAL_PARAMETER", "SSLV3_ALERT_INTERNAL_ERROR",
                            "TLSV1_ALERT_PROTOCOL_VERSION", "TLSV1_ALERT_UNKNOWN_CA", "CERTIFICATE_VERIFY_FAILED",
                            "NO_SUITABLE_SIGNATURE_ALGORITHM", "WRONG_SIGNATURE_TYPE", "NO_SHARED_CIPHER",
                            "KEY_USAGE_BIT_INCORRECT", "BAD_SIGNATURE", "WRONG_VERSION_NUMBER",
                            "KEY_VALUES_MISMATCH", "INVALID_KEY", "DECRYPTION_FAILED_OR_BAD_RECORD_MAC")
                        val messages = chain.map { it.message.orEmpty() }
                        val codes = knownTlsErrors.filter { code -> messages.any { code in it } }
                        val numbers = messages.flatMap { text -> Regex("error:([0-9a-fA-F]{8}):")
                            .findAll(text).map { it.groupValues[1] }.take(4).toList() }.distinct()
                        failed("$stage:$types:${(codes + numbers).joinToString(",")}")
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            handler.removeCallbacks(timeout)
            failed()
        }
    }

    @Suppress("DEPRECATION")
    private fun applyOmiSystemBars(target: android.view.Window) {
        val serviceConnected = NavigationAccessibilityAccess.read(this, BuildConfig.PLAY_STORE_DISTRIBUTION).connected
        val hideNavigation = CompactNavigationPolicy.shouldHideSystemNavigation(
            OmarchyBarModePolicy.ALWAYS_OMARCHY_MODE, serviceConnected)
        target.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        target.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        target.navigationBarColor = intent.getIntExtra("navigation_background",
            OmarchyUiTheme.color("dark_background", LauncherSystemBarPolicy.navigationBarColor()))
        target.statusBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) target.isNavigationBarContrastEnforced = false
        androidx.core.view.WindowInsetsControllerCompat(target, target.decorView).apply {
            isAppearanceLightNavigationBars = false
            isAppearanceLightStatusBars = false
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hideNavigation) hide(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            else show(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
        }
        target.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or (if (hideNavigation)
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyOmiSystemBars(window)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == CAMERA_PERMISSION) {
            // The permission window paused this screen, so its session starts again before scanning.
            val granted = grants.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (granted && foreground && !busy) capture() else scanAfterPermission = granted
            return
        }
        t3Panel?.onCameraPermissionResult(grants.firstOrNull() == PackageManager.PERMISSION_GRANTED)
    }

    /** Starts a step. By default going back cancels it and returns to the first screen. */
    private fun message(resource: Int, back: () -> Unit = ::initialize, dismissable: Boolean = false) {
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideOmiBackdrop = intent.getBooleanExtra(EXTRA_OPEN_HERDR, false) &&
            resource in setOf(R.string.link_qr_preparing, R.string.link_qr_connecting, R.string.link_qr_connected)
        if (hideOmiBackdrop) return panel.clear()
        panel.onBack = { if (foreground) back() }
        panel.onOutsideTap = if (dismissable) ::finish else null
        panel.begin("Omarchy Link")
        label(getString(resource))
    }
    private fun label(value: String, prominent: Boolean = false) {
        if (!hideOmiBackdrop) panel.note(value, prominent)
    }
    private fun button(icon: String, resource: Int, action: () -> Unit) {
        if (!hideOmiBackdrop) panel.row(icon, getString(resource)) { if (foreground) action() }
    }
    private fun grantCheck(resource: Int): () -> Boolean = panel.toggle(getString(resource))

    companion object {
        const val EXTRA_OPEN_HERDR = "open_native_herdr"
        const val EXTRA_OPEN_QUAKE = "open_quake"
        private const val CAMERA_PERMISSION = 42
        // Accessed only by the serialized worker. Reconstruction still requires explicit review.
        private var sharedStore: LinkQrPeerStore? = null

        fun querySavedPeer(context: android.content.Context, done: (Result<Boolean>) -> Unit) {
            val app = context.applicationContext
            val ui = Handler(Looper.getMainLooper())
            try {
                worker.execute {
                    val result = runCatching { AndroidPrivateLinkQrBlobStorage(app.filesDir).read() != null }
                    ui.post { done(result) }
                }
            } catch (error: java.util.concurrent.RejectedExecutionException) {
                ui.post { done(Result.failure(error)) }
            }
        }

        internal fun querySavedPeerSummary(context: android.content.Context, done: (Result<LinkQrPeerRecord?>) -> Unit) {
            val app = context.applicationContext
            val ui = Handler(Looper.getMainLooper())
            try {
                worker.execute {
                    val result = runCatching {
                        val blob = AndroidPrivateLinkQrBlobStorage(app.filesDir)
                        if (blob.read() == null) return@runCatching null
                        val store = sharedStore ?: LinkQrPeerStore(blob, AndroidKeyStoreLinkQrSealer()).also { sharedStore = it }
                        store.inspectForReconciliation()
                    }
                    ui.post { done(result) }
                }
            } catch (error: java.util.concurrent.RejectedExecutionException) {
                ui.post { done(Result.failure(error)) }
            }
        }

        internal fun fetchThemesCatalog(
            context: android.content.Context,
            done: (Result<Pair<LinkQrPeerRecord, LinkQrThemeCatalog>>) -> Unit,
        ) {
            val app = context.applicationContext
            val ui = Handler(Looper.getMainLooper())
            try {
                worker.execute {
                    val result = runCatching {
                        val blob = AndroidPrivateLinkQrBlobStorage(app.filesDir)
                        val store = sharedStore ?: LinkQrPeerStore(blob, AndroidKeyStoreLinkQrSealer()).also { sharedStore = it }
                        val record = store.inspectForReconciliation() ?: error("no_paired_peer")
                        check("themes.read" in record.grants) { "grant_required" }
                        val identity = AndroidKeyStoreLinkQrIdentity(
                            { blob.read() != null },
                            AndroidKeyStoreLinkQrIdentity.aliasForPeer(record.clientPin),
                        )
                        val pin = LinkQrTlsClient.fingerprint(identity.certificate())
                        val authority = LinkQrForegroundAuthority(store, pin)
                        val lease = authority.enterForeground()
                        try {
                            check(authority.resumeStoredPeer(lease, record)) { "peer_reconcile_required" }
                            val call = authority.foregroundCall(lease) ?: error("stale")
                            val client = LinkQrTlsClient(identity)
                            val routes = LinkQrEndpointStore(
                                AndroidPrivateLinkQrBlobStorage(app.filesDir, namespace = "secure-link-endpoints")
                            ).addressesFor(record)
                            val status = LinkQrAuthenticatedStatus.fromLinkStatus(
                                client.readPeer(record, "link.status", emptyMap(), call, routes)
                            )
                            check(status.desktopId == record.desktopId && status.clientPin == record.clientPin &&
                                "themes.read" in status.grants) { "peer_identity_mismatch" }
                            val catalogResp = client.readPeer(record, "themes.catalog", emptyMap(), call, routes)
                            record to LinkQrThemesCodec.parseCatalog(catalogResp)
                        } finally {
                            authority.leaveForeground()
                        }
                    }
                    ui.post { done(result) }
                }
            } catch (error: java.util.concurrent.RejectedExecutionException) {
                ui.post { done(Result.failure(error)) }
            }
        }

        internal fun fetchThemeAsset(
            context: android.content.Context,
            record: LinkQrPeerRecord,
            background: LinkQrThemeBackground,
            done: (Result<ByteArray>) -> Unit,
        ) {
            val app = context.applicationContext
            val ui = Handler(Looper.getMainLooper())
            try {
                worker.execute {
                    val result = runCatching {
                        val blob = AndroidPrivateLinkQrBlobStorage(app.filesDir)
                        val store = sharedStore ?: LinkQrPeerStore(blob, AndroidKeyStoreLinkQrSealer()).also { sharedStore = it }
                        val current = store.inspectForReconciliation() ?: error("no_paired_peer")
                        check(current == record && "themes.read" in current.grants) { "peer_changed" }
                        val identity = AndroidKeyStoreLinkQrIdentity(
                            { blob.read() != null },
                            AndroidKeyStoreLinkQrIdentity.aliasForPeer(current.clientPin),
                        )
                        val pin = LinkQrTlsClient.fingerprint(identity.certificate())
                        val authority = LinkQrForegroundAuthority(store, pin)
                        val lease = authority.enterForeground()
                        try {
                            check(authority.resumeStoredPeer(lease, current)) { "peer_reconcile_required" }
                            val call = authority.foregroundCall(lease) ?: error("stale")
                            val client = LinkQrTlsClient(identity, timeoutMillis = 20_000)
                            val routes = LinkQrEndpointStore(
                                AndroidPrivateLinkQrBlobStorage(app.filesDir, namespace = "secure-link-endpoints")
                            ).addressesFor(current)
                            LinkQrThemesCodec.downloadAsset(client, current, background, call, routes)
                        } finally {
                            authority.leaveForeground()
                        }
                    }
                    ui.post { done(result) }
                }
            } catch (error: java.util.concurrent.RejectedExecutionException) {
                ui.post { done(Result.failure(error)) }
            }
        }

        private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4),
            { task -> Thread(task, "ohm-native-link-ui-io").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    }
}
