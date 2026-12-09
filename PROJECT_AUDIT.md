# Project Audit — ShelfCurlPDF to Medora

## 1. Existing Architecture Summary
- **Project Type:** Single-module Android Kotlin application (`:app`) using ViewBinding and XML layouts.
- **Build & Toolchain Configuration:** AGP `8.5.2`, Kotlin `1.9.24`, Java `17`, Gradle `8.7` (CI), `minSdk = 24`, `targetSdk = 34`, `compileSdk = 34`.
- **Preserved Identifiers & Persistence:**
  - `applicationId = "com.shelfcurl.pdf"`
  - `namespace = "com.shelfcurl.pdf"`
  - `FileProvider` authority: `${applicationId}.fileprovider`
  - Fixed release signing keystore: `app/shelfcurl.keystore`
  - User library & annotation files (`books.json`, `highlights.json`, `bookmarks.json`, `settings.json`) stored in `context.filesDir`.

## 2. Core Components Preserved
- `ShelfApplication` (`app/src/main/java/com/shelfcurl/pdf/ShelfApplication.kt`): Initializes `PDFBoxResourceLoader` and global Coil `ImageLoader` (with `SvgDecoder` and strict cache/timeout bounds).
- `PdfPageEngine` (`app/src/main/java/com/shelfcurl/pdf/pdf/PdfPageEngine.kt`): Hybrid `android.graphics.pdf.PdfRenderer` bitmap renderer (LRU cached) + `PdfBox-Android` (`2.0.27.0`) word bounding-box extractor (LRU cached).
- `PageCurlPdfView` (`app/src/main/java/com/shelfcurl/pdf/ui/PageCurlPdfView.kt`): Hardware-backed 3D page-curl animation, pinch/double-tap zoom, pan, long-press word selection, draggable handles, and highlight overlays.
- `ReaderActivity` (`app/src/main/java/com/shelfcurl/pdf/ui/ReaderActivity.kt`): Floating text selection bar (`Copy`, 4-color `Highlight`, `Note`, `Lookup`, `Images`, `Research`, `Translate`, `Share`, `More` with TTS & `ACTION_PROCESS_TEXT`), bookmarking, and page navigation.
- `LibraryRepository` (`app/src/main/java/com/shelfcurl/pdf/data/LibraryRepository.kt`): Preserves all existing books, reading progress, highlights, bookmarks, and library layout mode preference (`useWoodenBookshelf = false` default for Medora Clinical Grid, toggleable back to Classic Wooden Bookshelf).
- `GitHubUpdateManager` & `UpdateDialogHelper`: GitHub Releases in-app updater using explicit HTTPS endpoint checks and `FileProvider` APK installation.

## 3. Dependencies Integrated for Medora
- `androidx.core:core-splashscreen:1.0.1` — Branded Medora launch splash screen (`Theme.Medora.Splash`).
- `androidx.activity:activity-ktx:1.9.2`, `androidx.fragment:fragment-ktx:1.8.3`, `androidx.lifecycle:lifecycle-runtime-ktx:2.8.4`, `androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.4` — Structured coroutine lifecycle & `StateFlow` UI management.
- `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1` — Non-blocking parallel medical provider queries.
- `com.squareup.okhttp3:okhttp:4.12.0` — HTTPS transport, timeouts, retry/backoff control.
- `io.coil-kt:coil:2.7.0` & `io.coil-kt:coil-svg:2.7.0` — Memory-safe bitmap + anatomical SVG image loading.
- Test dependencies: `junit:4.13.2`, `com.squareup.okhttp3:mockwebserver:4.12.0`, `org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1`, `org.json:json:20240303`.

## 4. Technical Decisions & Risk Mitigations
1. **Zero-Codegen SQLite Cache (`MedicalLookupDatabase`):** Instead of adding KSP/Room annotation processors that increased CI build fragility, offline caching and study history were built directly over Android's `SQLiteOpenHelper` (`medora_lookup.db`) using 5 relational tables alongside legacy JSON storage.
2. **Gson Over `org.json` in Core Parsers:** All JSON parsers use `com.google.gson.JsonParser` so both Android runtime and JVM unit tests (`testDebugUnitTest`) avoid Android stub `JSONObject` collisions.
3. **Human-Clinical Content Filtering & Multi-Provider Fallback:** General media engines (`Wikimedia Commons`, `Openverse`) often return veterinary anatomy, zoological specimens, or non-clinical assets. `OpenINlmProvider` (`https://openi.nlm.nih.gov/api/search`, PMC biomedical corpus) + `HumanMedicalFilter` ensure clinically relevant, human medical diagrams, CT/MRI/histology/endoscopy plates, plus optional external **Google Images** / **Bing Medical** browser fallbacks.
4. **Mainland China / Restricted Network Resilience:** Every provider uses independent timeouts, cancellation, SQLite cached fallback, user toggles in `MedoraSettingsActivity`, and graceful degradation so unreachable domains (e.g., Wikipedia/Wikimedia) never block accessible scientific providers (Europe PMC, PubMed, OLS4).
5. **Scanned PDF Pages:** Added `PdfOcrEngine` stub/hook plus a permanent top toolbar **Lookup** (`action_manual_lookup`) action so scanned image-only PDFs can still invoke Medical Lookup manually without altering `PdfPageEngine`.
