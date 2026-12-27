package com.darwinmaps.app.lookaround

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

private const val STEPS = 32

/** The ground and the sky first, so that the sides are drawn over their edges. */
private val ORDER = intArrayOf(5, 4, 0, 1, 2, 3)

/** Draws a panorama from the inside, looking where it is told to. */
internal class SphereView(context: Context, private val surfaceMade: () -> Unit) : GLSurfaceView(context) {
    // Only touched on the drawing thread.
    private val textures = IntArray(6)
    private val points = arrayOfNulls<java.nio.FloatBuffer>(6)
    private var program = 0
    private var aspect = 1f

    @Volatile private var azimuth = 0f
    @Volatile private var pitch = 0f
    @Volatile private var fov = 70f

    private val indices = ByteBuffer.allocateDirect(STEPS * STEPS * 12).order(ByteOrder.nativeOrder()).asShortBuffer()
        .apply {
            for (row in 0 until STEPS) for (column in 0 until STEPS) {
                val first = row * (STEPS + 1) + column
                val below = first + STEPS + 1
                for (i in intArrayOf(first, below, first + 1, first + 1, below, below + 1)) put(i.toShort())
            }
            position(0)
        }

    init {
        setEGLContextClientVersion(2)
        setRenderer(Drawing())
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** Angles in degrees; [fov] is from the top of the screen to its bottom. */
    fun look(azimuth: Float, pitch: Float, fov: Float) {
        this.azimuth = azimuth
        this.pitch = pitch
        this.fov = fov
        requestRender()
    }

    /** Takes the picture of a face, which is recycled once it is held by the graphics card. */
    fun show(index: Int, face: Face, picture: Bitmap) = queueEvent {
        val grid = faceGrid(face, index, face.width * picture.height / picture.width, STEPS)
        points[index] = ByteBuffer.allocateDirect(grid.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(grid) }
        if (textures[index] == 0) GLES20.glGenTextures(1, textures, index)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[index])
        // Pictures whose sides aren't powers of two need these.
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, picture, 0)
        picture.recycle()
        requestRender()
    }

    private inner class Drawing : Renderer {
        private val view = FloatArray(16)
        private val lens = FloatArray(16)
        private val both = FloatArray(16)

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            program = GLES20.glCreateProgram()
            for ((kind, source) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
                val shader = GLES20.glCreateShader(kind)
                GLES20.glShaderSource(shader, source)
                GLES20.glCompileShader(shader)
                GLES20.glAttachShader(program, shader)
            }
            GLES20.glLinkProgram(program)
            // A new surface holds none of the pictures.
            textures.fill(0)
            points.fill(null)
            post(surfaceMade)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            aspect = width.toFloat() / height.coerceAtLeast(1)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            Matrix.perspectiveM(lens, 0, fov, aspect, 0.1f, 10f)
            Matrix.setRotateM(view, 0, -pitch, 1f, 0f, 0f)
            Matrix.rotateM(view, 0, azimuth, 0f, 1f, 0f)
            Matrix.multiplyMM(both, 0, lens, 0, view, 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "view"), 1, false, both, 0)
            val position = GLES20.glGetAttribLocation(program, "position")
            val spot = GLES20.glGetAttribLocation(program, "spot")
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glEnableVertexAttribArray(spot)
            for (index in ORDER) {
                val grid = points[index] ?: continue
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[index])
                grid.position(0)
                GLES20.glVertexAttribPointer(position, 3, GLES20.GL_FLOAT, false, 20, grid)
                grid.position(3)
                GLES20.glVertexAttribPointer(spot, 2, GLES20.GL_FLOAT, false, 20, grid)
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, STEPS * STEPS * 6, GLES20.GL_UNSIGNED_SHORT, indices)
            }
        }
    }
}

private const val VERTEX = """
uniform mat4 view;
attribute vec3 position;
attribute vec2 spot;
varying vec2 at;
void main() {
    at = spot;
    gl_Position = view * vec4(position, 1.0);
}
"""

private const val FRAGMENT = """
precision mediump float;
uniform sampler2D picture;
varying vec2 at;
void main() {
    gl_FragColor = texture2D(picture, at);
}
"""
