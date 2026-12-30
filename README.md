<h1 align="center">Offline Conversation Translator</h1>

<p align="center">
  <strong>Talk face to face, follow a tour guide, or translate a typed phrase.</strong><br>
  One Android phone does the translating. Download your languages before you go offline.
</p>

<p align="center">
  <a href="#three-ways-to-translate">Modes</a> ·
  <a href="#see-it-working">Demo</a> ·
  <a href="#first-run">First run</a> ·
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
  <a href="docs/media/google-play/en-US/02-conversation.png"><img src="docs/media/google-play/en-US/02-conversation.png" width="200" alt="Conversation: directions to the station"></a>
  <a href="docs/media/google-play/en-US/03-listening.png"><img src="docs/media/google-play/en-US/03-listening.png" width="200" alt="Listening: a museum tour"></a>
  <a href="docs/media/google-play/en-US/01-text.png"><img src="docs/media/google-play/en-US/01-text.png" width="200" alt="Text: a question about a bus stop"></a>
</p>

[Screenshots, including package management and dark mode](docs/media/google-play/README.md#english-phone-screenshots) show version 1.0.0. The speech examples use synthetic speech on an offline emulator.

**[Watch an offline conversation with sound](docs/media/google-play/offline-conversation.mp4)**

TinyASR recognizes prepared English and Russian utterances, Tencent Hy-MT3 translates them and Piper reads out the translations. This is not a microphone recording or a phone performance benchmark. [Capture details](docs/media/google-play/README.md#english-phone-screenshots).

## First run

On **Android 14 or later**, [build and install the debug APK](#build-and-run). For a first translation, you don't need the microphone:

1. Choose **Mozilla** or **Tencent Hy-MT3** on first launch. In **Text**, select **English → Russian**.
2. On Wi-Fi, prepare the translation model when prompted. Wait for preparation to finish.
3. Disconnect, type **Where is the train station?**, and tap **Translate**. The Russian translation appears below the input.

For speech, open **Conversation** or **Listening** and prepare the missing speech resources while you still have Wi-Fi. Grant microphone access when you start. Listening never needs a voice pack; Conversation can also work silently with the speaker off.

<details>
<summary>Changing or downgrading an existing installation</summary>

You can change the translator in Settings without downloading models automatically. If you plan to return to an older build, back up its settings before opening Listening for the first time: older builds cannot read the saved Listening pair.

</details>

<details>
<summary>Supported languages</summary>

Chinese (Mainland Simplified Mandarin), Dutch, English, French, German, Hindi, Indonesian, Italian, Japanese, Korean, Polish, Portuguese, Russian, Spanish, Thai, Turkish and Vietnamese. Android voice availability depends on the device and installed services.

</details>

<details>
<summary>Model sizes and speech options</summary>

- **Tencent Hy-MT3** uses one multilingual model (**1.35 GB** over Wi-Fi). Conversation with Tencent targets **8 GiB RAM or more**. An installed, working Hy-MT2 remains usable until an explicit **Update model** succeeds. [Model identity and terms](engine-tencent/THIRD_PARTY.md) · [Update and verification details](docs/testing/verify-translator.md#tencent-specific-preparation-and-native-checks).
- **Mozilla** downloads what it needs for the selected pair. It translates directly when English is one of the languages and through English otherwise. [Model provenance and terms](engine-mozilla/THIRD_PARTY.md).
- **TinyASR** recognizes Russian and English with the included language pack. For other languages, prepare shared packs over Wi-Fi. Open Settings → Advanced settings → Speech recognition packages to check, restore or remove a downloaded pack. The size includes its decoded cache if present. Restore verifies the files and downloads a replacement over Wi-Fi only if needed. Removing a shared pack affects all listed languages; the two built-in languages cannot be removed. Conversation uses TinyLID to select one of the two languages. Listening recognizes the chosen source language incrementally and checks the complete segment before committing it. [Recognition and routing](docs/EXTENSIBILITY.md#selected-recognition-and-request-local-routing).
- **Appearance** follows the phone by default. Choose Light, Dark or the system setting in Settings. It applies immediately and persists independently of translation settings.
- **Speech output** uses installed offline voices from Android's default text-to-speech engine, or optional Piper voices for Russian (Denis) and US English (Joe). If you used Irina and Lessac in 0.3.0, prepare the new pair over Wi-Fi before going offline (126.4 MB). Keep enough free space for both pairs during the update. Speech output is independent of recognition. [Speech output details](docs/EXTENSIBILITY.md#selected-speech-output-and-truthful-timing).

Translation models and Piper voices are not bundled in the APK. Opening the app, changing providers and translating never start model downloads.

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
.\gradlew.bat :engine-sherpa:prepareSherpaArchive --console=plain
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
bash ./gradlew :engine-sherpa:prepareSherpaArchive --console=plain
bash ./gradlew :app:assembleDebug
```

</details>

Install `app/build/outputs/apk/debug/app-debug.apk` on an Android 14+ device or emulator (`arm64-v8a` or `x86_64`). This build uses `io.github.ngoroth.offlinetranslator` and installs separately from older `com.example.offlinetranslator` builds; their settings and models are not migrated.

To test alongside the Google Play installation, add `-PqaInstall=true` to `:app:assembleDebug`. This build uses `io.github.ngoroth.offlinetranslator.qa` with separate settings and models. Release builds are unaffected.

## Project documentation

- [Product vision](docs/APP_VISION.md) · [Architecture and extension guide](docs/EXTENSIBILITY.md)
- [Contributing](CONTRIBUTING.md) · [Device verification](docs/testing/verify-translator.md) · [Changelog](docs/CHANGELOG.md)
- [Privacy policy](docs/privacy-policy.md) · [Security reporting](SECURITY.md)

Translation runs on the device and the app does not save a transcript history. Optional Android text-to-speech services have their own privacy terms. Do not post private recordings or raw logs.

## License and attribution

Original project materials are licensed under **[Apache-2.0](LICENSE)**. Copyright 2026 **[Daniil Sterkhov · Ngoroth](https://github.com/Ngoroth)** and contributors. Created with AI-agent assistance in research, implementation, review and verification; product direction and decisions remain human-led.

Third-party runtimes, models, recordings, voices and branding retain their own terms. Before redistribution, read the [third-party notices](THIRD_PARTY_NOTICES.md) and the [TinyASR distribution notice](engine-tinyasr/THIRD_PARTY.md) and the [conditions for redistributing the speech runtime or an APK containing it](engine-sherpa/THIRD_PARTY.md#conditions-before-redistributing-this-aar-or-an-apk-containing-it).
