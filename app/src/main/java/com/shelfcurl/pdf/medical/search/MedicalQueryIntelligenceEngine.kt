package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.ImageSearchMode
import java.util.Locale

data class MedicalInterpretation(
    val original: String, val term: String, val specialty: String? = null,
    val region: String? = null, val alternatives: List<String> = emptyList()
)

object MedicalQueryIntelligenceEngine {
    private data class Concept(val term: String, val specialty: String, val region: String, val aliases: List<String>)
    private fun ear(term: String, vararg aliases: String) = Concept(term, "Otology", "Temporal bone", aliases.toList())
    private fun middleEar(term: String, vararg aliases: String) = Concept(term, "Otology", "Middle ear", aliases.toList())
    private fun nose(term: String, vararg aliases: String) = Concept(term, "Rhinology", "Nasal cavity", aliases.toList())

    private val concepts = listOf(
        middleEar("Processus cochleariformis", "Cochleariform process", "Proccesus cocleriformis"),
        middleEar("Epitympanum", "Epi tympanic area", "Attic of the middle ear", "Epitympanic recess"),
        middleEar("Incus", "Anvil bone"),
        nose("Antrochoanal polyp", "Androchonal polyp"),
        nose("Concha bullosa", "Conca bulosa"),
        nose("Chronic rhinosinusitis with nasal polyps", "CRSwNP"),
        ear("External auditory canal exostosis", "Extosix of EAC", "Exostosis of the external auditory canal"),
        ear("Radical mastoid cavity", "Radical matoid cavity"),
        ear("External auditory canal stenosis"),
        ear("Temporal bone Langerhans cell histiocytosis", "Histosytosis X temporal bone", "Histiocytosis X temporal bone"),
        ear("Histiocytosis X", "Histosytosis X"),
        ear("Normal temporal bone CT"),
        middleEar("Middle ear air fluid level"),
        ear("External auditory canal", "EAC", "External acoustic meatus", "conducto auditivo externo", "القناة السمعية الخارجية"),
        middleEar("Tympanic membrane", "Eardrum", "Membrana tympani", "Membrana timpánica", "غشاء الطبلة"),
        Concept("Mitral valve", "Cardiology", "Heart", listOf("Bicuspid valve")),
        Concept("Circle of Willis", "Neurology", "Cerebral arteries", listOf("Circulus arteriosus cerebri")),
        Concept("Optic chiasm", "Ophthalmology", "Optic pathway", listOf("Optic chiasma")),
        Concept("Anterior cruciate ligament", "Orthopedics", "Knee", listOf("ACL"))
    )

    fun detectSpecialty(localText: String): String? {
        val text = key(localText)
        val patterns = mapOf(
            "Otology" to Regex("""\b(otology|tympanic|mastoid|temporal bone|middle ear|ossicles)\b"""),
            "Rhinology" to Regex("""\b(rhinology|nasal|rhinosinusitis|paranasal)\b"""),
            "Neurology" to Regex("""\b(neurology|spinal cord|myelitis)\b"""),
            "Ophthalmology" to Regex("""\b(ophthalmology|glaucoma|trabecular)\b""")
        )
        return patterns.filterValues { it.containsMatchIn(text) }.keys.singleOrNull()
    }

    fun interpret(raw: String, mode: ImageSearchMode, hint: String? = null): MedicalInterpretation {
        val original = QueryNormalizer.normalize(raw)
        val input = key(original)
        if (mode == ImageSearchMode.EXACT || input.isBlank()) return MedicalInterpretation(original, original)
        val contextual = when (input) {
            "attic" -> "Epitympanum".takeIf { hint == "Otology" }
            "cul de sac stenosis" -> "External auditory canal stenosis".takeIf { hint == "Otology" }
            "tm" -> mapOf("Otology" to "Tympanic membrane", "Neurology" to "Transverse myelitis",
                "Ophthalmology" to "Trabecular meshwork")[hint]
            else -> null
        }
        val exact = concepts.firstOrNull { entry ->
            key(entry.term) == key(contextual ?: original) || entry.aliases.any { key(it) == input }
        }
        if (exact != null) return MedicalInterpretation(original, exact.term, exact.specialty, exact.region)
        if (contextual != null) return MedicalInterpretation(original, contextual, hint)
        val abbreviations = MedicalQueryExpander.disambiguateAbbreviation(original)
        if (abbreviations.isNotEmpty()) return MedicalInterpretation(
            original, abbreviations.singleOrNull()?.expansion ?: original, hint,
            alternatives = if (abbreviations.size > 1) abbreviations.map { it.expansion } else emptyList()
        )
        if (input == "attic" || input == "cul de sac stenosis") return MedicalInterpretation(
            original, original, hint,
            alternatives = listOf(if (input == "attic") "Epitympanum" else "External auditory canal stenosis")
        )
        if (input.length < 6) return MedicalInterpretation(original, original, hint)
        val matches = concepts.map { entry ->
            entry to (listOf(entry.term) + entry.aliases).map(::key).filter { it.length >= 6 }
                .minOf { distance(input, it).toDouble() / maxOf(input.length, it.length) }
        }.sortedBy { it.second }
        val (best, error) = matches.first()
        if (error <= .20 && matches[1].second - error >= .08) {
            return MedicalInterpretation(original, best.term, best.specialty, best.region)
        }
        return MedicalInterpretation(original, original, hint,
            alternatives = matches.takeWhile { it.second <= .34 }.take(3).map { it.first.term })
    }

    private fun key(value: String): String = value.lowercase(Locale.ROOT)
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for ((index, first) in a.withIndex()) {
            val row = IntArray(b.length + 1)
            row[0] = index + 1
            for ((column, second) in b.withIndex()) {
                val j = column + 1
                row[j] = minOf(row[j - 1] + 1, previous[j] + 1, previous[j - 1] + if (first == second) 0 else 1)
            }
            previous = row
        }
        return previous.last()
    }
}
