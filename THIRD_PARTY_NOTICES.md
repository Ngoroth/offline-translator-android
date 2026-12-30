# Third-party notices

Original project materials are licensed under [Apache-2.0](LICENSE). Third-party
code, audio, models, data and trademarks retain their own terms. This inventory
is not a complete APK dependency inventory or redistribution clearance.

## Sherpa Android runtime

The application uses the official sherpa-onnx 2.0.2 Android AAR for speech capture and voice activity detection. Speech output is provided by Android. See the [module provenance record](engine-sherpa/THIRD_PARTY.md).

| Component | Terms and preserved texts |
| --- | --- |
| sherpa-onnx 2.0.2 | [Apache-2.0](https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.2/LICENSE); full text in [LICENSE](LICENSE) |
| ONNX Runtime 1.28.2 | [MIT](LICENSES/onnxruntime-MIT.txt) and [upstream third-party notices](LICENSES/onnxruntime-ThirdPartyNotices.txt) |

## Tencent local translation

The registered Tencent translation provider embeds CPU **llama.cpp v1.0.0** at commit
[`b1b770d90d94cad9e9ea5b993bdbc383a522fb28`](https://github.com/ggml-org/llama.cpp/tree/b1b770d90d94cad9e9ea5b993bdbc383a522fb28)
under MIT. It is explicitly built into a verified local JNI AAR, not downloaded
as executable application content. Exact source/toolchain/ABI and license
inventory is in [Tencent native provenance](engine-tencent/THIRD_PARTY.md); its
notice is packaged in APK license assets and the native distribution.

**Hy-MT3-1.8B-GGUF**, copyright 2026 Tencent, is the only Tencent model
downloaded by this version. Pinned revision: `4c4370b31f13ccac4ac71133e3a0967c88cc792c`;
`Hy-MT3-1.8B-Q4_K_M.gguf`, 1,348,432,160 bytes, SHA-256
`bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942`.
The exact [Apache-2.0 license](LICENSES/Tencent-Hy-MT3-Apache-2.0.txt) is packaged;
the pinned [source license](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/blob/4c4370b31f13ccac4ac71133e3a0967c88cc792c/LICENSE.txt)
has SHA-256 `974b62424d5627567283a4808181293e3ea53894cea7e75341d8e9f5f1b874cc`.

The weights are not bundled in Git, the JNI AAR or the APK. Attribution is not endorsement or quality certification.

## Mozilla local translation

The optional Mozilla provider uses maintained Mozilla Translations inference
at `8eada038fd45bbf6fa58a412b22f80c79887fabc`, with source-supplied Marian,
SentencePiece, intgemm/Ruy and the verified native dependency closure.
It is prepared as a two-ABI JNI AAR, not downloaded as executable content.
Exact source, patches, toolchain, notices and corresponding-source preparation
are described in [Mozilla provenance](engine-mozilla/THIRD_PARTY.md).

Mozilla translation weights, vocabularies and shortlists are separately
downloaded under the upstream MPL-2.0 distribution terms, using the pinned
provider catalog. They are not included in Git, the native AAR or the APK.
Source-language splitter prefix files retain their LGPL-2.1 terms as data;
they are not compiled into the native library. Preserve their source and
notices along with the actual native dependency licenses. Original project
licensing does not relicense these materials; Mozilla branding is not endorsement.

## Libraries resolved at build time

Gradle resolves Maven libraries and transitive dependencies; versions and
coordinates are in [the version catalog](gradle/libs.versions.toml).

- **Apache Commons Compress 1.28.0**, `org.apache.commons:commons-compress`:
  Apache-2.0; the full upstream [NOTICE](LICENSES/commons-compress-NOTICE.txt)
  is preserved from the [release source](https://github.com/apache/commons-compress/blob/rel/commons-compress-1.28.0/NOTICE.txt).
- AndroidX/Compose/DataStore, Kotlin coroutines, `org.json:json`, JUnit and Android
  test libraries retain their artifact licenses and applicable transitive notices.

## TinyASR speech recognition

See the [TinyASR module notice](engine-tinyasr/THIRD_PARTY.md) for TinyASR, TinyLID, internal Silero VAD, models, license and additional permission. Distribution still requires corresponding source.

### Historical comparison only

The legacy Whisper experiment separately downloads the pinned multilingual **OpenAI Whisper
Small INT8 ONNX** export and token table. OpenAI publishes its code and model
weights under MIT; Sherpa's export documentation identifies the selected
`csukuangfj/sherpa-onnx-whisper-small` repository. The exact HF revision itself
contains no README/license file: attribution relies on those upstream records,
not an invented repository license field. See the module notice and catalog for
the immutable revision and all three SHA-256 identities.

## Included audio fixtures

- **48 Common Voice 17.0 recordings:** **CC0-1.0**, as declared by the
  [pinned dataset mirror](https://huggingface.co/api/datasets/fsicoli/common_voice_17_0/revision/8262c16bf297c87a9cd88c51997c4758ed7a8ba2).
- **Two upstream examples**, `ru-official-0.wav` and `en-official-0.wav`:
  **Apache-2.0** under their pinned repository grants. Source links and required
  attribution are in [ATTRIBUTION.md](test-data/corpus/v1/ATTRIBUTION.md).
- **Eight synthetic recordings:** project-authored test sentences generated with
  Windows Microsoft Pavel/David; generation metadata is in
  [smoke-lock.json](test-data/corpus/v1/smoke-lock.json).
- **Two Dutch Google FLEURS recordings:** **CC BY 4.0**, attribution to Google
  FLEURS contributors. The [pinned source and fixture manifest](test-data/conversation/manifest.json)
  records original/converted hashes and the conversion to mono 16 kHz PCM16.
  Preserve attribution and the [license link](https://creativecommons.org/licenses/by/4.0/)
  when redistributing these test recordings.

Exact file identities and source provenance are in the
[manifest](test-data/corpus/v1/manifest.json) and
[source lock](test-data/corpus/v1/source-lock.tsv). Preserve the applicable
upstream licenses and attribution when redistributing the recordings.
