package cl.villagranquiroz.ohm_launcher

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

/** DIRECT-only foreground scanner. Camera permission is requested only by this user action. */
class OmarchyQrActivity : Activity() {
    private lateinit var preview: TextureView
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var images: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSize = Size(640, 480)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var generation = 0
    @Volatile private var resumed = false
    private var opening = false
    @Volatile private var completed = false
    private var lastDecode = 0L
    private var lastInvalid = 0L

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val density = resources.displayMetrics.density
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(0, (32 * density).toInt(), 0, (24 * density).toInt())
        }
        column.addView(TextView(this).apply {
            text = getString(R.string.point_at_qr)
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(16, 20, 16, 20)
        })
        preview = TextureView(this)
        column.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        column.addView(Button(this).apply {
            setText(android.R.string.cancel)
            setOnClickListener { finish() }
        })
        setContentView(column)
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = transformPreview()
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { closeCamera(); return true }
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }
    }

    override fun onResume() {
        super.onResume()
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) return
        resumed = true
        thread = HandlerThread("ohm-qr-camera").also { it.start() }
        handler = Handler(requireNotNull(thread).looper)
        openCamera()
    }

    override fun onPause() {
        resumed = false
        closeCamera()
        thread?.quitSafely()
        thread = null
        handler = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == CAMERA_PERMISSION) {
            if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) openCamera() else finish()
        }
    }

    private fun failCamera(lease: Int) = runOnUiThread {
        if (generation == lease && resumed && !isFinishing) {
            Toast.makeText(this, R.string.camera_unavailable, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun openCamera() {
        if (!resumed || completed || opening || device != null || !preview.isAvailable || handler == null ||
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        opening = true
        val lease = generation
        try {
            val manager = getSystemService(CameraManager::class.java)
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: run { opening = false; failCamera(lease); return }
            val characteristics = manager.getCameraCharacteristics(id)
            val streams = characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            val previewSizes = streams?.getOutputSizes(SurfaceTexture::class.java).orEmpty().toSet()
            val sizes = streams?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            previewSize = sizes.filter { it in previewSizes && it.width in 320..1280 && it.height in 240..960 }
                .minByOrNull { kotlin.math.abs(it.width * it.height - 640 * 480) }
                ?: run { opening = false; failCamera(lease); return }
            val autofocus = (characteristics[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf())
                .contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            preview.surfaceTexture?.setDefaultBufferSize(previewSize.width, previewSize.height)
            transformPreview()
            val captureImages = ImageReader.newInstance(previewSize.width, previewSize.height, ImageFormat.YUV_420_888, 2)
            images = captureImages
            val pendingResult = AtomicBoolean(false)
            lastDecode = 0L
            lastInvalid = 0L
            captureImages.setOnImageAvailableListener({ reader ->
                val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (lease != generation || !resumed || completed || pendingResult.get() || now - lastDecode < 300) return@setOnImageAvailableListener
                    lastDecode = now
                    val plane = image.planes.first()
                    val buffer = plane.buffer.duplicate()
                    val bytes = ByteArray(buffer.remaining()).also(buffer::get)
                    val value = OmarchyQrDecoder.decode(bytes, image.width, image.height, plane.rowStride, plane.pixelStride)
                        ?: return@setOnImageAvailableListener
                    val nativeUri = OmarchyQrPayload.nativeUri(value)
                    if (nativeUri == null) {
                        if (now - lastInvalid > 3000) {
                            lastInvalid = now
                            runOnUiThread { if (lease == generation && resumed) Toast.makeText(this, R.string.invalid_omarchy_link, Toast.LENGTH_SHORT).show() }
                        }
                    } else {
                        if (!pendingResult.compareAndSet(false, true)) return@setOnImageAvailableListener
                        runOnUiThread {
                            if (lease == generation && resumed && !isFinishing) {
                                completed = true
                                setResult(RESULT_OK, Intent().setData(Uri.parse(nativeUri)))
                                finish()
                            }
                        }
                    }
                } catch (_: IllegalStateException) {
                    // Pausing can close the reader while an in-memory frame is being decoded.
                } finally { runCatching { image.close() } }
            }, handler)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (lease != generation || !resumed || completed || isFinishing) { camera.close(); return }
                    opening = false
                    device = camera
                    try {
                        val texture = preview.surfaceTexture ?: run { closeCamera(); return }
                        previewSurface = Surface(texture)
                        val targets = listOf(requireNotNull(previewSurface), captureImages.surface)
                        camera.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(configured: CameraCaptureSession) {
                                if (lease != generation || !resumed || device !== camera) { configured.close(); return }
                                session = configured
                                try {
                                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        targets.forEach(::addTarget)
                                        if (autofocus) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    }
                                    configured.setRepeatingRequest(request.build(), null, mainHandler)
                                } catch (_: Exception) { failCamera(lease) }
                            }
                            override fun onConfigureFailed(configured: CameraCaptureSession) { configured.close(); failCamera(lease) }
                        }, mainHandler)
                    } catch (_: Exception) { failCamera(lease) }
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close(); failCamera(lease) }
                override fun onError(camera: CameraDevice, error: Int) { camera.close(); failCamera(lease) }
            }, mainHandler)
        } catch (_: Exception) { closeCamera(); failCamera(generation) }
    }

    @Suppress("DEPRECATION")
    private fun transformPreview() {
        if (!preview.isAvailable || preview.width == 0 || preview.height == 0) return
        val rotation = windowManager.defaultDisplay.rotation
        val width = preview.width.toFloat()
        val height = preview.height.toFloat()
        val view = RectF(0f, 0f, width, height)
        val buffer = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        val matrix = Matrix()
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            buffer.offset(view.centerX() - buffer.centerX(), view.centerY() - buffer.centerY())
            matrix.setRectToRect(view, buffer, Matrix.ScaleToFit.FILL)
            val scale = maxOf(height / previewSize.height, width / previewSize.width)
            matrix.postScale(scale, scale, view.centerX(), view.centerY())
            matrix.postRotate(90f * (rotation - 2), view.centerX(), view.centerY())
        } else if (rotation == Surface.ROTATION_180) {
            matrix.postRotate(180f, view.centerX(), view.centerY())
        }
        preview.setTransform(matrix)
    }

    private fun closeCamera() {
        // Camera/session state is confined to the main thread; old callbacks cannot
        // attach themselves to a new resume or deliver credentials after pause.
        generation++
        session?.close(); session = null
        device?.close(); device = null
        images?.close(); images = null
        previewSurface?.release(); previewSurface = null
        opening = false
    }

    companion object { private const val CAMERA_PERMISSION = 41 }
}
