package com.dwgcep.app

import android.graphics.Color
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

data class NczParseResult(
    val document: DxfDocument,
    val versionName: String,
    val skippedPoints: Int
)

object NczParser {

    private const val BLOCK_TYPE_LAYER_TABLE = 6
    private const val BLOCK_TYPE_GEOMETRY = 21
    private const val BLOCK_TYPE_GEOMETRY_EXTENDED = 22
    private const val BLOCK_TYPE_VERSION = 25
    private const val BLOCK_TYPE_NAMED_DATA = 28
    private const val EXTENDED_HEADER_SIZE = 28

    private const val MAX_ENTITIES = 150_000
    private const val MAX_UNNAMED_POINTS = 12_000

    private val EMBEDDED_CONTAINERS = intArrayOf(0, 5, 14, 48, 108, 111, 132, 150, 180)

    fun parse(file: File): NczParseResult {
        RandomAccessFile(file, "r").use { raf ->
            val fileSize = raf.length()
            if (fileSize < 16L) {
                throw IllegalArgumentException("NCZ dosyası boş veya geçersiz")
            }
            val buf: ByteBuffer = try {
                raf.channel.map(FileChannel.MapMode.READ_ONLY, 0L, fileSize)
                    .order(ByteOrder.LITTLE_ENDIAN)
            } catch (_: Throwable) {
                if (fileSize > 90L * 1024L * 1024L) {
                    throw OutOfMemoryError("NCZ dosyası bellek eşleme için çok büyük")
                }
                val bytes = ByteArray(fileSize.toInt())
                raf.readFully(bytes)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            }
            return ParserState(buf, fileSize.toInt()).parse()
        }
    }

    fun writeDxf(doc: DxfDocument, outFile: File) {
        BufferedWriter(OutputStreamWriter(FileOutputStream(outFile), Charsets.UTF_8), 65536).use { w ->
            fun pair(code: Int, value: String) {
                w.write(code.toString())
                w.write("\n")
                w.write(value)
                w.write("\n")
            }

            fun fmt(v: Double): String = String.format(Locale.US, "%.6f", v)

            pair(0, "SECTION")
            pair(2, "HEADER")
            pair(9, "\$ACADVER")
            pair(1, "AC1015")
            pair(9, "\$DWGCODEPAGE")
            pair(3, "ANSI_1254")
            pair(9, "\$EXTMIN")
            pair(10, fmt(doc.bounds.minX))
            pair(20, fmt(doc.bounds.minY))
            pair(30, "0.0")
            pair(9, "\$EXTMAX")
            pair(10, fmt(doc.bounds.maxX))
            pair(20, fmt(doc.bounds.maxY))
            pair(30, "0.0")
            pair(0, "ENDSEC")

            pair(0, "SECTION")
            pair(2, "TABLES")
            pair(0, "TABLE")
            pair(2, "LAYER")
            pair(70, doc.layers.size.coerceAtLeast(1).toString())
            for (layer in doc.layers.values) {
                pair(0, "LAYER")
                pair(2, layer.name.ifBlank { "0" })
                pair(70, "0")
                pair(62, AciColors.toNearestAci(layer.colorIndex).toString())
                pair(6, "CONTINUOUS")
            }
            pair(0, "ENDTAB")
            pair(0, "ENDSEC")

            pair(0, "SECTION")
            pair(2, "ENTITIES")
            for (e in doc.entities) {
                val layerName = e.layer.ifBlank { "0" }
                val aci = if (e.colorIndex == 256) 256 else AciColors.toNearestAci(e.colorIndex)
                when (e) {
                    is DxfEntity.Line -> {
                        pair(0, "LINE")
                        pair(8, layerName)
                        if (aci != 256) pair(62, aci.toString())
                        pair(10, fmt(e.x1))
                        pair(20, fmt(e.y1))
                        pair(30, "0.0")
                        pair(11, fmt(e.x2))
                        pair(21, fmt(e.y2))
                        pair(31, "0.0")
                    }
                    is DxfEntity.Polyline -> {
                        val n = e.pointCount
                        if (n >= 2) {
                            pair(0, "LWPOLYLINE")
                            pair(8, layerName)
                            if (aci != 256) pair(62, aci.toString())
                            pair(90, n.toString())
                            pair(70, if (e.closed) "1" else "0")
                            var k = 0
                            while (k + 1 < e.coords.size) {
                                pair(10, fmt(e.coords[k]))
                                pair(20, fmt(e.coords[k + 1]))
                                k += 2
                            }
                        }
                    }
                    is DxfEntity.Circle -> {
                        pair(0, "CIRCLE")
                        pair(8, layerName)
                        if (aci != 256) pair(62, aci.toString())
                        pair(10, fmt(e.cx))
                        pair(20, fmt(e.cy))
                        pair(30, "0.0")
                        pair(40, fmt(e.radius))
                    }
                    is DxfEntity.Arc -> {
                        pair(0, "ARC")
                        pair(8, layerName)
                        if (aci != 256) pair(62, aci.toString())
                        pair(10, fmt(e.cx))
                        pair(20, fmt(e.cy))
                        pair(30, "0.0")
                        pair(40, fmt(e.radius))
                        pair(50, fmt(e.startAngleDeg))
                        pair(51, fmt(e.endAngleDeg))
                    }
                    is DxfEntity.Text -> {
                        pair(0, "TEXT")
                        pair(8, layerName)
                        if (aci != 256) pair(62, aci.toString())
                        pair(10, fmt(e.x))
                        pair(20, fmt(e.y))
                        pair(30, "0.0")
                        pair(40, fmt(e.height.coerceAtLeast(0.1)))
                        pair(1, e.text.replace('\n', ' ').replace('\r', ' '))
                        if (abs(e.rotationDeg) > 1e-4) {
                            pair(50, fmt(e.rotationDeg))
                        }
                    }
                    is DxfEntity.Point -> {
                        pair(0, "POINT")
                        pair(8, layerName)
                        if (aci != 256) pair(62, aci.toString())
                        pair(10, fmt(e.x))
                        pair(20, fmt(e.y))
                        pair(30, "0.0")
                    }
                }
            }
            pair(0, "ENDSEC")
            pair(0, "EOF")
        }
    }

