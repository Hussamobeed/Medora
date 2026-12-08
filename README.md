# ShelfCurl PDF

Android PDF reader combining:
- **Sidebooks-style UI & Reading Experience**: Wooden bookshelf grid with auto-generated book covers, dark header/footer bars, page slider, bookmarks, and interactive **3D page-curl** animation.
- **Rich PDF Text Interaction**: Long-press to select words with draggable start/end handles, **Copy**, **Highlight** (4 colors), **Note**, **Translate** (direct Google Translate overlay/app or web fallback), **Share**, **Speak (TTS)**, and **More** (automatically lists installed `ACTION_PROCESS_TEXT` apps like Gemini, ChatGPT, Edge, Dictionaries, etc.).

## Tech Stack
- Pure **Kotlin** + Android Views (`PdfRenderer` + `PdfBox-Android` + `Gson`)
- Zero native C++/NDK setup required — builds cleanly on GitHub Actions.

## Build APK Automatically via GitHub Actions

1. Initialize Git inside `ShelfCurlPDF` and push to a GitHub repository:
   ```bash
   cd ShelfCurlPDF
   git init
   git add .
   git commit -m "Initial ShelfCurl PDF app"
   git branch -M main
   git remote add origin https://github.com/<YOUR_USER>/<YOUR_REPO>.git
   git push -u origin main
   ```
2. Open your repository on GitHub -> **Actions** tab -> **Build & Release Android APK**.
3. For regular commits, download **`ShelfCurlPDF-debug-apk`** from **Artifacts**.

## Automatic Releases & In-App Updates (Tags `v*`)

1. Generate a fixed Android signing keystore once:
   ```bash
   keytool -genkey -v -keystore release.keystore -alias shelfcurl -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Add these 4 GitHub Repository Secrets (**Settings -> Secrets and variables -> Actions**):
   - `SIGNING_KEYSTORE_BASE64` (base64-encoded `release.keystore`)
   - `SIGNING_KEYSTORE_PASSWORD`
   - `SIGNING_KEY_ALIAS`
   - `SIGNING_KEY_PASSWORD`
3. Push a version tag to automatically run tests, build a signed `app-release.apk`, and publish a GitHub Release:
   ```bash
   git tag v1.0.1
   git push origin v1.0.1
   ```
   The app automatically checks GitHub Releases every 12 hours (and manually via **Settings -> التحقق من التحديثات**) and installs updates in-app.
