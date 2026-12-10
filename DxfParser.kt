package com.dwgcep.app

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object DxfParser {

    private data class RawInsert(
        val blockName: String,
        val layer: String,
        val colorIndex: Int,
        val ix: Double,
        val iy: Double,
        val sx: Double,
        val sy: Double,
        val rotDeg: Double
    )

    fun parse(file: File): DxfDocument {
        val layers = LinkedHashMap<String, DxfLayer>()
        layers["0"] = DxfLayer("0", 7, true, 0)

        val blocks = HashMap<String, MutableList<DxfEntity>>()
        val modelEntities = ArrayList<DxfEntity>(4096)
        val pendingInserts = ArrayList<RawInsert>()

        BufferedReader(InputStreamReader(FileInputStream(file), Charsets.ISO_8859_1), 65536).use { reader ->
            var section = ""
            var inLayerTable = false
            var currentBlockName: String? = null
            var inBlockEntities = false

            var pendingCode: Int? = null
            var pendingVal: String? = null

            fun nextPair(): Pair<Int, String>? {
                if (pendingCode != null && pendingVal != null) {
                    val p = Pair(pendingCode!!, pendingVal!!)
                    pendingCode = null
                    pendingVal = null
                    return p
                }
                while (true) {
                    val codeLine = reader.readLine() ?: return null
                    val valLine = reader.readLine() ?: return null
                    val code = codeLine.trim().toIntOrNull()
                    if (code != null) {
                        return Pair(code, valLine.trim())
                    }
                }
            }

            fun pushBack(code: Int, value: String) {
                pendingCode = code
                pendingVal = value
            }

            fun readEntityProps(firstType: String): Map<Int, List<String>> {
                val map = HashMap<Int, MutableList<String>>()
                while (true) {
                    val pair = nextPair() ?: break
                    if (pair.first == 0) {
                        pushBack(pair.first, pair.second)
                        break
                    }
                    map.getOrPut(pair.first) { ArrayList(2) }.add(pair.second)
                }
                return map
            }

            fun readEntityOrderedPairs(): List<Pair<Int, String>> {
                val list = ArrayList<Pair<Int, String>>(16)
                while (true) {
                    val pair = nextPair() ?: break
                    if (pair.first == 0) {
                        pushBack(pair.first, pair.second)
                        break
                    }
                    list.add(pair)
                }
                return list
            }

            fun addEntity(e: DxfEntity, target: MutableList<DxfEntity>) {
                target.add(e)
            }

            fun parseAndStoreEntity(type: String, target: MutableList<DxfEntity>, collectInserts: Boolean) {
                when (type) {
                    "LINE" -> {
                        val p = readEntityProps(type)
                        val layer = p[8]?.firstOrNull() ?: "0"
                        val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                        val x1 = p[10]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val y1 = p[20]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val x2 = p[11]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val y2 = p[21]?.firstOrNull()?.toDoubleOrNull() ?: return
                        addEntity(DxfEntity.Line(layer, color, x1, y1, x2, y2), target)
                    }
                    "LWPOLYLINE" -> {
                        val pairs = readEntityOrderedPairs()
                        var layer = "0"
                        var color = 256
                        var flags = 0
                        val xs = ArrayList<Double>()
                        val ys = ArrayList<Double>()
                        val bulges = ArrayList<Double>()
                        for ((c, v) in pairs) {
                            when (c) {
                                8 -> layer = v
                                62 -> color = v.toIntOrNull() ?: 256
                                70 -> flags = v.toIntOrNull() ?: 0
                                10 -> {
                                    xs.add(v.toDoubleOrNull() ?: 0.0)
                                    bulges.add(0.0)
                                }
                                20 -> ys.add(v.toDoubleOrNull() ?: 0.0)
                                42 -> if (bulges.isNotEmpty()) {
                                    bulges[bulges.lastIndex] = v.toDoubleOrNull() ?: 0.0
                                }
                            }
                        }
                        val n = min(xs.size, ys.size)
                        if (n >= 2) {
                            val closed = (flags and 1) != 0
                            val pts = expandBulges(xs, ys, bulges, n, closed)
                            addEntity(DxfEntity.Polyline(layer, color, pts, closed), target)
                        }
                    }
                    "POLYLINE" -> {
                        val p = readEntityProps(type)
                        val layer = p[8]?.firstOrNull() ?: "0"
                        val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                        val flags = p[70]?.firstOrNull()?.toIntOrNull() ?: 0
                        val closed = (flags and 1) != 0
                        val xs = ArrayList<Double>()
                        val ys = ArrayList<Double>()
                        val bulges = ArrayList<Double>()
                        while (true) {
                            val next = nextPair() ?: break
                            if (next.first == 0 && next.second == "VERTEX") {
                                val vp = readEntityProps("VERTEX")
                                val vx = vp[10]?.firstOrNull()?.toDoubleOrNull()
                                val vy = vp[20]?.firstOrNull()?.toDoubleOrNull()
                                val vb = vp[42]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
                                if (vx != null && vy != null) {
                                    xs.add(vx)
                                    ys.add(vy)
                                    bulges.add(vb)
                                }
                            } else if (next.first == 0 && next.second == "SEQEND") {
                                readEntityProps("SEQEND")
                                break
                            } else if (next.first == 0) {
                                pushBack(next.first, next.second)
                                break
                            }
                        }
                        val n = min(xs.size, ys.size)
                        if (n >= 2) {
                            val pts = expandBulges(xs, ys, bulges, n, closed)
                            addEntity(DxfEntity.Polyline(layer, color, pts, closed), target)
                        }
                    }
                    "CIRCLE" -> {
                        val p = readEntityProps(type)
                        val layer = p[8]?.firstOrNull() ?: "0"
                        val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                        val cx = p[10]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val cy = p[20]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val r = p[40]?.firstOrNull()?.toDoubleOrNull() ?: return
                        if (r > 0.0) {
                            addEntity(DxfEntity.Circle(layer, color, cx, cy, r), target)
                        }
                    }
                    "ARC" -> {
                        val p = readEntityProps(type)
                        val layer = p[8]?.firstOrNull() ?: "0"
                        val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                        val cx = p[10]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val cy = p[20]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val r = p[40]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val sa = p[50]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
                        val ea = p[51]?.firstOrNull()?.toDoubleOrNull() ?: 360.0
                        if (r > 0.0) {
                            addEntity(DxfEntity.Arc(layer, color, cx, cy, r, sa, ea), target)
                        }
                    }
                    "ELLIPSE" -> {
                        val p = readEntityProps(type)
                        val layer = p[8]?.firstOrNull() ?: "0"
                        val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                        val cx = p[10]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val cy = p[20]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val mx = p[11]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val my = p[21]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val ratio = p[40]?.firstOrNull()?.toDoubleOrNull() ?: 1.0
                        val startParam = p[41]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
                        val endParam = p[42]?.firstOrNull()?.toDoubleOrNull() ?: (2.0 * Math.PI)
                        val a = sqrt(mx * mx + my * my)
                        val b = a * ratio
                        val rot = atan2(my, mx)
                        val cosR = cos(rot)
                        val sinR = sin(rot)
                        val steps = 36
                        val pts = ArrayList<DxfPoint>(steps + 1)
                        val span = if (endParam > startParam) endParam - startParam else (2.0 * Math.PI)
                        for (i in 0..steps) {
                            val t = startParam + span * i / steps
                            val lx = a * cos(t)
                            val ly = b * sin(t)
                            pts.add(DxfPoint(cx + lx * cosR - ly * sinR, cy + lx * sinR + ly * cosR))
                        }
                        addEntity(DxfEntity.Polyline(layer, color, pts, span >= 2.0 * Math.PI - 1e-3), target)
                    }
                    "SPLINE" -> {
                        val pairs = readEntityOrderedPairs()
                        var layer = "0"
                        var color = 256
                        val xs = ArrayList<Double>()
                        val ys = ArrayList<Double>()
                        for ((c, v) in pairs) {
                            when (c) {
                                8 -> layer = v
                                62 -> color = v.toIntOrNull() ?: 256
                                10 -> xs.add(v.toDoubleOrNull() ?: 0.0)
                                20 -> ys.add(v.toDoubleOrNull() ?: 0.0)
                            }
                        }
                        val n = min(xs.size, ys.size)
                        if (n >= 2) {
                            val pts = (0 until n).map { DxfPoint(xs[it], ys[it]) }
                            addEntity(DxfEntity.Polyline(layer, color, pts, false), target)
                        }
                    }
                    "SOLID", "3DFACE" -> {
                        val p = readEntityProps(type)
                        val layer = p[8]?.firstOrNull() ?: "0"
                        val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                        val pts = ArrayList<DxfPoint>(4)
                        for (k in 0..3) {
                            val x = p[10 + k]?.firstOrNull()?.toDoubleOrNull()
                            val y = p[20 + k]?.firstOrNull()?.toDoubleOrNull()
                            if (x != null && y != null) pts.add(DxfPoint(x, y))
                        }
                        if (pts.size >= 3) {
                            addEntity(DxfEntity.Polyline(layer, color, pts, true), target)
                        }
                    }
                    "TEXT", "MTEXT" -> {
                        val p = readEntityProps(type)
                        val layer = p[8]?.firstOrNull() ?: "0"
                        val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                        val x = p[10]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val y = p[20]?.firstOrNull()?.toDoubleOrNull() ?: return
                        val h = p[40]?.firstOrNull()?.toDoubleOrNull() ?: 1.0
                        val rot = p[50]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
                        val rawText = buildString {
                            p[3]?.forEach { append(it) }
                            p[1]?.forEach { append(it) }
                        }
                        val clean = cleanMtext(rawText)
                        if (clean.isNotBlank()) {
                            addEntity(DxfEntity.Text(layer, color, x, y, h, rot, clean), target)
                        }
                    }
                    "INSERT" -> {
                        val p = readEntityProps(type)
                        if (collectInserts) {
                            val blockName = p[2]?.firstOrNull() ?: return
                            val layer = p[8]?.firstOrNull() ?: "0"
                            val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 256
                            val ix = p[10]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
                            val iy = p[20]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
                            val sx = p[41]?.firstOrNull()?.toDoubleOrNull() ?: 1.0
                            val sy = p[42]?.firstOrNull()?.toDoubleOrNull() ?: 1.0
                            val rot = p[50]?.firstOrNull()?.toDoubleOrNull() ?: 0.0
                            pendingInserts.add(RawInsert(blockName, layer, color, ix, iy, sx, sy, rot))
                        }
                    }
                    else -> {
                        readEntityProps(type)
                    }
                }
            }

            while (true) {
                val pair = nextPair() ?: break
                if (pair.first == 0) {
                    when (pair.second) {
                        "SECTION" -> {
                            val sec = nextPair()
                            if (sec != null && sec.first == 2) {
                                section = sec.second
                            }
                        }
                        "ENDSEC" -> {
                            section = ""
                            inLayerTable = false
                            currentBlockName = null
                            inBlockEntities = false
                        }
                        "TABLE" -> {
                            if (section == "TABLES") {
                                val t = nextPair()
                                inLayerTable = (t != null && t.first == 2 && t.second == "LAYER")
                            }
                        }
                        "ENDTAB" -> {
                            inLayerTable = false
                        }
                        "LAYER" -> {
                            if (section == "TABLES" && inLayerTable) {
                                val p = readEntityProps("LAYER")
                                val name = p[2]?.firstOrNull()
                                val color = p[62]?.firstOrNull()?.toIntOrNull() ?: 7
                                val flags = p[70]?.firstOrNull()?.toIntOrNull() ?: 0
                                if (!name.isNullOrBlank()) {
                                    val isOffOrFrozen = (color < 0) || ((flags and 1) != 0)
                                    layers[name] = DxfLayer(
                                        name = name,
                                        colorIndex = kotlin.math.abs(color),
                                        visible = !isOffOrFrozen,
                                        entityCount = 0
                                    )
                                }
                            }
                        }
                        "BLOCK" -> {
                            if (section == "BLOCKS") {
                                val p = readEntityProps("BLOCK")
                                val bName = p[2]?.firstOrNull()
                                if (!bName.isNullOrBlank() && !bName.startsWith("*Model_Space") && !bName.startsWith("*Paper_Space")) {
                                    currentBlockName = bName
                                    inBlockEntities = true
                                    blocks.getOrPut(bName) { ArrayList() }
                                } else {
                                    currentBlockName = null
                                    inBlockEntities = false
                                }
                            }
                        }
                        "ENDBLK" -> {
                            readEntityProps("ENDBLK")
                            currentBlockName = null
                            inBlockEntities = false
                        }
                        "EOF" -> break
                        else -> {
                            if (section == "ENTITIES") {
                                parseAndStoreEntity(pair.second, modelEntities, collectInserts = true)
                            } else if (section == "BLOCKS" && inBlockEntities && currentBlockName != null) {
                                val target = blocks[currentBlockName!!]
                                if (target != null) {
                                    parseAndStoreEntity(pair.second, target, collectInserts = false)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Expand INSERT block references into modelEntities
        for (ins in pendingInserts) {
            val blkEntities = blocks[ins.blockName] ?: continue
            val rad = Math.toRadians(ins.rotDeg)
            val cosR = cos(rad)
            val sinR = sin(rad)
            fun tx(x: Double, y: Double): Double = ins.ix + (x * ins.sx) * cosR - (y * ins.sy) * sinR
            fun ty(x: Double, y: Double): Double = ins.iy + (x * ins.sx) * sinR + (y * ins.sy) * cosR
            val avgScale = (kotlin.math.abs(ins.sx) + kotlin.math.abs(ins.sy)) * 0.5

            for (be in blkEntities) {
                val effLayer = if (be.layer == "0") ins.layer else be.layer
                val effColor = if (be.colorIndex == 0) ins.colorIndex else be.colorIndex
                when (be) {
                    is DxfEntity.Line -> modelEntities.add(
                        DxfEntity.Line(effLayer, effColor, tx(be.x1, be.y1), ty(be.x1, be.y1), tx(be.x2, be.y2), ty(be.x2, be.y2))
                    )
                    is DxfEntity.Polyline -> modelEntities.add(
                        DxfEntity.Polyline(effLayer, effColor, be.points.map { DxfPoint(tx(it.x, it.y), ty(it.x, it.y)) }, be.closed)
                    )
                    is DxfEntity.Circle -> modelEntities.add(
                        DxfEntity.Circle(effLayer, effColor, tx(be.cx, be.cy), ty(be.cx, be.cy), be.radius * avgScale)
                    )
                    is DxfEntity.Arc -> modelEntities.add(
                        DxfEntity.Arc(effLayer, effColor, tx(be.cx, be.cy), ty(be.cx, be.cy), be.radius * avgScale, be.startAngleDeg + ins.rotDeg, be.endAngleDeg + ins.rotDeg)
                    )
                    is DxfEntity.Text -> modelEntities.add(
                        DxfEntity.Text(effLayer, effColor, tx(be.x, be.y), ty(be.x, be.y), be.height * avgScale, be.rotationDeg + ins.rotDeg, be.text)
                    )
                }
            }
        }

        // Count entities per layer and compute bounding box
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY

        fun include(x: Double, y: Double) {
            if (!x.isFinite() || !y.isFinite()) return
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }

        for (e in modelEntities) {
            val lyr = layers.getOrPut(e.layer) { DxfLayer(e.layer, 7, true, 0) }
            lyr.entityCount++
            when (e) {
                is DxfEntity.Line -> {
                    include(e.x1, e.y1)
                    include(e.x2, e.y2)
                }
                is DxfEntity.Polyline -> {
                    for (pt in e.points) include(pt.x, pt.y)
                }
                is DxfEntity.Circle -> {
                    include(e.cx - e.radius, e.cy - e.radius)
                    include(e.cx + e.radius, e.cy + e.radius)
                }
                is DxfEntity.Arc -> {
                    include(e.cx - e.radius, e.cy - e.radius)
                    include(e.cx + e.radius, e.cy + e.radius)
                }
                is DxfEntity.Text -> {
                    include(e.x, e.y)
                }
            }
        }

        val bounds = if (minX.isFinite() && maxX.isFinite()) {
            DxfBounds(minX, minY, maxX, maxY)
        } else {
            DxfBounds(0.0, 0.0, 100.0, 100.0)
        }

        return DxfDocument(modelEntities, layers, bounds)
    }

    private fun expandBulges(
        xs: List<Double>,
        ys: List<Double>,
        bulges: List<Double>,
        n: Int,
        closed: Boolean
    ): List<DxfPoint> {
        val out = ArrayList<DxfPoint>(n * 2)
        val segCount = if (closed) n else n - 1
        for (i in 0 until segCount) {
            val j = (i + 1) % n
            val x1 = xs[i]
            val y1 = ys[i]
            val x2 = xs[j]
            val y2 = ys[j]
            out.add(DxfPoint(x1, y1))

            val bulge = bulges.getOrElse(i) { 0.0 }
            if (kotlin.math.abs(bulge) > 1e-4) {
                val dx = x2 - x1
                val dy = y2 - y1
                val dist = sqrt(dx * dx + dy * dy)
                if (dist > 1e-6) {
                    val theta = 4.0 * kotlin.math.atan(bulge)
                    val radius = dist / (2.0 * sin(kotlin.math.abs(theta) / 2.0))
                    val mx = (x1 + x2) * 0.5
                    val my = (y1 + y2) * 0.5
                    val sagittaOffset = radius * cos(kotlin.math.abs(theta) / 2.0)
                    val nx = -dy / dist
                    val ny = dx / dist
                    val sign = if (bulge > 0) 1.0 else -1.0
                    val cx = mx + sign * nx * sagittaOffset
                    val cy = my + sign * ny * sagittaOffset
                    val startA = atan2(y1 - cy, x1 - cx)
                    val steps = max(4, (kotlin.math.abs(theta) / 0.25).toInt().coerceAtMost(24))
                    for (s in 1 until steps) {
                        val a = startA + theta * s / steps
                        out.add(DxfPoint(cx + radius * cos(a), cy + radius * sin(a)))
                    }
                }
            }
        }
        if (!closed && n > 0) {
            out.add(DxfPoint(xs[n - 1], ys[n - 1]))
        }
        return out
    }

    private fun cleanMtext(raw: String): String {
        return raw
            .replace("\P", " ")
            .replace(Regex("\\[A-Za-z][^;]*;"), "")
            .replace("{", "")
            .replace("}", "")
            .replace("%%c", "Ø")
            .replace("%%C", "Ø")
            .replace("%%d", "°")
            .replace("%%D", "°")
            .replace("%%p", "±")
            .replace("%%P", "±")
            .trim()
    }
}
