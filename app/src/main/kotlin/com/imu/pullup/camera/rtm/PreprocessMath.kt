package com.imu.pullup.camera.rtm

/** Pure preprocessing helpers (no Android types). */
object PreprocessMath {
    val MEAN = floatArrayOf(123.675f, 116.28f, 103.53f)   // RGB, 0..255 scale (mmpose)
    val STD = floatArrayOf(58.395f, 57.12f, 57.375f)

    /**
     * ARGB_8888 packed pixels (row-major, size w*h, already the 192x256 crop) to planar NCHW floats
     * [3, h, w] (batch of 1 implied), RGB order, (v - mean) / std. [out] must have size 3*w*h.
     */
    fun argbToChw(argb: IntArray, w: Int, h: Int, out: FloatArray) {
        val plane = w * h
        require(argb.size >= plane && out.size >= 3 * plane) { "buffer too small" }
        for (i in 0 until plane) {
            val p = argb[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = (r - MEAN[0]) / STD[0]
            out[plane + i] = (g - MEAN[1]) / STD[1]
            out[2 * plane + i] = (b - MEAN[2]) / STD[2]
        }
    }
}
