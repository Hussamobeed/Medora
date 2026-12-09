# Medora Medical Lookup Specification

## 1. In-Reader Triggers & User Flow
1. **PDF Text Selection:** Long-pressing words on a rendered page in `PageCurlPdfView` shows a contextual floating bar (`Copy`, `Highlight`, `Note`, `Medical Lookup`, `Images`, `Research`, `Translate`, `Share`, `More`).
   - **Medical Lookup** opens the **Overview** tab.
   - **Images** jumps straight to the **Images** tab.
   - **Research** jumps straight to the **Research** tab.
2. **Manual Toolbar Lookup (Including Scanned PDFs):** A permanent magnifying-glass action (`action_manual_lookup`) in `ReaderActivity` lets users enter or refine any term manually — essential for image-only scanned textbooks without embedded text streams.
3. **Uninterrupted Reading State:** Current book URI, page index, zoom level, scroll/pan offsets, highlights, and bookmarks remain untouched while exploring definitions, images, articles, and related terms.

## 2. Query Normalization (`QueryNormalizer`)
Handles real PDF extraction artifacts before issuing network calls:
- Joins soft-hyphens (`\u00AD`) and hyphenated line breaks (`myringo-\nplasty` -> `myringoplasty`).
- Decomposes Unicode ligatures (`ﬁ`, `ﬂ`, `ﬀ`, `ﬃ`, `ﬄ`) to ASCII equivalents (`fi`, `fl`, etc.).
- Strips figure/table reference prefixes (`Fig. 1.6:`, `Table 2 -`).
- Trims bounding punctuation (`(`, `)`, `[`, `]`, `.`, `,`, `;`, `:`).
- Caps outbound terms to a maximum of `12` words / `120` characters so accidental full-paragraph selections are never sent externally.

## 3. Search Intelligence Pipeline
1. **Abbreviation Disambiguation (`MedicalQueryExpander`):** Ambiguous clinical acronyms (e.g., `TM` -> *Tympanic membrane* / *Transverse myelitis* / *Trabecular meshwork*; `CT`, `OM`, `CSF`, `RA`, `MS`, `PNS`) surface multiple clickable disambiguation chips instead of silently assuming one meaning.
2. **Latin/English Anatomical Synonyms:** Bidirectional lookup pairs terms such as *Cochleariform process* <-> *Processus cochleariformis*, *Prussak's space* <-> *Superior recess of tympanic membrane*, *Osteomeatal complex*, *Facial recess*, *Sinus tympani*, *Epitympanum*, *Concha bullosa*, *Antrochoanal polyp*, *Recurrent laryngeal nerve*, *Circle of Willis*, etc.
3. **Ontology Synonyms:** Live queries to EMBL-EBI OLS4 (`fma,uberon`) and NCBI `mesh` add standardized IDs (`UBERON_*`, `FMA_*`, `MeSH:*`) and cross-links.
4. **Deduplication & Ranking:**
   - `DuplicateDetector` normalizes image URLs/dimensions and article DOIs/PMIDs/titles, preferring richer records (with abstracts & open-access status).
   - `RelevanceRanker` prioritizes exact title matches, clinical/human terminology, and open-access literature.

## 4. Reference Panel Tabs (`MedicalLookupPanelController`)
- **Overview:** Concise sourced definition, alternative terms, Wikipedia educational disclaimer, **"Save to PDF Highlight Note"**, and **"Copy with Citation"**.
- **Images:** Category filter chips (`All`, `Anatomy`, `Cadaveric`, `CT`, `MRI`, `Histology`, `Endoscopy`, `Surgical`) with live counts and on-demand per-modality searching, plus attribution subtitle (`Author · License · Source`).
- **Clinical:** Sourced anatomical/clinical significance notes clearly labeled as educational reference material rather than automated clinical decision support.
- **Research:** Peer-reviewed articles with title, authors, journal, year, **Open Access** badge, PMID/DOI chips, abstract preview, **Relevance** / **Newest** sort toggle, **"Save Article"**, and **"Open Original"** external link.
- **Related Terms:** Clickable ontological synonyms (`UBERON`, `FMA`, `MeSH`, local lexicon) that run a chained in-panel lookup without leaving the PDF.

## 5. Fullscreen Medical Image Viewer (`MedicalImageViewerActivity`)
- Built on custom `ZoomableImageView`: pinch-to-zoom, double-tap zoom toggle, finger pan, floating **Rotate 90°** button, horizontal `ViewPager2` swiping across gallery items.
- Bottom metadata bar displays caption, creator/author, license (`CC BY`, `Public Domain`, etc.), source provider, **Open Original Source**, **Save Image** (to SQLite saved images + MediaStore picture export when `canSaveLocally`), and **Share Link**.

## 6. Study Workflow & Settings Integration
- **`MedicalHistoryActivity`:** Manage **History**, **Saved Terms**, **Saved Images**, and **Saved Articles**; tap any item to jump/open, remove entries, or **Export References (Markdown)** via system share sheet.
- **`MedoraSettingsActivity`:** Toggle library theme (**Medora Clinical Grid** vs. **Classic Wooden Bookshelf**), enable/disable Medical Lookup or individual providers, select default tab, language, high-res Wi-Fi-only preference, max results (`4`–`20`), cache limit (`10 MB`–`200 MB`), clear history, or clear lookup cache.