    private class ParserState(private val buf: ByteBuffer, private val size: Int) {
        private val layerNames = ArrayList<String>()
        private val layerColors = ArrayList<Int>()
        private val entities = ArrayList<DxfEntity>(4096)
        private val unnamedPointSet = HashSet<Long>(4096)
        private var unnamedPointCount = 0
        private var skippedPoints = 0
        private var truncated = false
        private var versionName = ""

        private var minX = Double.POSITIVE_INFINITY
        private var minY = Double.POSITIVE_INFINITY
        private var maxX = Double.NEGATIVE_INFINITY
        private var maxY = Double.NEGATIVE_INFINITY
        private var hasBounds = false

        fun parse(): NczParseResult {
            // Pass 1: discover layer table, colors, and version first (may appear anywhere in file)
            scanMetadataPass()
            // Pass 2: extract geometry with resolved layer names & true colors
            scanGeometryPass()

            val layersMap = LinkedHashMap<String, DxfLayer>()
            for (i in layerNames.indices) {
                val nm = layerNames[i]
                val col = if (i < layerColors.size) layerColors[i] else 7
                layersMap[nm] = DxfLayer(nm, col, true, 0)
            }
            for (e in entities) {
                val l = layersMap.getOrPut(e.layer) { DxfLayer(e.layer, 7, true, 0) }
                l.entityCount++
            }
            // Remove empty layers only if we have non-empty layers
            val nonEmptyLayers = LinkedHashMap<String, DxfLayer>()
            for ((k, v) in layersMap) {
                if (v.entityCount > 0) nonEmptyLayers[k] = v
            }
            val finalLayers = if (nonEmptyLayers.isNotEmpty()) nonEmptyLayers else layersMap

            val bounds = if (hasBounds) {
                DxfBounds(minX, minY, maxX, maxY)
            } else {
                DxfBounds(0.0, 0.0, 100.0, 100.0)
            }

            val summary = "NCZ ${versionName.ifBlank { "?" }} | ent=${entities.size} | skipPts=$skippedPoints | layers=${finalLayers.size}"
            val doc = DxfDocument(entities, finalLayers, bounds, truncated, summary)
            return NczParseResult(doc, versionName.ifBlank { "NCZ" }, skippedPoints)
        }

