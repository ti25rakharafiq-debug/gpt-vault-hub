package com.gptvaulthub.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class OctopusMascotOrbView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var cycle = 0f
    private var haloColor = Color.parseColor("#6366F1")
    private var discInner = Color.parseColor("#1E1B4B")
    private var discOuter = Color.parseColor("#050811")

    private var discShader: Shader? = null
    private val headShader = RadialGradient(
        46f, 30f, 52f,
        intArrayOf(Color.parseColor("#A78BFA"), Color.parseColor("#7C3AED"), Color.parseColor("#3B0764")),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP
    )
    private val eyeGlowShader = RadialGradient(
        0f, 0f, 13f,
        intArrayOf(Color.parseColor("#FF1E42"), Color.parseColor("#66FF1E42"), Color.TRANSPARENT),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP
    )

    // Tiap baris: x0, y0, x1, y1, x2, y2, x3, y3 (kurva kubik pada bidang 108x108)
    private val tentacles = arrayOf(
        floatArrayOf(33f, 62f, 24f, 68f, 10f, 76f, 16f, 58f),
        floatArrayOf(75f, 62f, 84f, 68f, 98f, 76f, 92f, 58f),
        floatArrayOf(41f, 68f, 36f, 80f, 20f, 92f, 23f, 76f),
        floatArrayOf(67f, 68f, 72f, 80f, 88f, 92f, 85f, 76f),
        floatArrayOf(50f, 70f, 51f, 84f, 42f, 100f, 37f, 86f),
        floatArrayOf(58f, 70f, 57f, 84f, 66f, 100f, 71f, 86f)
    )
    private val tentacleColors = intArrayOf(
        Color.parseColor("#6D28D9"), Color.parseColor("#6D28D9"),
        Color.parseColor("#7C3AED"), Color.parseColor("#7C3AED"),
        Color.parseColor("#8B5CF6"), Color.parseColor("#8B5CF6")
    )

    // Satu siklus 3,5 detik; kedip terjadi sekali di ujung siklus
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3500L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            cycle = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        contentDescription = "Maskot Gurita GPT Vault Hub"
    }

    fun setPalette(palette: ThemeManager.Palette) {
        haloColor = palette.accent
        discInner = Color.parseColor(if (palette.isDark) "#1E1B4B" else "#312E81")
        discOuter = Color.parseColor(if (palette.isDark) "#050811" else "#0F172A")
        discShader = null
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            if (animator.isPaused) animator.resume()
        } else if (animator.isStarted) {
            animator.pause()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return

        val angle = cycle * (2f * PI.toFloat())
        val pulse = 0.5f + 0.5f * sin(angle * 3f)
        val bob = sin(angle * 2f) * 2.2f

        canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        canvas.scale(size / 108f, size / 108f)

        drawDisc(canvas, pulse)

        canvas.save()
        canvas.translate(0f, bob)
        drawTentacles(canvas, angle)
        drawHead(canvas)
        drawFace(canvas, pulse)
        canvas.restore()

        canvas.restore()
    }

    private fun drawDisc(canvas: Canvas, pulse: Float) {
        val shader = discShader ?: RadialGradient(
            54f, 44f, 66f, discInner, discOuter, Shader.TileMode.CLAMP
        ).also { discShader = it }

        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = shader
        canvas.drawCircle(54f, 54f, 52f, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f
        paint.color = haloColor
        paint.alpha = (120 + 110 * pulse).toInt()
        canvas.drawCircle(54f, 54f, 50f, paint)
        paint.strokeWidth = 1f
        paint.color = Color.parseColor("#EF4444")
        paint.alpha = 100
        canvas.drawCircle(54f, 54f, 47f, paint)
        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    private fun drawTentacles(canvas: Canvas, angle: Float) {
        paint.style = Paint.Style.FILL
        tentacles.forEachIndexed { index, p ->
            val wave = sin(angle * 2f + index * 1.1f) * 3.5f
            val x2 = p[4] + wave
            val y2 = p[5] - wave * 0.5f
            val x3 = p[6] + wave * 0.8f
            val y3 = p[7] + wave * 0.6f
            paint.color = tentacleColors[index]
            for (step in 0..18) {
                val t = step / 18f
                val x = cubic(p[0], p[2], x2, x3, t)
                val y = cubic(p[1], p[3], y2, y3, t)
                canvas.drawCircle(x, y, 5.2f - 3f * t, paint)
            }
            paint.color = Color.parseColor(if (index % 2 == 0) "#C084FC" else "#FDA4AF")
            canvas.drawCircle(cubic(p[0], p[2], x2, x3, 0.45f), cubic(p[1], p[3], y2, y3, 0.45f), 1.7f, paint)
            canvas.drawCircle(cubic(p[0], p[2], x2, x3, 0.68f), cubic(p[1], p[3], y2, y3, 0.68f), 1.3f, paint)
        }
    }

    private fun cubic(a: Float, b: Float, c: Float, d: Float, t: Float): Float {
        val u = 1f - t
        return u * u * u * a + 3f * u * u * t * b + 3f * u * t * t * c + t * t * t * d
    }

    private fun drawHead(canvas: Canvas) {
        path.reset()
        path.moveTo(25f, 47f)
        path.cubicTo(25f, 26f, 38f, 15f, 54f, 15f)
        path.cubicTo(70f, 15f, 83f, 26f, 83f, 47f)
        path.cubicTo(83f, 64f, 71f, 73f, 54f, 73f)
        path.cubicTo(37f, 73f, 25f, 64f, 25f, 47f)
        path.close()
        paint.color = Color.BLACK
        paint.shader = headShader
        canvas.drawPath(path, paint)
        paint.shader = null

        path.reset()
        path.moveTo(37f, 27f)
        path.cubicTo(41f, 20f, 50f, 18f, 57f, 19f)
        path.cubicTo(51f, 22f, 44f, 24f, 39f, 30f)
        path.cubicTo(37f, 32f, 35f, 30f, 37f, 27f)
        path.close()
        paint.color = Color.parseColor("#66FFFFFF")
        canvas.drawPath(path, paint)

        paint.color = Color.parseColor("#66F472B6")
        canvas.drawOval(28.5f, 52f, 37.5f, 58f, paint)
        canvas.drawOval(70.5f, 52f, 79.5f, 58f, paint)
    }

    private fun drawFace(canvas: Canvas, pulse: Float) {
        val blinkDistance = abs(cycle - 0.95f) / 0.03f
        val eyeOpen = if (blinkDistance < 1f) 0.08f + 0.92f * blinkDistance else 1f

        drawEye(canvas, 42f, 42.5f, pulse, eyeOpen)
        drawEye(canvas, 66f, 65.5f, pulse, eyeOpen)

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.parseColor("#1E0B3A")
        paint.strokeWidth = 2.4f
        canvas.drawLine(33f, 32f, 48f, 36f, paint)
        canvas.drawLine(75f, 32f, 60f, 36f, paint)

        path.reset()
        path.moveTo(45f, 58f)
        path.quadTo(54f, 66f, 63f, 58f)
        paint.strokeWidth = 2.2f
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL

        path.reset()
        path.moveTo(48f, 60.2f)
        path.lineTo(50f, 65f)
        path.lineTo(52f, 61.8f)
        path.close()
        path.moveTo(56f, 61.8f)
        path.lineTo(58f, 65f)
        path.lineTo(60f, 60.2f)
        path.close()
        paint.color = Color.WHITE
        canvas.drawPath(path, paint)
    }

    private fun drawEye(canvas: Canvas, x: Float, pupilX: Float, pulse: Float, eyeOpen: Float) {
        canvas.save()
        canvas.translate(x, 44f)
        canvas.scale(1f, eyeOpen)

        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.alpha = (110 + 120 * pulse).toInt()
        paint.shader = eyeGlowShader
        canvas.drawCircle(0f, 0f, 13f, paint)
        paint.shader = null

        paint.color = Color.parseColor("#FF1E42")
        canvas.drawOval(-7f, -8.5f, 7f, 8.5f, paint)
        paint.color = Color.parseColor("#450A0A")
        val dx = pupilX - x
        canvas.drawOval(dx - 2.3f, -4f, dx + 2.3f, 6f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(2.8f, -3.5f, 2.2f, paint)
        paint.color = Color.parseColor("#FEE2E2")
        canvas.drawCircle(-2.5f, 4f, 1.2f, paint)
        canvas.restore()
    }
}
