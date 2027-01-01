# Changelog

All notable changes for **Medora – Smart Medical Reader** (preserving `com.shelfcurl.pdf` compatibility).

## [v1.20.0] — Fix empty image results (cerebellopontine angle)
- v1.19 could show an empty grid when its engines were unreachable from the reader's network (Wikimedia/Bing from mainland China without a VPN) even though medical images exist. Auto mode now also searches Baidu Images (China-accessible) with operator-free medical queries, Bing CN with a markup-variant parser, and Wikipedia article lead images, all in parallel with NIH Open-i and Wikimedia Commons.
- Broadening ladder: if strict queries leave fewer than 6 images, retry with simplified phrasings on both web engines plus Openverse; last-resort tier shows trusted medical-source results instead of an empty grid (hard rejects still never appear).
- Hyphen/compound-insensitive term matching ("cerebello-pontine" matches "cerebellopontine"), shorter negative terms without site: operators, and per-source raw counts in the empty-state message for diagnosis.

## [v1.19.0] — Medical-only image search restored on the direct engine
- The v1.18 direct Images-Only Search sent the bare selected term to a general image engine, so ambiguous terms (concha, sinus, polyp...) returned unrelated pictures. Every search is now expanded with a medical modality (anatomy/endoscopy/radiology/histology/surgery), abbreviation/synonym expansion (TM = tympanic membrane), negative terms/sites, and the anatomical region inferred locally from the PDF sentence around the term.
- Auto mode merges the direct web search (Bing, or Google via a user key) with NIH Open-i human biomedical figures and Wikimedia Commons, then filters and ranks as one set: commerce/stock/social/wallpaper and non-human results are dropped, trusted medical sources rank first, and each tile/lightbox shows its source and caption.
- The PDF context also picks the starting category (a sentence describing an endoscopic view opens Endoscopy; a CT sentence opens CT), without sending the excerpt to image providers.
- Medora AI explanations are structured for study: what it is, where/relations, what it looks like (endoscopy, imaging, histology), clinical importance, do-not-confuse, and a memory hook, with medical terms kept in English.

## [v1.9.0] — Phase 6: Final Validation, ProGuard Hardening & Documentation
- Hardened `app/proguard-rules.pro` for release R8 minification (`com.shelfcurl.pdf.medical.model.**`, `com.shelfcurl.pdf.medical.cache.**`, `com.shelfcurl.pdf.modules.**`, Gson `@SerializedName`, OkHttp/Okio/Coil/SVG `-dontwarn` rules).
- Added `FailureScenariosTest.kt` covering non-HTTPS rejection, broken/insecure image URLs, HTTP 429/500/403/timeout graceful partial aggregation, empty/malformed responses across all 7 providers, and multi-candidate abbreviation checks.
- Delivered all 9 architecture, API, security, specification, testing, and changelog documentation artifacts.

## [v1.8.0] — NIH/NLM Open-i & Clinical Image Discovery Fixes
- Added `OpenINlmProvider` (`https://openi.nlm.nih.gov/api/search`) querying PubMed Central human clinical/endoscopic/CT/MRI/histology figures with MeSH animal-only exclusion.
- Added `ProviderId.OPEN_I_NLM` toggle in `MedoraSettingsActivity` and updated `MedicalLookupRepository` & `ProviderParsersTest`.
- Added explicit user-tapped **Google Images ↗** and **Bing Medical ↗** fallback chips on the Images tab for rare pathology plates.
- Relaxed overly strict `HumanMedicalFilter.buildCategoryQuery` boolean AND filters that dropped valid clinical results.

## [v1.7.0] — Phase 5: Study Workflow, Settings, History & Human-Clinical Filtering
- Added `HumanMedicalFilter` to block veterinary/animal anatomy and require medical/anatomical evidence.
- Added on-demand image category re-querying (`Anatomy`, `Cadaveric`, `CT`, `MRI`, `Histology`, `Endoscopy`, `Surgical`) with live counts.
- Added `MedicalHistoryActivity` (recent history, saved terms/images/articles, Markdown reference export).
- Added `MedoraSettingsActivity` (library layout switch, per-provider toggles, image resolution/Wi-Fi limits, cache limit, clear history/cache, About).
- Added `MedoraModuleRegistry` defining clean interfaces for future optional Medora modules.

## [v1.6.0] — Phase 4: Medical Search Intelligence
- Added `MedicalOntologyProvider` (EMBL-EBI OLS4 `fma,uberon` + NCBI `mesh`).
- Added `MedicalQueryExpander` (bidirectional Latin/English anatomical synonym expansion + non-silent multi-candidate abbreviation disambiguation).
- Added `DuplicateDetector`, `RelevanceRanker`, and `ResultAggregator`, plus clickable Related Terms lookup chaining.

## [v1.5.0] — Phase 3: Openverse, Europe PMC, PubMed & Fullscreen Image Viewer
- Added `OpenverseProvider`, `EuropePmcProvider` (with reusable-license gate for OA figure extraction), and `PubMedProvider` (`<= 3 req/sec` Mutex throttle).
- Added `ZoomableImageView` and `MedicalImageViewerActivity` (pinch/double-tap zoom, pan, 90° rotation, gallery swipe, license/attribution, save/share).
- Wired Clinical and Research tabs with Open Access badges, PMID/DOI chips, and Relevance/Newest sorting.

## [v1.4.0] — Phase 2: Medical Lookup MVP & Card Layout Fix
- Fixed book cover/title clipping in `item_book_medora.xml` and `item_book_shelf.xml`.
- Added `QueryNormalizer`, `PdfOcrEngine`, HTTPS-only + XXE-safe `MedicalHttpClient`, SQLite `MedicalLookupDatabase` (5 tables), `WikipediaProvider`, `WikimediaCommonsProvider`, `MedicalLookupRepository`, `MedicalLookupViewModel`.
- Integrated Phone BottomSheet / Tablet 380dp Split Panel into `ReaderActivity` with `Lookup`, `Images`, `Research`, top manual lookup button, and save-definition-to-note.

## [v1.3.0] — Phase 0 & 1: Medora Rebranding & Clinical Grid
- Rebranded user-facing UI to **Medora – Smart Medical Reader** (*"Read. Explore. Understand."*) with Navy `#10243D` / Teal `#14B8A6` / Cyan `#38BDF8` palette (Light & Dark modes).
- Added adaptive & monochrome Medora launcher icons (`ic_medora_bg/fg/mono`) and `Theme.Medora.Splash`.
- Defaulted library to Medora Clinical Grid with Settings toggle back to Classic Wooden Bookshelf.
- Preserved `com.shelfcurl.pdf` package ID, keystore, bookmarks, highlights, notes, and auto-releasing CI.
