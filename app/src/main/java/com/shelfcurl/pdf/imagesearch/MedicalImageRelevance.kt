package com.shelfcurl.pdf.imagesearch

import java.net.URI
import java.net.URLDecoder

/**
 * Medical-only intelligence for Medora image search.
 *
 * The direct web image search (Bing/Google) is fast, but on its own it treats a
 * term selected in a medical PDF as a general web query, so ambiguous words
 * (concha, sinus, canal, polyp, septum, flap, graft...) return shells,
 * plumbing, products and social-media pictures. This object restores the
 * medical layer that the old multi-provider lookup had, on top of the direct
 * search:
 *
 *  1. Query expansion - every outgoing query carries a medical modality
 *     (anatomy / endoscopy / radiology / histology / surgery), an expanded
 *     abbreviation or synonym where known, the anatomical region inferred
 *     from the PDF sentence around the term, and negative terms/sites.
 *  2. Filtering - commerce, stock, social, wallpaper/tattoo and non-human
 *     results are rejected outright, never shown.
 *  3. Ranking - exact term match, token coverage, medical/modality signals
 *     and trusted medical sources (NIH Open-i, PMC, Radiopaedia, Wikimedia
 *     Commons, universities, journals) decide the order. Weak results are
 *     dropped instead of padding the grid with unrelated pictures.
 */
object MedicalImageRelevance {

    val CATEGORIES = setOf(
        "all", "anatomy", "ct", "mri", "endoscopy", "histology",
        "surgical", "cadaveric", "xray", "ultrasound"
    )

    fun normalizeCategory(raw: String?): String =
        raw.orEmpty().trim().lowercase().takeIf { it in CATEGORIES } ?: "all"

    // ------------------------------------------------------------------ terms

    /** Single-token abbreviations, ENT first (the reader's main use), then general medicine. */
    private val ABBREVIATIONS: Map<String, List<Pair<String, List<String>>>> = mapOf(
        "TM" to listOf(
            "tympanic membrane" to listOf("ear", "pars", "malleus", "otitis", "middle ear"),
            "transverse myelitis" to listOf("spinal cord", "myelitis", "neurology"),
            "trabecular meshwork" to listOf("glaucoma", "eye", "intraocular")
        ),
        "OM" to listOf(
            "otitis media" to listOf("ear", "tympanic", "effusion"),
            "osteomyelitis" to listOf("bone", "marrow")
        ),
        "CSOM" to listOf("chronic suppurative otitis media" to emptyList()),
        "AOM" to listOf("acute otitis media" to emptyList()),
        "OME" to listOf("otitis media with effusion" to emptyList()),
        "EAC" to listOf("external auditory canal" to emptyList()),
        "IAC" to listOf("internal auditory canal" to emptyList()),
        "IAM" to listOf("internal acoustic meatus" to emptyList()),
        "EAM" to listOf("external acoustic meatus" to emptyList()),
        "OMC" to listOf("ostiomeatal complex" to emptyList()),
        "FESS" to listOf("functional endoscopic sinus surgery" to emptyList()),
        "CRS" to listOf(
            "chronic rhinosinusitis" to listOf("sinus", "nasal", "polyp", "endoscop"),
            "cytokine release syndrome" to listOf("cytokine", "immunotherapy", "car t")
        ),
        "RLN" to listOf("recurrent laryngeal nerve" to emptyList()),
        "SLN" to listOf(
            "superior laryngeal nerve" to listOf("larynx", "thyroid", "nerve"),
            "sentinel lymph node" to listOf("lymph", "biopsy", "cancer")
        ),
        "ICA" to listOf("internal carotid artery" to emptyList()),
        "BPPV" to listOf("benign paroxysmal positional vertigo" to emptyList()),
        "SNHL" to listOf("sensorineural hearing loss" to emptyList()),
        "CHL" to listOf("conductive hearing loss" to emptyList()),
        "CSF" to listOf(
            "cerebrospinal fluid" to listOf("brain", "mening", "lumbar", "rhinorrhea", "leak"),
            "colony stimulating factor" to listOf("marrow", "neutrophil", "growth factor")
        ),
        "CT" to listOf(
            "computed tomography" to listOf("scan", "axial", "coronal", "radiology"),
            "chorda tympani" to listOf("ear", "facial nerve", "taste", "tympanic")
        ),
        "MRI" to listOf("magnetic resonance imaging" to emptyList()),
        "CN" to listOf("cranial nerve" to emptyList()),
        "CNS" to listOf("central nervous system" to emptyList()),
        "PNS" to listOf(
            "paranasal sinuses" to listOf("sinus", "nasal", "endoscop"),
            "peripheral nervous system" to listOf("nerve", "neuropathy")
        ),
        "COPD" to listOf("chronic obstructive pulmonary disease" to emptyList()),
        "GERD" to listOf("gastroesophageal reflux disease" to emptyList()),
        "DVT" to listOf("deep vein thrombosis" to emptyList()),
        "PE" to listOf(
            "pulmonary embolism" to listOf("lung", "pulmonary", "ctpa"),
            "physical examination" to listOf("examination", "signs")
        ),
        "MI" to listOf("myocardial infarction" to emptyList()),
        "AF" to listOf("atrial fibrillation" to emptyList()),
        "ECG" to listOf("electrocardiogram" to emptyList()),
        "EEG" to listOf("electroencephalogram" to emptyList())
    )

