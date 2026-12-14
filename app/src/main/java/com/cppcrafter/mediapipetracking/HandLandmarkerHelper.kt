package com.cppcrafter.mediapipetracking

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Thin wrapper over MediaPipe HandLandmarker (LIVE_STREAM).
 *
 * Perf rules (this is what keeps it fast even on a weak phone):
 *  - at most ONE inference in flight: if a result has not come back yet,
 *    the caller skips the frame instead of queueing work. Queueing is what
 *    creates the classic "tracking lags 2 seconds behind the hand" bug.
 *  - strictly increasing timestamps (MediaPipe throws otherwise).
 */
class HandLandmarkerHelper(
    context: Context,
    settings: TrackerSettings,
    private val onResult: (hands: List<HandOverlayView.Hand>) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var landmarker: HandLandmarker? = null
    private val busy = AtomicBoolean(false)
    private val lastTimestampMs = AtomicLong(0L)

    /** Submit time of the in-flight frame, for inference-time stats. */
    @Volatile private var inFlightSinceMs: Long = 0L
    @Volatile var lastInferenceMs: Long = 0L

    val isBusy: Boolean get() = busy.get()

    init {
        landmarker = try {
            create(context, settings, delegate = settings.delegate)
        } catch (e: Exception) {
            // GPU delegate crashes/hangs on some old GPUs: retry once on CPU.
            Log.w(TAG, "Landmarker with ${settings.delegate} failed, falling back to CPU", e)
            try {
                create(context, settings, delegate = "CPU")
            } catch (e2: Exception) {
                Log.e(TAG, "Landmarker creation failed even on CPU", e2)
                onError("Не удалось запустить MediaPipe: ${e2.message}")
                null
            }
        }
    }

    private fun create(context: Context, s: TrackerSettings, delegate: String): HandLandmarker {
        val base = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET)
            .setDelegate(if (delegate == "GPU") Delegate.GPU else Delegate.CPU)
            .build()
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(s.numHands)
            .setMinHandDetectionConfidence(s.minHandDetectionConfidence)
            .setMinHandPresenceConfidence(s.minHandPresenceConfidence)
            .setMinTrackingConfidence(s.minTrackingConfidence)
            .setResultListener { result, _ ->
                val finishedAt = SystemClock.uptimeMillis()
                if (inFlightSinceMs > 0) lastInferenceMs = finishedAt - inFlightSinceMs
                busy.set(false)
                val hands = result.landmarks().mapIndexed { hi, lm ->
                    val label = result.handedness().getOrNull(hi)?.firstOrNull()?.categoryName().orEmpty()
                    HandOverlayView.Hand(
                        points = lm.map { it.x() to it.y() },
                        label = label,
                    )
                }
                onResult(hands)
            }
            .setErrorListener { error ->
                busy.set(false)
                Log.e(TAG, "HandLandmarker error", error)
                onError("MediaPipe: ${error.message}")
            }
            .build()
        return HandLandmarker.createFromOptions(context, options)
    }

    /**
     * Fire-and-forget. Returns false when the frame was dropped because an
     * inference is already running (caller should close/recycle nothing —
     * the bitmap is only created after this gate passes).
     */
    fun detectAsync(bitmap: Bitmap): Boolean {
        val lm = landmarker ?: return false
        if (!busy.compareAndSet(false, true)) return false
        return try {
            val now = SystemClock.uptimeMillis()
            var ts = now
            var prev = lastTimestampMs.get()
            while (ts <= prev) { // strictly increasing, cheap; SystemClock is already monotonic
                ts = prev + 1
                if (lastTimestampMs.compareAndSet(prev, ts)) break
                prev = lastTimestampMs.get()
            }
            lastTimestampMs.set(ts)
            inFlightSinceMs = now
            val mpImage = BitmapImageBuilder(bitmap).build()
            lm.detectAsync(mpImage, ts)
            true
        } catch (e: Exception) {
            busy.set(false)
            Log.e(TAG, "detectAsync failed", e)
            onError("Ошибка инференса: ${e.message}")
            false
        }
    }

    fun close() {
        try { landmarker?.close() } catch (_: Exception) {}
        landmarker = null
        busy.set(false)
    }

    companion object {
        private const val TAG = "HandLandmarkerHelper"
        const val MODEL_ASSET = "hand_landmarker.task"
    }
}
