package com.cppcrafter.mediapipetracking

import android.content.Context

/**
 * All tracking tunables, persisted in SharedPreferences.
 * Changing any of these is picked up by CameraActivity.onResume().
 */
data class TrackerSettings(
    /** Long-ish analysis width in px: 320 (fastest) / 480 / 640 (quality). */
    val resolutionWidth: Int = 480,
    val numHands: Int = 1,
    /** MediaPipe confidences 0.1..0.9 */
    val minHandDetectionConfidence: Float = 0.5f,
    val minHandPresenceConfidence: Float = 0.5f,
    val minTrackingConfidence: Float = 0.5f,
    /** 0 = no smoothing (raw, jittery), 0.95 = very smooth (laggy on fast moves; adaptive logic compensates) */
    val smoothing: Float = 0.65f,
    /** Velocity extrapolation strength 0..1 applied between detections. */
    val prediction: Float = 0.55f,
    /** How long the last pose stays visible after the hand is (briefly) lost, ms. */
    val holdMs: Int = 350,
    /** "GPU" or "CPU" delegate for the HandLandmarker graph. */
    val delegate: String = "GPU",
    /** Flip x for the front camera so landmarks match the mirrored preview. */
    val mirrorFrontCamera: Boolean = true,
    val showConnections: Boolean = true,
    val showPoints: Boolean = true,
    val showHandedness: Boolean = true,
) {
    /** Any change here forces CameraActivity to rebind camera + recreate the landmarker. */
    fun hardwareKey(): String =
        "$resolutionWidth|$numHands|$minHandDetectionConfidence|$minHandPresenceConfidence|$minTrackingConfidence|$delegate"

    fun summary(): String =
        "Разрешение анализа: ${resolutionWidth}px • Рук: $numHands • Delegate: $delegate\n" +
            "Пороги: обнаружение ${pct(minHandDetectionConfidence)} / присутствие ${pct(minHandPresenceConfidence)} / трекинг ${pct(minTrackingConfidence)}\n" +
            "Сглаживание: ${(smoothing * 100).toInt()}% • Предсказание: ${(prediction * 100).toInt()}% • Удержание руки: ${holdMs} мс"

    companion object {
        fun pct(v: Float): String = "${(v * 100).toInt()}%"

        fun load(context: Context): TrackerSettings {
            val p = context.getSharedPreferences("tracking_settings", Context.MODE_PRIVATE)
            return TrackerSettings(
                resolutionWidth = p.getInt("resolutionWidth", 480),
                numHands = p.getInt("numHands", 1),
                minHandDetectionConfidence = p.getFloat("minDet", 0.5f),
                minHandPresenceConfidence = p.getFloat("minPres", 0.5f),
                minTrackingConfidence = p.getFloat("minTrack", 0.5f),
                smoothing = p.getFloat("smoothing", 0.65f),
                prediction = p.getFloat("prediction", 0.55f),
                holdMs = p.getInt("holdMs", 350),
                delegate = p.getString("delegate", "GPU") ?: "GPU",
                mirrorFrontCamera = p.getBoolean("mirror", true),
                showConnections = p.getBoolean("showConn", true),
                showPoints = p.getBoolean("showPoints", true),
                showHandedness = p.getBoolean("showHand", true),
            )
        }

        fun save(context: Context, s: TrackerSettings) {
            context.getSharedPreferences("tracking_settings", Context.MODE_PRIVATE).edit()
                .putInt("resolutionWidth", s.resolutionWidth)
                .putInt("numHands", s.numHands)
                .putFloat("minDet", s.minHandDetectionConfidence)
                .putFloat("minPres", s.minHandPresenceConfidence)
                .putFloat("minTrack", s.minTrackingConfidence)
                .putFloat("smoothing", s.smoothing)
                .putFloat("prediction", s.prediction)
                .putInt("holdMs", s.holdMs)
                .putString("delegate", s.delegate)
                .putBoolean("mirror", s.mirrorFrontCamera)
                .putBoolean("showConn", s.showConnections)
                .putBoolean("showPoints", s.showPoints)
                .putBoolean("showHand", s.showHandedness)
                .apply()
        }
    }
}
