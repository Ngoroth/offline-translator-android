#!/usr/bin/env python3
"""Package function symbols for the exact inspected Android App Bundle."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import tempfile
from typing import BinaryIO
import zipfile

from native_debug_symbols import MOZILLA_MEMBERS, TENCENT_MEMBERS, verify_elf_pair, write_zip_member, zip_inventory

NATIVE_MEMBER = re.compile(r"[^/]+/lib/(?P<abi>[^/]+)/(?P<library>[^/]+\.so)", re.ASCII)
BUNDLE_MEMBERS = frozenset(
    f"{abi}/libtinyasr.so" for abi in ("arm64-v8a", "x86_64")
)
SYMBOL_METADATA = "BUNDLE-METADATA/com.android.tools.build.debugsymbols/"
OWNED_MEMBERS = TENCENT_MEMBERS | MOZILLA_MEMBERS | BUNDLE_MEMBERS
OWNED_LIBRARIES = {name.split("/")[1] for name in OWNED_MEMBERS}
ZIP_NAME = "native-debug-symbols.zip"
REPORT_NAME = "native-debug-symbols.json"


def bundle_inventory(bundle: zipfile.ZipFile) -> tuple[dict[str, zipfile.ZipInfo], list[dict[str, str]]]:
    seen = set()
    owned = {}
    unmatched = []
    for entry in bundle.infolist():
        match = NATIVE_MEMBER.fullmatch(entry.filename)
        if match is None:
            continue
        if entry.orig_filename != entry.filename or entry.filename in seen:
            raise ValueError(f"Invalid or duplicate bundle native member: {entry.orig_filename!r}")
        seen.add(entry.filename)
        abi, library = match.group("abi", "library")
        name = f"{abi}/{library}"
        if library == "liblistening_whisper.so":
            raise ValueError("Comparison library in release bundle")
        if library not in OWNED_LIBRARIES:
            unmatched.append({"abi": abi, "library": library, "bundle_entry": entry.filename})
        elif name in owned:
            raise ValueError(f"Duplicate owned bundle ABI/library pair: {name}")
        else:
            owned[name] = entry
    if owned.keys() != OWNED_MEMBERS:
        raise ValueError(f"Unexpected owned bundle inventory: missing {sorted(OWNED_MEMBERS - owned.keys())}; "
                         f"unexpected {sorted(owned.keys() - OWNED_MEMBERS)}")
    return owned, sorted(unmatched, key=lambda entry: entry["bundle_entry"])


def bundle_symbols(bundle: zipfile.ZipFile) -> dict[str, zipfile.ZipInfo]:
    expected = {f"{SYMBOL_METADATA}{name}.sym": name for name in BUNDLE_MEMBERS}
    members = {}
    for entry in bundle.infolist():
        name = expected.get(entry.filename)
        if name is None:
            continue
        if entry.orig_filename != entry.filename or not entry.file_size or name in members:
            raise ValueError(f"Invalid or duplicate bundled symbols: {entry.orig_filename!r}")
        members[name] = entry
    if members.keys() != BUNDLE_MEMBERS:
        raise ValueError(f"Missing bundled symbols: {sorted(BUNDLE_MEMBERS - members.keys())}")
    return members


def bundle_identity(stream: BinaryIO) -> tuple[str, tuple[int, int, int]]:
    def metadata() -> tuple[int, int, int]:
        info = os.fstat(stream.fileno())
        if not stat.S_ISREG(info.st_mode):
            raise ValueError("Bundle input must be a regular file")
        return info.st_size, info.st_mtime_ns, info.st_ctime_ns

    before = metadata()
    stream.seek(0)
    digest = hashlib.file_digest(stream, "sha256").hexdigest()
    if before != metadata():
        raise ValueError("Bundle changed while hashing")
    return digest, before


def copy_member(archive: zipfile.ZipFile, member: zipfile.ZipInfo, path: Path) -> None:
    with archive.open(member) as source, path.open("wb") as target:
        shutil.copyfileobj(source, target, 1024 * 1024)


def package(args: argparse.Namespace) -> None:
    output = args.output_dir
    output.parent.mkdir(parents=True, exist_ok=True)
    llvm_bin = args.llvm_bin.resolve()
    with tempfile.TemporaryDirectory(prefix=".native-symbols-", dir=output.parent) as temporary:
        scratch = Path(temporary).resolve()
        runtime = scratch / "runtime.so"
        symbols = scratch / "symbols.so"
        debug_directory = scratch / "empty-debug-directory"
        debug_directory.mkdir()
        verified = []
        with (args.bundle.open("rb", buffering=0) as stream,
              zipfile.ZipFile(args.tencent_symbols) as tencent, zipfile.ZipFile(args.mozilla_symbols) as mozilla):
            identity = bundle_identity(stream)
            sources = {
                name: (archive, member)
                for archive, expected in ((tencent, TENCENT_MEMBERS), (mozilla, MOZILLA_MEMBERS))
                for name, member in zip_inventory(archive, expected).items()
            }
            with zipfile.ZipFile(stream) as bundle, zipfile.ZipFile(scratch / ZIP_NAME, "w") as packed:
                owned, unmatched = bundle_inventory(bundle)
                sources.update((name, (bundle, entry)) for name, entry in bundle_symbols(bundle).items())
                for name, entry in sorted(owned.items()):
                    copy_member(bundle, entry, runtime)
                    copy_member(*sources[name], symbols)
                    abi, library = name.split("/")
                    try:
                        evidence = verify_elf_pair(llvm_bin, abi, runtime, symbols, debug_directory)
                    except ValueError as error:
                        raise ValueError(f"{name}: {error}") from error
                    with symbols.open("rb") as source:
                        write_zip_member(packed, name, source, os.fstat(source.fileno()).st_size)
                    verified.append({"abi": abi, "library": library, "bundle_entry": entry.filename,
                                     "symbol_entry": name, **evidence})
            if bundle_identity(stream) != identity:
                raise ValueError("Bundle changed during native symbol verification")
        with (scratch / ZIP_NAME).open("rb") as archive:
            archive_digest = hashlib.file_digest(archive, "sha256").hexdigest()
        report = {"bundle_sha256": identity[0], "symbols_sha256": archive_digest, "owned": verified,
                  "unmatched_third_party_count": len(unmatched), "unmatched_third_party": unmatched}
        (scratch / REPORT_NAME).write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        output.mkdir(exist_ok=True)
        # Publish only complete files. Exclusive links protect previous evidence even if another invocation races.
        os.link(scratch / ZIP_NAME, output / ZIP_NAME)
        try:
            os.link(scratch / REPORT_NAME, output / REPORT_NAME)
        except BaseException:
            (output / ZIP_NAME).unlink()
            raise


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("bundle", "tencent-symbols", "mozilla-symbols", "llvm-bin", "output-dir"):
        parser.add_argument(f"--{name}", type=Path, required=True)
    args = parser.parse_args()
    try:
        package(args)
    except (OSError, RuntimeError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f"Native debug symbols: {error}\n")


if __name__ == "__main__":
    main()
