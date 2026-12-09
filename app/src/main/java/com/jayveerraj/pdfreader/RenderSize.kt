package com.jayveerraj.pdfreader

import kotlin.math.sqrt

/** Most pixels one page bitmap may have (40 MB); higher zoom levels are scaled up from this. */
const val MAX_PAGE_PIXELS = 10_000_000

/** Width in pixels to render a page at, so that it fills [targetWidth] without going over [maxPixels]. */
fun renderWidth(targetWidth: Int, pageWidth: Int, pageHeight: Int, maxPixels: Int = MAX_PAGE_PIXELS): Int {
    val width = targetWidth.coerceAtLeast(1)
    val pw = pageWidth.coerceAtLeast(1)
    val ph = pageHeight.coerceAtLeast(1)
    if (width.toLong() * width * ph / pw <= maxPixels) return width
    return sqrt(maxPixels.toDouble() * pw / ph).toInt().coerceIn(1, width)
}

fun renderHeight(width: Int, pageWidth: Int, pageHeight: Int): Int =
    (width.toLong() * pageHeight.coerceAtLeast(1) / pageWidth.coerceAtLeast(1)).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
