package com.example.vr180player

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2
import kotlin.math.tan

/** Draws a side-by-side VR180 video on the inside of a hemisphere. */
class VrRenderer(
    private val pixelsPerMm: Float,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onGazeAction: (GazeAction) -> Unit,
) : GLSurfaceView.Renderer {

    /** Buttons operated by looking at them, in two-eye mode. */
    val menu = GazeMenu()
    private var menuTextureId = 0

    /** false: one full-screen view (left eye). true: two views for a cardboard viewer. */
    @Volatile
    var stereo = false

    @Volatile
    var lensSettings = LensSettings()

    /** Where the middle of the physical screen is, in surface pixels; 0 while unknown. */
    @Volatile
    var screenCenterX = 0f

    private val headMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var yawOffset = 0f
    private var recenterPending = true

    private val head = FloatArray(16)
    private val view = FloatArray(16)
    private val inverse = FloatArray(16)
    private val cameraToModel = FloatArray(9)
    private val texMatrix = FloatArray(16)

    private var program = 0
    private var textureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    @Volatile
    private var frameAvailable = false
    private var width = 1
    private var height = 1

    private lateinit var vertices: FloatBuffer
    private lateinit var indices: ShortBuffer
    private var indexCount = 0

    /** Row-major device-to-world matrix, already remapped to screen axes. */
    fun setHeadRotation(rotation: FloatArray) = synchronized(headMatrix) {
        rotation.copyInto(headMatrix)
        if (recenterPending) {
            // Compass heading of the direction the back of the phone points at.
            yawOffset = Math.toDegrees(atan2(-rotation[2], -rotation[6]).toDouble()).toFloat()
            recenterPending = false
        }
    }

    /** Makes the current viewing direction the centre of the video. */
    fun recenter() = synchronized(headMatrix) { recenterPending = true }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = createProgram()
        buildGrid()

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glGenTextures(1, ids, 0)
        menuTextureId = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, menuTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        menu.invalidate()

        surfaceTexture?.release()
        val texture = SurfaceTexture(textureId)
        texture.setOnFrameAvailableListener { frameAvailable = true }
        surfaceTexture = texture
        Matrix.setIdentityM(texMatrix, 0)
        onSurfaceReady(Surface(texture))
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
    }

    override fun onDrawFrame(gl: GL10?) {
        val texture = surfaceTexture ?: return
        if (frameAvailable) {
            frameAvailable = false
            texture.updateTexImage()
            texture.getTransformMatrix(texMatrix)
        }

        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val yaw: Float
        synchronized(headMatrix) {
            headMatrix.copyInto(head)
            yaw = yawOffset
        }
        // A row-major rotation read as column-major is its inverse: world-to-screen.
        head.copyInto(view)
        Matrix.rotateM(view, 0, -yaw, 0f, 0f, 1f)
        Matrix.rotateM(view, 0, 90f, 1f, 0f, 0f) // GL is y-up, the sensor world is z-up
        Matrix.transposeM(inverse, 0, view, 0)
        for (column in 0..2) inverse.copyInto(cameraToModel, column * 3, column * 4, column * 4 + 3)

        if (stereo) {
            menu.update(head, SystemClock.uptimeMillis())?.let(onGazeAction)
            if (menu.visible && menu.redraw()) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, menuTextureId)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, menu.bitmap, 0)
            }
            val lens = lensSettings
            // The lenses are centred on the phone, which is not always the middle of the surface.
            val middle = screenCenterX.takeIf { it > 0f }?.toInt() ?: (width / 2)
            val screenToLensPx = SCREEN_TO_LENS_MM * pixelsPerMm / lens.zoom
            // Each picture is centred behind its lens, so distant things need no eye turning.
            val offsetPx = INTER_LENS_MM * lens.spacing * pixelsPerMm / 2
            // Both eyes get the same frame, symmetric about the picture centre, with a black
            // gap between them. Unequal edges left and right are tiring to look at.
            val frameX = minOf(offsetPx, middle - offsetPx, width - middle - offsetPx) - width * FRAME_MARGIN
            val frameY = height * FRAME_HEIGHT / 2
            val shift = tan(Math.toRadians(lens.depth / 2.0)).toFloat()
            val rightPicture = if (lens.flat) 0f else 0.5f
            drawEye(0, middle, middle - offsetPx, 1f / screenToLensPx, lens.distortion, 0f, frameX, frameY, shift)
            drawEye(middle, width - middle, offsetPx, 1f / screenToLensPx, lens.distortion, rightPicture, frameX, frameY, -shift)
        } else {
            menu.hide()
            val scale = 2f * tan(Math.toRadians(MONO_FOV_Y / 2.0)).toFloat() / height
            drawEye(0, width, width / 2f, scale, 0f, 0f, width.toFloat(), height.toFloat())
        }
    }

    /**
     * [centerX] and [tanPerPixel] describe where this eye looks straight ahead and how wide it sees.
     * [frameX] and [frameY] are the half size in pixels of the picture frame, measured at the middle
     * of its sides; the lens correction pulls the corners in, giving the usual cardboard outline.
     */
    private fun drawEye(
        x: Int, eyeWidth: Int, centerX: Float, tanPerPixel: Float, distortion: Float, uOffset: Float,
        frameX: Float, frameY: Float, shift: Float = 0f,
    ) {
        fun seen(pixels: Float): Float {
            val r = pixels * tanPerPixel
            return r * (1f + K1 * distortion * r * r + K2 * distortion * r * r * r * r)
        }
        GLES20.glViewport(x, 0, eyeWidth, height)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniformMatrix3fv(uniform("uCameraToModel"), 1, false, cameraToModel, 0)
        GLES20.glUniformMatrix4fv(uniform("uTexMatrix"), 1, false, texMatrix, 0)
        GLES20.glUniform2f(uniform("uSize"), eyeWidth.toFloat(), height.toFloat())
        GLES20.glUniform2f(uniform("uCenter"), centerX, height / 2f)
        GLES20.glUniform1f(uniform("uScale"), tanPerPixel)
        GLES20.glUniform2f(uniform("uK"), K1 * distortion, K2 * distortion)
        GLES20.glUniform1f(uniform("uOffset"), uOffset)
        GLES20.glUniform1f(uniform("uShift"), shift)
        GLES20.glUniform2f(uniform("uFrame"), seen(frameX), seen(frameY))

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, menuTextureId)
        GLES20.glUniform1i(uniform("uMenu"), 1)
        GLES20.glUniform1f(uniform("uMenuOn"), if (menu.visible) 1f else 0f)
        GLES20.glUniform1f(uniform("uProgress"), menu.progress)
        GLES20.glUniform2f(uniform("uMenuHalf"), GazeMenu.HALF_WIDTH, GazeMenu.HALF_HEIGHT)
        GLES20.glUniformMatrix3fv(uniform("uCameraToMenu"), 1, false, menu.cameraToMenu, 0)

        val position = GLES20.glGetAttribLocation(program, "aPosition")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indices)
    }

    private fun uniform(name: String) = GLES20.glGetUniformLocation(program, name)

    private fun buildGrid() {
        val data = FloatArray((SEGMENTS + 1) * (SEGMENTS + 1) * 2)
        var i = 0
        for (row in 0..SEGMENTS) {
            for (col in 0..SEGMENTS) {
                data[i++] = col * 2f / SEGMENTS - 1f
                data[i++] = row * 2f / SEGMENTS - 1f
            }
        }
        val order = ShortArray(SEGMENTS * SEGMENTS * 6)
        var k = 0
        for (row in 0 until SEGMENTS) {
            for (col in 0 until SEGMENTS) {
                val a = row * (SEGMENTS + 1) + col
                val b = a + SEGMENTS + 1
                for (n in intArrayOf(a, a + 1, b, b, a + 1, b + 1)) order[k++] = n.toShort()
            }
        }
        indexCount = order.size
        vertices = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().put(data)
        vertices.position(0)
        indices = ByteBuffer.allocateDirect(order.size * 2).order(ByteOrder.nativeOrder())
            .asShortBuffer().put(order)
        indices.position(0)
    }

    private fun createProgram(): Int {
        // Vertex: where does the eye look when it sees this point of the screen (through the lens)?
        val vertex = """
            uniform mat3 uCameraToModel;
            uniform mat3 uCameraToMenu;
            uniform vec2 uSize;
            uniform vec2 uCenter;
            uniform float uScale;
            uniform vec2 uK;
            uniform float uShift;
            attribute vec2 aPosition;
            varying vec3 vDirection;
            varying vec3 vMenuDirection;
            varying vec2 vScreen;
            varying vec2 vRay;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vScreen = (aPosition * 0.5 + 0.5) * uSize - uCenter;
                vec2 p = vScreen * uScale;
                float r2 = dot(p, p);
                p *= 1.0 + uK.x * r2 + uK.y * r2 * r2;
                vRay = p;
                vDirection = uCameraToModel * vec3(p.x + uShift, p.y, -1.0);
                vMenuDirection = uCameraToMenu * vec3(p, -1.0);
            }
        """
        // Fragment: equirectangular 180x180, so longitude and latitude map linearly to the picture.
        val fragment = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform float uOffset;
            uniform sampler2D uMenu;
            uniform float uMenuOn;
            uniform float uProgress;
            uniform vec2 uMenuHalf;
            uniform vec2 uFrame;
            varying vec2 vRay;
            varying vec3 vDirection;
            varying vec3 vMenuDirection;
            varying vec2 vScreen;
            void main() {
                vec3 d = normalize(vDirection);
                float u = atan(d.x, -d.z) / 3.14159265 + 0.5;
                float v = asin(clamp(d.y, -1.0, 1.0)) / 3.14159265 + 0.5;
                vec3 color = vec3(0.0);
                if (u >= 0.0 && u <= 1.0) {
                    vec2 uv = (uTexMatrix * vec4(u * 0.5 + uOffset, v, 0.0, 1.0)).xy;
                    color = texture2D(uTexture, uv).rgb;
                }
                if (uMenuOn > 0.5) {
                    if (vMenuDirection.z < 0.0) {
                        vec2 q = vMenuDirection.xy / -vMenuDirection.z / (2.0 * uMenuHalf);
                        if (abs(q.x) < 0.5 && abs(q.y) < 0.5) {
                            vec4 panel = texture2D(uMenu, vec2(q.x + 0.5, 0.5 - q.y));
                            color = color * (1.0 - panel.a) + panel.rgb;
                        }
                    }
                    // The pointer: a white dot, with a ring that fills up before a click.
                    float r = length(vScreen);
                    if (r < 4.0) {
                        color = vec3(1.0);
                    } else if (r > 10.0 && r < 16.0 && uProgress > 0.0) {
                        float turn = fract(atan(vScreen.x, vScreen.y) / 6.2831853);
                        if (turn < uProgress) color = vec3(1.0);
                    }
                }
                if (abs(vRay.x) > uFrame.x || abs(vRay.y) > uFrame.y) {
                    color = vec3(0.0);
                }
                gl_FragColor = vec4(color, 1.0);
            }
        """
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, compile(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(id, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(id)
        val status = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { GLES20.glGetProgramInfoLog(id) }
        return id
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source.trimIndent())
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
        return shader
    }

    private companion object {
        const val SEGMENTS = 48
        const val MONO_FOV_Y = 75.0

        const val INTER_LENS_MM = 64f

        // Picture frame: black margin beside it (share of screen width) and its height (share of screen).
        const val FRAME_MARGIN = 0.013f
        const val FRAME_HEIGHT = 0.946f

        // Google Cardboard 2 viewer profile.
        const val SCREEN_TO_LENS_MM = 39f
        const val K1 = 0.34f
        const val K2 = 0.55f
    }
}
