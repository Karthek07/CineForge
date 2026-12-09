package com.cineforge.app.engine

import java.io.InputStream

/**
 * A 3D LUT loaded from an Adobe/Resolve .cube file.
 * [data] holds size³ RGB triples, red changing fastest, then green, then blue (the .cube order).
 */
class CubeLut(val size: Int, val data: FloatArray) {
    companion object {
        private const val MAX_SIZE = 65

        fun parse(input: InputStream): CubeLut {
            var size = 0
            var data: FloatArray? = null
            var index = 0
            input.bufferedReader().useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val first = line[0]
                    when {
                        line.startsWith("LUT_3D_SIZE") -> {
                            size = line.split(Regex("\\s+"))[1].toInt()
                            require(size in 2..MAX_SIZE) { "LUT size $size is not supported (max $MAX_SIZE)." }
                            data = FloatArray(size * size * size * 3)
                        }
                        line.startsWith("LUT_1D_SIZE") ->
                            throw IllegalArgumentException("1D LUTs are not supported. Please use a 3D .cube LUT.")
                        first.isDigit() || first == '-' || first == '.' -> {
                            val target = data ?: throw IllegalArgumentException("Missing LUT_3D_SIZE header.")
                            val parts = line.split(Regex("\\s+"))
                            if (parts.size >= 3 && index + 2 < target.size) {
                                target[index++] = parts[0].toFloat()
                                target[index++] = parts[1].toFloat()
                                target[index++] = parts[2].toFloat()
                            }
                        }
                        else -> Unit // TITLE, DOMAIN_MIN/MAX and other keywords
                    }
                }
            }
            val result = data ?: throw IllegalArgumentException("Not a valid .cube file.")
            require(index == result.size) { "The LUT file is incomplete." }
            return CubeLut(size, result)
        }

        fun identity(size: Int = 2): CubeLut {
            val d = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                d[i++] = r / (size - 1f); d[i++] = g / (size - 1f); d[i++] = b / (size - 1f)
            }
            return CubeLut(size, d)
        }
    }
}