    private val SYNONYM_GROUPS: List<List<String>> = listOf(
        listOf("ostiomeatal complex", "osteomeatal complex", "ostiomeatal unit"),
        listOf("tympanic membrane", "eardrum", "membrana tympani"),
        listOf("external auditory canal", "external acoustic meatus", "ear canal"),
        listOf("internal auditory canal", "internal acoustic meatus"),
        listOf("eustachian tube", "auditory tube", "pharyngotympanic tube"),
        listOf("epitympanum", "epitympanic recess", "attic of middle ear"),
        listOf("sinus tympani", "tympanic sinus"),
        listOf("facial recess", "suprapyramidal recess", "posterior tympanotomy"),
        listOf("prussak space", "superior recess of tympanic membrane"),
        listOf("concha bullosa", "middle turbinate pneumatization"),
        listOf("antrochoanal polyp", "killian polyp"),
        listOf("chorda tympani", "chorda tympani nerve"),
        listOf("cochleariform process", "processus cochleariformis"),
        listOf("circle of willis", "circulus arteriosus cerebri"),
        listOf("recurrent laryngeal nerve", "nervus laryngeus recurrens"),
        listOf("brachial plexus", "plexus brachialis"),
        listOf("mitral valve", "bicuspid valve"),
        listOf("glomerulus", "renal glomerulus"),
        listOf("portal vein", "hepatic portal vein")
    )

    /** The term actually searched: abbreviation expanded (context-aware), else the term itself. */
    fun coreTerm(term: String, context: String = ""): String {
        val clean = term.trim().replace(Regex("\\s+"), " ")
        val tokens = clean.split(' ').filter { it.isNotBlank() }
        if (tokens.size == 1) {
            val candidates = ABBREVIATIONS[tokens[0].uppercase()]
            if (!candidates.isNullOrEmpty()) {
                if (candidates.size == 1) return candidates[0].first
                val ctx = context.lowercase()
                val best = candidates.maxByOrNull { (_, hints) ->
                    hints.count { ctx.contains(it) }
                }
                // ENT expansion is listed first and wins ties: this is a medical
                // (mainly ENT) reader, so an unexplained "TM" is the eardrum.
                return (best ?: candidates[0]).first
            }
        }
        return clean
    }

    fun synonymsOf(core: String): List<String> {
        val lower = core.lowercase().replace("'", "")
        return SYNONYM_GROUPS.firstOrNull { group ->
            group.any { it.replace("'", "") == lower }
        }?.filter { it.lowercase() != lower }.orEmpty()
    }

    // ------------------------------------------------------- PDF context hints

    data class ContextHints(val category: String?, val regions: List<String>)

