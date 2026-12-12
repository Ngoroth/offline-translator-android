"""Shared function-symbol sidecar format and pinned LLVM evidence."""
from __future__ import annotations

import hashlib
from itertools import batched
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
from typing import BinaryIO
import zipfile

TENCENT_MEMBERS = frozenset({
    "arm64-v8a/libtencent_cpu_features.so", "x86_64/libtencent_cpu_features.so",
    "arm64-v8a/libtencent_jni.so", "x86_64/libtencent_jni.so",
    "arm64-v8a/libtencent_jni_simd.so", "x86_64/libtencent_jni_simd.so",
})
MOZILLA_MEMBERS = frozenset({"arm64-v8a/libmozilla_jni.so", "x86_64/libmozilla_jni.so"})
ELF_MACHINE = {"arm64-v8a": 183, "x86_64": 62}


def zip_inventory(archive: zipfile.ZipFile, expected: frozenset[str]) -> dict[str, zipfile.ZipInfo]:
    members = {}
    for info in archive.infolist():
        if info.orig_filename != info.filename:
            raise ValueError(f"Invalid symbol member: {info.orig_filename!r}")
        if info.filename in members:
            raise ValueError(f"Duplicate symbol member: {info.filename}")
        if not info.file_size:
            raise ValueError(f"Empty symbol member: {info.filename}")
        members[info.filename] = info
    if members.keys() != expected:
        raise ValueError(f"Unexpected symbol inventory: missing {sorted(expected - members.keys())}; "
                         f"unexpected {sorted(members.keys() - expected)}")
    return members


def write_zip_member(archive: zipfile.ZipFile, name: str, source: BinaryIO, size: int) -> None:
    info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o100644 << 16
    info.file_size = size
    with archive.open(info, "w") as target:
        shutil.copyfileobj(source, target, 1024 * 1024)


def write_symbol_sidecar(path: Path, directory: Path, expected: frozenset[str]) -> None:
    with zipfile.ZipFile(path, "w") as archive:
        for name in sorted(expected):
            with (directory / name).open("rb") as source:
                write_zip_member(archive, name, source, os.fstat(source.fileno()).st_size)


def verify_symbol_sidecar(path: Path, expected: frozenset[str], receipt: dict[str, str]) -> None:
    with path.open("rb") as stream:
        if (str(os.fstat(stream.fileno()).st_size) != receipt["symbols.bytes"] or
                hashlib.file_digest(stream, "sha256").hexdigest() != receipt["symbols.sha256"]):
            raise ValueError("Symbol sidecar checksum/size mismatch")
        with zipfile.ZipFile(stream) as archive:
            zip_inventory(archive, expected)


def _llvm(command: list[str]) -> str:
    env = {key: value for key, value in os.environ.items()
           if key not in {"LLVM_SYMBOLIZER_OPTS", "DEBUGINFOD_URLS"}}
    result = subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, text=True, env=env)
    if result.returncode or result.stderr:
        raise ValueError(f"{' '.join(command)} (exit {result.returncode}): {result.stderr.strip()}")
    return result.stdout


def _read_elf(llvm_bin: Path, elf: Path, abi: str, *options: str) -> dict:
    with elf.open("rb") as stream:
        header = stream.read(64)
    if (len(header) != 64 or header[:6] != b"\x7fELF\x02\x01" or
            struct.unpack_from("<HH", header, 16) != (3, ELF_MACHINE[abi])):
        raise ValueError(f"Expected a little-endian ELF64 shared library for {abi}: {elf}")
    [result] = json.loads(_llvm([str(llvm_bin / "llvm-readelf"), "--elf-output-style=JSON", *options, str(elf)]))
    return result


def _build_id(elf: dict) -> str:
    ids = {note["Build ID"].lower() for section in elf["NoteSections"]
           for note in section["NoteSection"]["Notes"] if "Build ID" in note}
    if len(ids) != 1 or not re.fullmatch(r"(?:[0-9a-f]{2})+", next(iter(ids))):
        raise ValueError("Missing or ambiguous ELF Build ID")
    return ids.pop()


def _resolve_function(llvm_bin: Path, path: Path, elf: dict, scratch: Path) -> dict:
    sections = [entry["Section"] for entry in elf["Sections"]]
    names = {section["Name"]["Name"]: section for section in sections}
    # Do not let the symbolizer follow a debug link or use embedded/split debug data.
    if any(name.lstrip("._").startswith(("debug_", "zdebug_", "gnu_debug")) for name in names):
        raise ValueError("Expected a function-only ELF without debug sections or links")
    if ".symtab" not in names or names[".symtab"]["Type"]["Value"] != 2:  # SHT_SYMTAB
        raise ValueError("No usable regular ELF .symtab")
    executable = {section["Index"]: section for section in sections
                  if section["Flags"]["Value"] & 4}  # SHF_EXECINSTR
    exports = {(entry["Symbol"]["Name"]["Name"].partition("@")[0], entry["Symbol"]["Value"])
               for entry in elf["DynamicSymbols"] if entry["Symbol"]["Section"]["Value"] != 0}
    candidates = {}
    non_exported = {}
    for entry in elf["Symbols"]:
        symbol = entry["Symbol"]
        section = executable.get(symbol["Section"]["Value"])
        name, address = symbol["Name"]["Name"], symbol["Value"]
        if (symbol["Type"]["Value"] == 2 and section and name and name != "??" and  # STT_FUNC
                section["Address"] <= address < section["Address"] + section["Size"]):
            selected = candidates if (name, address) in exports else non_exported
            selected.setdefault(address, set()).add(name)
    selected = non_exported or candidates
    if not selected:
        raise ValueError("No defined executable function in regular ELF .symtab")
    for addresses in batched(selected, 16):
        results = json.loads(_llvm([
            str(llvm_bin / "llvm-symbolizer"), "--output-style=JSON", "--no-inlines", "--no-demangle",
            "--no-debuginfod", f"--debug-file-directory={scratch}", f"--fallback-debug-path={scratch}",
            f"--obj={path}", *map(hex, addresses),
        ]))
        for address, result in zip(addresses, results, strict=True):
            [frame] = result["Symbol"]
            name = frame["FunctionName"]
            if int(result["Address"], 16) == address and name in selected[address]:
                return {"address": hex(address), "function": name, "non_exported": bool(non_exported)}
    raise ValueError("LLVM could not resolve a selected regular .symtab function")


def verify_elf_pair(llvm_bin: Path, abi: str, runtime: Path, symbols: Path, scratch: Path) -> dict:
    build_id = _build_id(_read_elf(llvm_bin, runtime, abi, "--notes"))
    elf = _read_elf(llvm_bin, symbols, abi, "--notes", "--sections", "--symbols", "--dyn-syms")
    symbol_id = _build_id(elf)
    if build_id != symbol_id:
        raise ValueError(f"ELF Build ID mismatch: runtime {build_id}, symbols {symbol_id}")
    return {"build_id": build_id, **_resolve_function(llvm_bin, symbols, elf, scratch)}
