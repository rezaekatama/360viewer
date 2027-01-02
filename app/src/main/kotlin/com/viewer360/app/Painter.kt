package com.viewer360.app

import android.opengl.GLES20
import com.viewer360.core.Blend
import com.viewer360.core.Draw
import com.viewer360.core.GridLayout
import com.viewer360.core.Mesh
import com.viewer360.core.PaneScene
import com.viewer360.core.Shaders
import com.viewer360.core.VertexFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Draws the scenes of the core module with OpenGL. Belongs to the thread of one context. */
class Painter {
    /** Of the picture to texture with. */
    val texMatrix = FloatArray(16)
    private var frame = 0L
    private lateinit var textured: Program
    private lateinit var colored: Program
    private lateinit var lit: Program
    private var inStudio: Program? = null

    /** Whether the car stands in a dark studio instead of daylight. */
    var studio = false
    private var quadrant = 0
    private var texMatrixLocation = 0
    private val meshes = HashMap<Mesh, GpuMesh>()

    /** There is a new context; what was in the previous one is gone. */
    fun onContext() {
        meshes.clear()
        textured = Program(Shaders.TEXTURED_VERTEX, Shaders.TEXTURED_FRAGMENT_EXTERNAL, listOf("aPosition" to 3, "aUv" to 2, "aWeight" to 1))
        colored = Program(Shaders.COLORED_VERTEX, Shaders.COLORED_FRAGMENT, listOf("aPosition" to 3, "aColor" to 4))
        lit = lit(Shaders.LIT_FRAGMENT)
        inStudio = null
        quadrant = GLES20.glGetUniformLocation(textured.id, "uQuadrant")
        texMatrixLocation = GLES20.glGetUniformLocation(textured.id, "uTexMatrix")
    }

    private fun lit(fragment: String) = Program(Shaders.LIT_VERTEX, fragment, listOf("aPosition" to 3, "aNormal" to 3, "aColor" to 4, "aSurface" to 3))

    /** Without a [live] picture only what does not need one. */
    fun draw(scene: PaneScene, grid: GridLayout, live: Boolean) {
        val p = scene.pane
        GLES20.glViewport(p.x, p.y, p.width, p.height)
        GLES20.glScissor(p.x, p.y, p.width, p.height)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        for (d in scene.draws) if (!d.mesh.isEmpty && (live || d.mesh.format != VertexFormat.TEXTURED)) drawMesh(d, d.camera?.let(grid::uniform))
    }

    /** [part] is the section of the combined picture to texture with, see the shader. */
    fun drawMesh(d: Draw, part: FloatArray?) {
        val program = when (d.mesh.format) {
            VertexFormat.TEXTURED -> textured
            VertexFormat.COLORED -> colored
            VertexFormat.LIT -> if (studio) inStudio ?: lit(Shaders.LIT_FRAGMENT_STUDIO).also { inStudio = it } else lit
        }
        GLES20.glUseProgram(program.id)
        GLES20.glUniformMatrix4fv(program.transform, 1, false, d.transform, 0)
        d.eye?.let { GLES20.glUniform4fv(program.eye, 1, it, 0) }
        part?.let {
            GLES20.glUniform4fv(quadrant, 1, it, 0)
            GLES20.glUniformMatrix4fv(texMatrixLocation, 1, false, texMatrix, 0)
        }
        toggle(GLES20.GL_DEPTH_TEST, d.depth)
        toggle(GLES20.GL_CULL_FACE, d.cull)
        toggle(GLES20.GL_BLEND, d.blend != Blend.NONE)
        if (d.blend == Blend.ADD) GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
        else GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA, GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val m = meshes.getOrPut(d.mesh) { upload(d.mesh) }
        m.lastFrame = frame
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, m.vertices)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, m.indices)
        for ((location, size, offset) in program.layout) {
            GLES20.glEnableVertexAttribArray(location)
            GLES20.glVertexAttribPointer(location, size, GLES20.GL_FLOAT, false, program.stride, offset)
        }
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, m.count, GLES20.GL_UNSIGNED_SHORT, 0)
        for ((location, _, _) in program.layout) GLES20.glDisableVertexAttribArray(location)
    }

    private fun toggle(cap: Int, on: Boolean) = if (on) GLES20.glEnable(cap) else GLES20.glDisable(cap)

    private fun upload(mesh: Mesh): GpuMesh {
        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        val v = ByteBuffer.allocateDirect(mesh.vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        v.put(mesh.vertices).position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, mesh.vertices.size * 4, v, GLES20.GL_STATIC_DRAW)
        val i = ByteBuffer.allocateDirect(mesh.indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        i.put(mesh.indices).position(0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 2, i, GLES20.GL_STATIC_DRAW)
        return GpuMesh(ids[0], ids[1], mesh.indices.size)
    }

    /** Steering produces new overlay meshes all the time; drop those not drawn recently. */
    fun endFrame() {
        frame++
        if (meshes.size < 40) return
        val old = meshes.entries.filter { frame - it.value.lastFrame > 60 }
        for (e in old) {
            GLES20.glDeleteBuffers(2, intArrayOf(e.value.vertices, e.value.indices), 0)
            meshes.remove(e.key)
        }
    }

    private class GpuMesh(val vertices: Int, val indices: Int, val count: Int) {
        var lastFrame = 0L
    }

    private class Program(vertex: String, fragment: String, attributes: List<Pair<String, Int>>) {
        val id = GLES20.glCreateProgram()
        val stride = attributes.sumOf { it.second } * 4

        /** location, component count, byte offset */
        val layout: List<Triple<Int, Int, Int>>
        val transform: Int

        /** Of the lit ones only. */
        val eye: Int

        init {
            for ((type, source) in listOf(GLES20.GL_VERTEX_SHADER to vertex, GLES20.GL_FRAGMENT_SHADER to fragment)) {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, source)
                GLES20.glCompileShader(shader)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(shader) }
                GLES20.glAttachShader(id, shader)
            }
            GLES20.glLinkProgram(id)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "Program: " + GLES20.glGetProgramInfoLog(id) }
            var offset = 0
            layout = attributes.map { (name, size) ->
                Triple(GLES20.glGetAttribLocation(id, name), size, offset).also { offset += size * 4 }
            }
            transform = GLES20.glGetUniformLocation(id, "uTransform")
            eye = GLES20.glGetUniformLocation(id, "uEye")
        }
    }
}
