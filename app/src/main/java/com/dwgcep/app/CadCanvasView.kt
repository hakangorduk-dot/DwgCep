package com.dwgcep.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

enum class ToolMode {
    NONE,
    DISTANCE,
    AREA,
    COORD
}

class CadCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private class ColorSegBatch(
        val color: Int,
        val segs: FloatArray, // [x1, y1, x2, y2, ...] relative to (originX, originY)
        val count: Int        // number of floats (multiple of 4)
    )

    private class RenderCache(
        val originX: Double,
        val originY: Double,
        val totalSegments: Int,
        val fullBatches: List<ColorSegBatch>,
        val lodBatches: List<ColorSegBatch>,
        val circles: List<DxfEntity.Circle>,
        val circleColors: IntArray,
        val arcs: List<DxfEntity.Arc>,
        val arcColors: IntArray,
        val texts: List<DxfEntity.Text>,
        val textColors: IntArray,
        val points: List<DxfEntity.Point>,
        val pointColors: IntArray
    )

    private class FloatBuf(initialCap: Int = 256) {
        var data = FloatArray(initialCap)
        var size = 0

        fun addSeg(x1: Float, y1: Float, x2: Float, y2: Float) {
            if (size + 4 > data.size) {
                val newCap = if (data.size < 65536) data.size * 2 else data.size + (data.size ushr 1)
                data = data.copyOf(newCap.coerceAtLeast(size + 4))
            }
            data[size] = x1
            data[size + 1] = y1
            data[size + 2] = x2
            data[size + 3] = y2
            size += 4
        }
    }

    private val cacheExecutor = Executors.newSingleThreadExecutor()
    private val cacheGeneration = AtomicInteger(0)
    @Volatile
    private var renderCache: RenderCache? = null

    // Reusable zero-GC scratch buffer for batched canvas.drawLines() (4,096 segments per JNI call)
    private val lineScratch = FloatArray(16384)

    var document: DxfDocument? = null
        set(value) {
            field = value
            renderCache = null
            clearTools()
            highlightPoint = null
            highlightLabel = null
            if (value != null) {
                scheduleCacheRebuild(value, darkBackground)
            }
            fitToScreen()
        }

    var darkBackground: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            val doc = document
            if (doc != null) {
                scheduleCacheRebuild(doc, value)
            }
            invalidate()
        }

    fun notifyLayersChanged() {
        val doc = document ?: return
        scheduleCacheRebuild(doc, darkBackground)
        invalidate()
    }

    private fun scheduleCacheRebuild(doc: DxfDocument, dark: Boolean) {
        val gen = cacheGeneration.incrementAndGet()
        if (doc.entities.size <= 30_000) {
            renderCache = buildRenderCache(doc, dark)
            invalidate()
            return
        }
        cacheExecutor.execute {
            if (cacheGeneration.get() != gen) return@execute
            val built = try {
                buildRenderCache(doc, dark)
            } catch (_: Throwable) {
                null
            }
            if (built != null && cacheGeneration.get() == gen) {
                renderCache = built
                postInvalidate()
            }
        }
    }

    private fun buildRenderCache(doc: DxfDocument, dark: Boolean): RenderCache {
        val ox = doc.bounds.centerX
        val oy = doc.bounds.centerY

        // Pre-resolve layer visibility & color into fast lookup map once
        val layerVisible = HashMap<String, Boolean>(doc.layers.size * 2)
        val layerColor = HashMap<String, Int>(doc.layers.size * 2)
        for ((k, v) in doc.layers) {
            layerVisible[k] = v.visible
            layerColor[k] = AciColors.resolve(v.colorIndex, dark)
        }
        val defaultColor = AciColors.resolve(7, dark)
        val colorCache = HashMap<Int, Int>(64)

        val buckets = LinkedHashMap<Int, FloatBuf>(32)
        val circles = ArrayList<DxfEntity.Circle>()
        val circleColList = ArrayList<Int>()
        val arcs = ArrayList<DxfEntity.Arc>()
        val arcColList = ArrayList<Int>()
        val texts = ArrayList<DxfEntity.Text>()
        val textColList = ArrayList<Int>()
        val points = ArrayList<DxfEntity.Point>()
        val pointColList = ArrayList<Int>()

        var totalSegs = 0
        val entities = doc.entities
        val n = entities.size
        for (i in 0 until n) {
            val e = entities[i]
            if (layerVisible[e.layer] == false) continue
            val col = if (e.colorIndex == 256) {
                layerColor[e.layer] ?: defaultColor
            } else {
                colorCache.getOrPut(e.colorIndex) { AciColors.resolve(e.colorIndex, dark) }
            }

            when (e) {
                is DxfEntity.Line -> {
                    val b = buckets.getOrPut(col) { FloatBuf(1024) }
                    b.addSeg(
                        (e.x1 - ox).toFloat(),
                        (e.y1 - oy).toFloat(),
                        (e.x2 - ox).toFloat(),
                        (e.y2 - oy).toFloat()
                    )
                    totalSegs++
                }
                is DxfEntity.Polyline -> {
                    val coords = e.coords
                    if (coords.size >= 4) {
                        val b = buckets.getOrPut(col) { FloatBuf(1024) }
                        var px = (coords[0] - ox).toFloat()
                        var py = (coords[1] - oy).toFloat()
                        val fx = px
                        val fy = py
                        var k = 2
                        while (k + 1 < coords.size) {
                            val cx = (coords[k] - ox).toFloat()
                            val cy = (coords[k + 1] - oy).toFloat()
                            b.addSeg(px, py, cx, cy)
                            totalSegs++
                            px = cx
                            py = cy
                            k += 2
                        }
                        if (e.closed) {
                            b.addSeg(px, py, fx, fy)
                            totalSegs++
                        }
                    }
                }
                is DxfEntity.Circle -> {
                    circles.add(e)
                    circleColList.add(col)
                }
                is DxfEntity.Arc -> {
                    arcs.add(e)
                    arcColList.add(col)
                }
                is DxfEntity.Text -> {
                    texts.add(e)
                    textColList.add(col)
                }
                is DxfEntity.Point -> {
                    points.add(e)
                    pointColList.add(col)
                }
            }
        }

        val fullBatches = ArrayList<ColorSegBatch>(buckets.size)
        for ((col, fb) in buckets) {
            if (fb.size >= 4) {
                val trimmed = if (fb.size == fb.data.size) fb.data else fb.data.copyOf(fb.size)
                fullBatches.add(ColorSegBatch(col, trimmed, fb.size))
            }
        }

        // Build ~24K-segment LOD batches for 60-120 FPS active pan/zoom
        val lodTarget = 24_000
        val lodBatches = if (totalSegs <= lodTarget) {
            fullBatches
        } else {
            val stride = (totalSegs / lodTarget).coerceAtLeast(2)
            val list = ArrayList<ColorSegBatch>(fullBatches.size)
            for (batch in fullBatches) {
                val segCount = batch.count / 4
                val est = (segCount / stride + 1) * 4
                val out = FloatArray(est)
                var outPos = 0
                var s = 0
                while (s < segCount) {
                    val src = s * 4
                    if (outPos + 4 <= out.size) {
                        out[outPos] = batch.segs[src]
                        out[outPos + 1] = batch.segs[src + 1]
                        out[outPos + 2] = batch.segs[src + 2]
                        out[outPos + 3] = batch.segs[src + 3]
                        outPos += 4
                    }
                    s += stride
                }
                if (outPos >= 4) {
                    list.add(ColorSegBatch(batch.color, out, outPos))
                }
            }
            list
        }

        return RenderCache(
            originX = ox,
            originY = oy,
            totalSegments = totalSegs,
            fullBatches = fullBatches,
            lodBatches = lodBatches,
            circles = circles,
            circleColors = IntArray(circleColList.size) { circleColList[it] },
            arcs = arcs,
            arcColors = IntArray(arcColList.size) { arcColList[it] },
            texts = texts,
            textColors = IntArray(textColList.size) { textColList[it] },
            points = points,
            pointColors = IntArray(pointColList.size) { pointColList[it] }
        )
    }

    var toolMode: ToolMode = ToolMode.NONE
        set(value) {
            field = value
            clearTools()
            when (value) {
                ToolMode.DISTANCE -> onHudChanged?.invoke("Mesafe açık — 2 noktaya dokunun (köşeye yakalar)", false)
                ToolMode.AREA -> onHudChanged?.invoke("Alan açık — köşelere dokunun (en az 3 nokta)", false)
                ToolMode.COORD -> onHudChanged?.invoke("Koordinat açık — noktaya dokunun (köşeye yakalar)", false)
                ToolMode.NONE -> onHudChanged?.invoke(null, false)
            }
            invalidate()
        }

    var onHudChanged: ((String?, Boolean) -> Unit)? = null
    var onCoordinatePicked: ((Double, Double) -> Unit)? = null

    private var scale = 1.0
    private var offsetX = 0.0
    private var offsetY = 0.0
    private var rotationDeg = 0.0

    private var activeTouchMode = 0
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastSpan = 0f
    private var lastAngle = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f

    private var distP1: DxfPoint? = null
    private var distP2: DxfPoint? = null

    private val areaPoints = ArrayList<DxfPoint>()
    private val areaPath = Path()

    private var highlightPoint: DxfPoint? = null
    private var highlightLabel: String? = null

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 24f
    }

    private val measureLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 176, 32)
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }

    private val areaFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 0, 194, 168)
        style = Paint.Style.FILL
    }

    private val measureDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 194, 168)
        style = Paint.Style.FILL
    }

    private val vertexLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val highlightRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 82, 82)
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val highlightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(60, 255, 82, 82)
        style = Paint.Style.FILL
    }

    private val arcRect = RectF()

    fun clearTools() {
        distP1 = null
        distP2 = null
        areaPoints.clear()
        when (toolMode) {
            ToolMode.DISTANCE -> onHudChanged?.invoke("Mesafe açık — 2 noktaya dokunun (köşeye yakalar)", false)
            ToolMode.AREA -> onHudChanged?.invoke("Alan açık — köşelere dokunun (en az 3 nokta)", false)
            ToolMode.COORD -> onHudChanged?.invoke("Koordinat açık — noktaya dokunun (köşeye yakalar)", false)
            ToolMode.NONE -> onHudChanged?.invoke(null, false)
        }
        invalidate()
    }

    fun undoLastPoint() {
        when (toolMode) {
            ToolMode.DISTANCE -> {
                if (distP2 != null) {
                    distP2 = null
                    onHudChanged?.invoke("1. nokta seçildi — 2. noktaya dokunun", true)
                } else if (distP1 != null) {
                    distP1 = null
                    onHudChanged?.invoke("Mesafe açık — 2 noktaya dokunun (köşeye yakalar)", false)
                }
            }
            ToolMode.AREA -> {
                if (areaPoints.isNotEmpty()) {
                    areaPoints.removeAt(areaPoints.size - 1)
                    updateAreaHud()
                }
            }
            ToolMode.COORD -> {
                highlightPoint = null
                highlightLabel = null
                onHudChanged?.invoke("Koordinat açık — noktaya dokunun (köşeye yakalar)", false)
            }
            ToolMode.NONE -> Unit
        }
        invalidate()
    }

    fun focusOnWorldPoint(wx: Double, wy: Double, label: String, approxTextHeight: Double = 2.0) {
        val doc = document ?: return
        highlightPoint = DxfPoint(wx, wy)
        highlightLabel = label
        if (width <= 0 || height <= 0) {
            post { focusOnWorldPoint(wx, wy, label, approxTextHeight) }
            return
        }
        val targetSpan = (approxTextHeight * 24.0).coerceIn(
            (doc.bounds.width.coerceAtLeast(doc.bounds.height) * 0.015).coerceAtLeast(10.0),
            doc.bounds.width.coerceAtLeast(doc.bounds.height) * 0.35
        )
        val desiredScale = (min(width, height) / targetSpan).coerceIn(scale.coerceAtLeast(1e-6), 50000.0)
        scale = desiredScale
        val rad = Math.toRadians(rotationDeg)
        val cosR = cos(rad)
        val sinR = sin(rad)
        val rx = (wx * scale) * cosR - (-wy * scale) * sinR
        val ry = (wx * scale) * sinR + (-wy * scale) * cosR
        offsetX = width * 0.5 - rx
        offsetY = height * 0.5 - ry
        invalidate()
    }

    fun fitToScreen() {
        val doc = document ?: return
        if (width <= 0 || height <= 0) {
            post { fitToScreen() }
            return
        }
        rotationDeg = 0.0
        val pad = 48.0
        val sx = (width - pad * 2) / doc.bounds.width
        val sy = (height - pad * 2) / doc.bounds.height
        scale = min(sx, sy).coerceIn(1e-6, 1e6)
        offsetX = width * 0.5 - doc.bounds.centerX * scale
        offsetY = height * 0.5 + doc.bounds.centerY * scale
        invalidate()
    }

    fun rotateBy(deltaDeg: Double) {
        if (width <= 0 || height <= 0) return
        val cx = width * 0.5
        val cy = height * 0.5
        val rad = Math.toRadians(deltaDeg)
        val cosD = cos(rad)
        val sinD = sin(rad)
        val dx = offsetX - cx
        val dy = offsetY - cy
        offsetX = cx + dx * cosD - dy * sinD
        offsetY = cy + dx * sinD + dy * cosD
        rotationDeg = (rotationDeg + deltaDeg) % 360.0
        invalidate()
    }

    private fun worldToScreen(wx: Double, wy: Double): Pair<Float, Float> {
        val rad = Math.toRadians(rotationDeg)
        val cosR = cos(rad)
        val sinR = sin(rad)
        val vx = wx * scale
        val vy = -wy * scale
        val sx = (vx * cosR - vy * sinR + offsetX).toFloat()
        val sy = (vx * sinR + vy * cosR + offsetY).toFloat()
        return Pair(sx, sy)
    }

    private fun screenToWorld(sx: Float, sy: Float): DxfPoint {
        val rad = Math.toRadians(-rotationDeg)
        val cosR = cos(rad)
        val sinR = sin(rad)
        val dx = sx - offsetX
        val dy = sy - offsetY
        val rx = dx * cosR - dy * sinR
        val ry = dx * sinR + dy * cosR
        return DxfPoint(rx / scale, -ry / scale)
    }

    private fun snapToNearestVertex(screenX: Float, screenY: Float): DxfPoint {
        val doc = document ?: return screenToWorld(screenX, screenY)
        val snapRadiusPx = 44f
        var bestDist = snapRadiusPx
        var bestPt: DxfPoint? = null

        val worldTap = screenToWorld(screenX, screenY)
        val worldRadius = (snapRadiusPx / scale) * 1.35
        val minWx = worldTap.x - worldRadius
        val maxWx = worldTap.x + worldRadius
        val minWy = worldTap.y - worldRadius
        val maxWy = worldTap.y + worldRadius

        val rad = Math.toRadians(rotationDeg)
        val cosR = cos(rad)
        val sinR = sin(rad)

        fun check(wx: Double, wy: Double) {
            if (wx < minWx || wx > maxWx || wy < minWy || wy > maxWy) return
            val px = ((wx * scale) * cosR - (-wy * scale) * sinR + offsetX).toFloat()
            val py = ((wx * scale) * sinR + (-wy * scale) * cosR + offsetY).toFloat()
            if (abs(px - screenX) > bestDist || abs(py - screenY) > bestDist) return
            val d = hypot(px - screenX, py - screenY)
            if (d < bestDist) {
                bestDist = d
                bestPt = DxfPoint(wx, wy)
            }
        }

        val entities = doc.entities
        for (i in entities.indices) {
            val e = entities[i]
            if (doc.layers[e.layer]?.visible == false) continue
            when (e) {
                is DxfEntity.Line -> {
                    check(e.x1, e.y1)
                    check(e.x2, e.y2)
                }
                is DxfEntity.Polyline -> {
                    val coords = e.coords
                    var k = 0
                    while (k + 1 < coords.size) {
                        check(coords[k], coords[k + 1])
                        k += 2
                    }
                }
                is DxfEntity.Circle -> check(e.cx, e.cy)
                is DxfEntity.Arc -> check(e.cx, e.cy)
                is DxfEntity.Text -> Unit
                is DxfEntity.Point -> check(e.x, e.y)
            }
        }
        return bestPt ?: worldTap
    }

    private fun updateAreaHud() {
        val n = areaPoints.size
        if (n == 0) {
            onHudChanged?.invoke("Alan açık — köşelere dokunun (en az 3 nokta)", false)
            return
        }
        if (n < 3) {
            onHudChanged?.invoke("$n nokta seçildi — en az 3 köşe seçin", true)
            return
        }
        var sum = 0.0
        var perimeter = 0.0
        for (i in 0 until n) {
            val p1 = areaPoints[i]
            val p2 = areaPoints[(i + 1) % n]
            sum += (p1.x * p2.y) - (p2.x * p1.y)
            perimeter += hypot(p2.x - p1.x, p2.y - p1.y)
        }
        val area = abs(sum) * 0.5
        onHudChanged?.invoke(
            String.format("Alan: %.2f m²  |  Çevre: %.2f  (%d köşe)", area, perimeter, n),
            true
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(if (darkBackground) Color.rgb(18, 22, 28) else Color.rgb(248, 250, 252))

        val doc = document ?: return
        val cache = renderCache
        val wF = width.toFloat()
        val hF = height.toFloat()
        val margin = 80f

        val rad = Math.toRadians(rotationDeg)
        val cosR = cos(rad)
        val sinR = sin(rad)

        if (cache != null) {
            // Fast 32-bit Float affine transform relative to (originX, originY)
            // sx = (wx - ox) * m00 + (wy - oy) * m01 + tx
            // sy = (wx - ox) * m10 + (wy - oy) * m11 + ty
            val m00 = (scale * cosR).toFloat()
            val m01 = (scale * sinR).toFloat()
            val m10 = (scale * sinR).toFloat()
            val m11 = (-scale * cosR).toFloat()
            val tx = ((cache.originX * scale) * cosR - (-cache.originY * scale) * sinR + offsetX).toFloat()
            val ty = ((cache.originX * scale) * sinR + (-cache.originY * scale) * cosR + offsetY).toFloat()

            val isPanning = activeTouchMode != 0
            val batches = if (isPanning) cache.lodBatches else cache.fullBatches
            val minSegPx = when {
                isPanning -> 1.5f
                cache.totalSegments > 100_000 -> 1.15f
                cache.totalSegments > 30_000 -> 0.8f
                else -> 0.5f
            }
            val segBudget = if (isPanning) 28_000 else 160_000
            var segsDrawn = 0
            val scratch = lineScratch
            val scratchCap = scratch.size
            val minXClip = -margin
            val maxXClip = wF + margin
            val minYClip = -margin
            val maxYClip = hF + margin

            // 1. Batched lines & polylines (zero allocations, 1 JNI call per 4,096 segments!)
            for (bIdx in batches.indices) {
                if (segsDrawn >= segBudget) break
                val batch = batches[bIdx]
                strokePaint.color = batch.color
                val segs = batch.segs
                val count = batch.count
                var sPos = 0
                var i = 0
                while (i + 3 < count) {
                    val ax = segs[i]
                    val ay = segs[i + 1]
                    val bx = segs[i + 2]
                    val by = segs[i + 3]
                    i += 4

                    val x1 = ax * m00 + ay * m01 + tx
                    val x2 = bx * m00 + by * m01 + tx
                    if ((x1 < minXClip && x2 < minXClip) || (x1 > maxXClip && x2 > maxXClip)) continue

                    val y1 = ax * m10 + ay * m11 + ty
                    val y2 = bx * m10 + by * m11 + ty
                    if ((y1 < minYClip && y2 < minYClip) || (y1 > maxYClip && y2 > maxYClip)) continue

                    if (abs(x2 - x1) < minSegPx && abs(y2 - y1) < minSegPx) continue

                    scratch[sPos] = x1
                    scratch[sPos + 1] = y1
                    scratch[sPos + 2] = x2
                    scratch[sPos + 3] = y2
                    sPos += 4
                    segsDrawn++
                    if (sPos >= scratchCap) {
                        canvas.drawLines(scratch, 0, sPos, strokePaint)
                        sPos = 0
                        if (segsDrawn >= segBudget) break
                    }
                }
                if (sPos > 0) {
                    canvas.drawLines(scratch, 0, sPos, strokePaint)
                }
            }

            // 2. Circles
            val circles = cache.circles
            val circleCols = cache.circleColors
            val cStep = if (isPanning && circles.size > 2000) (circles.size / 1500).coerceAtLeast(2) else 1
            var ci = 0
            while (ci < circles.size) {
                val c = circles[ci]
                val rx = (c.cx - cache.originX).toFloat()
                val ry = (c.cy - cache.originY).toFloat()
                val cx = rx * m00 + ry * m01 + tx
                val cy = rx * m10 + ry * m11 + ty
                val r = (c.radius * scale).toFloat()
                if (r >= 0.8f && cx + r >= minXClip && cx - r <= maxXClip && cy + r >= minYClip && cy - r <= maxYClip) {
                    strokePaint.color = circleCols[ci]
                    canvas.drawCircle(cx, cy, r, strokePaint)
                }
                ci += cStep
            }

            // 3. Arcs
            val arcs = cache.arcs
            val arcCols = cache.arcColors
            val aStep = if (isPanning && arcs.size > 2000) (arcs.size / 1500).coerceAtLeast(2) else 1
            var ai = 0
            while (ai < arcs.size) {
                val a = arcs[ai]
                val rx = (a.cx - cache.originX).toFloat()
                val ry = (a.cy - cache.originY).toFloat()
                val cx = rx * m00 + ry * m01 + tx
                val cy = rx * m10 + ry * m11 + ty
                val r = (a.radius * scale).toFloat()
                if (r >= 0.8f && cx + r >= minXClip && cx - r <= maxXClip && cy + r >= minYClip && cy - r <= maxYClip) {
                    strokePaint.color = arcCols[ai]
                    arcRect.set(cx - r, cy - r, cx + r, cy + r)
                    var sweep = a.endAngleDeg - a.startAngleDeg
                    if (sweep <= 0.0) sweep += 360.0
                    val startCanvas = (-(a.startAngleDeg) + rotationDeg).toFloat()
                    canvas.drawArc(arcRect, startCanvas, (-sweep).toFloat(), false, strokePaint)
                }
                ai += aStep
            }

            // 4. Text labels (skipped during active pan/zoom, capped at 350 visible labels for smooth Skia)
            if (!isPanning) {
                val texts = cache.texts
                val textCols = cache.textColors
                var textsDrawn = 0
                val maxTexts = 350
                for (ti in texts.indices) {
                    if (textsDrawn >= maxTexts) break
                    val t = texts[ti]
                    val pxSize = (t.height * scale).toFloat()
                    if (pxSize < 8f) continue
                    val rx = (t.x - cache.originX).toFloat()
                    val ry = (t.y - cache.originY).toFloat()
                    val sxT = rx * m00 + ry * m01 + tx
                    val syT = rx * m10 + ry * m11 + ty
                    if (sxT < -200f || sxT > wF + 200f || syT < -200f || syT > hF + 200f) continue
                    textPaint.color = textCols[ti]
                    textPaint.textSize = pxSize.coerceAtMost(96f)
                    val rot = (-t.rotationDeg + rotationDeg).toFloat()
                    if (abs(rot) < 0.2f) {
                        canvas.drawText(t.text, sxT, syT, textPaint)
                    } else {
                        canvas.save()
                        canvas.translate(sxT, syT)
                        canvas.rotate(rot)
                        canvas.drawText(t.text, 0f, 0f, textPaint)
                        canvas.restore()
                    }
                    textsDrawn++
                }
            }

            // 5. Points (stride-capped during pan/zoom)
            val points = cache.points
            val pointCols = cache.pointColors
            val pStep = when {
                isPanning && points.size > 3000 -> (points.size / 2000).coerceAtLeast(2)
                !isPanning && points.size > 12_000 -> (points.size / 12_000).coerceAtLeast(1)
                else -> 1
            }
            var pi = 0
            var ptsDrawn = 0
            while (pi < points.size && ptsDrawn < 8_000) {
                val pt = points[pi]
                val rx = (pt.x - cache.originX).toFloat()
                val ry = (pt.y - cache.originY).toFloat()
                val px = rx * m00 + ry * m01 + tx
                val py = rx * m10 + ry * m11 + ty
                if (px >= minXClip && px <= maxXClip && py >= minYClip && py <= maxYClip) {
                    strokePaint.color = pointCols[pi]
                    if (pt.name.isNotEmpty()) {
                        canvas.drawLine(px - 4f, py, px + 4f, py, strokePaint)
                        canvas.drawLine(px, py - 4f, px, py + 4f, strokePaint)
                        if (!isPanning && scale > 0.5 && ptsDrawn < 250) {
                            textPaint.color = pointCols[pi]
                            textPaint.textSize = 20f
                            canvas.drawText(pt.name, px + 6f, py - 4f, textPaint)
                        }
                    } else {
                        canvas.drawPoint(px, py, strokePaint)
                    }
                    ptsDrawn++
                }
                pi += pStep
            }
        } else {
            // Brief placeholder while async RenderCache builds for huge drawings
            textPaint.color = if (darkBackground) Color.rgb(180, 195, 210) else Color.rgb(60, 75, 90)
            textPaint.textSize = 34f
            canvas.drawText("Çizim hazırlanıyor...", wF * 0.5f - 140f, hF * 0.5f, textPaint)
        }

        // Draw search / coordinate highlight ring
        highlightPoint?.let { hp ->
            val (hx, hy) = worldToScreen(hp.x, hp.y)
            canvas.drawCircle(hx, hy, 26f, highlightFillPaint)
            canvas.drawCircle(hx, hy, 26f, highlightRingPaint)
            canvas.drawCircle(hx, hy, 7f, measureDotPaint)
            highlightLabel?.let { lbl ->
                textPaint.color = Color.rgb(255, 110, 110)
                textPaint.textSize = 28f
                canvas.drawText(lbl, hx + 32f, hy + 10f, textPaint)
            }
        }

        // Draw DISTANCE measurement overlay
        val p1 = distP1
        val p2 = distP2
        if (p1 != null) {
            val (x1, y1) = worldToScreen(p1.x, p1.y)
            if (p2 != null) {
                val (x2, y2) = worldToScreen(p2.x, p2.y)
                canvas.drawLine(x1, y1, x2, y2, measureLinePaint)
                canvas.drawCircle(x2, y2, 12f, measureDotPaint)
                canvas.drawText("2", x2, y2 - 18f, vertexLabelPaint)
            }
            canvas.drawCircle(x1, y1, 12f, measureDotPaint)
            canvas.drawText("1", x1, y1 - 18f, vertexLabelPaint)
        }

        // Draw AREA polygon overlay
        if (areaPoints.isNotEmpty()) {
            areaPath.reset()
            for (i in areaPoints.indices) {
                val (ax, ay) = worldToScreen(areaPoints[i].x, areaPoints[i].y)
                if (i == 0) areaPath.moveTo(ax, ay) else areaPath.lineTo(ax, ay)
            }
            if (areaPoints.size >= 3) {
                areaPath.close()
                canvas.drawPath(areaPath, areaFillPaint)
            }
            canvas.drawPath(areaPath, measureLinePaint)
            for (i in areaPoints.indices) {
                val (ax, ay) = worldToScreen(areaPoints[i].x, areaPoints[i].y)
                canvas.drawCircle(ax, ay, 11f, measureDotPaint)
                canvas.drawText("${i + 1}", ax, ay - 16f, vertexLabelPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (document == null) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeTouchMode = 1
                lastX = event.x
                lastY = event.y
                downX = event.x
                downY = event.y
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    activeTouchMode = 2
                    lastSpan = span(event)
                    lastAngle = angle(event)
                    lastMidX = (event.getX(0) + event.getX(1)) * 0.5f
                    lastMidY = (event.getY(0) + event.getY(1)) * 0.5f
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (activeTouchMode == 1 && event.pointerCount == 1) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    offsetX += dx
                    offsetY += dy
                    lastX = event.x
                    lastY = event.y
                    invalidate()
                } else if (activeTouchMode == 2 && event.pointerCount >= 2) {
                    val curSpan = span(event)
                    val curAngle = angle(event)
                    val curMidX = (event.getX(0) + event.getX(1)) * 0.5f
                    val curMidY = (event.getY(0) + event.getY(1)) * 0.5f

                    offsetX += (curMidX - lastMidX)
                    offsetY += (curMidY - lastMidY)

                    if (lastSpan > 10f && curSpan > 10f) {
                        val factor = (curSpan / lastSpan).toDouble()
                        val newScale = (scale * factor).coerceIn(1e-6, 1e6)
                        val realFactor = newScale / scale
                        offsetX = curMidX + (offsetX - curMidX) * realFactor
                        offsetY = curMidY + (offsetY - curMidY) * realFactor
                        scale = newScale
                    }

                    val dAng = curAngle - lastAngle
                    if (abs(dAng) < 35f && abs(dAng) > 0.25f) {
                        val rad = Math.toRadians(dAng.toDouble())
                        val cosD = cos(rad)
                        val sinD = sin(rad)
                        val dx = offsetX - curMidX
                        val dy = offsetY - curMidY
                        offsetX = curMidX + dx * cosD - dy * sinD
                        offsetY = curMidY + dx * sinD + dy * cosD
                        rotationDeg = (rotationDeg + dAng) % 360.0
                    }

                    lastSpan = curSpan
                    lastAngle = curAngle
                    lastMidX = curMidX
                    lastMidY = curMidY
                    invalidate()
                }
            }

            MotionEvent.ACTION_UP -> {
                val wasTap = activeTouchMode == 1 && hypot(event.x - downX, event.y - downY) < 18f
                activeTouchMode = 0
                if (wasTap && toolMode != ToolMode.NONE) {
                    val pt = snapToNearestVertex(event.x, event.y)
                    when (toolMode) {
                        ToolMode.DISTANCE -> {
                            if (distP1 == null || distP2 != null) {
                                distP1 = pt
                                distP2 = null
                                onHudChanged?.invoke("1. nokta seçildi — 2. noktaya dokunun", true)
                            } else {
                                distP2 = pt
                                val p1 = distP1!!
                                val dx = pt.x - p1.x
                                val dy = pt.y - p1.y
                                val dist = hypot(dx, dy)
                                onHudChanged?.invoke(
                                    String.format("Mesafe: %.3f  (ΔX=%.2f, ΔY=%.2f)", dist, dx, dy),
                                    true
                                )
                            }
                        }
                        ToolMode.AREA -> {
                            areaPoints.add(pt)
                            updateAreaHud()
                        }
                        ToolMode.COORD -> {
                            highlightPoint = pt
                            highlightLabel = String.format("X:%.2f Y:%.2f", pt.x, pt.y)
                            onHudChanged?.invoke(
                                String.format("X: %.3f  |  Y: %.3f  (panoya kopyalandı)", pt.x, pt.y),
                                true
                            )
                            onCoordinatePicked?.invoke(pt.x, pt.y)
                        }
                        ToolMode.NONE -> Unit
                    }
                }
                invalidate()
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount <= 2) {
                    activeTouchMode = 0
                    invalidate()
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                activeTouchMode = 0
                invalidate()
            }
        }
        return true
    }

    private fun span(e: MotionEvent): Float = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    private fun angle(e: MotionEvent): Float =
        Math.toDegrees(atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
}
