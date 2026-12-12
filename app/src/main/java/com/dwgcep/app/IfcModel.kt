package com.dwgcep.app

data class IfcFilterItem(
    val key: String,
    val label: String,
    var visible: Boolean = true,
    var count: Int = 0
)

class IfcMeshGroup(
    val id: Int,
    val type: String,
    val categoryLabel: String,
    val storey: String,
    val name: String,
    val material: String,
    val profileName: String,
    val properties: Map<String, String>,
    val r: Float,
    val g: Float,
    val b: Float,
    val a: Float,
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
    // Packed interleaved triangles: [x, y, z, nx, ny, nz] * 3 per triangle
    val vertexData: FloatArray
) {
    val vertexCount: Int get() = vertexData.size / 6
    val triangleCount: Int get() = vertexData.size / 18
    val isTransparent: Boolean get() = a < 0.98f
    val centerX: Float get() = (minX + maxX) * 0.5f
    val centerY: Float get() = (minY + maxY) * 0.5f
    val centerZ: Float get() = (minZ + maxZ) * 0.5f
    val sizeX: Float get() = (maxX - minX).coerceAtLeast(0f)
    val sizeY: Float get() = (maxY - minY).coerceAtLeast(0f)
    val sizeZ: Float get() = (maxZ - minZ).coerceAtLeast(0f)
}

data class IfcDocument(
    val groups: List<IfcMeshGroup>,
    val categories: LinkedHashMap<String, IfcFilterItem>,
    val storeys: LinkedHashMap<String, IfcFilterItem>,
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
    val schema: String,
    val elementCount: Int,
    val triangleCount: Int
) {
    val centerX: Float get() = (minX + maxX) * 0.5f
    val centerY: Float get() = (minY + maxY) * 0.5f
    val centerZ: Float get() = (minZ + maxZ) * 0.5f
    val radius: Float get() {
        val dx = maxX - minX
        val dy = maxY - minY
        val dz = maxZ - minZ
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1f) * 0.5f
    }
}
