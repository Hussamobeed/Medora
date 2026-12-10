package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalDefinition
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.network.HttpFetchResult
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.provider.EuropePmcProvider
import com.shelfcurl.pdf.medical.provider.MedicalOntologyProvider
import com.shelfcurl.pdf.medical.provider.OpenINlmProvider
import com.shelfcurl.pdf.medical.provider.OpenverseProvider
import com.shelfcurl.pdf.medical.provider.PubMedProvider
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.provider.WikipediaProvider
import com.shelfcurl.pdf.medical.search.MedicalQueryExpander
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import com.shelfcurl.pdf.medical.search.ResultAggregator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureScenariosTest {

    @Test
    fun rejectsNonHttpsEndpointRequestsBeforeNetworkIo() = runTest {
        val result = MedicalHttpClient.getString("http://example.com/api/test")
        assertTrue(result is HttpFetchResult.NetworkFailure)
        val failure = result as HttpFetchResult.NetworkFailure
        assertFalse(failure.isTimeout)
        assertTrue(failure.message.contains("HTTPS", ignoreCase = true))
    }

    @Test
    fun rejectsNonHttpsAndBrokenImageUrlsAcrossImageProviders() {
        val commonsInsecure = """
            {
              "query": {
                "pages": {
                  "1": {
                    "title": "File:Unsafe_image.png",
                    "imageinfo": [{
                      "url": "http://upload.wikimedia.org/unsafe.png",
                      "mime": "image/png",
                      "extmetadata": {"ImageDescription": {"value": "Human anatomy"}}
                    }]
                  },
                  "2": {
                    "title": "File:Missing_url.png",
                    "imageinfo": [{"url": "", "mime": "image/png"}]
                  }
                }
              }
            }
        """.trimIndent()
        assertTrue(WikimediaCommonsProvider.parseCommonsJson(commonsInsecure).isEmpty())

        val openverseInsecure = """
            {
              "results": [
                {
                  "id": "bad-http",
                  "title": "Tympanic membrane",
                  "url": "http://insecure.example.org/ear.jpg",
                  "thumbnail": "http://insecure.example.org/ear_thumb.jpg"
                },
                {
                  "id": "bad-js",
                  "title": "Script uri",
                  "url": "javascript:alert(1)"
                }
              ]
            }
        """.trimIndent()
        assertTrue(OpenverseProvider.parseOpenverseJson(openverseInsecure).isEmpty())

        val openIMissingImage = """
            {
              "count": 1,
              "list": [
                {
                  "title": "Empty image entry",
                  "imgLarge": "",
                  "image": {"caption": "Missing path"}
                }
              ]
            }
        """.trimIndent()
        assertTrue(OpenINlmProvider.parseOpenIJson(openIMissingImage).isEmpty())
    }

    @Test
    fun handlesEmptyAndMalformedPayloadsAcrossAllSevenProvidersWithoutCrashing() {
        assertTrue(WikipediaProvider.parseSearchKeys("").isEmpty())
        assertNull(WikipediaProvider.parseSummaryJson("{malformed"))
        assertTrue(WikimediaCommonsProvider.parseCommonsJson("{}").isEmpty())
        assertTrue(OpenINlmProvider.parseOpenIJson("not json").isEmpty())
        assertTrue(OpenverseProvider.parseOpenverseJson("{\"results\":null}").isEmpty())
        assertTrue(EuropePmcProvider.parseSearchJson("<html>500</html>").isEmpty())
        assertTrue(PubMedProvider.parseEsearchPmids("<html>429</html>").isEmpty())
        assertTrue(PubMedProvider.parseEfetchXml("<PubmedArticleSet>").isEmpty())
        assertTrue(MedicalOntologyProvider.parseOls4Json("{}").isEmpty())
        assertTrue(MedicalOntologyProvider.parseMeshSummaryJson("{invalid").isEmpty())
    }

    @Test
    fun degradesGracefullyWhenSomeProvidersReturn429Or500OrOfflineErrors() {
        val healthyImage = MedicalImageItem(
            id = "openi-1",
            title = "Posterior epitympanic retraction",
            caption = "Human video otoscopy showing retraction into the epitympanum",
            thumbnailUrl = "https://openi.nlm.nih.gov/thumb.png",
            fullUrl = "https://openi.nlm.nih.gov/full.png",
            sourceName = "NIH Open-i",
            author = "Example author",
            license = "CC BY 4.0",
            sourceUrl = "https://pmc.ncbi.nlm.nih.gov/articles/PMC5841094/",
            provider = ProviderId.OPEN_I_NLM,
            categories = setOf(ImageCategory.ALL, ImageCategory.ENDOSCOPY)
        )
        val healthyDefinition = MedicalDefinition(
            title = "Epitympanum",
            summary = "Superior compartment of the middle ear cavity.",
            sourceName = "Wikipedia",
            sourceUrl = "https://en.wikipedia.org/wiki/Epitympanum"
        )

        val snapshots = listOf(
            ProviderSnapshot(ProviderId.WIKIPEDIA, ProviderStatus.SUCCESS, definitions = listOf(healthyDefinition)),
            ProviderSnapshot(ProviderId.OPEN_I_NLM, ProviderStatus.SUCCESS, images = listOf(healthyImage)),
            ProviderSnapshot(ProviderId.OPENVERSE, ProviderStatus.RATE_LIMITED, "HTTP 429 Too Many Requests"),
            ProviderSnapshot(ProviderId.PUBMED, ProviderStatus.ERROR, "HTTP 500 Server Error"),
            ProviderSnapshot(ProviderId.EUROPE_PMC, ProviderStatus.UNAVAILABLE, "Connection timed out"),
            ProviderSnapshot(ProviderId.WIKIMEDIA_COMMONS, ProviderStatus.ERROR, "HTTP 403 Forbidden"),
            ProviderSnapshot(ProviderId.OLS_ONTOLOGY, ProviderStatus.EMPTY, "No ontology hits")
        )
        val statuses = snapshots.associate { it.provider to it.status }
        val messages = snapshots.associate { it.provider to it.message }

        val aggregated = ResultAggregator.aggregate(
            rawQuery = "epitympanum",
            normalizedQuery = "epitympanum",
            language = "en",
            expandedQueries = listOf("epitympanum", "attic of middle ear"),
            abbreviations = emptyList(),
            snapshots = snapshots,
            statuses = statuses,
            messages = messages
        )

        assertEquals(1, aggregated.definitions.size)
        assertEquals(1, aggregated.images.size)
        assertEquals(ProviderStatus.RATE_LIMITED, aggregated.providerStatuses[ProviderId.OPENVERSE])
        assertEquals(ProviderStatus.ERROR, aggregated.providerStatuses[ProviderId.PUBMED])
        assertEquals(ProviderStatus.UNAVAILABLE, aggregated.providerStatuses[ProviderId.EUROPE_PMC])
    }

    @Test
    fun normalizesEmptyAndPunctuationOnlyInputsToBlankAndDisambiguatesMultiMeaningCodes() {
        assertEquals("", QueryNormalizer.normalize("   ...---;;;   "))
        assertEquals("", QueryNormalizer.normalize("\n\t\u00AD"))

        listOf("TM", "OM", "CT", "CSF", "RA", "MS", "PNS").forEach { abbr ->
            val candidates = MedicalQueryExpander.disambiguateAbbreviation(abbr)
            assertTrue("Expected multiple candidates for $abbr", candidates.size >= 2)
        }
    }
}
