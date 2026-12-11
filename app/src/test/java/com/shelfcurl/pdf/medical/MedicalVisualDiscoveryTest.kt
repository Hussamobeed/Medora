package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.medical.model.ImageSearchMode
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import com.shelfcurl.pdf.medical.provider.SerperImageProvider
import com.shelfcurl.pdf.medical.search.MedicalImagePolicy
import com.shelfcurl.pdf.medical.search.MedicalQueryIntelligenceEngine
import com.shelfcurl.pdf.medical.search.RelevanceRanker
import org.junit.Assert.*
import org.junit.Test

class MedicalVisualDiscoveryTest {
    @Test
    fun comparesSmartAndExactOverRequiredInterpretations() {
        val terms = listOf(
            Triple("Proccesus cocleriformis", "Processus cochleariformis", null),
            Triple("Epi tympanic area", "Epitympanum", null),
            Triple("Incus", "Incus", null),
            Triple("Androchonal polyp", "Antrochoanal polyp", null),
            Triple("Conca bulosa", "Concha bullosa", null),
            Triple("Extosix of EAC", "External auditory canal exostosis", null),
            Triple("Radical matoid cavity", "Radical mastoid cavity", null),
            Triple("Cul de sac stenosis", "External auditory canal stenosis", "Otology"),
            Triple("Histosytosis X temporal bone", "Temporal bone Langerhans cell histiocytosis", null),
            Triple("Attic", "Epitympanum", "Otology"),
            Triple("Normal temporal bone CT", "Normal temporal bone CT", null),
            Triple("Middle ear air fluid level", "Middle ear air fluid level", null)
        )
        fun correct(mode: ImageSearchMode) = terms.count { (query, expected, context) ->
            MedicalQueryIntelligenceEngine.interpret(query, mode, context).term == expected
        }
        assertEquals(12, correct(ImageSearchMode.SMART))
        assertEquals(3, correct(ImageSearchMode.EXACT))
    }

    @Test
    fun understandsHeldOutTyposSpecialtiesAndMultilingualAliases() {
        val terms = mapOf(
            "concha bulosa" to "Concha bullosa", "mitrl valve" to "Mitral valve",
            "circulus arteriosus cerebri" to "Circle of Willis", "optic chiasma" to "Optic chiasm",
            "ACL" to "Anterior cruciate ligament", "membrana timpánica" to "Tympanic membrane",
            "القناة السمعية الخارجية" to "External auditory canal", "CRSwNP" to "Chronic rhinosinusitis with nasal polyps"
        )
        terms.forEach { (query, expected) ->
            assertEquals(query, expected, MedicalQueryIntelligenceEngine.interpret(query, ImageSearchMode.SMART).term)
        }
        val hint = MedicalQueryIntelligenceEngine.detectSpecialty("Chapter 2: mastoid and middle ear")
        assertEquals("Tympanic membrane", MedicalQueryIntelligenceEngine.interpret("TM", ImageSearchMode.SMART, hint).term)
        assertEquals(3, MedicalQueryIntelligenceEngine.interpret("TM", ImageSearchMode.SMART).alternatives.size)
        assertEquals("Attic", MedicalQueryIntelligenceEngine.interpret("Attic", ImageSearchMode.SMART).term)
    }

    @Test
    fun ranksEducationalAndClinicalDifferentlyAndPreservesThePublisherLink() {
        val results = SerperImageProvider.parse("""
          {"images":[
            {"title":"Labeled human tympanic membrane anatomy diagram","imageUrl":"https://atlas.example/diagram.png","link":"https://atlas.example/anatomy/ear"},
            {"title":"Tympanic membrane otoscopy clinical photograph","imageUrl":"https://clinic.example/photo.png","link":"https://clinic.example/otoscopy"},
            {"title":"Feline tympanic membrane","imageUrl":"https://vet.example/cat.png","link":"https://vet.example/ear"},
            {"title":"Invalid","imageUrl":"https://atlas.example/full.jpg","link":"https://atlas.example/source.jpg"}
          ]}
        """.trimIndent()).filter { MedicalImagePolicy.accepts(it, "tympanic membrane") }
        assertEquals(2, results.size)
        val terms = listOf("tympanic membrane")
        assertEquals("https://atlas.example/anatomy/ear", RelevanceRanker.rankImages(results, terms).first().sourceUrl)
        assertEquals("https://clinic.example/otoscopy", RelevanceRanker.rankImages(results, terms, ImageSearchMode.CLINICAL).first().sourceUrl)
        assertFalse(results.first().canSaveLocally)
        val exact = MedicalSearchRequest("Extosix of EAC", terms, MedicalLookupSettings(), mode = ImageSearchMode.EXACT)
        assertEquals(listOf("Extosix of EAC"), MedicalImagePolicy.searchQueries(exact))
    }
}
