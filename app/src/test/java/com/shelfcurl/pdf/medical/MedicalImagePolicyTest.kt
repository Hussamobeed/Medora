package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalImageItem
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderSnapshot
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import com.shelfcurl.pdf.medical.search.MedicalQueryExpander
import com.shelfcurl.pdf.medical.search.QueryNormalizer
import com.shelfcurl.pdf.medical.search.ResultAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicalImagePolicyTest {
    private fun request(term: String, category: ImageCategory = ImageCategory.ALL): MedicalSearchRequest {
        val normalized = QueryNormalizer.normalize(term)
        return MedicalSearchRequest(
            normalized, MedicalQueryExpander.expandQueries(normalized), MedicalLookupSettings(),
            categoryFilter = category
        )
    }

    private fun image(title: String) = MedicalImageItem(
        id = title, title = title, caption = title,
        thumbnailUrl = "https://upload.wikimedia.org/thumb.jpg",
        fullUrl = "https://upload.wikimedia.org/full.jpg",
        sourceUrl = "https://commons.wikimedia.org/wiki/File:Example.jpg",
        sourceName = "Wikimedia Commons", author = "Atlas author", license = "CC BY 4.0",
        provider = ProviderId.WIKIMEDIA_COMMONS, categories = setOf(ImageCategory.ANATOMY)
    )

    @Test
    fun handlesPdfPunctuationAndEntSynonyms() {
        assertTrue(MedicalImagePolicy.accepts(image("Anatomy of Prussak space"), request("Fig. 2.1: Prussak’s space")))
        assertTrue(MedicalImagePolicy.accepts(image("Human processus cochleariformis"), request("Cochleariform process")))
        assertTrue(MedicalImagePolicy.accepts(image("Human eardrum"), request("tympanic membrane anatomy")))
        assertTrue(MedicalImagePolicy.accepts(image("External acoustic meatus"), request("EAC")))
        assertTrue(MedicalImagePolicy.accepts(image("Human ostiomeatal complex"), request("osteomeatal complex")))
        assertTrue(MedicalImagePolicy.searchQueries(request("EAC")).first().startsWith("external auditory canal"))
        assertTrue(MedicalImagePolicy.searchQueries(request("TM")).isEmpty())
    }

    @Test
    fun rejectsUnrelatedAnimalAndMislabelledCategoryResults() {
        val request = request("chorda tympani", ImageCategory.CT)
        assertFalse(MedicalImagePolicy.accepts(image("Human chorda tympani drawing"), request))
        assertFalse(MedicalImagePolicy.accepts(image("Cat chorda tympani CT").copy(categories = setOf(ImageCategory.CT)), request))
        assertFalse(MedicalImagePolicy.accepts(image("Human brain CT").copy(categories = setOf(ImageCategory.CT)), request))
        assertTrue(MedicalImagePolicy.accepts(image("Human chorda tympani on CT").copy(categories = setOf(ImageCategory.CT)), request))

        val categories = WikimediaCommonsProvider.classifyFromVerifiedMetadata("Human sinus radiograph", "", "")
        assertFalse(ImageCategory.CT in categories)
    }

    @Test
    fun requiresFigureSpecificEvidenceAndSeparateSourcePage() {
        val request = request("tympanic membrane")
        val figure = image("Tympanic membrane anatomy")
        assertFalse(MedicalImagePolicy.accepts(figure.copy(
            provider = ProviderId.EUROPE_PMC, caption = "Patient recruitment flowchart"
        ), request))
        assertFalse(MedicalImagePolicy.accepts(figure.copy(sourceUrl = figure.fullUrl), request))
        assertFalse(MedicalImagePolicy.accepts(figure.copy(sourceUrl = "https://commons.wikimedia.org@elsewhere.example/file"), request))
        assertFalse(MedicalImagePolicy.isReusableLicense("Open access"))
        assertTrue(MedicalImagePolicy.isReusableLicense("CC BY-SA 4.0"))
    }

    @Test
    fun ordersImageDownloadsAndRespectsHighResolutionPreference() {
        val result = image("Tympanic membrane")
        assertEquals(listOf(result.thumbnailUrl, result.fullUrl), MedicalImagePolicy.mediaUrls(result, false, true))
        assertEquals(listOf(result.fullUrl, result.thumbnailUrl), MedicalImagePolicy.mediaUrls(result, true, true))
        assertEquals(listOf(result.thumbnailUrl), MedicalImagePolicy.mediaUrls(result, true, false))
        val missingThumbnail = result.copy(thumbnailUrl = "http://example.org/thumb.jpg")
        assertEquals(listOf(result.fullUrl), MedicalImagePolicy.mediaUrls(missingThumbnail, false, true))
    }

    @Test
    fun clinicalModalityAndRelatedFiguresRequireSpecificEvidence() {
        val otology = image("Human tympanic membrane diagram")
        assertFalse(MedicalImagePolicy.accepts(otology, request("tympanic membrane CT")))
        assertTrue(MedicalImagePolicy.accepts(otology.copy(
            title = "CT scan of the human tympanic membrane",
            categories = setOf(ImageCategory.CT)
        ), request("tympanic membrane CT")))

        val related = image("Middle ear and ossicles").copy(
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Gray919.png",
            relatedAnatomy = "Middle ear and ossicles"
        )
        assertTrue(MedicalImagePolicy.accepts(related, request("Prussak’s space")))
        assertFalse(MedicalImagePolicy.accepts(related, request("Prussak’s space MRI")))
        assertFalse(MedicalImagePolicy.accepts(related, request("mitral valve")))
        assertFalse(MedicalImagePolicy.accepts(related.copy(sourceUrl = otology.sourceUrl), request("Prussak’s space")))
    }

    @Test
    fun usesSecondaryProviderWhenPrimaryHasNoRelevantImage() {
        val request = request("incus")
        val primary = ProviderSnapshot(ProviderId.WIKIMEDIA_COMMONS, ProviderStatus.SUCCESS,
            images = listOf(image("Human larynx")))
        val secondary = ProviderSnapshot(ProviderId.OPENVERSE, ProviderStatus.SUCCESS,
            images = listOf(image("Human incus anatomy").copy(provider = ProviderId.OPENVERSE)))
        val result = ResultAggregator.aggregate(
            request.normalizedQuery, request.normalizedQuery, "en", request.expandedQueries,
            emptyList(), listOf(primary, secondary), emptyMap(), emptyMap()
        )
        assertEquals(listOf(ProviderId.OPENVERSE), result.images.map { it.provider })
    }
}
