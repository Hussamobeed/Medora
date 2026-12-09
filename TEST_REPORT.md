# Test & Quality Assurance Report — Medora

## 1. Test Environment Scope & Honest Disclosure
- **Automated JVM Unit Tests & Release Build Verification (CI):** Executed automatically in GitHub Actions (`ubuntu-latest`, Temurin JDK 17, Gradle 8.7) on every push to `main` via:
  - `gradle testDebugUnitTest --stacktrace` (`Run Unit Tests` step in `.github/workflows/build-apk.yml`)
  - `gradle assembleRelease` (`Build Signed Release APK` step in `.github/workflows/build-apk.yml`)
- **Local Host Limitations:** The local Windows workstation has JDK 11 only (no Android SDK, Gradle distribution cache, or Android Emulator), so Gradle unit tests and instrumentation tests cannot execute offline on the local machine and rely on GitHub Actions CI verification.
- **Instrumentation & Physical Device UI Tests:** Android `androidTest` instrumentation suites and automated UI Espresso tests have **not** been executed in CI (no emulator step in `.github/workflows/build-apk.yml`). Manual on-device clinical/reading verification is performed by the project owner via auto-published release APKs.

## 2. Automated JUnit Test Inventory (`app/src/test/java/com/shelfcurl/pdf/`)

| Test Class | Verified Test Methods | Focus Area |
|---|---|---|
| `update/VersionCompareTest.kt` | `comparesMultiDigitSegmentsNumerically`, `handlesDifferentSegmentLengths` | SemVer/numeric release comparison (`3.10 > 3.3`, tag prefix stripping) |
| `medical/QueryNormalizerTest.kt` | `normalizesHyphenatedLineBreaksAndLigatures`, `stripsFigurePrefixAndBoundingPunctuation`, `capsOverlyLongSelectionsForPrivacy` | PDF text artifact cleanup & 12-word/120-char privacy cap |
| `medical/ProviderParsersTest.kt` | `parsesWikipediaSearchAndSummary`, `parsesWikimediaCommonsAndFiltersNonImages`, `parsesOpenverseImagesAndAttribution`, `parsesEuropePmcAndRespectsReusableLicenseForFigures`, `parsesPubMedEsearchAndEfetchXml`, `parsesOpenINlmAndRejectsAnimalOnlyResults`, `rejectsXxeDoctypeInXmlParser`, `sanitizesHtmlSafely`, `handlesMalformedInputsGracefully` | Official API payload parsing across 6 content providers + XXE/HTML safety + animal MeSH exclusion |
| `medical/MedicalSearchIntelligenceTest.kt` | `expandsLatinAndEnglishAnatomicalSynonyms`, `disambiguatesAmbiguousMedicalAbbreviationsWithoutGuessing`, `parsesOls4UberonAndMeshOntologyFixtures`, `deduplicatesArticlesAndImagesKeepingRicherRecords`, `ranksExactAnatomicalDefinitionsAndOpenAccessHigher`, `normalizesRepresentativeMedicalSpecialtyTerms`, `filtersOutAnimalAndUnrelatedImagesAndClassifiesHumanCategories` | Synonym expansion, OLS4/MeSH ontology parsing, deduplication, relevance ranking, human-only category classification, and normalization across all 16 representative specialty terms (`Processus cochleariformis` through `Hepatic portal vein`) |
| `medical/FailureScenariosTest.kt` | `rejectsNonHttpsEndpointRequestsBeforeNetworkIo`, `rejectsNonHttpsAndBrokenImageUrlsAcrossImageProviders`, `handlesEmptyAndMalformedPayloadsAcrossAllSevenProvidersWithoutCrashing`, `degradesGracefullyWhenSomeProvidersReturn429Or500OrOfflineErrors`, `normalizesEmptyAndPunctuationOnlyInputsToBlankAndDisambiguatesMultiMeaningCodes` | Non-HTTPS rejection, broken image URLs, HTTP 429/500/403/timeout partial degradation, malformed JSON/XML across all 7 providers, empty selections, multi-candidate abbreviations |

## 3. Historical CI & Live Probe Observations
- Releases `v1.3.0`, `v1.4.0`, `v1.5.0`, `v1.6.0`, `v1.7.0`, and `v1.8.0` completed cleanly through GitHub Actions (`Run Unit Tests` -> `Build Signed Release APK` -> `Publish GitHub Release`), confirming green execution of unit tests and R8/ProGuard release APK compilation prior to Phase 6.
- Phase 6 adds `FailureScenariosTest.kt`, hardened `app/proguard-rules.pro` keep/dontwarn rules, and documentation updates, targeting CI verification on release **`v1.9.0`**.
- **Not Automated / Manual Checklists Pending Physical Device:** Live end-to-end rendering of `PageCurlPdfView` + Split Panel tablet mode + pinch-zoom in `MedicalImageViewerActivity` + mainland China network toggle testing on physical hardware.