    private val MODALITY_CONTEXT: List<Pair<String, List<Pair<String, Int>>>> = listOf(
        "endoscopy" to listOf(
            "endoscop" to 3, "otoscop" to 3, "laryngoscop" to 3, "rhinoscop" to 3,
            "nasendoscop" to 3, "bronchoscop" to 3, "gastroscop" to 3,
            "colonoscop" to 3, "cystoscop" to 3, "hysteroscop" to 3,
            "arthroscop" to 3, "otoscopy" to 3, "endoscopic view" to 4
        ),
        "ct" to listOf(
            "computed tomography" to 4, "ct scan" to 4, "ct image" to 3,
            "axial ct" to 4, "coronal ct" to 4, "hrct" to 4, "cbct" to 4
        ),
        "mri" to listOf(
            "magnetic resonance" to 4, "mri" to 3, "t1-weighted" to 3,
            "t2-weighted" to 3, "flair" to 2
        ),
        "histology" to listOf(
            "histolog" to 3, "histopatholog" to 3, "microscop" to 2,
            "h&e" to 3, "hematoxylin" to 3, "immunohistochem" to 3,
            "biopsy section" to 3, "stained section" to 3
        ),
        "xray" to listOf("radiograph" to 3, "x-ray" to 3, "x ray" to 3, "plain film" to 3),
        "ultrasound" to listOf("ultrasonograph" to 3, "ultrasound" to 3, "sonograph" to 3, "doppler" to 2),
        "cadaveric" to listOf("cadaver" to 3, "prosection" to 3, "dissection" to 2),
        "surgical" to listOf(
            "intraoperative" to 3, "surgical approach" to 2, "operative view" to 3,
            "tympanoplasty" to 2, "mastoidectomy" to 2, "surgery" to 1
        ),
        "anatomy" to listOf("anatomy" to 2, "anatomical" to 2, "relations of" to 2, "diagram" to 1)
    )

    private val REGION_PHRASES = listOf(
        "nasal cavity", "paranasal sinus", "paranasal sinuses", "middle ear",
        "inner ear", "external ear", "temporal bone", "skull base", "oral cavity",
        "nasopharynx", "oropharynx", "hypopharynx", "larynx", "pharynx",
        "trachea", "esophagus", "thyroid", "parathyroid", "salivary gland",
        "orbit", "neck", "brain", "spinal cord", "heart", "lung", "liver",
        "kidney", "abdomen", "pelvis", "spine", "knee", "shoulder", "hip",
        "hand", "foot", "breast", "prostate", "uterus", "ovary", "colon",
        "stomach", "pancreas", "spleen", "bladder", "eye", "ear", "nose", "sinus"
    )

    /**
     * Reads the sentence around the selected term (locally only; the raw
     * excerpt is never sent to an image provider) and returns the modality
     * the author is describing plus up to two anatomical regions.
     */
    fun contextHints(term: String, context: String): ContextHints {
        if (context.isBlank()) return ContextHints(null, emptyList())
        val ctx = " ${context.lowercase()} "
        val scored = MODALITY_CONTEXT.map { (cat, needles) ->
            cat to needles.sumOf { (needle, weight) -> if (ctx.contains(needle)) weight else 0 }
        }
        val best = scored.maxByOrNull { it.second }
        val category = best?.takeIf { it.second >= 3 }?.first
        val coreLower = coreTerm(term, context).lowercase()
        val regions = REGION_PHRASES
            .filter { ctx.contains(it) && !coreLower.contains(it) }
            .sortedByDescending { it.length }
            .distinctBy { it.substringBefore(' ') }
            .take(2)
        return ContextHints(category, regions)
    }

    // ------------------------------------------------------------ query build

    private const val NEGATIVES =
        "-tattoo -wallpaper -cartoon -clipart -logo -pinterest -amazon -ebay -shutterstock"

