# Medora — Smart Medical Reader Implementation Plan

## Vision
**Medora – Smart Medical Reader** (*"Read. Explore. Understand."*) transforms the PDF reader into an uninterrupted medical study platform while preserving 100% compatibility with existing user books, highlights, notes, bookmarks, and signing keys.

## Phases
- **Phase 0 & 1 — Audit & Medora Rebranding:** Adaptive/monochrome icons, splash screen, Navy/Teal/Cyan Material 3 identity, default Medora Clinical Grid with Wooden Bookshelf toggle, About dialog, and baseline `PROJECT_AUDIT.md`.
- **Phase 2 — Medical Lookup MVP:** `QueryNormalizer`, `MedicalHttpClient`, `Room` cache/history DB, `WikipediaProvider`, `WikimediaCommonsProvider`, `MedicalLookupPanelController` (Phone BottomSheet / Tablet Side Panel), and `ReaderActivity` selection toolbar integration.
- **Phase 3 — Extended Providers & Image Viewer:** `OpenverseProvider`, `EuropePmcProvider` (with license-checked OA figure extraction), `PubMedProvider` (3 req/s rate limiter + XXE-safe XML), `MedicalImageViewerActivity` (zoom/pan/rotate/swipe/attribution), and Clinical/Research tabs.
- **Phase 4 — Medical Search Intelligence:** `MedicalOntologyProvider` (EMBL-EBI OLS4 Uberon/FMA + NCBI MeSH), `MedicalQueryExpander`, abbreviation disambiguation chips, `DuplicateDetector`, `RelevanceRanker`, and Related Terms chaining.
- **Phase 5 — Study Workflow & Settings:** Save definitions/references to PDF notes, `MedicalHistoryActivity` (saved terms/images/articles + export), dedicated `MedoraSettingsActivity`, and `MedoraModuleRegistry` for future modules.
- **Phase 6 — Final Validation & Deliverables:** Comprehensive JUnit test suite, ProGuard audit, security/privacy review, and all 9 documentation deliverables.
