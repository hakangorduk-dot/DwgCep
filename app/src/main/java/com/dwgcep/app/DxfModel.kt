package com.dwgcep.app

import android.graphics.Color

data class DxfPoint(val x: Double, val y: Double)

data class DxfLayer(
    val name: String,
    val colorIndex: Int = 7,
    var visible: Boolean = true,
    var entityCount: Int = 0
)

sealed class DxfEntity {
    abstract val layer: String
    abstract val colorIndex: Int

    class Line(
        override val layer: String,
        override val colorIndex: Int,
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double
    ) : DxfEntity()

    // Interleaved [x0, y0, x1, y1, ...] primitive array -> ~5x less RAM than List<DxfPoint>
    class Polyline(
        override val layer: String,
        override val colorIndex: Int,
        val coords: DoubleArray,
        val closed: Boolean
    ) : DxfEntity() {
        val pointCount: Int get() = coords.size / 2
    }

    class Circle(
        override val layer: String,
        override val colorIndex: Int,
        val cx: Double,
        val cy: Double,
        val radius: Double
    ) : DxfEntity()

    class Arc(
        override val layer: String,
        override val colorIndex: Int,
        val cx: Double,
        val cy: Double,
        val radius: Double,
        val startAngleDeg: Double,
        val endAngleDeg: Double
    ) : DxfEntity()

    class Text(
        override val layer: String,
        override val colorIndex: Int,
        val x: Double,
        val y: Double,
        val height: Double,
        val rotationDeg: Double,
        val text: String
    ) : DxfEntity()

    class Point(
        override val layer: String,
        override val colorIndex: Int,
        val x: Double,
        val y: Double,
        val name: String = ""
    ) : DxfEntity()
}

data class DxfBounds(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double
) {
    val width: Double get() = (maxX - minX).coerceAtLeast(1e-6)
    val height: Double get() = (maxY - minY).coerceAtLeast(1e-6)
    val centerX: Double get() = (minX + maxX) * 0.5
    val centerY: Double get() = (minY + maxY) * 0.5
}

data class DxfDocument(
    val entities: List<DxfEntity>,
    val layers: LinkedHashMap<String, DxfLayer>,
    val bounds: DxfBounds,
    val truncated: Boolean = false,
    val debugSummary: String = ""
)

object AciColors {
    private val basic = intArrayOf(
        Color.WHITE,
        Color.rgb(255, 45, 45),
        Color.rgb(255, 230, 0),
        Color.rgb(0, 230, 80),
        Color.rgb(0, 230, 230),
        Color.rgb(60, 120, 255),
        Color.rgb(240, 60, 240),
        Color.WHITE,
        Color.rgb(128, 128, 128),
        Color.rgb(192, 192, 192)
    )

    fun resolve(colorIndex: Int, darkBackground: Boolean): Int {
        // Packed ARGB true color (alpha == 0xFF, used by NetCAD NCZ layers/entities)
        if ((colorIndex and 0xFF000000.toInt()) == 0xFF000000.toInt()) {
            val r = Color.red(colorIndex)
            val g = Color.green(colorIndex)
            val b = Color.blue(colorIndex)
            if (darkBackground && r < 24 && g < 24 && b < 24) {
                return Color.rgb(230, 236, 242)
            }
            if (!darkBackground && r > 235 && g > 235 && b > 235) {
                return Color.rgb(22, 26, 32)
            }
            return colorIndex
        }

        val idx = kotlin.math.abs(colorIndex)
        if (idx == 7 || idx == 0 || idx == 256) {
            return if (darkBackground) Color.rgb(235, 240, 245) else Color.rgb(22, 26, 32)
        }
        if (idx in 1..9) {
            val c = basic[idx]
            if (!darkBackground && idx == 2) return Color.rgb(190, 140, 0)
            if (!darkBackground && idx == 4) return Color.rgb(0, 145, 155)
            return c
        }
        if (idx in 250..255) {
            val gray = 50 + (idx - 250) * 38
            return Color.rgb(gray, gray, gray)
        }
        val hueGroup = ((idx - 10) / 10) % 24
        val sub = (idx - 10) % 10
        val hue = (hueGroup * 15f) % 360f
        val sat = if (sub % 2 == 1) 0.55f else 0.92f
        val value = when (sub / 2) {
            0 -> 0.95f
            1 -> 0.80f
            2 -> 0.65f
            3 -> 0.50f
            else -> 0.38f
        }
        return Color.HSVToColor(floatArrayOf(hue, sat, value))
    }

    fun toNearestAci(colorIndex: Int): Int {
        if ((colorIndex and 0xFF000000.toInt()) != 0xFF000000.toInt()) {
            return if (colorIndex in 1..255) colorIndex else 7
        }
        val r = Color.red(colorIndex)
        val g = Color.green(colorIndex)
        val b = Color.blue(colorIndex)
        var bestAci = 7
        var bestDist = Int.MAX_VALUE
        for (i in 1..9) {
            val c = basic[i]
            val dr = r - Color.red(c)
            val dg = g - Color.green(c)
            val db = b - Color.blue(c)
            val d = dr * dr + dg * dg + db * db
            if (d < bestDist) {
                bestDist = d
                bestAci = i
            }
        }
        return bestAci
    }
}
