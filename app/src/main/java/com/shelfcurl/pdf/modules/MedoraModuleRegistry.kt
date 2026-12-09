package com.shelfcurl.pdf.modules

/**
 * Lightweight extension contract preparing Medora for future optional modules
 * without adding runtime overhead or delaying core Medical Lookup.
 */
interface MedoraFeatureModule {
    val id: String
    val displayName: String
    val description: String
    val isEnabled: Boolean
}

data class PlannedModuleDescriptor(
    override val id: String,
    override val displayName: String,
    override val description: String,
    override val isEnabled: Boolean = false,
    val licenseNotes: String = ""
) : MedoraFeatureModule

object MedoraModuleRegistry {
    val plannedModules: List<PlannedModuleDescriptor> = listOf(
        PlannedModuleDescriptor("anatomy", "Medora Anatomy", "Interactive regional anatomy reference"),
        PlannedModuleDescriptor("clinical_atlas", "Medora Clinical Atlas", "Curated clinical presentation plates"),
        PlannedModuleDescriptor("surgical_atlas", "Medora Surgical Atlas", "Stepwise operative landmarks"),
        PlannedModuleDescriptor("research", "Medora Research", "Extended systematic review & guideline feeds", isEnabled = true),
        PlannedModuleDescriptor("translate", "Medora Translate", "Bilingual medical terminology support", isEnabled = true),
        PlannedModuleDescriptor("notes", "Medora Notes", "PDF-linked study annotations & citations", isEnabled = true),
        PlannedModuleDescriptor("flashcards", "Medora Flashcards", "Spaced repetition deck export"),
        PlannedModuleDescriptor("library", "Medora Library", "Clinical & textbook PDF workspace", isEnabled = true),
        PlannedModuleDescriptor("ai", "Medora AI", "Optional future context-aware study assistant"),
        PlannedModuleDescriptor(
            id = "anatomy_3d",
            displayName = "Medora 3D Anatomy",
            description = "Interactive 3D anatomical structure isolation, rotation, and zoom",
            licenseNotes = "Planned dataset candidate: BodyParts3D (DBCLS, CC BY-SA 2.1 JP) with mandatory attribution"
        )
    )
}
