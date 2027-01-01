# Medora — Smart Medical Reader

**Read. Explore. Understand.**

An Android PDF medical study reader combining smooth hardware-backed 3D page-curl reading, multi-color highlighting, notes, translation, and an integrated multi-provider **Medical Lookup** side panel / bottom sheet.

> **Compatibility:** Preserves `applicationId` (`com.shelfcurl.pdf`), fixed signing keystore (`app/shelfcurl.keystore`), existing book library (`books.json`), highlights, notes, bookmarks, and the Classic Wooden Bookshelf layout toggle in Settings.

## Key Features
- **Uninterrupted Medical PDF Reader (`PageCurlPdfView` + `ReaderActivity`):** 3D page curl, pinch/double-tap zoom, long-press word selection with draggable handles, 4-color highlights, custom study notes, TTS speak, Google Translate overlay/fallback, and `ACTION_PROCESS_TEXT` integrations.
- **Clinical Grid & Classic Wooden Bookshelf (`BookshelfActivity`):** Modern Navy/Teal clinical grid by default (`useWoodenBookshelf = false`), switchable anytime in **Settings**.
- **Integrated Medical Lookup (`MedicalLookupPanelController`):**
  - Phone expandable modal bottom sheet & Tablet 380dp split-screen panel.
  - Triggers from text selection (`Lookup`, `Images`, `Research`) or the top **Manual Lookup** search button (supports scanned PDFs).
  - **Medora AI:** structured term explanation (definition, relations, appearance on endoscopy/imaging/histology, clinical importance, do-not-confuse) from the user's own gateway, optionally using the PDF sentence around the term.
  - **Medical-only Image Search:** the selected term is expanded with a medical modality (anatomy/endoscopy/CT/MRI/histology/surgery/cadaveric/X-ray/ultrasound), abbreviation/synonym expansion (`TM` = tympanic membrane, `OMC`, `CRS`, ...), and the region/modality inferred locally from the PDF context, then searched across NIH/NLM Open-i (PMC human figures), Wikimedia Commons, and the direct web engine (Bing, or Google via a user Serper/CSE/SerpApi key). Results are filtered (commerce/stock/social/non-human dropped) and ranked by term match, medical signals, and source trust, with the source shown on every tile.
  - **Fullscreen Image Viewer (`MedicalImageViewerActivity`):** Pinch/double-tap zoom, pan, 90° rotation, swipe gallery, full license/author attribution, local save/share.
  - **Offline Study History (`MedicalHistoryActivity`):** SQLite cache (`medora_lookup.db`), search history, saved terms/images/articles, Markdown citation export.

## Documentation Index
- [Project Audit](PROJECT_AUDIT.md)
- [Implementation Plan](IMPLEMENTATION_PLAN.md)
- [Architecture Overview](MEDORA_ARCHITECTURE.md)
- [Medical API Providers](MEDICAL_API_PROVIDERS.md)
- [Medical Lookup Specification](MEDICAL_LOOKUP_SPECIFICATION.md)
- [Privacy & Security](PRIVACY_AND_SECURITY.md)
- [Test Report](TEST_REPORT.md)
- [Changelog](CHANGELOG.md)

## Automated Build & Release (GitHub Actions)
Pushes to `main` automatically run `.github/workflows/build-apk.yml`:
1. Computes next `v<major>.<minor>.0` tag & `versionCode`.
2. Runs JUnit unit tests (`gradle testDebugUnitTest --stacktrace`).
3. Builds signed `app-release.apk` (`gradle assembleRelease`) with `app/shelfcurl.keystore` and R8 minification.
4. Publishes the APK to **GitHub Releases** (consumed directly by the built-in in-app `GitHubUpdateManager`).
