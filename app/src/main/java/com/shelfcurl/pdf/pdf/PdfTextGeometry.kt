package com.shelfcurl.pdf.pdf

import com.shelfcurl.pdf.model.NormalizedRect

internal class PdfTextGeometry(
    private val width: Float,
    private val height: Float,
    private val rotation: Int
) {
    // PDFBox supplies start and end points relative to the crop box, with a bottom-left origin.
    fun glyph(
        startX: Float, startY: Float, endX: Float, endY: Float,
        upX: Float, upY: Float, ascent: Float, descent: Float
    ): NormalizedRect? {
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY

        fun include(x: Float, y: Float) {
            val pageX: Float
            val pageY: Float
            when (rotation) {
                90 -> { pageX = y / height; pageY = x / width }
                180 -> { pageX = 1f - x / width; pageY = y / height }
                270 -> { pageX = 1f - y / height; pageY = 1f - x / width }
                else -> { pageX = x / width; pageY = 1f - y / height }
            }
            left = minOf(left, pageX)
            top = minOf(top, pageY)
            right = maxOf(right, pageX)
            bottom = maxOf(bottom, pageY)
        }

        include(startX + upX * ascent, startY + upY * ascent)
        include(endX + upX * ascent, endY + upY * ascent)
        include(startX + upX * descent, startY + upY * descent)
        include(endX + upX * descent, endY + upY * descent)
        val bounds = NormalizedRect(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f),
            right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))
        return bounds.takeIf { it.right > it.left && it.bottom > it.top }
    }
}

internal fun NormalizedRect.union(other: NormalizedRect) = NormalizedRect(
    minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom)
)