        private fun scanMetadataPass() {
            var cursor = 0
            while (cursor + 5 < size) {
                val rawLen = readU32(cursor + 1)
                if (rawLen < 0L || rawLen > size.toLong()) {
                    cursor++
                    continue
                }
                val blockSize = (rawLen + 4L).toInt()
                val total = blockSize + 1
                if (blockSize < 4 || cursor + total > size || total <= 0) {
                    cursor++
                    continue
                }
                when (u8(cursor)) {
                    BLOCK_TYPE_VERSION -> {
                        if (versionName.isEmpty() && cursor + 6 < size) {
                            versionName = readLegacyString(cursor + 6, u8(cursor + 5)).trim()
                        }
                    }
                    BLOCK_TYPE_NAMED_DATA -> parseNamedData(cursor, blockSize)
                    BLOCK_TYPE_LAYER_TABLE -> parseLayerTable(cursor, blockSize)
                }
                cursor += total
            }
        }

        private fun scanGeometryPass() {
            var cursor = 0
            while (cursor + 5 < size) {
                val rawLen = readU32(cursor + 1)
                if (rawLen < 0L || rawLen > size.toLong()) {
                    cursor++
                    continue
                }
                val blockSize = (rawLen + 4L).toInt()
                val total = blockSize + 1
                if (blockSize < 4 || cursor + total > size || total <= 0) {
                    cursor++
                    continue
                }
                val bType = u8(cursor)
                if ((bType == BLOCK_TYPE_GEOMETRY || bType == BLOCK_TYPE_GEOMETRY_EXTENDED) && blockSize >= 7) {
                    val ext = if (bType == BLOCK_TYPE_GEOMETRY_EXTENDED) EXTENDED_HEADER_SIZE else 0
                    parseGeometry(cursor, blockSize, ext)
                } else if (isEmbeddedContainer(bType)) {
                    parseEmbeddedGeometry(cursor, blockSize)
                }
                cursor += total
            }
        }

        private fun isEmbeddedContainer(bType: Int): Boolean {
            for (c in EMBEDDED_CONTAINERS) {
                if (c == bType) return true
            }
            return false
        }

        private fun parseNamedData(offset: Int, blockSize: Int) {
            val blockEnd = min(size, offset + blockSize + 1)
            if (offset + 6 > blockEnd) return
            val blockName = readLegacyString(offset + 6, u8(offset + 5))
            if (blockName == "LEX.ST2" && offset + 21 <= blockEnd && layerColors.isEmpty()) {
                val count = u8(offset + 20)
                for (i in 0 until count) {
                    val itemOff = offset + 79 + i * 256
                    if (itemOff + 3 > blockEnd) break
                    val r = u8(itemOff)
                    val g = u8(itemOff + 1)
                    val b = u8(itemOff + 2)
                    val argb = if (r == 0 && g == 0 && b <= 1) Color.rgb(0, 0, 0) else Color.rgb(r, g, b)
                    layerColors.add(argb)
                }
            }
        }

        private fun parseLayerTable(offset: Int, blockSize: Int) {
            val blockEnd = min(size, offset + blockSize + 1)
            if (offset + 18 > blockEnd || layerNames.isNotEmpty()) return
            val count = u8(offset + 16) + (u8(offset + 17) shl 8)
            for (i in 0 until count) {
                val itemOff = offset + 18 + i * 29
                if (itemOff + 29 > blockEnd) break
                val nm = readLegacyString(itemOff + 5, u8(itemOff + 4)).trim()
                if (nm.isNotEmpty()) {
                    layerNames.add(nm)
                }
            }
        }

        private fun parseEmbeddedGeometry(offset: Int, blockSize: Int) {
            var cursor = offset + 5
            val end = min(size, offset + blockSize)
            while (cursor + 6 < end) {
                val bType = u8(cursor)
                val isGeom = (bType == BLOCK_TYPE_GEOMETRY || bType == BLOCK_TYPE_GEOMETRY_EXTENDED)
                if (!isGeom || u8(cursor + 5) != u8(cursor + 6)) {
                    cursor++
                    continue
                }
                val rawLen = readU32(cursor + 1)
                if (rawLen < 3L || rawLen > end.toLong()) {
                    cursor++
                    continue
                }
                val innerSize = (rawLen + 4L).toInt()
                val totalInner = innerSize + 1
                if (innerSize < 7 || cursor + totalInner > end) {
                    cursor++
                    continue
                }
                val ext = if (bType == BLOCK_TYPE_GEOMETRY_EXTENDED) EXTENDED_HEADER_SIZE else 0
                parseGeometry(cursor, innerSize, ext)
                cursor += totalInner
            }
        }

