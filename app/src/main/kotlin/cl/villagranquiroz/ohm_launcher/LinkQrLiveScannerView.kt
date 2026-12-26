package cl.villagranquiroz.ohm_launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-place QR live scanner (Camera2 + TextureView), so panels can embed
 * scanning without launching a new window. Frames stay in memory; only payloads accepted by the filter are
 * delivered, once.
 */
internal class LinkQrLiveScannerView(
    context: Context,
    private val accepts: (String) -> Boolean = LinkQrLivePayload::accepts,
    private val onResult: (String) -> Unit,
) : TextureView(context) {
    var onInvalid: (() -> Unit)? = null
    var onCameraFailed: (() -> Unit)? = null

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var images: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSize = Size(1280, 720)
    private var sensorOrientation = 90
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var generation = 0L
    @Volatile private var active = false
    private var opening = false
    @Volatile private var completed = false
    private var lastDecode = 0L
    private var lastInvalid = 0L

    init {
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = transformPreview()
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { closeCamera(); return true }
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
    }

    fun start() {
        if (active) return
        active = true
        completed = false
        thread = HandlerThread("ohm-link-live-qr").also { it.start() }
        handler = Handler(requireNotNull(thread).looper)
        openCamera()
    }

    fun stop() {
        active = false
        closeCamera()
        thread?.quitSafely()
        thread = null
        handler = null
    }

    fun restart() {
        stop()
        start()
    }

    private fun failCamera(lease: Long) = mainHandler.post {
        if (generation == lease && active) onCameraFailed?.invoke()
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun openCamera() {
        if (!active || completed || opening || device != null || !isAvailable || handler == null ||
            context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        opening = true
        val lease = generation
        try {
            val manager = context.getSystemService(CameraManager::class.java)
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: run { opening = false; failCamera(lease); return }
            val characteristics = manager.getCameraCharacteristics(id)
            sensorOrientation = characteristics[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90
            val streams = characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            val previewSizes = streams?.getOutputSizes(SurfaceTexture::class.java).orEmpty().toSet()
            val sizes = streams?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            // Dense QRs (environment payloads with tokens) need pixels: prefer the
            // highest stream the decoder bound (<=1920, <=2MP) allows, at least HD.
            val bounded = sizes.filter {
                it in previewSizes && it.width in 640..1920 && it.height in 480..1920 &&
                    it.width.toLong() * it.height <= 2_097_152
            }
            previewSize = bounded.filter { it.width >= 1280 && it.height >= 720 }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: bounded.minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 720) }
                ?: run { opening = false; failCamera(lease); return }
            val afModes = characteristics[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf()
            val autofocus = when {
                afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) ->
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) ->
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else -> null
            }
            surfaceTexture?.setDefaultBufferSize(previewSize.width, previewSize.height)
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
                    if (lease != generation || !active || completed || pendingResult.get() || now - lastDecode < 120) return@setOnImageAvailableListener
                    lastDecode = now
                    val plane = image.planes.first()
                    val buffer = plane.buffer.duplicate()
                    if (buffer.remaining() !in 1..8_388_608) return@setOnImageAvailableListener
                    val bytes = ByteArray(buffer.remaining()).also(buffer::get)
                    val value = try {
                        OmarchyQrDecoder.decode(bytes, image.width, image.height, plane.rowStride, plane.pixelStride)
                    } finally { bytes.fill(0) } ?: return@setOnImageAvailableListener
                    if (!accepts(value)) {
                        if (now - lastInvalid > 3000) {
                            lastInvalid = now
                            mainHandler.post { if (lease == generation && active) onInvalid?.invoke() }
                        }
                    } else {
                        if (!pendingResult.compareAndSet(false, true)) return@setOnImageAvailableListener
                        mainHandler.post {
                            if (lease == generation && active && !completed) {
                                completed = true
                                onResult(value)
                            }
                        }
                    }
                } catch (_: IllegalStateException) {
                    // Stopping can close the reader while an in-memory frame is being decoded.
                } finally { runCatching { image.close() } }
            }, handler)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (lease != generation || !active || completed) { camera.close(); return }
                    opening = false
                    device = camera
                    try {
                        val texture = surfaceTexture ?: run { closeCamera(); return }
                        previewSurface = Surface(texture)
                        val targets = listOf(requireNotNull(previewSurface), captureImages.surface)
                        camera.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(configured: CameraCaptureSession) {
                                if (lease != generation || !active || device !== camera) { configured.close(); return }
                                session = configured
                                try {
                                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        targets.forEach(::addTarget)
                                        autofocus?.let { set(CaptureRequest.CONTROL_AF_MODE, it) }
                                        tuneForScreenCode(characteristics)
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

    /**
     * A code on a bright screen in a dark room: expose for the middle of the frame, darker than the
     * average, and hold the frame rate so hand movement does not smear the modules.
     */
    private fun CaptureRequest.Builder.tuneForScreenCode(camera: CameraCharacteristics) {
        camera[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]
            ?.filter { it.upper <= 30 }
            ?.maxWithOrNull(compareBy({ it.lower }, { it.upper }))
            ?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        val step = camera[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f
        val range = camera[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE]
        if (step > 0f && range != null) {
            set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, range.clamp(Math.round(-1f / step)))
        }
        val sensor = camera[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return
        val middle = android.graphics.Rect(sensor).apply { inset(sensor.width() * 3 / 10, sensor.height() * 3 / 10) }
        val area = arrayOf(android.hardware.camera2.params.MeteringRectangle(middle,
            android.hardware.camera2.params.MeteringRectangle.METERING_WEIGHT_MAX))
        if ((camera[CameraCharacteristics.CONTROL_MAX_REGIONS_AE] ?: 0) > 0) set(CaptureRequest.CONTROL_AE_REGIONS, area)
        if ((camera[CameraCharacteristics.CONTROL_MAX_REGIONS_AF] ?: 0) > 0) set(CaptureRequest.CONTROL_AF_REGIONS, area)
    }

    @Suppress("DEPRECATION")
    private fun transformPreview() {
        if (!isAvailable || width == 0 || height == 0) return
        val display = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        val displayDegrees = when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val transform = LinkQrPreviewTransform.calculate(previewSize.width, previewSize.height,
            width, height, sensorOrientation, displayDegrees)
        val matrix = Matrix().apply {
            setScale(transform.scaleX, transform.scaleY, width / 2f, height / 2f)
            postRotate(transform.rotationDegrees, width / 2f, height / 2f)
        }
        setTransform(matrix)
    }

    private fun closeCamera() {
        // Camera/session state is confined to the main thread; old callbacks cannot
        // attach themselves to a new start or deliver payloads after stop.
        generation++
        session?.close(); session = null
        device?.close(); device = null
        images?.close(); images = null
        previewSurface?.release(); previewSurface = null
        opening = false
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
