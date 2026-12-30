# Third-party components

The [root third-party inventory](../THIRD_PARTY_NOTICES.md) defines the scope of the
project's Apache-2.0 grant, preserves upstream native license texts and records
remaining native, model and audio rights questions. It does not replace these
module-specific notices or establish redistribution clearance.

## Historical comparisons only

The translator does not depend on this module. The following notices apply to the standalone evaluator, not to the 1.0.0 application. The historical [ONNX Runtime license](../LICENSES/onnxruntime-MIT.txt) and [third-party notices](../LICENSES/onnxruntime-ThirdPartyNotices.txt) remain in the repository.

## Official Android runtimes

The unmodified AAR is obtained explicitly with
`.\gradlew.bat :engine-sherpa:prepareSherpaArchive --console=plain` (Windows) or
`bash ./gradlew :engine-sherpa:prepareSherpaArchive --console=plain` (POSIX).
Acquisition verifies the pinned size and SHA-256 before atomic placement and
reuses valid local copies. Ordinary Gradle builds verify the file locally,
without repairing or downloading them. The files are not vendored in the
current source tree. `:engine-sherpa` exposes sherpa-onnx configuration types
through its public factories. The isolated `:engine-sherpa-model-smoke`
instrumentation tests use those factories and call the Sherpa SDK directly.
The isolated benchmark has separate dependencies which are not part of the translator.

| Prepared file | Release asset | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| `libs/sherpa-onnx-2.0.2.aar` | [sherpa-onnx v2.0.2](https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.2/sherpa-onnx-2.0.2.aar) | 52,321,252 | `6420cfb86c2ef8462dadd77b2202b7430487bdfb2bc715e9ce2864871209a80e` |

### sherpa-onnx 2.0.2

