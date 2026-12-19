package com.imu.pullup.camera

/**
 * Chooses the AE/video frame-rate range to request. Pure (no android.util.Range) so it is unit-testable.
 * Returns the narrowest supported range that contains [want], preferring one whose upper bound is [want];
 * null when the camera offers none (then the device default is used and the UI says so).
 */
fun pickFpsRange(supported: Collection<Pair<Int, Int>>, want: Int): Pair<Int, Int>? {
    if (want <= 0) return null
    val containing = supported.filter { it.first <= want && it.second >= want }
    if (containing.isEmpty()) return null
    return containing.sortedWith(compareBy({ it.second != want }, { it.second - it.first }, { -it.first })).first()
}

fun fpsRangeText(r: Pair<Int, Int>?): String = when {
    r == null -> "默认"
    r.first == r.second -> "${r.first} fps"
    else -> "${r.first}-${r.second} fps"
}
