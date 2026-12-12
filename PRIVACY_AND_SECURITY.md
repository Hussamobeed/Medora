# Privacy and Security Architecture — Medora

## 1. Privacy-by-Design Controls
- **Minimal Outbound Payload:** Public providers receive the lookup term and search qualifiers. When configured, the Medora AI gateway can receive a PDF excerpt capped at 600 characters if the user enables that option.
- **No Full Document Upload:** The lookup sends no full PDF, page bitmap or book filename. Excerpt sharing is off by default. The supplied Worker may store submitted lookup messages and forward them to a model provider.
- **Gateway Credentials:** The user enters a gateway key in Settings. Android Keystore encrypts it at rest and binds it to the exact HTTPS endpoint. The authenticated chat request does not follow redirects.
- **Clean Manifest & Backup Posture (`AndroidManifest.xml`):**
  - `android:allowBackup="false"` prevents cloud extraction of local medical reading history or PDF metadata.
  - `android:usesCleartextTraffic="false"` blocks plain HTTP traffic platform-wide.
  - Permissions remain strictly minimal: `INTERNET`, `ACCESS_NETWORK_STATE`, and `REQUEST_INSTALL_PACKAGES` (required exclusively for the verified GitHub Releases in-app updater).

## 2. Transport & Parser Hardening (`MedicalHttpClient`)
- **Strict HTTPS Gate:** `MedicalHttpClient.getString(...)` rejects any URL not starting with `https://` before network I/O begins.
- **External Image URL Filtering:** Image parsers reject `http://`, `javascript:`, and blank URLs when loading Wikimedia Commons and Openverse items; `OpenINlmProvider` resolves relative paths explicitly over `https://openi.nlm.nih.gov`.
- **XXE Prevention:** `MedicalHttpClient.parseXmlSafely(...)` configures `DocumentBuilderFactory` with:
  - `XMLConstants.FEATURE_SECURE_PROCESSING = true`
  - `http://apache.org/xml/features/disallow-doctype-decl = true`
  - `http://xml.org/sax/features/external-general-entities = false`
  - `http://xml.org/sax/features/external-parameter-entities = false`
  - `http://apache.org/xml/features/nonvalidating/load-external-dtd = false`
  - `isExpandEntityReferences = false`
- **HTML Sanitization:** API snippets (abstracts, titles, captions) pass through `MedicalHttpClient.sanitizeHtmlText(...)`, stripping `<script>`/`<style>` blocks and all HTML tags before TextView rendering. WebView JS bridges are not used.

## 3. Release Hardening & Signing
- **ProGuard / R8 (`app/proguard-rules.pro`):** Release APK shrinking/minification is enabled (`isMinifyEnabled = true`, `isShrinkResources = true` in `app/build.gradle.kts`) with explicit keep rules only for Gson serialized data models, SQLite cache models, and future module descriptors.
- **Consistent Keystore Signing:** Signed uniformly using `app/shelfcurl.keystore` (v1/v2/v3 signatures) so seamless in-app upgrades work without signature mismatch or manual uninstall.
- **GitHub Updater Security (`GitHubUpdateManager`):** Downloads are verified exclusively from trusted `github.com` / `objects.githubusercontent.com` / `release-assets.githubusercontent.com` HTTPS hosts and exposed strictly via `FileProvider` (`cache-path path="updates/"`).

## 4. Licensing & Attribution Compliance
- Every external definition, image, and article retains explicit source attribution (`Author`, `License`, `Source`, and clickable original URL).
- Source attribution display cannot be disabled where legally required (`MedoraSettingsActivity` notes CC/source attribution compliance).
- `EuropePmcProvider` only extracts figures from open-access full-text XML when `isReusableLicense()` matches explicit Creative Commons / CC0 / Public Domain licenses.
- `WikipediaProvider` and clinical tabs explicitly label material as educational reference rather than clinical diagnosis/decision support.
