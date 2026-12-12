package com.dwgcep.app

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.AttributeSet
import android.view.MotionEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class Ifc3DView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    private val renderer = IfcRenderer()

    var onElementPicked: ((IfcMeshGroup?) -> Unit)? = null

    var document: IfcDocument? = null
        set(value) {
            field = value
            renderer.setDocument(value)
            requestRender()
        }

    var darkBackground: Boolean = true
        set(value) {
            field = value
            renderer.darkBackground = value
            requestRender()
        }

    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var moved = false
    private var lastSpan = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private var touchMode = 0 // 0=none, 1=orbit, 2=zoom+pan

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 24, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun fitToModel() {
        renderer.resetCamera()
        requestRender()
    }

    fun rotateYawBy(deltaDeg: Float) {
        renderer.yawDeg = (renderer.yawDeg + deltaDeg) % 360f
        requestRender()
    }

    fun setViewPreset(preset: String) {
        when (preset) {
            "PLAN" -> { renderer.yawDeg = 0f; renderer.pitchDeg = 88f }
            "FRONT" -> { renderer.yawDeg = 0f; renderer.pitchDeg = 4f }
            "SIDE" -> { renderer.yawDeg = 90f; renderer.pitchDeg = 4f }
            else -> { renderer.yawDeg = 42f; renderer.pitchDeg = 26f }
        }
        requestRender()
    }

    fun setClipZ(z: Float) {
        renderer.clipZ = z
        requestRender()
    }

    fun clearSelection() {
        renderer.selectedElementId = -1
        requestRender()
    }

    fun focusOnGroup(grp: IfcMeshGroup) {
        renderer.selectedElementId = grp.id
        renderer.focusOn(grp)
        requestRender()
    }

    fun refreshFilters() {
        requestRender()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchMode = 1
                lastX = event.x
                lastY = event.y
                downX = event.x
                downY = event.y
                downTime = event.eventTime
                moved = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    touchMode = 2
                    moved = true
                    lastSpan = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0)).coerceAtLeast(10f)
                    lastMidX = (event.getX(0) + event.getX(1)) * 0.5f
                    lastMidY = (event.getY(0) + event.getY(1)) * 0.5f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (touchMode == 1 && event.pointerCount == 1) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (hypot(event.x - downX, event.y - downY) > 16f) moved = true
                    renderer.yawDeg = (renderer.yawDeg - dx * 0.35f) % 360f
                    renderer.pitchDeg = (renderer.pitchDeg + dy * 0.30f).coerceIn(-88f, 88f)
                    lastX = event.x
                    lastY = event.y
                    requestRender()
                } else if (touchMode == 2 && event.pointerCount >= 2) {
                    val span = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0)).coerceAtLeast(10f)
                    val midX = (event.getX(0) + event.getX(1)) * 0.5f
                    val midY = (event.getY(0) + event.getY(1)) * 0.5f
                    val zoomRatio = lastSpan / span
                    renderer.zoomDistance(zoomRatio)
                    renderer.panBy(midX - lastMidX, midY - lastMidY, width.coerceAtLeast(1))
                    lastSpan = span
                    lastMidX = midX
                    lastMidY = midY
                    requestRender()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                touchMode = 0
            }
            MotionEvent.ACTION_UP -> {
                if (!moved && (event.eventTime - downTime) < 320L && width > 0 && height > 0) {
                    val hit = renderer.pickAt(event.x, event.y, width, height)
                    renderer.selectedElementId = hit?.id ?: -1
                    requestRender()
                    onElementPicked?.invoke(hit)
                }
                touchMode = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                touchMode = 0
            }
        }
        return true
    }

    private class GpuMesh(val group: IfcMeshGroup, val buffer: FloatBuffer)

    private class IfcRenderer : Renderer {
        @Volatile var darkBackground: Boolean = true
        @Volatile var yawDeg: Float = 42f
        @Volatile var pitchDeg: Float = 26f
        @Volatile var clipZ: Float = Float.POSITIVE_INFINITY
        @Volatile var selectedElementId: Int = -1
        @Volatile private var distance: Float = 30f
        @Volatile private var targetX: Float = 0f
        @Volatile private var targetY: Float = 0f
        @Volatile private var targetZ: Float = 0f
        @Volatile private var modelRadius: Float = 15f
        @Volatile private var pendingDoc: IfcDocument? = null
        @Volatile private var docDirty: Boolean = false

        private var activeDoc: IfcDocument? = null
        private var gpuMeshes: List<GpuMesh> = emptyList()

        private var program = 0
        private var uMvpLoc = 0
        private var uColorLoc = 0
        private var uClipZLoc = 0
        private var aPosLoc = 0
        private var aNormLoc = 0

        private val projMat = FloatArray(16)
        private val viewMat = FloatArray(16)
        private val mvpMat = FloatArray(16)
        private val lastMvpSnapshot = FloatArray(16)
        @Volatile private var hasMvp = false
        private var aspect = 1f

        fun setDocument(doc: IfcDocument?) {
            pendingDoc = doc
            docDirty = true
            selectedElementId = -1
            if (doc != null) {
                modelRadius = doc.radius
                clipZ = doc.maxZ + 1f
                resetCameraInternal(doc)
            } else {
                clipZ = Float.POSITIVE_INFINITY
            }
        }

        fun resetCamera() {
            val d = pendingDoc ?: activeDoc ?: return
            resetCameraInternal(d)
        }

        fun focusOn(grp: IfcMeshGroup) {
            targetX = grp.centerX
            targetY = grp.centerY
            targetZ = grp.centerZ
            val diag = sqrt(grp.sizeX * grp.sizeX + grp.sizeY * grp.sizeY + grp.sizeZ * grp.sizeZ)
            distance = (diag * 1.9f).coerceIn(modelRadius * 0.18f, modelRadius * 4f)
        }

        private fun resetCameraInternal(doc: IfcDocument) {
            targetX = doc.centerX
            targetY = doc.centerY
            targetZ = doc.centerZ
            modelRadius = doc.radius
            distance = (modelRadius * 2.7f).coerceAtLeast(2f)
            yawDeg = 42f
            pitchDeg = 26f
        }

        fun zoomDistance(ratio: Float) {
            distance = (distance * ratio).coerceIn(modelRadius * 0.12f, modelRadius * 14f)
        }

        fun panBy(dxPx: Float, dyPx: Float, viewWidth: Int) {
            val scale = (distance * 1.15f) / viewWidth.toFloat()
            val yawRad = Math.toRadians(yawDeg.toDouble())
            val rightX = -sin(yawRad).toFloat()
            val rightY = cos(yawRad).toFloat()
            targetX -= rightX * dxPx * scale
            targetY -= rightY * dxPx * scale
            targetZ += dyPx * scale
        }

        fun pickAt(sx: Float, sy: Float, vw: Int, vh: Int): IfcMeshGroup? {
            val doc = activeDoc ?: return null
            if (!hasMvp) return null
            val inv = FloatArray(16)
            val mvpCopy = FloatArray(16)
            synchronized(lastMvpSnapshot) {
                System.arraycopy(lastMvpSnapshot, 0, mvpCopy, 0, 16)
            }
            if (!Matrix.invertM(inv, 0, mvpCopy, 0)) return null

            val nx = (2f * sx) / vw.toFloat() - 1f
            val ny = 1f - (2f * sy) / vh.toFloat()
            val nearNdc = floatArrayOf(nx, ny, -1f, 1f)
            val farNdc = floatArrayOf(nx, ny, 1f, 1f)
            val nearW = FloatArray(4)
            val farW = FloatArray(4)
            Matrix.multiplyMV(nearW, 0, inv, 0, nearNdc, 0)
            Matrix.multiplyMV(farW, 0, inv, 0, farNdc, 0)
            if (abs(nearW[3]) < 1e-6f || abs(farW[3]) < 1e-6f) return null

            val ox = nearW[0] / nearW[3]; val oy = nearW[1] / nearW[3]; val oz = nearW[2] / nearW[3]
            var dx = farW[0] / farW[3] - ox; var dy = farW[1] / farW[3] - oy; var dz = farW[2] / farW[3] - oz
            val dLen = sqrt(dx * dx + dy * dy + dz * dz)
            if (dLen < 1e-6f) return null
            dx /= dLen; dy /= dLen; dz /= dLen

            var bestT = Float.POSITIVE_INFINITY
            var bestGroup: IfcMeshGroup? = null
            val cz = clipZ

            for (grp in doc.groups) {
                if (!isGroupVisible(doc, grp)) continue
                if (grp.minZ > cz) continue
                if (!rayIntersectsAabb(ox, oy, oz, dx, dy, dz, grp.minX, grp.minY, grp.minZ, grp.maxX, grp.maxY, grp.maxZ, bestT)) continue
                val vd = grp.vertexData
                var i = 0
                while (i + 17 < vd.size) {
                    val t = rayTri(
                        ox, oy, oz, dx, dy, dz,
                        vd[i], vd[i + 1], vd[i + 2],
                        vd[i + 6], vd[i + 7], vd[i + 8],
                        vd[i + 12], vd[i + 13], vd[i + 14]
                    )
                    if (t > 0f && t < bestT) {
                        val hitZ = oz + dz * t
                        if (hitZ <= cz) {
                            bestT = t
                            bestGroup = grp
                        }
                    }
                    i += 18
                }
            }
            return bestGroup
        }

        private fun rayIntersectsAabb(
            ox: Float, oy: Float, oz: Float,
            dx: Float, dy: Float, dz: Float,
            minX: Float, minY: Float, minZ: Float,
            maxX: Float, maxY: Float, maxZ: Float,
            maxT: Float
        ): Boolean {
            var tMin = 0f
            var tMax = maxT
            fun slab(o: Float, d: Float, lo: Float, hi: Float): Boolean {
                if (abs(d) < 1e-7f) return o >= lo && o <= hi
                val invD = 1f / d
                var t1 = (lo - o) * invD
                var t2 = (hi - o) * invD
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                tMin = max(tMin, t1)
                tMax = min(tMax, t2)
                return tMin <= tMax
            }
            return slab(ox, dx, minX, maxX) && slab(oy, dy, minY, maxY) && slab(oz, dz, minZ, maxZ)
        }

        private fun rayTri(
            ox: Float, oy: Float, oz: Float,
            dx: Float, dy: Float, dz: Float,
            v0x: Float, v0y: Float, v0z: Float,
            v1x: Float, v1y: Float, v1z: Float,
            v2x: Float, v2y: Float, v2z: Float
        ): Float {
            val e1x = v1x - v0x; val e1y = v1y - v0y; val e1z = v1z - v0z
            val e2x = v2x - v0x; val e2y = v2y - v0y; val e2z = v2z - v0z
            val px = dy * e2z - dz * e2y
            val py = dz * e2x - dx * e2z
            val pz = dx * e2y - dy * e2x
            val det = e1x * px + e1y * py + e1z * pz
            if (abs(det) < 1e-7f) return -1f
            val invDet = 1f / det
            val tx = ox - v0x; val ty = oy - v0y; val tz = oz - v0z
            val u = (tx * px + ty * py + tz * pz) * invDet
            if (u < 0f || u > 1f) return -1f
            val qx = ty * e1z - tz * e1y
            val qy = tz * e1x - tx * e1z
            val qz = tx * e1y - ty * e1x
            val v = (dx * qx + dy * qy + dz * qz) * invDet
            if (v < 0f || u + v > 1f) return -1f
            return (e2x * qx + e2y * qy + e2z * qz) * invDet
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)

            val vs = """
                uniform mat4 uMvp;
                attribute vec3 aPos;
                attribute vec3 aNorm;
                varying float vLight;
                varying float vWorldZ;
                void main() {
                    gl_Position = uMvp * vec4(aPos, 1.0);
                    vWorldZ = aPos.z;
                    vec3 n = normalize(aNorm);
                    vec3 l1 = normalize(vec3(0.55, 0.35, 0.76));
                    vec3 l2 = normalize(vec3(-0.45, -0.55, 0.35));
                    float d1 = abs(dot(n, l1)) * 0.58;
                    float d2 = abs(dot(n, l2)) * 0.22;
                    vLight = clamp(0.28 + d1 + d2, 0.25, 1.05);
                }
            """.trimIndent()

            val fs = """
                precision mediump float;
                uniform vec4 uColor;
                uniform float uClipZ;
                varying float vLight;
                varying float vWorldZ;
                void main() {
                    if (vWorldZ > uClipZ) discard;
                    gl_FragColor = vec4(uColor.rgb * vLight, uColor.a);
                }
            """.trimIndent()

            program = linkProgram(compileShader(GLES20.GL_VERTEX_SHADER, vs), compileShader(GLES20.GL_FRAGMENT_SHADER, fs))
            uMvpLoc = GLES20.glGetUniformLocation(program, "uMvp")
            uColorLoc = GLES20.glGetUniformLocation(program, "uColor")
            uClipZLoc = GLES20.glGetUniformLocation(program, "uClipZ")
            aPosLoc = GLES20.glGetAttribLocation(program, "aPos")
            aNormLoc = GLES20.glGetAttribLocation(program, "aNorm")
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            aspect = width.toFloat() / height.coerceAtLeast(1).toFloat()
        }

        override fun onDrawFrame(gl: GL10?) {
            if (docDirty) {
                docDirty = false
                activeDoc = pendingDoc
                gpuMeshes = activeDoc?.groups?.map { grp ->
                    val bb = ByteBuffer.allocateDirect(grp.vertexData.size * 4).order(ByteOrder.nativeOrder())
                    val fb = bb.asFloatBuffer()
                    fb.put(grp.vertexData)
                    fb.position(0)
                    GpuMesh(grp, fb)
                } ?: emptyList()
            }

            if (darkBackground) {
                GLES20.glClearColor(0.07f, 0.086f, 0.11f, 1f)
            } else {
                GLES20.glClearColor(0.95f, 0.96f, 0.98f, 1f)
            }
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            val doc = activeDoc ?: return
            if (gpuMeshes.isEmpty() || program == 0) return

            val near = (distance * 0.01f).coerceAtLeast(0.05f)
            val far = (distance + modelRadius * 4f).coerceAtLeast(500f)
            Matrix.perspectiveM(projMat, 0, 45f, aspect, near, far)

            val yawRad = Math.toRadians(yawDeg.toDouble())
            val pitchRad = Math.toRadians(pitchDeg.toDouble())
            val eyeX = targetX + (distance * cos(pitchRad) * cos(yawRad)).toFloat()
            val eyeY = targetY + (distance * cos(pitchRad) * sin(yawRad)).toFloat()
            val eyeZ = targetZ + (distance * sin(pitchRad)).toFloat()

            Matrix.setLookAtM(viewMat, 0, eyeX, eyeY, eyeZ, targetX, targetY, targetZ, 0f, 0f, 1f)
            Matrix.multiplyMM(mvpMat, 0, projMat, 0, viewMat, 0)
            synchronized(lastMvpSnapshot) {
                System.arraycopy(mvpMat, 0, lastMvpSnapshot, 0, 16)
            }
            hasMvp = true

            GLES20.glUseProgram(program)
            GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMat, 0)
            GLES20.glUniform1f(uClipZLoc, clipZ)
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glEnableVertexAttribArray(aNormLoc)

            val stride = 6 * 4
            val selId = selectedElementId

            // Pass 1: Opaque elements
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDepthMask(true)
            for (m in gpuMeshes) {
                if (m.group.isTransparent) continue
                if (!isGroupVisible(doc, m.group)) continue
                drawMesh(m, stride, m.group.id == selId)
            }

            // Pass 2: Transparent elements (glass/windows)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            for (m in gpuMeshes) {
                if (!m.group.isTransparent) continue
                if (!isGroupVisible(doc, m.group)) continue
                drawMesh(m, stride, m.group.id == selId)
            }
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)

            GLES20.glDisableVertexAttribArray(aPosLoc)
            GLES20.glDisableVertexAttribArray(aNormLoc)
        }

        private fun isGroupVisible(doc: IfcDocument, grp: IfcMeshGroup): Boolean {
            if (doc.categories[grp.type]?.visible == false) return false
            if (doc.storeys[grp.storey]?.visible == false) return false
            return true
        }

        private fun drawMesh(m: GpuMesh, stride: Int, selected: Boolean) {
            val g = m.group
            if (selected) {
                GLES20.glUniform4f(uColorLoc, 0.15f, 0.88f, 1.0f, 1.0f)
            } else {
                GLES20.glUniform4f(uColorLoc, g.r, g.g, g.b, g.a)
            }
            m.buffer.position(0)
            GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, stride, m.buffer)
            m.buffer.position(3)
            GLES20.glVertexAttribPointer(aNormLoc, 3, GLES20.GL_FLOAT, false, stride, m.buffer)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, g.vertexCount)
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }

        private fun linkProgram(vs: Int, fs: Int): Int {
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            return p
        }
    }
}
