"""Prepare the exact TinyASR Rust/C inputs and compressed Android assets. No Cargo registry."""
import hashlib
import os
from pathlib import Path
import tempfile
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, build_opener

MODULE = Path(__file__).resolve().parents[2] / 'engine-tinyasr'
SOURCE = 'https://raw.githubusercontent.com/dkaraush/tinyasr/8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0/'
MODELS = 'https://huggingface.co/TelegramMessenger/TinyASR/resolve/fd84d0d9d53869464859e521b7e783ddae89f056/'


CAPTURE_VAD = (
    'https://raw.githubusercontent.com/snakers4/silero-vad/'
    '60b7ffa243625ebdc1070275a29f18c87843786a/src/silero_vad/data/silero_vad.onnx'
)


class ModelRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        target = urlsplit(newurl)
        if target.scheme != 'https' or target.netloc not in {'huggingface.co', 'us.aws.cdn.hf.co'}:
            raise ValueError('Unexpected TinyASR download host')
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def prepare(cache: Path):
    opener = build_opener(ModelRedirect())
    for row in (MODULE / 'tinyasr.lock').read_text(encoding='ascii').splitlines():
        digest, length, name = row.split()
        path = cache / name
        if not path.resolve().is_relative_to(cache.resolve()):
            raise ValueError(name)
        if path.exists():
            if path.stat().st_size != int(length) or hashlib.sha256(path.read_bytes()).hexdigest() != digest:
                raise ValueError(f'Remove corrupted file before retrying: {path}')
            continue
        url = (MODELS if name.startswith('models/') else SOURCE) + name
        if name == 'models/capture-silero-6.2.2.onnx':
            url = CAPTURE_VAD
        with opener.open(url, timeout=90) as response:
            data = response.read(int(length) + 1)
        if len(data) != int(length) or hashlib.sha256(data).hexdigest() != digest:
            raise ValueError(f'Unexpected content: {name}')
        path.parent.mkdir(exist_ok=True, parents=True)
        with tempfile.TemporaryDirectory(dir=path.parent) as stage:
            tmp = Path(stage) / 'download'
            tmp.write_bytes(data)
            os.replace(tmp, path)
    print('Verified TinyASR source, headers and bundled models.')


if __name__ == '__main__':
    prepare(MODULE / '.native-cache' / 'tinyasr')
