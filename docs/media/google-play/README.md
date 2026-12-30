# Google Play Graphics

The store artwork was prepared on 10 November 2026. The adaptive launcher icon in the 1.0.0 release uses the same artwork.

- `app-icon-512.png`: upload to **App icon**. 512 × 512, 32-bit RGBA PNG, opaque full-square background, embedded sRGB profile. No baked-in outer rounding or drop shadow; Google Play applies its own mask.
- `feature-graphic-1024x500.png`: upload to **Feature graphic**. 1024 × 500, RGB PNG without transparency, embedded sRGB profile.

The artwork was drawn for this project from basic geometric primitives, without importing third-party logos, stock imagery or existing icon packs. The palette follows the application's purple Conversation controls. Banner dialogue is illustrative artwork, not a screenshot; its English input and Russian translation match the actual Tencent Text capture in `../tencent/text-translation.png`.

Text was rasterized using the locally installed Segoe UI font; no font files are distributed. Original project artwork falls under the repository's license. This provenance statement is not trademark clearance or a guarantee of exclusive rights in generic speech-bubble and arrow shapes.

The launcher foreground is the 512 px icon with exact #6750A4 pixels made transparent. The adaptive icon supplies that background separately and insets the artwork to fit launcher masks.

Requirements checked against Google's [Play icon specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications) and [preview-asset requirements](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en). Both PNGs were decoded, visually inspected and checked for dimensions, color mode and file-size limits. Publication remains a separate action.

## English phone screenshots

`en-US/` contains 1080 × 1920 RGB screenshots from 1.0.0 (11), captured on the API 37 x86-64 emulator. The screenshots and video predate the final lavender dark palette and microphone indicators. The English bus stop question and the speech examples are invented. The QA build uses application ID `io.github.ngoroth.offlinetranslator.qa` (APK SHA-256 `065b3e3e2cc156d01a72e5c9b8bc2913ab15e833ed46223361e68b790800bdd4`). Models were prepared before capture. No network was active during the test. This is not verification of a Play-signed installation.

[Offline conversation](offline-conversation.mp4) is a historical development recording, not current Android speech output. It shows two turns. Joe and Denis (Piper) supplied fixed input at the speech segment boundary, not through a microphone. The app performed TinyASR recognition, TinyLID direction selection, Tencent Hy-MT3 translation and Piper playback. The test did not inject text results. The soundtrack is translated speech, not the input. The capture excludes physical microphone behavior and speech segmentation; it is not latency or translation-quality evidence. The historical Hy-MT2 media in `../tencent/` is not used to demonstrate this release.

The 20.6 s H.264/AAC clip preserves elapsed time. The emulator's quiet output was raised by 29 dB. There is no added voice, music or overlay. FFmpeg decoded both streams, with translated speech around 3.9–6.6 s and 10.3–11.7 s. The keyboard was dismissed before the Text screenshot. These are local demonstration materials; Play preview video requires separate hosting.
