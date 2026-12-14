package com.cppcrafter.mediapipetracking

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.cppcrafter.mediapipetracking.databinding.ActivityCameraBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class CameraActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCameraBinding
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var landmarker: HandLandmarkerHelper? = null
    private var analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var settings: TrackerSettings = TrackerSettings()
    private var appliedHardwareKey: String = ""
    private var lensFacing: Int = CameraSelector.LENS_FACING_FRONT
    private var torchOn = false

    private val mainHandler = Handler(Looper.getMainLooper())

    // HUD stats: frames the camera produced vs frames actually inferred.
    private val cameraFrames = AtomicInteger(0)
    private val inferredFrames = AtomicInteger(0)
    @Volatile private var lastFrameSnapshot = 0
    @Volatile private var lastInferSnapshot = 0

    private val hudRunnable = object : Runnable {
        override fun run() {
            val frames = cameraFrames.get()
            val infers = inferredFrames.get()
            val fps = (frames - lastFrameSnapshot) * 2 // runnable runs every 500 ms
            val infFps = (infers - lastInferSnapshot) * 2
            lastFrameSnapshot = frames
            lastInferSnapshot = infers
            val ms = landmarker?.lastInferenceMs ?: 0L
            val hands = binding.overlay.visibleHandCount
            binding.tvHud.text =
                "$fps FPS камеры • $infFps инференс/сек • ${ms} мс • рук: $hands • ${settings.resolutionWidth}px"
            binding.tvStatus.visibility =
                if (hands > 0) View.GONE else View.VISIBLE
            if (hands == 0) {
                binding.tvStatus.text =
                    if (inferStarted()) "Рука не видна — покажите руку целиком в кадр" else "Запуск MediaPipe…"
            }
            mainHandler.postDelayed(this, 500)
        }
    }

    private fun inferStarted(): Boolean = landmarker != null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        settings = TrackerSettings.load(this)
        binding.overlay.settings = settings

        binding.btnSwitchCamera.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT)
                CameraSelector.LENS_FACING_BACK else CameraSelector.LENS_FACING_FRONT
            torchOn = false
            startCamera()
        }
        binding.btnTorch.setOnClickListener {
            torchOn = !torchOn
            try { camera?.cameraControl?.enableTorch(torchOn) } catch (e: Exception) {
                Log.w(TAG, "torch failed", e); torchOn = false
            }
            binding.btnTorch.text = if (torchOn) "Фонарь: вкл" else "Фонарь"
        }
        binding.btnCameraSettings.setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }
        binding.btnPermission.setOnClickListener {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }

        if (!hasCameraPermission()) {
            binding.permissionBox.visibility = View.VISIBLE
            binding.tvStatus.text = "Нет доступа к камере"
        } else {
            binding.permissionBox.visibility = View.GONE
            startCamera()
        }
    }

    override fun onResume() {
        super.onResume()
        mainHandler.post(hudRunnable)
        if (!hasCameraPermission()) return
        val fresh = TrackerSettings.load(this)
        val softChanged = fresh.copy(
            resolutionWidth = settings.resolutionWidth, numHands = settings.numHands,
            minHandDetectionConfidence = settings.minHandDetectionConfidence,
            minHandPresenceConfidence = settings.minHandPresenceConfidence,
            minTrackingConfidence = settings.minTrackingConfidence,
            delegate = settings.delegate,
        ) != settings
        settings = fresh
        binding.overlay.settings = settings
        binding.overlay.mirrorX = lensFacing == CameraSelector.LENS_FACING_FRONT && settings.mirrorFrontCamera
        if (landmarker == null || camera == null) {
            if (binding.permissionBox.visibility != View.VISIBLE) startCamera()
        } else if (settings.hardwareKey() != appliedHardwareKey) {
            // Resolution / hands / confidences / delegate changed in Settings -> rebind + recreate.
            startCamera()
        } else if (softChanged) {
            // Smoothing / prediction / hold / visibility changed: overlay reads settings live.
        }
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(hudRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        landmarker?.close()
        landmarker = null
        analysisExecutor.shutdown()
        cameraProvider?.unbindAll()
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                binding.permissionBox.visibility = View.GONE
                startCamera()
            } else {
                binding.permissionBox.visibility = View.VISIBLE
            }
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                bindCamera()
            } catch (e: Exception) {
                Log.e(TAG, "CameraProvider failed", e)
                binding.tvStatus.text = "Камера недоступна: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        // (Re)create the landmarker only when its hardware-facing settings changed.
        val key = settings.hardwareKey()
        if (landmarker == null || key != appliedHardwareKey) {
            landmarker?.close()
            appliedHardwareKey = key
            landmarker = HandLandmarkerHelper(
                context = this,
                settings = settings,
                onResult = { hands ->
                    mainHandler.post { binding.overlay.setHands(hands) }
                },
                onError = { msg ->
                    mainHandler.post { binding.tvStatus.text = msg }
                },
            )
        }
        binding.overlay.clear()
        binding.overlay.mirrorX =
            lensFacing == CameraSelector.LENS_FACING_FRONT && settings.mirrorFrontCamera

        val preview = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build()
            .also { it.surfaceProvider = binding.previewView.surfaceProvider }

        val analysisSize = Size(settings.resolutionWidth, settings.resolutionWidth * 3 / 4)
        @Suppress("DEPRECATION")
        val analysis = ImageAnalysis.Builder()
            .setTargetResolution(analysisSize)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
            .also { it.setAnalyzer(analysisExecutor, analyzer) }

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        try {
            camera = provider.bindToLifecycle(this, selector, preview, analysis)
            binding.tvStatus.text = "Покажите руку в кадр"
        } catch (e: Exception) {
            Log.e(TAG, "bind failed, lens=$lensFacing", e)
            // Front camera missing (rare): fall back to whichever camera exists.
            if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                lensFacing = CameraSelector.LENS_FACING_BACK
                bindCamera()
            } else {
                binding.tvStatus.text = "Не удалось открыть камеру: ${e.message}"
            }
        }
    }

    private val analyzer = ImageAnalysis.Analyzer { imageProxy ->
        cameraFrames.incrementAndGet()
        val lm = landmarker
        // THE perf gate: while an inference is running we close the frame
        // immediately and spend ZERO cpu on it. No queue, no lag buildup.
        if (lm == null || lm.isBusy) {
            imageProxy.close()
            return@Analyzer
        }
        try {
            val bitmap = yuvToUprightBitmap(imageProxy) ?: run { imageProxy.close(); return@Analyzer }
            val submitted = lm.detectAsync(bitmap)
            if (submitted) {
                inferredFrames.incrementAndGet()
                binding.overlay.imageWidth = bitmap.width
                binding.overlay.imageHeight = bitmap.height
                // Bitmap ownership: MediaPipe copies it synchronously inside
                // detectAsync's BitmapImageBuilder; recycling on the callback
                // would be possible but keeping it simple/leak-free here means
                // letting GC collect it. One frame in flight = bounded garbage.
            }
            imageProxy.close()
        } catch (e: Exception) {
            Log.e(TAG, "analyzer error", e)
            try { imageProxy.close() } catch (_: Exception) {}
        }
    }

    /**
     * YUV_420_888 -> NV21 -> Bitmap -> rotate to upright (and nothing else).
     * No mirroring here: mirroring is applied in the overlay (x -> 1-x),
     * which also keeps handedness labels correct.
     */
    private fun yuvToUprightBitmap(image: ImageProxy): Bitmap? {
        val planes = image.planes
        if (planes.size < 3) return null
        val w = image.width
        val h = image.height
        val nv21 = getNv21Buffer(w, h)
        var offset = 0
        // Y plane
        val yPlane = planes[0]
        val yRow = yPlane.buffer
        val yStride = yPlane.rowStride
        for (row in 0 until h) {
            yRow.position(row * yStride)
            yRow.get(nv21, offset, w)
            offset += w
        }
        // Interleaved VU (NV21 order)
        val uPlane = planes[1]
        val vPlane = planes[2]
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        for (row in 0 until ch) {
            val uRowBase = row * uPlane.rowStride
            val vRowBase = row * vPlane.rowStride
            for (col in 0 until cw) {
                vBuf.position(vRowBase + col * vPlane.pixelStride)
                nv21[offset++] = vBuf.get()
                uBuf.position(uRowBase + col * uPlane.pixelStride)
                nv21[offset++] = uBuf.get()
            }
        }
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = BitmapFactory.decodeByteArray(nv21, 0, offset, opts) ?: return null

        val rotation = when (image.imageInfo.rotationDegrees) {
            90 -> 90f
            180 -> 180f
            270 -> 270f
            else -> if (binding.previewView.display?.rotation == Surface.ROTATION_90) 90f else 0f
        }
        if (rotation == 0f) return decoded
        val matrix = Matrix().apply { postRotate(rotation) }
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            .also { if (it !== decoded) decoded.recycle() }
    }

    private var nv21Buffer: ByteArray? = null
    private var nv21W = 0
    private var nv21H = 0

    private fun getNv21Buffer(w: Int, h: Int): ByteArray {
        val need = w * h * 3 / 2 + 2
        val cur = nv21Buffer
        if (cur == null || nv21W != w || nv21H != h || cur.size < need) {
            nv21Buffer = ByteArray(need)
            nv21W = w; nv21H = h
        }
        return nv21Buffer!!
    }

    companion object {
        private const val TAG = "CameraActivity"
        private const val REQ_CAMERA = 1002
    }
}
