# Medora Architecture Overview

## 1. High-Level Package Structure

```text
com.shelfcurl.pdf
├── ShelfApplication.kt                 # App bootstrap: PdfBox resources & Coil (with SvgDecoder)
├── model/Models.kt                     # Library BookItem, HighlightItem, BookmarkItem, ReaderSettings
├── data/LibraryRepository.kt           # Flat-JSON user study store (books/highlights/bookmarks/settings)
├── pdf/PdfPageEngine.kt                # Android PdfRenderer + PdfBox-Android text extraction
├── update/                             # GitHub Releases auto-updater (GitHubUpdateManager, UpdateDialogHelper)
├── modules/MedoraModuleRegistry.kt     # Extension descriptors for future optional Medora modules
├── medical/
│   ├── MedicalLookupRepository.kt      # Coordinates normalization, cache, parallel providers, study saves
│   ├── MedicalLookupViewModel.kt       # StateFlow orchestration, Job cancellation, category & sort state
│   ├── model/MedicalModels.kt          # Definitions, Images, Articles, RelatedTerms, ProviderStatus, Settings
│   ├── cache/MedicalLookupDatabase.kt  # SQLiteOpenHelper (`medora_lookup.db`, 5 tables, 7-day cache TTL)
│   ├── network/MedicalHttpClient.kt    # HTTPS-only OkHttp transport, retries/backoff, XXE-safe XML, HTML sanitizer
│   ├── ocr/PdfOcrEngine.kt             # Non-disruptive OCR availability interface for scanned PDFs
│   ├── provider/
│   │   ├── MedicalSearchProvider.kt    # Uniform async provider interface + MedicalSearchRequest
│   │   ├── WikipediaProvider.kt        # MediaWiki REST v1 medical/anatomical definitions & summaries
│   │   ├── OpenINlmProvider.kt         # NIH NLM Open-i PMC clinical/endoscopic/radiological figures
│   │   ├── WikimediaCommonsProvider.kt # Wikimedia Commons anatomy/surgical/cadaveric media
│   │   ├── OpenverseProvider.kt        # Openverse openly licensed medical media
│   │   ├── EuropePmcProvider.kt        # Europe PMC abstracts, metadata, and reusable OA figure XML
│   │   ├── PubMedProvider.kt           # NCBI E-utilities ESearch + EFetch with 3 req/s rate limit
│   │   └── MedicalOntologyProvider.kt  # EMBL-EBI OLS4 (Uberon/FMA) + NCBI MeSH synonyms & IDs
│   └── search/
│       ├── QueryNormalizer.kt          # Line-break hyphens, ligatures, soft-hyphens, privacy word cap
│       ├── MedicalQueryExpander.kt     # Latin/English synonyms + non-silent abbreviation disambiguation
│       ├── HumanMedicalFilter.kt       # Non-human/animal exclusion + verified category tag classification
│       ├── DuplicateDetector.kt        # Image URL/title normalization + DOI/PMID/title article dedup
│       ├── RelevanceRanker.kt          # Exact term match, clinical/human weighting, open-access scoring
│       └── ResultAggregator.kt         # Combines progressive snapshots into ranked MedicalLookupResult
└── ui/
    ├── BookshelfActivity.kt            # Medora Clinical Grid (default) + Wooden Bookshelf mode + Drawer/Toolbar
    ├── BookshelfAdapter.kt             # Multi-viewType adapter (`VIEW_TYPE_MEDORA` / `VIEW_TYPE_WOOD`)
    ├── MedoraSettingsActivity.kt       # Appearance, Medical Lookup providers, image bandwidth, cache, About
    ├── ReaderActivity.kt               # PDF reader, selection action menu, phone BottomSheet / tablet Side Panel
    ├── PageCurlPdfView.kt              # 3D page curl, zoom/pan, word selection, highlights
    ├── lookup/
    │   ├── MedicalLookupPanelController.kt  # Unified 5-tab UI controller, filter chips, external search fallbacks
    │   ├── MedicalLookupBottomSheet.kt      # Phone expandable BottomSheetDialogFragment host
    │   └── MedicalHistoryActivity.kt        # Recent history, saved terms/images/articles, Markdown export
    └── viewer/
        ├── MedicalImageViewerActivity.kt    # Fullscreen gallery, metadata sheet, license attribution, save/share
        └── ZoomableImageView.kt             # Pinch-zoom, double-tap zoom, pan, 90° rotation View
```

## 2. Concurrency & Progressive Loading Flow
1. User selects text in `PageCurlPdfView` (or taps the top Lookup button in `ReaderActivity`).
2. `MedicalLookupViewModel.lookup(...)` cancels any active search `Job` (preventing stale race conditions on rapid taps) and collects `MedicalLookupRepository.lookupStream(...)`.
3. **Cache Stage:** Checks SQLite `lookup_cache` using normalized query + active category + language (7-day TTL). If valid cached content exists, immediately emits `isFromCache = true` (`ProviderStatus.CACHED`). Even when stale, retains it as offline fallback if network is unavailable.
4. **Parallel Fan-Out:** Enabled providers launch in parallel inside a `coroutineScope` guarded by a `Mutex`. As each provider finishes, `ResultAggregator.aggregate(...)` runs deduplication + relevance ranking and emits a progressive update on `StateFlow<MedicalLookupUiState>`.
5. **On-Demand Image Category Querying:** Switching category chips (`Anatomy`, `CT`, `MRI`, `Endoscopy`, `Histology`, `Cadaveric`, `Surgical`) triggers `selectCategory(...)` which re-queries `OpenINlmProvider`, `WikimediaCommonsProvider`, and `OpenverseProvider` with modality-specific parameters if no local hits match that modality.

## 3. SQLite Schema (`medora_lookup.db`, Version 1)
All tables live cleanly separated from user book JSON files:
1. `lookup_cache` (`cache_key` PK, `normalized_query`, `category`, `language`, `result_json`, `cached_at`)
2. `search_history` (`id` PK, `raw_query`, `normalized_query`, `book_id`, `page_index`, `searched_at`)
3. `saved_terms` (`normalized_term` PK, `title`, `summary`, `source_name`, `source_url`, `book_id`, `page_index`, `saved_at`)
4. `saved_images` (`image_id` PK, `title`, `caption`, `thumbnail_url`, `full_url`, `author`, `license`, `source_name`, `source_url`, `saved_at`)
5. `saved_articles` (`article_id` PK, `title`, `authors`, `journal`, `year`, `pmid`, `doi`, `abstract_text`, `is_open_access`, `source_url`, `saved_at`)

## 4. Responsive Reader Presentation
- **Phones (`sw < 600dp`):** Modal `MedicalLookupBottomSheet` (`BottomSheetDialogFragment`) sliding over `ReaderActivity` while preserving exact scroll/page state underneath.
- **Tablets (`sw >= 600dp`):** Docked 380dp right-hand side panel inside `activity_reader.xml` (`medicalSidePanelContainer`), allowing simultaneous PDF reading and medical exploration side by side.

## 5. Future Expansion (`MedoraModuleRegistry`)
`MedoraModuleRegistry` exposes lightweight `MedoraFeatureModule` metadata descriptors for upcoming modules (`Medora Anatomy`, `Medora Clinical Atlas`, `Medora Surgical Atlas`, `Medora Flashcards`, `Medora AI`, and `Medora 3D Anatomy` referencing BodyParts3D / CC BY-SA 2.1 JP) without imposing compile-time or runtime bloat on the core reader.
