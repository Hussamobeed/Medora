package com.shelfcurl.pdf.medical.search

import com.shelfcurl.pdf.medical.model.ImageCategory

/**
 * Filters out non-human / veterinary / unrelated media and builds targeted
 * human-medical search queries per image category.
 */
object HumanMedicalFilter {

    private val NON_HUMAN_REGEX = Regex(
        """\b(?:animal|animals|veterinary|equine|horse|horses|pony|canine(?! (?:tooth|teeth))|dog|dogs|puppy|feline|cat|cats|kitten|bovine|cow|cows|cattle|calf|porcine|pig|pigs|swine|hog|ovine|sheep|lamb|goat|goats|murine|mouse|mice|rat|rats|rodent|rodents|hamster|guinea pig|rabbit|rabbits|monkey|macaque|primate|chimp|chimpanzee|gorilla|ape|bird|birds|avian|pigeon|chicken|hen|duck|eagle|owl|parrot|reptile|snake|lizard|turtle|tortoise|frog|toad|amphibian|fish|fishes|zebrafish|chinchilla|chinchillas|gerbil|gerbils|teleost|shark|salmon|trout|insect|insects|beetle|butterfly|bee|ant|mosquito|spider|whale|dolphin|cetacean|bat|bats|fossil|fossils|dinosaur|zoology|zoological|mammal|mammals|wildlife|pet|pets|botany|botanical|plant|plants|flower|flowers|tree|trees|leaf|leaves|fungus|fungi|mushroom|plumbing|bicycle|guitar|church|cathedral|building|architecture|logo|flag|coat of arms|map of|automobile|car|truck|locomotive)\b""",
        RegexOption.IGNORE_CASE
    )

    private val HUMAN_MEDICAL_SIGNAL_REGEX = Regex(
        """\b(?:human|homo sapiens|anatomy|anatomical|medical|medicine|clinical|surgery|surgical|pathology|pathological|histology|histological|radiology|radiograph|ct|mri|endoscop\w*|otoscop\w*|auditory|exostos\w*|cadaver\w*|dissection|prosection|gray'?s|sobotta|netter|ent|otology|rhinology|laryngology|neuro\w*|cardiac|vascular|renal|hepatic|pulmonary|nerve|artery|vein|eardrum|pharyngotympanic|ostiomeatal|osteomeatal|turbinate|glottis|tonsil|tonsils|organ|tissue|bone|skull|cranium|temporal|tympanic|tympani|epitympanum|cochleariform(?:is)?|cochlea\w*|ossicle|incus|malleus|stapes|ear|nose|nasal|sinus|larynx|pharynx|trachea|brain|heart|lung|liver|kidney|plexus|valve|recess|membrane|cartilage|mucosa|epithelium|specimen|biopsy|intraoperative|operative|patient)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isNonHumanContent(text: String): Boolean {
        if (text.isBlank()) return false
        return NON_HUMAN_REGEX.containsMatchIn(text)
    }

    fun hasHumanMedicalSignal(text: String): Boolean {
        if (text.isBlank()) return false
        return HUMAN_MEDICAL_SIGNAL_REGEX.containsMatchIn(text)
    }

    fun buildCategoryQuery(term: String, category: ImageCategory): String {
        val clean = term.trim()
        if (clean.isBlank()) return ""
        return when (category) {
            ImageCategory.ALL -> clean
            ImageCategory.ANATOMY -> "$clean anatomy"
            ImageCategory.CADAVERIC -> "$clean dissection"
            ImageCategory.CT -> "$clean CT"
            ImageCategory.MRI -> "$clean MRI"
            ImageCategory.HISTOLOGY -> "$clean histology"
            ImageCategory.ENDOSCOPY -> "$clean endoscopy"
            ImageCategory.SURGICAL -> "$clean surgery"
            else -> "$clean ${category.label}"
        }
    }
}
