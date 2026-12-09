package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.provider.MedicalOntologyProvider
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.search.DuplicateDetector
import com.shelfcurl.pdf.medical.search.HumanMedicalFilter
import com.shelfcurl.pdf.medical.search.MedicalQueryExpander
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import com.shelfcurl.pdf.medical.search.RelevanceRanker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicalSearchIntelligenceTest {

    @Test
    fun expandsLatinAndEnglishAnatomicalSynonyms() {
        val expanded = MedicalQueryExpander.expandQueries("Cochleariform process")
        assertTrue(expanded.any { it.equals("Processus cochleariformis", ignoreCase = true) })

        val reverse = MedicalQueryExpander.expandQueries("Processus cochleariformis")
        assertTrue(reverse.any { it.equals("Cochleariform process", ignoreCase = true) })
    }

    @Test
    fun disambiguatesAmbiguousMedicalAbbreviationsWithoutGuessing() {
        val tmCandidates = MedicalQueryExpander.disambiguateAbbreviation("TM")
        assertTrue(tmCandidates.size >= 2)
        assertTrue(tmCandidates.any { it.expansion == "Tympanic membrane" })
        assertTrue(tmCandidates.any { it.expansion == "Transverse myelitis" })

        val rlnCandidates = MedicalQueryExpander.disambiguateAbbreviation("RLN")
        assertEquals(1, rlnCandidates.size)
        assertEquals("Recurrent laryngeal nerve", rlnCandidates[0].expansion)
    }

    @Test
    fun parsesOls4UberonAndMeshOntologyFixtures() {
        val olsJson = """
            {
              "response": {
                "docs": [{
                  "label": "incus",
                  "ontology_prefix": "UBERON",
                  "short_form": "UBERON_0001688",
                  "exact_synonyms": ["anvil bone"],
                  "broad_synonyms": ["auditory ossicle"]
                }]
              }
            }
        """.trimIndent()
        val olsTerms = MedicalOntologyProvider.parseOls4Json(olsJson)
        assertEquals(3, olsTerms.size)
        assertEquals("UBERON_0001688", olsTerms[0].ontologyId)
        assertTrue(olsTerms.any { it.term == "anvil bone" })

        val meshJson = """
            {
              "result": {
                "uids": ["68004426"],
                "68004426": {
                  "ds_meshterms": ["Ear Ossicles", "Incus"]
                }
              }
            }
        """.trimIndent()
        val meshTerms = MedicalOntologyProvider.parseMeshSummaryJson(meshJson)
        assertEquals(2, meshTerms.size)
        assertEquals("MeSH:68004426", meshTerms[0].ontologyId)
    }

    @Test
    fun deduplicatesArticlesAndImagesKeepingRicherRecords() {
        val sparse = MedicalArticleItem(
            id = "1", title = "Facial recess approach", authors = "A", journal = "J1",
            year = 2020, abstractText = "", pmid = "111", doi = "10.1/x",
            isOpenAccess = false, sourceUrl = "https://pubmed.ncbi.nlm.nih.gov/111/", provider = ProviderId.PUBMED
        )
        val rich = sparse.copy(
            id = "2", abstractText = "Full abstract text", isOpenAccess = true, provider = ProviderId.EUROPE_PMC
        )
        val deduped = DuplicateDetector.deduplicateArticles(listOf(sparse, rich))
        assertEquals(1, deduped.size)
        assertEquals("Full abstract text", deduped[0].abstractText)

        val img1 = MedicalImageItem(
            id = "i1", title = "Incus", caption = "Incus", thumbnailUrl = "https://a/1.png",
            fullUrl = "https://a/1.png?width=400", sourceName = "W", sourceUrl = "https://a/1", provider = ProviderId.WIKIMEDIA_COMMONS
        )
        val img2 = img1.copy(id = "i2", fullUrl = "https://a/1.png?width=800")
        assertEquals(1, DuplicateDetector.deduplicateImages(listOf(img1, img2)).size)
    }

    @Test
    fun ranksExactAnatomicalDefinitionsAndOpenAccessHigher() {
        val d1 = MedicalDefinition(title = "Otology", summary = "General", sourceName = "W", sourceUrl = "https://x")
        val d2 = MedicalDefinition(title = "Incus", summary = "Ossicle", sourceName = "W", sourceUrl = "https://y")
        val ranked = RelevanceRanker.rankDefinitions(listOf(d1, d2), listOf("Incus"))
        assertEquals("Incus", ranked[0].title)

        val oldClosed = MedicalArticleItem(
            id = "1", title = "Unrelated", authors = "", journal = "", year = 2005,
            abstractText = "", isOpenAccess = false, sourceUrl = "https://x", provider = ProviderId.PUBMED
        )
        val recentOa = MedicalArticleItem(
            id = "2", title = "Circle of Willis variants", authors = "B", journal = "Neuro", year = 2023,
            abstractText = "Circle of Willis study", isOpenAccess = true, sourceUrl = "https://y", provider = ProviderId.EUROPE_PMC
        )
        val rankedArts = RelevanceRanker.rankArticles(listOf(oldClosed, recentOa), listOf("Circle of Willis"))
        assertEquals("2", rankedArts[0].id)
    }

    @Test
    fun normalizesRepresentativeMedicalSpecialtyTerms() {
        val terms = listOf(
            "Processus cochleariformis", "Facial recess", "Chorda tympani", "Incus",
            "Prussak's space", "Sinus tympani", "Epitympanum", "Concha bullosa",
            "Antrochoanal polyp", "Osteomeatal complex", "Recurrent laryngeal nerve",
            "Brachial plexus", "Circle of Willis", "Mitral valve", "Glomerulus",
            "Hepatic portal vein"
        )
        terms.forEach { t ->
            assertEquals(t, QueryNormalizer.normalize("  $t  "))
        }
    }

    @Test
    fun filtersOutAnimalAndUnrelatedImagesAndClassifiesHumanCategories() {
        assertTrue(HumanMedicalFilter.isNonHumanContent("Equine temporal bone horse anatomy"))
        assertTrue(HumanMedicalFilter.isNonHumanContent("Zebrafish inner ear otolith"))
        assertTrue(HumanMedicalFilter.isNonHumanContent("Vintage bicycle schematic"))

        val cadaverJson = """
            {
              "query": {
                "pages": {
                  "1": {
                    "title": "File:Human_temporal_bone_dissection.jpg",
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/cadaver.jpg",
                      "mime": "image/jpeg",
                      "extmetadata": {
                        "ImageDescription": {"value": "Human cadaveric dissection of the facial recess and incus."},
                        "Categories": {"value": "Human anatomy dissections"}
                      }
                    }]
                  },
                  "2": {
                    "title": "File:Horse_incus_bone.jpg",
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/horse.jpg",
                      "mime": "image/jpeg",
                      "extmetadata": {
                        "ImageDescription": {"value": "Equine middle ear incus of a horse."}
                      }
                    }]
                  }
                }
              }
            }
        """.trimIndent()

        val parsed = WikimediaCommonsProvider.parseCommonsJson(cadaverJson, ImageCategory.CADAVERIC)
        assertEquals(1, parsed.size)
        assertTrue(ImageCategory.CADAVERIC in parsed[0].categories)
        assertTrue(ImageCategory.ANATOMY in parsed[0].categories)
    }
}
