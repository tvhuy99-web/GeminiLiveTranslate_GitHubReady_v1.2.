package com.oai.geminilivetranslate.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import com.oai.geminilivetranslate.core.SessionLogger
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Captures rear camera frames as JPEG at no more than 1 FPS for live environment description.
 *
 * Uses Android's built-in Camera2 API (no extra dependencies) and rotates frames according to
 * sensor orientation so Gemini always receives upright images.
 */
class CameraFrameCapture(
    context: Context,
    private val logger: SessionLogger,
    private val onFrame: (ByteArray) -> Unit,
) {
    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val workerThread = HandlerThread("LiveCameraDescriptionCapture").apply { start() }
    private val worker = Handler(workerThread.looper)

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var sensorOrientation: Int = 0
    private var lastFrameAt: Long = 0L
    private var framesDelivered: Long = 0L

    @SuppressLint("MissingPermission")
    fun start() {
        check(!closed.get()) { "CameraFrameCapture đã đóng" }
        val manager = appContext.getSystemService(CameraManager::class.java)
            ?: error("Thiết bị không có CameraManager")
        val rearCameraId = manager.cameraIdList.firstOrNull { id ->
            val chars = manager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull()
            ?: error("Không tìm thấy camera sau")

        val chars = manager.getCameraCharacteristics(rearCameraId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG).orEmpty()
        val chosenSize = chooseSize(jpegSizes)

        val reader = ImageReader.newInstance(chosenSize.width, chosenSize.height, ImageFormat.JPEG, 2)
        reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, worker)
        imageReader = reader

        logger.log(
            2,
            TAG,
            "CAMERA_START id=$rearCameraId size=${chosenSize.width}x${chosenSize.height} sensorOrientation=$sensorOrientation maxFps=1",
        )

        manager.openCamera(
            rearCameraId,
            object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (closed.get()) {
                        camera.close()
                        return
                    }
                    cameraDevice = camera
                    createSession(camera, reader)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    logger.log(1, TAG, "Camera sau đã ngắt kết nối")
                    camera.close()
                    if (cameraDevice === camera) cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    logger.log(0, TAG, "Lỗi mở camera sau code=$error")
                    camera.close()
                    if (cameraDevice === camera) cameraDevice = null
                }
            },
            worker,
        )
    }

    private fun createSession(camera: CameraDevice, reader: ImageReader) {
        val surface = reader.surface
        val manager = appContext.getSystemService(CameraManager::class.java)
        val chars = runCatching { manager?.getCameraCharacteristics(camera.id) }.getOrNull()
        val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surface)
            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            set(CaptureRequest.JPEG_QUALITY, JPEG_QUALITY.toByte())
            val nrModes = chars?.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
            if (nrModes != null && CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY in nrModes) {
                set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            }
            val edgeModes = chars?.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
            if (edgeModes != null && CaptureRequest.EDGE_MODE_HIGH_QUALITY in edgeModes) {
                set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
            }
            val stabModes = chars?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            if (stabModes != null && CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON in stabModes) {
                set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
            }
        }
        @Suppress("DEPRECATION")
        camera.createCaptureSession(
            listOf(surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (closed.get()) {
                        session.close()
                        return
                    }
                    captureSession = session
                    runCatching {
                        session.setRepeatingRequest(requestBuilder.build(), null, worker)
                    }.onFailure {
                        logger.log(0, TAG, "Không bắt đầu được luồng camera sau", it)
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    logger.log(0, TAG, "Cấu hình phiên camera sau thất bại")
                }
            },
            worker,
        )
    }

    private fun onImageAvailable(reader: ImageReader) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        try {
            if (closed.get()) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < MIN_FRAME_INTERVAL_MS) return
            val buffer = image.planes.firstOrNull()?.buffer ?: return
            val rawJpeg = ByteArray(buffer.remaining())
            buffer.get(rawJpeg)
            val uprightJpeg = rotateAndCompress(rawJpeg, sensorOrientation)
            if (uprightJpeg.isEmpty()) return
            lastFrameAt = now
            framesDelivered++
            if (framesDelivered == 1L || framesDelivered % 30L == 0L) {
                logger.log(3, TAG, "CAMERA_FRAME delivered=$framesDelivered bytes=${uprightJpeg.size}")
            }
            onFrame(uprightJpeg)
        } finally {
            image.close()
        }
    }

    private fun rotateAndCompress(raw: ByteArray, rotationDegrees: Int): ByteArray {
        val norm = ((rotationDegrees % 360) + 360) % 360
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
        val longEdge = maxOf(decoded.width, decoded.height)
        val needsScale = longEdge > MAX_LONG_EDGE
        if (norm == 0 && !needsScale && raw.size <= MAX_JPEG_BYTES) {
            decoded.recycle()
            return raw
        }
        val matrix = Matrix().apply {
            if (needsScale) {
                val scale = MAX_LONG_EDGE.toFloat() / longEdge.toFloat()
                postScale(scale, scale)
            }
            if (norm != 0) postRotate(norm.toFloat())
        }
        val transformed = if (norm != 0 || needsScale) {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                .also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }
        return try {
            val out = ByteArrayOutputStream()
            transformed.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            out.toByteArray()
        } finally {
            transformed.recycle()
        }
    }

    private fun chooseSize(sizes: Array<out Size>): Size {
        if (sizes.isEmpty()) return Size(640, 480)
        // Prefer high-detail 1280px on the longest edge so small text and signs stay sharp.
        val target = 1280
        return sizes
            .filter { maxOf(it.width, it.height) in 720..1280 }
            .maxByOrNull { maxOf(it.width, it.height) }
            ?: sizes.filter { maxOf(it.width, it.height) in 480..1920 }
                .minByOrNull { abs(maxOf(it.width, it.height) - target) }
            ?: sizes.minByOrNull { abs(maxOf(it.width, it.height) - target) }
            ?: Size(1280, 720)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        worker.removeCallbacksAndMessages(null)
        workerThread.quitSafely()
        logger.log(2, TAG, "CAMERA_STOP delivered=$framesDelivered")
    }

    companion object {
        private const val TAG = "LiveCameraCapture"
        private const val MIN_FRAME_INTERVAL_MS = 1_000L
        private const val MAX_LONG_EDGE = 1_024
        private const val JPEG_QUALITY = 75
        private const val MAX_JPEG_BYTES = 180 * 1024
    }
}