        private fun parseGeometry(offset: Int, blockSize: Int, ext: Int) {
            if (entities.size >= MAX_ENTITIES) {
                truncated = true
                return
            }
            if (blockSize < 7 || offset + 6 >= size) return
            val gType = u8(offset + 6)
            val minBytes = when (gType) {
                1 -> 87 + ext
                2 -> 39
                3 -> 74
                4 -> 120 + ext
                5 -> 94 + ext
                6 -> 95 + ext
                7 -> 113 + ext
                9 -> 24 + ext
                10 -> 124 + ext
                11 -> 82
                12 -> 122
                13 -> 122 + ext
                15 -> 90
                else -> return
            }
            if (blockSize + 1 < minBytes) return

            when (gType) {
                1 -> parsePoint(offset, ext)
                2 -> parseLine(offset, blockSize)
                3 -> parseCircle(offset)
                4 -> parseArc(offset, ext)
                5 -> parseText(offset, blockSize, ext)
                6 -> parseSymbol(offset, blockSize, ext)
                7 -> parseMultiline(offset, blockSize, ext)
                9 -> parseCompressedCurve(offset, blockSize, ext)
                10 -> parseBox(offset, ext)
                11 -> parseMapSheet(offset, blockSize)
                12 -> parseTriangle(offset)
                13 -> parseBlockRef(offset, blockSize, ext)
                15 -> parseSmartObject(offset, blockSize)
            }
        }

        private fun parsePoint(offset: Int, ext: Int) {
            val rawX = readF64(offset + 8)
            val rawY = readF64(offset + 16)
            if (!validXY(rawX, rawY)) return
            val x = rawY
            val y = rawX
            val nameOff = offset + ext + 86
            val name = if (nameOff + 1 < size) readLegacyString(nameOff + 1, u8(nameOff)).trim() else ""

            if (name.isEmpty()) {
                if (unnamedPointCount >= MAX_UNNAMED_POINTS) {
                    skippedPoints++
                    return
                }
                val key = ((x * 5.0).roundToLong() shl 32) xor ((y * 5.0).roundToLong() and 0xFFFFFFFFL)
                if (!unnamedPointSet.add(key)) {
                    skippedPoints++
                    return
                }
                unnamedPointCount++
            }

            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            includePoint(x, y)
            entities.add(DxfEntity.Point(layer, color, x, y, name))
        }

        private fun parseLine(offset: Int, blockSize: Int) {
            val rawX1 = readF64(offset + 8)
            val rawY1 = readF64(offset + 16)
            val rawX2 = readF64(offset + blockSize - 19)
            val rawY2 = readF64(offset + blockSize - 11)
            if (!validXY(rawX1, rawY1) || !validXY(rawX2, rawY2)) return
            val x1 = rawY1; val y1 = rawX1
            val x2 = rawY2; val y2 = rawX2
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            includePoint(x1, y1)
            includePoint(x2, y2)
            entities.add(DxfEntity.Line(layer, color, x1, y1, x2, y2))
        }

        private fun parseCircle(offset: Int) {
            val rawX = readF64(offset + 8)
            val rawY = readF64(offset + 16)
            if (!validXY(rawX, rawY)) return
            val x2 = readF64(offset + 50)
            val x3 = readF64(offset + 66)
            val radius = abs(x2 - x3) * 0.5
            if (!radius.isFinite() || radius <= 1e-6 || radius > 1e7) return
            val cx = rawY; val cy = rawX
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            includePoint(cx - radius, cy - radius)
            includePoint(cx + radius, cy + radius)
            entities.add(DxfEntity.Circle(layer, color, cx, cy, radius))
        }

