package com.dwgcep.app

import android.graphics.Color
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.zip.Inflater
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

    private const val MAX_ENTITIES = 500_000
    private const val MAX_UNNAMED_POINTS = 30_000
    private const val MAX_ZLIB_OUTPUT_BYTES = 16 * 1024 * 1024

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
                if (fileSize > 120L * 1024L * 1024L) {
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

    private class ParserState(private var buf: ByteBuffer, private var size: Int) {
        private val layerNames = ArrayList<String>()
        private val layerColors = ArrayList<Int>()
        private val entities = ArrayList<DxfEntity>(8192)
        private val unnamedPointSet = HashSet<Long>(8192)
        private var unnamedPointCount = 0
        private var skippedPoints = 0
        private var truncated = false
        private var versionName = ""
        private var zlibBlocksDecoded = 0

        private var minX = Double.POSITIVE_INFINITY
        private var minY = Double.POSITIVE_INFINITY
        private var maxX = Double.NEGATIVE_INFINITY
        private var maxY = Double.NEGATIVE_INFINITY
        private var hasBounds = false
        private val sampleX = DoubleArray(4096)
        private val sampleY = DoubleArray(4096)
        private var sampleCount = 0
        private var pointSeenCount = 0

        fun parse(): NczParseResult {
            // Pass 1: discover layer table, colors, and version (linear + fallback signature recovery)
            scanMetadataPass()
            if (layerColors.isEmpty()) {
                scanLexSt2Fallback()
            }
            // Pass 2: extract geometry from top-level blocks, ALL container blocks, and any zlib sub-streams
            scanGeometryPass(allowZlib = true)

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
            val nonEmptyLayers = LinkedHashMap<String, DxfLayer>()
            for ((k, v) in layersMap) {
                if (v.entityCount > 0) nonEmptyLayers[k] = v
            }
            val finalLayers = if (nonEmptyLayers.isNotEmpty()) nonEmptyLayers else layersMap

            val bounds = computeRobustBounds()

            val summary = "NCZ ${versionName.ifBlank { "?" }} | ent=${entities.size} | skipPts=$skippedPoints | layers=${finalLayers.size} | zlib=$zlibBlocksDecoded"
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

        private fun scanLexSt2Fallback() {
            // Signature scan for "LEX.ST2" in case a desynced top-level block jumped over it
            val limit = size - 25
            var i = 0
            while (i < limit) {
                if (u8(i) == 'L'.code && u8(i + 1) == 'E'.code && u8(i + 2) == 'X'.code &&
                    u8(i + 3) == '.'.code && u8(i + 4) == 'S'.code && u8(i + 5) == 'T'.code &&
                    u8(i + 6) == '2'.code && i >= 6 && u8(i - 6) == BLOCK_TYPE_NAMED_DATA && u8(i - 1) == 7
                ) {
                    val blockOff = i - 6
                    val rawLen = readU32(blockOff + 1)
                    if (rawLen in 20L..size.toLong()) {
                        val bSize = (rawLen + 4L).toInt()
                        if (blockOff + bSize + 1 <= size) {
                            parseNamedData(blockOff, bSize)
                            if (layerColors.isNotEmpty()) return
                        }
                    }
                }
                i++
            }
        }

        private fun scanGeometryPass(allowZlib: Boolean) {
            var cursor = 0
            while (cursor + 5 < size) {
                if (entities.size >= MAX_ENTITIES) {
                    truncated = true
                    return
                }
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
                    val parsed = parseGeometry(cursor, blockSize, ext)
                    if (parsed) {
                        cursor += total
                    } else {
                        // Even if a single geometry record failed, advance past valid top-level block
                        cursor += total
                    }
                } else if (bType != BLOCK_TYPE_LAYER_TABLE && bType != BLOCK_TYPE_VERSION && blockSize >= 32) {
                    // Universal container scan: recovers geometry from ANY NetCAD 8.5 container block
                    // AND recovers geometry if a desynced header accidentally spanned multiple blocks
                    parseEmbeddedGeometry(cursor, blockSize)
                    if (allowZlib && blockSize >= 48) {
                        tryScanZlibPayload(cursor + 5, min(size, cursor + blockSize))
                    }
                    cursor += total
                } else {
                    cursor += total
                }
            }
        }

        private fun tryScanZlibPayload(start: Int, end: Int) {
            if (entities.size >= MAX_ENTITIES) return
            val probeLimit = min(end - 6, start + 128)
            var pos = start
            while (pos < probeLimit) {
                val cmf = u8(pos)
                val flg = u8(pos + 1)
                if (cmf == 0x78 && (flg == 0x9C || flg == 0xDA || flg == 0x01 || flg == 0x5E) &&
                    ((cmf shl 8) + flg) % 31 == 0
                ) {
                    val compLen = end - pos
                    if (compLen in 16..MAX_ZLIB_OUTPUT_BYTES) {
                        val inflated = inflateSlice(pos, compLen)
                        if (inflated != null && inflated.size >= 32) {
                            zlibBlocksDecoded++
                            val savedBuf = buf
                            val savedSize = size
                            try {
                                buf = ByteBuffer.wrap(inflated).order(ByteOrder.LITTLE_ENDIAN)
                                size = inflated.size
                                scanMetadataPass()
                                scanGeometryPass(allowZlib = false)
                            } finally {
                                buf = savedBuf
                                size = savedSize
                            }
                            return
                        }
                    }
                }
                pos++
            }
        }

        private fun inflateSlice(offset: Int, length: Int): ByteArray? {
            val comp = ByteArray(length)
            for (i in 0 until length) {
                comp[i] = buf.get(offset + i)
            }
            val inflater = Inflater()
            try {
                inflater.setInput(comp)
                val out = ByteArrayOutputStream(min(length * 3, 262_144))
                val tmp = ByteArray(8192)
                var totalOut = 0
                while (!inflater.finished() && !inflater.needsInput()) {
                    val n = inflater.inflate(tmp)
                    if (n <= 0) break
                    totalOut += n
                    if (totalOut > MAX_ZLIB_OUTPUT_BYTES) return null
                    out.write(tmp, 0, n)
                }
                return if (totalOut >= 32) out.toByteArray() else null
            } catch (_: Throwable) {
                return null
            } finally {
                inflater.end()
            }
        }

        private fun parseNamedData(offset: Int, blockSize: Int) {
            val blockEnd = min(size, offset + blockSize + 1)
            if (offset + 6 > blockEnd) return
            val blockName = readLegacyString(offset + 6, u8(offset + 5))
            if (blockName == "LEX.ST2" && offset + 22 <= blockEnd) {
                val maxBySize = max(0, (blockEnd - (offset + 79)) / 256)
                val u16Count = u8(offset + 20) + (u8(offset + 21) shl 8)
                val u8Count = u8(offset + 20)
                val count = when {
                    u16Count in 1..2048 -> min(u16Count, maxBySize)
                    u8Count in 1..255 -> min(u8Count, maxBySize)
                    else -> min(maxBySize, 2048)
                }
                if (count > layerColors.size) {
                    layerColors.clear()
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
        }

        private fun parseLayerTable(offset: Int, blockSize: Int) {
            val blockEnd = min(size, offset + blockSize + 1)
            if (offset + 18 > blockEnd) return
            val count = u8(offset + 16) + (u8(offset + 17) shl 8)
            if (count <= 0 || count > 4096) return
            val parsed = ArrayList<String>(count)
            var nonEmptyCount = 0
            for (i in 0 until count) {
                val itemOff = offset + 18 + i * 29
                if (itemOff + 29 > blockEnd) break
                val nameLen = min(u8(itemOff + 4), 24)
                val nm = readLegacyString(itemOff + 5, nameLen).trim()
                if (nm.isNotEmpty()) {
                    parsed.add(nm)
                    nonEmptyCount++
                } else {
                    // Preserve exact slot index so higher layer codes never shift!
                    parsed.add("Katman_$i")
                }
            }
            if (nonEmptyCount > 0 && parsed.size > layerNames.size) {
                layerNames.clear()
                layerNames.addAll(parsed)
            }
        }

        private fun parseEmbeddedGeometry(offset: Int, blockSize: Int) {
            var cursor = offset + 5
            val end = min(size, offset + blockSize)
            while (cursor + 6 < end) {
                if (entities.size >= MAX_ENTITIES) {
                    truncated = true
                    return
                }
                val bType = u8(cursor)
                if (bType != BLOCK_TYPE_GEOMETRY && bType != BLOCK_TYPE_GEOMETRY_EXTENDED) {
                    cursor++
                    continue
                }
                val gType = u8(cursor + 6)
                if (u8(cursor + 5) != gType || !isKnownGeomType(gType)) {
                    cursor++
                    continue
                }
                val rawLen = readU32(cursor + 1)
                if (rawLen < 3L || rawLen > (end - cursor).toLong()) {
                    cursor++
                    continue
                }
                val innerSize = (rawLen + 4L).toInt()
                val totalInner = innerSize + 1
                if (innerSize < 7 || cursor + totalInner > end || totalInner <= 0) {
                    cursor++
                    continue
                }
                val ext = if (bType == BLOCK_TYPE_GEOMETRY_EXTENDED) EXTENDED_HEADER_SIZE else 0
                if (innerSize + 1 < minBytesFor(gType, ext)) {
                    cursor++
                    continue
                }
                if (parseGeometry(cursor, innerSize, ext)) {
                    cursor += totalInner
                } else {
                    cursor++
                }
            }
        }

        private fun isKnownGeomType(gType: Int): Boolean {
            return gType == 1 || gType == 2 || gType == 3 || gType == 4 || gType == 5 ||
                gType == 6 || gType == 7 || gType == 9 || gType == 10 || gType == 11 ||
                gType == 12 || gType == 13 || gType == 15
        }

        private fun minBytesFor(gType: Int, ext: Int): Int {
            return when (gType) {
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
                else -> Int.MAX_VALUE
            }
        }

        private fun parseGeometry(offset: Int, blockSize: Int, ext: Int): Boolean {
            if (entities.size >= MAX_ENTITIES) {
                truncated = true
                return false
            }
            if (blockSize < 7 || offset + 6 >= size) return false
            val gType = u8(offset + 6)
            val minBytes = minBytesFor(gType, ext)
            if (blockSize + 1 < minBytes) return false

            val beforeCount = entities.size
            val beforeSkipped = skippedPoints
            when (gType) {
                1 -> parsePoint(offset, ext)
                2 -> parseLine(offset, blockSize, ext)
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
                else -> return false
            }
            return entities.size > beforeCount || skippedPoints > beforeSkipped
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

        private fun parseLine(offset: Int, blockSize: Int, ext: Int) {
            val rawX1 = readF64(offset + 8)
            val rawY1 = readF64(offset + 16)
            if (!validXY(rawX1, rawY1)) return
            var rawX2 = readF64(offset + blockSize - 19)
            var rawY2 = readF64(offset + blockSize - 11)
            if (!validXY(rawX2, rawY2) || hypot(rawX2 - rawX1, rawY2 - rawY1) > 1e7) {
                val altOff = offset + ext + 86
                if (altOff + 16 <= min(size, offset + blockSize + 1)) {
                    rawX2 = readF64(altOff)
                    rawY2 = readF64(altOff + 8)
                }
            }
            if (!validXY(rawX2, rawY2) || hypot(rawX2 - rawX1, rawY2 - rawY1) > 1e7) return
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
            val h = readPositiveFloat(offset + ext + 86)
                ?: readPositiveFloat(offset + 86)
                ?: 2.0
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
            var projected = false
            for (i in 0 until pointCount) {
                val cOff = offset + ext + 113 + i * 24
                if (cOff + 24 > blockEnd) break
                val rawX = readF64(cOff)
                val rawY = readF64(cOff + 8)
                if (!validXY(rawX, rawY)) continue
                if (count == 0 && (abs(rawX) > 1000.0 || abs(rawY) > 1000.0)) {
                    projected = true
                }
                if (projected && abs(rawX) < 1e-6 && abs(rawY) < 1e-6) continue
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
            val primary = readLenPrefixedText(offset + ext + 97, offset + ext + 98, blockEnd)
            if (primary.isNotEmpty()) return primary
            if (ext > 0) {
                val fallback1 = readLenPrefixedText(offset + 97, offset + 98, blockEnd)
                if (fallback1.isNotEmpty()) return fallback1
            }
            return readLenPrefixedText(offset + ext + 98, offset + ext + 99, blockEnd)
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
            pointSeenCount++
            if (sampleCount < sampleX.size) {
                sampleX[sampleCount] = x
                sampleY[sampleCount] = y
                sampleCount++
            } else if ((pointSeenCount and 31) == 0) {
                val slot = (pointSeenCount ushr 5) and 4095
                sampleX[slot] = x
                sampleY[slot] = y
            }
        }

        private fun computeRobustBounds(): DxfBounds {
            if (!hasBounds) return DxfBounds(0.0, 0.0, 100.0, 100.0)
            if (sampleCount < 40) return DxfBounds(minX, minY, maxX, maxY)
            val xs = sampleX.copyOf(sampleCount)
            val ys = sampleY.copyOf(sampleCount)
            xs.sort()
            ys.sort()
            val loIdx = (sampleCount * 5) / 1000
            val hiIdx = ((sampleCount * 995) / 1000).coerceIn(loIdx, sampleCount - 1)
            val qLoX = xs[loIdx]
            val qHiX = xs[hiIdx]
            val qLoY = ys[loIdx]
            val qHiY = ys[hiIdx]
            val rx = qHiX - qLoX
            val ry = qHiY - qLoY
            val rawX = maxX - minX
            val rawY = maxY - minY
            val useRobustX = rx > 1.0 && rawX > rx * 4.0
            val useRobustY = ry > 1.0 && rawY > ry * 4.0
            val padX = rx * 0.05
            val padY = ry * 0.05
            return DxfBounds(
                if (useRobustX) qLoX - padX else minX,
                if (useRobustY) qLoY - padY else minY,
                if (useRobustX) qHiX + padX else maxX,
                if (useRobustY) qHiY + padY else maxY
            )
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
