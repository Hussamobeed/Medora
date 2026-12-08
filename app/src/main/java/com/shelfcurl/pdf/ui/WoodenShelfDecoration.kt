package com.shelfcurl.pdf.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.recyclerview.widget.RecyclerView

/**
 * Draws full-width wooden bookcase rows (back wall + 3D wooden plank ledge)
 * across the entire RecyclerView, including empty rows down to the bottom.
 */
class WoodenShelfDecoration(private val rowHeightPx: Int) : RecyclerView.ItemDecoration() {

    private val backPaint = Paint()
    private val ledgeTopPaint = Paint().apply { color = Color.parseColor("#A66335") }
    private val ledgeFacePaint = Paint()
    private val ledgeShadowPaint = Paint()
    private val shelfHeight = (rowHeightPx * 0.12f).coerceAtLeast(24f)

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val width = parent.width.toFloat()
        val height = parent.height.toFloat()
        if (width <= 0f || height <= 0f || rowHeightPx <= 0) return

        // Find vertical scroll offset from the first visible child if present
        val firstChild = parent.getChildAt(0)
        val firstTop = firstChild?.top ?: 0
        val startY = (firstTop % rowHeightPx) - if (firstTop > 0) rowHeightPx else 0

        var y = startY.toFloat()
        while (y < height) {
            val rowBottom = y + rowHeightPx
            val ledgeTop = rowBottom - shelfHeight

            // Back wood gradient for this shelf bay
            backPaint.shader = LinearGradient(
                0f, y, 0f, ledgeTop,
                intArrayOf(
                    Color.parseColor("#4A2510"),
                    Color.parseColor("#6E3B1B"),
                    Color.parseColor("#542B12")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, y, width, ledgeTop, backPaint)

            // Top bevel highlight of the wooden plank
            val bevelH = 4f
            c.drawRect(0f, ledgeTop, width, ledgeTop + bevelH, ledgeTopPaint)

            // Front face of the wooden plank
            ledgeFacePaint.shader = LinearGradient(
                0f, ledgeTop + bevelH, 0f, rowBottom,
                Color.parseColor("#8B4D24"),
                Color.parseColor("#4D2610"),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, ledgeTop + bevelH, width, rowBottom, ledgeFacePaint)

            // Drop shadow cast below the plank onto the next bay
            ledgeShadowPaint.shader = LinearGradient(
                0f, rowBottom, 0f, rowBottom + 16f,
                Color.argb(120, 0, 0, 0),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, rowBottom, width, rowBottom + 16f, ledgeShadowPaint)

            y += rowHeightPx
        }
    }
}
