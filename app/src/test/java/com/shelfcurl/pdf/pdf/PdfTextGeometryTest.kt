package com.shelfcurl.pdf.pdf

import com.shelfcurl.pdf.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfTextGeometryTest {
    @Test
    fun coversAscendersAndDescendersUsingTheRenderedBaseline() {
        assertRect(.1f, .48f, .25f, .58f, glyph(0))
    }

    @Test
    fun usesBothAxesOnRotatedPages() {
        assertRect(.42f, .1f, .52f, .25f, glyph(90))
        assertRect(.75f, .42f, .9f, .52f, glyph(180))
        assertRect(.48f, .75f, .58f, .9f, glyph(270))
    }

    @Test
    fun followsSlantedTextAndClipsAtPageBounds() {
        val page = PdfTextGeometry(200f, 100f, 0)
        val slanted = page.glyph(5f, 10f, 15f, 15f, 3f, 10f, .8f, -.2f)
        assertRect(.022f, .77f, .087f, .92f, slanted!!)
        val clipped = page.glyph(-3f, 95f, 8f, 95f, 0f, 10f, .8f, -.2f)
        assertRect(0f, 0f, .04f, .07f, clipped!!)
        assertNull(page.glyph(-20f, 95f, -10f, 95f, 0f, 10f, .8f, -.2f))
    }

    private fun glyph(rotation: Int) = PdfTextGeometry(200f, 100f, rotation)
        .glyph(20f, 44f, 50f, 44f, 0f, 10f, .8f, -.2f)!!

    private fun assertRect(left: Float, top: Float, right: Float, bottom: Float, rect: NormalizedRect) {
        assertEquals(left, rect.left, .0001f)
        assertEquals(top, rect.top, .0001f)
        assertEquals(right, rect.right, .0001f)
        assertEquals(bottom, rect.bottom, .0001f)
    }
}