        private fun parseArc(offset: Int, ext: Int) {
            val rawX = readF64(offset + 8)
            val rawY = readF64(offset + 16)
            if (!validXY(rawX, rawY)) return
            val radius = readF64(offset + ext + 86)
            if (!radius.isFinite() || radius <= 1e-6 || radius > 1e7) return
            val a1 = readF64(offset + ext + 104)
            val a2 = readF64(offset + ext + 112)
            if (!a1.isFinite() || !a2.isFinite()) return
            val startDeg = if (abs(a1) <= 6.5 && abs(a2) <= 6.5) Math.toDegrees(a1) else a1
            val endDeg = if (abs(a1) <= 6.5 && abs(a2) <= 6.5) Math.toDegrees(a2) else a2
            val cx = rawY; val cy = rawX
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            includePoint(cx - radius, cy - radius)
            includePoint(cx + radius, cy + radius)
            entities.add(DxfEntity.Arc(layer, color, cx, cy, radius, startDeg, endDeg))
        }

        private fun parseText(offset: Int, blockSize: Int, ext: Int) {
            val rawX = readF64(offset + 8)
            val rawY = readF64(offset + 16)
            if (!validXY(rawX, rawY)) return
            val blockEnd = min(size, offset + blockSize + 1)
            val text = readTextPayload(offset, ext, blockEnd)
            if (text.isEmpty()) return
            val h = readPositiveFloat(offset + ext + 86) ?: readPositiveFloat(offset + 86) ?: return
            val rotRad = readF32(offset + ext + 90).toDouble()
            val rotDeg = if (rotRad.isFinite()) ((rotRad * 180.0 / PI) % 360.0 + 360.0) % 360.0 else 0.0
            val x = rawY; val y = rawX
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            includePoint(x, y)
            entities.add(DxfEntity.Text(layer, color, x, y, h, rotDeg, text))
        }

        private fun parseSymbol(offset: Int, blockSize: Int, ext: Int) {
            val rawX = readF64(offset + 8)
            val rawY = readF64(offset + 16)
            if (!validXY(rawX, rawY)) return
            val x = rawY; val y = rawX
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            includePoint(x, y)
            entities.add(DxfEntity.Point(layer, color, x, y, ""))
        }

        private fun parseMultiline(offset: Int, blockSize: Int, ext: Int) {
            val pointCount = (blockSize + 1 - 113 - ext) / 24
            if (pointCount < 2) return
            val blockEnd = min(size, offset + blockSize + 1)
            val coords = DoubleArray(pointCount * 2)
            var count = 0
            for (i in 0 until pointCount) {
                val cOff = offset + ext + 113 + i * 24
                if (cOff + 24 > blockEnd) break
                val rawX = readF64(cOff)
                val rawY = readF64(cOff + 8)
                if (!validXY(rawX, rawY)) continue
                val x = rawY; val y = rawX
                coords[count * 2] = x
                coords[count * 2 + 1] = y
                includePoint(x, y)
                count++
            }
            if (count < 2) return
            val finalCoords = if (count * 2 == coords.size) coords else coords.copyOf(count * 2)
            val closed = count >= 3 &&
                hypot(finalCoords[0] - finalCoords[(count - 1) * 2], finalCoords[1] - finalCoords[(count - 1) * 2 + 1]) < 0.05
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            entities.add(DxfEntity.Polyline(layer, color, finalCoords, closed))
        }

        private fun parseCompressedCurve(offset: Int, blockSize: Int, ext: Int) {
            val originX = readF64(offset + 8)
            val originY = readF64(offset + 16)
            if (!validXY(originX, originY)) return
            val startOff = offset + ext + 122
            val endOff = min(size, offset + blockSize + 1)
            if (startOff + 8 > endOff) return
            val pts = ArrayList<Double>(64)
            var invalidStreak = 0
            var off = startOff
            while (off + 8 <= endOff) {
                val dx = readF32(off).toDouble()
                val dy = readF32(off + 4).toDouble()
                off += 18
                if (!dx.isFinite() || !dy.isFinite()) {
                    invalidStreak++
                    if (pts.isNotEmpty() && invalidStreak >= 4) break
                    continue
                }
                val rawX = originX + dx
                val rawY = originY + dy
                if (!validXY(rawX, rawY)) {
                    invalidStreak++
                    if (pts.isNotEmpty() && invalidStreak >= 4) break
                    continue
                }
                invalidStreak = 0
                val x = rawY; val y = rawX
                if (pts.size >= 2 && abs(pts[pts.size - 2] - x) < 1e-4 && abs(pts[pts.size - 1] - y) < 1e-4) {
                    continue
                }
                pts.add(x); pts.add(y)
                includePoint(x, y)
            }
            if (pts.size < 4) return
            val arr = DoubleArray(pts.size) { pts[it] }
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            entities.add(DxfEntity.Polyline(layer, color, arr, false))
        }

