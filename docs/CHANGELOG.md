# Changelog

Notable changes to features, behavior and compatibility.

## Release 1.0.0

**Offline Translator for Android** · `versionCode 11` · Android 14 or later

The first release supports 72 languages with Hy-MT3 and 51 with Mozilla. Language menus show only the selected translator’s supported languages, sorted by localized name. Prepare the languages you need over Wi-Fi, then use Conversation, Listening or Text offline. Choose Mozilla or Tencent Hy-MT3 on first launch.

### Speech and translation

- Conversation and Listening use bundled Silero VAD 6.2.2 through TinyASR’s Rust implementation. The app no longer needs Sherpa, ONNX Runtime or a separate capture model download. The adjustable pause and the internal recognition filter are unchanged.
- TinyASR replaces Whisper and Android speech recognition. Russian, English and Ukrainian recognition are built in. The app selects shared recognition packs for other languages.
- In Conversation, TinyLID identifies which of the two selected languages was spoken. TinyASR retries short, non-silent utterances only when the first result is empty.
- Conversation uses installed Android offline voices. Disable the speaker to continue without voices.
- Listening updates drafts from new audio and checks each complete segment before showing the final translation. A rejected Mozilla draft no longer interrupts the session. Opening Settings stops recording and finishes accepted speech first.
- Text accepts edits during preparation. Rejecting an oversized edit no longer blocks translation of the previous text.

### Appearance and settings

- The interface is available in all 72 languages with either translator. All UI translations ship together for offline use, including right-to-left Arabic, Hebrew, Persian, Sorani and Urdu. The additional localizations are machine-assisted and have not all had native-speaker review.
- Follow the system theme or choose Light or Dark. The lavender dark theme keeps the mode bar consistent and improves text and icon contrast. Theme changes apply immediately and survive a restart.
- Help links directly to a new public GitHub issue instead of displaying a personal email address. No conversation or diagnostic data is prefilled.
- Both speech modes keep the page, bottom panel and status text colors unchanged. The microphone icon turns green while recording and amber while waiting. Conversation adds a matching frame during the session, with a wider inset border in the light theme.
- Advanced settings show speech recognition packs and their storage use, including decoded caches. Check, restore or remove downloaded packs. The app lists affected languages before removal and protects the built-in languages.
- Help includes the English and Russian privacy policy, app version, source link and offline license notices. The adaptive launcher icon uses the store artwork.

### Compatibility and storage

- The app can reuse one compatible TinyASR model across modes.
- You can cancel a restore without waiting for a transfer to finish. Installation reuses verified downloads and avoids copying raw recognition packs twice.
- The first public settings format stores only the selected translator, pairs, voice speed, speaker choice, pause and setup state. Development builds are not migrated.

### Known limitation

TinyASR can recognize “aisle seven” as “Isle 7” in spoken directions. Check ambiguous words and numbers against the original.

## 0.3.0 — Closed testing (versionCode 10)

- Prepare Android 0.3.0 (versionCode 10) for closed testing.
- Listening translates speech without reading it aloud and remembers its own language direction. Stop releases the microphone and finishes processing speech already captured.
- Conversation supports longer turns and scrollable originals and translations. Whisper repeats short phrases less often.
- Text uses a static progress message to reduce CPU contention during translation. App-managed speech downloads require Wi-Fi.

### Listening

- Added a silent, one-way Listening tab with progressive translations, a separately remembered direction and Stop that releases the microphone and finishes accepted speech. Conversation and Text keep their shared pair and defaults.
### Release native debug symbols

