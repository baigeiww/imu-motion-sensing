package com.imu.pullup.camera.rtm

/** Decoded keypoints in crop-input pixel space (x in 0..inputW, y in 0..inputH). */
class DecodedKeypoints(val x: FloatArray, val y: FloatArray, val score: FloatArray)

/**
 * SimCC argmax decoder as in mmpose RTMPose (get_simcc_maximum): per keypoint, argmax over the x bins and the
 * y bins; coordinate = argmax / splitRatio; score = min(maxX, maxY) (mmpose convention). [ScoreMode.MEAN] is offered
 * for experiments. Pure Kotlin, no allocation tricks, NaN-safe.
 *
 * The score scale of the LiteRT build is NOT documented (unverified): calibrate the confidence gate on real data.
 */
class SimccDecoder(
    val inputW: Int = 192,
    val inputH: Int = 256,
    val splitRatio: Float = 2f,
    val numKeypoints: Int = CocoMap.COUNT,
    val scoreMode: ScoreMode = ScoreMode.MIN,
) {
    enum class ScoreMode { MIN, MEAN }

    val xBins: Int = (inputW * splitRatio).toInt()   // 384
    val yBins: Int = (inputH * splitRatio).toInt()   // 512

    /**
     * Accepts the two model outputs in either order, identified by length (xBins vs yBins).
     * Returns null if the lengths match neither layout (never throws on bad sizes).
     */
    fun decode(first: FloatArray, second: FloatArray): DecodedKeypoints? {
        val simccX: FloatArray
        val simccY: FloatArray
        when {
            first.size == numKeypoints * xBins && second.size == numKeypoints * yBins -> { simccX = first; simccY = second }
            first.size == numKeypoints * yBins && second.size == numKeypoints * xBins -> { simccX = second; simccY = first }
            else -> return null
        }
        val xs = FloatArray(numKeypoints)
        val ys = FloatArray(numKeypoints)
        val sc = FloatArray(numKeypoints)
        for (k in 0 until numKeypoints) {
            val (ix, vx) = argmax(simccX, k * xBins, xBins)
            val (iy, vy) = argmax(simccY, k * yBins, yBins)
            if (ix < 0 || iy < 0) { // all NaN row
                xs[k] = 0f; ys[k] = 0f; sc[k] = 0f
                continue
            }
            xs[k] = ix / splitRatio
            ys[k] = iy / splitRatio
            val s = when (scoreMode) {
                ScoreMode.MIN -> minOf(vx, vy)
                ScoreMode.MEAN -> 0.5f * (vx + vy)
            }
            sc[k] = if (s.isFinite() && s > 0f) s else 0f
        }
        return DecodedKeypoints(xs, ys, sc)
    }

    /** Returns (index within the row, max value); index -1 when no finite value exists. */
    private fun argmax(a: FloatArray, offset: Int, n: Int): Pair<Int, Float> {
        var best = -1
        var bestV = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val v = a[offset + i]
            if (v.isNaN()) continue
            if (v > bestV) { bestV = v; best = i }
        }
        return Pair(best, bestV)
    }
}
