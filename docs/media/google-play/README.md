# Google Play Graphics

Prepared on 10 November 2026 as a new store-listing artwork proposal. The adaptive launcher icon uses the same project artwork as of 0.3.1.

- `app-icon-512.png`: upload to **App icon**. 512 × 512, 32-bit RGBA PNG, opaque full-square background, embedded sRGB profile. No baked-in outer rounding or drop shadow; Google Play applies its own mask.
- `feature-graphic-1024x500.png`: upload to **Feature graphic**. 1024 × 500, RGB PNG without transparency, embedded sRGB profile.

The artwork was drawn for this project from basic geometric primitives, without importing third-party logos, stock imagery or existing icon packs. The palette follows the application's purple Conversation controls. Banner dialogue is illustrative artwork, not a screenshot; its English input and Russian translation match the actual Tencent Text capture in `../tencent/text-translation.png`.

Text was rasterized using the locally installed Segoe UI font; no font files are distributed. Original project artwork falls under the repository's license. This provenance statement is not trademark clearance or a guarantee of exclusive rights in generic speech-bubble and arrow shapes.

The launcher foreground is the 512 px icon with exact #6750A4 pixels made transparent. The adaptive icon supplies that background separately and insets the artwork to fit launcher masks.

Requirements checked against Google's [Play icon specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications) and [preview-asset requirements](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en). Both PNGs were decoded, visually inspected and checked for dimensions, color mode and file-size limits. Publication remains a separate action.

## English phone screenshots

`en-US/` contains five 1080 × 1920 RGB PNG captures from the 0.3.1 debug build on the Pixel 10a emulator (API 37) with system UI demo mode. The app was offline with prepared Mozilla resources. The English bus stop question is a synthetic example; the translation is actual output. Conversation and Listening show actual Whisper recognition and Mozilla translation of invented examples. The test supplied local Joe and Denis speech at the capture boundary, not real microphone recordings. No conversation or translation text was overlaid.
