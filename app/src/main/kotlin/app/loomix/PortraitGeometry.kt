package app.loomix

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val VERTEX_FLOATS = 7 // rest position, normal, joint
internal const val STRIDE = VERTEX_FLOATS * 4

internal class PortraitGeometry(mesh: ByteArray) {
    private val vertexCount: Int
    val indexCount: Int
    val vertices: ByteBuffer
    val indices: ByteBuffer

    init {
        val data = ByteBuffer.wrap(mesh).order(ByteOrder.LITTLE_ENDIAN)
        vertexCount = data.int
        indexCount = data.int
        require(vertexCount in 1..65535 && indexCount in 3..1000000 && indexCount % 3 == 0)
        require(data.remaining() == vertexCount * STRIDE + indexCount * 2)
        vertices = buffer(vertexCount * STRIDE)
        vertices.put(mesh, 8, vertices.capacity()).rewind()
        indices = buffer(indexCount * 2)
        indices.put(mesh, 8 + vertices.capacity(), indices.capacity()).rewind()
        val ids = indices.asShortBuffer()
        while (ids.hasRemaining()) require((ids.get().toInt() and 65535) < vertexCount)
    }

    // One expansion at load time. All animation subsequently runs in the vertex shader.
    fun instances(attachments: ByteArray, count: Int): ByteBuffer {
        require(count in 1..Detail.High.cells && attachments.size == Detail.High.cells * 8)
        val data = ByteBuffer.wrap(attachments).order(ByteOrder.LITTLE_ENDIAN)
        val out = buffer(count * STRIDE)
        val source = FloatArray(vertices.capacity() / 4)
        vertices.asFloatBuffer().get(source)
        repeat(count) {
            val a = (data.short.toInt() and 65535) * VERTEX_FLOATS
            val b = (data.short.toInt() and 65535) * VERTEX_FLOATS
            val c = (data.short.toInt() and 65535) * VERTEX_FLOATS
            val u = data.get().toInt() and 255
            val v = data.get().toInt() and 255
            require(maxOf(a, b, c) < source.size && u + v <= 255)
            for (i in 0 until VERTEX_FLOATS) {
                out.putFloat((source[a + i] * (255 - u - v) + source[b + i] * u + source[c + i] * v) / 255f)
            }
        }
        out.rewind()
        return out
    }

    companion object {
        private fun buffer(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)

        // Six faces, two triangles per face. Last attribute identifies the face for shading.
        fun prism(): ByteBuffer {
            val data = buffer(36 * 16)
            for (axis in 0..2) for (sign in listOf(-1, 1)) {
                for (corner in listOf(0, 1, 2, 0, 2, 3)) {
                    val position = FloatArray(3)
                    position[axis] = sign.toFloat()
                    position[(axis + 1) % 3] = if (corner in 1..2) sign.toFloat() else -sign.toFloat()
                    position[(axis + 2) % 3] = if (corner > 1) 1f else -1f
                    position.forEach { data.putFloat(it) }
                    data.putFloat(((axis + 1) * sign).toFloat())
                }
            }
            data.rewind()
            return data
        }
    }
}
