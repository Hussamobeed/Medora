# Medical visual discovery audit and plan

## Audit at a4c5320

The single-module Kotlin app uses a shared ViewBinding lookup panel in a phone sheet and tablet side panel. ReaderActivity hands selected text to MedicalLookupViewModel and MedicalLookupRepository. PdfPageEngine extracts selectable words. PageCurlPdfView owns viewport and annotations. Library JSON, signing, package identity, storage and the updater are independent of search.

The existing intelligence is deterministic normalization, a small synonym and abbreviation lexicon, and literal phrase checks on provider metadata. It neither repairs misspellings nor consumes PDF context. Existing relevance scoring mixes source, dimensions and categories without measuring annotation evidence. Google/Bing buttons open external searches. Commons, Openverse, Open-i and Europe PMC are existing in-app image paths. Open-i previously returned HTML and Europe PMC/Commons reliability varies. SQLite and Coil already cache search results and downloaded media. The OCR hook extracts PDF text, not image labels. Current results cannot be called visually verified.

## Implementation plan

1. Extend the current lookup pipeline with an on-device concept interpreter, conservative fuzzy matching, local specialty detection, and visibly distinct smart, exact and clinical modes. Never send surrounding PDF text.
2. Reuse medical providers, adding an HTTPS Serper adapter and a server-side proxy with bounded requests, rate limits and no Android API key. Run the alternative image providers if the primary fails or returns sparse results.
3. Add metadata-based educational features and configurable credibility/weights. Expand modality categories from source evidence, retain existing safety checks, and keep derived information distinct from original captions.
4. Extend the shared gallery and reader handoff. Verify required terms, comparisons with literal interpretation, provider failure and source-link behavior. Record separately any benchmark target that requires manual image review or credentials.

## Architecture and operation

PDF selection → local specialty hint and optional gateway-only excerpt → concept interpretation and mode → staged image queries → metadata and source checks → category classification, deduplication and weighted ranking → in-reader gallery. The phone and tablet use the same panel and retain the existing PDF view. Only the selected, normalized concept and short search qualifiers travel to providers. Nearby words and the book title stay on device. Search runs on submit rather than on keystrokes, superseded calls are canceled, and identical in-flight submissions are suppressed. Cache entries include the mode, interpreted term and settings. The default image cache lifetime is seven days. The gallery pages on request.

Medora AI uses the configured Worker at /v1/chat/completions. The app consumes the generated explanation, provider and model identifiers, source links and eligible images. Public providers remain available independently for images, definitions and scientific literature. Category searches and pagination use the public providers because the Worker does not expose pagination in this response.

Image metadata is scored with 35% relevance, 25% educational evidence, 15% source credibility, 15% local anatomical context and 10% dimensions. The app settings model accepts optional imageWeights, sourceCredibility (hostname → score) and imageCacheHours overrides. Clinical mode uses the educational weight to prioritize documented clinical modalities. Related regional plates rank below direct matches. Categories and scores describe metadata evidence. They do not certify the figure contents. No generated descriptions or clinical conclusions are used.

## Medora AI setup

Open Settings → Medora AI. Enter your deployed HTTPS Worker URL (the base address or the full /v1/chat/completions endpoint) and your gateway key. Android Keystore protects the saved key, and changing the host requires entering its key. An empty URL disables the integration.

In the PDF reader, select a term and tap Lookup. The Overview labels the generated explanation, and the Images tab shows gateway results alongside public results. Optionally enable **Include a short PDF excerpt** in settings. The app sends an excerpt of up to 600 characters to the Worker as a separate message, then sends the term as the final message. The supplied Worker forwards the final message to search engines and can store the lookup in its database even without an explicit session. Use excerpt sharing only with documents you can share.

The standalone Serper proxy is retired. Upstream routing, credentials, limits and charges belong to the deployed Medora AI Worker. Medora's Android app does not deploy or modify it.

## Verification and benchmark

- The required interpretation suite covered 12 prompts. Smart produced the expected interpretation on 12/12 and literal Exact on 3/12. The required examples seed the lexicon, so this is a regression result, not an independent 95% spelling benchmark.
- Additional held-out examples cover fuzzy spelling, Latin synonyms, Spanish and Arabic aliases, cardiology, neurology, ophthalmology and orthopedics. The fixtures also check ambiguous TM, context-dependent attic, citation links, animal rejection and the difference between Smart and Clinical ranking.
- Live Commons probe on December 11, 2026, requested ten results per literal or corrected query and applied the app's parser and metadata gate. Six calls returned HTTP 200 in 0.71–1.85 seconds. Conca bulosa went from zero accepted to five in the displayed sample after correction to Concha bullosa. Publisher metadata identifies the requested structure and includes an annotated CT candidate. The first corrected requests for Extosix of EAC and Epi tympanic area still returned zero accepted results. A subsequent surfer's ear probe found specifically captioned external auditory exostosis images, and an audited middle-ear plate is available as a related illustration for epitympanum. The probe is not an end-to-end latency measurement or a blinded visual review.
- The proxy tests use a stub upstream to check credential routing, response shape and rate-limit handling. No Serper key, Cloudflare deployment credential or Android device was available during validation.

## Remaining acceptance work

Have a clinician or anatomist independently grade image relevance, region and annotation quality on a held-out top-five benchmark, then compare against the previous APK. Verify broken-link counts on that controlled set, configure the Medora AI Worker and repeat live gateway and fallback exercises. Check PDF position, zoom restoration, loading behavior, gallery navigation, and sharing on Android hardware. Current third-party images are accepted using metadata only. Image OCR, visual similarity matching, model-based image verification and account-level quota reporting are outside the verified feature set. Some terminology, languages, and rare concepts remain sparse. A related plate is a regional aid, with its source caption preserved for inspection.

All seven sampled Wikimedia publisher pages returned HTTP 200, including five Concha bullosa results, one exostosis image and the middle-ear plate. This link spot-check covers seven pages only.
