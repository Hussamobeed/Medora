package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.model.NormalizedRect
import com.shelfcurl.pdf.ui.canJoinHighlightRects
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightGeometryTest {
    @Test
    fun joinsAdjacentWordsWithoutPaintingColumnGuttersOrAnotherLine() {
        val word = NormalizedRect(.1f, .1f, .2f, .12f)
        assertTrue(canJoinHighlightRects(word, NormalizedRect(.21f, .101f, .29f, .121f)))
        assertFalse(canJoinHighlightRects(word, NormalizedRect(.5f, .1f, .62f, .12f)))
        assertFalse(canJoinHighlightRects(word, NormalizedRect(.21f, .122f, .29f, .14f)))
    }
}
