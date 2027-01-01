package com.gptvaulthub.app

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.random.Random

object VaultHumanGuard {

    private const val TIMEOUT_SECONDS = 45

    private val counter = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var dialogOpen = false

    fun requestApproval(
        activity: AppCompatActivity,
        palette: ThemeManager.Palette,
        sourceLabel: String,
        targetSummary: String,
        promptPreview: String,
        onApprove: () -> Unit,
        onReject: () -> Unit
    ) {
        mainHandler.post {
            // Satu dialog saja: permintaan yang menumpuk langsung ditolak.
            if (activity.isFinishing || activity.isDestroyed || dialogOpen) {
                onReject()
                return@post
            }
            dialogOpen = true

            var settled = false
            var locked = false
            var dialog: AlertDialog? = null
            var ticker: Runnable? = null
            var observer: DefaultLifecycleObserver? = null

            fun dp(value: Int): Int = ThemeManager.dp(activity, value)

            fun settle(approved: Boolean) {
                if (settled) return
                settled = true
                dialogOpen = false
                ticker?.let { mainHandler.removeCallbacks(it) }
                observer?.let { activity.lifecycle.removeObserver(it) }
                runCatching { dialog?.dismiss() }
                if (approved) onApprove() else onReject()
            }

            fun box(fill: Int, stroke: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
                setColor(fill)
                setStroke(dp(1), stroke)
                cornerRadius = dp(radius).toFloat()
            }

            fun label(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
                TextView(activity).apply {
                    text = value
                    textSize = size
                    setTextColor(color)
                    if (bold) setTypeface(typeface, Typeface.BOLD)
                    setPadding(0, dp(3), 0, dp(3))
                }

            fun button(value: String, fill: Int, textColor: Int, stroke: Int): Button =
                Button(activity).apply {
                    text = value
                    isAllCaps = false
                    textSize = 14f
                    setTextColor(textColor)
                    setTypeface(typeface, Typeface.BOLD)
                    background = box(fill, stroke, 14)
                }

            fun spaced(height: Int = -2, weight: Float = 0f, width: Int = -1) =
                LinearLayout.LayoutParams(width, height, weight).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }

            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(16), dp(18), dp(14))
                background = box(palette.card, palette.accent, 22)
            }

            val preview = promptPreview.trim().replace(Regex("\\s+"), " ")
            val shortPreview = when {
                preview.isEmpty() -> "(Prompt kosong)"
                preview.length > 220 -> preview.take(220).trimEnd() + "…"
                else -> preview
            }

            root.addView(label("🛡️ Konfirmasi Manusia", 16f, palette.textPrimary, true))
            root.addView(label("Sumber: $sourceLabel", 12f, palette.textSecondary))
            root.addView(label("Target: $targetSummary", 12f, palette.success, true))
            root.addView(label(shortPreview, 12f, palette.textPrimary).apply {
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = box(palette.surface, palette.border, 12)
            }, spaced())

            val instruction = label("", 13f, palette.textPrimary, true).apply { gravity = Gravity.CENTER }
            root.addView(instruction, spaced())

            fun fail() {
                if (locked || settled) return
                locked = true
                instruction.text = "❌ Salah. Permintaan dibatalkan."
                instruction.setTextColor(palette.danger)
                mainHandler.postDelayed({ settle(false) }, 500L)
            }

            fun choices(values: List<Int>, answer: Int) {
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                values.forEach { value ->
                    val choice = button(value.toString(), palette.accentSoft, palette.textPrimary, palette.border)
                    choice.setOnClickListener {
                        if (!locked) {
                            if (value == answer) settle(true) else fail()
                        }
                    }
                    row.addView(choice, spaced(dp(46), 1f, 0))
                }
                root.addView(row)
            }

            when (counter.getAndIncrement().mod(3)) {
                0 -> {
                    val goal = Random.nextInt(55, 91)
                    instruction.text = "Geser slider ke angka $goal, lalu tekan Izinkan"
                    val current = label("Posisi: 0", 12f, palette.textSecondary).apply { gravity = Gravity.CENTER }
                    val slider = SeekBar(activity).apply { max = 100 }
                    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                            current.text = "Posisi: $progress"
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                    })
                    val allow = button("Izinkan", palette.accentSoft, palette.textPrimary, palette.accent)
                    allow.setOnClickListener {
                        if (abs(slider.progress - goal) <= 3) {
                            settle(true)
                        } else {
                            current.text = "Belum pas (posisi ${slider.progress}, target $goal)"
                        }
                    }
                    root.addView(current)
                    root.addView(slider, spaced(dp(44)))
                    root.addView(allow, spaced(dp(44)))
                }
                1 -> {
                    val a = Random.nextInt(3, 13)
                    val b = Random.nextInt(2, 12)
                    val answer = a + b
                    instruction.text = "Hitung: $a + $b = ?"
                    choices(listOf(answer, answer + Random.nextInt(1, 4), answer - Random.nextInt(1, 4)).shuffled(), answer)
                }
                else -> {
                    val values = (100..999).shuffled().take(3)
                    val answer = values.random()
                    instruction.text = "Ketuk angka target: $answer"
                    choices(values, answer)
                }
            }

            val countdown = label("", 11f, palette.textSecondary).apply { gravity = Gravity.CENTER }
            root.addView(countdown)

            val cancel = button("Batal (0 token terpakai)", palette.dangerBg, palette.danger, palette.danger)
            cancel.setOnClickListener { settle(false) }
            root.addView(cancel, spaced(dp(44)))

            val scroll = ScrollView(activity).apply {
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(root)
            }

            val created = AlertDialog.Builder(activity).setView(scroll).setCancelable(true).create()
            dialog = created
            created.setOnDismissListener { settle(false) }

            var remaining = TIMEOUT_SECONDS
            val tick = object : Runnable {
                override fun run() {
                    if (settled) return
                    if (remaining <= 0) {
                        settle(false)
                        return
                    }
                    countdown.text = "Otomatis batal dalam $remaining detik"
                    remaining--
                    mainHandler.postDelayed(this, 1000L)
                }
            }
            ticker = tick

            val watcher = object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    settle(false)
                }
            }
            observer = watcher
            activity.lifecycle.addObserver(watcher)

            try {
                created.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                created.show()
                tick.run()
            } catch (_: RuntimeException) {
                settle(false)
            }
        }
    }
}