[Release metadata](https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/v2.0.2)
identifies asset `766997436`; the release tag resolves to commit
[`5d2bd37de78b223a2e8e00e25483d12c5b164299`](https://github.com/k2-fsa/sherpa-onnx/tree/5d2bd37de78b223a2e8e00e25483d12c5b164299).
Sherpa's [Apache-2.0 license](https://github.com/k2-fsa/sherpa-onnx/blob/5d2bd37de78b223a2e8e00e25483d12c5b164299/LICENSE)
matches the root [license text](../LICENSE). It does not cover every linked component.

The Listening JNI bridge vendors only
[`sherpa-onnx/c-api/c-api.h`](src/main/cpp/sherpa-onnx/c-api/c-api.h), the
[unmodified Apache-2.0 header at the release commit](https://github.com/k2-fsa/sherpa-onnx/blob/5d2bd37de78b223a2e8e00e25483d12c5b164299/sherpa-onnx/c-api/c-api.h)
(SHA-256 `1f738de63a206328253ff471edda96b011fa1bd6f2a028f82967a7761abc2edd`).
The bridge resolves symbols from the packaged C API by SONAME; it embeds no
Sherpa or ONNX Runtime binary or model.

The tagged [Android release recipe](https://github.com/k2-fsa/sherpa-onnx/blob/5d2bd37de78b223a2e8e00e25483d12c5b164299/.github/workflows/android.yaml)
uses `ANDROID_NDK_LATEST_HOME`, enables the C API, builds four ABIs and packages
the native outputs in the AAR. The [successful release run](https://github.com/k2-fsa/sherpa-onnx/actions/runs/44486230886)
matches the tag commit and asset upload window. The verified AAR contains
`libonnxruntime.so`, `libsherpa-onnx-c-api.so`, `libsherpa-onnx-cxx-api.so` and
`libsherpa-onnx-jni.so` for `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`.
The app packages only `arm64-v8a` and `x86_64`.

The Android scripts use shared ONNX Runtime 1.28.2 by default; see the
[ARM64 script](https://github.com/k2-fsa/sherpa-onnx/blob/5d2bd37de78b223a2e8e00e25483d12c5b164299/build-android-arm64-v8a.sh)
and [x86_64 script](https://github.com/k2-fsa/sherpa-onnx/blob/5d2bd37de78b223a2e8e00e25483d12c5b164299/build-android-x86-64.sh).
All four `libonnxruntime.so` files byte-match the previous 1.13.8 dependency
and the corresponding entries in
[`onnxruntime-android-1.28.2.zip`](https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-android-1.28.2.zip)
(33,765,715 bytes, SHA-256 `01518867f78241138b6aa25925802e843a4fa9085af8d303d49e35bbb52aff4d`).
That ZIP carries no license inventory. The existing 1.28.2
[MIT text](../LICENSES/onnxruntime-MIT.txt) and
[third-party notices](../LICENSES/onnxruntime-ThirdPartyNotices.txt) are retained
for these unchanged binaries.

The release includes upstream [PR #4093](https://github.com/k2-fsa/sherpa-onnx/pull/4093):
CPU ONNX Whisper accepts `language_candidates` per stream, returns the selected
language in the existing result, and has no separate option status. Upstream
[PR #4055](https://github.com/k2-fsa/sherpa-onnx/pull/4055) removed
the previously bundled external speech synthesis components before this release.

## Apache Commons Compress

- Version: `1.28.0`
- Source: <https://commons.apache.org/proper/commons-compress/>
- License: Apache License 2.0
- Used only to stream and validate the pinned `.tar.bz2` model packages in private staging.

## Production conversation speech models

Model weights are separate downloads and are not included in the AAR or APK.
Production packages pin archive/file hashes, byte counts, redirect hosts and
installation quotas in `src/main/assets/speech-models.json`. The following
notices also cover retained catalog resources from legacy recognition paths:

- Russian GigaAM v1 NeMo CTC int8:
  <https://github.com/salute-developers/GigaAM>.
  Official converted October 2024 archive:
  <https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-ctc-giga-am-russian-2024-10-24.tar.bz2>.
  Its original **GigaAM Attribution-NonCommercial Public License** notice is
  `GigaAM%20License_NC.pdf`, installed literally alongside `model.int8.onnx`
  and `tokens.txt`; all three files have pinned digests and byte counts.
  Current upstream <https://github.com/salute-developers/GigaAM/blob/main/LICENSE>
  is MIT; the upstream README announces relicensing in December 2024.
  That later source-license statement does not relabel the earlier archive
  or replace its original notice. Development license acceptance is not
  publication/redistribution clearance.
- English Whisper tiny.en: Whisper upstream MIT,
  <https://github.com/openai/whisper/blob/main/LICENSE>. Converted encoder, decoder
  and tokens are pinned to revision `d026532c022fa99fd789d6b32446a1df7b6bfc43`:
  <https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/tree/d026532c022fa99fd789d6b32446a1df7b6bfc43>.
  Official release archive:
  <https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.en.tar.bz2>.
  Consumed `tiny.en-encoder.int8.onnx`, `tiny.en-decoder.int8.onnx` and
  `tiny.en-tokens.txt` were verified byte-identical to that immutable source.
- Silero VAD: MIT,
  <https://github.com/snakers4/silero-vad/blob/v6.2.2/LICENSE>.

These model licenses are distinct from the Apache-2.0 sherpa-onnx conversion/runtime
license. Host native controls informed the model selection; they do not establish
Android latency acceptance or a pass of the historical corpus quality gates.

## Historical comparison: shared multilingual Whisper Small

The historical Whisper comparison uses one Small INT8 definition across
the current 17 app codes and three raw packages, not one model per language.
Source: [Sherpa's OpenAI Whisper ONNX export documentation](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/whisper/export-onnx.html),
which identifies `csukuangfj/sherpa-onnx-whisper-small`.
Immutable revision: `8f3c18b358db4d1f2fc1eae49d75cd20989e4309`.

| File | Bytes | SHA-256 |
| --- | ---: | --- |
| `small-encoder.int8.onnx` | 112442483 | `4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9` |
| `small-decoder.int8.onnx` | 262226114 | `acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee` |
| `small-tokens.txt` | 816730 | `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126` |

[OpenAI states that Whisper code and model weights are MIT](https://github.com/openai/whisper#license);
the complete [copyright/license text](../LICENSES/whisper-MIT.txt) is preserved
and packaged with app notices. The selected HF revision contains no README or
license sibling; this record does not invent one or claim additional training
or model conversion by this project. The app downloads these exact exported
bytes. Vocabulary coverage is not all-language quality or voice qualification.


## Retained fixed-direction evaluator candidates

The original three-package evaluator remains on the baseline pins in
`test-data/model-sets/baseline.json`, not the production conversation ASR catalog.
Its original attributions and `docs/workflow/archive/legacy/archived/testing/speech-model-selection.md` decisions
remain applicable; neither original ASR is accepted for A059P.

- Russian T-one candidate: Apache-2.0 license in the upstream model package,
  <https://huggingface.co/csukuangfj/sherpa-onnx-streaming-t-one-russian-2025-09-08>.
- English Zipformer 2023-06-26 emulator candidate: Apache-2.0 model card at pinned
  revision `672fbf1b30579d6585301139bb363f42a0ad4a24`,
  <https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26>.

## Instrumentation audio fixtures

The canonical official recordings are in `test-data/corpus/v1/smoke` and are packaged only
in instrumentation APKs: the isolated runner uses their original names; the app test APK
retains the existing generated official aliases and artifact guards. Production APKs exclude
all fixture audio. Conversation instrumentation stages its committed controls externally
instead of extending the packaged fixtures. None of these recordings contains user audio.

- `ru-official-0.wav`: T-one archive example; SHA-256
  `980B4327E684725859E437F05D15DFA4EC8AFB994EF2E8FB356365AF76547C41`.
- `en-official-0.wav`: prior Zipformer 20M archive example retained as an independent
  production-boundary fixture; SHA-256
  `6BC58A4EFDF20DAAC252B6B1502632601A71EFE0308F6757DC1EDA34891A7E4F`.

For these two examples, the pinned upstream repositories' Apache-2.0 grants supply
the documented distribution basis; no audio exclusion was found in the inspected
contents. Preserve [fixture attribution](../test-data/corpus/v1/ATTRIBUTION.md)
and the full Apache license in source distributions. The eight Windows TTS
outputs are retained by the owner's 2026-10-18 source-publication decision,
without independent output-rights clearance. No permission request is planned.
Separate test-APK notice packaging is not established by this source notice.
