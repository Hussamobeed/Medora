package com.shelfcurl.pdf.ui

import com.shelfcurl.pdf.model.NormalizedRect
import kotlin.math.max
import kotlin.math.min

internal fun canJoinHighlightRects(first: NormalizedRect, second: NormalizedRect): Boolean {
    val height = min(first.bottom - first.top, second.bottom - second.top)
    val overlap = min(first.bottom, second.bottom) - max(first.top, second.top)
    val gap = max(first.left, second.left) - min(first.right, second.right)
    return height > 0f && overlap >= height * 0.7f && gap <= height
}
