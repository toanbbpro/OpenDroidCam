package com.toanbb.opendroidcam.camera

object BackgroundCompositor {

    fun featherAlpha(confidence: Float): Float =
        ((confidence - 0.35f) / 0.35f).coerceIn(0f, 1f)

    fun blendPixel(fg: Int, bg: Int, alpha: Float): Int {
        if (alpha >= 0.995f) return fg
        if (alpha <= 0.005f) return bg
        val a = (alpha * 256f).toInt().coerceIn(0, 256)
        val invA = 256 - a

        val fgR = (fg ushr 16) and 0xFF
        val fgG = (fg ushr 8) and 0xFF
        val fgB = fg and 0xFF

        val bgR = (bg ushr 16) and 0xFF
        val bgG = (bg ushr 8) and 0xFF
        val bgB = bg and 0xFF

        val r = (fgR * a + bgR * invA) shr 8
        val g = (fgG * a + bgG * invA) shr 8
        val b = (fgB * a + bgB * invA) shr 8
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun nv21ToArgb(nv21: ByteArray, width: Int, height: Int, outArgb: IntArray) {
        val frameSize = width * height
        for (j in 0 until height) {
            val uvp = frameSize + (j shr 1) * width
            var u = 0
            var v = 0
            var yp = j * width
            for (i in 0 until width) {
                val y = (nv21[yp].toInt() and 0xFF) - 16
                val yClamped = if (y < 0) 0 else y
                if ((i and 1) == 0) {
                    val uvIdx = uvp + i
                    v = (nv21[uvIdx].toInt() and 0xFF) - 128
                    u = (nv21[uvIdx + 1].toInt() and 0xFF) - 128
                }
                val y1192 = 1192 * yClamped
                var r = y1192 + 1634 * v
                var g = y1192 - 833 * v - 400 * u
                var b = y1192 + 2066 * u

                r = r.coerceIn(0, 262143)
                g = g.coerceIn(0, 262143)
                b = b.coerceIn(0, 262143)

                outArgb[yp] = (0xFF shl 24) or
                    ((r shl 6) and 0xFF0000) or
                    ((g shr 2) and 0xFF00) or
                    ((b shr 10) and 0xFF)
                yp++
            }
        }
    }

    fun argbToNv21(argb: IntArray, width: Int, height: Int, outNv21: ByteArray) {
        val frameSize = width * height
        var yIndex = 0
        var uvIndex = frameSize

        for (j in 0 until height) {
            for (i in 0 until width) {
                val px = argb[j * width + i]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                outNv21[yIndex++] = y.coerceIn(0, 255).toByte()

                if ((j and 1) == 0 && (i and 1) == 0 && uvIndex + 1 < outNv21.size) {
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    outNv21[uvIndex++] = v.coerceIn(0, 255).toByte()
                    outNv21[uvIndex++] = u.coerceIn(0, 255).toByte()
                }
            }
        }
    }
}
