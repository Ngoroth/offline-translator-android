# Android verification guide

This is the current entry point for running checks, not a record of a passing device run. Historical execution records are local development materials and are not included in the source distribution.

## Host checks first

Run the existing [host commands in CONTRIBUTING](../../CONTRIBUTING.md#baseline-host-checks), including the separate build-logic tests. Record the source/build identity, complete command output, JUnit results and lint findings. An assembled instrumentation APK has **not** run its tests. Reused outputs are not fresh execution evidence.

Prepare the pinned TinyASR sources and bundled assets first. Host checks do not require a device or any additional language packs. They do not prove JNI inference, installed system speech resources, translation quality, real audio, content-log privacy or phone performance.

## TinyASR device qualification (1.0.0)

Use a disposable QA installation on an authorized existing emulator. Instrument the `.qa` package with its debug Android test APK. The selectors below are relative to `io.github.ngoroth.offlinetranslator`. Prepare only authorized non-sensitive fixtures. Never distribute recordings, private app files or model caches as part of the test report.

- `runtime.TinyAsrDownloadTest#prepareConversationSpeechCapture` with `-e checkDownload online` checks the default pair in a fresh private directory including the separate Silero capture download. `#prepareMissingFrench` accepts `online` or `offline`; verify the Wi-Fi prompt offline.
- Prepare the language packs, VAD and selected voices first. For English/Russian, `runtime.TinyAsrQualificationTest#prepareMozilla` with `-e prepareTinyMozilla true` explicitly allows a validated Wi-Fi download. Prepare Hy-MT3 separately. Disconnect all networks and verify the absence of an active default network before inference.
- `runtime.TinyAsrQualificationTest#offlinePlayback` with `-e tinyPlayback tencent` or `-e tinyPlayback mozilla` runs the packaged negation examples through TinyASR, translation and Piper. It checks a playback callback, not audible output. The microphone is bypassed.
- `runtime.TinyAsrQualificationTest#mozillaRecoversAfterRejectedDraft` with `-e tinyPlayback mozilla` checks a real native expansion limit on installed Russian → English models. The rejected input must not produce a partial translation. The same engine must translate the next short input offline. The paced lecture below also exercises draft cancellation.
- Short Conversation inputs: on Windows with licensed Microsoft Irina, David and Zira Desktop SAPI voices, run `python tools/android/make-short-conversation-fixture.py build/short-qa` with a new output directory. Stage its contents under private `files/short-qa/` on the disposable QA installation. Run `runtime.TinyAsrQualificationTest#shortConversationUtterances` with `-e shortTinyFixtures true`. The 144 PCM files cover 24 prompts at normal speed per voice and 12 at each of two alternate rates. Check input hashes when comparing different hosts. Inspect `files/short-results.tsv` for empty results, wrong directions and normalized text differences (digits vs words also count). The assertions on Russian yes/no are regression checks, not a pass threshold for all utterances. Synthetic, presegmented clips bypass the microphone and capture VAD.
- For the paced Listening lecture use `listening.ListeningProductionIntegrationTest#earlyBoundaryLecture` with English → Russian, 700 ms endpoint silence and `vad-silero-6.2.2`. Grant microphone permission, but supply only the pinned 300 s `listening-latency.wav` from the fixture generator in private `files/listening-proof/inputs/`. Run offline once per installed translator. Save `files/listening-proof/draft-performance-early-lecture.jsonl` separately after each successful invocation. Verify `prepared`, `captureMode.incrementalDrafts`, 4,800,000 accepted samples and the final state. Review the last completed original and translation for each row ID across all render commits, not just the final screen. Compare all 30 facts against `test-data/corpus/listening-latency/en.txt`. This check does not exercise live microphone input or speech output.
- `runtime.TinyAsrQualificationTest#conversationPairs` with `-e tinyFixtures true` reads mono 16 kHz little-endian signed PCM16 from private `files/qa/<language-code>_1.raw` for each catalog language. Prepare all packs beforehand. Inspect private `files/directions.tsv` for the expected and observed language and output length. This does not measure translation quality.
- `runtime.TinyAsrLiveTest` with `-e tinyFixtures true` also requires `en_4.raw` for incremental listening and `en-2.raw` for cache recovery. Use `-e tinySoak true` and `en_2.raw` to include accelerated repetition of a single recording for 30 minutes of input per mode. This is not a real-time thermal test. Use the exact listening clip below: the test checks the final content and rejects duplication. For `en-2.raw`, decode the packaged `en-2.wav` fixture without the WAV header.
- `ui.InterfaceLanguageNativeTest#themeChangesImmediatelyAndPersistsAcrossRelaunch` checks the appearance setting. Also switch the device theme in System mode, then confirm each explicit override is independent of the device theme.

<details>
<summary>External input manifest for the 17-language direction and listening checks</summary>

Obtain the specified [Google FLEURS](https://huggingface.co/datasets/google/fleurs) test examples under their dataset terms, not recordings from users. For each configuration, locate the WAV in `data/<config>/audio/test.tar.gz`. Convert with `ffmpeg -i INPUT.wav -ar 16000 -ac 1 -f s16le OUTPUT.raw` and verify the SHA-256 of the decoded bytes before staging. Do not include the clips in the app or its reports.

| Output | Config | Input | SHA-256 |
|---|---|---|---|
| `de_1.raw` | `de_de` | `10014044777125235464.wav` | `d4d39db558f867c56f6e8fa4a8bd9bc6d61dbec23b0ec3d0bbf9f190e66b2471` |
| `en_1.raw` | `en_us` | `10052240106321793346.wav` | `2946f3dc16c1db94e4ad64e5929ae9775cf809d05450c80f79267b1dccf1d0db` |
| `en_2.raw` | `en_us` | `10167324587744183095.wav` | `ac952716a273beb237600afe266fe9708c39007f2ba884f55915bfaa135e4f23` |
| `en_4.raw` | `en_us` | `10233995782544396174.wav` | `eca1c4af94264f4a27f6ac0086ea92995b93185f6fad7fe7a05dcd7746b3453d` |
| `es_1.raw` | `es_419` | `1008205615316519958.wav` | `b1941aaaf3ed4233036c3b00c89e3deb017ed96adc34f04a70132ed0a69175c0` |
| `fr_1.raw` | `fr_fr` | `10138021779681596478.wav` | `24955ecd0bf94214056a0bd4f109cb4ff5f24930d0fef2a1ab584a644265bfd4` |
| `hi_1.raw` | `hi_in` | `10027305580492162464.wav` | `60ebd92c1bdd48ffdc3decd45a519e26c2c64efc99cff5dd991eb920b802dfed` |
| `id_1.raw` | `id_id` | `10002490060307670158.wav` | `4ab07c8b7f705dd81ca5cded7baf9004dcafab16b1ba36ccad178ff9b8479dbf` |
| `it_1.raw` | `it_it` | `10017896147709177739.wav` | `48d9a0afbfdb2d470c249ff6d3acd1c7b6984736f252219da93cea60c39de32e` |
| `ja_1.raw` | `ja_jp` | `10112379500600537933.wav` | `053f53aeb489e9d204debcecb5f0741b6d8bbeeebbaef85d928fbd867393f332` |
| `ko_1.raw` | `ko_kr` | `1007237877117014760.wav` | `19ec2945112b2dca942caa666fe1596d0dc0d910867a38297d3853426b88b130` |
| `nl_1.raw` | `nl_nl` | `1004717084892689357.wav` | `0514580794a86a7285f77c49fcee61029a68258e595b57e8f119cd0ff05c3859` |
| `pl_1.raw` | `pl_pl` | `10013271501230525766.wav` | `c10eb3670bc1c37227cb5642c3632a562202e0265207f17b7b3869cb445e70b2` |
| `pt_1.raw` | `pt_br` | `10103427908302527934.wav` | `95d7682ea0b6f062d6f8746a8d91aa6aa3ba34cee338bdfe470b825d5bdd7739` |
| `ru_1.raw` | `ru_ru` | `10008070632189747443.wav` | `60978082f310d5e22adf49cba2c09ab441fc2904ea6e98f8d1e25c4de65fd551` |
| `th_1.raw` | `th_th` | `10026868752543983818.wav` | `f7d7021a77513c4f0984d887b29ccb3fbf0274020f03a2cbacdc3c194c5cecc9` |
| `tr_1.raw` | `tr_tr` | `10067972835475076305.wav` | `21bf516a579bff8feb21d66e0a287f218512ca9467cb1e73ed16e5d3ab7685a5` |
| `vi_1.raw` | `vi_vn` | `10072308967409148015.wav` | `f6102b9ba8730e4190b16e01c6a28ebfd867c0e8ed4286308cb02f7b6d95ff81` |
| `zh_1.raw` | `cmn_hans_cn` | `10040380210557600780.wav` | `592ae7580525209d848444859de4b4aa77fbcd1dd86a21405bbf328d7f2ceb39` |

</details>

## Optimized release verification

Release source configuration is not proof of optimized JNI behavior. Keep release
verification separate from the debug instrumentation below. Use one integration
and device owner after all source changes settle; reuse verified prepared native
distributions without editing recipes, payloads or receipts.

### Build, sign and retain exact artifacts

With JDK 17, SDK Build Tools 36.0.0 and the established external signing inputs,
run from the repository root in PowerShell 7:

```powershell
.\gradlew.bat :app:analyzeReleaseR8Config :app:bundleRelease --console=plain
```

Inspect the effective R8 configuration and analyzer output, not just task exit:
code/resource shrinking, optimization and obfuscation must be enabled; debug
remains unminified. There must be no global `-dontobfuscate`, `-dontrepackage`,
`-dontshrink` or `-dontoptimize`, or app/dependency-wide blanket keeps. Check the precise Sherpa fields,
descriptor classes, native-created result constructors and boxed streaming
callback against `app/src/release/keepRules/release.keep`. Android's native-method
defaults and the narrow Tencent and Mozilla JNI consumer keeps remain applicable.

For an unsigned static JNI check, prepare all native dependencies and run:

```powershell
.\gradlew.bat :app:analyzeReleaseR8Config :app:assembleRelease --offline --console=plain
```

Hash `app/build/outputs/apk/release/app-release-unsigned.apk` and
inspect **every** `classes*.dex` from that APK with Build Tools 36.0.0 `dexdump`.
Compare the retained Sherpa result constructors, JNI-read fields and descriptor
classes, Piper static native methods and boxed `invoke([F)Ljava/lang/Integer;`
to the pinned JNI source and keep rules. Check both packaged ABI closures,
16 KiB ELF LOAD and `zipalign -c -P 16 4` alignment, the Piper AAR's eSpeak
assets and the three pinned `assets/tinyasr` data files. Confirm no translation model, additional language pack or Piper voice weights are bundled. This does not require signing and is not
optimized-device execution.

Use a persistent, artifact-specific `$EvidenceDir` outside the checkout and
disposable build directories. `$Keystore`, `$PasswordFile`, `$KeyAlias` and
`$Bundletool` below are caller-supplied external paths/alias, not checked-in
configuration. Never echo password contents or put passwords in command arguments.
For an unsigned `bundleRelease` output, sign with JDK `jarsigner`:

```powershell
Copy-Item app/build/outputs/mapping/release "$EvidenceDir/aab-r8" -Recurse
& "$env:JAVA_HOME/bin/jarsigner" -keystore $Keystore `
  -storepass:file $PasswordFile -keypass:file $PasswordFile `
  -signedjar "$EvidenceDir/offline-translator-release.aab" `
  app/build/outputs/bundle/release/app-release.aab $KeyAlias
if ($LASTEXITCODE -ne 0) { throw 'AAB signing failed.' }
& "$env:JAVA_HOME/bin/jarsigner" -verify -verbose -certs `
  "$EvidenceDir/offline-translator-release.aab"
if ($LASTEXITCODE -ne 0) { throw 'AAB signature verification failed.' }
& "$env:JAVA_HOME/bin/java" -jar $Bundletool validate `
  --bundle="$EvidenceDir/offline-translator-release.aab"
if ($LASTEXITCODE -ne 0) { throw 'AAB validation failed.' }

pwsh -NoProfile -File tools/android/build-release.ps1 `
  -Keystore $Keystore -PasswordFile $PasswordFile -KeyAlias $KeyAlias
if ($LASTEXITCODE -ne 0) { throw 'Release APK build/signing failed.' }
Copy-Item app/build/outputs/mapping/release "$EvidenceDir/apk-r8" -Recurse
```

The existing helper builds/lints, aligns and signs **an APK only**, then verifies
its signature and 16 KiB ZIP alignment. It does not sign the AAB. Retain its exact
signed APK and checksum in `$EvidenceDir` before another build overwrites them.
Record the signer certificate identity for both artifacts and compare with the
established release identity. Self-signed-certificate trust warnings are distinct
from signature integrity; retain and explain them rather than suppressing them.
Validate the AAB manifest and signed APK application ID/version/ABIs, plus native
ELF LOAD alignment. Compare the application ID and version against
[`app/build.gradle.kts`](../../app/build.gradle.kts). Confirm the chosen
versionCode is greater than the active Play build's and unused in Play Console
before uploading.

Retain full command output and emitted R8 analyzer reports, `mapping.txt`,
`configuration.txt`, `usage.txt` and `seeds.txt` when emitted. Preserve each
invocation's mapping before a subsequent APK/AAB build; matching version names
alone do not bind a mapping to an artifact. Record SHA-256 for signed artifacts
and evidence, source/build identity including uncommitted changes, native AAR and
receipt identities, tools and model identities. Missing outputs stay explicitly
missing, not reconstructed from a different build.

Retrace a representative renamed/transformed frame with the exact artifact's
mapping using the matching R8 retrace tool. Select a known original symbol/line
and its actual mapped name; retain input, command/tool version and output, and
check the recovered symbol/line against source. Label synthetic frames as such,
not application crashes. Keep private signing inputs and machine-local paths
out of public evidence; review/redact before sharing.

### Package native debug symbols for the exact AAB

Run the explicit Tencent and Mozilla preparations before building the bundle.
They put a `.symbols.zip` beside each runtime AAR and attest it in the native
receipt. If switching from an older Tencent recipe, move its three
`engine-tencent/.native-cache/build-*` directories aside before preparation:
the old recipe stripped the linker outputs in place. Ordinary Gradle assembly
still uses the stripped AARs and does not need the sidecars.
For `libtinyasr.so`, the release build embeds function symbols for
both ABIs in the AAB metadata. The packager reads them from that same AAB,
not from an intermediate directory or a later build. Missing or mismatched
symbols fail packaging.

After signing and validating a production AAB, retain it and package symbols
against those exact signed bytes. For a local unsigned proof, use a retained
copy of `app/build/outputs/bundle/release/app-release.aab` instead; do not reuse
an unsigned proof report after signing. From Linux/WSL at the repository root,
set `BUNDLE` to the retained AAB and `SYMBOLS_OUTPUT` to a fresh evidence
directory (use WSL paths when applicable):

```bash
python3 tools/android/package-native-debug-symbols.py \
  --bundle "$BUNDLE" \
  --tencent-symbols engine-tencent/libs/tencent-native-b1b770d9-r2.symbols.zip \
  --mozilla-symbols engine-mozilla/libs/mozilla-native-8eada038-r2.symbols.zip \
  --llvm-bin engine-tencent/.native-cache/tools/android-ndk-r29-beta1/toolchains/llvm/prebuilt/linux-x86_64/bin \
  --output-dir "$SYMBOLS_OUTPUT"
```

Retain `native-debug-symbols.zip`, `native-debug-symbols.json` and the exact
AAB together, with that release's R8 mapping kept separately. The JSON records
both SHA-256 hashes, matching ELF Build IDs, function resolutions and each
packaged third-party ABI/library without matching symbols. The ZIP covers the
ten app-built library/ABI pairs (six Tencent, two Mozilla and two TinyASR)
at function level, not source lines.

With separate authorization, select the same release artifact in Play
Console's **App bundle explorer → Downloads → Assets** and manually upload
the ZIP as native debug symbols, not as the R8 mapping or the JSON report.
See [Android's native symbols format](https://developer.android.com/build/include-native-symbols)
and [Play Console's upload instructions](https://support.google.com/googleplay/android-developer/answer/9848633#upload_file).
Local archive, Build ID and function checks do not establish Console acceptance.

### Measure DEX, not APK/model size

For each retained signed APK/AAB, sum the ZIP entries' **uncompressed** DEX lengths,
including all bundle modules. This PowerShell example requires `$SignedApk` and
`$SignedAab` to point at the retained artifacts:

```powershell
foreach ($artifact in @($SignedApk, $SignedAab)) {
  $zip = [System.IO.Compression.ZipFile]::OpenRead($artifact)
  try {
    $dex = @($zip.Entries | Where-Object {
      $_.FullName -match '^(?:[^/]+/dex/)?classes(?:[0-9]+)?\.dex$'
    })
    if ($dex.Count -eq 0) { throw "No DEX entries in $artifact" }
    $dex | Select-Object FullName, Length |
      Export-Csv "$artifact.dex.csv" -NoTypeInformation
    [pscustomobject]@{
      Artifact = [System.IO.Path]::GetFileName($artifact)
      Sha256 = (Get-FileHash -Algorithm SHA256 $artifact).Hash
      DexBytes = ($dex | Measure-Object Length -Sum).Sum
    }
  } finally {
    $zip.Dispose()
  }
}
```

Retain the entry inventory and totals with the artifact identity. Do not substitute
compressed archive size, native library/model size, debug output or an older
release's DEX. Report measured bytes and local analyzer percentages separately.

### Execute the signed optimized release

Install the exact signed release on the explicitly authorized device, preserving
app data and prepared packs. A signing conflict is a blocker, not permission to
uninstall. Debug instrumentation or successful bundle validation cannot prove
release JNI behavior.

On an isolated emulator with prepared models, launch the optimized APK twice in succession using `adb -s SERIAL shell am start -W -n io.github.ngoroth.offlinetranslator/.MainActivity` without force-stopping between launches. Verify that the newer activity can translate in Text and prepare Conversation after the previous one stops. Background all windows and return; the microphone must stay off until Start. Repeat on a fresh test install with Wi-Fi and explicitly prepare the missing translation resources after the second launch.

Explicitly prepare pinned Tencent, TinyASR, VAD and RU/EN voices before disabling
networking and verifying connectivity absence. On the actual release UI, exercise
offline Text and multi-turn Conversation in both RU/EN directions, Stop/restart
and an actual process force-stop/reopen. Exercise genuine local System output
and Piper separately: Piper covers the boxed native callback. Use fixed invented
text/audio, assess retained meaning and non-silent output, and record exact
artifact/model/device/service/network identities. Missing voices/models remain
BLOCKED; preserve failures without mock inference or substituted fixtures.

### Separate Play distribution gate

From February 2027, Play's requirement for apps with DEX **greater than 10 MB**
is at least 25% each for shrinking, optimization and obfuscation. Standard
release R8 processing is enabled, but the flags alone do not prove thresholds.
Report any measured shortfall; do not drop features, add blanket keeps or
disable processing to manufacture a successful result.

Local DEX measurements, analyzer scores, signature checks and runtime checks do
not establish Console acceptance. Upload, an unused publishable versionCode and
review of the exact submitted bundle's Console-reported DEX size/percentages need
separate authorization and access. Until performed, report that gate as
**unexecuted**, not PASS, and leave the release-optimization backlog open.

## Device prerequisites

- Use one verification owner and run instrumentation sequentially. Do not run a competing UI-automation session while instrumentation owns the device.
- Use an explicitly selected emulator/device. The commands below use the existing documented `emulator-5554` setup; change the serial for your own device.
- Have both debug APKs built, `platform-tools` installed and `ANDROID_HOME` set. System recognition/output availability depends on the device, provider and installed local resources.
- Before changing device state, preserve the **current** settings, permissions, connectivity, interface language, font scale and orientation. Keep evidence outside the checkout. Never restore a historical session's snapshot or clear someone else's data/model packs.
- Use only committed or otherwise approved fixed fixtures. Keep the host microphone disabled for injected-audio checks. Do not collect personal conversations or publish raw logcat.
- Prepared instrumentation using the production Android recognition adapter requires the application's `android.permission.RECORD_AUDIO` runtime grant for each request. Record its original state, grant it explicitly for that fixture run when needed, keep host audio disabled, and restore the original grant afterward. The [isolated QA continuity procedure](#conversation-speech-continuity-isolated-qa-only) instead requires permission denied and a fixed emulator; its isolation and cleanup rules override the general examples.

These operations install APKs and can change app/device state. Arrange device access and resource preparation before running them; this guide does not authorize changes to another person's device.

The preservation/restoration rules are the default for shared devices. An explicit
owner grant of exclusive, disposable emulator use may waive restoration and permit
RAM/state changes; record the actual configuration and do not extend that grant
to host backups, another worktree, release keys or another device.

## 0.3.1 regression checks (historical prerequisites)

The release catalog keeps only TinyASR for recognition. The debug catalog retains comparison models and a separate native Whisper library for explicit qualification. References to earlier Whisper and Android recognition choices describe legacy test paths, not the 1.0.0 interface. Use TinyASR for current product tests; do not count legacy or skipped cases as TinyASR coverage.

Use the prerequisites above and the installation procedure below. Record the build type, version, device, network state and result for each check. A debug run does not qualify an optimized distribution build.

- **Text:** edit while the model is preparing. With an accepted input and translation, try pasting enough to exceed 4,096 UTF-16 units. Keep the previous input and result, show the limit and allow translation without another edit once ready. Include 4,096 and 4,097 units and a route recreation.
- **Listening:** use fixed speech and open Settings while a translation is pending. Capture must stop. Cancel the transition and confirm the translation still arrives. Repeat after Stop, allow Settings to open, change direction and verify the completed result on return. Confirm that Text and Conversation still share their own pair.
- **Help:** in airplane mode open the policy in English and Russian. From Licenses follow the first project license link in Third-party notices and return to the referring page. Open a Mozilla license and a nested Tencent license. No browser or network should be needed. `TranslatorHelpTest.privacyAndLicensesOpenOfflineEvenWithoutProvider` exercises these paths.
- **Piper upgrade:** on an approved test installation of 0.3.0 with Irina and Lessac, record the prepared translation, Whisper and VAD resources. Update in place with a matching signature; do not clear app data. Before preparing both new voices, check that old files do not count as ready. Interrupt preparation after one new voice. Both old packages should remain. Resume over Wi-Fi and verify Russian Denis and English Joe after a restart offline. Confirm that the old unmodified voice directories and pointers are gone and unrelated resources remain usable. On a disposable debug fixture only, repeat with an unexpected member in one old directory. That directory and its pointer must remain intact.

## Install and prepare explicitly

Run commands from the repository root in PowerShell:

```powershell
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb'
& $adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
& $adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

### Indonesian interface language in Android Settings

On the authorized Android user and verified app build, record a non-Indonesian starting app language (choose English in Android Settings first if needed). In the system per-app language picker (Settings → System → Languages → App languages on stock Android), open the app's entry and verify Indonesian is offered. Select Indonesian there, not in the app's own picker, and capture the selection and actual Indonesian app text distinct from the starting state, such as `Pilih penerjemah` during setup or `Bantuan` in prepared UI.

Record the running app process, force-stop the app for that same Android user, confirm the process is absent, and launch the app again. Verify a fresh process shows Indonesian without reselection and Android Settings still shows Indonesian. Retain the app screenshots or UI text, process and selection evidence, and restore the original language.

The locale config advertises `id` while Android resources use the legacy `values-in` qualifier for Indonesian. Lint's `UnusedTranslation` diagnostic reflects this spelling difference; neither the diagnostic nor the resource files prove what the system picker offers or what a fresh process renders. Record the observed device result separately.

### Fresh translation setup, settings and Reset

Use an explicitly authorized fresh current settings state or test-isolated settings,
without clearing shared app data/model packs. Tencent and Mozilla are permanent
compiled choices: a fresh setup requires an explicit selection, with neither
provider selected automatically. Before either route mounts, the selected provider
and setup completion must commit durably together. Verify both saved choices across
actual force-stop/reopen, without repeating the startup question. Startup must not
download models, start capture or request microphone permission. Missing model
readiness is separate from registered provider availability. Exercise unavailable
saved provider recovery, zero providers, load/save failure, busy/teardown gates,
recomposition and explicit retry through isolated behavioral tests. Failure cannot
expose routes or loop saves. Existing completed settings, defaults and Reset remain
unchanged; do not migrate Tencent users to Mozilla.

The default, model-independent startup gate is deliberately method-scoped for
`RuntimeSettingsNativeTest`; **do not select its whole class**:

```powershell
pwsh -NoProfile -File tools/android/run-device-gate.ps1 `
  -Adb $adb -Device emulator-5554 `
  -CaseList 'io.github.ngoroth.offlinetranslator.settings.SettingsSheetTest,io.github.ngoroth.offlinetranslator.ui.TranslatorHelpTest,io.github.ngoroth.offlinetranslator.runtime.RuntimeSettingsNativeTest#setupCannotStealAnOwnerAndCommitsItsChoiceOnlyOnce' `
  -EvidenceDir "$env:TEMP/translation-startup-$([Guid]::NewGuid().ToString('N'))"
```

Inspect actual rendered startup and Settings/Help as well as completed instrumentation
results. Confirm the active model's attribution/Terms and the selected provider's
preparation Help on both routes. Before Tencent has a loaded identity, Help
retains the 1.35 GB and RAM guidance but omits versioned attribution and Terms.
Mozilla must not display Tencent's size or RAM hint. Use only relevant focused
attribution cases, not model-dependent full UI suites. Record
the installed APK SHA-256 and correlate screenshots to that artifact. Source search
alone does not prove SDK removal: retain `:app:dependencies --configuration
debugRuntimeClasspath` output and inspect the assembled APK DEX inventory for
`com.google.mlkit` and the retired app ML Kit package.

For Mozilla's separately built library instrumentation APK, inspect its manifest
and `pm list instrumentation` output first. Install the matching module test APK
and verify the exact installed component; a missing or mismatched runner is a
failure, not permission to substitute the app runner. Explicitly prepare pinned
fixtures before offline JNI checks. Invoke the module independently:

```powershell
pwsh -NoProfile -File tools/android/run-device-gate.ps1 `
  -Adb $adb -Device emulator-5554 `
  -Runner 'io.github.ngoroth.offlinetranslator.mozilla.test/androidx.test.runner.AndroidJUnitRunner' `
  -CaseList 'io.github.ngoroth.offlinetranslator.mozilla.MozillaNativeRuntimeTest' `
  -EvidenceDir "$env:TEMP/mozilla-native-$([Guid]::NewGuid().ToString('N'))"
```

`-Runner` is optional and syntax-validated; its default remains the existing app
component. Run app scenarios separately with that default or its explicit
component and a distinct fresh evidence directory. Each receipt records the
selected runner, actual positive test count and fail-closed transport/completion
result. An app-only receipt cannot prove module tests. Keep resource preparation,
steady inference and actual optimized-release execution evidence separate.

Settings shows the shared translation choice, interface language, app theme
and voice speed. Expand Advanced for System/Piper output, silence and Reset.
TinyASR is automatic; there must be no recognition backend selector. Recovery links must open
Advanced directly. Verify Apply versus Close/Back, immediate locale changes,
and reachable actions in portrait, landscape and font scale2.

Reset immediately restores Tencent/TinyASR/System and speech output on while
preserving pair, locale and completed setup; Close must not undo it or reopen setup.
Ordinary Apply and pair changes preserve the latest speaker choice. Schema7 is
the current-only format; documents without `speechOutputEnabled` default to true,
but older schema7 binaries reject the newly written field. Restore their original
raw settings before reinstalling one. Legacy ML Kit selections and earlier schemas
are not migrated; fresh installation or reinstallation is acceptable for this
development cutover, not permission to erase shared device state. Schema7 is unchanged.
Shared-device preservation is required unless the resource owner explicitly grants
disposable use.

For an actual default-route check, confirm all selected providers, explicitly
prepare the resources, disable connectivity and restart the process. Exercise
Whisper → Tencent → genuine local System output in both RU/EN directions, Stop
and idle reentry, plus one Tencent Text request. Inspect fixed input/output
meaning and non-silent local synthesis; a completed label alone is insufficient.
Existing System-recognition cases and dated pre-removal evidence below are separate
checks, not proof of this combined route. Record UI, inference and restoration
outcomes separately. Insufficient model storage is **BLOCKED**, not a passing
inference check or permission to delete another owner's model packs.

#### Optional real runtime-owner fixture test

`RuntimeSettingsNativeTest#preparedRuntimeOwnerProcessesOfficialRussianFixture`
is a separate **opt-in** production pipeline test, not part of the startup gate.
It requires prepared paired Sherpa/Tencent native distributions in the installed
app/test APKs, verified Tencent Hy-MT3 Q4_K_M weights (1,348,432,160 bytes), the shared
Whisper Small INT8 model, native VAD and the selected Russian/English Piper voice
resources. Prepare these explicitly online before testing offline; allow storage
headroom and sufficient device memory. A missing resource is BLOCKED, not a reason
to substitute mocks or another provider.

The test APK must contain the official Russian fixture as `speech-ru-fixture.wav`
(the pinned `ru-official-0.wav` source recorded in the corpus attribution). The
test uses fixed paced capture through real VAD → Whisper → Tencent → Piper and
playback, with production runtime ownership and settings. Capture closes before
recognition; synthetic replay may stop before its unused tail. A later fixture
must wait for fresh capture. This is not a physical microphone/acoustic,
phone-performance or full translation-quality qualification.
Preserve permissions/settings and verify network absence as above, then run only:

```powershell
pwsh -NoProfile -File tools/android/run-device-gate.ps1 `
  -Adb $adb -Device emulator-5554 `
  -CaseList 'io.github.ngoroth.offlinetranslator.runtime.RuntimeSettingsNativeTest#preparedRuntimeOwnerProcessesOfficialRussianFixture' `
  -EvidenceDir "$env:TEMP/runtime-owner-fixture-$([Guid]::NewGuid().ToString('N'))"
```

#### Offline emulator UI scenarios

Use a dedicated, idle English-UI emulator. The ordinary app must be stopped,
with RU→EN selected for Conversation and Text, RU/EN in either order for
Listening, prepared translation and Whisper models, and microphone permission.
Require airplane mode, Wi-Fi off, no active network, host microphone disabled,
`ANDROID_HOME`, `grpcio-tools` and an active token-authenticated emulator gRPC
endpoint. Do not start a second instance or use an active user session.

```powershell
python tools/android/test_listening_emulator.py emulator-5554 --scenario all
```

Select `conversation`, `text` or `listening` (default) to isolate failures.
Text alone does not require gRPC or microphone permission. The runner uses UI
Automator and the emulator microphone, not an app PCM hook. It swaps pairs via
UI and restores them in cleanup, discards the Settings draft and stops the
ordinary app. Verify the original pairs and foreground task after handoff,
especially if interrupted. It never installs an APK or prepares resources.

Conversation checks two directions, meaning, renewed capture and Stop. Text
mutates the observed result in memory to check negation, bus number, time and
ticket count. Listening requires two ordered translations before and after
Stop, retained history across Settings and background, independent pairs and
idle restart. A wrong instruction fails even if the lifecycle checks pass.
Keep setup failures separate from assertion failures; investigate UI timeouts
before assigning a product regression. These checks do not assess acoustics.

#### Listening: prepared offline route and capture

Use one explicitly handed-off serial, verified backup and matching debug app/test APKs built from final sources. Record their SHA-256, installed identities, native distributions and model pins. Do not clear shared data or remove installed reverse packs. Restore the backed-up state and verify handoff afterward.

Run each selector separately with the app runner and a fresh external evidence directory: `tools/android/run-device-gate.ps1 -Adb $adb -Device $serial -CaseList $selector -EvidenceDir $evidence`. Require a completed positive count with no skips. Prefix each selector with `io.github.ngoroth.offlinetranslator.`:

- `listening.ListeningScreenTest#compactLargeTextKeepsStopAndDirectionVisibleWithoutStealingReadingPosition`: model independent.
- `runtime.SharedTranslationEngineNativeTest#listeningUsesForwardOnlyMozillaWhileExistingRoutesStillRequireBothDirections`: isolate an explicitly prepared Mozilla EN→RU store with reverse-only resources absent; disconnect all networks. Do not disturb existing packs to meet this prerequisite.
- `listening.ListeningProductionIntegrationTest#whisperForcedSilenceSeamAndOrderedAisleTail` and `listening.ListeningProductionIntegrationTest#whisperImmediateStopRetainsPostCheckpointVoice`: select Whisper; prepare pinned VAD, Whisper Small INT8 and the selected translator for English speech → Russian translation. Keep endpoint silence at 700 ms, grant microphone permission, disable host microphone injection and disconnect all networks.
- Before `whisperStreamPerformance`, run `listening.ListeningProductionIntegrationTest#whisperStreamFirstWindowRecoversAndStopDrains` with the same offline Whisper/Hy-MT3 preparation. Preserve the separate growth and immediate-Stop JSONL files even on failure. A valid all-aligned run does not need to reproduce the host anomaly; a degraded run must recover real alignment in the growth session and preserve the complete first cue in both sessions. This prerequisite earns no cue timing credit.
- `listening.ListeningProductionIntegrationTest#qualifiedSystemTranslatesWhileAcceptingAndDrainsAisle`: same direction and translator; select the qualified Google service in shared Settings, with both local recognition languages installed. No TTS voices required. Missing providers, packs, grants or meaningful results are not passes.
- `runtime.RuntimeSettingsRouteTest#textOnlyMainSelectionPersistsWithoutBuildingConversationAndTextRemainsEditable` and actual Home Conversation → Text → Conversation after changing the shared pair.

Pull new app-private `files/listening-proof/*.jsonl` per invocation, including failures. The Whisper checks pace PCM through the production window reader and verify ordered VAD and Stop drain. The System check still requires meaningful live translations and one final aisle translation after capture closes. These are not acoustic microphone or latency proofs. For the continuous-speech gate, use `whisperStreamCalibratesActualDraftAndHistoryInk`, `draftGlyphCoverageRejectsOverhangAndUnverifiedInk`, and `whisperStreamPerformance` with the frozen nine-cue fixture and viewport. Retain the PNG and raw draw and delivery brackets and judge each cue separately.

For A4, require a correct, fully visible live translation before Stop and a later live update that adds another correct cue. After normal drain, adjudicate all nine cues against the ordered history, including numbers, qualifiers and negation. An unexplained PCM gap, capture error, missing cue or invalid representative PNG fails. A zero-exit runner or MT entry does not establish visible output.

Report latency against each actual sample-delivery bracket without a pass threshold. Keep the 250 ms observation-hole and raster-visibility rules: a hole, clipped ink, changed meaning, Clarifying status or a reserved empty slot cannot establish continuous visibility. A later correct observation can still count as a new live update before Stop.

Separately use the actual unmodified microphone route with non-private speech. Inspect idle, active and stopped layouts at normal and compact/enlarged sizes, both labelled languages, microphone status, scroll-back/return, Stop and silence. Exercise permission refusal/grant, navigation/background/reentry without restart, independent pairs across process reopen, shared provider selection and feed retention/clear. Retain rendered evidence; user acceptance is separate.

#### Other prepared integration suites

These existing suites now use real Tencent translation rather than ML Kit. They
are **not** additions to the model-independent startup gate. Install current
app/test APKs built with both verified native distributions, prepare the pinned
Tencent GGUF explicitly over Wi-Fi, then verify connectivity absence before
offline methods. Missing models must not become a mock-backed pass.

| Suite | Additional preparation and execution boundary |
| --- | --- |
| `ConversationProductionIntegrationTest` | Set instrumentation argument `runConversationIntegration=true`; stage the committed corpus and manifest under app-private `files/conversation-proof/fixtures`. Explicit `prepareLanguagesThroughProductionInstaller` installs RU/EN Whisper/VAD/Piper and prepares Tencent online. Offline methods retain real paced VAD/Whisper/Tencent/Piper/AudioTrack and their original latency assertions; running them does not itself qualify phone performance. |
| `ExtensibleRuntimeIntegrationTest` | Set `runExtensibilityIntegration=true`; use its explicit online preparation methods for selected text/speech resources. Offline semantic cases require the committed staged fixtures; `addedTextLanguagesOffline` also requires a nonblank `runId`. Prepare only speech resources required by the selected method; unsupported Piper pairs remain unsupported. |
| `RuntimeSettingsRouteTest` | Requires prepared Tencent even for genuine Text composition. Conversation cases additionally need selected Whisper/VAD/Piper or genuine installed System speech resources; no model downloads occur in the route checks. |
| `SharedLanguagePairNativeTest` | Full-class execution requires Tencent, selected Whisper/VAD, RU/EN Piper voices, genuine System voices for the exercised languages, and bundled official/fixed fixtures. Choose individual methods for narrower evidence; do not treat the full class as a startup-only check. |
| `InterfaceLanguageNativeTest` | Requires verified installed Tencent weights for real Text output through MainActivity. Its locale checks do not download models or require microphone capture. |
| `SharedTranslationEngineNativeTest` | Set `runSharedTranslationEngineNative=true` and keep the selected Tencent or Mozilla provider and pair unchanged. Prepare its bidirectional resource union first, disconnect every network, and run with no Activity using AppRuntime. This translator-only suite checks Text/Conversation reuse, reverse-direction guards, background/trim reload and revoked leases; it never prepares speech or starts capture. Pull `files/shared-translation-reuse-proof/result.json` after each provider run into separate evidence; it records the selected engine ID. |

Use the full package under `io.github.ngoroth.offlinetranslator` when selecting
methods. Preserve each suite's explicit opt-in arguments, original fixtures and
semantic/latency assertions; report skip, failure or missing prerequisites honestly
rather than claiming preparation, compilation or skipped methods as execution.

### Mozilla prepared-resource qualification

Keep the module and application runners separate. Prepare the module's eight
real-resource fixtures explicitly before its offline checks:

```powershell
$moduleRunner = 'io.github.ngoroth.offlinetranslator.mozilla.test/androidx.test.runner.AndroidJUnitRunner'
& $adb -s emulator-5554 shell am instrument -w -r `
  -e class 'io.github.ngoroth.offlinetranslator.mozilla.MozillaFixturePreparationTest#prepareQualificationFixtures' `
  -e allowModelDownload true $moduleRunner
```

Alongside `MozillaNativeRuntimeTest`, run
`io.github.ngoroth.offlinetranslator.mozilla.MozillaTranslationEngineConsumerTest`
with the module runner. Its accepted-native cancellation, independent
`awaitIdle`/`closeAndJoin` boundaries and failed-first-pivot-hop trace are separate
from application UI tests. Retain the files under the module target's private
`files/mozilla-native-consumer-evidence/` directory; a compiled test is not proof
that these scenarios executed.

The app's `MozillaTranslationQualificationTest` requires
`-e runMozillaQualification true`, an explicit `-e phase`, and a fresh
`-e runId` matching `[A-Za-z0-9][A-Za-z0-9_-]{0,63}`. Use the app runner and select
one method per invocation. `run-device-gate.ps1` does not forward arbitrary
instrumentation arguments; use a direct `am instrument -w -r` invocation with
these arguments and retain equivalent fail-closed completion evidence.

| Method | Phase and additional arguments | Bounded evidence |
| --- | --- | --- |
| `prepareSelectedResources` | `prepare`; `allowModelDownload=true`; `prepPhase=mozilla`, `tencent` or `both` | Explicit preparation only; Mozilla covers 16 bidirectional English pairs. |
| `qualifyPreparedOutputs` | `outputs`; offline, no download flag | 96 fresh inputs on all 32 hub legs plus 48 unchanged in-catalog v1 regressions; 40 excluded warm-ups. The eight Arabic v1 rows remain explicitly out of catalog. |
| `qualifyPreparedTinyPivot` | `tiny-pivot`; offline | Separate HI→ID and ID→HI probes using four tiny hub components; not additional fresh-corpus rows. |
| `comparePreparedWarmProviders` | `compare-warm`; offline | The same 32 v1 RU↔EN/RU↔ZH sources, three passes and two providers; alternating directions in one retained owner, separate warm-ups and counterbalanced provider order. |
| `observeProcessFirstUse` | `compare-first`; `freshProcess=true`; `provider=mozilla` or `tencent`; `comparisonPair=ru-en` or `ru-zh`; `observation=1`, `2` or `3` | Twelve separate invocations. Force-stop and prove the target PID absent before each; retain new PID/process-start evidence. A new owner alone is not a fresh process. |

Pull each unique run's private `files/mozilla-qualification/<runId>/raw.jsonl`
with byte-preserving output capture. Keep every failed or missing case; do not
retry, overwrite, or compare only surviving directions. Timings are complete API
calls, not token-TTFT. Tencent's preparation includes its existing hidden warm-up.
PSS/RSS/native-heap boundary samples are not true memory peaks.

`MozillaConversationQualificationTest` has its own opt-in:
`runMozillaConversationQualification=true`. Run `prepareSelectedSpeechResources`
with `phase=prepare-speech`, a fresh run ID and `allowModelDownload=true` to install
selected Whisper/VAD/Piper resources, not Mozilla translation packs. Then run
`preparedOfflineConversationBothDirectionsWithAndWithoutOutput` with
`phase=conversation-offline`, another fresh run ID and no download flag.
Prepare Mozilla RU↔EN beforehand and disconnect every network. Its four fixed
WAV invocations use two real runtime owners, output disabled then enabled.
Observe the real VAD deliveries and validate every forwarded utterance against its
terminal row and actual calls. No second utterance may enter on the retired
opening. For both output modes, partial PCM is valid only when the first accepted
segment is tied to observed capture closure; retain this evidence separately
from full WAV identity. `MozillaConversationReplayBoundaryTest` checks full
delivery, justified truncation, and rejection of unjustified truncation.
Evidence is under `files/mozilla-conversation-qualification/<runId>/raw.jsonl`.
This proves the exercised Whisper/Mozilla/Piper path, not other languages' speech
readiness, physical microphone acoustics, human-certified meaning, or the complete
two-second goal.

For every direct invocation require the exact selected positive JUnit count,
final `INSTRUMENTATION_CODE: -1`, zero transport exit and no failure or skip
markers. Preserve raw output and verify its summary denominators independently.
The application qualification methods opt out without their explicit flag;
missing resources after opting in must fail, not become skipped success.


### Conversation speech continuity (isolated QA only)

This procedure exercises **Conversation**, not Listening. It uses fixed PCM through
`openPcm`, production Silero, Whisper Small INT8, Tencent Hy-MT3-1.8B Q4_K_M,
Piper (RU Denis, EN Joe), AudioTrack and Compose. Use RU/EN, 700 ms silence
and 100% speed. No download, fallback, transcript injection or prerecorded answer.
A request boundary does not end a turn. The limits apply to waiting audio and
available text space, not cumulative speaking time. Only fixed QA material may
be archived; never collect personal conversations.

#### Reference inputs and host gates

The following are **read-only external inputs**. Missing, changed or unverified
inputs block the comparison. Do not run scripts in those directories, regenerate
audio, rebuild a baseline or install an old APK.

| Name | Location |
| --- | --- |
| R | `C:/Projects/ot-continuity-1213-0342` |
| H, D | `R/run6`, `R/device6` |
| B | `C:/Users/Ngoroth/AppData/Local/Temp/speech-edff37e-5572` |
| F | `C:/Projects/ot-listening-latency/build/listening-latency/fixture-main` |

Use the actual modified run6 baseline, not just commit
`edff37e4b23a52d0ffcc0a93ffb33c437ebbfa0b`. Match `H/build-source/source.json`
and `H/H5/summary.json` to `R/base.zip` and the source manifest and patch in
`H/build-source`. SHA-256 pins:

| Input | SHA-256 |
| --- | --- |
| `R/base.zip` | `c8d4b829d7dd13b050462f314b267e0a0bd3fd6d6059fc50727c157627e62838` |
| `source.sha256` | `a30c1addbccb0736bfcd92374184adc9661c7e6c865ec7592e13fa7dc8c24f05` |
| `candidate.patch` | `9dd3c99be047f967f19f041bb1deb2079d08323d1e6df23141acc045626d598c` |
| `R/fixtures.sha256` | `f0e02af248c5dab825fa8303e0d5280cd344e09e961be2093af5fd431f6d2db2` |
| `B/qa.models` | `e27c0c7c05375f6ff6d8810f2be6b139eea0de0b22f8551e67159e431fc9aa77` |
| `F/listening-latency.wav` | `70b1d95e10417d084bfd9eee06efcd760bf3cd49d7b01f0ffd416c3edeb27075` |
| `F/fixture.json` | `60c598a62ae97e011f2bfcc179fe86ba79af857f14e16a37c22e32968dd4062c` |
| `test-data/corpus/listening-latency/en.txt` | `181436ddf5206053bb8a4a7c6d3080d83e6911a46a6bcedc77380c2892911f74` |
| Derived 30 s raw S16LE, no WAV header | `2a85bc1d205f01c64b9ce4066fbb50683cea1a7fca991a0fcf8e3dd8c10456ca` |

Check every entry of `D/index.sha256` relative to D, `D/baseline.sha256`
relative to `R/device/V1` (including human controls), and `R/fixtures.sha256`
relative to R. Compare `D/apk-hashes.json` by package with `H/H5/summary.json`
by filename. Despite debug filenames these are QA artifacts, not ordinary
debug packages. Preserve all errors and the absence of a human listening
verdict. The reference H2 total is 226, H1–H3 total 321; compare coverage,
not just counts.

Check host and device space first, including about 1.7 GiB of prepared device
resources, APKs, models in RAM, long WAVs and repeated evidence archives.
Use a fresh numbered attempt under `C:/Projects/ot-long-turns-1213-1508`.
In an unused `b/`, copy only the 472 manifest-listed files from `R/b` after
hash verification. Overlay the scoped candidate delta including new sources;
keep the historical plan unchanged. Record the delta and full source hashes.
Use verified run6 `engine-{sherpa,tencent,mozilla}/libs` and receipts, seeded
dependencies, JDK 17, Android SDK 37.0, build-tools 36.0.0, NDK 28.2.13676358
and CMake 3.22.1 (`R/toolchain.txt`, [build instructions](../../CONTRIBUTING.md)).
Never copy build outputs or project caches. From that isolated `b/`, run each
command separately and save its log, exit code and selected XML **before**
the next command:

```powershell
# H1
.\gradlew.bat --offline :core:testDebugUnitTest --tests '*SpeechSegmentTest' :engine-sherpa:testDebugUnitTest --tests '*NativeConversationRecognitionEngineTest'
# H2
.\gradlew.bat --offline :core:testDebugUnitTest --tests '*ConversationPipelineTest' :app:testDebugUnitTest --tests '*ConversationViewModelTest' --tests '*RuntimeOwnerTest' --tests '*AndroidRecognitionPreparationIntegrationTest' --tests '*AndroidConversationRecognitionEngineTest' --tests '*SystemConversationSpeechOutputTest' --tests '*InterfaceLanguageTest'
# H3
.\gradlew.bat --offline :engine-sherpa:testDebugUnitTest --tests '*ConversationSpeechSegmenterTest' --tests '*SherpaSpeechCaptureEngineTest' --tests '*AndroidMicrophoneSourceTest' --tests '*ListeningSegmenterTest' --tests '*SherpaModelFactoriesTest' --tests '*SherpaConversationSpeechOutputTest' --tests '*AndroidSpeechPlaybackTest' --tests '*SpeechPcmBufferTest'
# H4
.\gradlew.bat --offline -PqaInstall=true :app:assembleDebug :app:assembleDebugAndroidTest --console=plain
```

Require exit zero, each selected suite executed, no failures, errors or skips.
Map superseded duration and aggregate text refusals to new outcomes. Inspect
coverage of exact audio fit and reuse, text exhaustion, blocked recognition,
read failure, revocation and actual release; complete ordered translation,
typed-limit subdivision and failed recovery through the live preparation
observer; mute, Stop, playback failure and no early reopen. Check that the
delta has not changed Listening, Text, language choices, normal diagnostics,
model selection, adapter limits or downloads. No user-content persistence or
production probes.

**H5.** Archive both APKs and the following outputs. Inspect rather than
inferring identity from a filename:

```powershell
$app = 'app/build/outputs/apk/debug/app-debug.apk'
$test = 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
$tools = "$env:ANDROID_HOME/build-tools/36.0.0"
foreach ($apk in $app,$test) {
    Get-FileHash -Algorithm SHA256 $apk
    & "$tools/aapt2.exe" dump badging $apk
    & "$tools/aapt2.exe" dump xmltree --file AndroidManifest.xml $apk
    & "$tools/apksigner.bat" verify --verbose --print-certs $apk
}
```

Require `io.github.ngoroth.offlinetranslator.qa` and
`io.github.ngoroth.offlinetranslator.qa.test`, exactly one test instrumentation
targeting QA, and run6 signer SHA-256
`aa75d996fa88e50c2c31828c660fbae8df3d148da7e24feca7d9373bac459e8a`.
Compare the packaged human assets, catalog and provider libraries for both
ABIs against run6. Compare Listening JNI bytes excluding only demonstrated
ELF build-ID differences. Assembly is not a device result.

#### V1 — isolate, install and stage

Require exclusive authorization for the existing `Pixel_10a_Listening_Manual`
on **emulator-5572**, x86_64, user 0. No substitute port, second instance,
competing controller, default device, `connected*` task, wipe or snapshot reset.
Require host microphone injection off, no live capture, airplane mode on,
Wi-Fi and mobile data off, no active or other networks, ordinary app idle
and both QA packages absent. Record the AVD, fingerprint, foreground, storage,
radios, network list, capture state, instrumentation, package paths and hashes,
grants/app ops, settings and model digests before and after. Do not install,
stop, clear, grant permissions to or change the ordinary packages.

Wrap installation through evidence collection in `try`/`finally` with V6 cleanup.
Only after all prerequisites pass, install the **new** H5 pair, in order:

```powershell
adb -s emulator-5572 install --user 0 -t $app
adb -s emulator-5572 install --user 0 -t $test
adb -s emulator-5572 shell pm list instrumentation
adb -s emulator-5572 shell pm path --user 0 io.github.ngoroth.offlinetranslator.qa
adb -s emulator-5572 shell pm path --user 0 io.github.ngoroth.offlinetranslator.qa.test
```

Require success per command; compare installed APK hashes at the reported
paths with H5. Verify the QA runner and target, keep `RECORD_AUDIO` denied
and recheck it throughout. Never use `-g`, `-r` or an ordinary target.

1. Use `B/qa.models` as the exact allowlist of 725 regular model files and
   activation markers. Check the prepared ordinary app's read-only source
   against every digest. Reject absolute paths, traversal, duplicates, links,
   special files and paths outside the listed `no_backup` subtrees. In bounded
   batches, pipe `run-as io.github.ngoroth.offlinetranslator tar -cf -` with
   **only** those validated relative file arguments into
   `run-as io.github.ngoroth.offlinetranslator.qa tar -xf -` inside the device
   shell. No recursive copy, settings, private audio or device-wide staging.
   Verify the exact QA inventory and all hashes.
2. Use `files/conversation-proof/continuity` under QA. Stage **all and only**
   `R/inputs` unchanged in `inputs/`: `pcm-manifest.json`, `in/`, `extra/`,
   `phase-input/` including `phase-input/manifest.json`. The human controls
   are test assets, not additions to this directory. Match WAV lengths and
   hashes in `ConversationProofFixtures.SHORT_HUMAN_SOURCES` against
   `test-data/corpus/v1/manifest.json` and their decoded mono 16 kHz S16LE
   samples against `R/human/{timer,come,right,aisle}.pcm`.
3. In sibling `lecture/` stage only `F/listening-latency.wav` and
   `F/fixture.json`. Require uncompressed mono 16 kHz S16LE, 4,800,000 samples.
   Check the ten ordered windows, source text and all 30 direction, number
   and negation cues against `test-data/corpus/listening-latency/en.txt`.
   Independently derive the short input from **only** window one `[0,474047)`.
   For `i = 0..479999` interpolate linearly at `i × 474046 / 479999`, rounding
   to the nearest signed integer with ties toward positive infinity. Verify
   the raw hash above before replay. Do not stage a third file or clip part
   of the next section.
4. For host input use a binary-safe `run-as` stream. For example, create a
   tar with the two validated relative directories in a fresh host staging
   root, transmit ASCII base64 through `adb -s emulator-5572 shell -T` to
   `base64 -d | run-as io.github.ngoroth.offlinetranslator.qa tar -xf -`
   with paths rooted at `files/conversation-proof/continuity/`. Do not pipe
   raw tar through Windows text stdin. Compare both device inventories and
   hashes again, including manifests, with no extra files.

#### One invocation per selector

Use PowerShell 7.4+ for binary redirection. The following inventory is not a
batch command. Choose each of the nine methods and four additional selectors
**one at a time**, in order. Run the corresponding invocation once per entry.
Before and after each, record network absence (including the harness's
`requireNoNetworks` where exercised), microphone state and package identity.
Keep the command, runner output and fresh artifacts in a separate unused
external directory per invocation, including failures.

```powershell
$pkg = 'io.github.ngoroth.offlinetranslator'
$runner = "$pkg.qa.test/androidx.test.runner.AndroidJUnitRunner"
$class = "$pkg.conversation.ConversationSpeechContinuityTest"
$methods = 'thirtySeconds','fiveMinutes','overload','longSilent','longSpoken','shortControls','humanControls','boundaries','extendedSpeech'
$selectors = @(
    'conversation.ConversationScreenTest#incompleteTurnRetainsOriginalAndOffersRestart'
    'conversation.ConversationScreenTest#narrowFontTwoPanelKeepsSpeakerStopAttributionAndRecoveryTouchableWhileTextScrolls'
    'speech.AndroidSpeechPcmWriterNativeTest#writerPreservesExactLittleEndianPcmAndClosesAtEofWithoutPadding'
    'speech.AndroidSpeechPcmWriterNativeTest#cancellationReleasesWriterEvenWhenConsumerRetainsDuplicatedReadFd'
)

$entry = Read-Host 'Enter one method name or one additional selector, exactly as listed'
if ($entry -cin $methods) {
    adb -s emulator-5572 shell am instrument --user 0 -w -r -e class "${class}#$entry" -e runSpeechContinuity true $runner
} elseif ($entry -cin $selectors) {
    adb -s emulator-5572 shell am instrument --user 0 -w -r -e class "$pkg.$entry" $runner
} else {
    throw 'No matching QA selector'
}
```

Require zero transport exit, final `INSTRUMENTATION_CODE: -1`, `OK (1 test)`,
no skip, failure, masked assertion or omitted case. Only the new five-minute
and saturation cases have a 1,800 s **per-case** watchdog, including pacing,
inference, output and settlement; keep the previous 240 s turn watchdog
elsewhere. Retrieve evidence even on failure. From the fresh invocation
directory, use the first command for continuity and the second for compact
screen renders when present:

```powershell
adb -s emulator-5572 exec-out run-as io.github.ngoroth.offlinetranslator.qa tar -cf - files/conversation-proof/continuity > continuity.tar
adb -s emulator-5572 exec-out run-as io.github.ngoroth.offlinetranslator.qa tar -cf - files/conversation-compact-proof > compact.tar
```

Verify archive contents, freshness and digests, not just exit status. Retain
sanitized errors, `events.jsonl`, actual frames, captures, per-request
`<id>-<ordinal>.wav` files and `<id>-clips.json` in order. Do not count
earlier selector directories in cumulative archives as new evidence.

#### V2 — sustained speech and independent grading

- `thirtySeconds`: `off-en30` and `on-en30`, each followed by `-next` using
  `ennext`. Require one EN→RU briefing opening, left at the blue door,
  seventeen printed maps, no lift and the first group's tour ending once in
  order. Silent means no synthesis, clip or presentation.
- `fiveMinutes`: `on-en300` uses the entire unchanged WAV **as one spoken
  turn**, not ten turns, then `-next` using `ennext`. Require all ten sections,
  including the green kiosk/workshop and fence in the middle and the eastern
  door, forty seconds and **do not lock the latch** at the end.
- Frame each source independently with 8,000 leading and 48,000 trailing
  silent samples outside the source. Schedule 512 samples per 32 ms in real
  time, including the true partial last read. Do not compress time, omit
  samples, reset at section boundaries or pace to inference. Record schedule
  and reader lag separately. Require repeated useful recognition during
  capture, one natural closure after all active speech, one directed row,
  complete translation then enabled speech, and exactly one fresh message
  about the train tomorrow at seven.

Run the offline controls, then check the retained `fiveMinutes/events.jsonl`:

```powershell
python -B -m unittest discover -s tools/android -p test_verify_conversation_facts.py -v
python -B tools/android/verify_conversation_facts.py $events
```

The checker compares contiguous displayed blocks with the completed `on-en300`
row. Require **both** Original and Translation to pass **30/30 and 6-left**
(exit 0). Each numbered section protects direction (D), quantity/time (Q) and
prohibition (N). `6-left` is a separate mandatory check between the 240 m
instruction and the shortcut: the garden **and** the old stone wall must be on
the walker's left, not the walker on their left. It never changes either score.

Exit 1 requires manual review. Use the field and section ID to compare the
passage with `test-data/corpus/listening-latency/en.txt`. For 7N check the ban
on reserving the front bench; for 8N check the ban on **refilling glass**
bottles. Missing, repeated, reordered or unfamiliar wording is not a pass.
Exit 2 means invalid evidence or a failed control; do not use the score.

The offline tests include independent distortions of all 30 facts, accepted
paraphrases, reversed and incomplete spatial relations and incomplete evidence.
For the archived run3 wording only, append `--controls` for five additional
in-memory substitutions. Expect Original 30/30, Translation 28/30 (7N, 8N)
and a separate Translation 6-left review, even when all controls succeed.
Pattern matches do not certify unrestricted meaning, raw ASR quality or audible
output. Keep the independent ledger and listening assessment below.

For each opening build an independent ledger, using zero-based, end-exclusive
coordinates. Do not derive starts from total size, assume a fixed onset, use
the production splitter as oracle or assume a part or clip count.

1. Match reader offsets, cut reason, ordinal, admission and effective recognition
   bytes against the independently framed source and observed owned bounds.
   Check every sample, including seams and partial reads. Count joined storage
   once. Check pending interval and backing identity; count matched reuse once,
   audit discarded attempts separately. No gap, replay, unaccounted retained
   sample or excluded active briefing sample (`abs(sample) ≥ 100`). Account
   separately for idle silence, outer context, VAD lookahead and post-closure
   samples. Derive outstanding bytes from admitted samples less transfers
   to the active request; reconcile `queuedBytes`, `peakQueuedBytes`, reader
   storage and terminal reserve.
2. Check final clock provenance, capture release, ordered raw results,
   Original, translation ranges and results, target and row state. No ordinary
   provisional row. Reconstruct Original from every effective recognition
   result. Require direction agreement. Cover all non-whitespace source once
   in order with successful translation inputs. Count failed parent ranges
   separately; no successful range replay. Reassemble all target results in
   order, trimming seams and using one space for RU/EN. Reject clipped fields.
3. Concatenate every speech request to recover the target exactly. Match
   accepted PCM, nonzero audio, actual presentation, completion and drain
   to every indexed WAV. No translation before release and complete recognition,
   no speech before complete translation, no microphone between calls or before
   final release. Record first presentation and final drain separately from
   reopening. Compare estimated last active input to first sound against the
   two-second goal. Disclose missed timing and measurement provenance; fixture
   timing is not a measured microphone clock.
4. Grade each of the 30 cues by window and category **separately** at raw
   recognition, displayed Original, translated meaning and audible output.
   Record correct, incorrect, missing or duplicated and first divergence;
   mark unassessed audio pending, not correct. Grade the first three cues
   for both short variants, audio not applicable when silent. Inspect section
   order, beginning, middle, end and every handoff beyond the cues. Report
   model errors separately from transport loss. An incorrect fact, missing
   section, repeated or omitted material, or incomplete delivery cannot count
   as preserved. No assumption of perfect recognition.

#### V3 — real backlog saturation

`overload` is the only unpaced stress input. Stream unchanged lecture PCM
cyclically in bounded reads with real capture, Whisper and speech enabled.
Let the first committed decode succeed. Hold the second in the QA wrapper
until the production 16 MiB waiting queue refuses a cut. Fail if the reader
closes early or two complete passes do not saturate it. No smaller quota,
giant concatenation, production delay or deliberate out-of-memory condition.

For `drain`, show the exact queued byte sum, refusal interval and end of the
positive read. Require no more reads, actual reader release, visible recovered
first text and Stop available with Start blocked **before** unblocking.
Release the gate in `finally`. Match all admitted samples and the separate
reserve from the refused cut through read end, including lookahead and the
read remainder, exactly once in order. Require one incomplete row refreshed
with every successful result, no translation, output or automatic reopen,
then explicit Start and clean `drain-next`. For `drain-stop`, press Stop
while blocked. Require frozen recovery, no late tail, publication or restart.
Record intentional revocation separately from a completed drain. This is
foreground recovery in RAM, not saved history or a guarantee against stalls.

#### V4 — rendering and System boundaries

Inspect actual renders for active, waiting, speaking, draining, stopped/error,
restarted, current and previous states. Exercise the normal viewport and
320 × 360 dp at 2× font scale in Russian. Scroll both long fields to real
middle and final lines and back. Check order, Original selection, accessible
incomplete label, no clipping or overlap, visible attribution, speaker and
session controls with at least 48 dp targets, Stop during drain and enabled
Start after settlement. Check a prior typed failure leaves no stale message.

In `files/conversation-compact-proof/` inspect the PNGs `idle`, `active`,
`wait`, `speaking`, `normal-{prior,draining,stopped,restarted,stop-during-drain}`
and `compact-{draining,stopped,restarted}`. Compare every combination of
`{normal,compact}-{current,previous}-{original,translation}-{begin,middle,end}`
with the corresponding text, not just the first visible block.

Require both kernel pipe selectors. H2 covers sequential System recognition
requests (≤240,000 samples including context, 30 s deadline per request),
writer and terminal completion, and platform-limited System speech through
controlled clients. Neither those checks nor a successful pipe write establish
installed-service behavior or remote consumption. Do not grant mic access.

#### V5 — paired regressions

Compare by input hash and actual rows to `D/<method>.tsv`, the raw method
events and `D/paired.tsv`, not just summary counts.

- `longSilent`, `longSpoken`: RU and EN 13/14/15/18 s and 1.2 s pause,
  each followed by the corresponding next train turn. Match retained PCM,
  closure, direction, useful overlap, and family/park → square/museum →
  fountain stop → huge painting behind glass → blue elephant once in order.
  Require one complete translation, no silent output and all spoken audio.
- `boundaries`: use the run6 modified `en18` (for samples `[80000,176000)`
  with magnitude below 100 add 128 on even indices and subtract 128 on odd).
  Require one joined decode and `uncut-next`. The former `limit` case is
  `ru18` twice back to back: now **one successful turn with both repetitions**,
  then `limit-next`, not a duration error or proof of overload. Keep the
  2.4 s late continuation (`enpause` plus 19,200 silent samples at 163,200),
  zero busy admission and a fresh train turn. Check mute during recognition
  and Stop during live work; no extra or missing turn.
- `shortControls`: all 27 pinned singles/doubles, triple separately, spoken
  variants and next turns. Match short capture hashes and closure, one
  effective decode without extra wait, 20/20 singles and 7/7 doubles through
  captured replay, raw recognition and Original. Preserve genuine repeats,
  no new translation duplication. Report source-only errors and the known
  triple 3→4 separately; no worsening.
- `humanControls`: pair timer, come, right and aisle with `R/device/V1` and D.
  Keep waveform identity and report every reference error even if unchanged.
  No new loss, direction, number or negation error. Isle is not aisle.
- `extendedSpeech`: two opposite-order control/early pairs per language for
  7.8 s (`[163200,288000)` of the corresponding paused input: fountain,
  painting behind glass, blue elephant) and the split 18 s story. On the same
  APK only the test listener declines pending recognition for controls.
  Require identical PCM, closure, direction, Original, translation and meaning
  within each pair. No speculative control; early attempts start before closure
  and reuse matching audio after closure. Report every early-minus-control
  latency change and require a negative paired median separately for medium
  and split inputs. Speed cannot compensate for lost speech.

#### V6 — restore even after failure

Join all QA work and preserve evidence externally. In `finally`, remove **only**
the initially absent packages successfully installed by this attempt, test
first. Check each outcome independently:

```powershell
adb -s emulator-5572 uninstall --user 0 io.github.ngoroth.offlinetranslator.qa.test
adb -s emulator-5572 uninstall --user 0 io.github.ngoroth.offlinetranslator.qa
```

Confirm both absent, ordinary APKs, settings, models, grants/app ops and
foreground unchanged, no capture and still disconnected against V1. Index
all evidence by SHA-256. Missing evidence, drift or incomplete cleanup blocks
acceptance. Repeat affected host checks, fresh assembly, isolation, device
proof, cleanup and listening after any runtime, proof, input or binary change.
Never mix candidates.

#### Human listening — separate acceptance gate

A person must listen to the new candidate's ordered WAVs for the spoken 30 s
and five-minute briefings, doubled `ru18`, uncut `en18`, all ten `longSpoken`
cases and their respective next turns. Record a per-case verdict against the
displayed Translation and V2/V5 references: meaning, seams, repetitions, final
words and next-turn separation. Identify source or translation errors separately
from missing or inaudible speech. Keep audible acceptance blocked until recorded.
Callbacks, waveforms, another recognition pass or an older compilation cannot
supply that verdict. Injected PCM does not qualify microphone acoustics,
phone speed, every language or a real System provider.

### Optional Conversation speech output and actual capture status

For the bounded output-control checks, prepare pinned RU/EN Whisper and VAD,
the selected Tencent model, genuine offline System voices and the existing Piper
RU/EN voices. The unavailable-Piper case also uses prepared Whisper/Tencent
EN↔NL; it must not install or pretend to support a Dutch Piper voice. Verify no
active networks. Install and record the exact current app/test APK hashes, keep
one device operator, and run:

```powershell
pwsh -NoProfile -File tools/android/run-device-gate.ps1 `
  -Adb $adb -Device emulator-5554 `
  -CaseList 'io.github.ngoroth.offlinetranslator.runtime.ConversationSpeechOutputNativeTest,io.github.ngoroth.offlinetranslator.runtime.SharedLanguagePairNativeTest#speechOutputChoiceKeepsTheLiveOwnerAndPersistsSilentTurnsAfterReopen,io.github.ngoroth.offlinetranslator.runtime.SharedLanguagePairNativeTest#unavailablePiperEnableKeepsTheSelectedPairAndCapturesAnotherSilentTurn' `
  -EvidenceDir "$env:TEMP/conversation-output-$([Guid]::NewGuid().ToString('N'))"
```

The direct-owner cases use production Whisper/VAD/Tencent/System/Piper and fixed
paced capture, with only narrow test-local observers. Inspect
`files/conversation-speech-output-proof/{system-offline,piper}.json`: actual
translated silent turns with no output preparation/request, genuine new-turn
speech after enable, fixture capture closure and paused PCM delivery before
playback, mute during in-progress output, retained session/text, fresh capture
for another silent turn, and stopped state. System evidence includes genuine local
non-silent PCM and SDK stop; Piper observes its actual production playback start
and joined continuation. These are not physical microphone/speaker measurements
or translation-quality qualification.

The focused Home/Route cases click the actual toggle, preserve the live capture
owner, reopen with output still off, and continue after unsupported Piper enable
without changing the selected backend/pair. Inspect idle, active, translation
wait, playback wait and silent resume in their new
`files/whisper-recognition-proof/conversation-output-*-ui.{png,txt}` artifacts;
do not confuse them with old proof files or only an isolated composable.

For supported RU/EN Piper with missing/damaged voice data, verify the separate
resource-recovery boundary in `ConversationViewModelTest`, especially
`missingPiperVoiceRecoveryPreparesOnlyAfterStopAndRequiresExplicitEnable`.
Failed enable must retain its real missing-voice reason and silent capture;
preparation is rejected while active, then explicit Prepare after Stop includes
the selected voice resources while effective/saved output stays off. Later
enable must succeed only once local voices are ready. Ordinary silent Prepare
must still omit voices; failed voice recovery and background cancellation must
not prevent a later silent Start when base resources remain usable. The matching
`ConversationScreenTest#missingPiperVoiceShowsActualReasonAndPreparationBecomesEligibleOnlyAfterStop`
checks actual reason and active-to-idle recovery eligibility. These controlled
boundary tests do not claim a network download or missing-voice device run.

Run `ConversationScreenTest` through the same runner separately. Also inspect the
actual full MainActivity/Home window in portrait, landscape and font scale2.
Only committed parts of the current utterance and a private Whisper attempt
during extended silence can overlap capture. If speech resumes, discard the
pending result. No later utterance is queued. Observe microphone release before
terminal recognition, translation and playback; fresh capture only after the
last output releases or after translation in silent mode; both speaker states
and failed-enable recovery. Check the pinned status panel, touch targets, Start/Stop, recovery
and attribution while content scrolls. The compact 320×360 dp, 2× font case
writes isolated Compose renders to `files/conversation-compact-proof/`; inspect
the neutral idle, sage active and sand wait states separately from the Home proof.
The microphone cue follows fresh active capture, not phase alone; neutral
completion text must not claim audible playback. Keep meaningful assertions and
fixed fixtures unchanged when a model gives an undesirable result.

Pull proof before cleanup; stop all recording/playback and restore the verified
current baseline, including raw settings before an older APK, private/external
state, grants, locale, font, orientation and connectivity. Verify restoration and
declare the exact serial free before another operator uses it.



First exercise **Prepare languages through the actual app UI**. Record missing, unsupported, scheduled, failed and ready states; Start must not become ready merely because a download was scheduled. Open the actual selected engine's voice-data installer when necessary. Do not replace consumer preparation evidence with preinstalled resources from a helper.

For explicit System recognition, select the installed service in advanced Settings and Apply. Admission requires the canonical Google component in `AndroidRecognitionServices` and a singleton CURRENT signer `d22cc500299fb22873a01a010de1c82fbe4d061119b94814dd301dab50cb7678` or `7ce83c1b71f3d572fed04c8d40c5cb10ff75e6d87d9df6fbd53f0468c2905053`; there is no version allowlist. Wrong components/unknown current signers must remain incompatible. Verify version-only, update-time-only and trusted-signer changes invalidate stale preparation/inventory and release no PCM before fresh readiness, including before package broadcasts arrive. Readiness requires both selected local languages actually installed, not merely online/supported/pending. Check that Close discards the draft, Reset restores the designated route, restart preserves Apply, and an unavailable saved component remains repairable. Inventory and offline request parameters do not certify future provider/network behavior; the signed Google implementation is trusted to honor its offline contract, not sandboxed by this app.

When a qualified selected language is missing, use **Install recognition language data** from Conversation. Observe the actual provider confirmation, cancel once, then use a fresh explicit action to confirm one missing locale. Return must remain nonrecording and only freshly check inventory; supported/pending/download-success are not both-installed readiness. Reuse existing packs and select an additional supported missing language rather than deleting prepared RU/EN. Generic Prepare must not await Google's known nonresponding SDK download callback. The default designated route keeps its separate native preparation semantics.


After that public preparation check, the existing selected-resource inventory preparation can run:

```powershell
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.runtime.AndroidConversationRecognitionNativeTest#prepareSelectedLanguages' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
```

Preparation can download resources and requires connectivity. It is separate from the offline proof. Preserve the original provider errors; do not retry or swap fixtures to turn a failure into a pass.

## Selected-pair checks

Follow [TinyASR device qualification](#tinyasr-device-qualification-100) and [Build and run](../../README.md#build-and-run). Choose the pair and use **Prepare languages**. RU/EN recognition is bundled. The capture detector, other recognition packs, translation models and offline voices are separate resources. Wait until preparation completes before disabling networking. A legacy method name does not establish which engine ran. Verify the actual backend and prerequisites before using any historical test as release evidence.

```powershell
pwsh -NoProfile -File tools/android/run-device-gate.ps1 `
  -Adb $adb -Device emulator-5554 `
  -CaseList 'io.github.ngoroth.offlinetranslator.runtime.SharedLanguagePairNativeTest#whisperUsesSelectedPairAndRealOfflineVoicesInBothDirectionsForDutchEnglishRussian' `
  -EvidenceDir "$env:TEMP/whisper-ui-$([Guid]::NewGuid().ToString('N'))"
```

It preserves fixed-fixture screenshots/semantics under
`files/whisper-recognition-proof/`; inspect the actual default/large-font and
landscape surfaces. Inspect all six source/direction/translation outcomes rather
than treating COMPLETE as a translation-quality or physical-audio assertion.
Use the existing System TTS proof with `systemTtsLanguageIds=en,ru,nl` for genuine
offline voice/non-silent PCM/completion/interruption evidence.

```powershell
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.speech.SystemSpeechOutputNativeTest#allSelectedLocalesHaveGenuineInstalledOfflineVoiceAndCompletedPcm' -e systemTtsLanguageIds 'en,ru,nl' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
```

The optional argument selects only those fixed fixtures and rejects unknown or
missing fixture IDs. Without it, the existing full-catalog gate is unchanged.
Do not advertise this selected three-language run as full-catalog qualification.

### Isolated evaluator translation preparation

The `engine-sherpa-model-smoke` evaluator uses real Tencent translation for its
translation/full-pipeline/stress stages. It no longer includes ML Kit or its
badge. Build both evaluator APKs with the verified Sherpa and Piper AARs and
the Tencent and Mozilla native distributions. Assembly neither downloads
weights nor executes inference.
The evaluator has a separate application ID and private storage, so prepared
production-app weights do not establish evaluator readiness.

Its explicit `PreparationTest#preparesIsolatedProviderModelForBothDirections`
requires validated Wi-Fi and sufficient private storage for the pinned
1,348,432,160-byte Hy-MT3 Q4_K_M model plus installation headroom. It prepares and
initializes the real Tencent provider, exercises RU↔EN greetings and records the
model identity in preparation evidence. Run this online preparation before
offline translation stages. `verifyTranslator` is an opt-in device workflow,
not an ordinary host gate: it explicitly enables connectivity for preparation,
then disables it for feature/candidate execution under its existing ownership
and restoration protocol. Arrange device use and downloads first.

Offline evaluator and migrated app integration tests still require local
initialization at cold Tencent boundaries: `prepareLocal()` verifies installed
weights and initializes JNI without downloading or repairing them. Offline
checks prohibit installers and network-capable `prepare()`, not this local-only
initialization. Controlled stress initialization precedes its measurement clock;
the existing thresholds remain unchanged. Missing/corrupt bytes fail and require
a separate explicit online preparation action.

Keep the original evaluator corpus, selected speech resources, semantic/latency
assertions and measured failures. Tencent's size, experimental meaning errors
and unqualified phone performance still apply; replacing the translator does
not make previous ML Kit evaluator results current or passing. Translation-free
Whisper and Piper boundary checks below do not require a Tencent model download.

### Isolated offline Whisper and Piper smoke

Build **both** APKs after preparing the official Sherpa 2.0.2 and Piper
Phonemize 1.5.9 AARs and the verified Tencent and Mozilla native
distributions. The copied UI regression tests need Mozilla on the test
classpath; these speech smoke cases do not use either translation backend.

```powershell
.\gradlew.bat :engine-sherpa-model-smoke:assembleModelSmoke :engine-sherpa-model-smoke:assembleModelSmokeAndroidTest --offline --console=plain
```

Record the SHA-256 of each APK, install them on the isolated offline emulator,
and confirm the installed identities. Use the package
`io.github.ngoroth.offlinetranslator.modelsmoke` and runner
`io.github.ngoroth.offlinetranslator.modelsmoke.test/io.github.ngoroth.offlinetranslator.modelsmoke.EvaluationInstrumentation`.
Stage the three Whisper Small INT8 packages and complete RU Denis/EN Joe
package trees, each under its catalog package ID. For `rawWithMetadata`, verify the
download against `archiveSha256`, append the decoded `suffixHex` bytes to the ONNX
file, and write `sidecarText` as UTF-8 without a BOM or newline conversion to
`tokens.txt`. Do not use the old Sherpa evaluation archives for these two voices. Verify file sizes and SHA-256
against `engine-sherpa/src/main/assets/speech-models.json`. Use a binary
subprocess stdin stream to `adb -s emulator-5554 exec-in run-as
io.github.ngoroth.offlinetranslator.modelsmoke tar -xf - -C files/<owned-input>`
(create the destination first); do not use `adb shell` stdin. Verify the staged
hashes and pass `/data/data/io.github.ngoroth.offlinetranslator.modelsmoke/files/<owned-input>`
as the canonical path, not the alias `/data/user/0/...` sometimes returned by
shell `realpath`. Leave the on-device verified import checks enabled.

Select these two methods together, not their entire classes:

```powershell
$pkg = 'io.github.ngoroth.offlinetranslator.modelsmoke'
$runner = "$pkg.test/$pkg.EvaluationInstrumentation"
$inputPath = "/data/data/$pkg/files/<owned-input>"
$whisper = "$pkg.WhisperLanguagePairNativeTest#selectedPairProducesItsOwnTranscriptAndRejectsInvalidConfiguration"
$piper = "$pkg.PiperVoiceNativeTest#selectedRussianAndEnglishVoicesStreamOfflinePcm"
& $adb -s emulator-5554 shell am instrument -w -r -e class "$whisper,$piper" `
  -e whisperModelInput $inputPath -e piperModelInput $inputPath $runner
```

Verify no active networks and require two actual passes, no skips/failures,
instrumentation code `-1` and zero transport exit. The unrestricted English
fixture must report `en`; excluding English with `nl,ru` must report one of
those two codes, not `en`. Invalid lists and forced language combined with
automatic candidates return an empty result; there is no completion echo.
Both Piper voices must deliver non-silent, valid 22,050 Hz PCM in callback
chunks whose aggregate matches returned audio. Raw silence can still cause
Whisper hallucinations; a separate production VAD check must prove silence
does not admit a turn.

For Piper first-use evidence, use an isolated target with no published
`no_backup/piper-phonemize-1.5.9` tree. Seed a sentinel under
`no_backup/.piper-phonemize-1.5.9.partial` before the combined invocation above.
Verify the complete published AAR asset tree and no staging residue. Force-stop
only the isolated target and repeat `$piper` alone; verify the published
directory's device/inode and mtime are unchanged. Then force-stop again,
preserve the valid tree and replace it temporarily with an incomplete tree
missing mandatory eSpeak data. Invoke
`PiperVoiceNativeTest#nativeInitializationFailureRemainsTerminalInProcess`
with `-e piperModelInput $inputPath -e runPiperInitializationFailure true`.
The same new process must report initialization failure twice without opening a
voice or emitting PCM. Restore the preserved tree even if the case fails.

For evaluator PCM evidence, stage a fresh UUID `files/evaluation/<runId>/`
containing `models.json` with only the two exact TTS entries from
`test-data/model-sets/baseline.json` and their fully verified file trees at
`models/<candidate-id>/`. Select
`PiperVoiceNativeTest#evaluationVoiceSynthesizesBothPinnedVoicesOffline`
with `-e runId <runId> -e phase smoke -e candidate vits-piper-ru_RU-irina-medium`.
The evaluator selects Russian explicitly and resolves English via its baseline
lookup. Require exactly one pass, `HARNESS_COUNTS run=1 failed=0 skipped=0`,
instrumentation code `-1` and zero transport exit. Retain the per-voice reports
and WAVs: positive actual callback sample count equals the report and decoded
22,050 Hz WAV counts for both voices. The smoke uses warmup synthesis, not the
performance gate. Keep these results separate from a benchmark, ARM device
check or general quality/latency claims.

### Bounded emulator evidence — 2026-10-22

This dated section describes the original ML Kit-containing candidate, not the
current Tencent-only build or a passing run of today's selectors.

The evaluated debug candidate is `offline-translator-whisper-883a48c6.apk`
(SHA256 `883a48c6a5f0c137544922033c07eaf956a2a0f7f83c845ee12744fb83d9762d`,
version0.1.1/code2), intended to update the existing debug-signed
`com.example.offlinetranslator` without clearing its data.
These are x86_64/API37, CPU4, 8GiB-emulator observations, not ARM64 phone qualification.

All six selected-pair directions completed through actual VAD/Whisper/ML Kit/System
output, and the real no-speech control created no accepted turn. The semantic
gate nevertheless **fails**: `nl-fleurs-test-1.wav` produces `Valkers` instead of
`varkens`, changing the subject of the sentence. The expected meaning remains in
the test; it was not replaced with the erroneous transcript. Original full PCM
recognizes the word correctly, but both the actual VAD slice and a bounded
restored-prefix comparison retain the error. No speculative production padding
or model change was applied. Existing ML Kit meaning problems remain separate.

Real same-turn JNI-stack witnesses bracketed Stop, Clear, foreground cleanup,
pair disposal and rejected busy-backend save. Joined cancellation invoked neither
real MT nor real output; subsequent explicit starts and existing Piper output
executed. Genuine System voices produced non-silent local PCM and completed or
stopped for English, Russian and Dutch. The unrelated full legacy-ASR control
could not start because its GigaAM/tiny/LID resources were not installed; it is
not reported as a native execution pass.

Warm native language-step observations were34.6–35.8ms with one encoder and one
transcription. A single EN→RU Piper turn reported1997ms from its paced-fixture
end marker to measured AudioTrack presentation. Other recovery fixtures had end
markers later than output and therefore invalid/null intervals; System onStart
remains phase-only. Neither those intervals nor ASR-only timing establish the
overall six-direction2000ms goal.


## Tencent-specific preparation and native checks

Run explicit Tencent native preparation before the host gate; see [CONTRIBUTING](../../CONTRIBUTING.md). Host builds verify the existing native pin and do not download weights. Fresh setup with both providers requires an explicit selection; Reset selects Tencent. On an authorized fresh app state, confirm no transfer on entry, then press Prepare on validated Wi-Fi. Observe separate download, verification and loading stages and no implicit microphone start; verify the exact [Hy-MT3 pin](../../engine-tencent/THIRD_PARTY.md), absence of Hy-MT2, and offline inference after force-stop/reopen. Transfer completion alone does not imply readiness. Conversation also needs the selected recognition and output resources.

For migration, use an explicitly authorized isolated device state and an exact same-signer prior APK with a working pinned Hy-MT2. Keep app data across the candidate install. With networking disabled, verify old-weight inference, both update cards and the loaded Hy-MT2 attribution/Terms. Try Update and confirm the Wi-Fi error leaves inference usable. Then interrupt an actual Wi-Fi transfer before activation and reopen offline; attest the unchanged Hy-MT2 digest and useful inference. Retry and complete with about 1.37 GB free beyond the old model. Verify the final Hy-MT3 digest, exact Hy-MT2 retirement, unchanged settings and speech inventory, both cards gone, Hy-MT3 Terms and offline inference after another actual force-stop/reopen. Keep render and positive method-completion receipts tied to exact APK hashes, configured network and model identity. This is distinct from host simulated rename-boundary coverage.

For update-card render evidence, use the signer-verified candidate debug app and test APKs on the authorized device. Run `tools/android/run-device-gate.ps1` with these two method selectors and retain positive completion for both:

- `io.github.ngoroth.offlinetranslator.translation.TranslationScreenTest#tencentArtifactUpdateCardShowsProgressAndRetryWithoutReplacingTranslate`
- `io.github.ngoroth.offlinetranslator.conversation.ConversationScreenTest#tencentArtifactUpdateIsSeparateFromStartAndUsesActiveModelTerms`

Separately, inspect the actual candidate UI offline with pinned Hy-MT2 and the selected speech resources already ready. Capture the idle Conversation offer, press Start and capture the active transcript with the entire card absent and Stop available, then press Stop and capture the same actionable offer restored. Use the idle Text offer as the unchanged control. Do not download speech resources or capture user speech for this proof. Inspect Update and Retry on both routes: both edges must align with the card's inner width, and the primary route action must remain in place. Touch-target or click assertions alone do not prove alignment. Tie the captures and method receipts to the exact installed APK hashes, network state and model identity.

The pre-implementation host comparison used all 56 frozen [translation cases](../../test-data/corpus/translation/v1/) on both exact model pins. Blinded, AI-assisted review reported 11 versus 7 substantial meaning flags and 15 versus 13 minor flags (Hy-MT2 to Hy-MT3), with one ambiguous case per model. RU↔EN stayed at 4/24 flagged; improvements and regressions both occurred. This is a limited host regression screen, not Android behavior, general quality or a speed/RAM claim.

After real UI preparation, verify no active networks and restart the app. The new app instrumentation selectors are:

```powershell
pwsh -File tools/android/run-device-gate.ps1 `
  -Adb $adb -Device emulator-5554 `
  -CaseList 'io.github.ngoroth.offlinetranslator.runtime.TencentTranslationNativeTest,io.github.ngoroth.offlinetranslator.runtime.AndroidConversationRecognitionNativeTest#preparedOfflineTencentRussianEnglishConversation' `
  -EvidenceDir "$env:TEMP/tencent-app-$([Guid]::NewGuid().ToString('N'))"
```

The Text scenarios use the real selected registry/owner/JNI with a runtime restart, cancelled request join, owner replacement and no late delivered text. A runtime reconstruction is not itself OS force-stop/process-restart evidence: additionally force-stop/reopen through the actual app. The Tencent Conversation selector explicitly creates the Tencent provider, real selected System recognition and observed non-silent local System speech for fixed RU/EN synthetic functional input. It is not an ML Kit result, natural-speech claim, full semantic qualification or a substitute for rendered Stop-mid-generation evidence. Retained Sherpa/Piper combinations need their actual installed readiness and separate execution; no speech inventory expansion is implied.

`engine-tencent/src/androidTest/.../TencentNativeRuntimeTest.kt` adds real JNI request isolation, approved newline equivalence, Unicode/NUL/literal-marker input, persistent cancellation/reset and original input-limit coverage. Its `frozenChineseToThaiCompletesWithStrictUnicodeAndRetainsNameTimeAndPrice` regression uses the exact frozen Chinese fixture that failed with InvalidEncoding under unconstrained greedy. It requires a successful complete strictly decoded Thai result and tolerant Anna/08:30/25-euro fact checks, allowing Thai digits, common name transliterations and numeric time formatting rather than a sentence snapshot. Successful native return requires the allowed EOS, not partial output. Script/fact checks do not certify target-language confidence or full semantics, including the platform question, price basis or negation.

Additional JNI cases compare a leading-LF input with a cold runtime after warming the same target with unrelated text, and cancel after observing `nativeTranslate` on the worker's stack. After the cancelled worker joins, the next translation must match its pre-cancellation bytes.

Assemble the separate library instrumentation APK with `:engine-tencent:assembleDebugAndroidTest`, install it under the same exclusive owner and pass `-e modelPath <absolute readable pinned GGUF path>` using the [pinned model identity](../../engine-tencent/THIRD_PARTY.md). Select `io.github.ngoroth.offlinetranslator.tencent.TencentNativeRuntimeTest#frozenChineseToThaiCompletesWithStrictUnicodeAndRetainsNameTimeAndPrice` for the regression or the whole class for all native checks. This suite never downloads weights; invalid/missing model or incomplete instrumentation fails rather than assuming PASS. It does not alone prove in-decode cancellation; retain actual native callback and app Stop evidence for that claim.

Record exact model/runtime/native-AAR/APK identities, both packaged ABIs and 16-KiB LOAD alignment. Separate all-240 execution/target-language evidence from the fixed 34-direction semantic sample. Freeze source fixtures before generation, retain failed/UNKNOWN outputs without replacement, and use a separately pinned host-only FastText lid.176 evaluator (target top1 confidence at least 0.80 and margin at least 0.20); do not bundle it or equate language identification with meaning. Semantic checks need bilingual reasoning for negation, invented names, numbers, prices, times and role relationships. Chinese target assessment also needs Simplified-script checks beyond a `zh` classifier label.

The pinned runtime uses deterministic strict UTF-8-prefix-constrained greedy decoding, not the earlier unconstrained greedy policy. Preserve eligible greedy maxima/ties; otherwise choose the highest-logit eligible token before commitment without retrying inference. Valid split scalars/NUL remain supported, invalid/impossible prefixes are ineligible, and EOS120020 is allowed only at a complete scalar boundary. No output repair, replacement decoding, byte dropping, model/prompt change or provider fallback is involved. Bounded context and explicit token/output/no-eligible-candidate failures remain; no truncated success is permitted. Original source remains displayed unchanged; only Tencent inference normalizes CRLF/CR to LF.

The following revision3–5 execution and memory/interruption observations are
historical evidence from before ML Kit removal, not results for the current APK.
Retain their failures and original provider/recognition paths without relabelling
them as current qualification.

Corrected revision4's actual-app run completed **all 240 distinct directed pairs with zero execution failures**, using the unchanged 16 source fixtures and pinned Q4_K_M bytes. The unchanged FastText control yields **236 PASS / 4 FAIL**: es/it/th/tr→id all have Indonesian top1, but confidence below 0.80 despite sufficient runner-up margins. These remain failed confidence checks, not proven wrong-language outputs. The frozen 34-direction semantic sample remains **26 PASS / 8 FAIL** with actual source/output bytes and bilingual reasoning retained. Separately, hi→zh changed tomorrow to yesterday. The disclosed model-fidelity and confidence limitations are accepted only for experimental additional-provider use; they are not technical PASS or whole-iteration/phone acceptance.

Retain revision3's **239 completed / one zh→th InvalidEncoding execution failure** as historical evidence, not the current execution count. Corrected revision4's actual x86_64 JNI suite passed all three methods, including the frozen zh→th regression; its Android C++ smoke passed canonical prefix boundaries, real EOS output, reuse, abort/join and reset. The recorded completed raw corpus had SHA-256 `c4870d289219fc75a2613017aee4f39d5636ec610a613ebc6ca7f6140f5c653b`. The original continuing review/validation artifact at `docs/workflow/archive/2026-10-20-0230-tencent-local-translation/reviews/tencent-local-translation.md` is unavailable in this checkout. This historical summary does not replace that artifact or establish current qualification; keep older failures and scoped acceptance separate when recording new source/build identities and qualification results.

Keep memory and interruption environments distinct:

| Observed emulator profile | Retained observation | Qualification boundary |
| --- | --- | --- |
| Original 4-GiB, Tencent + Sherpa/Piper | Android LOW_MEMORY during instrumentation and visible foreground startup | That complete speech combination remains unqualified on this profile. |
| Original 4-GiB, system speech + Tencent | Earlier output initialization failure; corrected-build synthetic ASR→MT Stop probe later reached native translation and joined with an INTERRUPTED turn and no delivered translation | The Stop probe does not establish completed system TTS on this profile or erase the earlier failure. |
| Explicit 8-GiB cold boot, corrected-build bounded no-interruptions DND diagnostic | Synthetic RU/EN system recognition/Tencent/local system output completed in both directions; Sherpa/Tencent/Piper completed RU→EN | Not ordinary-notification behavior, 4-GiB compatibility, phone acoustics or a sole-cause diagnosis. Original DND policy/access was captured and restored exactly. |
| Selected 8-GiB cold boot, ordinary DND-off and verified network absence | System RU↔EN ASR→Tencent→local TTS completed with actual non-silent synthesis; installed-ready Sherpa/Tencent/Piper completed RU→EN. After parent-observed OS force-stop/PID termination, one new process completed new Text and full System-speech Conversation in the same real MainActivity. | Fixed synthetic PCM capture only; no notification/focus override, real-microphone, acoustic, all-16-spoken-language, 4-GiB or phone claim. Raw helper failures and earlier diagnostics remain retained. |

Keep the original sampled-entry-only Stop probe separate from corrected revision4's actual native-entry/exit, blank interrupted result and awaited join evidence. Corrected Text HOME/reentry positively observed the Activity STOPPED, retained the original source and delivered no old result; the older unconfirmed-background attempt is not that proof. Finishing during translation and reopening removed the GGUF mapping without delivering the old Text result. The Text footer is disabled Translate while busy, not Stop: only the actual Conversation Stop action supports that claim.

Revision5 also passed actual-playing Conversation Stop, HOME/whole-Activity STOPPED and reentry, and language disposal through the real MainActivity/root. A bounded external SDK debugger observer recorded the non-silent/head-progress-guarded Piper start and public AudioTrack playing/positive head before the actual lifecycle action, then interruption, pause/flush and normal release return. No natural full drain preceded the action and no AudioTrack.play on any owned process track appeared through the bounded quiet interval. Busy provider Apply was refused; joined idle Tencent→prepared ML Kit→Tencent replacement and subsequent real healthy turns passed. The observer detached before healthy-turn checks. This is causal functional evidence, not acoustic, latency or uninstrumented-scheduling qualification. Earlier overflowing/nonmonotonic full-METHOD traces remain diagnostic history and do not establish temporal PASS.

Revision5 exercised real model-file read denial on both routes: cold app-UID hashing produced Storage, while a verified unchanged identity followed by native open denial produced ModelMissing, **not RuntimeLoad or native OOM**. Original mode/bytes were restored, actual Retry/Prepare recovered, and real translation completed; actual Conversation Wi-Fi refusal/download/progress and Help/Terms were inspected separately.

The exceptional consumer checks control only typed TranslationEngine failures while mounting real owners/ViewModels/pipeline/screens. Text accepted 4,096 UTF-16 units, rejected 4,097 without replacing the accepted source/result, disabled the action and recovered through editing. Memory/RuntimeLoad/TokenLimit/OutputLimit retained source, localized errors and no partial success; Conversation produced no SDK speech request or synthesis on failed turns, then actual pinned JNI and non-silent local System speech completed all four recoveries. Memory/RuntimeLoad needed explicit Prepare plus the visible System **Recheck** when real output readiness reported INITIALIZATION_FAILED; do not claim Prepare alone fixed that independent refusal. Limit errors recovered on a new turn in the same session. These are consumer-contract failures, **not induced native allocator/default-cap failures**, and the fixed recognition/model-readiness fixtures do not qualify actual ASR or installed speech inventory.


Qualify actual Android resource use separately from file size or host feasibility RSS. Arm64 packaging/link evidence is not arm64 phone execution, sustained latency, heat, microphone/speaker or memory-pressure qualification. Those phone checks remain pending for the user.


## Prepared offline conversation checks

After saving the original radio state, disconnect networking and **verify actual connectivity absence**, not just the airplane-mode icon. Force-stop and reopen the prepared application before an offline restart check. Restore the original state afterward.

### Opt-in all-network snapshot probe

Use the exact app and instrumentation APKs from the host build and retain the installed APK identities. On the authorized device, independently verify from Android's current connectivity state that at least one network is present, then run the probe with `connected`. Disconnect all networks, independently verify their absence, and run it again with `disconnected`. Do not infer either state solely from the default network or radio flags. Preserve and restore the original state; the probe itself does not change radios and requires no models.

Before running either command, set `$serial` and `$androidUser` to the authorized device serial and numeric Android user ID recorded during preflight. Use the same pair that was verified for the installed app, test APK, and runner. Do not use a default or the foreground user in place of the recorded ID.

```powershell
$probe = 'io.github.ngoroth.offlinetranslator.runtime.OfflineNetworkSnapshotTest#matchesExplicitDeviceState'
$runner = 'io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner'
# Run in the separately verified connected state:
& $adb -s $serial shell am instrument --user $androidUser -w -r -e class $probe -e expectedOfflineSnapshot connected $runner
# Run only after separately verifying the disconnected state:
& $adb -s $serial shell am instrument --user $androidUser -w -r -e class $probe -e expectedOfflineSnapshot disconnected $runner
```

Save both raw runner outputs and their independent connectivity observations. Each invocation must complete the one named test successfully without skipping. Its `offline_network_snapshot` status must report `all-network assertion rejected connected state` or `all-network assertion accepted disconnected state`, respectively. The connected probe requires the exact rejection from the shared assertion; an unrelated runner failure is not evidence. Without `expectedOfflineSnapshot` the probe skips; unsupported values fail. This check does not replace the real radio/default-network and resource preconditions in the prepared qualification suites.

### Prepared conversation suites

Run the original human fixture cohort for both designated and explicit routes, and keep synthetic functional coverage separate:

```powershell
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.runtime.AndroidConversationRecognitionNativeTest#preparedOfflineProductionConversation' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.runtime.AndroidConversationRecognitionNativeTest#preparedOfflineExplicitGoogleProductionConversation' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.runtime.AndroidConversationRecognitionNativeTest#preparedOfflineSyntheticProductionConversation' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
```

The human cohort checks the pinned RU/EN inputs across the existing orders/directions. The synthetic cohort exercises installed-local-TTS functional coverage and selected translation/output checks. Synthetic completion is not a substitute for a failed human cohort, natural-speech coverage, all-direction semantic quality or microphone acoustics. Record readiness, source resolution, translation meaning and actual non-silent output completion—not merely a phase callback.

The two human methods reuse the same full32 rows, directions, original assets and assertions. Keep complete terminal outcomes and retained per-row failures; do not narrow the explicit cohort, weaken confidence/meaning rules, or substitute synthetic success. A passing prepared-provider probe is not whole-app VAD/ASR/LID/MT/output evidence.

The synthetic method derives its expected turns from the actual catalog-driven pair cohort: currently 34 (each non-English language paired with English, plus French↔Spanish). Emitted expected/unreached totals use that cohort rather than the human32 count, including fatal or unattempted rows. `SystemSpeechOutputNativeTest#allSelectedLocalesHaveGenuineInstalledOfflineVoiceAndCompletedPcm` checks genuine local voices across the catalog, including Dutch; its fixed fixtures do not establish natural human speech quality.

For a controlled missing-ROM-component experiment, use a separate disposable/rootable Android emulator with host audio disabled, the exact qualified Google base/splits, and selected packs prepared through the public installer. Save the effective on-device resource and overlay state, blank only `android:string/config_defaultOnDeviceSpeechRecognitionService` with a scoped fabricated overlay, then verify the actual app's designated route is unavailable while its explicit route still recognizes fixed EN/RU through the production pipeline. Restore the overlay and shut down that emulator afterward. This is an Android resource experiment, not GrapheneOS reproduction, ARM64 qualification or a guarantee of version-atomic service binding.

In the reported GrapheneOS Russian/English setup, Google Speech Recognition and Synthesis was selected both in the app's recognition setting and in Android's **Text-to-speech output → Preferred engine**. Switching Android's TTS default back to GrapheneOS Speech Services was reported to break Conversation; the exact error was not captured. The app has no TTS engine picker.


Additional existing boundaries can be checked independently:

```powershell
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.speech.SystemSpeechOutputNativeTest' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.runtime.RuntimeSettingsNativeTest#setupCannotStealAnOwnerAndCommitsItsChoiceOnlyOnce' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.runtime.SharedLanguagePairNativeTest' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s emulator-5554 shell am instrument -w -r -e class 'io.github.ngoroth.offlinetranslator.speech.AndroidSpeechPcmWriterNativeTest' io.github.ngoroth.offlinetranslator.test/androidx.test.runner.AndroidJUnitRunner
```

The whole `SharedLanguagePairNativeTest` class includes the Whisper checks above;
its full-class invocation requires the actual prepared resources. Select
individual methods when qualifying only an existing System/Sherpa boundary.

These focused commands are not an exhaustive or release-qualifying device suite.

## Focused Dutch verification

Dutch source integration adds `nl` to the 17-language catalog and maps system recognition/output to `nl-NL`. Catalog integration alone is not a passing device result; this section describes the System/text procedure, while the Whisper gates above exercise a separate selected backend. Keep functional, semantic, memory and physical-device qualification distinct.

- After all source/localization edits settle and host-build access is granted, run the relevant existing host gate once and check Dutch translatable-key/format-signature parity with a throwaway script. Do not add permanent resource-copy tests or duplicate old per-language matrices.
- After explicit device handoff, preserve current APK identities, private settings/packs, grants, connectivity, app locale, font scale and rotation. Through the actual UI, select Dutch in both ordered pair positions on Conversation and Text, swap, and relaunch. Select the Dutch interface (`Nederlands`) and inspect Conversation, Text, Settings, Help, dialogs, preparation and errors in portrait, landscape and increased font scale. Existing shared-pair/interface tests do not automatically exercise Dutch.
- Prepare selected English↔Dutch and Russian↔Dutch resources online through the actual app UI, then disconnect, verify connectivity absence and force-stop/reopen. Execute fixed invented text in all four directions with negation, `Anna`, two tickets, tomorrow/yesterday and 15:00 versus 16:00. Retain exact unchanged inputs/outputs and independently assess meaning; do not retry modified inputs or promote method metadata based on fluent text. Tencent reports `Direct` for these pairs, not semantic qualification; earlier ML Kit `Unknown`/`Pivot(en)` observations remain historical.
- Check actual installed local `nl-NL` recognition and voice readiness through the selected System backends, using the provider's public installer explicitly when missing. Unsupported/missing System resources must stay non-ready; Dutch does not gain Piper coverage. Selecting Whisper is an explicit separate action, not a way to relabel a failed System gate. With genuine selected-backend readiness, run fixed Dutch↔English and Dutch↔Russian audio through production VAD/ASR/source resolution/Tencent/output. Retain detected source, transcript, translation, non-silent output evidence and unchanged errors.
- Keep temporary production-runtime smoke code and captured outputs outside the permanent source changes; remove temporary source afterward. Narrow Dutch evidence does not require running all-language preparation/cohorts. Synthetic functional success is not human-audio, GrapheneOS, ARM64 or phone-acoustic qualification; finish with the state-restoration procedure below.

## UI, lifecycle and evidence

Inspect the actual rendered Conversation, Text, Settings and preparation/error states. Cover language/pair changes, Start/Stop, background/re-entry, late completion, portrait/landscape, larger fonts, long content and reachable controls. Source inspection or semantic assertions alone do not establish visible layout or hit-area behavior.

### Short Android dialog windows

Build comparable pairs from a clean `git archive <base-sha>` and a separate
candidate export containing only the two changed short-window UI sources over
that base. Copy the exact same `ShortWindowDialogProofTest.kt` into both and
verify its SHA-256. Use copied original native AARs, receipts and Mozilla source
archive matching the pinned native inputs, not live build outputs. For files
whose checkout line endings affect a receipt, verify both the pinned Git blob
and the materialized SHA-256; never edit receipts. Build in separate output trees
with `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain`
(POSIX: `bash ./gradlew` with the same arguments). Keep read-only copies and record
source identities, package IDs, versions, signers, and all four APK hashes.

The shared `Pixel_10a` attempt was blocked by PackageInstaller's internal
storage check; neither installed APK matched the required pairs. Do not retry
there. For the owner-authorized alternative, use only `BacklogProof5582` /
`emulator-5582` after explicit operator grant and release of the host slot.
Before creation and again before launch, verify ports 5582/5583 are free and
require ≥6 GiB available physical RAM and commit headroom and ≥20 GiB free disk.

Under `.cache/translator-evaluation/backlog-proof-5582`, separate restricted
evidence and independent backups from the private homes and backing files.
Inventory the installed `system-images;android-37.2;google_apis_playstore_ps16k;x86_64`
and verify a readable independent copy by names, types, sizes and SHA-256 before
mutation. No SDK download. Verify the private registration and backing names
are unused. Set process-local `ANDROID_USER_HOME`, `ANDROID_EMULATOR_HOME`,
`ANDROID_AVD_HOME`, `TMP` and `TEMP` to owned directories. Create without overwrite:

```text
avdmanager.bat create avd -n BacklogProof5582 -k "system-images;android-37.2;google_apis_playstore_ps16k;x86_64" -p <owned-private-disk-path>
```

Use `cmdline-tools/latest/bin/avdmanager.bat`. Configure 8 GiB userdata and two
vCPUs. Verify all writable paths are inside the ownership boundary, without
links to shared AVDs. Before launch, independently copy and byte-verify the
stopped registration and all backing, configuration, SD and snapshot files;
record names, types, sizes, hashes and excluded metadata.

```text
emulator -avd BacklogProof5582 -port 5582 -cores 2 -memory 4096 -read-only -no-snapshot-load -no-snapshot-save -no-audio -gpu swiftshader
```

Retain the prior host-emulator crash and pre-install blocked reports separately.
Before any ADB call, wait at most 30 seconds by a monotonic deadline for positive
renderer evidence in this launch's fresh boot logs: the `Graphics Adapter` or
`GL_RENDERER` value identifies SwiftShader. Check exact owned process identity
before, during and after the wait. A requested flag, backend preference or
library-load message is not proof. Stop on timeout, conflicting or hardware
evidence, or loss of ownership. Use the same renderer for both unchanged APK
pairs. A failed execution does not authorize a retry.

Run host readiness separately from the device gates. Pin the launch PID and
start time, executable, ancestry, private backing and fresh logs independently
of listeners. Missing listeners may be pending only while that exact launch
is alive. Reject foreign listeners or a changed process. Require both ports,
record the evidence and recheck the same live owner within the original
deadline. The bounded readiness wrapper dispatches only the first scoped
read-only ADB command after that recheck. A readiness file alone is not
permission to proceed. Run the remaining checks and stock gates separately.

Verify the live serial, AVD name, owned process tree, effective flags and RAM,
and stable boot. Use `-s emulator-5582` on every ADB action; never restart the
server. Before installs or display changes verify one intended Android user,
no prior app/test packages or private state, initial display/rotation/locale/font
settings, a disposable write layer, and ≥2 GiB available on `/data`. Install
the exact retained baseline pair; confirm installed hashes, target, user,
versions, split inventory and signer. Run the checks below, then replace it
with the exact compatible same-signer candidate pair in the disposable layer
and repeat the attestations and checks. Do not clear data or uninstall a
conflict as a bypass. Use actual display controls: portrait `1080x1920` at
`440` dpi and font scale `1.0`; rotate to landscape and set font scale `2.0`.
Require the fixture's measured geometry, not just the configured values.

On every exit, finish owned operations, stop the exact session and discard the
overlay. Compare the stopped registration, backing files and SDK image with
the verified prelaunch inventory by names, types, sizes and hashes. Restore
only verified owned files if necessary; report unverified metadata and withhold
release on unresolved mismatch. Verify processes and ports are clear and
release explicitly through `hc`. Retain evidence separately. Keep the verified
stopped temporary AVD only for a separately authorized later use; otherwise
remove only the owned private AVD and registration after the last authorized use.

Run `pwsh -NoProfile -File tools/android/run-device-gate.ps1 -Adb $adb -Device $serial -CaseList $case -EvidenceDir $freshEvidenceDir`
with a new host directory for each invocation, on both pairs at matching display
configurations. First use the unchanged behavioral controls as one `$case`:

```text
io.github.ngoroth.offlinetranslator.settings.SettingsSheetTest#shortFontTwoRussianFailureAndFooterStayReachableWhenAdvancedIsCollapsed,io.github.ngoroth.offlinetranslator.settings.SettingsSheetTest#shortFontTwoSetupChoicesAndFailedSaveRetryAreReachable
```

Then run these exact selectors separately:

| Real display configuration | Exact `-CaseList` |
| --- | --- |
| Landscape, font scale 2.0, measured usable dialog height ≤400dp | `io.github.ngoroth.offlinetranslator.ui.ShortWindowDialogProofTest#shortWindowDialogsKeepActionsReachable` |
| Portrait, font scale 1.0 | `io.github.ngoroth.offlinetranslator.ui.ShortWindowDialogProofTest#portraitDialogsKeepActionsReachable` |

Package, class-wide and ordinary connected invocations do not opt in. The
fixture publishes `short_window_proof_run_id` and `short_window_proof_manifest`
before geometry checks. Export the named `manifest.json` and its PNGs by
binary-preserving `run-as` from `files/short-window-proof/<run-id>/`. Retain
partial baseline evidence even if its gate fails and identify any unreached
surfaces; if there is no run ID, retain the gate log and mark the images
unavailable. Both candidate modes require a passing receipt, a `complete`
manifest, matching window metrics, and readable dialog images from both
choosers, Settings, and translation setup including its save error. Inspect
and show the real images before acceptance. The existing short-font Settings
tests are behavioral controls, not actual window evidence.

### Active-screen and download-stage checks

The Activity-owned `ScreenAwake` holder is the only window-flag writer.
Modes use a generic `owner(isCurrent)` and independent `acquire()` demands;
closing a demand is idempotent. `Owner.clear()` revokes current demands and
`Owner.close()` ends that owner. Activity START/STOP/destruction controls the
actual flag; stale owners cannot revive it. Verify overlap and a synthetic
additional owner through that same API, without a mode-specific Activity branch.

Under exclusive device ownership, preserve and temporarily shorten the display
timeout. Observe actual awake/expired display behavior during model preparation,
local initialization, Text inference, speech warm-up and an entire Conversation,
including waiting, processing and playback. Cover overlapping demands, dialogs,
Stop, error/cancellation, route disposal, background/return and explicit locking.
Idle, READY resources alone, save-only work, stale download metadata and sticky
teardown failure must not hold the display awake. A flag assertion is not timeout
proof. Restore the original timeout/settings and record the actual outcome.

Render both routes at 0/near-0/50/near-100/100% transfer, Speech-to-Translation
handoff, verification/loading, unknown counts, failure and explicit retry.
Inspect the uninterrupted bar and reachable actions in portrait, landscape and
font scale 2; semantics alone do not prove appearance. Selected speech progress
uses distinct `downloadPackages` status rows, counts each selected package once
and includes installed dependencies at full archived size. Include selected
recognition/VAD and only required output packages, exclude unrelated packages,
and keep unknown/system-managed downloads indeterminate. Completed transfer must
not bypass verification/loading or enable use before actual readiness.

For retained complete instrumentation output, use the PowerShell 7 [device runner](../../tools/android/run-device-gate.ps1) after installing the APKs:

```powershell
pwsh -File tools/android/run-device-gate.ps1 `
  -Adb $adb `
  -Device emulator-5554 `
  -CaseList 'io.github.ngoroth.offlinetranslator.speech.SystemSpeechOutputNativeTest' `
  -EvidenceDir "$env:TEMP/translator-device-$([Guid]::NewGuid().ToString('N'))"
```

The runner returns exit 0 only for a completed successful test selection; native errors, failed or incomplete instrumentation return nonzero. The evidence directory must not already contain runner output. Installation, device exclusivity, fixture selection and state restoration are caller-owned.

A valid result identifies the exact APKs, device/provider versions, installed resources, selected test methods, terminal runner outcome and any remaining limitations. Keep FAIL, UNKNOWN, incomplete and BLOCKED distinct. Local temporary evidence paths in the archive are historical references, not prerequisites available to every contributor.

## Finish without losing the original state

Await capture, recognizer, writer, player and SDK/native cleanup. Stop the application/instrumentation, restore the saved **current** settings and device state, verify an idle restart without automatic microphone capture, and leave reusable prepared packs installed. Do not restore another session's settings bytes.

Known translation-meaning errors remain. Historical ML Kit native content logging applies to older builds; removal does not retroactively fix them or establish safe diagnostic logs for all retained components. Optional Android speech services retain their own privacy terms and offline-request trust boundaries. Offline tests do not clear those concerns. Real-phone latency/acoustics/thermal behavior and distribution rights are separate qualification work.
