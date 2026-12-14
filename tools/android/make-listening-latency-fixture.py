"""Create one local 300-second Listening fixture with Windows SAPI and FFmpeg."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import wave


RATE = 16_000
SAMPLES = RATE * 300
VOICE = "Microsoft David Desktop"
SOURCE = Path(__file__).resolve().parents[2] / "test-data/corpus/listening-latency/en.txt"
SYNTHESIZE = r"""
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Speech
$format = [System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(16000, 16, 1)
$voice = [System.Speech.Synthesis.SpeechSynthesizer]::new()
try {
    $voice.SelectVoice($env:LISTENING_FIXTURE_VOICE)
    Get-ChildItem -LiteralPath $env:LISTENING_FIXTURE_INPUT -Filter '*.txt' | ForEach-Object {
        $voice.SetOutputToWaveFile([IO.Path]::ChangeExtension($_.FullName, '.wav'), $format)
        $voice.Speak([IO.File]::ReadAllText($_.FullName))
        $voice.SetOutputToNull()
    }
    $voice.Voice.Id
} finally { $voice.Dispose() }
"""


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def pcm(path):
    with wave.open(str(path), "rb") as audio:
        if (audio.getnchannels(), audio.getsampwidth(), audio.getframerate()) != (1, 2, RATE):
            raise ValueError(f"Unexpected SAPI waveform format in {path.name}")
        raw = audio.readframes(audio.getnframes())
    first = last = None
    for index, (sample,) in enumerate(struct.iter_unpack("<h", raw)):
        if abs(sample) >= 128:
            if first is None:
                first = index
            last = index
    if first is None:
        raise ValueError(f"SAPI produced no speech in {path.name}")
    return raw[max(0, first - 160) * 2:(last + 161) * 2]


def filter_pcm(raw, expression):
    return subprocess.run(
        ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-f", "s16le", "-ar", str(RATE), "-ac", "1",
         "-i", "pipe:0", "-af", expression, "-f", "s16le", "pipe:1"],
        input=raw, capture_output=True, check=True, timeout=30,
    ).stdout


def allocate(lengths, budget):
    total = sum(lengths)
    scaled = previous = 0
    for length in lengths:
        scaled += length * budget
        boundary = scaled // total
        yield boundary - previous
        previous = boundary


def make(output):
    output.mkdir(parents=True, exist_ok=False)
    sections = []
    for block in SOURCE.read_text(encoding="utf-8").strip().split("\n\n"):
        header, speech = block.split("\n", 1)
        cues = dict(cue.split(": ", 1) for cue in header.removeprefix("# ").split(" | "))
        if cues.keys() != {"direction", "number", "negation"}:
            raise ValueError("Each section needs direction, number and negation cues")
        sections.append((speech, cues))
    with tempfile.TemporaryDirectory(dir=output) as temp:
        paths = [Path(temp) / f"{index:02}.txt" for index in range(len(sections))]
        for path, (speech, _) in zip(paths, sections, strict=True):
            path.write_text(speech, encoding="utf-8")
        voice_id = subprocess.check_output(
            ["pwsh", "-NoProfile", "-NonInteractive", "-Command", SYNTHESIZE], text=True, timeout=90,
            env={**os.environ, "LISTENING_FIXTURE_INPUT": temp, "LISTENING_FIXTURE_VOICE": VOICE},
        ).strip()
        spoken = [pcm(path.with_suffix(".wav")) for path in paths]

    pauses = [14_400 if index in (2, 6) else 1_024 for index in range(len(sections) - 1)] + [0]
    budget = SAMPLES - sum(pauses)
    tempo = sum(len(raw) // 2 for raw in spoken) / budget
    if not 0.75 <= tempo <= 1.35:
        raise ValueError(f"Speech duration needs an excessive tempo adjustment: {tempo:.4f}")
    rendered = [filter_pcm(raw, f"atempo={tempo:.12f}") for raw in spoken]
    lengths = [len(raw) // 2 for raw in rendered]
    windows = []
    fixture = output / "listening-latency.wav"
    with wave.open(str(fixture), "wb") as audio:
        audio.setparams((1, 2, RATE, SAMPLES, "NONE", "not compressed"))
        cursor = 0
        for (speech, cues), raw, length, target, pause in zip(
            sections, rendered, lengths, allocate(lengths, budget), pauses, strict=True,
        ):
            # Correct the tiny sample drift left by atempo without cutting off words.
            adjusted_rate = round(RATE * length / target)
            if abs(adjusted_rate - RATE) > 80:
                raise ValueError(f"Unexpected tempo-converter drift: {adjusted_rate} Hz")
            corrected = filter_pcm(
                raw, f"asetrate={adjusted_rate},aresample={RATE},apad=whole_len={target},atrim=end_sample={target}",
            )
            if len(corrected) != target * 2:
                raise ValueError("FFmpeg did not return the scheduled sample count")
            audio.writeframesraw(corrected)
            audio.writeframesraw(bytes(pause * 2))
            windows.append({"startSample": cursor, "endSample": cursor + target, "source": speech, "cues": cues})
            cursor += target + pause
        if cursor != SAMPLES:
            raise ValueError(f"Expected {SAMPLES} waveform samples, got {cursor}")
    evidence = {
        "sha256": sha256(fixture), "scriptSha256": sha256(SOURCE), "voice": VOICE, "voiceId": voice_id,
        "ffmpeg": subprocess.check_output(["ffmpeg", "-version"], text=True, timeout=5).splitlines()[0],
        "sampleRateHz": RATE, "samples": SAMPLES, "tempo": tempo, "joinSamples": pauses, "windows": windows,
    }
    (output / "fixture.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
    print(f"{evidence['sha256']}  {fixture} ({SAMPLES} samples)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="New evidence directory for the WAV and its cue manifest")
    make(parser.parse_args().output.resolve())
