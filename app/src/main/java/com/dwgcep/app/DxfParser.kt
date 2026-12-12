package com.dwgcep.app

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object DxfParser {

    private const val MAX_ENTITIES = 220_000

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

    private class BlockDef(
        val baseX: Double,
        val baseY: Double,
        val entities: ArrayList<DxfEntity> = ArrayList(),
        val nestedInserts: ArrayList<RawInsert> = ArrayList()
    )

    /**
     * Detects whether the DXF file is UTF-8 (LibreDWG / modern AutoCAD)
     * or Windows-1254 Turkish ANSI (NetCAD / older Turkish AutoCAD).
     */
    private fun detectCharset(file: File): Charset {
        val sampleSize = min(file.length(), 262_144L).toInt()
        if (sampleSize <= 0) return Charsets.UTF_8
        val buf = ByteArray(sampleSize)
        val n = FileInputStream(file).use { it.read(buf) }
        if (n <= 0) return Charsets.UTF_8

        // Check UTF-8 BOM
        if (n >= 3 && (buf[0].toInt() and 0xFF) == 0xEF && (buf[1].toInt() and 0xFF) == 0xBB && (buf[2].toInt() and 0xFF) == 0xBF) {
            return Charsets.UTF_8
        }

        var i = 0
        var validMultiByte = 0
        var invalidUtf8 = 0
        while (i < n) {
            val b0 = buf[i].toInt() and 0xFF
            when {
                b0 < 0x80 -> i++
                b0 in 0xC2..0xDF -> {
                    if (i + 1 < n && (buf[i + 1].toInt() and 0xC0) == 0x80) {
                        validMultiByte++
                        i += 2
                    } else {
                        invalidUtf8++
                        i++
                    }
                }
                b0 in 0xE0..0xEF -> {
                    if (i + 2 < n && (buf[i + 1].toInt() and 0xC0) == 0x80 && (buf[i + 2].toInt() and 0xC0) == 0x80) {
                        validMultiByte++
                        i += 3
                    } else {
                        invalidUtf8++
                        i++
                    }
                }
                b0 in 0xF0..0xF4 -> {
                    if (i + 3 < n && (buf[i + 1].toInt() and 0xC0) == 0x80 &&
                        (buf[i + 2].toInt() and 0xC0) == 0x80 && (buf[i + 3].toInt() and 0xC0) == 0x80
                    ) {
                        validMultiByte++
                        i += 4
                    } else {
                        invalidUtf8++
                        i++
                    }
                }
                else -> {
                    invalidUtf8++
                    i++
                }
            }
        }

        // If high-bit bytes exist and UTF-8 validation fails, fall back to Turkish Windows-1254
        return if (invalidUtf8 > 0 && invalidUtf8 >= validMultiByte) {
            runCatching { Charset.forName("windows-1254") }.getOrDefault(Charsets.UTF_8)
        } else {
            Charsets.UTF_8
        }
    }

    fun parse(file: File): DxfDocument {
        val charset = detectCharset(file)
        val layers = LinkedHashMap<String, DxfLayer>()
        layers["0"] = DxfLayer("0", 7, true, 0)

        val blocks = HashMap<String, BlockDef>()
        val blocksLower = HashMap<String, BlockDef>()
        val modelEntities = ArrayList<DxfEntity>(8192)
        val pendingInserts = ArrayList<RawInsert>(1024)
        var truncated = false

        // Intern layer names so 100k entities share the same String reference
        val layerNamePool = HashMap<String, String>()
        fun internLayer(raw: String): String = layerNamePool.getOrPut(raw) { raw }

        BufferedReader(InputStreamReader(FileInputStream(file), charset), 131072).use { reader ->
            var section = ""
            var inLayerTable = false
            var currentBlockName: String? = null
            var inBlockEntities = false

            var hasPending = false
            var pendingCode = 0
            var pendingVal = ""

            fun nextPair(outVal: Array<String>): Int {
                if (hasPending) {
                    hasPending = false
                    outVal[0] = pendingVal
                    return pendingCode
                }
                while (true) {
                    val codeLine = reader.readLine() ?: return Int.MIN_VALUE
                    val valLine = reader.readLine() ?: return Int.MIN_VALUE
                    val code = codeLine.trim().toIntOrNull()
                    if (code != null) {
                        outVal[0] = valLine.trim()
                        return code
                    }
                }
            }

            fun pushBack(code: Int, value: String) {
                hasPending = true
                pendingCode = code
                pendingVal = value
            }

            val vHolder = Array(1) { "" }

            fun skipEntity() {
                while (true) {
                    val c = nextPair(vHolder)
                    if (c == Int.MIN_VALUE) break
                    if (c == 0) {
                        pushBack(0, vHolder[0])
                        break
                    }
                }
            }

            // Reusable buffers for polyline vertices (zero per-entity ArrayList churn)
            val tmpXs = ArrayList<Double>(32)
            val tmpYs = ArrayList<Double>(32)
            val tmpBulges = ArrayList<Double>(32)
            val textBuf = StringBuilder(128)

            fun parseAndStoreEntity(type: String, target: MutableList<DxfEntity>, insertTarget: MutableList<RawInsert>?) {
                if (target === modelEntities && modelEntities.size >= MAX_ENTITIES) {
                    truncated = true
                    skipEntity()
                    return
                }

                when (type) {
                    "LINE" -> {
                        var layer = "0"
                        var color = 256
                        var x1 = Double.NaN
                        var y1 = Double.NaN
                        var x2 = Double.NaN
                        var y2 = Double.NaN
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                10 -> x1 = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                20 -> y1 = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                11 -> x2 = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                21 -> y2 = vHolder[0].toDoubleOrNull() ?: Double.NaN
                            }
                        }
                        if (x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite()) {
                            target.add(DxfEntity.Line(layer, color, x1, y1, x2, y2))
                        }
                    }
                    "LWPOLYLINE" -> {
                        var layer = "0"
                        var color = 256
                        var flags = 0
                        tmpXs.clear()
                        tmpYs.clear()
                        tmpBulges.clear()
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                70 -> flags = vHolder[0].toIntOrNull() ?: 0
                                10 -> {
                                    tmpXs.add(vHolder[0].toDoubleOrNull() ?: 0.0)
                                    tmpBulges.add(0.0)
                                }
                                20 -> tmpYs.add(vHolder[0].toDoubleOrNull() ?: 0.0)
                                42 -> if (tmpBulges.isNotEmpty()) {
                                    tmpBulges[tmpBulges.lastIndex] = vHolder[0].toDoubleOrNull() ?: 0.0
                                }
                            }
                        }
                        val n = min(tmpXs.size, tmpYs.size)
                        if (n >= 2) {
                            val closed = (flags and 1) != 0
                            val coords = expandBulgesToArray(tmpXs, tmpYs, tmpBulges, n, closed)
                            target.add(DxfEntity.Polyline(layer, color, coords, closed))
                        }
                    }
                    "POLYLINE" -> {
                        var layer = "0"
                        var color = 256
                        var flags = 0
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                70 -> flags = vHolder[0].toIntOrNull() ?: 0
                            }
                        }
                        val closed = (flags and 1) != 0
                        tmpXs.clear()
                        tmpYs.clear()
                        tmpBulges.clear()
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0 && vHolder[0] == "VERTEX") {
                                var vx = Double.NaN
                                var vy = Double.NaN
                                var vb = 0.0
                                while (true) {
                                    val vc = nextPair(vHolder)
                                    if (vc == Int.MIN_VALUE) break
                                    if (vc == 0) { pushBack(0, vHolder[0]); break }
                                    when (vc) {
                                        10 -> vx = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                        20 -> vy = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                        42 -> vb = vHolder[0].toDoubleOrNull() ?: 0.0
                                    }
                                }
                                if (vx.isFinite() && vy.isFinite()) {
                                    tmpXs.add(vx)
                                    tmpYs.add(vy)
                                    tmpBulges.add(vb)
                                }
                            } else if (c == 0 && vHolder[0] == "SEQEND") {
                                skipEntity()
                                break
                            } else if (c == 0) {
                                pushBack(0, vHolder[0])
                                break
                            }
                        }
                        val n = min(tmpXs.size, tmpYs.size)
                        if (n >= 2) {
                            val coords = expandBulgesToArray(tmpXs, tmpYs, tmpBulges, n, closed)
                            target.add(DxfEntity.Polyline(layer, color, coords, closed))
                        }
                    }
                    "CIRCLE" -> {
                        var layer = "0"
                        var color = 256
                        var cx = Double.NaN
                        var cy = Double.NaN
                        var r = 0.0
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                10 -> cx = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                20 -> cy = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                40 -> r = vHolder[0].toDoubleOrNull() ?: 0.0
                            }
                        }
                        if (cx.isFinite() && cy.isFinite() && r > 0.0) {
                            target.add(DxfEntity.Circle(layer, color, cx, cy, r))
                        }
                    }
                    "ARC" -> {
                        var layer = "0"
                        var color = 256
                        var cx = Double.NaN
                        var cy = Double.NaN
                        var r = 0.0
                        var sa = 0.0
                        var ea = 360.0
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                10 -> cx = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                20 -> cy = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                40 -> r = vHolder[0].toDoubleOrNull() ?: 0.0
                                50 -> sa = vHolder[0].toDoubleOrNull() ?: 0.0
                                51 -> ea = vHolder[0].toDoubleOrNull() ?: 360.0
                            }
                        }
                        if (cx.isFinite() && cy.isFinite() && r > 0.0) {
                            target.add(DxfEntity.Arc(layer, color, cx, cy, r, sa, ea))
                        }
                    }
                    "ELLIPSE" -> {
                        var layer = "0"
                        var color = 256
                        var cx = Double.NaN
                        var cy = Double.NaN
                        var mx = Double.NaN
                        var my = Double.NaN
                        var ratio = 1.0
                        var startParam = 0.0
                        var endParam = 2.0 * Math.PI
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                10 -> cx = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                20 -> cy = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                11 -> mx = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                21 -> my = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                40 -> ratio = vHolder[0].toDoubleOrNull() ?: 1.0
                                41 -> startParam = vHolder[0].toDoubleOrNull() ?: 0.0
                                42 -> endParam = vHolder[0].toDoubleOrNull() ?: (2.0 * Math.PI)
                            }
                        }
                        if (cx.isFinite() && cy.isFinite() && mx.isFinite() && my.isFinite()) {
                            val a = sqrt(mx * mx + my * my)
                            val b = a * ratio
                            val rot = atan2(my, mx)
                            val cosR = cos(rot)
                            val sinR = sin(rot)
                            val steps = 28
                            val coords = DoubleArray((steps + 1) * 2)
                            val span = if (endParam > startParam) endParam - startParam else (2.0 * Math.PI)
                            for (i in 0..steps) {
                                val t = startParam + span * i / steps
                                val lx = a * cos(t)
                                val ly = b * sin(t)
                                coords[i * 2] = cx + lx * cosR - ly * sinR
                                coords[i * 2 + 1] = cy + lx * sinR + ly * cosR
                            }
                            target.add(DxfEntity.Polyline(layer, color, coords, span >= 2.0 * Math.PI - 1e-3))
                        }
                    }
                    "SPLINE" -> {
                        var layer = "0"
                        var color = 256
                        tmpXs.clear()
                        tmpYs.clear()
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                10 -> tmpXs.add(vHolder[0].toDoubleOrNull() ?: 0.0)
                                20 -> tmpYs.add(vHolder[0].toDoubleOrNull() ?: 0.0)
                            }
                        }
                        val n = min(tmpXs.size, tmpYs.size)
                        if (n >= 2) {
                            val coords = DoubleArray(n * 2)
                            for (i in 0 until n) {
                                coords[i * 2] = tmpXs[i]
                                coords[i * 2 + 1] = tmpYs[i]
                            }
                            target.add(DxfEntity.Polyline(layer, color, coords, false))
                        }
                    }
                    "SOLID", "3DFACE" -> {
                        var layer = "0"
                        var color = 256
                        val sx = DoubleArray(4) { Double.NaN }
                        val sy = DoubleArray(4) { Double.NaN }
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                in 10..13 -> sx[c - 10] = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                in 20..23 -> sy[c - 20] = vHolder[0].toDoubleOrNull() ?: Double.NaN
                            }
                        }
                        var cnt = 0
                        for (k in 0..3) if (sx[k].isFinite() && sy[k].isFinite()) cnt++
                        if (cnt >= 3) {
                            val coords = DoubleArray(cnt * 2)
                            var idx = 0
                            for (k in 0..3) {
                                if (sx[k].isFinite() && sy[k].isFinite()) {
                                    coords[idx++] = sx[k]
                                    coords[idx++] = sy[k]
                                }
                            }
                            target.add(DxfEntity.Polyline(layer, color, coords, true))
                        }
                    }
                    "TEXT", "MTEXT", "ATTRIB" -> {
                        var layer = "0"
                        var color = 256
                        var x = Double.NaN
                        var y = Double.NaN
                        var h = 1.0
                        var rot = 0.0
                        textBuf.setLength(0)
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                10 -> x = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                20 -> y = vHolder[0].toDoubleOrNull() ?: Double.NaN
                                40 -> h = vHolder[0].toDoubleOrNull() ?: 1.0
                                50 -> rot = vHolder[0].toDoubleOrNull() ?: 0.0
                                3, 1 -> textBuf.append(vHolder[0])
                            }
                        }
                        if (x.isFinite() && y.isFinite() && textBuf.isNotEmpty()) {
                            val clean = cleanCadText(textBuf.toString())
                            if (clean.isNotBlank()) {
                                target.add(DxfEntity.Text(layer, color, x, y, h, rot, clean))
                            }
                        }
                    }
                    "INSERT" -> {
                        var blockName: String? = null
                        var layer = "0"
                        var color = 256
                        var ix = 0.0
                        var iy = 0.0
                        var sx = 1.0
                        var sy = 1.0
                        var rot = 0.0
                        while (true) {
                            val c = nextPair(vHolder)
                            if (c == Int.MIN_VALUE) break
                            if (c == 0) { pushBack(0, vHolder[0]); break }
                            when (c) {
                                2 -> blockName = vHolder[0]
                                8 -> layer = internLayer(vHolder[0])
                                62 -> color = vHolder[0].toIntOrNull() ?: 256
                                10 -> ix = vHolder[0].toDoubleOrNull() ?: 0.0
                                20 -> iy = vHolder[0].toDoubleOrNull() ?: 0.0
                                41 -> sx = vHolder[0].toDoubleOrNull() ?: 1.0
                                42 -> sy = vHolder[0].toDoubleOrNull() ?: 1.0
                                50 -> rot = vHolder[0].toDoubleOrNull() ?: 0.0
                            }
                        }
                        if (insertTarget != null && !blockName.isNullOrBlank()) {
                            insertTarget.add(RawInsert(blockName, layer, color, ix, iy, sx, sy, rot))
                        }
                    }
                    else -> skipEntity()
                }
            }

            while (true) {
                val c = nextPair(vHolder)
                if (c == Int.MIN_VALUE) break
                if (c == 0) {
                    when (val token = vHolder[0]) {
                        "SECTION" -> {
                            val sc = nextPair(vHolder)
                            if (sc == 2) section = vHolder[0]
                        }
                        "ENDSEC" -> {
                            section = ""
                            inLayerTable = false
                            currentBlockName = null
                            inBlockEntities = false
                        }
                        "TABLE" -> {
                            if (section == "TABLES") {
                                val tc = nextPair(vHolder)
                                inLayerTable = (tc == 2 && vHolder[0] == "LAYER")
                            }
                        }
                        "ENDTAB" -> inLayerTable = false
                        "LAYER" -> {
                            if (section == "TABLES" && inLayerTable) {
                                var name: String? = null
                                var color = 7
                                var flags = 0
                                while (true) {
                                    val lc = nextPair(vHolder)
                                    if (lc == Int.MIN_VALUE) break
                                    if (lc == 0) { pushBack(0, vHolder[0]); break }
                                    when (lc) {
                                        2 -> name = internLayer(vHolder[0])
                                        62 -> color = vHolder[0].toIntOrNull() ?: 7
                                        70 -> flags = vHolder[0].toIntOrNull() ?: 0
                                    }
                                }
                                if (!name.isNullOrBlank()) {
                                    val isOffOrFrozen = (color < 0) || ((flags and 1) != 0)
                                    layers[name] = DxfLayer(
                                        name = name,
                                        colorIndex = abs(color),
                                        visible = !isOffOrFrozen,
                                        entityCount = 0
                                    )
                                }
                            }
                        }
                        "BLOCK" -> {
                            if (section == "BLOCKS") {
                                var bName: String? = null
                                var bx = 0.0
                                var by = 0.0
                                while (true) {
                                    val bc = nextPair(vHolder)
                                    if (bc == Int.MIN_VALUE) break
                                    if (bc == 0) { pushBack(0, vHolder[0]); break }
                                    when (bc) {
                                        2 -> bName = vHolder[0]
                                        10 -> bx = vHolder[0].toDoubleOrNull() ?: 0.0
                                        20 -> by = vHolder[0].toDoubleOrNull() ?: 0.0
                                    }
                                }
                                if (!bName.isNullOrBlank() && !bName.startsWith("*Model_Space") && !bName.startsWith("*Paper_Space")) {
                                    currentBlockName = bName
                                    inBlockEntities = true
                                    val def = blocks.getOrPut(bName) { BlockDef(bx, by) }
                                    blocksLower[bName.lowercase()] = def
                                } else {
                                    currentBlockName = null
                                    inBlockEntities = false
                                }
                            }
                        }
                        "ENDBLK" -> {
                            skipEntity()
                            currentBlockName = null
                            inBlockEntities = false
                        }
                        "EOF" -> break
                        else -> {
                            if (section == "ENTITIES") {
                                parseAndStoreEntity(token, modelEntities, pendingInserts)
                            } else if (section == "BLOCKS" && inBlockEntities && currentBlockName != null) {
                                val bdef = blocks[currentBlockName!!]
                                if (bdef != null && bdef.entities.size < 80_000) {
                                    parseAndStoreEntity(token, bdef.entities, bdef.nestedInserts)
                                } else {
                                    skipEntity()
                                }
                            }
                        }
                    }
                }
            }
        }

        val directModelCount = modelEntities.size
        var matchedInserts = 0

        // Recursively expand INSERT block references (up to depth 4, cycle-safe) within MAX_ENTITIES
        fun expandInsert(
            ins: RawInsert,
            parentLayer: String,
            parentColor: Int,
            m00: Double, m01: Double, tx0: Double,
            m10: Double, m11: Double, ty0: Double,
            accumRotDeg: Double,
            accumScale: Double,
            depth: Int,
            visiting: HashSet<String>
        ) {
            if (depth > 4 || modelEntities.size >= MAX_ENTITIES) {
                if (modelEntities.size >= MAX_ENTITIES) truncated = true
                return
            }
            val bdef = blocks[ins.blockName] ?: blocksLower[ins.blockName.lowercase()] ?: return
            if (!visiting.add(ins.blockName)) return
            matchedInserts++

            val effInsLayer = if (ins.layer == "0") parentLayer else ins.layer
            val effInsColor = if (ins.colorIndex == 0 || ins.colorIndex == 256) parentColor else ins.colorIndex

            val rad = Math.toRadians(ins.rotDeg)
            val cosR = cos(rad)
            val sinR = sin(rad)
            // Local transform: translate by -base, scale, rotate, translate by +ins
            val l00 = ins.sx * cosR
            val l01 = -ins.sy * sinR
            val l10 = ins.sx * sinR
            val l11 = ins.sy * cosR
            val ltx = ins.ix - (l00 * bdef.baseX + l01 * bdef.baseY)
            val lty = ins.iy - (l10 * bdef.baseX + l11 * bdef.baseY)

            // Compose parent * local
            val c00 = m00 * l00 + m01 * l10
            val c01 = m00 * l01 + m01 * l11
            val ctx = m00 * ltx + m01 * lty + tx0
            val c10 = m10 * l00 + m11 * l10
            val c11 = m10 * l01 + m11 * l11
            val cty = m10 * ltx + m11 * lty + ty0

            val nextRot = accumRotDeg + ins.rotDeg
            val nextScale = accumScale * ((abs(ins.sx) + abs(ins.sy)) * 0.5)

            fun wx(x: Double, y: Double): Double = c00 * x + c01 * y + ctx
            fun wy(x: Double, y: Double): Double = c10 * x + c11 * y + cty

            for (be in bdef.entities) {
                if (modelEntities.size >= MAX_ENTITIES) {
                    truncated = true
                    break
                }
                val effLayer = if (be.layer == "0") effInsLayer else be.layer
                val effColor = if (be.colorIndex == 0) effInsColor else be.colorIndex
                when (be) {
                    is DxfEntity.Line -> modelEntities.add(
                        DxfEntity.Line(effLayer, effColor, wx(be.x1, be.y1), wy(be.x1, be.y1), wx(be.x2, be.y2), wy(be.x2, be.y2))
                    )
                    is DxfEntity.Polyline -> {
                        val nc = DoubleArray(be.coords.size)
                        var k = 0
                        while (k + 1 < be.coords.size) {
                            val ox = be.coords[k]
                            val oy = be.coords[k + 1]
                            nc[k] = wx(ox, oy)
                            nc[k + 1] = wy(ox, oy)
                            k += 2
                        }
                        modelEntities.add(DxfEntity.Polyline(effLayer, effColor, nc, be.closed))
                    }
                    is DxfEntity.Circle -> modelEntities.add(
                        DxfEntity.Circle(effLayer, effColor, wx(be.cx, be.cy), wy(be.cx, be.cy), be.radius * nextScale)
                    )
                    is DxfEntity.Arc -> modelEntities.add(
                        DxfEntity.Arc(effLayer, effColor, wx(be.cx, be.cy), wy(be.cx, be.cy), be.radius * nextScale, be.startAngleDeg + nextRot, be.endAngleDeg + nextRot)
                    )
                    is DxfEntity.Text -> modelEntities.add(
                        DxfEntity.Text(effLayer, effColor, wx(be.x, be.y), wy(be.x, be.y), be.height * nextScale, be.rotationDeg + nextRot, be.text)
                    )
                    is DxfEntity.Point -> modelEntities.add(
                        DxfEntity.Point(effLayer, effColor, wx(be.x, be.y), wy(be.x, be.y), be.name)
                    )
                }
            }

            for (nested in bdef.nestedInserts) {
                if (modelEntities.size >= MAX_ENTITIES) {
                    truncated = true
                    break
                }
                expandInsert(nested, effInsLayer, effInsColor, c00, c01, ctx, c10, c11, cty, nextRot, nextScale, depth + 1, visiting)
            }
            visiting.remove(ins.blockName)
        }

        val visiting = HashSet<String>()
        for (ins in pendingInserts) {
            if (modelEntities.size >= MAX_ENTITIES) {
                truncated = true
                break
            }
            expandInsert(ins, "0", 256, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0, visiting)
        }

        // Compute bounds and per-layer counts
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
                    var k = 0
                    while (k + 1 < e.coords.size) {
                        include(e.coords[k], e.coords[k + 1])
                        k += 2
                    }
                }
                is DxfEntity.Circle -> {
                    include(e.cx - e.radius, e.cy - e.radius)
                    include(e.cx + e.radius, e.cy + e.radius)
                }
                is DxfEntity.Arc -> {
                    include(e.cx - e.radius, e.cy - e.radius)
                    include(e.cx + e.radius, e.cy + e.radius)
                }
                is DxfEntity.Text -> include(e.x, e.y)
                is DxfEntity.Point -> include(e.x, e.y)
            }
        }

        val bounds = if (minX.isFinite() && maxX.isFinite()) {
            DxfBounds(minX, minY, maxX, maxY)
        } else {
            DxfBounds(0.0, 0.0, 100.0, 100.0)
        }

        val dbg = "DXF=${file.length() / 1024}KB | model=$directModelCount | blk=${blocks.size} | ins=${pendingInserts.size} (eslesen=$matchedInserts)"
        return DxfDocument(modelEntities, layers, bounds, truncated, dbg)
    }

    private fun expandBulgesToArray(
        xs: List<Double>,
        ys: List<Double>,
        bulges: List<Double>,
        n: Int,
        closed: Boolean
    ): DoubleArray {
        var hasBulge = false
        for (i in 0 until n) {
            if (abs(bulges.getOrElse(i) { 0.0 }) > 1e-4) {
                hasBulge = true
                break
            }
        }
        if (!hasBulge) {
            val arr = DoubleArray(n * 2)
            for (i in 0 until n) {
                arr[i * 2] = xs[i]
                arr[i * 2 + 1] = ys[i]
            }
            return arr
        }

        val outX = ArrayList<Double>(n * 2)
        val outY = ArrayList<Double>(n * 2)
        val segCount = if (closed) n else n - 1
        for (i in 0 until segCount) {
            val j = (i + 1) % n
            val x1 = xs[i]
            val y1 = ys[i]
            val x2 = xs[j]
            val y2 = ys[j]
            outX.add(x1)
            outY.add(y1)

            val bulge = bulges.getOrElse(i) { 0.0 }
            if (abs(bulge) > 1e-4) {
                val dx = x2 - x1
                val dy = y2 - y1
                val dist = sqrt(dx * dx + dy * dy)
                if (dist > 1e-6) {
                    val theta = 4.0 * atan(bulge)
                    val radius = dist / (2.0 * sin(abs(theta) / 2.0))
                    val mx = (x1 + x2) * 0.5
                    val my = (y1 + y2) * 0.5
                    val sagittaOffset = radius * cos(abs(theta) / 2.0)
                    val nx = -dy / dist
                    val ny = dx / dist
                    val sign = if (bulge > 0) 1.0 else -1.0
                    val cx = mx + sign * nx * sagittaOffset
                    val cy = my + sign * ny * sagittaOffset
                    val startA = atan2(y1 - cy, x1 - cx)
                    val steps = max(4, (abs(theta) / 0.30).toInt().coerceAtMost(18))
                    for (s in 1 until steps) {
                        val a = startA + theta * s / steps
                        outX.add(cx + radius * cos(a))
                        outY.add(cy + radius * sin(a))
                    }
                }
            }
        }
        if (!closed && n > 0) {
            outX.add(xs[n - 1])
            outY.add(ys[n - 1])
        }
        val arr = DoubleArray(outX.size * 2)
        for (i in outX.indices) {
            arr[i * 2] = outX[i]
            arr[i * 2 + 1] = outY[i]
        }
        return arr
    }

    private val bsChar = 92.toChar()
    private val unicodeEscapeRegex = Regex("${bsChar}${bsChar}[Uu]\\+([0-9A-Fa-f]{4})")
    private val mtextCodeRegex = Regex("${bsChar}${bsChar}[A-Za-z][^;]*;")
    private val pctNumRegex = Regex("%%([0-9]{2,3})")

    private fun cleanCadText(raw: String): String {
        // 1. Decode AutoCAD \U+XXXX Unicode escapes (e.g. \U+00D8 -> Ø, \U+03A6 -> Φ, \U+011E -> Ğ, \U+015E -> Ş)
        var s = unicodeEscapeRegex.replace(raw) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null) code.toChar().toString() else m.value
        }

        // 2. Replace MTEXT line breaks and formatting codes
        s = s
            .replace("${bsChar}P", " ")
            .replace("${bsChar}~", " ")
            .replace(mtextCodeRegex, "")
            .replace("{", "")
            .replace("}", "")

        // 3. Replace standard AutoCAD %% special symbol codes (diameter/phi, degree, plus-minus, underline)
        s = s
            .replace("%%c", "Ø")
            .replace("%%C", "Ø")
            .replace("%%d", "°")
            .replace("%%D", "°")
            .replace("%%p", "±")
            .replace("%%P", "±")
            .replace("%%u", "")
            .replace("%%U", "")
            .replace("%%o", "")
            .replace("%%O", "")

        // 4. Replace numeric %%NNN codes (e.g. %%216 -> Ø, %%176 -> °, %%177 -> ±, Turkish CP1254 codes)
        s = pctNumRegex.replace(s) { m ->
            when (val num = m.groupValues[1].toIntOrNull()) {
                216, 248 -> "Ø"
                176 -> "°"
                177 -> "±"
                208 -> "Ğ"
                240 -> "ğ"
                221 -> "İ"
                253 -> "ı"
                222 -> "Ş"
                254 -> "ş"
                199 -> "Ç"
                231 -> "ç"
                214 -> "Ö"
                246 -> "ö"
                220 -> "Ü"
                252 -> "ü"
                null -> m.value
                else -> if (num in 32..255) num.toChar().toString() else ""
            }
        }

        return s.trim()
    }
}
