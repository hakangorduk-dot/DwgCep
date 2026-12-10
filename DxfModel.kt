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
    abstract val colorIndex: Int // 256 = BYLAYER

    data class Line(
        override val layer: String,
        override val colorIndex: Int,
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double
    ) : DxfEntity()

    data class Polyline(
        override val layer: String,
        override val colorIndex: Int,
        val points: List<DxfPoint>,
        val closed: Boolean
    ) : DxfEntity()

    data class Circle(
        override val layer: String,
        override val colorIndex: Int,
        val cx: Double,
        val cy: Double,
        val radius: Double
    ) : DxfEntity()

    data class Arc(
        override val layer: String,
        override val colorIndex: Int,
        val cx: Double,
        val cy: Double,
        val radius: Double,
        val startAngleDeg: Double,
        val endAngleDeg: Double
    ) : DxfEntity()

    data class Text(
        override val layer: String,
        override val colorIndex: Int,
        val x: Double,
        val y: Double,
        val height: Double,
        val rotationDeg: Double,
        val text: String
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
    val bounds: DxfBounds
)

object AciColors {
    private val basic = intArrayOf(
        Color.WHITE,              // 0 BYBLOCK
        Color.rgb(255, 45, 45),   // 1 Red
        Color.rgb(255, 230, 0),   // 2 Yellow
        Color.rgb(0, 230, 80),    // 3 Green
        Color.rgb(0, 230, 230),   // 4 Cyan
        Color.rgb(60, 120, 255),  // 5 Blue
        Color.rgb(240, 60, 240),  // 6 Magenta
        Color.WHITE,              // 7 White/Black
        Color.rgb(128, 128, 128), // 8 Dark Gray
        Color.rgb(192, 192, 192)  // 9 Light Gray
    )

    fun resolve(colorIndex: Int, darkBackground: Boolean): Int {
        val idx = kotlin.math.abs(colorIndex)
        if (idx == 7 || idx == 0 || idx == 256) {
            return if (darkBackground) Color.rgb(235, 240, 245) else Color.rgb(22, 26, 32)
        }
        if (idx in 1..9) {
            val c = basic[idx]
            // Make yellow readable on light background
            if (!darkBackground && idx == 2) return Color.rgb(190, 140, 0)
            if (!darkBackground && idx == 4) return Color.rgb(0, 145, 155)
            return c
        }
        if (idx in 250..255) {
            val gray = 50 + (idx - 250) * 38
            return Color.rgb(gray, gray, gray)
        }
        // Standard AutoCAD HSV wheel approximation for ACI 10..249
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
}
