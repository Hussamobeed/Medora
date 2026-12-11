package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.AbbreviationCandidate
import com.shelfcurl.pdf.medical.model.RelatedTermItem

/**
 * Expands normalized medical terms using Latin/English anatomical synonym pairs
 * and provides explicit multi-candidate disambiguation for ambiguous abbreviations.
 */
object MedicalQueryExpander {

    private val ABBREVIATION_MAP: Map<String, List<AbbreviationCandidate>> = mapOf(
        "TM" to listOf(
            AbbreviationCandidate("TM", "Tympanic membrane", "Otology"),
            AbbreviationCandidate("TM", "Transverse myelitis", "Neurology"),
            AbbreviationCandidate("TM", "Trabecular meshwork", "Ophthalmology")
        ),
        "OM" to listOf(
            AbbreviationCandidate("OM", "Otitis media", "ENT"),
            AbbreviationCandidate("OM", "Osteomyelitis", "Orthopedics / ID")
        ),
        "CSOM" to listOf(AbbreviationCandidate("CSOM", "Chronic suppurative otitis media", "ENT")),
        "AOM" to listOf(AbbreviationCandidate("AOM", "Acute otitis media", "ENT")),
        "OME" to listOf(AbbreviationCandidate("OME", "Otitis media with effusion", "ENT")),
        "CSF" to listOf(
            AbbreviationCandidate("CSF", "Cerebrospinal fluid", "Neurology"),
            AbbreviationCandidate("CSF", "Colony-stimulating factor", "Hematology")
        ),
        "EAC" to listOf(AbbreviationCandidate("EAC", "External auditory canal", "ENT")),
        "IAC" to listOf(AbbreviationCandidate("IAC", "Internal auditory canal", "ENT")),
        "IAM" to listOf(AbbreviationCandidate("IAM", "Internal acoustic meatus", "ENT")),
        "ICA" to listOf(AbbreviationCandidate("ICA", "Internal carotid artery", "Anatomy / Vascular")),
        "RLN" to listOf(AbbreviationCandidate("RLN", "Recurrent laryngeal nerve", "ENT / Surgery")),
        "SLN" to listOf(
            AbbreviationCandidate("SLN", "Superior laryngeal nerve", "ENT"),
            AbbreviationCandidate("SLN", "Sentinel lymph node", "Oncology")
        ),
        "CN" to listOf(AbbreviationCandidate("CN", "Cranial nerve", "Neuroanatomy")),
        "OMC" to listOf(AbbreviationCandidate("OMC", "Ostiomeatal complex", "Rhinology")),
        "FESS" to listOf(AbbreviationCandidate("FESS", "Functional endoscopic sinus surgery", "Rhinology")),
        "EAM" to listOf(AbbreviationCandidate("EAM", "External acoustic meatus", "ENT")),
        "BPPV" to listOf(AbbreviationCandidate("BPPV", "Benign paroxysmal positional vertigo", "Otology")),
        "SNHL" to listOf(AbbreviationCandidate("SNHL", "Sensorineural hearing loss", "Otology")),
        "CHL" to listOf(AbbreviationCandidate("CHL", "Conductive hearing loss", "Otology")),
        "CT" to listOf(
            AbbreviationCandidate("CT", "Computed tomography", "Radiology"),
            AbbreviationCandidate("CT", "Chorda tympani", "Otology")
        ),
        "MRI" to listOf(AbbreviationCandidate("MRI", "Magnetic resonance imaging", "Radiology")),
        "AF" to listOf(AbbreviationCandidate("AF", "Atrial fibrillation", "Cardiology")),
        "MI" to listOf(AbbreviationCandidate("MI", "Myocardial infarction", "Cardiology")),
        "PE" to listOf(
            AbbreviationCandidate("PE", "Pulmonary embolism", "Pulmonology"),
            AbbreviationCandidate("PE", "Physical examination", "Clinical")
        ),
        "DVT" to listOf(AbbreviationCandidate("DVT", "Deep vein thrombosis", "Vascular")),
        "COPD" to listOf(AbbreviationCandidate("COPD", "Chronic obstructive pulmonary disease", "Pulmonology")),
        "CHF" to listOf(AbbreviationCandidate("CHF", "Congestive heart failure", "Cardiology")),
        "GERD" to listOf(AbbreviationCandidate("GERD", "Gastroesophageal reflux disease", "Gastroenterology")),
        "IBD" to listOf(AbbreviationCandidate("IBD", "Inflammatory bowel disease", "Gastroenterology")),
        "SLE" to listOf(AbbreviationCandidate("SLE", "Systemic lupus erythematosus", "Rheumatology")),
        "RA" to listOf(
            AbbreviationCandidate("RA", "Rheumatoid arthritis", "Rheumatology"),
            AbbreviationCandidate("RA", "Right atrium", "Cardiology")
        ),
        "MS" to listOf(
            AbbreviationCandidate("MS", "Multiple sclerosis", "Neurology"),
            AbbreviationCandidate("MS", "Mitral stenosis", "Cardiology")
        ),
        "ALS" to listOf(AbbreviationCandidate("ALS", "Amyotrophic lateral sclerosis", "Neurology")),
        "CNS" to listOf(AbbreviationCandidate("CNS", "Central nervous system", "Neuroanatomy")),
        "PNS" to listOf(
            AbbreviationCandidate("PNS", "Peripheral nervous system", "Neuroanatomy"),
            AbbreviationCandidate("PNS", "Paranasal sinuses", "Rhinology")
        ),
        "ECG" to listOf(AbbreviationCandidate("ECG", "Electrocardiogram", "Cardiology")),
        "EEG" to listOf(AbbreviationCandidate("EEG", "Electroencephalogram", "Neurology")),
        "GFR" to listOf(AbbreviationCandidate("GFR", "Glomerular filtration rate", "Nephrology")),
        "BUN" to listOf(AbbreviationCandidate("BUN", "Blood urea nitrogen", "Nephrology"))
    )

