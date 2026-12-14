"""Offline UI scenarios on an idle prepared English-UI emulator (Whisper, RU/EN).

Run: python tools/android/test_listening_emulator.py emulator-5554 --scenario all
Requires Android SDK, grpcio-tools, microphone permission, installed models,
and an offline emulator with authenticated gRPC. No app test hooks.
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import wave
from contextlib import contextmanager, nullcontext
from pathlib import Path
from xml.etree import ElementTree

PACKAGE = 'io.github.ngoroth.offlinetranslator'
CORPUS = Path(__file__).resolve().parents[2] / 'test-data/corpus/v1/quality'
RIGHT = CORPUS / 'en/common_voice_en_15903562.wav'
AISLE = CORPUS / 'en/common_voice_en_18361303.wav'
TIMER = CORPUS / 'ru/common_voice_ru_18878647.wav'
SWAP = 'Swap the two selected languages'
INPUT = 'Anna will not take bus 17 at 15:00. She has 2 tickets.'


def right(text):
    return (re.search(r'поверн|поворач', text) and re.search(r'\b(?:(?:на|в)\s*право|в правую сторону)\b', text)
            and not re.search(r'\b(?:не|нет|налево|влево)\b', text))


def aisle(text):
    return (re.search(r'\b(?:проход|ряд|отдел|коридор)\w*', text) and re.search(r'\b(7|семь|седьм(?:ой|ом|ому|ого))\b', text)
            and not re.search(r'\b(не|нет|17|остров)\b', text))


def check_text(text):
    rules = (
        (r'\bне\s+(?:поедет|будет|сядет|воспользуется|собирается)', r'не\s+', ''),
        (r'автобус\w*\s*(?:№\s*)?17\b', '17', '71'),
        (r'\b15[:.]00\b', '15', '16'),
        (r'\b(?:2|два)\s+билет', '2|два', '3'),
    )
    for pattern, token, replacement in rules:
        match = re.search(pattern, text)
        if not match:
            raise AssertionError(f'Text lost a required fact: {pattern}')
        # Mutate the real UI output, not the input or the installed app.
        changed = text[:match.start()] + re.sub(token, replacement, match[0], count=1) + text[match.end():]
        if re.search(pattern, changed):
            raise AssertionError(f'Undetected Text corruption: {pattern}')


@contextmanager
def virtual_microphone(serial, sdk, temp, command):
    import grpc
    import grpc_tools
    from google.protobuf.empty_pb2 import Empty
    from grpc_tools import protoc

    discovery = Path(command('emu', 'avd', 'discoverypath').splitlines()[0])
    if not discovery.is_file():
        raise RuntimeError('Start the emulator with authenticated gRPC (-grpc-use-token) and enable the endpoint')
    config = dict(line.split('=', 1) for line in discovery.read_text().splitlines() if '=' in line)
    if not config.get('grpc.token') or not config.get('grpc.port', '').isdigit():
        raise RuntimeError('Authenticated emulator gRPC required')
    if config.get('port.serial') != serial.split('-')[1]:
        raise ValueError('Discovery file belongs to another emulator')
    proto = sdk / 'emulator/lib/emulator_controller.proto'
    if protoc.main(['protoc', '-I' + str(proto.parent), '-I' + str(Path(grpc_tools.__file__).parent / '_proto'),
                    '--python_out=' + temp, '--grpc_python_out=' + temp, str(proto)]) != 0:
        raise RuntimeError('Cannot compile the emulator SDK protocol')
    sys.path.insert(0, temp)
    import emulator_controller_pb2 as msg
    from emulator_controller_pb2_grpc import EmulatorControllerStub

    def inject(path):
        if rpc.getMicrophoneState(Empty(), metadata=auth, timeout=5).realAudioEnabled:
            raise RuntimeError('host microphone enabled')
        manifest = json.loads((CORPUS.parent / 'manifest.json').read_text(encoding='utf-8'))
        case = next(c for c in manifest['cases'] if c['path'] == path.relative_to(CORPUS.parent).as_posix())
        if hashlib.sha256(path.read_bytes()).hexdigest() != case['sha256']:
            raise RuntimeError('invalid corpus fixture')
        with wave.open(str(path)) as wav:
            if (wav.getframerate(), wav.getsampwidth(), wav.getnchannels()) != (16000, 2, 1):
                raise ValueError('Expected a 16 kHz mono PCM16 fixture')
            audio = bytes(16000) + wav.readframes(wav.getnframes()) + bytes(64000)
        fmt = msg.AudioFormat(samplingRate=16000, format=msg.AudioFormat.AUD_FMT_S16,
                              mode=msg.AudioFormat.MODE_REAL_TIME)

        def packets():
            start = time.monotonic()
            for i in range(0, len(audio), 640):
                time.sleep(max(0, start + i / 32000 - time.monotonic()))
                yield msg.AudioPacket(format=fmt, audio=audio[i:i+640])

        rpc.injectAudio(packets(), metadata=auth, timeout=30)

    with grpc.insecure_channel('localhost:' + config['grpc.port']) as channel:
        rpc = EmulatorControllerStub(channel)
        auth = (('authorization', 'Bearer ' + config['grpc.token']),)
        mic = rpc.getMicrophoneState(Empty(), metadata=auth, timeout=5)
        if mic.realAudioEnabled:
            raise RuntimeError('disable the host microphone before testing')
        try:
            yield inject
        finally:
            rpc.setMicrophoneState(mic, metadata=auth, timeout=5)
            if rpc.getMicrophoneState(Empty(), metadata=auth, timeout=5).realAudioEnabled:
                raise RuntimeError('Host microphone state not restored')


def run(serial, sdk, temp, scenario):
    adb = str(sdk / 'platform-tools' / ('adb.exe' if os.name == 'nt' else 'adb'))

    def command(*args):
        return subprocess.check_output([adb, '-s', serial, *args], encoding='utf-8', timeout=20).strip()

    def shell(cmd):
        return command('shell', cmd)

    if not re.fullmatch(r'emulator-\d+', serial):
        raise RuntimeError('Specify an emulator serial, not a phone')
    xml = f'/data/local/tmp/translator-e2e-{os.getpid()}.xml'

    def find(description, predicate, timeout=120):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            dump = shell(f'uiautomator dump {xml} >/dev/null && cat {xml}; rm -f {xml}')
            if not dump:
                continue
            tree = ElementTree.fromstring(dump)
            nodes = [n for n in tree.iter('node') if n.get('package') == PACKAGE]
            result = predicate(nodes)
            if result:
                return result
        raise AssertionError(f'Timed out waiting for {description}')

    def has(nodes, *labels):
        return all(any(label in (n.get('text'), n.get('content-desc')) for n in nodes) for label in labels)

    def expect(*labels):
        find(', '.join(labels), lambda ns: has(ns, *labels))

    def tap(label):
        def target(nodes):
            for node in nodes:
                if node.get('enabled') != 'true' or node.get('clickable') != 'true':
                    continue
                # The Compose Text child can be enabled before the action is ready.
                if label in ('Start', 'Stop') and node.get('resource-id') != 'listening_action':
                    continue
                if node.get('class') == label or has(list(node.iter('node')), label):
                    return node.get('bounds')
            return None
        bounds = find(f'enabled {label}', target)
        x, y, end_x, end_y = map(int, re.findall(r'-?\d+', bounds))
        shell(f'input tap {(x + end_x) // 2} {(y + end_y) // 2}')

    def offline():
        if ('Active default network: none' not in shell('dumpsys connectivity') or
                shell('settings get global airplane_mode_on') != '1' or shell('settings get global wifi_on') != '0'):
            raise RuntimeError('require airplane mode, Wi-Fi off and no default network')

    def launch():
        shell(f'am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER '
              f'-f 0x10200000 -n {PACKAGE}/.MainActivity')
        expect('Conversation', 'Listening', 'Text')

    def restart():
        shell(f'am force-stop {PACKAGE}')
        launch()

    def inject(path):
        offline()
        inject_audio(path)

    def conversation():
        expect('Person 1: Russian', 'Person 2: English', 'Microphone off')
        tap('Start conversation')
        expect('You can speak', 'Stop conversation')
        for wav, direction, meaning in (
            (TIMER, 'Russian → English', lambda t: re.search(r'\bstop (?:the |a )?timer\b', t)
             and not re.search(r"\b(not|never|start|don't)\b", t)),
            (RIGHT, 'English → Russian', right),
        ):
            inject(wav)

            def completed(nodes):
                texts = [n.get('text') for n in nodes if n.get('text')]
                if not has(nodes, 'You can speak', 'Stop conversation') or 'Current turn' not in texts:
                    return False
                current = texts[texts.index('Current turn') + 1:]
                if 'Previous turn' in current:
                    current = current[:current.index('Previous turn')]
                if direction not in current or 'Translation' not in current:
                    return False
                i = current.index('Translation') + 1
                return i < len(current) and meaning(current[i].lower())

            find(f'{direction} current translation and fresh capture', completed)
            print('PASS: Conversation', direction, 'and ready for next turn')
        tap('Stop conversation')
        expect('Start conversation', 'Microphone off')
        print('PASS: Conversation stopped')

    def source_label(prefix):
        return find(prefix, lambda ns: next((n.get('content-desc') for n in ns
                    if n.get('content-desc', '').startswith(prefix)), None))

    def text():
        tap('Text')
        expect('Source language: Russian', 'Target language: English')
        try:
            tap(SWAP)
            expect('Source language: English', 'Target language: Russian')
            tap('android.widget.EditText')
            shell('input text ' + INPUT.replace(' ', '%s'))
            expect(INPUT)
            shell('input keyevent BACK')
            tap('Translate')
            output = find('Russian Text result', lambda ns: next((n.get('text') for n in ns
                          if re.search('[а-яА-Я]', n.get('text', '')) and n.get('class') != 'android.widget.EditText'), None))
            check_text(output.lower())
            print('PASS: Text negation, bus, time and tickets; four negative controls')
        finally:
            # A failed input can leave the keyboard open. Reopen without touching stored data.
            restart()
            tap('Text')
            if source_label('Source language:') == 'Source language: English':
                tap(SWAP)
            expect('Source language: Russian', 'Target language: English')

    def history(nodes):
        rows = sorted((n for n in nodes if n.get('resource-id', '').startswith('listening_row_')),
                      key=lambda n: int(re.findall(r'\d+', n.get('bounds'))[1]))
        values = [' '.join(c.get('text', '') for c in row.iter('node')).lower() for row in rows]
        return values if len(values) == 2 and all(v.strip() for v in values) else None

    def listening():
        tap('Listening')
        source = source_label('Speech language:')
        swapped = source == 'Speech language: Russian'
        if swapped:
            expect('Translation language: English')
        pair = ('Speech language: English', 'Translation language: Russian')
        try:
            if swapped:
                tap(SWAP)
            expect(*pair)
            tap('Start')
            expect('Microphone on')
            inject(RIGHT)
            find('turn right before Stop', lambda ns: has(ns, 'Stop') and any(
                right(' '.join(c.get('text', '') for c in n.iter('node')).lower()) for n in ns
                if n.get('resource-id', '').startswith('listening_row_')))
            inject(AISLE)
            before = find('both instructions before Stop', lambda ns: has(ns, 'Stop', 'Microphone on') and history(ns))
            tap('Stop')
            after = find('both instructions after Stop', lambda ns: has(ns, 'Start', 'Microphone off') and history(ns))
            errors = []
            for phase, rows in [('before', before), ('after', after)]:
                if not right(rows[0]) or not aisle(rows[1]):
                    errors.append(f'{phase} Stop: expected turn right then aisle seven')
                    print('FAIL:', errors[-1], 'island substitution:', 'остров' in rows[1])
            if before != after:
                errors.append('history changed on Stop')
            else:
                print('PASS: two visible rows retained in order after Stop')
            if not errors:
                print('PASS: Listening turn right then aisle seven, before and after Stop')
            tap('Settings')
            expect('Interface language', 'English', 'Advanced settings')
            speed = find('voice speed', lambda ns: next((n.get('text') for n in ns
                         if re.fullmatch(r'\d+%', n.get('text', ''))), None))
            draft = '115%' if speed != '115%' else '120%'
            tap(speed)
            tap(draft)
            expect('Close', draft)
            tap('Close')
            find('history after Settings', lambda ns: history(ns) == after)
            tap('Settings')
            expect('Voice speed', speed)
            tap('Close')
            expect(*pair)
            shell('input keyevent HOME')
            find('background', lambda ns: not ns)
            launch()
            find('idle history after foreground', lambda ns: has(ns, 'Start', 'Microphone off', *pair) and history(ns) == after)
            tap('Conversation')
            expect('Person 1: Russian', 'Person 2: English', 'Microphone off')
            restart()
            expect('Person 1: Russian', 'Person 2: English', 'Microphone off')
            tap('Listening')
            expect('Start', 'Microphone off', *pair)
            print('PASS: Settings draft discarded, background, independent pairs and idle process restart')
            if errors:
                raise AssertionError('; '.join(errors))
        finally:
            if swapped:
                restart()
                tap('Listening')
                if source_label('Speech language:') == pair[0]:
                    tap(SWAP)
                expect('Speech language: Russian', 'Translation language: English')
        tap('Conversation')
        expect('Person 1: Russian')

    offline()
    if shell(f'pidof {PACKAGE} || true'):
        raise RuntimeError('ordinary app must be stopped before the test')
    if scenario != 'text' and 'android.permission.RECORD_AUDIO: granted=true' not in shell(f'dumpsys package {PACKAGE}'):
        raise RuntimeError('grant microphone permission before testing')
    audio = nullcontext() if scenario == 'text' else virtual_microphone(serial, sdk, temp, command)
    with audio as inject_audio:
        try:
            launch()
            for name, action in [('conversation', conversation), ('text', text), ('listening', listening)]:
                if scenario in ('all', name):
                    offline()
                    action()
        finally:
            shell(f'am force-stop {PACKAGE}')
            offline()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('serial')
    parser.add_argument('--scenario', choices=['conversation', 'text', 'listening', 'all'], default='listening')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        try:
            sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
            if not sdk:
                raise RuntimeError('Set ANDROID_HOME to the Android SDK')
            run(args.serial, Path(sdk), temp, args.scenario)
        except AssertionError as error:
            print('FAIL:', error, file=sys.stderr)
            raise SystemExit(1)
        except (RuntimeError, OSError, ImportError, ValueError, subprocess.SubprocessError) as error:
            print('BLOCKED:', error, file=sys.stderr)
            raise SystemExit(2)