    private fun modalityPhrase(category: String): String = when (category) {
        "anatomy" -> "human anatomy labeled diagram"
        "ct" -> "CT scan radiology"
        "mri" -> "MRI radiology"
        "endoscopy" -> "endoscopic view clinical"
        "histology" -> "histology microscopy"
        "surgical" -> "surgery intraoperative"
        "cadaveric" -> "cadaveric dissection anatomy"
        "xray" -> "X-ray radiograph"
        "ultrasound" -> "ultrasound sonography"
        else -> "medical anatomy"
    }

    /**
     * Outgoing web-image queries for a term. "All" deliberately searches the
     * modalities a medical reader wants (anatomy, endoscopy/clinical,
     * radiology) instead of the bare term; a chosen category searches that
     * modality with two phrasings so filtering still leaves a full grid.
     */
    fun buildWebQueries(term: String, category: String, context: String = ""): List<String> {
        val core = coreTerm(term, context)
        if (core.isBlank()) return emptyList()
        val hints = contextHints(term, context)
        val region = hints.regions.firstOrNull()?.let { " $it" }.orEmpty()
        val quoted = "\"$core\""
        val queries = when (normalizeCategory(category)) {
            "all" -> listOf(
                "$quoted anatomy labeled diagram medical$region",
                "$quoted endoscopy clinical image$region",
                "$quoted CT MRI radiology$region"
            )
            "anatomy" -> listOf(
                "$quoted human anatomy labeled diagram$region",
                "$quoted anatomical relations medical illustration$region"
            )
            "ct" -> listOf(
                "$quoted CT scan radiology$region",
                "$quoted computed tomography axial coronal$region"
            )
            "mri" -> listOf(
                "$quoted MRI radiology$region",
                "$quoted magnetic resonance imaging$region"
            )
            "endoscopy" -> listOf(
                "$quoted endoscopic view$region",
                "$quoted endoscopy clinical image$region"
            )
            "histology" -> listOf(
                "$quoted histology microscopy$region",
                "$quoted histopathology stained section$region"
            )
            "surgical" -> listOf(
                "$quoted surgery intraoperative$region",
                "$quoted surgical approach operative$region"
            )
            "cadaveric" -> listOf(
                "$quoted cadaveric dissection$region",
                "$quoted cadaver anatomy prosection$region"
            )
            "xray" -> listOf(
                "$quoted X-ray radiograph$region",
                "$quoted plain radiograph radiology$region"
            )
            "ultrasound" -> listOf(
                "$quoted ultrasound sonography$region",
                "$quoted ultrasonography Doppler$region"
            )
            else -> listOf("$quoted medical$region")
        }
        val withSynonym = synonymsOf(core).firstOrNull()?.let { syn ->
            listOf("\"$syn\" ${modalityPhrase(normalizeCategory(category))}$region")
        }.orEmpty()
        return (queries + withSynonym).distinct().map { "$it $NEGATIVES" }
    }

