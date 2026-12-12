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
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class Ifc3DView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    private val renderer = IfcRenderer()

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

    fun refreshFilters() {
        requestRender()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchMode = 1
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    touchMode = 2
                    lastSpan = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0)).coerceAtLeast(10f)
                    lastMidX = (event.getX(0) + event.getX(1)) * 0.5f
                    lastMidY = (event.getY(0) + event.getY(1)) * 0.5f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (touchMode == 1 && event.pointerCount == 1) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    renderer.yawDeg = (renderer.yawDeg - dx * 0.35f) % 360f
                    renderer.pitchDeg = (renderer.pitchDeg + dy * 0.30f).coerceIn(-85f, 85f)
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
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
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
        private var aPosLoc = 0
        private var aNormLoc = 0

        private val projMat = FloatArray(16)
        private val viewMat = FloatArray(16)
        private val mvpMat = FloatArray(16)
        private var aspect = 1f

        fun setDocument(doc: IfcDocument?) {
            pendingDoc = doc
            docDirty = true
            if (doc != null) {
                modelRadius = doc.radius
                resetCameraInternal(doc)
            }
        }

        fun resetCamera() {
            val d = pendingDoc ?: activeDoc ?: return
            resetCameraInternal(d)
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
            distance = (distance * ratio).coerceIn(modelRadius * 0.15f, modelRadius * 14f)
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

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)

            val vs = """
                uniform mat4 uMvp;
                attribute vec3 aPos;
                attribute vec3 aNorm;
                varying float vLight;
                void main() {
                    gl_Position = uMvp * vec4(aPos, 1.0);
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
                varying float vLight;
                void main() {
                    gl_FragColor = vec4(uColor.rgb * vLight, uColor.a);
                }
            """.trimIndent()

            program = linkProgram(compileShader(GLES20.GL_VERTEX_SHADER, vs), compileShader(GLES20.GL_FRAGMENT_SHADER, fs))
            uMvpLoc = GLES20.glGetUniformLocation(program, "uMvp")
            uColorLoc = GLES20.glGetUniformLocation(program, "uColor")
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

            GLES20.glUseProgram(program)
            GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMat, 0)
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glEnableVertexAttribArray(aNormLoc)

            val stride = 6 * 4

            // Pass 1: Opaque elements
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDepthMask(true)
            for (m in gpuMeshes) {
                if (m.group.isTransparent) continue
                if (!isGroupVisible(doc, m.group)) continue
                drawMesh(m, stride)
            }

            // Pass 2: Transparent elements (glass/windows)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            for (m in gpuMeshes) {
                if (!m.group.isTransparent) continue
                if (!isGroupVisible(doc, m.group)) continue
                drawMesh(m, stride)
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

        private fun drawMesh(m: GpuMesh, stride: Int) {
            val g = m.group
            GLES20.glUniform4f(uColorLoc, g.r, g.g, g.b, g.a)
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
