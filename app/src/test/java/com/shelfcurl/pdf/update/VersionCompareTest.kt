package com.shelfcurl.pdf.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionCompareTest {

    @Test
    fun comparesMultiDigitSegmentsNumerically() {
        assertTrue(GitHubUpdateManager.compareVersions("3.10", "3.3") > 0)
        assertTrue(GitHubUpdateManager.compareVersions("v1.10.0", "1.2.9") > 0)
        assertTrue(GitHubUpdateManager.compareVersions("V2.0.1", "2.0.0") > 0)
    }

    @Test
    fun handlesDifferentSegmentLengths() {
        assertEquals(0, GitHubUpdateManager.compareVersions("v1.2.0", "1.2"))
        assertTrue(GitHubUpdateManager.compareVersions("1.2", "1.2.1") < 0)
    }
}
