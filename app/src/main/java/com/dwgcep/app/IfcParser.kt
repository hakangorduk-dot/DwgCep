package com.dwgcep.app

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object IfcParser {

    private class StepEntity(val id: Int, val type: String, val rawArgs: String)

    private val BUILDING_TYPES = hashSetOf(
        "IFCWALL", "IFCWALLSTANDARDCASE", "IFCCOLUMN", "IFCBEAM", "IFCSLAB",
        "IFCFOOTING", "IFCROOF", "IFCDOOR", "IFCWINDOW", "IFCMEMBER", "IFCPLATE",
        "IFCFASTENER", "IFCMECHANICALFASTENER", "IFCSTAIR", "IFCSTAIRFLIGHT",
        "IFCRAILING", "IFCCURTAINWALL", "IFCBUILDINGELEMENTPROXY", "IFCCOVERING",
        "IFCRAMP", "IFCRAMPFLIGHT", "IFCPILE", "IFCCHIMNEY", "IFCSHADINGDEVICE",
        "IFCFURNISHINGELEMENT", "IFCFURNITURE", "IFCFLOWSEGMENT", "IFCFLOWFITTING",
        "IFCFLOWTERMINAL", "IFCDISTRIBUTIONELEMENT"
    )

    private fun categoryLabelTr(type: String): String = when (type) {
        "IFCWALL", "IFCWALLSTANDARDCASE" -> "Duvar"
        "IFCCOLUMN" -> "Kolon"
        "IFCBEAM" -> "Kiriş"
        "IFCSLAB" -> "Döşeme"
        "IFCFOOTING", "IFCPILE" -> "Temel"
        "IFCROOF" -> "Çatı"
        "IFCDOOR" -> "Kapı"
        "IFCWINDOW" -> "Pencere"
        "IFCMEMBER" -> "Çelik / Çubuk Eleman"
        "IFCPLATE" -> "Plaka / Levha"
        "IFCSTAIR", "IFCSTAIRFLIGHT" -> "Merdiven"
        "IFCRAILING" -> "Korkuluk"
        "IFCCURTAINWALL" -> "Giydirme Cephe"
        "IFCCOVERING" -> "Kaplama"
        "IFCFASTENER", "IFCMECHANICALFASTENER" -> "Bağlantı / Civata"
        "IFCBUILDINGELEMENTPROXY" -> "Diğer Yapı Elemanı"
        else -> type.removePrefix("IFC")
    }

    private fun defaultColorForType(type: String): FloatArray = when (type) {
        "IFCWALL", "IFCWALLSTANDARDCASE" -> floatArrayOf(0.90f, 0.89f, 0.85f, 1.0f)
        "IFCCOLUMN" -> floatArrayOf(0.68f, 0.72f, 0.77f, 1.0f)
        "IFCBEAM" -> floatArrayOf(0.56f, 0.63f, 0.72f, 1.0f)
        "IFCSLAB" -> floatArrayOf(0.74f, 0.76f, 0.78f, 1.0f)
        "IFCFOOTING", "IFCPILE" -> floatArrayOf(0.48f, 0.51f, 0.55f, 1.0f)
        "IFCROOF" -> floatArrayOf(0.62f, 0.28f, 0.22f, 1.0f)
        "IFCDOOR" -> floatArrayOf(0.50f, 0.32f, 0.20f, 1.0f)
        "IFCWINDOW", "IFCCURTAINWALL" -> floatArrayOf(0.32f, 0.68f, 0.88f, 0.42f)
        "IFCMEMBER", "IFCPLATE" -> floatArrayOf(0.38f, 0.52f, 0.66f, 1.0f)
        "IFCSTAIR", "IFCSTAIRFLIGHT" -> floatArrayOf(0.76f, 0.72f, 0.66f, 1.0f)
        "IFCRAILING" -> floatArrayOf(0.28f, 0.32f, 0.36f, 1.0f)
        else -> floatArrayOf(0.72f, 0.75f, 0.78f, 1.0f)
    }

    fun parse(file: File): IfcDocument {
        val entities = HashMap<Int, StepEntity>(4096)
        var schema = "IFC2X3"

        BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8), 65536).use { br ->
            val sb = StringBuilder(256)
            var inStr = false
            while (true) {
                val line = br.readLine() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith("FILE_SCHEMA")) {
                    val q1 = trimmed.indexOf('\'')
                    val q2 = if (q1 >= 0) trimmed.indexOf('\'', q1 + 1) else -1
                    if (q1 >= 0 && q2 > q1) schema = trimmed.substring(q1 + 1, q2)
                    continue
                }
                if (sb.isEmpty() && !trimmed.startsWith("#")) continue

                for (ch in trimmed) {
                    if (ch == '\'') inStr = !inStr
                    if (ch == ';' && !inStr) {
                        parseStepStatement(sb.toString(), entities)
                        sb.setLength(0)
                    } else {
                        sb.append(ch)
                    }
                }
            }
            if (sb.isNotEmpty()) {
                parseStepStatement(sb.toString(), entities)
            }
        }

        return MeshBuilder(entities, schema).build()
    }

    private fun parseStepStatement(stmt: String, out: HashMap<Int, StepEntity>) {
        val s = stmt.trim()
        if (!s.startsWith("#")) return
        val eq = s.indexOf('=')
        if (eq <= 1) return
        val id = s.substring(1, eq).trim().toIntOrNull() ?: return
        val openP = s.indexOf('(', eq + 1)
        val closeP = s.lastIndexOf(')')
        if (openP < 0 || closeP <= openP) return
        val type = s.substring(eq + 1, openP).trim().uppercase(Locale.ROOT)
        val rawArgs = s.substring(openP + 1, closeP)
        out[id] = StepEntity(id, type, rawArgs)
    }

    fun writeDxf(doc: IfcDocument, outFile: File) {
        BufferedWriter(OutputStreamWriter(FileOutputStream(outFile), Charsets.UTF_8), 65536).use { w ->
            fun pair(code: Int, value: String) {
                w.write(code.toString())
                w.write("\n")
                w.write(value)
                w.write("\n")
            }
            fun fmt(v: Float): String = String.format(Locale.US, "%.4f", v)

            pair(0, "SECTION")
            pair(2, "HEADER")
            pair(9, "\$ACADVER")
            pair(1, "AC1015")
            pair(0, "ENDSEC")

            pair(0, "SECTION")
            pair(2, "ENTITIES")
            var written = 0
            val maxFaces = 80_000
            for (g in doc.groups) {
                val layerName = g.categoryLabel.replace(' ', '_')
                val data = g.vertexData
                var i = 0
                while (i + 17 < data.size && written < maxFaces) {
                    pair(0, "3DFACE")
                    pair(8, layerName)
                    pair(10, fmt(data[i])); pair(20, fmt(data[i + 1])); pair(30, fmt(data[i + 2]))
                    pair(11, fmt(data[i + 6])); pair(21, fmt(data[i + 7])); pair(31, fmt(data[i + 8]))
                    pair(12, fmt(data[i + 12])); pair(22, fmt(data[i + 13])); pair(32, fmt(data[i + 14]))
                    pair(13, fmt(data[i + 12])); pair(23, fmt(data[i + 13])); pair(33, fmt(data[i + 14]))
                    i += 18
                    written++
                }
            }
            pair(0, "ENDSEC")
            pair(0, "EOF")
        }
    }

    private class MeshBuilder(
        private val entities: HashMap<Int, StepEntity>,
        private val schema: String
    ) {
        private val argsCache = HashMap<Int, List<String>>()
        private val placementCache = HashMap<Int, DoubleArray>()
        private val itemColorMap = HashMap<Int, FloatArray>()
        private val elementStoreyMap = HashMap<Int, String>()
        private val unitScale: Double = detectLengthScale()

        private var minX = Float.POSITIVE_INFINITY
        private var minY = Float.POSITIVE_INFINITY
        private var minZ = Float.POSITIVE_INFINITY
        private var maxX = Float.NEGATIVE_INFINITY
        private var maxY = Float.NEGATIVE_INFINITY
        private var maxZ = Float.NEGATIVE_INFINITY

        fun build(): IfcDocument {
            buildStyleMap()
            buildStoreyMap()

            val groups = ArrayList<IfcMeshGroup>(256)
            val categories = LinkedHashMap<String, IfcFilterItem>()
            val storeys = LinkedHashMap<String, IfcFilterItem>()
            var totalTriangles = 0

            val sortedIds = entities.keys.sorted()
            for (id in sortedIds) {
                val ent = entities[id] ?: continue
                if (ent.type !in BUILDING_TYPES) continue
                val args = getArgs(id)
                if (args.size < 7) continue
                val name = decodeStepString(args[2]).ifBlank { categoryLabelTr(ent.type) }
                val placementId = parseRef(args[5])
                val repId = parseRef(args[6])
                if (repId <= 0) continue

                val worldMat = if (placementId > 0) resolveLocalPlacement(placementId) else identity4()
                val storeyName = elementStoreyMap[id] ?: "Genel"
                val catLabel = categoryLabelTr(ent.type)

                val itemMeshes = ArrayList<Pair<FloatArray, FloatArray>>() // (colorRgba, vertexData)
                extractProductRep(repId, worldMat, defaultColorForType(ent.type), itemMeshes)

                if (itemMeshes.isEmpty()) continue
                val catItem = categories.getOrPut(ent.type) { IfcFilterItem(ent.type, catLabel, true, 0) }
                catItem.count++
                val stItem = storeys.getOrPut(storeyName) { IfcFilterItem(storeyName, storeyName, true, 0) }
                stItem.count++

                for ((col, vData) in itemMeshes) {
                    if (vData.isEmpty()) continue
                    val grp = IfcMeshGroup(
                        id = id,
                        type = ent.type,
                        categoryLabel = catLabel,
                        storey = storeyName,
                        name = name,
                        r = col[0],
                        g = col[1],
                        b = col[2],
                        a = col[3],
                        vertexData = vData
                    )
                    groups.add(grp)
                    totalTriangles += grp.triangleCount
                }
            }

            if (!minX.isFinite()) {
                minX = -5f; minY = -5f; minZ = 0f
                maxX = 5f; maxY = 5f; maxZ = 5f
            }

            return IfcDocument(
                groups = groups,
                categories = categories,
                storeys = storeys,
                minX = minX,
                minY = minY,
                minZ = minZ,
                maxX = maxX,
                maxY = maxY,
                maxZ = maxZ,
                schema = schema,
                elementCount = categories.values.sumOf { it.count },
                triangleCount = totalTriangles
            )
        }

        private fun detectLengthScale(): Double {
            for (ent in entities.values) {
                if (ent.type == "IFCSIUNIT") {
                    val a = splitArgs(ent.rawArgs)
                    if (a.size >= 4 && a[1].contains("LENGTHUNIT")) {
                        val prefix = a[2].trim().uppercase(Locale.ROOT)
                        return when {
                            prefix.contains("MILLI") -> 0.001
                            prefix.contains("CENTI") -> 0.01
                            else -> 1.0
                        }
                    }
                }
            }
            return 1.0
        }

        private fun buildStyleMap() {
            for (ent in entities.values) {
                if (ent.type != "IFCSTYLEDITEM") continue
                val args = getArgs(ent.id)
                if (args.size < 2) continue
                val geomId = parseRef(args[0])
                if (geomId <= 0) continue
                val styleRefs = parseRefList(args[1])
                for (sr in styleRefs) {
                    val col = resolveStyleColor(sr, 0)
                    if (col != null) {
                        itemColorMap[geomId] = col
                        break
                    }
                }
            }
        }

        private fun resolveStyleColor(id: Int, depth: Int): FloatArray? {
            if (id <= 0 || depth > 6) return null
            val ent = entities[id] ?: return null
            val args = getArgs(id)
            return when (ent.type) {
                "IFCCOLOURRGB" -> {
                    if (args.size >= 4) {
                        val r = args[1].toFloatOrNull() ?: 0.7f
                        val g = args[2].toFloatOrNull() ?: 0.7f
                        val b = args[3].toFloatOrNull() ?: 0.7f
                        floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), 1.0f)
                    } else null
                }
                "IFCSURFACESTYLERENDERING" -> {
                    if (args.size >= 2) {
                        val base = resolveStyleColor(parseRef(args[0]), depth + 1) ?: return null
                        val transp = args[1].toFloatOrNull() ?: 0f
                        val alpha = (1f - transp.coerceIn(0f, 0.85f)).coerceIn(0.15f, 1f)
                        floatArrayOf(base[0], base[1], base[2], alpha)
                    } else null
                }
                "IFCSURFACESTYLESHADING" -> {
                    if (args.isNotEmpty()) resolveStyleColor(parseRef(args[0]), depth + 1) else null
                }
                "IFCSURFACESTYLE" -> {
                    if (args.size >= 3) {
                        for (sr in parseRefList(args[2])) {
                            resolveStyleColor(sr, depth + 1)?.let { return it }
                        }
                    }
                    null
                }
                "IFCPRESENTATIONSTYLEASSIGNMENT" -> {
                    if (args.isNotEmpty()) {
                        for (sr in parseRefList(args[0])) {
                            resolveStyleColor(sr, depth + 1)?.let { return it }
                        }
                    }
                    null
                }
                else -> null
            }
        }

        private fun buildStoreyMap() {
            val storeyNames = HashMap<Int, String>()
            for (ent in entities.values) {
                if (ent.type == "IFCBUILDINGSTOREY") {
                    val args = getArgs(ent.id)
                    val nm = if (args.size > 2) decodeStepString(args[2]).trim() else ""
                    storeyNames[ent.id] = nm.ifBlank { "Kat #${ent.id}" }
                }
            }
            for (ent in entities.values) {
                if (ent.type == "IFCRELCONTAINEDINSPATIALSTRUCTURE") {
                    val args = getArgs(ent.id)
                    if (args.size >= 6) {
                        val structId = parseRef(args[5])
                        val stName = storeyNames[structId] ?: continue
                        for (elemId in parseRefList(args[4])) {
                            elementStoreyMap[elemId] = stName
                        }
                    }
                }
            }
        }

        private fun extractProductRep(
            repId: Int,
            worldMat: DoubleArray,
            fallbackColor: FloatArray,
            out: ArrayList<Pair<FloatArray, FloatArray>>
        ) {
            val ent = entities[repId] ?: return
            val args = getArgs(repId)
            if (ent.type == "IFCPRODUCTDEFINITIONSHAPE" && args.size >= 3) {
                for (srId in parseRefList(args[2])) {
                    val sr = entities[srId] ?: continue
                    if (sr.type != "IFCSHAPEREPRESENTATION") continue
                    val srArgs = getArgs(srId)
                    if (srArgs.size < 4) continue
                    val repIdent = decodeStepString(srArgs[1]).lowercase(Locale.ROOT)
                    val repType = decodeStepString(srArgs[2]).lowercase(Locale.ROOT)
                    if (repIdent == "axis" || repIdent == "footprint" || repType == "boundingbox" || repType == "curve2d") continue
                    for (itemId in parseRefList(srArgs[3])) {
                        extractGeomItem(itemId, worldMat, fallbackColor, out, 0)
                    }
                }
            }
        }

        private fun extractGeomItem(
            itemId: Int,
            worldMat: DoubleArray,
            fallbackColor: FloatArray,
            out: ArrayList<Pair<FloatArray, FloatArray>>,
            depth: Int
        ) {
            if (itemId <= 0 || depth > 8) return
            val ent = entities[itemId] ?: return
            val col = itemColorMap[itemId] ?: fallbackColor
            val args = getArgs(itemId)

            when (ent.type) {
                "IFCEXTRUDEDAREASOLID" -> {
                    if (args.size < 4) return
                    val profileId = parseRef(args[0])
                    val posId = parseRef(args[1])
                    val dirId = parseRef(args[2])
                    val depthVal = (args[3].toDoubleOrNull() ?: return) * unitScale
                    if (!depthVal.isFinite() || abs(depthVal) < 1e-6) return
                    val localMat = if (posId > 0) resolveAxis2Placement3D(posId) else identity4()
                    val mat = mul4(worldMat, localMat)
                    val dir = resolveDirection3D(dirId) ?: doubleArrayOf(0.0, 0.0, 1.0)
                    val dLen = sqrt(dir[0] * dir[0] + dir[1] * dir[1] + dir[2] * dir[2]).coerceAtLeast(1e-9)
                    val dx = (dir[0] / dLen) * depthVal
                    val dy = (dir[1] / dLen) * depthVal
                    val dz = (dir[2] / dLen) * depthVal
                    val profilePts = resolveProfile2D(profileId) ?: return
                    if (profilePts.size < 6) return
                    val vData = extrudeProfile(profilePts, dx, dy, dz, mat)
                    if (vData.isNotEmpty()) out.add(Pair(col, vData))
                }
                "IFCFACETEDBREP" -> {
                    if (args.isEmpty()) return
                    val shellId = parseRef(args[0])
                    val vData = extractClosedShell(shellId, worldMat)
                    if (vData.isNotEmpty()) out.add(Pair(col, vData))
                }
                "IFCTRIANGULATEDFACESET" -> {
                    if (args.size < 4) return
                    val coords = resolveCartesianPointList3D(parseRef(args[0])) ?: return
                    val faces = parseIntTuples(args[3])
                    val buf = FloatArrayList(faces.size * 18)
                    for (tri in faces) {
                        if (tri.size < 3) continue
                        val i0 = (tri[0] - 1) * 3; val i1 = (tri[1] - 1) * 3; val i2 = (tri[2] - 1) * 3
                        if (i0 < 0 || i1 < 0 || i2 < 0 || i0 + 2 >= coords.size || i1 + 2 >= coords.size || i2 + 2 >= coords.size) continue
                        emitTriangleTransformed(
                            coords[i0], coords[i0 + 1], coords[i0 + 2],
                            coords[i1], coords[i1 + 1], coords[i1 + 2],
                            coords[i2], coords[i2 + 1], coords[i2 + 2],
                            worldMat, buf
                        )
                    }
                    if (buf.size > 0) out.add(Pair(col, buf.toFloatArray()))
                }
                "IFCPOLYGONALFACESET" -> {
                    if (args.size < 3) return
                    val coords = resolveCartesianPointList3D(parseRef(args[0])) ?: return
                    val faceRefs = parseRefList(args[2])
                    val buf = FloatArrayList(faceRefs.size * 36)
                    for (fId in faceRefs) {
                        val fEnt = entities[fId] ?: continue
                        val fArgs = getArgs(fId)
                        if (fArgs.isEmpty()) continue
                        val idxList = parseIntList(fArgs[0])
                        if (idxList.size < 3) continue
                        val p0 = (idxList[0] - 1) * 3
                        if (p0 < 0 || p0 + 2 >= coords.size) continue
                        for (k in 1 until idxList.size - 1) {
                            val p1 = (idxList[k] - 1) * 3
                            val p2 = (idxList[k + 1] - 1) * 3
                            if (p1 < 0 || p2 < 0 || p1 + 2 >= coords.size || p2 + 2 >= coords.size) continue
                            emitTriangleTransformed(
                                coords[p0], coords[p0 + 1], coords[p0 + 2],
                                coords[p1], coords[p1 + 1], coords[p1 + 2],
                                coords[p2], coords[p2 + 1], coords[p2 + 2],
                                worldMat, buf
                            )
                        }
                    }
                    if (buf.size > 0) out.add(Pair(col, buf.toFloatArray()))
                }
                "IFCMAPPEDITEM" -> {
                    if (args.size < 2) return
                    val mapId = parseRef(args[0])
                    val targetId = parseRef(args[1])
                    val mapEnt = entities[mapId] ?: return
                    if (mapEnt.type != "IFCREPRESENTATIONMAP") return
                    val mArgs = getArgs(mapId)
                    if (mArgs.size < 2) return
                    val originMat = resolveAxis2Placement3D(parseRef(mArgs[0]))
                    val targetMat = resolveCartesianTransform3D(targetId)
                    val combined = mul4(worldMat, mul4(targetMat, originMat))
                    val mappedRep = entities[parseRef(mArgs[1])] ?: return
                    val mrArgs = getArgs(mappedRep.id)
                    if (mrArgs.size >= 4) {
                        for (subId in parseRefList(mrArgs[3])) {
                            extractGeomItem(subId, combined, col, out, depth + 1)
                        }
                    }
                }
                "IFCBOOLEANCLIPPINGRESULT", "IFCBOOLEANRESULT" -> {
                    // Render primary solid operand so Tekla/Revit cut beams & slabs remain visible
                    if (args.size >= 2) {
                        extractGeomItem(parseRef(args[1]), worldMat, col, out, depth + 1)
                    }
                }
                "IFCSHELLBASEDSURFACEMODEL", "IFCFACEBASEDSURFACEMODEL" -> {
                    if (args.isNotEmpty()) {
                        for (sId in parseRefList(args[0])) {
                            val vData = extractClosedShell(sId, worldMat)
                            if (vData.isNotEmpty()) out.add(Pair(col, vData))
                        }
                    }
                }
            }
        }

        private fun extractClosedShell(shellId: Int, worldMat: DoubleArray): FloatArray {
            val ent = entities[shellId] ?: return FloatArray(0)
            val args = getArgs(shellId)
            if (args.isEmpty()) return FloatArray(0)
            val faceIds = parseRefList(args[0])
            val buf = FloatArrayList(faceIds.size * 36)
            for (fId in faceIds) {
                val fEnt = entities[fId] ?: continue
                val fArgs = getArgs(fId)
                if (fArgs.isEmpty()) continue
                for (bId in parseRefList(fArgs[0])) {
                    val bEnt = entities[bId] ?: continue
                    val bArgs = getArgs(bId)
                    if (bArgs.isEmpty()) continue
                    val loopId = parseRef(bArgs[0])
                    val loopEnt = entities[loopId] ?: continue
                    if (loopEnt.type != "IFCPOLYLOOP") continue
                    val ptIds = parseRefList(getArgs(loopId).firstOrNull() ?: continue)
                    if (ptIds.size < 3) continue
                    val p0 = resolvePoint3D(ptIds[0]) ?: continue
                    for (k in 1 until ptIds.size - 1) {
                        val p1 = resolvePoint3D(ptIds[k]) ?: continue
                        val p2 = resolvePoint3D(ptIds[k + 1]) ?: continue
                        emitTriangleTransformed(
                            p0[0], p0[1], p0[2],
                            p1[0], p1[1], p1[2],
                            p2[0], p2[1], p2[2],
                            worldMat, buf
                        )
                    }
                }
            }
            return buf.toFloatArray()
        }

        private fun resolveProfile2D(profileId: Int): DoubleArray? {
            val ent = entities[profileId] ?: return null
            val args = getArgs(profileId)
            val pts: DoubleArray = when (ent.type) {
                "IFCRECTANGLEPROFILEDEF", "IFCRECTANGLEHOLLOWPROFILEDEF" -> {
                    if (args.size < 5) return null
                    val hx = (args[3].toDoubleOrNull() ?: return null) * unitScale * 0.5
                    val hy = (args[4].toDoubleOrNull() ?: return null) * unitScale * 0.5
                    doubleArrayOf(-hx, -hy, hx, -hy, hx, hy, -hx, hy)
                }
                "IFCCIRCLEPROFILEDEF", "IFCCIRCLEHOLLOWPROFILEDEF" -> {
                    if (args.size < 4) return null
                    val r = (args[3].toDoubleOrNull() ?: return null) * unitScale
                    val segs = 16
                    DoubleArray(segs * 2).also { arr ->
                        for (i in 0 until segs) {
                            val a = 2.0 * PI * i / segs
                            arr[i * 2] = cos(a) * r
                            arr[i * 2 + 1] = sin(a) * r
                        }
                    }
                }
                "IFCISHAPEPROFILEDEF" -> {
                    if (args.size < 7) return null
                    val w = (args[3].toDoubleOrNull() ?: return null) * unitScale * 0.5
                    val h = (args[4].toDoubleOrNull() ?: return null) * unitScale * 0.5
                    val tw = (args[5].toDoubleOrNull() ?: (w * 0.2)) * unitScale * 0.5
                    val tf = (args[6].toDoubleOrNull() ?: (h * 0.15)) * unitScale
                    val yi = (h - tf).coerceAtLeast(0.0)
                    doubleArrayOf(
                        -w, -h, w, -h, w, -yi, tw, -yi,
                        tw, yi, w, yi, w, h, -w, h,
                        -w, yi, -tw, yi, -tw, -yi, -w, -yi
                    )
                }
                "IFCLSHAPEPROFILEDEF" -> {
                    if (args.size < 6) return null
                    val d = (args[3].toDoubleOrNull() ?: return null) * unitScale
                    val w = (args[4].toDoubleOrNull() ?: d) * unitScale
                    val t = (args[5].toDoubleOrNull() ?: (d * 0.12)) * unitScale
                    doubleArrayOf(-w * 0.5, -d * 0.5, w * 0.5, -d * 0.5, w * 0.5, -d * 0.5 + t, -w * 0.5 + t, -d * 0.5 + t, -w * 0.5 + t, d * 0.5, -w * 0.5, d * 0.5)
                }
                "IFCUSHAPEPROFILEDEF" -> {
                    if (args.size < 7) return null
                    val d = (args[3].toDoubleOrNull() ?: return null) * unitScale * 0.5
                    val w = (args[4].toDoubleOrNull() ?: return null) * unitScale * 0.5
                    val tw = (args[5].toDoubleOrNull() ?: (w * 0.2)) * unitScale
                    val tf = (args[6].toDoubleOrNull() ?: (d * 0.2)) * unitScale
                    doubleArrayOf(-w, -d, w, -d, w, -d + tf, -w + tw, -d + tf, -w + tw, d - tf, w, d - tf, w, d, -w, d)
                }
                "IFCARBITRARYCLOSEDPROFILEDEF", "IFCARBITRARYPROFILEDEFWITHVOIDS" -> {
                    if (args.size < 3) return null
                    resolveCurve2D(parseRef(args[2])) ?: return null
                }
                else -> return null
            }

            // Apply optional 2D profile position (args[2] for parameterized profiles)
            if (ent.type != "IFCARBITRARYCLOSEDPROFILEDEF" && ent.type != "IFCARBITRARYPROFILEDEFWITHVOIDS" && args.size >= 3) {
                val pos2dId = parseRef(args[2])
                if (pos2dId > 0) {
                    applyPlacement2D(pts, pos2dId)
                }
            }
            return pts
        }

        private fun resolveCurve2D(curveId: Int): DoubleArray? {
            val ent = entities[curveId] ?: return null
            val args = getArgs(curveId)
            return when (ent.type) {
                "IFCPOLYLINE" -> {
                    if (args.isEmpty()) return null
                    val ptIds = parseRefList(args[0])
                    if (ptIds.size < 3) return null
                    val list = ArrayList<Double>(ptIds.size * 2)
                    for (pid in ptIds) {
                        val p = resolvePoint2D(pid) ?: continue
                        list.add(p[0]); list.add(p[1])
                    }
                    // Drop duplicate closing vertex
                    if (list.size >= 6 && abs(list[0] - list[list.size - 2]) < 1e-5 && abs(list[1] - list[list.size - 1]) < 1e-5) {
                        list.removeAt(list.lastIndex)
                        list.removeAt(list.lastIndex)
                    }
                    if (list.size < 6) null else DoubleArray(list.size) { list[it] }
                }
                "IFCINDEXEDPOLYCURVE" -> {
                    if (args.isEmpty()) return null
                    val pts = resolveCartesianPointList2D(parseRef(args[0])) ?: return null
                    if (pts.size < 6) null else pts
                }
                else -> null
            }
        }

        private fun applyPlacement2D(pts: DoubleArray, posId: Int) {
            val ent = entities[posId] ?: return
            if (ent.type != "IFCAXIS2PLACEMENT2D") return
            val args = getArgs(posId)
            val loc = if (args.isNotEmpty()) resolvePoint2D(parseRef(args[0])) ?: doubleArrayOf(0.0, 0.0) else doubleArrayOf(0.0, 0.0)
            val dir = if (args.size >= 2) resolveDirection2D(parseRef(args[1])) ?: doubleArrayOf(1.0, 0.0) else doubleArrayOf(1.0, 0.0)
            val len = sqrt(dir[0] * dir[0] + dir[1] * dir[1]).coerceAtLeast(1e-9)
            val cx = dir[0] / len
            val sy = dir[1] / len
            var i = 0
            while (i + 1 < pts.size) {
                val x = pts[i]
                val y = pts[i + 1]
                pts[i] = loc[0] + x * cx - y * sy
                pts[i + 1] = loc[1] + x * sy + y * cx
                i += 2
            }
        }

        private fun extrudeProfile(
            pts: DoubleArray,
            dx: Double,
            dy: Double,
            dz: Double,
            mat: DoubleArray
        ): FloatArray {
            val n = pts.size / 2
            if (n < 3) return FloatArray(0)
            // Ensure CCW winding for outward normals
            var signedArea = 0.0
            for (i in 0 until n) {
                val j = (i + 1) % n
                signedArea += pts[i * 2] * pts[j * 2 + 1] - pts[j * 2] * pts[i * 2 + 1]
            }
            val ordered = if (signedArea < 0.0) {
                DoubleArray(pts.size).also { rev ->
                    for (i in 0 until n) {
                        val src = (n - 1 - i) * 2
                        rev[i * 2] = pts[src]
                        rev[i * 2 + 1] = pts[src + 1]
                    }
                }
            } else pts

            val buf = FloatArrayList((n * 2 + (n - 2) * 2) * 18)
            // Side walls
            for (i in 0 until n) {
                val j = (i + 1) % n
                val x0 = ordered[i * 2]; val y0 = ordered[i * 2 + 1]
                val x1 = ordered[j * 2]; val y1 = ordered[j * 2 + 1]
                emitTriangleTransformed(x0, y0, 0.0, x1, y1, 0.0, x1 + dx, y1 + dy, dz, mat, buf)
                emitTriangleTransformed(x0, y0, 0.0, x1 + dx, y1 + dy, dz, x0 + dx, y0 + dy, dz, mat, buf)
            }
            // Bottom & top caps (fan triangulation)
            val bx0 = ordered[0]; val by0 = ordered[1]
            for (i in 1 until n - 1) {
                val bx1 = ordered[i * 2]; val by1 = ordered[i * 2 + 1]
                val bx2 = ordered[(i + 1) * 2]; val by2 = ordered[(i + 1) * 2 + 1]
                // Bottom (reversed winding)
                emitTriangleTransformed(bx0, by0, 0.0, bx2, by2, 0.0, bx1, by1, 0.0, mat, buf)
                // Top
                emitTriangleTransformed(bx0 + dx, by0 + dy, dz, bx1 + dx, by1 + dy, dz, bx2 + dx, by2 + dy, dz, mat, buf)
            }
            return buf.toFloatArray()
        }

        private fun emitTriangleTransformed(
            ax: Double, ay: Double, az: Double,
            bx: Double, by: Double, bz: Double,
            cx: Double, cy: Double, cz: Double,
            m: DoubleArray,
            out: FloatArrayList
        ) {
            val p0x = (m[0] * ax + m[4] * ay + m[8] * az + m[12]).toFloat()
            val p0y = (m[1] * ax + m[5] * ay + m[9] * az + m[13]).toFloat()
            val p0z = (m[2] * ax + m[6] * ay + m[10] * az + m[14]).toFloat()

            val p1x = (m[0] * bx + m[4] * by + m[8] * bz + m[12]).toFloat()
            val p1y = (m[1] * bx + m[5] * by + m[9] * bz + m[13]).toFloat()
            val p1z = (m[2] * bx + m[6] * by + m[10] * bz + m[14]).toFloat()

            val p2x = (m[0] * cx + m[4] * cy + m[8] * cz + m[12]).toFloat()
            val p2y = (m[1] * cx + m[5] * cy + m[9] * cz + m[13]).toFloat()
            val p2z = (m[2] * cx + m[6] * cy + m[10] * cz + m[14]).toFloat()

            val ux = p1x - p0x; val uy = p1y - p0y; val uz = p1z - p0z
            val vx = p2x - p0x; val vy = p2y - p0y; val vz = p2z - p0z
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val nLen = sqrt(nx * nx + ny * ny + nz * nz)
            if (nLen < 1e-7f) return
            nx /= nLen; ny /= nLen; nz /= nLen

            includeBounds(p0x, p0y, p0z)
            includeBounds(p1x, p1y, p1z)
            includeBounds(p2x, p2y, p2z)

            out.addVertex(p0x, p0y, p0z, nx, ny, nz)
            out.addVertex(p1x, p1y, p1z, nx, ny, nz)
            out.addVertex(p2x, p2y, p2z, nx, ny, nz)
        }

        private fun includeBounds(x: Float, y: Float, z: Float) {
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }

        private fun resolveLocalPlacement(id: Int): DoubleArray {
            placementCache[id]?.let { return it }
            val ent = entities[id] ?: return identity4()
            if (ent.type != "IFCLOCALPLACEMENT") return identity4()
            val args = getArgs(id)
            val parentId = if (args.isNotEmpty()) parseRef(args[0]) else -1
            val relId = if (args.size >= 2) parseRef(args[1]) else -1
            val local = if (relId > 0) resolveAxis2Placement3D(relId) else identity4()
            val res = if (parentId > 0 && parentId != id) {
                mul4(resolveLocalPlacement(parentId), local)
            } else local
            placementCache[id] = res
            return res
        }

        private fun resolveAxis2Placement3D(id: Int): DoubleArray {
            val ent = entities[id] ?: return identity4()
            if (ent.type != "IFCAXIS2PLACEMENT3D") return identity4()
            val args = getArgs(id)
            val loc = if (args.isNotEmpty()) resolvePoint3D(parseRef(args[0])) ?: doubleArrayOf(0.0, 0.0, 0.0) else doubleArrayOf(0.0, 0.0, 0.0)
            var zAxis = if (args.size >= 2) resolveDirection3D(parseRef(args[1])) ?: doubleArrayOf(0.0, 0.0, 1.0) else doubleArrayOf(0.0, 0.0, 1.0)
            val refX = if (args.size >= 3) resolveDirection3D(parseRef(args[2])) else null
            zAxis = normalize3(zAxis)
            var xAxis = if (refX != null) {
                val dot = refX[0] * zAxis[0] + refX[1] * zAxis[1] + refX[2] * zAxis[2]
                doubleArrayOf(refX[0] - dot * zAxis[0], refX[1] - dot * zAxis[1], refX[2] - dot * zAxis[2])
            } else {
                if (abs(zAxis[0]) < 0.9) doubleArrayOf(1.0 - zAxis[0] * zAxis[0], -zAxis[0] * zAxis[1], -zAxis[0] * zAxis[2])
                else doubleArrayOf(-zAxis[1] * zAxis[0], 1.0 - zAxis[1] * zAxis[1], -zAxis[1] * zAxis[2])
            }
            xAxis = normalize3(xAxis)
            val yAxis = doubleArrayOf(
                zAxis[1] * xAxis[2] - zAxis[2] * xAxis[1],
                zAxis[2] * xAxis[0] - zAxis[0] * xAxis[2],
                zAxis[0] * xAxis[1] - zAxis[1] * xAxis[0]
            )
            return doubleArrayOf(
                xAxis[0], xAxis[1], xAxis[2], 0.0,
                yAxis[0], yAxis[1], yAxis[2], 0.0,
                zAxis[0], zAxis[1], zAxis[2], 0.0,
                loc[0], loc[1], loc[2], 1.0
            )
        }

        private fun resolveCartesianTransform3D(id: Int): DoubleArray {
            val ent = entities[id] ?: return identity4()
            if (!ent.type.startsWith("IFCCARTESIANTRANSFORMATIONOPERATOR")) return identity4()
            val args = getArgs(id)
            val ax1 = if (args.isNotEmpty()) resolveDirection3D(parseRef(args[0])) else null
            val ax2 = if (args.size >= 2) resolveDirection3D(parseRef(args[1])) else null
            val loc = if (args.size >= 3) resolvePoint3D(parseRef(args[2])) ?: doubleArrayOf(0.0, 0.0, 0.0) else doubleArrayOf(0.0, 0.0, 0.0)
            val sc = if (args.size >= 4) args[3].toDoubleOrNull() ?: 1.0 else 1.0
            val ax3 = if (args.size >= 5) resolveDirection3D(parseRef(args[4])) else null
            val x = normalize3(ax1 ?: doubleArrayOf(1.0, 0.0, 0.0))
            val y = normalize3(ax2 ?: doubleArrayOf(0.0, 1.0, 0.0))
            val z = normalize3(ax3 ?: doubleArrayOf(
                x[1] * y[2] - x[2] * y[1],
                x[2] * y[0] - x[0] * y[2],
                x[0] * y[1] - x[1] * y[0]
            ))
            return doubleArrayOf(
                x[0] * sc, x[1] * sc, x[2] * sc, 0.0,
                y[0] * sc, y[1] * sc, y[2] * sc, 0.0,
                z[0] * sc, z[1] * sc, z[2] * sc, 0.0,
                loc[0], loc[1], loc[2], 1.0
            )
        }

        private fun resolvePoint3D(id: Int): DoubleArray? {
            val ent = entities[id] ?: return null
            if (ent.type != "IFCCARTESIANPOINT") return null
            val nums = parseDoubleList(getArgs(id).firstOrNull() ?: return null)
            if (nums.size < 2) return null
            val z = if (nums.size >= 3) nums[2] else 0.0
            return doubleArrayOf(nums[0] * unitScale, nums[1] * unitScale, z * unitScale)
        }

        private fun resolvePoint2D(id: Int): DoubleArray? {
            val ent = entities[id] ?: return null
            if (ent.type != "IFCCARTESIANPOINT") return null
            val nums = parseDoubleList(getArgs(id).firstOrNull() ?: return null)
            if (nums.size < 2) return null
            return doubleArrayOf(nums[0] * unitScale, nums[1] * unitScale)
        }

        private fun resolveDirection3D(id: Int): DoubleArray? {
            val ent = entities[id] ?: return null
            if (ent.type != "IFCDIRECTION") return null
            val nums = parseDoubleList(getArgs(id).firstOrNull() ?: return null)
            if (nums.size < 2) return null
            val z = if (nums.size >= 3) nums[2] else 0.0
            return doubleArrayOf(nums[0], nums[1], z)
        }

        private fun resolveDirection2D(id: Int): DoubleArray? {
            val ent = entities[id] ?: return null
            if (ent.type != "IFCDIRECTION") return null
            val nums = parseDoubleList(getArgs(id).firstOrNull() ?: return null)
            if (nums.size < 2) return null
            return doubleArrayOf(nums[0], nums[1])
        }

        private fun resolveCartesianPointList3D(id: Int): DoubleArray? {
            val ent = entities[id] ?: return null
            if (ent.type != "IFCCARTESIANPOINTLIST3D") return null
            val tuples = parseDoubleTuples(getArgs(id).firstOrNull() ?: return null)
            val arr = DoubleArray(tuples.size * 3)
            for (i in tuples.indices) {
                val t = tuples[i]
                if (t.size >= 3) {
                    arr[i * 3] = t[0] * unitScale
                    arr[i * 3 + 1] = t[1] * unitScale
                    arr[i * 3 + 2] = t[2] * unitScale
                }
            }
            return arr
        }

        private fun resolveCartesianPointList2D(id: Int): DoubleArray? {
            val ent = entities[id] ?: return null
            if (ent.type != "IFCCARTESIANPOINTLIST2D") return null
            val tuples = parseDoubleTuples(getArgs(id).firstOrNull() ?: return null)
            val arr = DoubleArray(tuples.size * 2)
            for (i in tuples.indices) {
                val t = tuples[i]
                if (t.size >= 2) {
                    arr[i * 2] = t[0] * unitScale
                    arr[i * 2 + 1] = t[1] * unitScale
                }
            }
            return arr
        }

        private fun getArgs(id: Int): List<String> {
            argsCache[id]?.let { return it }
            val ent = entities[id] ?: return emptyList()
            val parsed = splitArgs(ent.rawArgs)
            argsCache[id] = parsed
            return parsed
        }
    }

    private class FloatArrayList(initialCap: Int) {
        private var data = FloatArray(initialCap.coerceAtLeast(64))
        var size = 0
            private set

        fun addVertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float) {
            if (size + 6 > data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = x; data[size++] = y; data[size++] = z
            data[size++] = nx; data[size++] = ny; data[size++] = nz
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }

    private fun identity4(): DoubleArray = doubleArrayOf(
        1.0, 0.0, 0.0, 0.0,
        0.0, 1.0, 0.0, 0.0,
        0.0, 0.0, 1.0, 0.0,
        0.0, 0.0, 0.0, 1.0
    )

    private fun mul4(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(16)
        for (c in 0..3) {
            for (row in 0..3) {
                r[c * 4 + row] =
                    a[0 * 4 + row] * b[c * 4 + 0] +
                    a[1 * 4 + row] * b[c * 4 + 1] +
                    a[2 * 4 + row] * b[c * 4 + 2] +
                    a[3 * 4 + row] * b[c * 4 + 3]
            }
        }
        return r
    }

    private fun normalize3(v: DoubleArray): DoubleArray {
        val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        return if (l > 1e-9) doubleArrayOf(v[0] / l, v[1] / l, v[2] / l) else doubleArrayOf(0.0, 0.0, 1.0)
    }

    private fun splitArgs(raw: String): List<String> {
        val out = ArrayList<String>(8)
        var depth = 0
        var inStr = false
        var start = 0
        for (i in raw.indices) {
            val ch = raw[i]
            if (ch == '\'') inStr = !inStr
            else if (!inStr) {
                if (ch == '(') depth++
                else if (ch == ')') depth--
                else if (ch == ',' && depth == 0) {
                    out.add(raw.substring(start, i).trim())
                    start = i + 1
                }
            }
        }
        if (start <= raw.length) out.add(raw.substring(start).trim())
        return out
    }

    private fun parseRef(s: String): Int {
        val t = s.trim()
        return if (t.startsWith("#")) t.substring(1).toIntOrNull() ?: -1 else -1
    }

    private fun parseRefList(s: String): IntArray {
        val t = s.trim()
        val inner = if (t.startsWith("(") && t.endsWith(")")) t.substring(1, t.length - 1) else t
        if (inner.isBlank()) return IntArray(0)
        val parts = inner.split(',')
        val tmp = IntArray(parts.size)
        var n = 0
        for (p in parts) {
            val id = parseRef(p)
            if (id > 0) tmp[n++] = id
        }
        return tmp.copyOf(n)
    }

    private fun parseDoubleList(s: String): DoubleArray {
        val t = s.trim()
        val inner = if (t.startsWith("(") && t.endsWith(")")) t.substring(1, t.length - 1) else t
        if (inner.isBlank()) return DoubleArray(0)
        val parts = inner.split(',')
        val tmp = DoubleArray(parts.size)
        var n = 0
        for (p in parts) {
            val v = p.trim().toDoubleOrNull()
            if (v != null) tmp[n++] = v
        }
        return tmp.copyOf(n)
    }

    private fun parseIntList(s: String): IntArray {
        val t = s.trim()
        val inner = if (t.startsWith("(") && t.endsWith(")")) t.substring(1, t.length - 1) else t
        if (inner.isBlank()) return IntArray(0)
        val parts = inner.split(',')
        val tmp = IntArray(parts.size)
        var n = 0
        for (p in parts) {
            val v = p.trim().toIntOrNull()
            if (v != null) tmp[n++] = v
        }
        return tmp.copyOf(n)
    }

    private fun parseIntTuples(s: String): List<IntArray> {
        val t = s.trim()
        val body = if (t.startsWith("(") && t.endsWith(")")) t.substring(1, t.length - 1) else t
        val out = ArrayList<IntArray>()
        var i = 0
        while (i < body.length) {
            val o = body.indexOf('(', i)
            if (o < 0) break
            val c = body.indexOf(')', o + 1)
            if (c < 0) break
            val inner = body.substring(o + 1, c)
            val arr = parseIntList(inner)
            if (arr.isNotEmpty()) out.add(arr)
            i = c + 1
        }
        return out
    }

    private fun parseDoubleTuples(s: String): List<DoubleArray> {
        val t = s.trim()
        val body = if (t.startsWith("(") && t.endsWith(")")) t.substring(1, t.length - 1) else t
        val out = ArrayList<DoubleArray>()
        var i = 0
        while (i < body.length) {
            val o = body.indexOf('(', i)
            if (o < 0) break
            val c = body.indexOf(')', o + 1)
            if (c < 0) break
            val inner = body.substring(o + 1, c)
            val arr = parseDoubleList(inner)
            if (arr.isNotEmpty()) out.add(arr)
            i = c + 1
        }
        return out
    }

    private fun decodeStepString(raw: String): String {
        val t = raw.trim()
        if (t == "$" || t.isEmpty()) return ""
        val unquoted = if (t.startsWith("'") && t.endsWith("'") && t.length >= 2) {
            t.substring(1, t.length - 1).replace("''", "'")
        } else t
        if (!unquoted.contains("\\X")) return unquoted
        val sb = StringBuilder(unquoted.length)
        var i = 0
        while (i < unquoted.length) {
            if (i + 3 < unquoted.length && unquoted[i] == '\\' && unquoted[i + 1] == 'X' && unquoted[i + 2] == '2' && unquoted[i + 3] == '\\') {
                val endIdx = unquoted.indexOf("\\X0\\", i + 4)
                if (endIdx > i + 4) {
                    val hex = unquoted.substring(i + 4, endIdx)
                    var h = 0
                    while (h + 4 <= hex.length) {
                        val cp = hex.substring(h, h + 4).toIntOrNull(16)
                        if (cp != null) sb.append(Char(cp))
                        h += 4
                    }
                    i = endIdx + 4
                    continue
                }
            }
            sb.append(unquoted[i])
            i++
        }
        return sb.toString()
    }
}
