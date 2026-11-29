<h1 align="center">Offline Conversation Translator</h1>

<p align="center">
  <strong>Share one Android phone and take turns speaking in two languages.</strong><br>
  Download the models first, then translate speech and text without a connection.
</p>

<p align="center">
  <a href="#see-it-working">Demo</a> ·
  <a href="#first-run">First run</a> ·
  <a href="#build-and-run">Build from source</a> ·
  <a href="docs/privacy-policy.md">Privacy</a>
</p>

<p align="center">
  <img src="docs/media/google-play/feature-graphic-1024x500.png" width="700" alt="Illustration of an English question about a train station translated into Russian">
</p>

## See it working

<p align="center">
  <a href="docs/media/tencent/conversation-translation.png"><img src="docs/media/tencent/conversation-translation.png" width="240" alt="Conversation: an English turn translated into Russian, with the microphone listening again"></a>
  <a href="docs/media/tencent/text-translation.png"><img src="docs/media/tencent/text-translation.png" width="240" alt="Text: an English question translated into Russian without the microphone"></a>
</p>

**[Watch the 24-second offline demo with sound](docs/media/tencent/offline-conversation.mp4)**

Captured on a prepared Android emulator with networking disabled. The recording uses test audio fed through Whisper, Tencent Hy-MT2 and local Android speech output, at original speed. It is not a live-microphone demo or a recording of the current Hy-MT3 model. [Capture details and limits](docs/media/tencent/README.md).

## First run

This is a development project. [Build and install the debug APK](#build-and-run) on Android 14 or later.

1. On first launch, choose **Mozilla** or **Tencent Hy-MT3**, then select your two languages.
2. While connected to Wi-Fi, open **Conversation** and tap **Prepare languages**. Follow the prompts for any missing speech resources. If you only need typed translation, prepare the translation models in **Text** instead.
3. When preparation is complete, disconnect. Start **Conversation** and grant microphone permission, or enter a phrase in **Text**.

In **Conversation**, either person can speak a turn. The app shows the original and translated text and, if the speaker is enabled, reads the translation aloud before listening again. Turn the speaker off to use Conversation without offline voices. It does not translate simultaneously or reliably support interrupting playback by speaking.

For a lecture or tour, open **Listening** and choose the spoken language and the language you want to read. Translations appear as speech continues, without playback. **Stop** releases the microphone and finishes processing accepted speech. Recent translations stay on screen until you leave the tab. Listening remembers its direction separately from Conversation and Text.

If you plan to downgrade, back up your settings before opening Listening for the first time: older builds cannot read the saved Listening pair.

<details>
<summary>Supported languages</summary>

Chinese (Mainland Simplified Mandarin), Dutch, English, French, German, Hindi, Indonesian, Italian, Japanese, Korean, Polish, Portuguese, Russian, Spanish, Thai, Turkish and Vietnamese. The same language pair is used in Conversation and Text. Android recognition and voice availability depend on the device and installed services.

</details>

<details>
<summary>Model sizes and speech options</summary>

- **Tencent Hy-MT3** uses one multilingual model (**1.35 GB** over Wi-Fi). Conversation with Tencent targets **8 GiB RAM or more**. An installed, working Hy-MT2 remains usable until an explicit **Update model** succeeds. [Model identity and terms](engine-tencent/THIRD_PARTY.md) · [Update and verification details](docs/testing/verify-translator.md#tencent-specific-preparation-and-native-checks).
- **Mozilla** downloads what it needs for the selected pair. It translates directly when English is one of the languages and through English otherwise. [Model provenance and terms](engine-mozilla/THIRD_PARTY.md).
- **Whisper** is the default recognizer. Its shared Small INT8 download is about **375 MB** and needs additional installation space. Android on-device recognition is an alternative in Advanced settings and requires both recognition languages to be installed. [Android recognition service requirements](docs/EXTENSIBILITY.md#selected-recognition-and-request-local-routing).
- **Speech output** uses installed offline voices from Android's default text-to-speech engine, or Piper voices for Russian and English. Recognition and speech output are separate choices. [Speech output details](docs/EXTENSIBILITY.md#selected-speech-output-and-truthful-timing).

Models are not bundled in the APK. Opening the app, changing providers and translating never start model downloads.

</details>

## Build and run

Install **JDK 17**, Android SDK **`platforms;android-37.0`**, Build Tools **36.0.0** and current SDK command-line tools. Set `JAVA_HOME` and `ANDROID_HOME`. Native preparation requires network access and Linux x86_64 with **Python 3.12+**; on Windows, use PowerShell 7 and WSL Ubuntu. See [development environment](CONTRIBUTING.md#development-environment) for full prerequisites and macOS limitations.

From the repository root, prepare the native libraries and assemble the APK:

<details>
<summary>Windows (PowerShell)</summary>

```powershell
pwsh -File tools/android/prepare-tencent-native.ps1
pwsh -File tools/android/prepare-mozilla-native.ps1
.\gradlew.bat :engine-sherpa:prepareSherpaArchive --console=plain
.\gradlew.bat :app:assembleDebug
```

</details>

<details>
<summary>Linux</summary>

```bash
python3 tools/android/prepare-tencent-native.py
python3 tools/android/prepare-mozilla-native.py --installed-tools engine-tencent/.native-cache/tools
bash ./gradlew :engine-sherpa:prepareSherpaArchive --console=plain
bash ./gradlew :app:assembleDebug
```

</details>

Install `app/build/outputs/apk/debug/app-debug.apk` on an Android 14+ device or emulator (`arm64-v8a` or `x86_64`). This build uses `io.github.ngoroth.offlinetranslator` and installs separately from older `com.example.offlinetranslator` builds; their settings and models are not migrated.

## Project documentation

- [Product vision](docs/APP_VISION.md) · [Architecture and extension guide](docs/EXTENSIBILITY.md)
- [Contributing](CONTRIBUTING.md) · [Device verification](docs/testing/verify-translator.md) · [Changelog](docs/CHANGELOG.md)
- [Privacy policy](docs/privacy-policy.md) · [Security reporting](SECURITY.md)

Translation runs on the device and the app does not save a transcript history. Optional Android speech services have their own privacy terms. Do not post private recordings or raw logs.

## License and attribution

Original project materials are licensed under **[Apache-2.0](LICENSE)**. Copyright 2026 **[Daniil Sterkhov · Ngoroth](https://github.com/Ngoroth)** and contributors. Created with AI-agent assistance in research, implementation, review and verification; product direction and decisions remain human-led.

Third-party runtimes, models, recordings, voices and branding retain their own terms. Before redistribution, read the [third-party notices](THIRD_PARTY_NOTICES.md) and the [conditions for redistributing the speech runtime or an APK containing it](engine-sherpa/THIRD_PARTY.md#conditions-before-redistributing-this-aar-or-an-apk-containing-it).
