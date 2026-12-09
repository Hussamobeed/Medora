# Project Audit — ShelfCurlPDF to Medora

## 1. Existing Architecture Summary
- **Project Type:** Single-module Android Kotlin application (`:app`) using ViewBinding and XML layouts.
- **Build Configuration:** AGP `8.5.2`, Kotlin `1.9.24`, Java `17`, Gradle `8.7` (CI), `minSdk = 24`, `targetSdk = 34`, `compileSdk = 34`.
- **Preserved Identifiers:** `applicationId = "com.shelfcurl.pdf"`, `namespace = "com.shelfcurl.pdf"`, `FileProvider` authority `${applicationId}.fileprovider`, fixed signing keystore `app/shelfcurl.keystore`.

## 2. Core Components Inspected
- `ShelfApplication`: Initializes `PDFBoxResourceLoader` and Coil/Theme startup hooks.
- `PdfPageEngine`: Uses `android.graphics.pdf.PdfRenderer` (6-bitmap LRU cache) + `PdfBox-Android` (`2.0.27.0`) word bounding-box extraction (12-page LRU cache).
- `PageCurlPdfView`: Geometric 3D paper page-curl with dual-page pre-caching, pinch/double-tap zoom, pan, long-press word selection, draggable handles, and highlight overlays.
- `ReaderActivity`: Floating text selection toolbar (`Copy`, 4-color `Highlight`, `Note`, `Translate`, `Share`, `More` with TTS & `ACTION_PROCESS_TEXT`), bookmarking, and page navigation.
- `LibraryRepository`: Flat JSON persistence (`books.json`, `highlights.json`, `bookmarks.json`, `settings.json`) in `context.filesDir` via `Gson`.
- `GitHubUpdateManager` & `UpdateDialogHelper`: GitHub Releases in-app updater with HTTPS host allowlist and `FileProvider`.

## 3. Identified Limitations & Technical Debt
1. **No ViewModel / Reactive State:** Activities directly coordinate async IO; adding 5 medical APIs requires `ViewModel` + `StateFlow` + `SupervisorJob`.
2. **No Offline Cache DB:** Flat JSON files are suitable for small user annotations but unsuitable for multi-provider search caching and history; Room SQLite will be added separately without touching existing JSON files.
3. **No Image Loader / SVG Decoder:** Wikimedia Commons anatomical diagrams often use `.svg`; Coil + `coil-svg` is required for memory-safe decoding.
4. **Scanned PDF Pages:** `PdfPageEngine` relies on embedded PDF text streams; a modular `PdfOcrEngine` hook is needed so image-only PDFs can still trigger manual Medical Lookup.
5. **Regional Network Constraints (Mainland China):** Wikipedia/Wikimedia/GitHub/Google domains may be blocked; Europe PMC and PubMed are accessible with higher latency. Independent per-provider timeouts, offline caching, and provider toggles are mandatory.
