package io.github.romanvrable.localskydive.agent

internal fun screenshotSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val longest = maxOf(width, height)
    if (longest <= 1280) return width to height
    fun scale(edge: Int) = (edge * 1280L / longest).toInt().coerceAtLeast(1)
    return scale(width) to scale(height)
}
