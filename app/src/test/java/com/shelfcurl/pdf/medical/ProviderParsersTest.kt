package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.provider.WikipediaProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderParsersTest {

    @Test
    fun parsesWikipediaSearchAndSummary() {
        val searchJson = """
            {"pages":[{"id":1,"key":"Incus","title":"Incus"},{"id":2,"key":"Middle_ear","title":"Middle ear"}]}
        """.trimIndent()
        val hits = WikipediaProvider.parseSearchKeys(searchJson)
        assertEquals(2, hits.size)
        assertEquals("Incus", hits[0].key)

        val summaryJson = """
            {
              "type": "standard",
              "title": "Incus",
              "description": "Bone of the middle ear",
              "extract": "The incus or anvil is a bone in the middle ear.",
              "thumbnail": {"source": "https://upload.wikimedia.org/incus.png"},
              "content_urls": {"mobile": {"page": "https://en.wikipedia.org/wiki/Incus"}}
            }
        """.trimIndent()
        val def = WikipediaProvider.parseSummaryJson(summaryJson)
        assertNotNull(def)
        assertEquals("Incus", def?.title)
        assertEquals("https://en.wikipedia.org/wiki/Incus", def?.sourceUrl)
    }

    @Test
    fun parsesWikimediaCommonsAndFiltersNonImages() {
        val json = """
            {
              "query": {
                "pages": {
                  "10": {
                    "title": "File:Gray916_Incus.png",
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/Gray916.png",
                      "thumburl": "https://upload.wikimedia.org/thumb/Gray916.png",
                      "descriptionurl": "https://commons.wikimedia.org/wiki/File:Gray916_Incus.png",
                      "width": 800,
                      "height": 600,
                      "mime": "image/png",
                      "extmetadata": {
                        "Artist": {"value": "<a href='x'>Henry Vandyke Carter</a>"},
                        "LicenseShortName": {"value": "Public domain"},
                        "ImageDescription": {"value": "Anatomical diagram of the incus bone."},
                        "Categories": {"value": "Anatomy of the ear"}
                      }
                    }]
                  },
                  "11": {
                    "title": "File:Ear.pdf",
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/Ear.pdf",
                      "mime": "application/pdf"
                    }]
                  }
                }
              }
            }
        """.trimIndent()

        val images = WikimediaCommonsProvider.parseCommonsJson(json)
        assertEquals(1, images.size)
        val item = images[0]
        assertEquals("Henry Vandyke Carter", item.author)
        assertEquals("Public domain", item.license)
        assertTrue(ImageCategory.ANATOMY in item.categories)
    }

    @Test(expected = Exception::class)
    fun rejectsXxeDoctypeInXmlParser() {
        val malicious = """<?xml version="1.0"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><root>&xxe;</root>"""
        MedicalHttpClient.parseXmlSafely(malicious)
    }

    @Test
    fun sanitizesHtmlSafely() {
        val raw = "<script>alert(1)</script><p>Chorda &amp; tympani <b>nerve</b></p>"
        assertEquals("Chorda & tympani nerve", MedicalHttpClient.sanitizeHtmlText(raw))
    }
}
