package com.cppcrafter.mediapipetracking

import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial

/**
 * Material tracking settings. Every change is saved instantly;
 * CameraActivity re-reads on resume (hardware settings rebind the camera
 * and recreate the landmarker, soft settings apply live).
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var current: TrackerSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = TrackerSettings.load(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        val screen = ScrollView(this).apply { addView(root) }
        setContentView(screen)

        val toolbar = com.google.android.material.appbar.MaterialToolbar(this).apply {
            title = "Настройки трекинга"
            setNavigationIcon(android.R.drawable.ic_menu_revert)
            setTitleTextColor(ContextCompat.getColor(context, android.R.color.white))
            setBackgroundColor(ContextCompat.getColor(context, R.color.ic_launcher_background))
            setNavigationOnClickListener { finish() }
        }
        // Put toolbar above the scroll area.
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(toolbar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(screen, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(page)

        // ---------- Quality / hardware ----------
        val quality = section(root, "Качество и скорость",
            "320 px — максимум FPS на слабом телефоне. GPU быстрее на новых, на старых GPU иногда стабильнее CPU.")

        chipGroup(quality, "Разрешение анализа", listOf(
            "320 px · быстро", "480 px · баланс", "640 px · качественно"
        ), selectedIndex = listOf(320, 480, 640).indexOf(current.resolutionWidth).coerceAtLeast(0)) { idx ->
            current = current.copy(resolutionWidth = listOf(320, 480, 640)[idx]); save()
        }
        chipGroup(quality, "Количество рук", listOf("1 рука", "2 руки"),
            selectedIndex = (current.numHands - 1).coerceIn(0, 1)) { idx ->
            current = current.copy(numHands = idx + 1); save()
        }
        chipGroup(quality, "Ускоритель (delegate)", listOf("GPU", "CPU"),
            selectedIndex = if (current.delegate == "CPU") 1 else 0) { idx ->
            current = current.copy(delegate = if (idx == 1) "CPU" else "GPU"); save()
        }

        // ---------- Confidences ----------
        val conf = section(root, "Пороги уверенности MediaPipe",
            "Ниже пороги — рука реже теряется, но возможны ложные срабатывания. Выше — чище, но рука может пропадать на краю кадра.")
        slider(conf, "Обнаружение руки", current.minHandDetectionConfidence, 0.1f, 0.9f, 0.05f) { v ->
            current = current.copy(minHandDetectionConfidence = v); save(); TrackerSettings.pct(v)
        }
        slider(conf, "Присутствие руки", current.minHandPresenceConfidence, 0.1f, 0.9f, 0.05f) { v ->
            current = current.copy(minHandPresenceConfidence = v); save(); TrackerSettings.pct(v)
        }
        slider(conf, "Трекинг (удержание)", current.minTrackingConfidence, 0.1f, 0.9f, 0.05f) { v ->
            current = current.copy(minTrackingConfidence = v); save(); TrackerSettings.pct(v)
        }

        // ---------- Smoothness ----------
        val smooth = section(root, "Плавность и отзывчивость",
            "Сглаживание адаптивное: неподвижная рука сглаживается сильно, быстрая — почти без задержки.")
        slider(smooth, "Сглаживание", current.smoothing, 0f, 0.95f, 0.05f) { v ->
            current = current.copy(smoothing = v); save(); "${(v * 100).toInt()}%"
        }
        slider(smooth, "Предсказание движения", current.prediction, 0f, 1f, 0.05f) { v ->
            current = current.copy(prediction = v); save(); "${(v * 100).toInt()}%"
        }
        slider(smooth, "Удержание руки при потере, мс",
            current.holdMs / 1000f, 0f, 1.2f, 0.05f) { v ->
            current = current.copy(holdMs = (v * 1000).toInt()); save(); "${(v * 1000).toInt()} мс"
        }

        // ---------- Display ----------
        val disp = section(root, "Отображение")
        switch(disp, "Отражение для фронтальной камеры", current.mirrorFrontCamera) { v ->
            current = current.copy(mirrorFrontCamera = v); save()
        }
        switch(disp, "Линии скелета", current.showConnections) { v ->
            current = current.copy(showConnections = v); save()
        }
        switch(disp, "Точки суставов", current.showPoints) { v ->
            current = current.copy(showPoints = v); save()
        }
        switch(disp, "Подпись руки (Left/Right)", current.showHandedness) { v ->
            current = current.copy(showHandedness = v); save()
        }

        // ---------- Reset ----------
        MaterialButton(this).apply {
            text = "Сбросить всё к значениям по умолчанию"
            setOnClickListener {
                current = TrackerSettings()
                TrackerSettings.save(this@SettingsActivity, current)
                recreate()
            }
        }.also {
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(8)
            root.addView(it, lp)
        }

        TextView(this).apply {
            text = "Совет для слабого телефона: 320 px + 1 рука. Если рука теряется — снизьте пороги до 0.3–0.4 и поднимите удержание до 500–700 мс."
            textSize = 13f
            setPadding(0, dp(12), 0, 0)
        }.also { root.addView(it) }
    }

    private fun save() = TrackerSettings.save(this, current)

    private fun section(parent: LinearLayout, title: String, subtitle: String? = null): LinearLayout {
        val card = MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = dp(2).toFloat()
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        TextView(this).apply {
            text = title; textSize = 17f; typeface = Typeface.DEFAULT_BOLD
        }.also { body.addView(it) }
        if (subtitle != null) {
            TextView(this).apply {
                text = subtitle; textSize = 13f; setPadding(0, dp(4), 0, dp(8))
            }.also { body.addView(it) }
        }
        card.addView(body)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        parent.addView(card, lp)
        return body
    }

    private fun chipGroup(
        parent: LinearLayout, label: String, options: List<String>,
        selectedIndex: Int, onPick: (Int) -> Unit,
    ) {
        TextView(this).apply { text = label; textSize = 15f; setPadding(0, dp(10), 0, dp(6)) }
            .also { parent.addView(it) }
        val group = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        options.forEachIndexed { i, text ->
            Chip(this).apply {
                this.text = text
                isCheckable = true
                if (i == selectedIndex) isChecked = true
                setOnClickListener { onPick(i) }
                group.addView(this)
            }
        }
        parent.addView(group)
    }

    private fun slider(
        parent: LinearLayout, label: String, value: Float,
        from: Float, to: Float, step: Float, onChanged: (Float) -> String,
    ) {
        val valueLabel = TextView(this).apply { textSize = 14f; typeface = Typeface.DEFAULT_BOLD }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        TextView(this).apply {
            text = label; textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }.also { header.addView(it) }
        header.addView(valueLabel)
        parent.addView(header)

        Slider(this).apply {
            valueFrom = from; valueTo = to; stepSize = step
            this.value = value.coerceIn(from, to)
            valueLabel.text = onChanged(this.value) // format only; also persists the same value
            addOnChangeListener { _, v, fromUser ->
                valueLabel.text = onChanged(v)
                if (!fromUser) return@addOnChangeListener
            }
        }.also { parent.addView(it) }
    }

    private fun switch(
        parent: LinearLayout, label: String, initial: Boolean, onChanged: (Boolean) -> Unit,
    ) {
        SwitchMaterial(this).apply {
            text = label
            textSize = 15f
            isChecked = initial
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, v -> onChanged(v) }
        }.also { parent.addView(it) }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
