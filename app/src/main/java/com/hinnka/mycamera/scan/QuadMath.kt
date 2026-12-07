package com.hinnka.mycamera.scan

/** 四角到四角的单应变换，用于用大目标的帧间运动预测小目标。 */
internal object QuadMath {

    /** 源四边形 -> 目标四边形；输入 TL,TR,BR,BL。失败返回 null。 */
    fun homography(src: FloatArray, dst: FloatArray): FloatArray? {
        if (src.size < 8 || dst.size < 8) return null
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = src[i * 2].toDouble()
            val y = src[i * 2 + 1].toDouble()
            val u = dst[i * 2].toDouble()
            val v = dst[i * 2 + 1].toDouble()
            a[i * 2] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            a[i * 2 + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }
        for (col in 0 until 8) {
            var piv = col
            for (r in col + 1 until 8) if (Math.abs(a[r][col]) > Math.abs(a[piv][col])) piv = r
            if (Math.abs(a[piv][col]) < 1e-9) return null
            if (piv != col) { val t = a[piv]; a[piv] = a[col]; a[col] = t }
            val d = a[col][col]
            for (c in col..8) a[col][c] /= d
            for (r in 0 until 8) {
                if (r == col) continue
                val f = a[r][col]
                if (f == 0.0) continue
                for (c in col..8) a[r][c] -= f * a[col][c]
            }
        }
        return FloatArray(9) { i -> if (i < 8) a[i][8].toFloat() else 1f }
    }

    /** 把 (x,y) 按 row-major 3x3 变换。 */
    fun apply(h: FloatArray, x: Float, y: Float): FloatArray {
        val w = h[6] * x + h[7] * y + h[8]
        if (Math.abs(w) < 1e-6f) return floatArrayOf(x, y)
        return floatArrayOf(
            (h[0] * x + h[1] * y + h[2]) / w,
            (h[3] * x + h[4] * y + h[5]) / w,
        )
    }

    fun applyQuad(h: FloatArray, q: FloatArray): FloatArray {
        val out = FloatArray(8)
        for (i in 0 until 4) {
            val p = apply(h, q[i * 2], q[i * 2 + 1])
            out[i * 2] = p[0]
            out[i * 2 + 1] = p[1]
        }
        return out
    }

    fun area(q: FloatArray): Float {
        var s = 0f
        for (i in 0 until 4) {
            val x1 = q[i * 2]; val y1 = q[i * 2 + 1]
            val x2 = q[((i + 1) % 4) * 2]; val y2 = q[((i + 1) % 4) * 2 + 1]
            s += x1 * y2 - x2 * y1
        }
        return kotlin.math.abs(s) * 0.5f
    }

    fun meanCornerError(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in 0 until 4) {
            val dx = a[i * 2] - b[i * 2]
            val dy = a[i * 2 + 1] - b[i * 2 + 1]
            sum += kotlin.math.sqrt(dx * dx + dy * dy)
        }
        return sum / 4f
    }
}
