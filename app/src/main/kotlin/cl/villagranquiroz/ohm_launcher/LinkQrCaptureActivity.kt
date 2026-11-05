package cl.villagranquiroz.ohm_launcher

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/** Runs the platform camera once and decodes only its app-private output photo. */
open class LinkQrCaptureActivity : ComponentActivity() {
    private var lease: LinkQrCaptureFiles.Lease? = null
    private var outputUri: Uri? = null
    private var generation = 0L
    private var cameraLaunched = false
    private var cameraHandoff = false
    private var processing = false
    private var destroyed = false
    private var messageView: TextView? = null
    private var decodeJob: Future<*>? = null
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "link-qr-photo-decode").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        handleCameraResult(result.resultCode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        generation = generations.incrementAndGet()
        activeGeneration.set(generation)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { cancelCapture() }
        })
        createContent()

        if (savedInstanceState == null) {
            lease = LinkQrCaptureFiles.create(cacheDir, captureSyscalls())
            if (lease == null) {
                fail(R.string.camera_unavailable)
                return
            }
            launchSystemCamera()
            return
        }

        val restored = restoredLease(savedInstanceState)
        if (restored == null) {
            fail(R.string.invalid_omarchy_link)
            return
        }
        lease = restored
        cameraLaunched = savedInstanceState.getBoolean(STATE_CAMERA_LAUNCHED, false)
        cameraHandoff = savedInstanceState.getBoolean(STATE_CAMERA_HANDOFF, false)
        processing = savedInstanceState.getBoolean(STATE_PROCESSING, false)

        when {
            processing -> {
                // The prior Activity's worker is cancelled on destruction; re-run from the
                // still-private photo instead of preserving a task that no longer exists.
                processing = false
                startDecode(restored)
            }
            cameraHandoff && cameraLaunched -> Unit // The external camera still owns this handoff.
            !cameraLaunched -> launchSystemCamera()
            else -> fail(R.string.camera_unavailable)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        lease?.let { owned ->
            outState.putString(STATE_NONCE, owned.nonce)
            outState.putString(STATE_FILENAME, owned.file.name)
            outState.putLong(STATE_FILE_DEVICE, owned.fileDevice)
            outState.putLong(STATE_FILE_INODE, owned.fileInode)
            outState.putInt(STATE_OWNER_UID, owned.ownerUid)
            outState.putLong(STATE_CACHE_DEVICE, owned.cacheDevice)
            outState.putLong(STATE_CACHE_INODE, owned.cacheInode)
            outState.putLong(STATE_DIRECTORY_DEVICE, owned.directoryDevice)
            outState.putLong(STATE_DIRECTORY_INODE, owned.directoryInode)
            outState.putBoolean(STATE_CAMERA_LAUNCHED, cameraLaunched)
            outState.putBoolean(STATE_CAMERA_HANDOFF, cameraHandoff)
            outState.putBoolean(STATE_PROCESSING, processing)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        super.onStop()
        if (!cameraHandoff && !processing && !isChangingConfigurations && !isFinishing) {
            cancelCapture()
        }
    }

    private fun handleCameraResult(resultCode: Int) {
        if (generation == 0L || activeGeneration.get() != generation) return
        val owned = lease ?: return
        if (!cameraLaunched || !cameraHandoff) return
        cameraHandoff = false
        if (resultCode != RESULT_OK) {
            cancelCapture()
            return
        }
        startDecode(owned)
    }

    override fun onDestroy() {
        destroyed = true
        if (activeGeneration.get() == generation) {
            activeGeneration.set(generations.incrementAndGet())
        }
        worker.shutdownNow()
        if (!isChangingConfigurations) cleanupLease(lease)
        super.onDestroy()
    }

    protected open fun localizedText(resourceId: Int): String = getString(resourceId)


    internal open fun captureSyscalls(): LinkQrCaptureSyscalls = PlatformLinkQrCaptureSyscalls

    protected open fun privatePhotoUri(file: File): Uri =
        FileProvider.getUriForFile(this, "$packageName.linkqr.fileprovider", file)

    private fun restoredLease(state: Bundle): LinkQrCaptureFiles.Lease? {
        val nonce = state.getString(STATE_NONCE) ?: return null
        val filename = state.getString(STATE_FILENAME) ?: return null
        val identityKeys = listOf(
            STATE_FILE_DEVICE, STATE_FILE_INODE, STATE_OWNER_UID, STATE_CACHE_DEVICE,
            STATE_CACHE_INODE, STATE_DIRECTORY_DEVICE, STATE_DIRECTORY_INODE
        )
        if (identityKeys.any { !state.containsKey(it) }) return null
        val expected = LinkQrCaptureFiles.Lease(
            nonce = nonce,
            file = File(File(cacheDir, "link-qr"), filename),
            fileDevice = state.getLong(STATE_FILE_DEVICE),
            fileInode = state.getLong(STATE_FILE_INODE),
            ownerUid = state.getInt(STATE_OWNER_UID),
            cacheDevice = state.getLong(STATE_CACHE_DEVICE),
            cacheInode = state.getLong(STATE_CACHE_INODE),
            directoryDevice = state.getLong(STATE_DIRECTORY_DEVICE),
            directoryInode = state.getLong(STATE_DIRECTORY_INODE)
        )
        return LinkQrCaptureFiles.restore(cacheDir, nonce, filename, expected, captureSyscalls())
    }

    private fun createContent() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
        }
        messageView = TextView(this).apply {
            text = localizedText(R.string.point_at_qr)
            gravity = Gravity.CENTER
            textSize = 18f
        }
        val cancel = Button(this).apply {
            id = android.R.id.button1
            setText(android.R.string.cancel)
            setOnClickListener { cancelCapture() }
        }
        root.addView(messageView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(cancel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        setContentView(root)
    }

    private fun launchSystemCamera() {
        val owned = lease ?: run {
            fail(R.string.camera_unavailable)
            return
        }
        val uri = try {
            privatePhotoUri(owned.file)
        } catch (_: RuntimeException) {
            fail(R.string.camera_unavailable)
            return
        }
        outputUri = uri
        val cameraIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            clipData = ClipData.newUri(contentResolver, "Omarchy Link QR photo", uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        cameraLaunched = true
        cameraHandoff = true
        try {
            cameraLauncher.launch(cameraIntent)
        } catch (_: RuntimeException) {
            cameraHandoff = false
            fail(R.string.camera_unavailable)
        }
    }

    private fun startDecode(owned: LinkQrCaptureFiles.Lease) {
        if (lease != owned || processing) return
        val current = LinkQrCaptureFiles.restore(cacheDir, owned.nonce, owned.file.name, owned, captureSyscalls())
        if (current != owned) {
            fail(R.string.invalid_omarchy_link)
            return
        }
        processing = true
        messageView?.text = localizedText(R.string.point_at_qr)
        val expectedGeneration = generation
        decodeJob = worker.submit {
            val payload = if (activeGeneration.get() == expectedGeneration &&
                LinkQrCaptureFiles.restore(cacheDir, owned.nonce, owned.file.name, owned, captureSyscalls()) == owned
            ) LinkQrCaptureImageDecoder.decode(cacheDir, owned, captureSyscalls()) else null

            mainHandler.post {
                if (!isCurrent(expectedGeneration, owned)) return@post
                processing = false
                decodeJob = null
                if (payload == null) fail(R.string.invalid_omarchy_link) else complete(payload, owned)
            }
        }
    }

    private fun isCurrent(expectedGeneration: Long, owned: LinkQrCaptureFiles.Lease): Boolean =
        !destroyed && !isFinishing && activeGeneration.get() == expectedGeneration &&
            generation == expectedGeneration && lease == owned

    private fun complete(payload: String, owned: LinkQrCaptureFiles.Lease) {
        if (!cleanupLease(owned)) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        setResult(RESULT_OK, Intent().putExtra(EXTRA_LINK_PAIR_QR, payload))
        finish()
    }

    private fun fail(message: Int) {
        Toast.makeText(this, localizedText(message), Toast.LENGTH_SHORT).show()
        cancelCapture()
    }

    private fun cancelCapture() {
        invalidateCallbacks()
        setResult(RESULT_CANCELED)
        cleanupLease(lease)
        finish()
    }

    private fun invalidateCallbacks() {
        if (generation != 0L && activeGeneration.get() == generation) {
            activeGeneration.set(generations.incrementAndGet())
        }
    }

    /** Revokes the exact camera grant and erases only the currently owned lease. */
    private fun cleanupLease(owned: LinkQrCaptureFiles.Lease?): Boolean {
        if (owned == null) return true
        if (lease != owned) return false
        val uri = outputUri ?: runCatching {
            if (LinkQrCaptureFiles.restore(cacheDir, owned.nonce, owned.file.name, owned, captureSyscalls()) == owned) {
                privatePhotoUri(owned.file)
            } else null
        }.getOrNull()
        if (uri != null) {
            runCatching { revokeUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        val erased = LinkQrCaptureFiles.erase(cacheDir, owned, captureSyscalls())
        if (erased) {
            lease = null
            outputUri = null
            return true
        }
        return false
    }

    companion object {
        /** Opaque QR payload returned to the parent Activity after local image decode. */
        const val EXTRA_LINK_PAIR_QR = "link_pair_qr"

        private const val STATE_NONCE = "link_qr_capture_nonce"
        private const val STATE_FILENAME = "link_qr_capture_filename"
        private const val STATE_FILE_DEVICE = "link_qr_capture_file_device"
        private const val STATE_FILE_INODE = "link_qr_capture_file_inode"
        private const val STATE_OWNER_UID = "link_qr_capture_owner_uid"
        private const val STATE_CACHE_DEVICE = "link_qr_capture_cache_device"
        private const val STATE_CACHE_INODE = "link_qr_capture_cache_inode"
        private const val STATE_DIRECTORY_DEVICE = "link_qr_capture_directory_device"
        private const val STATE_DIRECTORY_INODE = "link_qr_capture_directory_inode"
        private const val STATE_CAMERA_LAUNCHED = "link_qr_capture_camera_launched"
        private const val STATE_CAMERA_HANDOFF = "link_qr_capture_camera_handoff"
        private const val STATE_PROCESSING = "link_qr_capture_processing"
        private val generations = AtomicLong()
        private val activeGeneration = AtomicLong()
    }
}
