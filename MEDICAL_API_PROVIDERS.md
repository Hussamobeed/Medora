# Medical API Providers Specification

All integrated medical knowledge providers use **official, documented, free HTTPS endpoints** without embedded client secrets or unauthorized scraping.

## 1. Provider Inventory

| Provider | Class | Endpoint Base URL | Auth Required | Default Timeout | Rate Limit / Attribution Rules |
|---|---|---|---|---|---|
| **Wikipedia** | `WikipediaProvider` | `https://{lang}.wikipedia.org/w/rest.php/v1/` & `/api/rest_v1/page/summary/` | No | `10s` | Standard MediaWiki User-Agent (`MedoraSmartMedicalReader/{version}`); mandatory link attribution + informational disclaimer (not clinical guidance). |
| **NIH / NLM Open-i** | `OpenINlmProvider` | `https://openi.nlm.nih.gov/api/search` | No | `12s` | Public NLM biomedical figure archive (PubMed Central OA subset); retains article PMC URL, author, journal, and `ccLicense` attribution. |
| **Wikimedia Commons** | `WikimediaCommonsProvider` | `https://commons.wikimedia.org/w/api.php` | No | `11s` | Action API `generator=search&gsrnamespace=6`; extracts `Artist`, `LicenseShortName`, `ImageDescription`, `Categories`, `descriptionurl`. |
| **Openverse** | `OpenverseProvider` | `https://api.openverse.org/v1/images/` | No (anonymous mode) | `11s` | Honors HTTP `429` with `ProviderStatus.RATE_LIMITED`; displays `creator`, `license + license_version`, `source`, and `foreign_landing_url`. |
| **Europe PMC** | `EuropePmcProvider` | `https://www.ebi.ac.uk/europepmc/webservices/rest/` & `https://europepmc.org/articles/{PMCID}` | No | `14s` (`core`) / `10s` (`lite` fallback) | Extracts DOI, PMID, PMCID, abstracts. Full-text XML figure extraction only runs when `isOpenAccess == true` **and** `isReusableLicense()` confirms an explicit Creative Commons / CC0 / Public Domain license. |
| **PubMed (NCBI)** | `PubMedProvider` | `https://eutils.ncbi.nlm.nih.gov/entrez/eutils/` | No | `11s` / `12s` | Enforces client-side `Mutex` throttle (`>= 360 ms` minimum spacing, `<= 3 requests/sec` unauthenticated limit) + `&tool=MedoraSmartMedicalReader`. |
| **Medical Ontologies** | `MedicalOntologyProvider` | `https://www.ebi.ac.uk/ols4/api/search` & `https://eutils.ncbi.nlm.nih.gov/entrez/eutils/` (`db=mesh`) | No | `10s` | Retrieves `FMA` (Foundational Model of Anatomy) and `UBERON` identifiers + NCBI MeSH descriptors/synonyms. |

## 2. Human-Clinical Filtering & Non-Human Exclusion
- **Open-i MeSH Gate (`OpenINlmProvider`):** Rejects results tagged with animal MeSH subjects (`rats`, `mice`, `dogs`, `cats`, `swine`, `rabbits`, `horses`, `cattle`, `sheep`, `zebrafish`, `guinea pigs`, `monkeys`, etc.) unless `Humans` is explicitly present.
- **`HumanMedicalFilter`:** Filters obvious zoological/non-medical hits across Wikimedia Commons & Openverse while requiring medical/clinical/anatomical evidence on broad searches.
- **Strict Verified Metadata Categorization:** `ImageCategory` labels (`ANATOMY`, `CADAVERIC`, `CT`, `MRI`, `HISTOLOGY`, `ENDOSCOPY`, `SURGICAL`) are derived from structured Open-i modality codes (`c`/`ct`, `m`/`mr`, `mc`, `g`/`d`, `ph`/`mp`) and verified title/caption/MeSH/Commons metadata rather than guesswork.

## 3. External Web Search Fallbacks (Explicit User Tap Only)
Because free openly licensed clinical repositories may lack rare or highly specialized plates (e.g., niche otologic endoscopy findings), the Images tab includes explicit outbound action chips:
- **Google Images ↗**: `https://www.google.com/search?tbm=isch&q=...`
- **Bing Medical ↗**: `https://www.bing.com/images/search?q=...`
These open via `Intent.ACTION_VIEW` in the system browser **only when tapped by the user**; no automatic scraping occurs.

## 4. Regional Accessibility Notes (e.g., Mainland China)
- Domains such as `wikipedia.org`, `commons.wikimedia.org`, and `google.com` may be unreachable or blocked on networks in mainland China.
- Scientific and ontology endpoints (`www.ebi.ac.uk`, `eutils.ncbi.nlm.nih.gov`, `openi.nlm.nih.gov`) operate independently with separate timeouts so a failure or timeout on one provider (`UNAVAILABLE` / `ERROR`) never delays or suppresses healthy results from other providers.
- Users can disable unreachable providers individually in **Medora Settings** (`MedoraSettingsActivity`) or rely on local SQLite cached results offline.
