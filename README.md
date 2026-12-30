<h1 align="center">Offline Translator</h1>

<p align="center">
  <strong>Talk face to face, follow a tour guide, or translate a typed phrase.</strong><br>
  Translate between up to 72 languages on one Android phone. Prepare your languages over Wi-Fi, then translate offline.
</p>

<p align="center">
  <a href="docs/CHANGELOG.md#release-100">Release 1.0.0</a> ·
  <a href="#three-ways-to-translate">Modes</a> ·
  <a href="#see-it-working">Screenshots</a> ·
  <a href="#first-run">Get started</a> ·
  <a href="#build-and-run">Build from source</a> ·
  <a href="docs/privacy-policy.md">Privacy</a>
</p>

<p align="center">
  <img src="docs/media/google-play/feature-graphic-1024x500.png" width="700" alt="Illustration of an English question about a train station translated into Russian">
</p>

## Three ways to translate

**Conversation · Take turns on one phone.** Ask a question at a ticket counter and let the other person answer in their language. Both can read the translation; turn on the speaker to hear it too.

**Listening · Follow a lecture or tour.** Choose a direction just for Listening. Read translations in chunks while the speaker continues; nothing is read aloud. The feed marks skipped speech if the phone falls behind. **Stop** finishes the speech already captured; leaving the tab clears the feed.

**Text · Show someone a phrase.** Type a question and tap **Translate**. Text shares its two languages with Conversation but needs neither the microphone nor a voice pack.

## See it working

<p align="center">
  <a href="docs/media/google-play/en-US/01-conversation.png"><img src="docs/media/google-play/en-US/01-conversation.png" width="200" alt="Conversation: a traveler asks where the train station is"></a>
  <a href="docs/media/google-play/en-US/03-listening.png"><img src="docs/media/google-play/en-US/03-listening.png" width="200" alt="Listening: three translated parts of a museum tour"></a>
  <a href="docs/media/google-play/en-US/04-text.png"><img src="docs/media/google-play/en-US/04-text.png" width="200" alt="Text: a question about a bus stop"></a>
</p>

