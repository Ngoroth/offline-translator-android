"""Offline Listening E2E on a prepared English-UI emulator (Whisper, EN to RU).

Run: python tools/android/test_listening_emulator.py emulator-5554
Requires Android SDK, grpcio-tools, microphone permission, installed models,
and an offline emulator with authenticated gRPC. No app test hooks.
"""
import os
import re
import subprocess
import sys
import tempfile
import time
import wave
from pathlib import Path
from xml.etree import ElementTree

PACKAGE = 'io.github.ngoroth.offlinetranslator'
FIXTURE = Path(__file__).resolve().parents[2] / 'test-data/corpus/v1/quality/en/common_voice_en_15903562.wav'


def run(serial, sdk, temp):
    import grpc
    import grpc_tools
    from google.protobuf.empty_pb2 import Empty
    from grpc_tools import protoc

    adb = str(sdk / 'platform-tools' / ('adb.exe' if os.name == 'nt' else 'adb'))

    def command(*args):
        return subprocess.check_output([adb, '-s', serial, *args], encoding='utf-8', timeout=20).strip()

    def shell(cmd):
        return command('shell', cmd)

    if not re.fullmatch(r'emulator-\d+', serial):
        raise ValueError('Specify an emulator serial, not a phone')
    discovery = Path(command('emu', 'avd', 'discoverypath').splitlines()[0])
    if not discovery.is_file():
        raise RuntimeError('Start the emulator with authenticated gRPC (-grpc-use-token) and enable the endpoint')
    config = dict(line.split('=', 1) for line in discovery.read_text().splitlines() if '=' in line)
    if config['port.serial'] != serial.split('-')[1]:
        raise ValueError('Discovery file belongs to another emulator')
    proto = sdk / 'emulator/lib/emulator_controller.proto'
    if protoc.main(['protoc', '-I' + str(proto.parent), '-I' + str(Path(grpc_tools.__file__).parent / '_proto'),
                    '--python_out=' + temp, '--grpc_python_out=' + temp, str(proto)]) != 0:
        raise RuntimeError('Cannot compile the emulator SDK protocol')
    sys.path.insert(0, temp)
    import emulator_controller_pb2 as msg
    from emulator_controller_pb2_grpc import EmulatorControllerStub

    xml = f'/data/local/tmp/listening-e2e-{os.getpid()}.xml'

    def find(predicate, timeout=120):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            dump = shell(f'uiautomator dump {xml} >/dev/null && cat {xml} && rm -f {xml}')
            if not dump:
                continue
            tree = ElementTree.fromstring(dump)
            nodes = [n for n in tree.iter('node') if n.get('package') == PACKAGE]
            if predicate(nodes):
                return nodes
        raise AssertionError(f'Timed out waiting for Listening UI at {predicate.__code__.co_firstlineno}')

    def labeled(nodes, label):
        return next((n for n in nodes if n.get('text') == label), None)

    def tap(label):
        def target(nodes):
            if label not in ('Start', 'Stop'):
                return labeled(nodes, label)
            # Compose exposes a separate, always-enabled Text child even during warmup.
            return next((n for n in nodes if n.get('resource-id') == 'listening_action'
                         and n.get('enabled') == 'true' and labeled(n.iter('node'), label) is not None), None)

        nodes = find(lambda ns: target(ns) is not None)
        node = target(nodes)
        x, y, right, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
        shell(f'input tap {(x + right) // 2} {(y + bottom) // 2}')

    def translated(nodes):
        for node in nodes:
            if not node.get('resource-id', '').startswith('listening_row_'):
                continue
            text = ' '.join(child.get('text', '') for child in node.iter('node')).lower()
            if (re.search(r'поверн|поворач', text) and re.search(r'\b(?:(?:на|в)\s*право|в правую сторону)\b', text)
                    and not re.search(r'\b(?:не|нет|налево)\b', text)):
                return True
        return False

    if 'Active default network: none' not in shell('dumpsys connectivity'):
        raise RuntimeError('Disconnect the emulator before running this test')
    with wave.open(str(FIXTURE)) as wav:
        if (wav.getframerate(), wav.getsampwidth(), wav.getnchannels()) != (16000, 2, 1):
            raise ValueError('Expected a 16 kHz mono PCM16 fixture')
        audio = bytes(16000) + wav.readframes(wav.getnframes()) + bytes(64000)
    with grpc.insecure_channel('localhost:' + config['grpc.port']) as channel:
        rpc = EmulatorControllerStub(channel)
        auth = (('authorization', 'Bearer ' + config['grpc.token']),)
        mic = rpc.getMicrophoneState(Empty(), metadata=auth, timeout=5)
        fmt = msg.AudioFormat(samplingRate=16000, format=msg.AudioFormat.AUD_FMT_S16,
                              mode=msg.AudioFormat.MODE_REAL_TIME)

        def packets():
            start = time.monotonic()
            for i in range(0, len(audio), 640):
                time.sleep(max(0, start + i / 32000 - time.monotonic()))
                yield msg.AudioPacket(format=fmt, audio=audio[i:i+640])

        capturing = False
        try:
            rpc.setMicrophoneState(msg.MicrophoneState(realAudioEnabled=False), metadata=auth, timeout=5)
            if rpc.getMicrophoneState(Empty(), metadata=auth, timeout=5).realAudioEnabled:
                raise RuntimeError('Host microphone is still enabled')
            shell(f'am force-stop {PACKAGE}; am start -W -n {PACKAGE}/.MainActivity')
            tap('Listening')
            nodes = find(lambda ns: any(n.get('content-desc', '').startswith('Speech language:') for n in ns))
            descriptions = {n.get('content-desc') for n in nodes}
            if not {'Speech language: English', 'Translation language: Russian'} <= descriptions:
                raise RuntimeError('Select English to Russian before running this test')
            capturing = True
            tap('Start')
            find(lambda ns: labeled(ns, 'Microphone on') is not None)
            rpc.injectAudio(packets(), metadata=auth, timeout=30)
            find(lambda ns: labeled(ns, 'Stop') is not None and translated(ns))
            print('PASS: turn right translated before Stop')
            tap('Stop')
            find(lambda ns: labeled(ns, 'Microphone off') is not None and labeled(ns, 'Start') is not None
                 and translated(ns))
            capturing = False
            tap('Conversation')
            find(lambda ns: any(n.get('content-desc', '').startswith('Person 1:') for n in ns))
            if 'Active default network: none' not in shell('dumpsys connectivity'):
                raise RuntimeError('Emulator went online')
            print('PASS: Conversation restored')
        finally:
            try:
                if capturing:
                    shell(f'am force-stop {PACKAGE}')
            finally:
                rpc.setMicrophoneState(mic, metadata=auth, timeout=5)


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as temp:
        run(sys.argv[1], Path(os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT']), temp)