- Explicit Tencent and Mozilla native preparation now produces receipt-verified
  function-symbol sidecars without adding symbols to the runtime AARs. Package matching
  symbols and report third-party coverage gaps for the exact release AAB using
  the [release verification guide](testing/verify-translator.md#package-native-debug-symbols-for-the-exact-aab).

### Speech capture

- Conversation no longer stops at a fixed speaking time. Whisper and System can recognize earlier parts while you keep talking. After recording stops, you get one Original and one translation. The microphone stays off until the full spoken answer finishes, or until translation finishes with the speaker off.
- Scroll through long Originals and translations in the current and previous turns. If the app runs out of room for waiting audio or text, recording stops. The incomplete Original stays visible as recognition finishes. Stop cancels the remaining work. Read the text before starting again or leaving Conversation. Incomplete turns are not translated or spoken.
- Short Conversation inputs to Whisper include silence after the recorded audio to reduce unintended repetitions without waiting longer or removing repeated words.

- Added a host regression for cancellation before the first microphone read: the reader releases the microphone and closes the segmenter exactly once. After the reader finishes, a new session can acquire the microphone.

### Short Android dialog windows

- Language chooser, Settings and translation setup scroll within the space their
  dialogs have, keeping Close, Apply and Retry outside the scrolling content.

### Tencent Hy-MT3

- Fresh Tencent preparation downloads only Hy-MT3-1.8B Q4_K_M over Wi-Fi. Existing usable Hy-MT2 installations remain available offline until an explicit Update model action from Text or Conversation completes; interrupted or failed pre-activation attempts retain the old file.
- Both routes show the active model's attribution and Terms. The app bundles both model licenses, not weights. Settings, speech resources and the pinned CPU runtime are unchanged. Re-run explicit Tencent native preparation to refresh the notice input receipt.

## 0.2.0 release candidate

- Set the Android version to 0.2.0 / versionCode 9 for phone verification before closed testing. This does not record a Play upload or rollout.

### Host checks recovery

- Fetch the same SHA-256-pinned CMake 4.2.3 archive from Kitware's GitHub release for Tencent and Mozilla native preparation. Re-run both preparation commands to refresh their receipts.
- Allow general settings saves as soon as the runtime owner is idle, without waiting for the UI busy indicator to catch up. Active exclusive operations still reject the save.

### Tencent instruction KV reuse

- Reuse exact system-instruction token prefixes for the two most recent cached target languages. Full prompt tokenization and the decoding policy are unchanged; boundary mismatches run full prefill.
- Release source and generated KV entries after each translation and clear the KV buffer on in-flight cancellation or inference failure. Re-run explicit Tencent native preparation before building.

### Tencent CPU acceleration

- ARM64 uses the dot-product, FP16 and i8mm runtime on supported devices. On x86_64, Tencent now selects the AVX2 runtime when the CPU supports AVX, AVX2, F16C and FMA and the OS supports AVX register state. Other devices keep their ABI's baseline runtime.
- The model, decoder, thread settings, KV clearing and Flash Attention policy are unchanged. Re-run explicit Tencent native preparation to obtain the verified variant-aware AAR.

### Tencent llama.cpp v1.0.0

- Updated the embedded CPU runtime to official llama.cpp v1.0.0 (`b1b770d9`). The pinned Hy-MT2-1.8B Q4_K_M model, prompt, decoding policy and ARMv8-A/x86_64 CPU settings are unchanged.
- Re-run explicit Tencent native preparation before building. Gradle verifies the new two-ABI AAR and receipt offline; an old prepared AAR cannot satisfy the new pin.

### Official Android Sherpa and Piper Phonemize runtimes — 2026-11-20

- Replaced the locally patched sherpa-onnx build with the official 2.0.2 AAR. Whisper now uses upstream `language_candidates` from [PR #4093](https://github.com/k2-fsa/sherpa-onnx/pull/4093) for selected-pair transcription, without the old custom status echo.
- Kept Russian and English Piper synthesis with the official standalone Piper Phonemize 1.5.9 AAR. It packages eSpeak data and supplies phoneme codepoints to Sherpa; voice weights remain separate downloads.
- The explicit Sherpa preparation task acquires both pinned AARs. Normal builds verify them locally without rebuilding or downloading; app ABIs remain ARM64 and x86_64. The [native license and source requirements](../engine-sherpa/THIRD_PARTY.md) still apply; no binary redistribution is cleared by this update.

### Mozilla native toolchain path resolution — 2026-11-16

- Resolve reused native tool directories to absolute paths before passing NDK and Ninja locations to CMake, fixing out-of-tree configuration with the relative `--installed-tools` path used by CI.
- Added a real CMake configuration regression check; extracted-tool integrity verification remains unchanged.

### Documentation and local evidence availability — 2026-11-16

- Updated the product vision and store-listing draft for explicit Mozilla/Tencent selection without changing release qualification or publication requirements.
- Marked the deleted local comparison/integration evidence and historical commands as unavailable; preserved the published results, hashes, failures and limitations.
- Replaced the broken historical Tencent review link with an explicit availability limitation rather than implying current qualification.

### Mozilla translation provider

- Added Mozilla as an additional selectable engine for Text and Conversation, retaining Tencent, existing saved choices, Reset defaults and the explicit first-run multi-provider chooser.
- Added pinned selected-pair model/vocabulary/shortlist preparation over Wi-Fi with integrity checks, offline reuse, direct English routes and provider-internal English pivots for the current 17-language catalog.
- Added native blocking-owner integration, independent two-ABI preparation/verification, strict completion/encoding bounds and awaited resource release; Whisper remains in transcription mode.
- Added versioned multilingual qualification inputs and opt-in module/application checks. Build, runtime, speed and meaning qualification must be reported for the exact artifacts; these development entries do not certify a release.
- Kept Conversation language controls reachable in compact-height windows by scrolling capture status with the workspace while leaving Stop, speech output and attribution fixed.
- Labelled translation choices by speed/quality priority with the provider name as a secondary line in Settings and first-run setup across all interface languages; defaults, attribution and stored selections are unchanged.

### Concise Help and current-provider README

- Shortened Help in all interface languages to mode instructions, explicit Wi-Fi/model preparation and memory requirements; removed cache/warm-up internals and experimental/translation-check/phone-qualification caveats while preserving privacy and legal actions.
- Removed retired-provider naming from README while retaining current settings compatibility and diagnostic-log/privacy cautions.

### Active-screen ownership and download stages — 2026-11-12

- Added Activity-owned screen-awake demands for actual foreground preparation/work and the complete active Conversation session. Independent demands cannot clear each other; backgrounding/destruction clears the window flag. Idle resources, save-only work and global busy state are not screen-awake demand.
- Exposed distinct selected speech-package statuses, including selected recognition/VAD and conditional output resources, without changing logical model metadata or readiness policy. Speech and Translation use separate consistent percentage/indicator stages; unknown counts and system-managed downloads remain indeterminate, and 100% transfer is not READY.

### Release optimization — 2026-11-12

- Configured standard AGP 9.4 release code/resource shrinking, optimization and obfuscation with default repackaging. Debug remains unminified.
- Added exact pinned Sherpa JNI-read field/descriptor keeps, native-created result constructors and the boxed Piper streaming callback. Platform native-method defaults and Tencent's existing narrow consumer keeps remain in use; no whole-SDK/app blanket keep or global optimization disable was added.
- Kept version 0.1.7 / versionCode 8 and existing external signing ownership unchanged. Documented separate APK/AAB signing, exact-artifact mapping/retrace retention and raw DEX measurement.
- An earlier local candidate without obfuscation measured 2,831,196 uncompressed DEX bytes in its signed APK/AAB and passed an exact-mapping synthetic-frame retrace. This historical measurement does not qualify the final obfuscated build.
- Actual rendered, timeout and signed-release runtime evidence is recorded separately. No Play upload or Console acceptance is claimed.

### System-bar icon contrast

- Keep system-bar icons dark to match the app's fixed light theme, including when Android uses a dark system theme. Previously the default edge-to-edge appearance could make the clock, network and battery icons white on the app's light background.
- Preserve existing screen insets; this fixes icon contrast rather than adding extra top padding. Verified the rendered Conversation and Text screens on an API37 emulator with a dark system theme, Text with its keyboard open, and Text after restoring the light system theme.

### Development prerelease 0.1.7

- Removed ML Kit; Tencent is now the only translation provider.
- Skipped the provider-choice screen when only one provider is available.
- Existing ML Kit selections require reinstallation; model downloads remain explicit.

### Remove ML Kit translation — 2026-11-11

- Removed the ML Kit module/SDK, build and CI edges, translation branding and provider-specific Help; Tencent remains the sole registered translation provider.
- Fresh startup automatically persists the sole registered provider and setup completion before either route opens. Multiple providers retain explicit choice; no providers or failed persistence keep entry blocked, with explicit retry rather than automatic save loops.
- Provider selection does not construct engines, download models or start recording. Model downloads/repairs remain explicit; verified installed models initialize locally on route entry.
- Kept settings schema7 with no legacy ML Kit selection migration; fresh installation or reinstallation is acceptable for this development cutover. Tencent's experimental quality, 1.13-GB download and device limitations, independent speech options and Android speech-service privacy boundaries remain.
- Older entries and dated captures below describe their original builds, including removed providers; they are not current setup instructions or evidence for a newly assembled APK.

### Store listing and future listening experience — 2026-11-10

- Added an English Google Play listing draft highlighting open source, on-device offline processing and planned language expansion.
- Recorded a future one-way listening experience with progressive translated text during ongoing speech; this mode is not implemented.
- Added four 9:16 Tencent screenshots and a 24-second offline Whisper/Tencent/System-speech video, with build identity and capture limitations recorded alongside them.
- Added original store-listing artwork: a 512 × 512 app icon and a 1024 × 500 feature graphic. The APK launcher icon remains unchanged.

### Source package identity — 2026-11-09

- Migrated owned Kotlin packages, source paths, namespaces, test selectors and Tencent JNI/native tooling to `io.github.ngoroth.offlinetranslator`.
- Kept the production application ID, version, settings schema and model identities unchanged; same-ID updates preserve app data.
- Updated generated model-smoke resource inputs to include the existing conversation microphone and speaker icons.

### Google Play application identity — 2026-11-09

- Changed the application ID to `io.github.ngoroth.offlinetranslator`; Kotlin packages and the source namespace are unchanged.
- Updated the app instrumentation runner commands and production-app isolation fixtures for the new identity.
- Earlier `com.example.offlinetranslator` builds remain separate installations; settings and downloaded models are not migrated.

### Development prerelease 0.1.6

- Text and Conversation automatically initialize verified installed models locally; downloads and repairs remain explicit Wi-Fi Prepare actions.
- A compatible prepared translator is shared across foreground Text/Conversation switches, with awaited cancellation and safe release on backgrounding, memory pressure or configuration changes.
- Removed false missing-model/preparation messages and layout jumps during warm screen switches without bypassing readiness or speech safeguards.
- Shortened preparation hints in all 17 interface languages; full model details remain in Help, with size and download-network information retained in Settings.
- Existing experimental recognition/translation quality and unqualified phone-performance limits remain applicable.

### Development prerelease 0.1.5

### Conversation controls — 2026-10-28

- Added a saved speaker toggle on Conversation; mute stops current speech without stopping translation.
- Silent conversations skip voice preparation, synthesis and playback.
- Added prominent, centered microphone status with a clear reason while speaking is unavailable.
- Centered the Start/Stop button and shortened its labels.

### Development prerelease 0.1.4

- Added a first-launch Fast (ML Kit) / Accurate (Tencent) choice shared by text and conversation.
- Simplified Settings into basic controls and expandable Advanced options.
- Made Tencent translation and Whisper recognition the fresh-install and Reset defaults.
- Removed the legacy RU/EN recognizer and its separate language detector; System recognition and Piper remain available.
- Previous-version settings are not compatible with this development prerelease.

### Compact translation setup and simplified settings — 2026-10-27

- Added an explicit first-launch Fast (ML Kit) / Accurate (Tencent) choice shared by Text and Conversation. Engine selection and setup completion persist together before either route mounts; choosing does not download models or start capture.
- Split Settings into basic translation/interface-language/voice-speed controls and expandable advanced recognition/service/output/silence/Reset controls. Recovery opens Advanced; interface language still applies immediately while other edits use Apply. All 17 locales include the new copy and Piper's existing RU/EN scope.
- Retired the old Russian/English Sherpa conversation recognizer and standalone language-ID path, not the shared sherpa-onnx library. Whisper, VAD, System recognition with explicit Google/GrapheneOS compatibility, Piper and evaluator ASR resources remain.
- Current settings use strict schema7 with one translation-engine preference; earlier schema migration is intentionally unsupported for this development iteration. Reset restores Tencent/Whisper/System while retaining pair, locale and completed setup.
- Alternative application-managed speech output for every language is deferred in the backlog; no voice coverage, native model, download policy or quality qualification is added here.


### Tencent and Whisper defaults — 2026-10-26

- Fresh installs and **Reset advanced settings** now select Tencent Hy-MT2 independently for Text and Conversation, Whisper recognition and unchanged System offline output.
- Valid saved provider/backend choices survive update/restart. Settings schemas 1–6, historical legacy recognition migration and the unknown/removed-recognition-ID System fallback remain unchanged; there is no forced settings migration.
- Reset immediately saves the advanced defaults while preserving the selected language pair and interface language. Opening or resetting does not download models or start recording; preparation remains explicit and offline voices remain independently required.
- Updated the Reset explanation in all 17 interface languages. Changing defaults does not qualify Tencent/Whisper quality, combined offline inference, phone performance or a release; existing semantic failures and model warnings remain applicable.


### Development prerelease 0.1.3

- Increased the app version to 0.1.3 / versionCode 4 for the combined Whisper and Tencent build, with Parakeet removed.
- Dutch conversation requires Whisper recognition and prepared recognition, translation and offline voice resources. Fresh installs and Reset now select Whisper; older saved choices require explicit selection. Automatic recognition-backend selection remains deferred.
- This remains an experimental prerelease: known Dutch recognition errors, translation-quality limitations, ML Kit native content logging and unqualified phone/end-to-output performance remain applicable.

### Integrate main with Whisper and Parakeet removal — 2026-10-22

- Combined Tencent Hy-MT2 translation from main with selected-pair Whisper recognition and the complete Parakeet removal. Existing recognition defaults and independently saved text/conversation translation choices are preserved.
- Restored Dutch coverage for the incoming translation preparation/error messages and included Tencent in the isolated UI smoke target's test dependencies.
- Integrated module unit tests, app lint, app/test APKs, isolated model-smoke APKs, build-logic tests and native-preparation helper tests passed. The combined emulator build persisted Whisper with Tencent, reported its missing model honestly, preserved all original settings after restoring ML Kit, and completed Whisper conversation Start → Listening → Stop. Full Hy-MT2 inference was not exercised because its weights were not installed; these checks do not qualify translation quality or phone performance.

### Remove Parakeet recognition — 2026-10-22

- Removed the selectable Parakeet/NeMo backend, its native module/preparation tool, model catalog, heldout-only corpus, packaging and CI dependencies. System, selected-pair Whisper and legacy Sherpa recognition remain; Tencent and ML Kit translation are preserved.
- Removed the exclusively Parakeet text-first recognition owner and bundled ML Kit text-language identification. Legacy Sherpa `nemoCtcOffline`/GigaAM is a separate retained adapter.
- Well-formed unknown or removed saved recognition IDs fall back to System without resetting other preferences; malformed IDs remain rejected. Selecting Whisper keeps unrelated output, service and language-ID preferences intact.
- The removal's pre-integration verification remains historical evidence, not proof of this merged candidate; integrated host and device qualification must use the final combined tree.

### Joint selected-pair Whisper recognition — 2026-10-22

- Added an explicit Whisper recognition choice using one shared Small INT8 model for the current17 language codes. Fresh-install defaults, Reset, schemas1–6 and saved System/Sherpa/NeMo/output/advanced choices remain unchanged.
- Restricted Whisper's source selection to the two participants within the same encoder/transcription path. This backend adds no independent classifier, confidence-based repeat request, second transcript or hidden provider fallback.
- Added source/patch/tool-pinned ARM64/x86_64 native preparation with explicit capability metadata, actual-byte receipts, unchanged stock wrapper/ORT input and existing public API/16KiB checks. Ordinary Gradle verifies only; no native download/rebuild fallback.
- Kept one serialized resident owner with actual-return cancellation/release barriers and direct normalized PCM input. Added the recognition option and shared-model name translations without adding model selectors; irrelevant System-service/LID controls hide without clearing saved values.
- Preserved independent translation/output readiness and old quality evidence. Raw Whisper silence can hallucinate text; the production VAD boundary remains required. These development changes do not establish universal language quality, physical-phone performance or the full two-second output goal.
- Bounded emulator verification completed all six NL/EN/RU directions and actual JNI-overlap lifecycle/Piper checks, but the semantic gate remains failed: one Dutch fixture recognizes `varkens` as `Valkers`. System output timing is still phase-only, not full two-second qualification; see the Whisper checks in `docs/testing/verify-translator.md`.

### Text-first multilingual conversation recognition — 2026-10-21

- Added selectable, persisted NeMo/Parakeet recognition without changing the System default or removing Sherpa/Piper. One pinned 714 MB multilingual GGUF covers the app's current English, Spanish, French, German, Italian, Russian, Dutch, Polish and Portuguese subset; unsupported speech pairs remain explicit rather than triggering fallback.
- Added optional unconditioned transcription and bundled ML Kit text-language identification behind the existing pair-level recognition contract. Insufficient/foreign text-language evidence retains the transcript, asks for repetition and skips translation/output while listening continues. Native/SDK errors are not converted into abstention.
- Extracted shared catalog/download/installation/storage into `speech-models`, preserving installed paths, strict verification and Sherpa evaluator contracts. Only the per-model metadata language ceiling changed from 16 to 32. Recognition owns its model installation; the capture/output projection receives explicit recognition model IDs.
- Added pinned Linux/WSL CPU native preparation for ARM64 and x86_64 with fail-closed ordinary-build verification, generated receipts, 16 KiB ELF/ZIP alignment checks and bundled upstream licenses. Builds do not implicitly fetch tools, sources or weights.
- Added backend-specific settings/preparation/coverage and repeat feedback across all 17 interface packs. Valid text translation remains available when the selected speech backend does not cover the pair.
- The final scoped host gate has 407 zero-failure/error/skipped test results: the 174-test app suite executed after the Reset correction, while five unchanged modules' results were reused. Lint completed with 21 warnings and no errors; both app APKs and the isolated model-smoke APK assembled. Final packaged JNI processed the unchanged six-human-plus-silence controls offline; the frozen 68-text policy gate accepted 67 correctly, abstained once and accepted no wrong/foreign source. These bounded checks do not certify general ASR or translation quality.
- Actual offline UI conversations completed in both directions for NL/EN, NL/RU and RU/EN on an 8 GiB-configured emulator, including unknown-language repeat feedback, subsequent recovery and idle restart. Separate genuine System TTS checks proved non-silent local PCM, completion and interruption for English, Russian and Dutch. Their existing full-catalog gate keeps its default fixtures/assertions; optional `systemTtsLanguageIds` explicitly selects a bounded run and rejects missing fixture IDs.
- Preserve the first 4 GiB failure: Android killed Google TTS for low memory before output. The later capacity-specific pass is not a minimum-RAM or phone guarantee. Dutch `varkens` → `vakers` recognition loss, a nonsensical Dutch→Russian translation and Russian `Иди сюда` → English `Go here` remain real observed meaning problems. Previous latency failures and ML Kit content-log privacy also remain unresolved.
- Independent review caught and the implementation corrected a settings regression: Reset from NeMo/Sherpa now refreshes installed System recognition-service choices in the still-open sheet. The focused state-transition test failed before the correction and passed afterward; both saved-backend transitions and real provider selection were exercised on the emulator without reopening the sheet.


### Dutch catalog integration — 2026-10-20

- Added Dutch (`nl`) to the shared 17-language catalog, with system recognition/output locale `nl-NL`, localized language names and interface-locale registration.
- Kept ML Kit method evidence unchanged: English↔Dutch remains executable `Unknown`, Russian↔Dutch uses SDK-managed `Pivot(en)`. No Dutch Sherpa/Piper models or automatic backend substitution were added.
- Extended existing synthetic speech/voice inventories with Dutch fixtures and cohort-derived totals (34 synthetic turns); the original human32 cohort and assertions remain unchanged.
- Added the complete Dutch interface pack (177 translatable strings); independent source/localization review found no blocking issues. Actual Conversation, Text, Settings and Help surfaces were inspected in portrait and landscape at 130% font scale; Conversation and Text were also inspected at 100%.
- The bounded host gate passed: 373 tests executed, 19 test-kit results reused, lint completed with 20 warnings and no errors, and both debug APKs assembled. Actual app-UI preparation and network-disconnected English↔Dutch and Russian↔Dutch text checks preserved the fixed name, negation, yesterday/tomorrow, ticket-count and departure-time controls.
- Dutch conversation remains device-dependent: the API 37 x86_64 verification setup reported unsupported selected-pair recognition and a missing local voice, with Start disabled. Provider language installation was not authorized in that shared-device window, so Dutch ASR/source-routing/audio completion remains unqualified; no general translation-quality, GrapheneOS or real-phone claim is made.
### 0.1.2 development prerelease — 2026-10-21

- Normalized native compiler source/build paths so distributed binaries do not expose local workspace paths.
- Added selectable Tencent Hy-MT2 on-device text translation independently for Text and Conversation, with pinned 1.13-GB Q4_K_M weights, embedded CPU llama.cpp JNI, all distinct catalog-pair capabilities and no provider fallback. ML Kit defaults and independent speech choices are preserved on the published schema6 baseline; Tencent requires no further settings schema. Catalog support is not semantic or phone qualification, and measured detail/price-basis/negation losses remain documented model limitations.
- Added provider-neutral preparation StateFlow, typed artifact/storage/runtime/memory/limit failures, all-16-locale progress/repair guidance, explicit Wi-Fi-only verified/atomic model preparation, cold attestation and joined native cancellation/release. Original source is preserved while Tencent inference normalizes CRLF/CR to LF. Trusted private-root aliases are resolved before enforcing provider-owned path safety; storage errors are reported by provider operations rather than during metadata construction.
- Added explicit pinned Linux/Windows-WSL Tencent native preparation to contributor/CI gates, current-source/recipe/AAR verification, provider regression/instrumentation scenarios and packaged runtime/model notices. Device execution, multilingual semantic assessment and phone performance remain separately evidenced checks, not consequences of a successful build.
- Changed Tencent generation from unconstrained greedy to deterministic strict UTF-8-prefix-constrained greedy selection before token commitment, preserving eligible greedy winners/ties and allowing EOS only at complete scalar boundaries. No output repair, retries, prompt/model changes or provider fallback. The corrected x86_64 real-JNI suite passed, including the frozen Chinese-to-Thai Unicode/name/time/price regression; the current Android C++ smoke also passed actual abort/join/reset on the original 4-GiB profile. These are not sentence-level or full-semantic certificates: unchanged all-direction language and fixed semantic controls remain mandatory, and prior language-confidence, meaning and speech failures are retained.
- Completed corrected-build generation for all 240 directed catalog pairs with zero execution failures. The unchanged independent target-language control remains 236 PASS / four low-confidence Indonesian-target FAIL, and the frozen 34-direction semantic control remains 26 PASS / eight FAIL. A separate Hindi-to-Chinese tomorrow/yesterday inversion is retained. Tencent remains an experimental additional provider: disclosed model limitations are not reclassified as passing checks or phone qualification.
- Qualified synthetic functional Tencent speech on the selected ordinary DND-off 8-GiB emulator: System RU↔EN and installed-ready Sherpa/Piper RU→EN completed; a parent-observed new process completed Text plus full System-speech Conversation in the same real MainActivity. Actual storage/native-open refusals and four controlled typed consumer-error recoveries are separately evidenced. This does not erase 4-GiB failures, certify all 16 spoken languages or phone/acoustic/thermal performance, or claim actual native OOM/default-cap induction.
- Verified actual-playing Conversation Stop, HOME/reentry and language disposal with targeted causal SDK observation, joined release, bounded no-restart checks and subsequent healthy turns. Busy provider changes remain refused; legal idle Tencent→prepared ML Kit→Tencent replacement passed. Earlier overflowing or nonmonotonic full-method profiler captures are retained as diagnostics, not temporal qualification.

### 0.1.1 development prerelease — 2026-10-20

- Published explicit Google recognition-service selection and signer-based admission for the GrapheneOS compatibility fix. VersionCode is now2 so release updates are distinguishable from0.1.0.
- Limited host-check push triggers to branches; tag-only pushes no longer start a duplicate check run. Pull-request and manual checks remain available.

- Added a local Windows release APK builder with external signing credentials, signature and 16 KB alignment verification, SHA-256 output, and packaged license texts and third-party notices.
- Local development tools and workflow history (`.agents/`, `.omp/`, `docs/archived/`, plans, reviews, brainstorms and iteration notes) are excluded from the source distribution; current setup and verification instructions remain versioned.
- Translated the domain thesaurus into English and restored it to version control, preserving all 36 canonical identifiers and their concept relationships; naming guidance continues to use the `ubiquitous-language` skill.

### Explicit Android recognition service — 2026-10-20

- Added a persisted nullable recognition-service preference in settings schema6, with lazy schemas1–5 migration to the unchanged designated route, installed-service discovery and visible missing/incompatible selections.
- Qualified the explicit Google recognition component only for versionCode210683483 and its pinned current signer; changed identities/releases fail closed without cloud or provider fallback. This does not qualify GrapheneOS, ARM64 or future provider releases.
- Added bounded Google error14-to-real-inventory compatibility while retaining both-installed language readiness and the original support deadline; generic14 remains a failed check.
- Gate explicit PCM delivery on actual ready-for-speech plus fresh identity/generation checks, bind inventory readiness to that installed identity, and revoke pending/active work on observed package changes with FD closure and awaited session/writer cleanup.
- Added a localized app-originated, selected-language public installer action that releases runtime ownership before provider consent. Cancellation/return only rechecks readiness and never starts capture or a second installer automatically; the default route keeps its native preparation semantics.
- Added the explicit-route production check using the unchanged full human32 cohort and regressions for identity changes, callback/deadline races, installer confinement, owner cutover and large-font recovery. Build/device results remain separate verification evidence, not release qualification.

### Google Speech signer-based admission — 2026-10-20

- Removed the version allowlist after the ARM64 variant210683481 exposed false incompatibility with the emulator-only210683483 policy. Admit the canonical enabled/exported Google recognition service with either inspected current Google signing certificate, regardless of version; unknown/current-multiple signers and other components remain rejected.
- Preserve full version/update-time/signer identity for update invalidation, stale-inventory refusal and ready-before-PCM barriers. Extended consumer regressions for non-allowlisted trusted versions, stale eligible identities and explicit runtime errors before/after ready, with no same-turn retry/download or translation/output on failure.
- This explicitly trusts the signed Google provider to honor offline requests; installed-language checks and `PREFER_OFFLINE` are not network-isolation attestations. Historical ARM binary inspection and x86 offline cohorts do not prove actual GrapheneOS/ARM or universal future-release behavior.

### Runtime bounds and source preparation — 2026-10-17

- Fixed Conversation Stop/Clear waiting on a replacement session instead of the stopped session, and made committed SpeechToText Stop complete its terminal bookkeeping even when its caller is cancelled.
- Limited actual ML Kit inference to one completion-owned slot per engine and shared pending model-presence checks per language. Closing still waits for underlying SDK work, not just coroutine cancellation.
- Added a 4,096-UTF-16-unit text limit with localized field errors and rejection before provider effects. Fixed accepted-text replay after rejecting an oversized edit, including ownerless Text state.
- Replaced the vendored Sherpa AAR with explicit `:engine-sherpa:prepareSherpaArchive` preparation and exact official 1.13.8 size/SHA verification. Ordinary builds require the prepared local artifact and never download it; runtime bytes are unchanged. This does not clear native redistribution obligations or remove historical Git blobs.

### Conversation recognition and Android compatibility — 2026-10-12

- Added default Android on-device recognition through the existing conversation pipeline, with fresh FD/segmented requests, selected-pair language detection, bounded audio/text/deadlines and awaited cancellation/release. There is no cloud or hidden recognizer fallback.
- Expanded the shared catalog and platform mappings to 16 languages, including Mainland Simplified Mandarin. Catalog coverage remains distinct from installed service resources and translation quality; Sherpa/Piper retain their actual RU/EN coverage.
- Added independent advanced recognition/output choices and settings schema 5. Fresh and legacy settings select System recognition; migration preserves pair order, preferences and historical output. Unchanged legacy settings retain their original bytes.
- Raised minimum Android API to 34; compile API remains 37 and target API remains 36.
- Added typed selected-recognizer readiness and explicit selected-only installation. Scheduled downloads are not ready, and Android-managed resource sizes are reported as unknown rather than invented.
- Separated interactive model installation from the recognition deadline so user consent and SDK completion can finish without a recognition timeout. Readiness checks and recognition retain bounded deadlines; cancellation is preserved.
- Made the recognizer's owned timeout an ordinary turn failure, joined background readiness/download work before reuse, and drained queued local SDK cancellation/destruction dispatch before request handoff.
- Resolve source language only from a unique selected confident result, or a strict weak-evidence leader matching the final consecutive run. Conflicting, malformed or insufficient evidence fails rather than guessing; successful switching does not upgrade confidence.
- Fixed ordered recognition assembly to ignore null/empty/whitespace segment contributions without discarding valid text or weakening final nonblank/overflow bounds.
- Added fixed human-speech and separate synthetic functional checks through the production pipeline. Functional completion is not semantic qualification: upstream translation defects and some synthetic reference failures remain documented.

### Interface and language selection — 2026-10-12

- Simplified Conversation to current/previous turns, fixed controls and a compact starting illustration; removed repeated headings and diagnostic-heavy main-screen content.
- Unified Text around a prominent selectable result and fixed localized Translate action, preserving keyboard-open and compact-window reachability. Enforced 48 dp Help targets and corrected readiness guidance for Android-managed speech resources.
- Consolidated usage/preparation/privacy guidance into shared Help, with explicit Translation terms and stable Back/Close navigation.
- Show one unchanged Google badge above the primary action only for the actual ML Kit provider, including Conversation Stop. Removed duplicate card branding; other or unavailable providers do not inherit Google claims. Required disclaimer and provider links remain.
- Added immediately persisted interface-language selection via Android LocaleManager and app-owned resources for all 16 catalog languages. Locale changes are independent of the main pair and advanced drafts/reset, with in-place locale/layout-direction updates.
- Removed duplicate single-provider Settings controls while retaining real alternatives, invalid-choice recovery and provider information.

### Shared pair, output adapters and lifecycle — 2026-10-08

- Replaced independent Text/Conversation choices with one ordered main-screen language pair, accessible swap and bounded localized chooser. Valid text-only pairs persist and remain editable without creating a conversation owner.
- Added schema 4 migration from schemas 1–3 using the former conversation pair and existing output. Advanced Apply patches the latest pair; advanced Reset preserves it. Schema 5 later supersedes changed writes.
- Enabled SDK-supported ML Kit Direct/Pivot/Unknown pairs consistently across validation, registry, preparation and inference; genuine Unsupported pairs remain rejected. Pivot uses the original SDK pair API, not manual double translation, and preparation downloads only selected resources.
- Integrated Android local TextToSpeech as a selected output adapter alongside Piper. System output requires eligible installed local voices, exact voice activation and actual-engine identity checks; it never silently falls back to another engine. System selection does not prepare Piper weights.
- Distinguished phase-only System playback callbacks from physical audio presentation timing. They no longer produce numeric latency or stale timing warnings; Piper retains AudioTrack-backed timing.
- Serialized settings and real route/ViewModel work through runtime ownership, retained compatible owners on no-op/cross-mode changes, and required awaited teardown before replacement or save.
- Made cleanup barriers retain typed failures while awaiting remaining resource releases. Native stop errors cannot escape synchronous UI lifecycle callbacks or be mistaken for successful teardown.
- Fixed stale owner-open requests incorrectly classifying a newly selected text-only pair as a failed conversation open. Teardown, save and current-configuration open failures remain distinct.
- Fixed settings stream I/O failures being treated as corrupt configuration and wiping saved preferences.

### Extensible language and model configuration — 2026-10-04–07

- Introduced `LanguageId`, `LanguagePair` and centralized `LanguageCatalog` in place of closed language/direction enums; migrated pipelines, evaluators and instrumentation consumers.
- Added honest Direct/Pivot/Unsupported/Unknown capability metadata. Initial direct-only execution restrictions were superseded by SDK-supported pivot/unknown execution on October 8.
- Added English↔German text translation, then English↔French/Spanish/Italian/Portuguese. These additions do not supply speech models or certify semantic quality; upstream meaning failures remain known.
- Added schema-2 speech model metadata with typed compiled adapter families and derived package requirements. Replaced component/global installation APIs with selected-package installation and availability.
- Added lazy per-selected-package migration that verifies and reuses existing model directories without copying or re-downloading; unselected packages are not scanned.
- Added typed DataStore settings, bounded accessible advanced editing and application-scoped serialized runtime ownership.
- Derived RU/EN ASR and Piper voice choices from the language pair instead of manual model selectors. Schema 2 removed voice choices; schema 3 removed ASR maps while preserving unrelated legacy preferences. Alternate model catalog/evaluator support remains.
- Added a pinned Whisper tiny token package so alternate English recognition can reuse multilingual language-identification weights.

### Developer tooling and project materials

- Added `tools/android/run-device-gate.ps1` for existing instrumentation with continuous logs and JSON outcomes; incomplete runs, empty selections and native failures cannot produce a successful exit solely because adb exited successfully.
- Added pinned, read-only-permission GitHub Actions host checks and contributor/security guidance. CI configuration alone is not evidence of a completed remote run.
- Added Apache-2.0 licensing for original project materials, Daniil Sterkhov (`Ngoroth`) attribution, preserved upstream license texts and separate native/model/audio notices. Third-party rights are not relicensed by the project grant.
- Added the architecture/extension guide and code-backed Russian domain thesaurus. Agent skills are optional ignored local development tools, not contributor or build prerequisites.
- Added real app screenshots and an offline conversation video/GIF using the committed fixture through microphone/VAD/recognition/translation/output. Media disclose prepared resources, idle-time trimming, unchanged translation wording and no speed-up; they do not qualify natural speech or latency.
