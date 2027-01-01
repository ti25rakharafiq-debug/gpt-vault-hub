package com.gptvaulthub.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Peta "Gurita Neural": core di pusat, satu tentakel Bezier untuk tiap akun ChatGPT. */
class NeuralTopologyCanvasView(context: Context) : View(context) {

    enum class NodeStatus { READY, DISPATCHING, STREAMING, DONE, LIMITED }

    data class TopologyNodeItem(
        val accountId: Long,
        val label: String,
        val modelTag: String,
        val quotaRemainingPct: Int,
        val status: NodeStatus,
        val latencyMs: Long = 0L,
        val previewText: String = ""
    )

    private data class Reroute(val fromId: Long, val toId: Long, val startMs: Long)

    internal data class GraphLayout(val points: List<Pair<Float, Float>>, val top: Float, val bottom: Float)

    var onOpenChatRequested: ((Long) -> Unit)? = null

    private val nodes = ArrayList<TopologyNodeItem>()
    private val positions = HashMap<Long, Pair<Float, Float>>()
    private val reroutes = ArrayList<Reroute>()
    private var inspectedId: Long? = null

    private var capacityPct = 100
    private var latencyAvgMs = 0L
    private var resetEpochMs = 0L

    private var graphLayout = GraphLayout(emptyList(), 0f, 0f)
    private var layoutCount = -1
    private var layoutWidthDp = -1f

    private val density = resources.displayMetrics.density
    // Skala huruf sistem dibatasi agar label di dalam kanvas tidak saling menimpa.
    private val fontScale = resources.configuration.fontScale.coerceIn(0.85f, 1.15f)

    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float = v * density * fontScale

    // ---------------------------------------------------------------- warna tema
    private var isDark = false
    private var cBgStart = Color.parseColor("#F8FAFC")
    private var cBgEnd = Color.parseColor("#EEF2FF")
    private var cText = Color.parseColor("#1E293B")
    private var cTextSoft = Color.parseColor("#475569")
    private var cSurface = Color.WHITE
    private var cBorder = Color.parseColor("#CBD5E1")
    private var cGrid = Color.parseColor("#CBD5F5")
    private var cIndigo = Color.parseColor("#4F46E5")
    private var cEmerald = Color.parseColor("#059669")
    private var cCyan = Color.parseColor("#0891B2")
    private var cCalm = Color.parseColor("#16A34A")
    private var cAmber = Color.parseColor("#B45309")
    private var cRed = Color.parseColor("#DC143C")
    private var cIdle = Color.parseColor("#94A3B8")

    // ---------------------------------------------------------------- alat gambar
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val rect = RectF()
    private val panelRect = RectF()
    private val buttonRect = RectF()
    private val path = Path()
    private val pathMeasure = PathMeasure()
    private val point = FloatArray(2)
    private val dashed = DashPathEffect(floatArrayOf(dp(6f), dp(5f)), 0f)

    private var backgroundShader: Shader? = null
    private var nebulaA: Shader? = null
    private var nebulaB: Shader? = null

    private val clockFormat = SimpleDateFormat("HH:mm", Locale.US)