    /** Plain query for inherently-medical sources (NIH Open-i, Wikimedia Commons, Openverse). */
    fun buildSourceQuery(term: String, category: String, context: String = ""): String {
        val core = coreTerm(term, context)
        if (core.isBlank()) return ""
        val hints = contextHints(term, context)
        val region = hints.regions.firstOrNull()?.let { " $it" }.orEmpty()
        val cat = normalizeCategory(category)
        return if (cat == "all") {
            "$core$region"
        } else {
            "$core ${modalityPhrase(cat)}$region"
        }.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Operator-free phrasing for engines that handle quotes/negatives poorly
     * (Baidu, Bing CN) and for the broadening ladder when the strict queries
     * return too little: core term + modality words + region, nothing else.
     */
    fun buildSimpleQueries(term: String, category: String, context: String = ""): List<String> {
        val core = coreTerm(term, context)
        if (core.isBlank()) return emptyList()
        val hints = contextHints(term, context)
        val region = hints.regions.firstOrNull()?.let { " $it" }.orEmpty()
        val cat = normalizeCategory(category)
        val queries = if (cat == "all") {
            listOf(
                "$core anatomy medical$region",
                "$core MRI radiology$region",
                "$core endoscopy clinical$region",
                "$core medical$region"
            )
        } else {
            listOf(
                "$core ${modalityPhrase(cat)}$region",
                "$core medical$region"
            )
        }
        return queries.distinct()
    }

    // --------------------------------------------------------- filter & rank

    private val BLOCKED_DOMAINS = listOf(
        "pinterest.", "amazon.", "ebay.", "aliexpress.", "etsy.", "walmart.",
        "shutterstock.", "dreamstime.", "123rf.", "vecteezy.", "freepik.",
        "istockphoto.", "gettyimages.", "alamy.", "depositphotos.",
        "facebook.", "instagram.", "tiktok.", "twitter.", "x.com",
        "youtube.", "ytimg.", "reddit.", "linkedin.", "wallpaper", "tattoo"
    )

    private val TRUSTED_DOMAINS = listOf(
        "openi.nlm.nih.gov", "ncbi.nlm.nih.gov", "pmc.ncbi.nlm.nih.gov",
        "europepmc.org", "radiopaedia.org", "commons.wikimedia.org",
        "wikipedia.org", "wikimedia.org", "kenhub.com", "teachmeanatomy.info",
        "anatomyatlases.org", "openstax.org", "msdmanuals.com", "medscape.com",
        "statpearls.com", "nature.com", "bmj.com", "nejm.org", "thelancet.com",
        "jamanetwork.com", "sciencedirect.com", "springer.com", "hindawi.com",
        "mdpi.com", "frontiersin.org", "plos.org", "cureus.com",
        "enttoday.org", "aao-hns.org", "american-rhinologic.org",
        "mayoclinic.org", "clevelandclinic.org", "hopkinsmedicine.org",
        "medlineplus.gov", "nih.gov", "cdc.gov", "who.int"
    )

    private val HARD_REJECT_WORDS = listOf(
        "tattoo", "wallpaper", "cartoon", "clipart", "clip art", "logo",
        "for sale", "buy now", "price", "shop now", "toy", "costume",
        "makeup", "nail art", "royalty free", "stock vector", "phone case",
        "t-shirt", "tshirt", "poster print", "canvas print", "sticker"
    )

    private val NON_HUMAN = Regex(
        """\b(animal|animals|veterinary|equine|horse|canine|dog|puppy|feline|cat|kitten|bovine|cow|cattle|porcine|pig|swine|ovine|sheep|goat|murine|mouse|mice|rat|rats|rodent|hamster|rabbit|monkey|macaque|primate|bird|avian|chicken|duck|reptile|snake|lizard|frog|fish|zebrafish|insect|beetle|butterfly|mosquito|spider|whale|dolphin|fossil|dinosaur|zoology|wildlife|pet|botany|botanical|plant|flower|tree|fungus|mushroom|plumbing|bicycle|guitar|church|cathedral|building|architecture|automobile|locomotive|shell|seashell|conch)\b""",
        RegexOption.IGNORE_CASE
    )

    private val MEDICAL_SIGNALS = listOf(
        "anatomy", "anatomical", "medical", "medicine", "clinical", "surgery",
        "surgical", "pathology", "histology", "histopathology", "radiology",
        "radiograph", "endoscop", "otoscop", "laryngoscop", "rhinoscop",
        "cadaver", "dissection", "prosection", "labeled", "labelled", "diagram",
        "illustration", "patient", "diagnosis", "disease", "syndrome", "lesion",
        "mucosa", "epithelium", "nerve", "artery", "vein", "muscle", "bone",
        "cartilage", "membrane", "gland", "tissue", "specimen", "biopsy",
        "intraoperative", "operative", "imaging", "scan", "magnetic resonance",
        "computed tomography", "ent", "otology", "rhinology",
        "laryngology", "turbinate", "sinus", "nasal", "tympanic", "cochlea",
        "larynx", "pharynx", "trachea", "temporal bone", "skull", "brain",
        "heart", "lung", "liver", "kidney", "gray's", "netter", "sobotta"
    )

    private val MODALITY_SIGNALS: Map<String, List<String>> = mapOf(
        "anatomy" to listOf("anatomy", "anatomical", "diagram", "labeled", "labelled", "illustration", "relations"),
        "ct" to listOf("ct", "computed tomography", "hrct", "cbct", "axial", "coronal", "sagittal"),
        "mri" to listOf("mri", "magnetic resonance", "t1-weighted", "t2-weighted", "flair"),
        "endoscopy" to listOf("endoscop", "otoscop", "laryngoscop", "rhinoscop", "nasendoscop", "bronchoscop", "gastroscop", "colonoscop", "cystoscop"),
        "histology" to listOf("histolog", "histopatholog", "microscop", "h&e", "hematoxylin", "stain", "immunohistochem"),
        "surgical" to listOf("surgery", "surgical", "intraoperative", "operative", "resection", "approach"),
        "cadaveric" to listOf("cadaver", "dissection", "prosection"),
        "xray" to listOf("x-ray", "x ray", "radiograph", "plain film"),
        "ultrasound" to listOf("ultrasound", "ultrasonograph", "sonograph", "doppler")
    )

    private val STOPWORDS = setOf(
        "the", "of", "and", "or", "a", "an", "in", "on", "with", "without",
        "to", "for", "is", "are", "view", "image", "images"
    )

    internal fun tokens(text: String): List<String> =
        text.lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .split(' ')
            .map { stem(it) }
            .filter { it.length >= 3 && it !in STOPWORDS }

    private fun stem(word: String): String = when {
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 4 && word.endsWith("es") -> word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }

    fun hostOf(url: String): String =
        runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
            .removePrefix("www.")

    fun isTrustedHost(host: String): Boolean =
        host.isNotBlank() && (
            TRUSTED_DOMAINS.any { host == it || host.endsWith(".$it") } ||
                host.endsWith(".edu") || host.endsWith(".ac.uk") ||
                host.endsWith(".gov") || host.contains("hospital") ||
                host.contains("medical") || host.contains("clinic")
            )

    private fun decodedText(image: ImageSearchBackend.ImageResult): String {
        val raw = "${image.alt} ${image.source} ${image.full}"
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        return decoded.lowercase().replace(Regex("[-_/+%]+"), " ")
    }

    internal data class Scored(
        val image: ImageSearchBackend.ImageResult,
        val score: Double,
        val coverage: Double,
        val medicalSignals: Int,
        val trusted: Boolean,
        val hardRejected: Boolean,
        val termMatched: Boolean = false
    )

    internal fun score(
        image: ImageSearchBackend.ImageResult,
        term: String,
        category: String,
        context: String = ""
    ): Scored {
        val core = coreTerm(term, context)
        val text = decodedText(image)
        val altLower = image.alt.lowercase()
        val host = hostOf(image.source).ifBlank { hostOf(image.full) }
        val trusted = isTrustedHost(host)

        val blockedDomain = BLOCKED_DOMAINS.any { host.contains(it) }
        val hardWord = HARD_REJECT_WORDS.any { text.contains(it) }
        // "canine tooth" is human dental anatomy, not an animal result.
        val nonHumanText = text.replace("canine tooth", "").replace("canine teeth", "")
        val medicalSignals = MEDICAL_SIGNALS.count { text.contains(it) }
        val nonHuman = NON_HUMAN.containsMatchIn(nonHumanText) &&
            !nonHumanText.contains("human")
        if (blockedDomain || hardWord || nonHuman) {
            return Scored(image, -100.0, 0.0, medicalSignals, trusted, hardRejected = true)
        }

        val coreTokens = tokens(core).distinct()
        val textTokens = tokens(text).toSet()
        // "cerebello-pontine" in a caption must match "cerebellopontine".
        val textConcat = textTokens.joinToString("")
        val matched = coreTokens.count { token ->
            token in textTokens || (token.length >= 6 && textConcat.contains(token))
        }
        val coverage = if (coreTokens.isEmpty()) 0.0 else matched.toDouble() / coreTokens.size

        var score = 0.0
        // A multi-word exact phrase is strong evidence; a single ambiguous
        // word in a title (concha, sinus, polyp) is not, on its own.
        val exactBonus = if (coreTokens.size >= 2) 50.0 else 25.0
        val squashedCore = core.lowercase().replace(Regex("[^a-z0-9]"), "")
        val squashedAlt = altLower.replace(Regex("[^a-z0-9]"), "")
        val squashedText = text.replace(Regex("[^a-z0-9]"), "")
        if (squashedCore.isNotBlank() && squashedAlt.contains(squashedCore)) score += exactBonus
        else if (squashedCore.isNotBlank() && squashedText.contains(squashedCore)) {
            score += exactBonus * 0.6
        }
        val synonymMatched = synonymsOf(core).any { altLower.contains(it) || text.contains(it) }
        if (synonymMatched) score += 25.0
        score += coverage * 40.0
        score += minOf(medicalSignals, 5) * 6.0
        if (trusted) score += 40.0
        if (host.endsWith(".edu") || host.endsWith(".ac.uk")) score += 10.0

        val cat = normalizeCategory(category)
        if (cat != "all") {
            val wanted = MODALITY_SIGNALS[cat].orEmpty()
            val hasWanted = wanted.any { signal ->
                if (signal.length <= 3) {
                    Regex("""\b${Regex.escape(signal)}\b""").containsMatchIn(text)
                } else {
                    text.contains(signal)
                }
            }
            if (hasWanted) {
                score += 35.0
            } else {
                // An explicitly different modality (e.g. an MRI picture under
                // the CT tab) is worse than no modality signal at all.
                val otherModality = MODALITY_SIGNALS
                    .filterKeys { it != cat && it != "anatomy" }
                    .values.flatten()
                    .any { it.length > 3 && text.contains(it) }
                score -= if (otherModality) 45.0 else 12.0
            }
        }

        val hints = contextHints(term, context)
        if (hints.regions.any { text.contains(it) }) score += 12.0
        if (image.alt.trim().equals(term.trim(), ignoreCase = true)) score -= 20.0
        if (minOf(image.width, image.height) >= 600) score += 6.0

        return Scored(
            image, score, coverage, medicalSignals, trusted,
            hardRejected = false, termMatched = coverage > 0.0 || synonymMatched
        )
    }

    /**
     * Keeps only medically-plausible results, best first. Tiers relax only
     * when the strict tier leaves too few pictures; hard rejects (commerce,
     * stock, social, non-human) are never relaxed.
     */
    fun filterAndRank(
        images: List<ImageSearchBackend.ImageResult>,
        term: String,
        category: String,
        context: String = "",
        limit: Int = 60
    ): List<ImageSearchBackend.ImageResult> {
        val scored = images
            .map { score(it, term, category, context) }
            .filter { !it.hardRejected }
            .sortedByDescending { it.score }

        // A trusted source alone is not enough: the term (or a synonym)
        // must actually appear in the result's title/caption/URL, otherwise
        // generic anatomy book covers and unrelated figures slip through.
        val strict = scored.filter {
            it.score >= 55.0 && it.termMatched &&
                (it.coverage >= 0.5 || it.trusted) &&
                (it.medicalSignals > 0 || it.trusted)
        }
        if (strict.size >= 8) return strict.take(limit).map { it.image }

        val medium = scored.filter {
            it.score >= 35.0 && it.termMatched &&
                (it.medicalSignals > 0 || it.trusted)
        }
        if (medium.size >= 6) return medium.take(limit).map { it.image }

        val relaxed = scored.filter {
            it.score >= 20.0 && it.termMatched &&
                (it.medicalSignals > 0 || it.trusted)
        }
        if (relaxed.isNotEmpty()) return relaxed.take(limit).map { it.image }

        // Last resort, only when everything above is empty (e.g. the strict
        // engines are unreachable and only a medical source answered with
        // captions that do not repeat the term): trusted medical sources
        // with real medical signals, or any term-matched result. Hard
        // rejects above still never appear.
        val lastResort = scored.filter {
            (it.trusted && it.medicalSignals >= 2 && it.score >= 35.0) ||
                (it.termMatched && it.score >= 15.0)
        }
        return lastResort.take(limit).map { it.image }
    }
}