[All screenshots in English and Russian](docs/media/google-play/README.md#english-phone-screenshots) show the 1.0.0 interface. The speech examples use synthetic input with on-device recognition and translation on an offline emulator.

## First run

**Offline Translator 1.0.0** runs on **Android 14 or later** (64-bit ARM or x86-64). See [published releases](https://github.com/Ngoroth/offline-translator-android/releases) for availability or [build from source](#build-and-run). Text translation does not require microphone access.

1. Choose **Mozilla** or **Tencent Hy-MT3** on first launch. In **Text**, select **English → Russian**.
2. On Wi-Fi, tap **Prepare offline translation** if prompted. Wait until the model is ready.
3. Disconnect, type **Where is the train station?**, and tap **Translate**. The Russian translation appears below the input.

For speech, open **Conversation** or **Listening** and prepare the missing speech resources while you still have Wi-Fi. Grant microphone access when you start. Listening never needs a voice pack; Conversation can also work silently with the speaker off.

The microphone icon uses **green** when you can speak, **amber** when you need to wait and a neutral color when the microphone is off. The icon and label convey the same information without color. Conversation also shows a matching frame during the session. In the light theme, the frame is wider and set in from the edge. In Listening, the page stays unframed so you can focus on the translation.

**Check important details.** Speech recognition can confuse words that sound alike, especially in short directions. Check names, times, addresses and prices against the original. A successful model check does not establish accuracy in every language.

<details>
<summary>Supported languages: 72 with Tencent Hy-MT3, 51 with Mozilla</summary>

**Both translators (51):** Afrikaans, Albanian, Arabic, Azerbaijani, Bangla, Belarusian, Bulgarian, Chinese (Simplified), Croatian, Czech, Danish, Dutch, English, Estonian, Finnish, French, German, Greek, Gujarati, Hebrew, Hindi, Hungarian, Icelandic, Indonesian, Italian, Japanese, Kannada, Korean, Latvian, Lithuanian, Malay, Malayalam, Marathi, Norwegian Bokmål, Persian, Polish, Portuguese, Romanian, Russian, Serbian, Slovak, Slovenian, Spanish, Swedish, Tamil, Telugu, Thai, Turkish, Ukrainian, Urdu, Vietnamese.

**Additional languages with Hy-MT3 (21):** Amharic, Armenian, Assamese, Bashkir, Burmese, Central Kurdish (Sorani), Georgian, Kazakh, Khmer, Kurdish (Kurmanji), Kyrgyz, Lao, Macedonian, Mongolian, Odia, Punjabi, Sinhala, Tajik, Tatar, Turkmen, Uzbek.

The language picker lists the languages available with the selected translator. Switching translators keeps supported pairs and warns before replacing incompatible ones. The shared pair defaults to Russian and English if it must be replaced; an incompatible Listening pair follows the shared pair. All 72 interface languages remain available with either translator. Speech recognition, translation quality and installed Android voice coverage vary by language and device.

</details>

<details>
<summary>Model sizes and speech options</summary>

- **Tencent Hy-MT3** uses one multilingual model (**1.35 GB** over Wi-Fi). Conversation with Tencent targets **8 GiB RAM or more**. [Model identity and terms](engine-tencent/THIRD_PARTY.md) · [Preparation and verification](docs/testing/verify-translator.md#tencent-specific-preparation-and-native-checks).
- **Mozilla** downloads what it needs for the selected pair. It translates directly when English is one of the languages and through English otherwise. [Model provenance and terms](engine-mozilla/THIRD_PARTY.md).
- **Voice activity detection** runs locally through TinyASR. The app includes Silero VAD 6.2.2 for Conversation and Listening; there is no separate detector download.
- **TinyASR** recognizes Russian, English and Ukrainian with the included language pack. For other languages, prepare shared packs over Wi-Fi. Open Settings → Advanced settings → Speech recognition packages to check, restore or remove a downloaded pack. The size includes its decoded cache if present. Restore verifies the files and downloads a replacement over Wi-Fi only if needed. Removing a shared pack affects all listed languages; the three built-in languages cannot be removed. Conversation uses TinyLID to select one of the two languages. Listening recognizes the chosen source language incrementally and checks the complete segment before committing it. [Recognition and routing](docs/EXTENSIBILITY.md#selected-recognition-and-request-local-routing).
- **Interface language** is independent of the two translation languages. Choose **Settings → Interface language** to change it immediately. Android remembers the selection. All 72 UI language packs are installed with the app, so changing the interface does not require a network connection or a speech model. The additional translations are machine-assisted; wording may need review by native speakers.
- **Appearance** follows the phone by default. In **Settings → App theme**, choose **Light**, **Dark** (lavender) or **System default**. Changes apply immediately and persist across restarts.
- **Speech output** uses installed offline voices from Android’s default text-to-speech engine. If a voice is unavailable, install it in Android or turn off the speaker in Conversation to continue with text on screen. [Speech output details](docs/EXTENSIBILITY.md#selected-speech-output-and-truthful-timing).

Translation models and speech output voices are not bundled in the APK. Opening the app, changing translators and translating do not start model downloads.

</details>

## Build and run

Install **JDK 17**, Android SDK **`platforms;android-37.0`**, Build Tools **36.0.0** and current SDK command-line tools. Set `JAVA_HOME` and `ANDROID_HOME`. Native preparation requires network access and Linux x86_64 with **Python 3.12+**; on Windows, use PowerShell 7 and WSL Ubuntu. See [development environment](CONTRIBUTING.md#development-environment) for full prerequisites and macOS limitations.

Install rustup and Python on the build host. From the repository root, prepare the native libraries and assemble the APK:

<details>
<summary>Windows (PowerShell)</summary>

```powershell
rustup toolchain install 1.92.0 --profile minimal --target aarch64-linux-android,x86_64-linux-android
$env:RUSTUP_TOOLCHAIN = "1.92.0"
python tools/android/prepare-tinyasr.py
pwsh -File tools/android/prepare-tencent-native.ps1
pwsh -File tools/android/prepare-mozilla-native.ps1
.\gradlew.bat :app:assembleDebug
```

</details>

<details>
<summary>Linux</summary>

```bash
rustup toolchain install 1.92.0 --profile minimal --target aarch64-linux-android,x86_64-linux-android
export RUSTUP_TOOLCHAIN=1.92.0
python3 tools/android/prepare-tinyasr.py
python3 tools/android/prepare-tencent-native.py
python3 tools/android/prepare-mozilla-native.py --installed-tools engine-tencent/.native-cache/tools
bash ./gradlew :app:assembleDebug
```

</details>

Install `app/build/outputs/apk/debug/app-debug.apk` on an Android 14+ device or emulator (`arm64-v8a` or `x86_64`). This build uses `io.github.ngoroth.offlinetranslator` and installs separately from older `com.example.offlinetranslator` builds; their settings and models are not migrated.

To test alongside a release installation, add `-PqaInstall=true` to `:app:assembleDebug`. This build uses `io.github.ngoroth.offlinetranslator.qa` with separate settings and models. Release builds are unaffected.

## Help and feedback

Use **Help → Report a problem on GitHub** or [open an issue](https://github.com/Ngoroth/offline-translator-android/issues/new). The link opens a blank form. If you submit a report, the report is public. Include the app version, Android version, translation languages and steps to reproduce with invented examples. Do not post recordings, private text or raw logs. Use [private reporting](SECURITY.md) for security issues.

## Project documentation

- [Product vision](docs/APP_VISION.md) · [Architecture and extension guide](docs/EXTENSIBILITY.md)
- [Contributing](CONTRIBUTING.md) · [Device verification](docs/testing/verify-translator.md) · [Changelog](docs/CHANGELOG.md)
- [Privacy policy](docs/privacy-policy.md) · [Security reporting](SECURITY.md)

Translation runs on the device and the app does not save a transcript history. Optional Android text-to-speech services have their own privacy terms.

## License and attribution

Original project materials are licensed under **[Apache-2.0](LICENSE)**. Copyright 2026 **[Daniil Sterkhov · Ngoroth](https://github.com/Ngoroth)** and contributors. Created with AI-agent assistance in research, implementation, review and verification; product direction and decisions remain human-led.

Third-party runtimes, models, recordings, voices and branding retain their own terms. For distribution requirements and corresponding source, see the [release checklist](docs/release-1.0.0.md), [third-party notices](THIRD_PARTY_NOTICES.md), [TinyASR distribution notice](engine-tinyasr/THIRD_PARTY.md) and [Silero VAD license](LICENSES/silero-vad-MIT.txt).
