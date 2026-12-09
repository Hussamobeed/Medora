package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.medical.search.QueryNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryNormalizerTest {

    @Test
    fun normalizesHyphenatedLineBreaksAndLigatures() {
        val raw = "  myringo-\nplasty of ﬁbrous\u00AD annulus  "
        assertEquals("myringoplasty of fibrous annulus", QueryNormalizer.normalize(raw))
    }

    @Test
    fun stripsFigurePrefixAndBoundingPunctuation() {
        val raw = "Fig. 1.6: (Cochleariform process);"
        assertEquals("Cochleariform process", QueryNormalizer.normalize(raw))
    }

    @Test
    fun capsOverlyLongSelectionsForPrivacy() {
        val words = (1..30).joinToString(" ") { "term$it" }
        val normalized = QueryNormalizer.normalize(words)
        assertTrue(normalized.split(' ').size <= 12)
        assertTrue(normalized.length <= 120)
    }
}
