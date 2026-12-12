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

    var document: DxfDocument? = null
        set(value) {
            field = value
            clearTools()
            highlightPoint = null
            highlightLabel = null
            fitToScreen()
        }

    var darkBackground: Boolean = true
        set(value) {
            field = value
            invalidate()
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
            ToolMode.DISTANCE -> onHudChanged?.invoke("Mesafe açık — 2 noktaya dokunun", false)
            ToolMode.AREA -> onHudChanged?.invoke("Alan açık — köşelere dokunun (en az 3 nokta)", false)
            ToolMode.COORD -> {
                highlightPoint = null
                highlightLabel = null
                onHudChanged?.invoke("Koordinat açık — noktaya dokunun (köşeye yakalar)", false)
            }
            ToolMode.NONE -> onHudChanged?.invoke(null, false)
        }
        invalidate()
    }

    fun undoLastPoint() {
        when (toolMode) {
            ToolMode.AREA -> {
                if (areaPoints.isNotEmpty()) {
                    areaPoints.removeAt(areaPoints.lastIndex)
                    updateAreaHud()
                    invalidate()
                }
            }
            ToolMode.DISTANCE -> {
                if (distP2 != null) {
                    distP2 = null
                    onHudChanged?.invoke("1. nokta seçildi — 2. noktaya dokunun", true)
                } else if (distP1 != null) {
                    distP1 = null
                    onHudChanged?.invoke("Mesafe açık — 2 noktaya dokunun", false)
                }
                invalidate()
            }
            ToolMode.COORD -> {
                highlightPoint = null
                highlightLabel = null
                onHudChanged?.invoke("Koordinat açık — noktaya dokunun (köşeye yakalar)", false)
                invalidate()
            }
            ToolMode.NONE -> Unit
        }
    }

    fun focusOnWorldPoint(wx: Double, wy: Double, label: String, approxTextHeight: Double = 2.0) {
        val doc = document ?: return
        highlightPoint = DxfPoint(wx, wy)
        highlightLabel = label

        val targetScale = if (approxTextHeight > 1e-4) {
            (40.0 / approxTextHeight).coerceIn(
                (min(width, height) * 0.5) / maxOf(doc.bounds.width, doc.bounds.height, 1.0),
                1e6
            )
        } else {
            scale.coerceAtLeast((min(width, height) * 4.0) / maxOf(doc.bounds.width, doc.bounds.height, 1.0))
        }
        scale = maxOf(scale, targetScale)

        val rad = Math.toRadians(rotationDeg)
        val c = cos(rad)
        val s = sin(rad)
        val sx0 = wx * scale
        val sy0 = -wy * scale
        offsetX = width * 0.5 - (sx0 * c - sy0 * s)
        offsetY = height * 0.5 - (sx0 * s + sy0 * c)

        onHudChanged?.invoke("Bulundu: \"$label\"", false)
        invalidate()
    }

    fun fitToScreen() {
        val doc = document ?: return
        if (width <= 0 || height <= 0) {
            post { fitToScreen() }
            return
        }
        rotationDeg = 0.0
        val pad = 0.88
        val sx = (width * pad) / doc.bounds.width
        val sy = (height * pad) / doc.bounds.height
        scale = min(sx, sy).coerceIn(1e-6, 1e6)
        offsetX = width * 0.5 - doc.bounds.centerX * scale
        offsetY = height * 0.5 + doc.bounds.centerY * scale
        invalidate()
    }

    fun rotateBy(deltaDeg: Double) {
        if (document == null) return
        val cx = width * 0.5
        val cy = height * 0.5
        val rad = Math.toRadians(deltaDeg)
        val c = cos(rad)
        val s = sin(rad)
        val dx = offsetX - cx
        val dy = offsetY - cy
        offsetX = cx + dx * c - dy * s
        offsetY = cy + dx * s + dy * c
        rotationDeg = (rotationDeg + deltaDeg) % 360.0
        invalidate()
    }

    private fun worldToScreen(wx: Double, wy: Double): Pair<Float, Float> {
        val rad = Math.toRadians(rotationDeg)
        val c = cos(rad)
        val s = sin(rad)
        val sx0 = wx * scale
        val sy0 = -wy * scale
        val rx = sx0 * c - sy0 * s + offsetX
        val ry = sx0 * s + sy0 * c + offsetY
        return Pair(rx.toFloat(), ry.toFloat())
    }

    private fun screenToWorld(sx: Float, sy: Float): DxfPoint {
        val rad = Math.toRadians(-rotationDeg)
        val c = cos(rad)
        val s = sin(rad)
        val dx = sx - offsetX
        val dy = sy - offsetY
        val ux = (dx * c - dy * s) / scale
        val uy = -(dx * s + dy * c) / scale
        return DxfPoint(ux, uy)
    }

    private fun snapToNearestVertex(screenX: Float, screenY: Float): DxfPoint {
        val doc = document ?: return screenToWorld(screenX, screenY)
        val snapRadiusPx = 44f
        var bestDist = snapRadiusPx
        var bestPt: DxfPoint? = null

        val rad = Math.toRadians(rotationDeg)
        val cosR = cos(rad)
        val sinR = sin(rad)

        fun check(wx: Double, wy: Double) {
            val px = ((wx * scale) * cosR - (-wy * scale) * sinR + offsetX).toFloat()
            val py = ((wx * scale) * sinR + (-wy * scale) * cosR + offsetY).toFloat()
            if (abs(px - screenX) > bestDist || abs(py - screenY) > bestDist) return
            val d = hypot(px - screenX, py - screenY)
            if (d < bestDist) {
                bestDist = d
                bestPt = DxfPoint(wx, wy)
            }
        }

        for (e in doc.entities) {
            if (doc.layers[e.layer]?.visible == false) continue
            when (e) {
                is DxfEntity.Line -> {
                    check(e.x1, e.y1)
                    check(e.x2, e.y2)
                }
                is DxfEntity.Polyline -> {
                    var k = 0
                    while (k + 1 < e.coords.size) {
                        check(e.coords[k], e.coords[k + 1])
                        k += 2
                    }
                }
                is DxfEntity.Circle -> check(e.cx, e.cy)
                is DxfEntity.Arc -> check(e.cx, e.cy)
                is DxfEntity.Text -> Unit
                is DxfEntity.Point -> check(e.x, e.y)
            }
        }
        return bestPt ?: screenToWorld(screenX, screenY)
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
        val rad = Math.toRadians(rotationDeg)
        val cosR = cos(rad)
        val sinR = sin(rad)

        fun sx(wx: Double, wy: Double): Float = ((wx * scale) * cosR - (-wy * scale) * sinR + offsetX).toFloat()
        fun sy(wx: Double, wy: Double): Float = ((wx * scale) * sinR + (-wy * scale) * cosR + offsetY).toFloat()

        val wF = width.toFloat()
        val hF = height.toFloat()
        val margin = 100f

        // Smooth LOD: during active touch pan/zoom on huge drawings, stride-render for 60-120fps
        val total = doc.entities.size
        val step = if (activeTouchMode != 0 && total > 25_000) {
            (total / 18_000).coerceAtLeast(2)
        } else {
            1
        }

        var idx = 0
        while (idx < total) {
            val e = doc.entities[idx]
            idx += step

            val layer = doc.layers[e.layer]
            if (layer != null && !layer.visible) continue

            val ci = if (e.colorIndex == 256) (layer?.colorIndex ?: 7) else e.colorIndex
            val color = AciColors.resolve(ci, darkBackground)

            when (e) {
                is DxfEntity.Line -> {
                    val x1 = sx(e.x1, e.y1)
                    val y1 = sy(e.x1, e.y1)
                    val x2 = sx(e.x2, e.y2)
                    val y2 = sy(e.x2, e.y2)
                    if ((x1 < -margin && x2 < -margin) || (x1 > wF + margin && x2 > wF + margin) ||
                        (y1 < -margin && y2 < -margin) || (y1 > hF + margin && y2 > hF + margin)
                    ) continue
                    if (abs(x2 - x1) < 0.7f && abs(y2 - y1) < 0.7f) continue
                    strokePaint.color = color
                    canvas.drawLine(x1, y1, x2, y2, strokePaint)
                }
                is DxfEntity.Polyline -> {
                    val coords = e.coords
                    if (coords.size < 4) continue
                    strokePaint.color = color
                    var prevX = sx(coords[0], coords[1])
                    var prevY = sy(coords[0], coords[1])
                    val firstX = prevX
                    val firstY = prevY
                    var k = 2
                    while (k + 1 < coords.size) {
                        val curX = sx(coords[k], coords[k + 1])
                        val curY = sy(coords[k], coords[k + 1])
                        if (!((prevX < -margin && curX < -margin) || (prevX > wF + margin && curX > wF + margin) ||
                                (prevY < -margin && curY < -margin) || (prevY > hF + margin && curY > hF + margin))
                        ) {
                            canvas.drawLine(prevX, prevY, curX, curY, strokePaint)
                        }
                        prevX = curX
                        prevY = curY
                        k += 2
                    }
                    if (e.closed) {
                        canvas.drawLine(prevX, prevY, firstX, firstY, strokePaint)
                    }
                }
                is DxfEntity.Circle -> {
                    val cx = sx(e.cx, e.cy)
                    val cy = sy(e.cx, e.cy)
                    val r = (e.radius * scale).toFloat()
                    if (r < 0.7f || cx + r < -margin || cx - r > wF + margin || cy + r < -margin || cy - r > hF + margin) continue
                    strokePaint.color = color
                    canvas.drawCircle(cx, cy, r, strokePaint)
                }
                is DxfEntity.Arc -> {
                    val cx = sx(e.cx, e.cy)
                    val cy = sy(e.cx, e.cy)
                    val r = (e.radius * scale).toFloat()
                    if (r < 0.7f || cx + r < -margin || cx - r > wF + margin || cy + r < -margin || cy - r > hF + margin) continue
                    strokePaint.color = color
                    arcRect.set(cx - r, cy - r, cx + r, cy + r)
                    var sweep = e.endAngleDeg - e.startAngleDeg
                    if (sweep <= 0.0) sweep += 360.0
                    val startCanvas = (-(e.startAngleDeg) + rotationDeg).toFloat()
                    canvas.drawArc(arcRect, startCanvas, (-sweep).toFloat(), false, strokePaint)
                }
                is DxfEntity.Text -> {
                    if (step > 1) continue
                    val pxSize = (e.height * scale).toFloat()
                    if (pxSize < 7f) continue
                    val tx = sx(e.x, e.y)
                    val ty = sy(e.x, e.y)
                    if (tx < -200f || tx > wF + 200f || ty < -200f || ty > hF + 200f) continue
                    textPaint.color = color
                    textPaint.textSize = pxSize.coerceAtMost(96f)
                    canvas.save()
                    canvas.translate(tx, ty)
                    canvas.rotate((-e.rotationDeg + rotationDeg).toFloat())
                    canvas.drawText(e.text, 0f, 0f, textPaint)
                    canvas.restore()
                }
                is DxfEntity.Point -> {
                    val px = sx(e.x, e.y)
                    val py = sy(e.x, e.y)
                    if (px < -margin || px > wF + margin || py < -margin || py > hF + margin) continue
                    strokePaint.color = color
                    if (e.name.isNotEmpty()) {
                        canvas.drawLine(px - 4f, py, px + 4f, py, strokePaint)
                        canvas.drawLine(px, py - 4f, px, py + 4f, strokePaint)
                        if (step == 1 && scale > 0.5) {
                            textPaint.color = color
                            textPaint.textSize = 20f
                            canvas.drawText(e.name, px + 6f, py - 4f, textPaint)
                        }
                    } else {
                        canvas.drawPoint(px, py, strokePaint)
                    }
                }
            }
        }

        // Draw search highlight target ring
        val hp = highlightPoint
        if (hp != null) {
            val (hx, hy) = worldToScreen(hp.x, hp.y)
            canvas.drawCircle(hx, hy, 42f, highlightFillPaint)
            canvas.drawCircle(hx, hy, 42f, highlightRingPaint)
            canvas.drawLine(hx - 56f, hy, hx - 26f, hy, highlightRingPaint)
            canvas.drawLine(hx + 26f, hy, hx + 56f, hy, highlightRingPaint)
            canvas.drawLine(hx, hy - 56f, hx, hy - 26f, highlightRingPaint)
            canvas.drawLine(hx, hy + 26f, hx, hy + 56f, highlightRingPaint)
        }

        // Draw distance overlay
        val p1 = distP1
        if (p1 != null) {
            val (x1, y1) = worldToScreen(p1.x, p1.y)
            canvas.drawCircle(x1, y1, 11f, measureDotPaint)
            val p2 = distP2
            if (p2 != null) {
                val (x2, y2) = worldToScreen(p2.x, p2.y)
                canvas.drawLine(x1, y1, x2, y2, measureLinePaint)
                canvas.drawCircle(x2, y2, 11f, measureDotPaint)
            }
        }

        // Draw polygon area overlay
        if (areaPoints.isNotEmpty()) {
            areaPath.reset()
            val screenPts = areaPoints.map { worldToScreen(it.x, it.y) }
            areaPath.moveTo(screenPts[0].first, screenPts[0].second)
            for (i in 1 until screenPts.size) {
                areaPath.lineTo(screenPts[i].first, screenPts[i].second)
            }
            if (screenPts.size >= 3) {
                areaPath.close()
                canvas.drawPath(areaPath, areaFillPaint)
            }
            canvas.drawPath(areaPath, measureLinePaint)
            for ((i, sp) in screenPts.withIndex()) {
                canvas.drawCircle(sp.first, sp.second, 13f, measureDotPaint)
                canvas.drawText("${i + 1}", sp.first, sp.second + 7f, vertexLabelPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (document == null) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeTouchMode = 1
                lastX = event.x
                lastY = event.y
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    activeTouchMode = 2
                    lastSpan = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))
                    lastAngle = Math.toDegrees(
                        atan2((event.getY(1) - event.getY(0)).toDouble(), (event.getX(1) - event.getX(0)).toDouble())
                    ).toFloat()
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
                    val span = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))
                    val midX = (event.getX(0) + event.getX(1)) * 0.5f
                    val midY = (event.getY(0) + event.getY(1)) * 0.5f
                    val angle = Math.toDegrees(
                        atan2((event.getY(1) - event.getY(0)).toDouble(), (event.getX(1) - event.getX(0)).toDouble())
                    ).toFloat()

                    offsetX += (midX - lastMidX)
                    offsetY += (midY - lastMidY)

                    if (lastSpan > 10f && span > 10f) {
                        val factor = (span / lastSpan).toDouble()
                        val newScale = (scale * factor).coerceIn(1e-6, 1e7)
                        val applied = newScale / scale
                        offsetX = midX + (offsetX - midX) * applied
                        offsetY = midY + (offsetY - midY) * applied
                        scale = newScale
                    }

                    var deltaAngle = (angle - lastAngle).toDouble()
                    if (deltaAngle > 180.0) deltaAngle -= 360.0
                    if (deltaAngle < -180.0) deltaAngle += 360.0
                    if (abs(deltaAngle) in 0.2..45.0) {
                        val rad = Math.toRadians(deltaAngle)
                        val c = cos(rad)
                        val s = sin(rad)
                        val ox = offsetX - midX
                        val oy = offsetY - midY
                        offsetX = midX + ox * c - oy * s
                        offsetY = midY + ox * s + oy * c
                        rotationDeg = (rotationDeg + deltaAngle) % 360.0
                    }

                    lastSpan = span
                    lastAngle = angle
                    lastMidX = midX
                    lastMidY = midY
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (toolMode != ToolMode.NONE && activeTouchMode == 1 && hypot(event.x - downX, event.y - downY) < 18f) {
                    val pt = snapToNearestVertex(event.x, event.y)
                    when (toolMode) {
                        ToolMode.DISTANCE -> {
                            if (distP1 == null || distP2 != null) {
                                distP1 = pt
                                distP2 = null
                                onHudChanged?.invoke("1. nokta seçildi — 2. noktaya dokunun", true)
                            } else {
                                distP2 = pt
                                val dx = pt.x - distP1!!.x
                                val dy = pt.y - distP1!!.y
                                val dist = hypot(dx, dy)
                                onHudChanged?.invoke(
                                    String.format("Mesafe: %.3f  |  ΔX: %.2f  ΔY: %.2f", dist, dx, dy),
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
                            highlightLabel = String.format(java.util.Locale.US, "X:%.3f Y:%.3f", pt.x, pt.y)
                            onHudChanged?.invoke(
                                String.format(java.util.Locale.US, "X: %.3f  |  Y: %.3f", pt.x, pt.y),
                                true
                            )
                            onCoordinatePicked?.invoke(pt.x, pt.y)
                        }
                        ToolMode.NONE -> Unit
                    }
                }
                activeTouchMode = 0
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                activeTouchMode = 0
                invalidate()
            }
        }
        return true
    }
}