    // ---------------------------------------------------------------- animasi
    private var lastFrameMs = 0L
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val now = SystemClock.uptimeMillis()
            // Saat tidak ada pekerjaan cukup sekitar 30 fps agar hemat baterai.
            if (isBusy() || reroutes.isNotEmpty() || now - lastFrameMs >= 33L) {
                lastFrameMs = now
                invalidate()
            }
        }
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    private fun isBusy(): Boolean =
        nodes.any { it.status == NodeStatus.DISPATCHING || it.status == NodeStatus.STREAMING }

    private fun syncAnimator() {
        val visible = isAttachedToWindow && windowVisibility == View.VISIBLE && visibility == View.VISIBLE
        if (visible) {
            if (!animator.isStarted) animator.start() else if (animator.isPaused) animator.resume()
        } else if (animator.isStarted && !animator.isPaused) {
            animator.pause()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimator()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimator()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // Dapat terpanggil dari constructor View, sebelum animator dibuat.
        @Suppress("SENSELESS_COMPARISON")
        if (animator != null) syncAnimator()
    }

    // ---------------------------------------------------------------- API publik
    fun applyThemePalette(palette: ThemeManager.Palette) {
        isDark = palette.isDark
        cBgStart = Color.parseColor(if (isDark) "#0A0F1F" else "#F8FAFC")
        cBgEnd = Color.parseColor(if (isDark) "#131C35" else "#EEF2FF")
        cText = if (isDark) palette.textPrimary else Color.parseColor("#1E293B")
        cTextSoft = if (isDark) palette.textSecondary else Color.parseColor("#475569")
        cSurface = if (isDark) Color.parseColor("#172036") else Color.WHITE
        cBorder = if (isDark) Color.parseColor("#2C3758") else Color.parseColor("#CBD5E1")
        cGrid = Color.parseColor(if (isDark) "#26304F" else "#CBD5F5")
        cIndigo = Color.parseColor(if (isDark) "#818CF8" else "#4F46E5")
        cEmerald = Color.parseColor(if (isDark) "#34D399" else "#059669")
        cCyan = Color.parseColor(if (isDark) "#22D3EE" else "#0891B2")
        cCalm = Color.parseColor(if (isDark) "#4ADE80" else "#16A34A")
        cAmber = Color.parseColor(if (isDark) "#FBBF24" else "#B45309")
        cRed = Color.parseColor(if (isDark) "#FF3B5C" else "#DC143C")
        cIdle = Color.parseColor(if (isDark) "#475582" else "#94A3B8")
        rebuildShaders(width.toFloat(), height.toFloat())
        invalidate()
    }

    fun updateNodes(nodes: List<TopologyNodeItem>) {
        val previous = this.nodes.associateBy { it.accountId }
        val merged = nodes.distinctBy { it.accountId }.map { item ->
            val old = previous[item.accountId]
            if (old != null && old.status == item.status && item.previewText.isBlank()) {
                item.copy(
                    previewText = old.previewText,
                    latencyMs = if (item.latencyMs > 0L) item.latencyMs else old.latencyMs
                )
            } else {
                item
            }
        }
        this.nodes.clear()
        this.nodes.addAll(merged)
        if (inspectedId != null && merged.none { it.accountId == inspectedId }) inspectedId = null
        requestLayout()
        invalidate()
    }

    fun updateTelemetryHud(readyCapacityPct: Int, avgLatencyMs: Long, nextResetEpochMs: Long) {
        capacityPct = readyCapacityPct.coerceIn(0, 100)
        latencyAvgMs = avgLatencyMs.coerceAtLeast(0L)
        resetEpochMs = nextResetEpochMs
        invalidate()
    }

    fun onDispatchStarted(accountIds: List<Long>) {
        val targets = accountIds.toHashSet()
        for (i in nodes.indices) {
            if (nodes[i].accountId in targets) {
                nodes[i] = nodes[i].copy(
                    status = NodeStatus.DISPATCHING,
                    latencyMs = 0L,
                    previewText = "Mengirim instruksi ke sesi ChatGPT..."
                )
            }
        }
        invalidate()
    }

    fun onWorkerStreaming(accountId: Long, snippet: String) {
        updateNode(accountId) {
            val clean = collapse(snippet).takeLast(600)
            it.copy(status = NodeStatus.STREAMING, previewText = clean.ifEmpty { it.previewText })
        }
    }

    fun onWorkerCompleted(accountId: Long, latencyMs: Long, previewText: String) {
        updateNode(accountId) {
            val clean = collapse(previewText).take(600)
            it.copy(
                status = NodeStatus.DONE,
                latencyMs = latencyMs.coerceAtLeast(0L),
                previewText = clean.ifEmpty { "Selesai diproses oleh ChatGPT." }
            )
        }
    }

    fun onWorkerLimited(accountId: Long) {
        updateNode(accountId) {
            it.copy(
                status = NodeStatus.LIMITED,
                quotaRemainingPct = 0,
                previewText = "Akun mencapai batas kuota. Menunggu jadwal reset."
            )
        }
    }

    fun onNodeRerouted(fromAccountId: Long, toAccount: TopologyNodeItem) {
        val index = nodes.indexOfFirst { it.accountId == toAccount.accountId }
        if (index >= 0) {
            nodes[index] = toAccount
        } else {
            nodes.add(toAccount)
            requestLayout()
        }
        reroutes.removeAll { it.fromId == fromAccountId }
        reroutes.add(Reroute(fromAccountId, toAccount.accountId, SystemClock.uptimeMillis()))
        invalidate()
    }

    private inline fun updateNode(accountId: Long, change: (TopologyNodeItem) -> TopologyNodeItem) {
        val index = nodes.indexOfFirst { it.accountId == accountId }
        if (index >= 0) {
            nodes[index] = change(nodes[index])
            invalidate()
        }
    }

    private fun collapse(value: String): String = value.replace("\\s+".toRegex(), " ").trim()

    // ---------------------------------------------------------------- ukuran & tata letak
    private fun ensureLayout(widthPx: Int) {
        val widthDp = widthPx / density
        if (layoutCount != nodes.size || layoutWidthDp != widthDp) {
            graphLayout = computeLayout(nodes.size, widthDp)
            layoutCount = nodes.size
            layoutWidthDp = widthDp
        }
    }

    private fun graphHeightDp(): Float = max(MIN_GRAPH_DP, graphLayout.bottom - graphLayout.top + 24f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measured = MeasureSpec.getSize(widthMeasureSpec)
        val w = if (measured > 0) measured else dp(320f).toInt()
        ensureLayout(w)
        val panel = if (inspectedId != null) PANEL_DP + 8f else 0f
        val desired = dp(HUD_DP + graphHeightDp() + panel).toInt()
        setMeasuredDimension(w, resolveSize(desired, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w.toFloat(), h.toFloat())
    }

    private fun rebuildShaders(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        backgroundShader = LinearGradient(0f, 0f, 0f, h, cBgStart, cBgEnd, Shader.TileMode.CLAMP)
        nebulaA = RadialGradient(
            w * 0.22f, h * 0.30f, w * 0.65f,
            withAlpha(Color.parseColor("#7C3AED"), 70), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        nebulaB = RadialGradient(
            w * 0.80f, h * 0.68f, w * 0.60f,
            withAlpha(Color.parseColor("#4338CA"), 80), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
    }

    // ---------------------------------------------------------------- menggambar
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        ensureLayout(width)
        val now = SystemClock.uptimeMillis()

        drawBackground(canvas, w, h)
        drawHud(canvas, w)

        val cx = w / 2f
        val graphTop = dp(HUD_DP)
        val spare = graphHeightDp() - (graphLayout.bottom - graphLayout.top)
        val cy = graphTop + dp(spare / 2f - graphLayout.top)

        positions.clear()
        nodes.forEachIndexed { index, item ->
            val p = graphLayout.points.getOrNull(index) ?: return@forEachIndexed
            positions[item.accountId] = Pair(cx + dp(p.first), cy + dp(p.second))
        }

        nodes.forEachIndexed { index, item ->
            positions[item.accountId]?.let { drawTentacle(canvas, cx, cy, it.first, it.second, item, index, now) }
        }
        drawReroutes(canvas, cx, cy, now)
        drawCore(canvas, cx, cy, now)
        nodes.forEach { item ->
            positions[item.accountId]?.let { drawNode(canvas, it.first, it.second, item, now) }
        }

        if (nodes.isEmpty()) {
            setText(10.5f, cTextSoft, true, Paint.Align.CENTER)
            drawFitted(canvas, "Pilih akun untuk membentuk tentakel neural", cx, cy + dp(78f), w - dp(32f))
        }

        val inspected = nodes.firstOrNull { it.accountId == inspectedId }
        if (inspected != null) {
            drawPanel(canvas, w, h, inspected)
        } else {
            panelRect.setEmpty()
            buttonRect.setEmpty()
        }
    }

    private fun drawBackground(canvas: Canvas, w: Float, h: Float) {
        val corner = dp(18f)
        rect.set(dp(1f), dp(1f), w - dp(1f), h - dp(1f))
        shaderPaint.shader = backgroundShader
        canvas.drawRoundRect(rect, corner, corner, shaderPaint)
        if (isDark) {
            shaderPaint.shader = nebulaA
            canvas.drawRoundRect(rect, corner, corner, shaderPaint)
            shaderPaint.shader = nebulaB
            canvas.drawRoundRect(rect, corner, corner, shaderPaint)
        }
        shaderPaint.shader = null

        fill.color = cGrid
        val step = dp(20f)
        var x = dp(14f)
        while (x < w - dp(10f)) {
            var y = dp(HUD_DP)
            while (y < h - dp(10f)) {
                canvas.drawCircle(x, y, dp(0.9f), fill)
                y += step
            }
            x += step
        }
        drawRing(canvas, rect, corner, cBorder, 1f)
    }

    private fun drawHud(canvas: Canvas, w: Float) {
        val margin = dp(10f)
        val gap = dp(6f)
        val pillW = (w - margin * 2f - gap * 2f) / 3f
        val latency = if (latencyAvgMs > 0L) {
            String.format(Locale.US, "~%.1fs", latencyAvgMs / 1000.0)
        } else {
            "—"
        }
        val reset = if (resetEpochMs > System.currentTimeMillis()) {
            clockFormat.format(Date(resetEpochMs))
        } else {
            "—"
        }
        val capacityColor = when {
            capacityPct <= 10 -> cRed
            capacityPct <= 35 -> cAmber
            else -> cEmerald
        }
        drawPill(canvas, margin, pillW, "Kapasitas Pool", "$capacityPct%", capacityColor)
        drawPill(canvas, margin + pillW + gap, pillW, "Latensi", latency, cIndigo)
        drawPill(canvas, margin + (pillW + gap) * 2f, pillW, "Reset", reset, cAmber)
    }

    private fun drawPill(canvas: Canvas, left: Float, pillW: Float, label: String, value: String, accent: Int) {
        rect.set(left, dp(10f), left + pillW, dp(50f))
        fill.color = cSurface
        canvas.drawRoundRect(rect, dp(12f), dp(12f), fill)
        drawRing(canvas, rect, dp(12f), cBorder, 1f)
        setText(9f, cTextSoft, true, Paint.Align.CENTER)
        drawFitted(canvas, label, rect.centerX(), dp(25f), pillW - dp(8f))
        setText(12.5f, accent, true, Paint.Align.CENTER)
        drawFitted(canvas, value, rect.centerX(), dp(43f), pillW - dp(8f))
    }

    private fun drawTentacle(
        canvas: Canvas, cx: Float, cy: Float, nx: Float, ny: Float,
        item: TopologyNodeItem, index: Int, now: Long
    ) {
        val dx = nx - cx
        val dy = ny - cy
        val length = hypot(dx, dy)
        if (length < 1f) return
        val ux = dx / length
        val uy = dy / length
        val side = if (index % 2 == 0) 1f else -1f
        val sway = sin(now / 620.0 + index * 0.9).toFloat() * dp(5f)
        val shake = if (item.status == NodeStatus.LIMITED) sin(now / 22.0).toFloat() * dp(1.2f) else 0f
        val bend = min(length * 0.20f, dp(30f)) * side + sway + shake

        path.reset()
        path.moveTo(cx + ux * dp(24f), cy + uy * dp(24f))
        path.cubicTo(
            cx + dx * 0.38f - uy * bend, cy + dy * 0.38f + ux * bend,
            cx + dx * 0.70f + uy * bend * 0.6f, cy + dy * 0.70f - ux * bend * 0.6f,
            nx, ny
        )

        val color = statusColor(item.status)
        val beat = (sin(now / 480.0 + index) * 0.5 + 0.5).toFloat()
        stroke.pathEffect = null
        stroke.color = withAlpha(color, 30 + (beat * 30f).toInt())
        stroke.strokeWidth = dp(5.5f + beat * 1.5f)
        canvas.drawPath(path, stroke)
        stroke.color = withAlpha(color, if (item.status == NodeStatus.READY) 150 else 225)
        stroke.strokeWidth = dp(1.7f)
        stroke.pathEffect = if (item.status == NodeStatus.LIMITED) dashed else null
        canvas.drawPath(path, stroke)
        stroke.pathEffect = null

        when (item.status) {
            NodeStatus.DISPATCHING -> drawParticles(canvas, now, 1300L, 3, cIndigo)
            NodeStatus.STREAMING -> {
                // Aliran balik dari akun menuju core: cepat, selang-seling emerald/cyan.
                drawParticles(canvas, now, 750L, 4, cEmerald, inbound = true)
                drawParticles(canvas, now + 94L, 750L, 4, cCyan, inbound = true)
            }
            NodeStatus.DONE -> drawParticles(canvas, now, 3400L, 2, cCalm, inbound = true)
            NodeStatus.LIMITED -> drawParticles(canvas, now, 2600L, 2, cRed)
            NodeStatus.READY -> drawParticles(canvas, now + index * 317L, 4800L, 1, cIdle)
        }
    }

    private fun drawParticles(
        canvas: Canvas, now: Long, periodMs: Long, count: Int, color: Int, inbound: Boolean = false
    ) {
        pathMeasure.setPath(path, false)
        val length = pathMeasure.length
        if (length <= 0f) return
        val phase = (now % periodMs).toFloat() / periodMs
        for (i in 0 until count) {
            val t = (phase + i.toFloat() / count) % 1f
            if (pathMeasure.getPosTan(length * (if (inbound) 1f - t else t), point, null)) {
                fill.color = withAlpha(color, 70)
                canvas.drawCircle(point[0], point[1], dp(4.8f), fill)
                fill.color = color
                canvas.drawCircle(point[0], point[1], dp(2.1f), fill)
            }
        }
    }

    private fun drawReroutes(canvas: Canvas, cx: Float, cy: Float, now: Long) {
        reroutes.removeAll { now - it.startMs > REROUTE_MS }
        for (route in reroutes) {
            val to = positions[route.toId] ?: continue
            val from = positions[route.fromId] ?: Pair(cx, cy)
            val progress = ((now - route.startMs).toFloat() / REROUTE_MS).coerceIn(0f, 1f)
            val fade = ((1f - progress) * 3f).coerceAtMost(1f)
            path.reset()
            path.moveTo(from.first, from.second)
            path.quadTo(
                (from.first + to.first) * 0.15f + cx * 0.70f,
                (from.second + to.second) * 0.15f + cy * 0.70f,
                to.first, to.second
            )
            stroke.color = withAlpha(cAmber, (230f * fade).toInt())
            stroke.strokeWidth = dp(2.8f)
            stroke.pathEffect = dashed
            canvas.drawPath(path, stroke)
            stroke.pathEffect = null
            pathMeasure.setPath(path, false)
            val head = (progress * 2.2f).coerceAtMost(1f)
            if (pathMeasure.getPosTan(pathMeasure.length * head, point, null)) {
                fill.color = withAlpha(cAmber, (90f * fade).toInt())
                canvas.drawCircle(point[0], point[1], dp(9f), fill)
                fill.color = withAlpha(cAmber, (255f * fade).toInt())
                canvas.drawCircle(point[0], point[1], dp(4f), fill)
            }
        }
    }

    private fun drawCore(canvas: Canvas, cx: Float, cy: Float, now: Long) {
        val busy = isBusy()
        val pulse = (sin(now / 420.0) * 0.5 + 0.5).toFloat()

        fill.color = withAlpha(if (isDark) cRed else cIndigo, 22 + (pulse * 20f).toInt())
        canvas.drawCircle(cx, cy, dp(40f) + pulse * dp(4f), fill)

        // Dua cincin orbital; berputar hanya saat ada akun aktif.
        val spin = if (busy) (now % 3600L) / 10f else 0f
        for (ring in 0..1) {
            val radius = dp(if (ring == 0) 35f else 41f)
            canvas.save()
            canvas.rotate(if (ring == 0) spin else -spin + 90f, cx, cy)
            rect.set(cx - radius, cy - radius, cx + radius, cy + radius)
            stroke.color = withAlpha(if (ring == 0) cIndigo else cCyan, if (busy) 220 else 80)
            stroke.strokeWidth = dp(1.4f)
            canvas.drawArc(rect, 0f, 110f, false, stroke)
            canvas.drawArc(rect, 180f, 110f, false, stroke)
            canvas.restore()
        }

        fill.color = Color.parseColor(if (isDark) "#171A3A" else "#E0E7FF")
        canvas.drawCircle(cx, cy, dp(29f), fill)
        stroke.color = cIndigo
        stroke.strokeWidth = dp(1.6f)
        canvas.drawCircle(cx, cy, dp(29f), stroke)

        // Tentakel kecil gurita.
        val body = Color.parseColor(if (isDark) "#8B7CF6" else "#5B4BD6")
        stroke.color = body
        stroke.strokeWidth = dp(3.6f)
        for (i in 0..4) {
            val offset = (i - 2).toFloat()
            val wiggle = sin(now / 260.0 + i).toFloat() * dp(1.5f)
            path.reset()
            path.moveTo(cx + offset * dp(5f), cy + dp(5f))
            path.quadTo(
                cx + offset * dp(8f), cy + dp(17f),
                cx + offset * dp(9.5f) + wiggle, cy + dp(17f) - abs(offset) * dp(2f)
            )
            canvas.drawPath(path, stroke)
        }

        // Kepala.
        path.reset()
        path.moveTo(cx - dp(15f), cy + dp(8f))
        path.cubicTo(cx - dp(21f), cy - dp(26f), cx + dp(21f), cy - dp(26f), cx + dp(15f), cy + dp(8f))
        path.quadTo(cx, cy + dp(13f), cx - dp(15f), cy + dp(8f))
        path.close()
        fill.color = body
        canvas.drawPath(path, fill)

        // Mata merah menyala dengan alis miring (chibi-serem).
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * dp(6.2f)
            val ey = cy - dp(3f)
            fill.color = withAlpha(Color.parseColor("#FF1744"), 60 + (pulse * 70f).toInt())
            canvas.drawCircle(ex, ey, dp(6f), fill)
            fill.color = Color.parseColor("#FF1744")
            canvas.drawCircle(ex, ey, dp(3.5f), fill)
            fill.color = Color.WHITE
            canvas.drawCircle(ex - dp(1f), ey - dp(1.1f), dp(1f), fill)
            stroke.color = Color.parseColor("#1E1B4B")
            stroke.strokeWidth = dp(2f)
            canvas.drawLine(ex + side * dp(4f), ey - dp(6f), ex - side * dp(3f), ey - dp(3.5f), stroke)
        }
    }

    private fun drawNode(canvas: Canvas, x: Float, y: Float, item: TopologyNodeItem, now: Long) {
        val radius = dp(NODE_RADIUS_DP)
        val color = statusColor(item.status)

        if (isDark && item.status == NodeStatus.LIMITED) {
            fill.color = withAlpha(cRed, 45 + ((sin(now / 300.0) + 1.0) * 25.0).toInt())
            canvas.drawCircle(x, y, radius + dp(7f), fill)
        }
        fill.color = cSurface
        canvas.drawCircle(x, y, radius, fill)

        stroke.strokeWidth = dp(1.2f)
        stroke.color = color
        canvas.drawCircle(x, y, radius, stroke)
        if (item.accountId == inspectedId) {
            stroke.strokeWidth = dp(2f)
            stroke.color = cIndigo
            canvas.drawCircle(x, y, radius + dp(4f), stroke)
        }

        val quota = item.quotaRemainingPct.coerceIn(0, 100)
        val arc = radius - dp(3f)
        rect.set(x - arc, y - arc, x + arc, y + arc)
        stroke.strokeWidth = dp(2.6f)
        stroke.color = withAlpha(cIdle, 60)
        canvas.drawArc(rect, 0f, 360f, false, stroke)
        stroke.color = when {
            item.status == NodeStatus.LIMITED || quota <= 10 -> cRed
            quota <= 35 -> cAmber
            else -> cEmerald
        }
        if (quota > 0) canvas.drawArc(rect, -90f, quota * 3.6f, false, stroke)

        setText(9f, cText, true, Paint.Align.CENTER)
        canvas.drawText("$quota%", x, y + dp(3.3f), text)

        setText(9.5f, cText, true, Paint.Align.CENTER)
        drawFitted(canvas, item.label.trim().ifEmpty { "Akun" }, x, y + radius + dp(12f), dp(BOX_W_DP - 2f))

        var badge = shortModel(item.modelTag)
        if (item.latencyMs > 0L) badge += String.format(Locale.US, " %.1fs", item.latencyMs / 1000.0)
        setText(8f, if (item.status == NodeStatus.READY) cText else color, true, Paint.Align.CENTER)
        val half = min(text.measureText(badge) + dp(8f), dp(BOX_W_DP)) / 2f
        rect.set(x - half, y - radius - dp(12f), x + half, y - radius + dp(1f))
        fill.color = cSurface
        canvas.drawRoundRect(rect, dp(6.5f), dp(6.5f), fill)
        drawRing(canvas, rect, dp(6.5f), color, 1f)
        drawFitted(canvas, badge, x, y - radius - dp(2.5f), half * 2f - dp(4f))
    }

    private fun drawPanel(canvas: Canvas, w: Float, h: Float, item: TopologyNodeItem) {
        val margin = dp(10f)
        panelRect.set(margin, h - dp(PANEL_DP) - margin, w - margin, h - margin)
        fill.color = cSurface
        canvas.drawRoundRect(panelRect, dp(14f), dp(14f), fill)
        drawRing(canvas, panelRect, dp(14f), cIndigo, 1.2f)

        buttonRect.set(
            panelRect.right - dp(108f), panelRect.top + dp(8f),
            panelRect.right - dp(8f), panelRect.top + dp(40f)
        )
        fill.color = Color.parseColor("#4F46E5")
        canvas.drawRoundRect(buttonRect, dp(16f), dp(16f), fill)
        setText(10.5f, Color.WHITE, true, Paint.Align.CENTER)
        canvas.drawText("Buka Chat ↗", buttonRect.centerX(), buttonRect.centerY() + dp(3.8f), text)

        val left = panelRect.left + dp(12f)
        val titleWidth = buttonRect.left - left - dp(8f)
        setText(11.5f, cText, true, Paint.Align.LEFT)
        drawFitted(canvas, item.label, left, panelRect.top + dp(21f), titleWidth)

        val status = when (item.status) {
            NodeStatus.READY -> "Siap"
            NodeStatus.DISPATCHING -> "Mengirim"
            NodeStatus.STREAMING -> "Mengetik"
            NodeStatus.DONE -> "Selesai"
            NodeStatus.LIMITED -> "Limit"
        }
        setText(9.5f, statusColor(item.status), true, Paint.Align.LEFT)
        drawFitted(
            canvas,
            "$status • ${shortModel(item.modelTag)} • ${item.quotaRemainingPct.coerceIn(0, 100)}%",
            left, panelRect.top + dp(38f), titleWidth
        )

        val body = item.previewText.ifBlank { "Belum ada output. Jalankan prompt untuk melihat respons di sini." }
        setText(10.5f, cTextSoft, false, Paint.Align.LEFT)
        val bodyWidth = (panelRect.width() - dp(24f)).toInt().coerceAtLeast(1)
        val block = StaticLayout.Builder.obtain(body, 0, body.length, text, bodyWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(4)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.clipRect(panelRect)
        canvas.translate(left, panelRect.top + dp(48f))
        block.draw(canvas)
        canvas.restore()
    }

    private fun drawRing(canvas: Canvas, bounds: RectF, corner: Float, color: Int, widthDp: Float) {
        stroke.color = color
        stroke.strokeWidth = dp(widthDp)
        canvas.drawRoundRect(bounds, corner, corner, stroke)
    }

    private fun setText(size: Float, color: Int, bold: Boolean, align: Paint.Align) {
        text.textSize = sp(size)
        text.color = color
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        text.textAlign = align
    }

    private fun drawFitted(canvas: Canvas, value: String, x: Float, y: Float, maxWidth: Float) {
        val fitted = TextUtils.ellipsize(value, text, maxWidth, TextUtils.TruncateAt.END)
        canvas.drawText(fitted, 0, fitted.length, x, y, text)
    }

    private fun statusColor(status: NodeStatus): Int = when (status) {
        NodeStatus.READY -> cIdle
        NodeStatus.DISPATCHING -> cIndigo
        NodeStatus.STREAMING -> cEmerald
        NodeStatus.DONE -> cCalm
        NodeStatus.LIMITED -> cRed
    }

    private fun shortModel(raw: String): String {
        val value = raw.trim()
        val lower = value.lowercase(Locale.ROOT)
        return when {
            "mini" in lower -> "mini"
            "gpt-5" in lower || "gpt5" in lower || "gpt 5" in lower -> "GPT-5"
            "4o" in lower -> "GPT-4o"
            "o3" in lower -> "o3"
            else -> value.take(7).ifEmpty { "GPT" }
        }
    }

    private fun withAlpha(color: Int, a: Int): Int =
        Color.argb(a.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    // ---------------------------------------------------------------- sentuhan
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_UP -> {
                if (hypot(event.x - downX, event.y - downY) <= touchSlop) {
                    handleTap(event.x, event.y)
                    performClick()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun handleTap(x: Float, y: Float) {
        val current = inspectedId
        if (current != null && buttonRect.contains(x, y)) {
            onOpenChatRequested?.invoke(current)
            return
        }
        if (current != null && panelRect.contains(x, y)) return

        val hit = nodes.firstOrNull { item ->
            val p = positions[item.accountId]
            p != null && hypot(x - p.first, y - p.second) <= dp(28f)
        }
        inspectedId = if (hit == null || hit.accountId == current) null else hit.accountId
        requestLayout()
        invalidate()
        if (inspectedId != null) {
            // Gulirkan ScrollView induk agar panel di bagian bawah terlihat.
            post {
                requestRectangleOnScreen(Rect(0, height - dp(PANEL_DP + 20f).toInt(), width, height), false)
            }
        }
    }

    internal companion object {
        private const val HUD_DP = 58f
        private const val PANEL_DP = 112f
        private const val MIN_GRAPH_DP = 240f
        private const val NODE_RADIUS_DP = 18f
        private const val BOX_W_DP = 52f
        private const val BOX_TOP_DP = 31f
        private const val BOX_BOTTOM_DP = 33f
        private const val CORE_CLEAR_DP = 44f
        private const val REROUTE_MS = 3200L

        /** Posisi node (dp, relatif core) tanpa tumpang tindih; tinggi bertambah bila perlu. */
        fun computeLayout(count: Int, widthDp: Float): GraphLayout {
            if (count <= 0) return GraphLayout(emptyList(), -100f, 100f)
            val reach = max(90f, widthDp / 2f - 10f - BOX_W_DP / 2f)
            // Coba beberapa bentuk, ambil yang bebas tumpang tindih dan paling pendek.
            var best: List<Pair<Float, Float>>? = null
            var bestHeight = Float.MAX_VALUE
            var fallback: List<Pair<Float, Float>> = emptyList()
            val twoRings = count > 12
            val innerFactors = if (twoRings) floatArrayOf(0.50f, 0.44f, 0.56f, 0.62f, 0.38f, 0.68f) else floatArrayOf(0f)
            val innerShifts = if (twoRings) intArrayOf(0, -1, -2, 1) else intArrayOf(0)
            for (factor in innerFactors) {
                for (shift in innerShifts) {
                    for (turn in floatArrayOf(0f, 0.5f, 0.25f, 0.75f)) {
                        var extra = 0f
                        while (extra <= 480f) {
                            val points = place(count, reach, extra, turn, factor, shift)
                            val height = points.maxOf { it.second } - points.minOf { it.second }
                            if (height >= bestHeight) break
                            fallback = points
                            if (!overlaps(points)) {
                                best = points
                                bestHeight = height
                                break
                            }
                            extra += 8f
                        }
                    }
                }
            }
            val points = best ?: fallback
            val top = points.minOf { it.second } - BOX_TOP_DP
            val bottom = points.maxOf { it.second } + BOX_BOTTOM_DP
            return GraphLayout(points, min(top, -CORE_CLEAR_DP), max(bottom, CORE_CLEAR_DP))
        }

        private fun place(
            count: Int, reach: Float, extra: Float, turn: Float, innerFactor: Float, innerShift: Int
        ): List<Pair<Float, Float>> {
            fun polar(index: Int, total: Int, shift: Float, rx: Float, ry: Float): Pair<Float, Float> {
                val angle = 2.0 * PI * (index + shift) / total - PI / 2.0
                return Pair((rx * cos(angle)).toFloat(), (ry * sin(angle)).toFloat())
            }
            return when {
                // 1-6 akun: satu cincin lebar.
                count <= 6 -> List(count) { polar(it, count, turn, reach * 0.94f, 112f + extra) }
                // 7-12 akun: elips zig-zag.
                count <= 12 -> List(count) {
                    val factor = if (it % 2 == 0) 1f else 0.70f
                    polar(it, count, turn, reach * factor, (160f + extra) * factor)
                }
                // 13 akun ke atas: dua cincin konsentris.
                else -> {
                    val inner = count * 2 / 5 + innerShift
                    val outer = count - inner
                    List(inner) { polar(it, inner, turn + 0.5f, reach * innerFactor, 112f + extra * 0.5f) } +
                        List(outer) { polar(it, outer, turn, reach, 216f + extra) }
                }
            }
        }

        fun overlaps(points: List<Pair<Float, Float>>): Boolean {
            for (i in points.indices) {
                val a = points[i]
                val nearX = max(abs(a.first) - BOX_W_DP / 2f, 0f)
                val nearY = if (a.second > 0f) {
                    max(a.second - BOX_TOP_DP, 0f)
                } else {
                    max(-a.second - BOX_BOTTOM_DP, 0f)
                }
                if (hypot(nearX, nearY) < CORE_CLEAR_DP) return true
                for (j in i + 1 until points.size) {
                    val b = points[j]
                    if (abs(a.first - b.first) < BOX_W_DP && abs(a.second - b.second) < BOX_TOP_DP + BOX_BOTTOM_DP) {
                        return true
                    }
                }
            }
            return false
        }
    }
}