    private val ANATOMY_SYNONYM_GROUPS: List<List<String>> = listOf(
        listOf("cochleariform process", "processus cochleariformis", "cochleariform process of the temporal bone"),
        listOf("prussak's space", "superior recess of tympanic membrane", "recessus superior membranae tympani", "prussak space", "prussaks space"),
        listOf("ostiomeatal complex", "osteomeatal complex", "ostiomeatal unit"),
        listOf("facial recess", "suprapyramidal recess", "posterior tympanotomy"),
        listOf("sinus tympani", "tympanic sinus", "infrapyramidal recess"),
        listOf("epitympanum", "epitympanic recess", "attic of middle ear"),
        listOf("concha bullosa", "middle turbinate pneumatization"),
        listOf("antrochoanal polyp", "killian polyp"),
        listOf("chorda tympani", "chorda tympani nerve"),
        listOf("incus", "anvil bone"),
        listOf("malleus", "hammer bone"),
        listOf("stapes", "stirrup bone"),
        listOf("tympanic membrane", "eardrum", "ear drum", "membrana tympani"),
        listOf("external auditory canal", "external acoustic meatus", "external auditory meatus", "ear canal"),
        listOf("internal auditory canal", "internal acoustic meatus", "internal auditory meatus"),
        listOf("external auditory canal exostosis", "surfer\u0027s ear", "external auditory canal exostoses", "exostosis of the external auditory canal", "external auditory exostoses"),
        listOf("middle ear air fluid level", "air fluid level in the middle ear"),
        listOf("temporal bone langerhans cell histiocytosis", "histiocytosis x temporal bone"),
        listOf("eustachian tube", "auditory tube", "pharyngotympanic tube"),
        listOf("circle of willis", "circulus arteriosus cerebri", "cerebral arterial circle"),
        listOf("recurrent laryngeal nerve", "nervus laryngeus recurrens"),
        listOf("brachial plexus", "plexus brachialis"),
        listOf("mitral valve", "bicuspid valve", "left atrioventricular valve"),
        listOf("glomerulus", "renal glomerulus", "malpighian corpuscle"),
        listOf("hepatic portal vein", "portal vein", "vena portae hepatis")
    )

    fun exactImageSynonyms(term: String): List<String> {
        val comparable = term.replace("'", "").lowercase()
        return ANATOMY_SYNONYM_GROUPS.firstOrNull { group ->
            group.any { it.replace("'", "") == comparable }
        }.orEmpty()
    }

    fun disambiguateAbbreviation(normalizedQuery: String): List<AbbreviationCandidate> {
        val tokens = normalizedQuery.trim().split(' ').filter { it.isNotBlank() }
        if (tokens.size != 1) return emptyList()
        val key = tokens[0].uppercase()
        return ABBREVIATION_MAP[key].orEmpty()
    }

    fun expandQueries(normalizedQuery: String): List<String> {
        if (normalizedQuery.isBlank()) return emptyList()
        val lower = normalizedQuery.lowercase()
        val expanded = linkedSetOf(normalizedQuery)

        for (group in ANATOMY_SYNONYM_GROUPS) {
            if (group.any { it == lower || lower.contains(it) }) {
                group.forEach { syn ->
                    if (!syn.equals(normalizedQuery, ignoreCase = true)) {
                        expanded.add(syn.replaceFirstChar { c -> c.uppercase() })
                    }
                }
            }
        }

        val abbrevs = disambiguateAbbreviation(normalizedQuery)
        if (abbrevs.size == 1) {
            expanded.add(abbrevs[0].expansion)
        }

        return expanded.toList()
    }

    fun localRelatedTerms(normalizedQuery: String): List<RelatedTermItem> {
        val lower = normalizedQuery.lowercase()
        val related = mutableListOf<RelatedTermItem>()
        for (group in ANATOMY_SYNONYM_GROUPS) {
            if (group.any { it == lower || lower.contains(it) }) {
                group.forEach { syn ->
                    if (!syn.equals(normalizedQuery, ignoreCase = true)) {
                        related.add(
                            RelatedTermItem(
                                term = syn.replaceFirstChar { c -> c.uppercase() },
                                relation = "Anatomical synonym",
                                sourceName = "Medora Anatomical Lexicon"
                            )
                        )
                    }
                }
            }
        }
        return related
    }
}
