# Google Play Graphics

The store artwork was prepared on 10 November 2026. The adaptive launcher icon in the 1.0.0 release uses the same artwork.

- `app-icon-512.png`: upload to **App icon**. 512 × 512, 32-bit RGBA PNG, opaque full-square background, embedded sRGB profile. No baked-in outer rounding or drop shadow; Google Play applies its own mask.
- `feature-graphic-1024x500.png`: upload to **Feature graphic**. 1024 × 500, RGB PNG without transparency, embedded sRGB profile.

The artwork was drawn for this project from basic geometric primitives, without importing third-party logos, stock imagery or existing icon packs. The palette follows the application's purple Conversation controls. Banner dialogue is illustrative artwork, not a screenshot; its English input and Russian translation match the actual Tencent Text capture in `../tencent/text-translation.png`.

Text was rasterized using the locally installed Segoe UI font; no font files are distributed. Original project artwork falls under the repository's license. This provenance statement is not trademark clearance or a guarantee of exclusive rights in generic speech-bubble and arrow shapes.

The launcher foreground is the 512 px icon with exact #6750A4 pixels made transparent. The adaptive icon supplies that background separately and insets the artwork to fit launcher masks.

Requirements checked against Google's [Play icon specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications) and [preview-asset requirements](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en). Both PNGs were decoded, visually inspected and checked for dimensions, color mode and file-size limits. Publication remains a separate action.

## English phone screenshots

[English (en-US)](en-US/) · [Russian (ru-RU)](ru-RU/). Each locale contains eight 1080 × 1920, 24-bit RGB screenshots, in upload order. The first two images show opposite directions of the same conversation, not two separate recognizers.

| Screen | English | Russian |
|---|---|---|
| Conversation: a traveler asks where the train station is | [01](./en-US/01-conversation.png) | [01](./ru-RU/01-conversation.png) |
| Conversation: the other person gives directions while the translation is spoken | [02](./en-US/02-reply.png) | [02](./ru-RU/02-reply.png) |
| Listening: three translated parts of a museum tour | [03](./en-US/03-listening.png) | [03](./ru-RU/03-listening.png) |
| Text: a question about a bus stop | [04](./en-US/04-text.png) | [04](./ru-RU/04-text.png) |
| Choosing a target language | [05](./en-US/05-languages.png) | [05](./ru-RU/05-languages.png) |
| Translator and appearance settings | [06](./en-US/06-settings.png) | [06](./ru-RU/06-settings.png) |
| Built-in and downloaded recognition packages | [07](./en-US/07-packages.png) | [07](./ru-RU/07-packages.png) |
| Changing the interface language | [08](./en-US/08-interface.png) | [08](./ru-RU/08-interface.png) |

## How the screenshots were made

- Application code `18cace2`, version 1.0.0 (11). QA package `io.github.ngoroth.offlinetranslator.qa`, SHA-256 `b1b49778a2d73976f415c8ced79dfeae999ab7e344d2d2831cb3b8cb9808db9e`. Android API 37, x86-64 emulator, 1080 × 1920, 400 dpi. These are not Play-installed screenshots.
- The store harness launched the production Compose screens with selected language and theme. Only invented examples were used. English and Russian speech came from local Windows SAPI voices (David and Irina) supplied as 16 kHz mono PCM at the segment boundary. TinyASR, TinyLID in Conversation, Tencent Hy-MT3 and Android speech output ran locally. No transcript or translation was supplied as an expected answer. This does not test the physical microphone or end-of-speech detection.
- Translation and recognition models were prepared before capture. No active network was available during capture. Screenshots retain the actual screen pixels, without marketing overlays. Removing the opaque alpha channel and lossless PNG compression do not change RGB values. No input recordings or private transcripts are distributed with these pictures.
- Verify the final store preview on a phone before publication.

## Historical media — do not upload

The existing [development video](offline-conversation.mp4) used Piper for synthesized inputs and playback. It predates the current Android output, themes and microphone indicators. The older files outside this store directory, including the Hy-MT2 examples in `../tencent/`, are historical references only. No video is included in the 1.0.0 store kit.
