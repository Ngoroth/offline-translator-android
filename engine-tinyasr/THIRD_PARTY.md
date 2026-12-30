# TinyASR speech recognition

The application uses [TinyASR and TinyLID](https://github.com/dkaraush/tinyasr/tree/8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0)
and the [pinned model release](https://huggingface.co/TelegramMessenger/TinyASR/tree/fd84d0d9d53869464859e521b7e783ddae89f056).
The GPL-3.0-or-later license and additional permission are in the APK under
`assets/tinyasr/LICENSE` and `assets/tinyasr/LICENSE-EXCEPTION.md`. The permission
does not remove the requirement to provide corresponding source on distribution.
Silero VAD is used under MIT. The bundled English/Russian/Ukrainian pack, TinyLID and internal
VAD are distinct from optional downloaded language packs and the capture detector.

Capture uses [Silero VAD 6.2.2](https://github.com/snakers4/silero-vad/blob/60b7ffa243625ebdc1070275a29f18c87843786a/src/silero_vad/data/silero_vad.onnx)
(2,327,524 bytes, SHA-256 `1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3`).
Its [MIT license](../LICENSES/silero-vad-MIT.txt) is also packaged in the APK under `assets/licenses/LICENSES/`.
The `.onnx` asset is read by TinyASR's Rust implementation, not a separate inference runtime.

See [the model catalog](src/main/assets/tinyasr-models.json) for download hashes, decoded file pins and per-package notices, and [the build manifest](tinyasr.lock) for the bundled inputs.
