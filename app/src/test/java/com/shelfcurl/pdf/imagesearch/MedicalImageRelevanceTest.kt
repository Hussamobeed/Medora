package com.shelfcurl.pdf.imagesearch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicalImageRelevanceTest {

    private fun img(
        alt: String,
        source: String,
        full: String = "https://img.example.org/${alt.hashCode()}.jpg"
    ) = ImageSearchBackend.ImageResult(
        id = alt.hashCode().toString(),
        thumb = full,
        full = full,
        width = 800,
        height = 600,
        alt = alt,
        source = source,
        sourceName = MedicalImageRelevance.hostOf(source)
    )

    @Test
    fun allCategoryNeverSearchesTheBareTerm() {
        val queries = MedicalImageRelevance.buildWebQueries("concha", "all")
        assertTrue(queries.size >= 3)
        assertTrue(queries.all { it.contains("\"concha\"") })
        assertTrue(queries.any { it.contains("anatomy") })
        assertTrue(queries.any { it.contains("endoscopy") })
        assertTrue(queries.any { it.contains("radiology") })
        assertTrue(queries.all { it.contains("-pinterest") })
    }

    @Test
    fun categoryQueriesCarryTheirModality() {
        assertTrue(
            MedicalImageRelevance.buildWebQueries("ostiomeatal complex", "ct")
                .all { it.contains("CT") || it.contains("computed tomography") }
        )
        assertTrue(
            MedicalImageRelevance.buildWebQueries("middle turbinate", "endoscopy")
                .all { it.contains("endoscop") }
        )
        assertTrue(
            MedicalImageRelevance.buildWebQueries("cholesteatoma", "histology")
                .all { it.contains("histo") }
        )
    }

    @Test
    fun abbreviationsExpandWithEntDefaultAndContextOverride() {
        assertEquals("tympanic membrane", MedicalImageRelevance.coreTerm("TM"))
        assertEquals(
            "transverse myelitis",
            MedicalImageRelevance.coreTerm("TM", "lesion of the spinal cord in transverse myelitis")
        )
        assertEquals("chronic rhinosinusitis", MedicalImageRelevance.coreTerm("CRS"))
        assertEquals("ostiomeatal complex", MedicalImageRelevance.coreTerm("OMC"))
        val queries = MedicalImageRelevance.buildWebQueries("TM", "anatomy")
        assertTrue(queries.first().contains("\"tympanic membrane\""))
    }

    @Test
    fun pdfContextInfersModalityAndRegion() {
        val endo = MedicalImageRelevance.contextHints(
            "middle turbinate",
            "On nasal endoscopy the middle turbinate is seen in the nasal cavity lateral to the septum."
        )
        assertEquals("endoscopy", endo.category)
        assertTrue(endo.regions.contains("nasal cavity"))

        val ct = MedicalImageRelevance.contextHints(
            "ostiomeatal complex",
            "Coronal CT scan of the paranasal sinuses showing the ostiomeatal complex."
        )
        assertEquals("ct", ct.category)

        val histo = MedicalImageRelevance.contextHints(
            "respiratory epithelium",
            "Histology of the nasal mucosa, H&E stained section under the microscope."
        )
        assertEquals("histology", histo.category)

        val none = MedicalImageRelevance.contextHints("incus", "The incus articulates with the stapes.")
        assertEquals(null, none.category)
    }

    @Test
    fun contextRegionIsAddedToQueries() {
        val queries = MedicalImageRelevance.buildWebQueries(
            "polyp",
            "endoscopy",
            "Nasal endoscopy shows a polyp arising in the nasal cavity."
        )
        assertTrue(queries.all { it.contains("nasal cavity") })
    }

    @Test
    fun unrelatedCommerceSocialAndAnimalResultsAreDropped() {
        val results = listOf(
            img("Concha shell seashell on beach", "https://example.com/shells"),
            img("Nasal concha anatomy labeled diagram", "https://www.kenhub.com/en/library/anatomy/nasal-concha"),
            img("Middle turbinate concha bullosa endoscopy", "https://radiopaedia.org/articles/concha-bullosa"),
            img("Concha tattoo designs", "https://www.pinterest.com/pin/123"),
            img("Buy concha shell necklace price", "https://www.amazon.com/dp/123"),
            img("Cat nasal concha veterinary anatomy", "https://vet.example.edu/cat"),
            img("Concha wallpaper HD", "https://wallpaper.example.com/concha")
        )
        val filtered = MedicalImageRelevance.filterAndRank(results, "concha", "all")
        val alts = filtered.map { it.alt }
        assertTrue(alts.any { it.contains("kenhub", ignoreCase = true) || it.contains("labeled diagram") })
        assertTrue(alts.any { it.contains("endoscopy") })
        assertFalse(alts.any { it.contains("seashell") })
        assertFalse(alts.any { it.contains("tattoo") })
        assertFalse(alts.any { it.contains("necklace") })
        assertFalse(alts.any { it.contains("Cat ") })
        assertFalse(alts.any { it.contains("wallpaper") })
    }

    @Test
    fun trustedMedicalSourcesRankAboveGenericPages() {
        val results = listOf(
            img("Cholesteatoma ear picture", "https://random-blog.example.com/post"),
            img(
                "Cholesteatoma of the middle ear, otoscopic view",
                "https://pmc.ncbi.nlm.nih.gov/articles/PMC1234567/"
            ),
            img(
                "Cholesteatoma CT scan temporal bone radiology",
                "https://radiopaedia.org/cases/cholesteatoma"
            )
        )
        val filtered = MedicalImageRelevance.filterAndRank(results, "cholesteatoma", "all")
        assertTrue(filtered.isNotEmpty())
        assertFalse(filtered.first().source.contains("random-blog"))
    }

    @Test
    fun wrongModalityIsPenalizedUnderACategoryTab() {
        val results = listOf(
            img(
                "Ostiomeatal complex MRI magnetic resonance imaging",
                "https://radiopaedia.org/articles/ostiomeatal-complex"
            ),
            img(
                "Ostiomeatal complex CT scan coronal radiology",
                "https://radiopaedia.org/articles/ostiomeatal-unit"
            )
        )
        val filtered = MedicalImageRelevance.filterAndRank(results, "ostiomeatal complex", "ct")
        assertTrue(filtered.isNotEmpty())
        assertTrue(filtered.first().alt.contains("CT scan"))
    }

    @Test
    fun parsesOpenIAndWikimediaPayloads() {
        val openi = ImageSearchBackend.parseOpenIJson(
            """
            {"list":[
              {"imgLarge":"/imgs/512/PMC1/fig1.jpg","imgThumbLarge":"/imgs/thumb/PMC1/fig1.jpg",
               "title":"Endoscopic sinus surgery outcomes",
               "image":{"caption":"Endoscopic view of the middle turbinate and ostiomeatal complex"},
               "MeSH":{"major":["Humans","Endoscopy"]},
               "getArticleFigures":"https://www.ncbi.nlm.nih.gov/pmc/articles/PMC1234567/bin/fig1.jpg"},
              {"imgLarge":"/imgs/512/PMC2/fig2.jpg","title":"Rat nasal cavity study",
               "image":{"caption":"Nasal cavity of the rat"},
               "MeSH":{"major":["Animals","Rats"]}}
            ]}
            """.trimIndent(),
            "middle turbinate"
        )
        assertEquals(1, openi.size)
        assertEquals("NIH Open-i", openi[0].sourceName)
        assertTrue(openi[0].full.startsWith("https://openi.nlm.nih.gov/"))
        assertTrue(openi[0].source.contains("PMC1234567"))
        assertTrue(openi[0].alt.contains("middle turbinate"))

        val wiki = ImageSearchBackend.parseWikimediaJson(
            """
            {"query":{"pages":{
              "42":{"title":"File:Nasal cavity anatomy.jpg","imageinfo":[{
                "url":"https://upload.wikimedia.org/nasal.jpg",
                "thumburl":"https://upload.wikimedia.org/thumb/nasal.jpg",
                "width":1200,"height":900,"mime":"image/jpeg",
                "descriptionurl":"https://commons.wikimedia.org/wiki/File:Nasal_cavity_anatomy.jpg",
                "extmetadata":{"ObjectName":{"value":"Nasal cavity anatomy diagram"}}
              }]},
              "43":{"title":"File:Report.pdf","imageinfo":[{
                "url":"https://upload.wikimedia.org/report.pdf",
                "width":100,"height":100,"mime":"application/pdf"
              }]}
            }}}
            """.trimIndent(),
            "nasal cavity"
        )
        assertEquals(1, wiki.size)
        assertEquals("Wikimedia Commons", wiki[0].sourceName)
        assertEquals(1200, wiki[0].width)
        assertTrue(wiki[0].alt.contains("Nasal cavity anatomy"))
    }

    @Test
    fun simpleQueriesAreOperatorFreeForBaiduAndBroadening() {
        val queries = MedicalImageRelevance.buildSimpleQueries("cerebellopontine angle", "all")
        assertTrue(queries.isNotEmpty())
        assertTrue(queries.all { !it.contains("\"") && !it.contains("-") })
        assertTrue(queries.first().contains("cerebellopontine angle anatomy"))
        assertTrue(queries.any { it.contains("MRI") })
    }

    @Test
    fun hyphenatedCaptionMatchesCompoundTerm() {
        val results = listOf(
            img(
                "Cerebello-pontine angle anatomy, cranial nerves",
                "https://www.kenhub.com/en/library/anatomy/cerebellopontine-angle"
            )
        )
        val filtered = MedicalImageRelevance.filterAndRank(results, "cerebellopontine angle", "all")
        assertEquals(1, filtered.size)
    }

    @Test
    fun lastResortShowsTrustedMedicalSourceInsteadOfEmptyGrid() {
        // Caption does not repeat the term, but the source is a trusted
        // medical one with clear medical signals: better than empty.
        val results = listOf(
            img(
                "Axial MRI through the posterior fossa, patient with schwannoma",
                "https://radiopaedia.org/cases/posterior-fossa-mass"
            ),
            img("Cute cat wallpaper", "https://example.com/cat")
        )
        val filtered = MedicalImageRelevance.filterAndRank(results, "cerebellopontine angle", "all")
        assertEquals(1, filtered.size)
        assertTrue(filtered[0].source.contains("radiopaedia"))
    }

    @Test
    fun parsesBaiduAndWikipediaPayloads() {
        val baidu = ImageSearchBackend.parseBaiduJson(
            """
            {"data":[
              {"thumbURL":"https:\/\/img.example.com\/thumb.jpg",
               "width":900,"height":700,
               "fromPageTitleEnc":"Cerebellopontine angle anatomy - Radiopaedia",
               "fromURLHost":"radiopaedia.org",
               "replaceUrl":[{"ObjURL":"https:\/\/radiopaedia.org\/images\/cpa.jpg",
                              "FromURL":"https:\/\/radiopaedia.org\/articles\/cerebellopontine-angle"}]},
              {}
            ]}
            """.trimIndent(),
            "cerebellopontine angle anatomy medical"
        )
        assertEquals(1, baidu.size)
        assertEquals("https://radiopaedia.org/images/cpa.jpg", baidu[0].full)
        assertEquals("radiopaedia.org", baidu[0].sourceName)
        assertTrue(baidu[0].alt.contains("Cerebellopontine angle"))

        val wiki = ImageSearchBackend.parseWikipediaJson(
            """
            {"query":{"pages":{
              "123":{"title":"Cerebellopontine angle",
                     "original":{"source":"https://upload.wikimedia.org/cpa.jpg","width":1000,"height":800},
                     "thumbnail":{"source":"https://upload.wikimedia.org/thumb/cpa.jpg"}},
              "124":{"title":"Unrelated article"}
            }}}
            """.trimIndent(),
            "cerebellopontine angle"
        )
        assertEquals(1, wiki.size)
        assertEquals("Wikipedia", wiki[0].sourceName)
        assertEquals("Cerebellopontine angle", wiki[0].alt)
    }
}