        private fun parseBox(offset: Int, ext: Int) {
            val rawX1 = readF64(offset + 8)
            val rawY1 = readF64(offset + 16)
            val rawX2 = readF64(offset + ext + 104)
            val rawY2 = readF64(offset + ext + 112)
            if (!validXY(rawX1, rawY1) || !validXY(rawX2, rawY2)) return
            val w = abs(rawX2 - rawX1)
            val h = abs(rawY2 - rawY1)
            val rotRad = readF32(offset + ext + 120).toDouble()
            val angle = if (rotRad.isFinite()) rotRad else 0.0
            val sideX = sin(angle); val sideY = cos(angle)
            val botX = cos(angle); val botY = -sin(angle)
            val p0x = rawX1; val p0y = rawY1
            val p1x = p0x + botX * w; val p1y = p0y + botY * w
            val p2x = p1x + sideX * h; val p2y = p1y + sideY * h
            val p3x = p0x + sideX * h; val p3y = p0y + sideY * h
            val coords = doubleArrayOf(p0y, p0x, p1y, p1x, p2y, p2x, p3y, p3x)
            for (k in 0 until 8 step 2) includePoint(coords[k], coords[k + 1])
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            entities.add(DxfEntity.Polyline(layer, color, coords, true))
        }

        private fun parseMapSheet(offset: Int, blockSize: Int) {
            val rawX1 = readF64(offset + 50)
            val rawY1 = readF64(offset + 58)
            val rawX2 = readF64(offset + 66)
            val rawY2 = readF64(offset + 74)
            if (!validXY(rawX1, rawY1) || !validXY(rawX2, rawY2)) return
            val xLo = min(rawY1, rawY2); val xHi = max(rawY1, rawY2)
            val yLo = min(rawX1, rawX2); val yHi = max(rawX1, rawX2)
            if (xHi - xLo < 0.001 || yHi - yLo < 0.001) return
            val coords = doubleArrayOf(xLo, yLo, xHi, yLo, xHi, yHi, xLo, yHi)
            includePoint(xLo, yLo); includePoint(xHi, yHi)
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            entities.add(DxfEntity.Polyline(layer, color, coords, true))
        }

        private fun parseTriangle(offset: Int) {
            val ax = readF64(offset + 8); val ay = readF64(offset + 16)
            val bx = readF64(offset + 86); val by = readF64(offset + 94)
            val cx = readF64(offset + 106); val cy = readF64(offset + 114)
            if (!validXY(ax, ay) || !validXY(bx, by) || !validXY(cx, cy)) return
            val coords = doubleArrayOf(ay, ax, by, bx, cy, cx)
            includePoint(ay, ax); includePoint(by, bx); includePoint(cy, cx)
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            entities.add(DxfEntity.Polyline(layer, color, coords, true))
        }

        private fun parseBlockRef(offset: Int, blockSize: Int, ext: Int) {
            val rawX = readF64(offset + 8)
            val rawY = readF64(offset + 16)
            if (!validXY(rawX, rawY)) return
            val x = rawY; val y = rawX
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            includePoint(x, y)
            entities.add(DxfEntity.Point(layer, color, x, y, ""))
        }

        private fun parseSmartObject(offset: Int, blockSize: Int) {
            val blockEnd = min(size, offset + blockSize + 1)
            val rawX1 = readF64(offset + 8)
            val rawY1 = readF64(offset + 16)
            if (!validXY(rawX1, rawY1)) return
            var w = if (offset + 177 <= blockEnd) readF64(offset + 169) else 0.0
            var h = if (offset + 185 <= blockEnd) readF64(offset + 177) else 0.0
            if (!w.isFinite() || !h.isFinite() || w <= 0.0 || h <= 0.0) {
                val rawX2 = readF64(offset + 66)
                val rawY2 = readF64(offset + 74)
                if (!validXY(rawX2, rawY2)) return
                w = abs(rawX2 - rawX1)
                h = abs(rawY2 - rawY1)
            }
            if (w < 0.001 || h < 0.001 || w > 1e7 || h > 1e7) return
            val grads = readF32(offset + 82).toDouble()
            val rotDeg = if (grads.isFinite()) (grads * 0.9) % 360.0 else 0.0
            val ang = Math.toRadians(rotDeg)
            val botX = sin(ang); val botY = cos(ang)
            val sideX = cos(ang); val sideY = -sin(ang)
            val p0x = rawX1; val p0y = rawY1
            val p1x = p0x + botX * w; val p1y = p0y + botY * w
            val p2x = p1x + sideX * h; val p2y = p1y + sideY * h
            val p3x = p0x + sideX * h; val p3y = p0y + sideY * h
            val coords = doubleArrayOf(p0y, p0x, p1y, p1x, p2y, p2x, p3y, p3x)
            for (k in 0 until 8 step 2) includePoint(coords[k], coords[k + 1])
            val layer = resolveLayerName(u8(offset + 7))
            val color = resolveColor(u8(offset + 7), u8(offset + 37))
            entities.add(DxfEntity.Polyline(layer, color, coords, true))
        }

