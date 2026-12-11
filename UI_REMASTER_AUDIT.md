# Medora v1.14.0 remaster audit

Baseline: v1.13.0 (cb04408). The review covered the Android entry points and layouts, the PDF renderer and selection overlays, library and saved-reference persistence, lookup providers and proxy, image loading, and the signed release path.

| Area | Findings and decisions |
| --- | --- |
| Library | Two visually distinct display modes are real preferences. Keep the wood mode and shelf decoration. In the default library, promote Import PDF, expose the document count, adapt column count to width, and put bookmarks, history, and settings in a quieter dock. |
| PDF reader | Page rendering, gestures, selection and highlight storage are separate from activity chrome. Style only the overlay controls and handle narrow screens with scrollable selection actions. Anchor the toolbar using the real positions of the navigation bars. |
| Medical lookup | The phone sheet and tablet side panel constructed the same controller independently. Use one setup path, close pending work when the modal is canceled, and use differential updates for progressive gallery and literature results. Group external engines under one Web image search action. |
| Gallery and viewer | Preserve original-source links, captions, image fallbacks and reference saving. Use a dark image stage with consistent controls; keep source attribution visible. |
| Settings and history | Keep provider configuration, saved references and export intact. Share About content between entry points and use consistent panel surfaces. |
| Dead code | The no-op PDF OCR implementation and descriptor-only module registry have no production, manifest, or test references. Removed both along with an unused wooden background drawable and unused tokens. Manual lookup remains available on scanned PDFs. |
| Persistence and release | No schema or signing migration. Existing on-device library and cache formats were reviewed as regression boundaries. The app uses the existing signing and GitHub release flow. |

## Design references

- [Frontend Design](https://github.com/anthropics/skills/blob/main/skills/frontend-design/SKILL.md) informed the content hierarchy and legibility review.
- [BlurView](https://github.com/Dimezis/BlurView) was evaluated because it supports Android Views. The remaster uses translucent, bordered gradients and legible dark overlays with the existing Android resources so it works across the SDK range without capturing the PDF surface.

## Follow-up risks

- The image viewer keeps its session in memory. Process death can end the gallery session.
- The public image-provider benchmark and live Serper deployment remain tracked in the medical visual discovery report.
- A phone or tablet is needed for visual and interaction checks across font scaling, RTL, dark mode, gestures and rotation. Build checks cover resource linking and automated tests.

## Static design checks

Parsed 29 Android resource XML files. Sampled composited glass panel and hero gradient endpoints against the corresponding light and dark canvas colors. The weakest title, supporting text, or action color combination measured 4.52:1. This is a palette check and does not cover every control state or the underlying PDF content.

## Compatibility follow-up

The v1.15.0 follow-up uses API 24-compatible padding styles, passes concrete content comparisons to the list differ, and explicitly declares Android's existing content and file schemes for PDF opening. The Android unit suite, debug lint and signed release assembly passed locally. The proxy test passed separately.
