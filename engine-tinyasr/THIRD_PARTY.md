# TinyASR speech recognition

The application uses [TinyASR and TinyLID](https://github.com/dkaraush/tinyasr/tree/8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0)
and the [pinned model release](https://huggingface.co/TelegramMessenger/TinyASR/tree/fd84d0d9d53869464859e521b7e783ddae89f056).
The GPL-3.0-or-later license and additional permission are in the APK under
`assets/tinyasr/LICENSE` and `assets/tinyasr/LICENSE-EXCEPTION.md`. The permission
does not remove the requirement to provide corresponding source on distribution.
Silero VAD is used under MIT. The bundled English/Russian/Ukrainian pack, TinyLID and internal
VAD are distinct from optional downloaded language packs and the capture detector.
Whisper is retained for historical comparisons, not selected by this build's UI.

See [the model catalog](src/main/assets/tinyasr-models.json) for download hashes, decoded file pins and per-package notices, and [the build manifest](tinyasr.lock) for the bundled inputs.