        private fun readTextPayload(offset: Int, ext: Int, blockEnd: Int): String {
            return readLenPrefixedText(offset + ext + 97, offset + ext + 98, blockEnd)
        }

        private fun readLenPrefixedText(lenOff: Int, txtOff: Int, limit: Int): String {
            val bound = min(size, limit)
            if (lenOff < 0 || lenOff >= bound || txtOff < 0 || txtOff >= bound) return ""
            val len = u8(lenOff)
            if (len <= 0 || len > 240 || txtOff + len > bound) return ""
            val raw = readLegacyString(txtOff, len).trim('\u0000', ' ')
            if (raw.isEmpty() || raw.any { it.code < 32 }) return ""
            return raw
        }

        private fun readPositiveFloat(offset: Int): Double? {
            if (offset < 0 || offset + 4 > size) return null
            val v = readF32(offset).toDouble()
            if (!v.isFinite() || v <= 0.0 || v > 100_000.0) return null
            return v
        }

        private fun resolveLayerName(layerCode: Int): String {
            if (layerCode in layerNames.indices) return layerNames[layerCode]
            if (layerCode - 1 in layerNames.indices) return layerNames[layerCode - 1]
            return if (layerCode == 0) "0" else "Katman_$layerCode"
        }

        private fun resolveColor(layerCode: Int, colorCode: Int): Int {
            if (colorCode == 1) return Color.rgb(0, 0, 255)
            if (colorCode == 255) return Color.rgb(255, 0, 0)
            if (colorCode == 0) {
                if (layerCode in layerColors.indices) return layerColors[layerCode]
                if (layerCode - 1 in layerColors.indices) return layerColors[layerCode - 1]
            }
            return 256
        }

        private fun validXY(x: Double, y: Double): Boolean {
            return x.isFinite() && y.isFinite() && abs(x) <= 100_000_000.0 && abs(y) <= 100_000_000.0
        }

        private fun includePoint(x: Double, y: Double) {
            if (!x.isFinite() || !y.isFinite()) return
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            hasBounds = true
        }

        private fun u8(offset: Int): Int = if (offset in 0 until size) (buf.get(offset).toInt() and 0xFF) else 0

        private fun readU32(offset: Int): Long {
            if (offset < 0 || offset + 4 > size) return -1L
            return buf.getInt(offset).toLong() and 0xFFFFFFFFL
        }

        private fun readF64(offset: Int): Double {
            if (offset < 0 || offset + 8 > size) return Double.NaN
            return buf.getDouble(offset)
        }

        private fun readF32(offset: Int): Float {
            if (offset < 0 || offset + 4 > size) return Float.NaN
            return buf.getFloat(offset)
        }

        private fun readLegacyString(offset: Int, length: Int): String {
            if (length <= 0 || offset < 0 || offset >= size) return ""
            val maxLen = min(length, size - offset)
            val sb = StringBuilder(maxLen)
            for (i in 0 until maxLen) {
                val b = buf.get(offset + i).toInt() and 0xFF
                if (b == 0) break
                val ch = when (b) {
                    208 -> '\u011E' // Ğ
                    221 -> '\u0130' // İ
                    222 -> '\u015E' // Ş
                    240 -> '\u011F' // ğ
                    253 -> '\u0131' // ı
                    254 -> '\u015F' // ş
                    else -> Char(b)
                }
                sb.append(ch)
            }
            return sb.toString()
        }
    }
}
