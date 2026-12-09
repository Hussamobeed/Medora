# Medora — Smart Medical Reader Implementation Plan

## Vision
**Medora – Smart Medical Reader** (*"Read. Explore. Understand."*) transforms the existing Android PDF reader into a clinical & academic medical reading platform while preserving 100% compatibility with user documents, highlights, notes, bookmarks, signing keystore, and in-app updates.

## Execution Summary Across All Phases

| Phase | Scope | Release Tag | Status |
|---|---|---|---|
| **Phase 0 & 1** | Architecture audit, Medora visual identity (Navy `#10243D` / Teal `#14B8A6` / Cyan `#38BDF8`), adaptive + monochrome launcher icon, splash screen, default Medora Clinical Grid + Wooden Bookshelf toggle, CI auto-versioning | `v1.3.0` | Completed |
| **Phase 2** | Library card text-clipping fix (`item_book_medora.xml`, `item_book_shelf.xml`), `QueryNormalizer`, `MedicalHttpClient`, `MedicalLookupDatabase` (5 SQLite tables), `WikipediaProvider`, `WikimediaCommonsProvider`, `MedicalLookupPanelController` (Phone BottomSheet + Tablet 380dp Split Panel), `ReaderActivity` selection bar + top manual lookup | `v1.4.0` | Completed |
| **Phase 3** | `OpenverseProvider`, `EuropePmcProvider` (with strict CC license gate for OA figure XML extraction), `PubMedProvider` (ESearch/EFetch + 3 req/s rate limiter), `ZoomableImageView`, `MedicalImageViewerActivity` (pinch/double-tap zoom, pan, 90° rotate, swipe gallery, license/attribution, save/share), Clinical & Research tabs | `v1.5.0` | Completed |
| **Phase 4** | `MedicalOntologyProvider` (EMBL-EBI OLS4 Uberon/FMA + NCBI MeSH), `MedicalQueryExpander` (Latin/English anatomical synonyms + multi-candidate abbreviation disambiguation), `DuplicateDetector`, `RelevanceRanker`, `ResultAggregator`, Related Terms clickable lookup chain | `v1.6.0` | Completed |
| **Phase 5** | Study workflow integration (save definitions to PDF annotation notes, `MedicalHistoryActivity` saved terms/images/articles + Markdown export, `MedoraSettingsActivity`, `MedoraModuleRegistry` for future modules), `HumanMedicalFilter`, on-demand image category querying (`CT`, `MRI`, `Endoscopy`, `Histology`, `Cadaveric`, `Surgical`, `Anatomy`) | `v1.7.0` | Completed |
| **Image Quality Upgrade** | Added `OpenINlmProvider` (NIH/NLM Open-i PMC clinical/endoscopic/CT/MRI/histology image database with MeSH animal-only exclusion), relaxed category query fallbacks, Google Images & Bing Medical browser fallback actions | `v1.8.0` | Completed |
| **Phase 6** | R8/ProGuard keep rules, `FailureScenariosTest` unit suite, security/privacy review, and all 9 documentation deliverables | `v1.9.0` (target) | Completed |

## Preserved Compatibility Guarantees
- `applicationId`: `com.shelfcurl.pdf` (unchanged — seamless updates over all prior installations)
- Keystore: `app/shelfcurl.keystore` (v1/v2/v3 signatures enabled)
- Existing user JSON data: zero migration or deletion of `books.json`, `highlights.json`, `bookmarks.json`, `settings.json`
- UI Architecture: Kotlin + XML + ViewBinding (zero Compose rewrite)
