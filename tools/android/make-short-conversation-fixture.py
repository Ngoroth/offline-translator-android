"""Generate local TinyASR conversation fixtures with installed Windows SAPI voices."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import wave


# Russian and English test inputs. The first six commands also run at two other rates.
STANDARD = """Да.|Yes.
Нет.|No.
Стоп!|Stop!
Налево.|Left.
Направо.|Right.
Прямо.|Straight ahead.
Спасибо.|Thank you.
Помогите!|Help!
Где выход?|Where is the exit?
Сколько стоит?|How much is it?
Вызовите скорую.|Call an ambulance.
Не надо такси.|No taxi, please.
Мне нужен врач.|I need a doctor.
Не поворачивайте направо.|Do not turn right.
Поезд в шесть.|The train leaves at six.
Номер двести три.|Room two hundred and three.
Два билета, пожалуйста.|Two tickets, please.
Без орехов, пожалуйста.|No nuts, please.
Я не говорю по-английски.|I do not speak Russian.
Остановите здесь.|Stop here.
Где ближайшее метро?|Where is the nearest subway?
В аэропорт, пожалуйста.|To the airport, please.
У меня аллергия на молоко.|I am allergic to milk.
Не открывайте дверь.|Do not open the door.""".splitlines()
ALTERNATE = STANDARD[:6] + [
    "Туда.|That way.", "Назад.|Back.", "Один.|One.", "Два.|Two.", "Сюда.|Here.", "Помогите!|Help!",
]
SYNTHESIZE = r"""
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Speech
$format = [System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(16000, 16, 1)
$voice = [System.Speech.Synthesis.SpeechSynthesizer]::new()
try {
    $voice.Rate = [int]$env:FIXTURE_RATE
    $voice.SelectVoice($env:FIXTURE_VOICE)
    Get-ChildItem -LiteralPath $env:FIXTURE_DIR -Filter '*.txt' | ForEach-Object {
        $voice.SetOutputToWaveFile([IO.Path]::ChangeExtension($_.FullName, '.wav'), $format)
        $voice.Speak([IO.File]::ReadAllText($_.FullName))
        $voice.SetOutputToNull()
    }
} finally { $voice.Dispose() }
"""


def generate(output, voice, language, rate):
    with tempfile.TemporaryDirectory() as folder:
        source = Path(folder)
        for index, pair in enumerate(ALTERNATE if rate else STANDARD):
            text = pair.split('|')[0 if language == 'ru' else 1]
            (source / f'{voice}{rate or ""}-{index:02}.txt').write_text(text, encoding='utf-8')
        subprocess.run(
            ['powershell.exe', '-NoProfile', '-NonInteractive', '-Command', SYNTHESIZE],
            env=dict(os.environ, FIXTURE_VOICE=f'Microsoft {voice} Desktop', FIXTURE_RATE=str(rate), FIXTURE_DIR=folder),
            timeout=90, check=True,
        )
        for path in sorted(source.glob('*.txt')):
            with wave.open(str(path.with_suffix('.wav')), 'rb') as audio:
                if (audio.getnchannels(), audio.getsampwidth(), audio.getframerate()) != (1, 2, 16_000):
                    raise ValueError(f'Unexpected audio format: {path.name}')
                pcm = audio.readframes(audio.getnframes())
            (output / f'{path.stem}.raw').write_bytes(pcm)
            yield '\t'.join([path.stem, hashlib.sha256(pcm).hexdigest(), language, path.read_text(encoding='utf-8')])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='New private fixture directory; do not publish generated audio')
    output = parser.parse_args().output
    output.mkdir(parents=True, exist_ok=False)
    rows = []
    for voice, language in [('Irina', 'ru'), ('David', 'en'), ('Zira', 'en')]:
        for rate in (0, -2, 2):
            rows.extend(generate(output, voice, language, rate))
    (output / 'samples.tsv').write_text('\n'.join(sorted(rows)) + '\n', encoding='utf-8', newline='\n')


if __name__ == '__main__':
    main()
