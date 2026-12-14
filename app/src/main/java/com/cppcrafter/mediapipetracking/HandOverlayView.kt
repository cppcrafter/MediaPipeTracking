package com.cppcrafter.mediapipetracking

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the 21-point hand skeleton every vsync (Choreographer), interpolating
 * between detections:
 *  - adaptive (OneEuro-style) smoothing: still hand -> strong smoothing,
 *    fast hand -> almost no smoothing, so there is no lag where it matters;
 *  - velocity prediction: extrapolates the pose toward "now" so rendering
 *    never waits for the next inference;
 *  - hold: the last pose stays (fading) for TrackerSettings.holdMs after a
 *    detection drop-out instead of blinking out.
 */
class HandOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    data class Hand(val points: List<Pair<Float, Float>>, val label: String = "")

    var settings: TrackerSettings = TrackerSettings()
    var mirrorX: Boolean = true

    /** Size of the (upright) bitmap handed to MediaPipe; landmarks are normalized to it. */
    var imageWidth: Int = 480
    var imageHeight: Int = 640

    private var smoothed: MutableList<List<Pair<Float, Float>>> = mutableListOf()
    private var velocity: MutableList<List<Pair<Float, Float>>> = mutableListOf() // normalized units per ms
    private var labels: List<String> = emptyList()
    private var lastSeenMs: Long = 0L
    private var lastUpdateMs: Long = 0L

    val hasFreshHand: Boolean
        get() = smoothed.isNotEmpty() && (SystemClock.uptimeMillis() - lastSeenMs) <= settings.holdMs

    val visibleHandCount: Int get() = if (hasFreshHand) smoothed.size else 0

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        strokeWidth = 5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FB923C")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            invalidate()
            if (isAttachedToWindow) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        super.onDetachedFromWindow()
    }

    /** Called (main thread) for every inference result. [hands] points are normalized 0..1. */
    fun setHands(rawHands: List<Hand>) {
        val now = SystemClock.uptimeMillis()
        val dt = max(1L, now - lastUpdateMs).toFloat()
        lastUpdateMs = now

        if (rawHands.isEmpty()) {
            // Keep smoothed/velocity for the hold window: no blink on a 1-frame dropout.
            return
        }
        lastSeenMs = now
        labels = rawHands.map { it.label }

        val newSmoothed = mutableListOf<List<Pair<Float, Float>>>()
        val newVelocity = mutableListOf<List<Pair<Float, Float>>>()

        rawHands.forEachIndexed { hi, hand ->
            val prev = smoothed.getOrNull(hi)
            val prevVel = velocity.getOrNull(hi)
            val pts = hand.points
            if (prev == null || prev.size != pts.size) {
                newSmoothed += pts.map { it }
                newVelocity += List(pts.size) { 0f to 0f }
                return@forEachIndexed
            }
            // Avg displacement vs the smoothed pose: fast motion -> trust the raw point.
            var disp = 0f
            for (i in pts.indices) disp += abs(pts[i].first - prev[i].first) + abs(pts[i].second - prev[i].second)
            disp /= pts.size.coerceAtLeast(1)
            val fastBoost = min(1f, disp * 26f)                 // 0 when still, 1 when moving fast
            val alpha = (1f - settings.smoothing) + settings.smoothing * fastBoost
            val a = alpha.coerceIn(0.05f, 1f)

            val out = ArrayList<Pair<Float, Float>>(pts.size)
            val vel = ArrayList<Pair<Float, Float>>(pts.size)
            for (i in pts.indices) {
                val sx = prev[i].first + (pts[i].first - prev[i].first) * a
                val sy = prev[i].second + (pts[i].second - prev[i].second) * a
                out += sx to sy
                val rvx = (pts[i].first - prev[i].first) / dt
                val rvy = (pts[i].second - prev[i].second) / dt
                val ovx = prevVel?.getOrNull(i)?.first ?: 0f
                val ovy = prevVel?.getOrNull(i)?.second ?: 0f
                vel += (ovx * 0.65f + rvx * 0.35f) to (ovy * 0.65f + rvy * 0.35f)
            }
            newSmoothed += out
            newVelocity += vel
        }
        smoothed = newSmoothed
        velocity = newVelocity
    }

    fun clear() {
        smoothed = mutableListOf()
        velocity = mutableListOf()
        labels = emptyList()
        lastSeenMs = 0L
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (smoothed.isEmpty() || width == 0 || height == 0) return
        val now = SystemClock.uptimeMillis()
        val sinceSeen = now - lastSeenMs
        if (sinceSeen > settings.holdMs) return

        // Fade out while held (hand lost but still inside the hold window).
        val fade = when {
            sinceSeen <= 80L -> 1f
            settings.holdMs <= 80 -> 0.6f
            else -> (1f - (sinceSeen - 80L).toFloat() / (settings.holdMs - 80L).coerceAtLeast(1L) * 0.55f)
                .coerceIn(0.35f, 1f)
        }
        val sinceUpdate = (now - lastUpdateMs).coerceAtLeast(0L).toFloat()

        // FILL_CENTER mapping from image space to view space (same as PreviewView default).
        val iw = imageWidth.toFloat().coerceAtLeast(1f)
        val ih = imageHeight.toFloat().coerceAtLeast(1f)
        val scale = max(width / iw, height / ih)
        val ox = (width - iw * scale) / 2f
        val oy = (height - ih * scale) / 2f
        val jointR = (6f * scale * 0.28f).coerceIn(4f, 10f)
        val tipR = jointR * 1.45f

        linePaint.alpha = (255 * fade).toInt()
        jointPaint.alpha = (255 * fade).toInt()
        tipPaint.alpha = (255 * fade).toInt()
        textPaint.alpha = (255 * fade).toInt()
        linePaint.strokeWidth = max(3f, jointR * 0.85f)

        smoothed.forEachIndexed { hi, pts ->
            val vel = velocity.getOrNull(hi)
            val px = FloatArray(pts.size)
            val py = FloatArray(pts.size)
            for (i in pts.indices) {
                var x = pts[i].first
                var y = pts[i].second
                if (vel != null && settings.prediction > 0f) {
                    var dx = vel[i].first * sinceUpdate * settings.prediction
                    var dy = vel[i].second * sinceUpdate * settings.prediction
                    val mag = hypot(dx, dy)
                    val cap = 0.055f // normalized units; prevents prediction overshoot
                    if (mag > cap && mag > 0f) { dx *= cap / mag; dy *= cap / mag }
                    x += dx; y += dy
                }
                if (mirrorX) x = 1f - x
                px[i] = ox + x * iw * scale
                py[i] = oy + y * ih * scale
            }
            if (settings.showConnections) {
                for ((a, b) in CONNECTIONS) {
                    if (a < pts.size && b < pts.size) canvas.drawLine(px[a], py[a], px[b], py[b], linePaint)
                }
            }
            if (settings.showPoints) {
                for (i in pts.indices) {
                    val isTip = i in TIPS
                    canvas.drawCircle(px[i], py[i], if (isTip) tipR else jointR, if (isTip) tipPaint else jointPaint)
                }
            }
            if (settings.showHandedness) {
                val label = labels.getOrNull(hi).orEmpty()
                if (label.isNotEmpty() && pts.isNotEmpty()) {
                    canvas.drawText(label, px[0] + 14f, py[0] - 14f, textPaint)
                }
            }
        }
    }

    companion object {
        // 21-point hand topology (MediaPipe HandLandmarker).
        private val CONNECTIONS = listOf(
            0 to 1, 1 to 2, 2 to 3, 3 to 4,          // thumb
            0 to 5, 5 to 6, 6 to 7, 7 to 8,          // index
            5 to 9, 9 to 10, 10 to 11, 11 to 12,     // middle
            9 to 13, 13 to 14, 14 to 15, 15 to 16,   // ring
            13 to 17, 17 to 18, 18 to 19, 19 to 20,  // pinky
            0 to 17,                                  // palm
        )
        private val TIPS = setOf(4, 8, 12, 16, 20)
    }
}
