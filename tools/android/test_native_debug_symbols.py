#!/usr/bin/env python3
"""Exercise exact-bundle symbol packaging with real cross-linked Android ELF files."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import shlex
import subprocess
import sys
import tempfile
import unittest
import zipfile

SCRIPT = Path(__file__).with_name("package-native-debug-symbols.py")
TENCENT = (
    "arm64-v8a/libtencent_cpu_features.so", "arm64-v8a/libtencent_jni.so", "arm64-v8a/libtencent_jni_simd.so",
    "x86_64/libtencent_cpu_features.so", "x86_64/libtencent_jni.so", "x86_64/libtencent_jni_simd.so",
)
MOZILLA = ("arm64-v8a/libmozilla_jni.so", "x86_64/libmozilla_jni.so")
TINY_ASR = ("arm64-v8a/libtinyasr.so", "x86_64/libtinyasr.so")
OWNED = TENCENT + MOZILLA + TINY_ASR
SYMBOL_METADATA = "BUNDLE-METADATA/com.android.tools.build.debugsymbols/"
THIRD_PARTY = ("base/lib/arm64-v8a/libthird.so", "feature/lib/x86_64/libother.so")


class NativeDebugSymbolsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.llvm_bin = Path(os.environ["NATIVE_DEBUG_SYMBOLS_LLVM_BIN"]).resolve(strict=True)
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        cls.root = Path(temporary.name)
        cls.runtime = {}
        cls.symbols = {}
        for index, member in enumerate(OWNED):
            abi, library = member.split("/")
            directory = cls.root / abi / library
            directory.mkdir(parents=True)
            source = directory / "fixture.c"
            if library == "libtencent_cpu_features.so":
                code = f"int fixture_export(int input) {{ return input + {index}; }}\n"
            else:
                code = ("static __attribute__((noinline)) int fixture_local(int input) "
                        f"{{ return input + {index}; }}\n"
                        "int fixture_export(int input) { return fixture_local(input); }\n")
            source.write_text(code, encoding="ascii")
            original = directory / "original.so"
            symbols = directory / "symbols.so"
            runtime = directory / "runtime.so"
            target = "aarch64-linux-android26" if abi == "arm64-v8a" else "x86_64-linux-android26"
            cls.llvm("clang", f"--target={target}", "-fuse-ld=lld", "-nostdlib", "-shared", "-g",
                     "-Wl,--build-id=sha1", str(source), "-o", str(original))
            cls.llvm("llvm-objcopy", "--strip-debug", str(original), str(symbols))
            cls.llvm("llvm-strip", "--strip-all", "-o", str(runtime), str(original))
            cls.runtime[member] = runtime.read_bytes()
            cls.symbols[member] = symbols.read_bytes()

    @classmethod
    def llvm(cls, tool: str, *args: str) -> str:
        result = subprocess.run([str(cls.llvm_bin / tool), *args], capture_output=True, text=True, check=False)
        if result.returncode:
            raise RuntimeError(f"{tool} {args}: exit {result.returncode}\n{result.stderr}")
        return result.stdout

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.bundle = self.directory / "release.aab"
        self.tencent = self.directory / "tencent.symbols.zip"
        self.mozilla = self.directory / "mozilla.symbols.zip"
        self.output = self.directory / "proof"
        self.bundle_members = {f"base/lib/{name}": data for name, data in self.runtime.items()}
        self.bundle_members.update({f"{SYMBOL_METADATA}{name}.sym": self.symbols[name] for name in TINY_ASR})
        self.bundle_members.update({name: self.runtime[TENCENT[0 if "arm64" in name else 3]] for name in THIRD_PARTY})
        self.tencent_members = {name: self.symbols[name] for name in TENCENT}
        self.write_zip(self.bundle, self.bundle_members.items())
        self.write_zip(self.tencent, self.tencent_members.items())
        self.write_zip(self.mozilla, ((name, self.symbols[name]) for name in MOZILLA))

    def write_zip(self, path, members) -> None:
        with zipfile.ZipFile(path, "w") as archive:
            for name, data in members:
                archive.writestr(name, data)

    def package(self) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(SCRIPT), "--bundle", str(self.bundle),
                               "--tencent-symbols", str(self.tencent), "--mozilla-symbols", str(self.mozilla),
                               "--llvm-bin", str(self.llvm_bin), "--output-dir", str(self.output)],
                              text=True, capture_output=True)

    def rejects(self, reason: str) -> None:
        result = self.package()
        self.assertEqual(1, result.returncode, result.stderr)
        self.assertIn(reason, result.stderr)
        self.assertFalse(self.output.exists())

    def test_exact_archive_and_report(self) -> None:
        result = self.package()
        self.assertEqual(0, result.returncode, result.stderr)
        archive_path = self.output / "native-debug-symbols.zip"
        report = json.loads((self.output / "native-debug-symbols.json").read_text(encoding="utf-8"))
        self.assertEqual(hashlib.sha256(self.bundle.read_bytes()).hexdigest(), report["bundle_sha256"])
        self.assertEqual(hashlib.sha256(archive_path.read_bytes()).hexdigest(), report["symbols_sha256"])
        self.assertEqual(2, report["unmatched_third_party_count"])
        self.assertEqual(list(THIRD_PARTY), [item["bundle_entry"] for item in report["unmatched_third_party"]])
        with zipfile.ZipFile(archive_path) as archive:
            self.assertEqual(sorted(OWNED), archive.namelist())
            for info in report["owned"]:
                member = info["symbol_entry"]
                self.assertEqual(f"base/lib/{member}", info["bundle_entry"])
                self.assertEqual(self.symbols[member], archive.read(member))
                abi, library = member.split("/")
                expected_id = self.llvm("llvm-readelf", "--notes", str(self.root / abi / library / "runtime.so"))
                self.assertIn(f"Build ID: {info['build_id']}", expected_id)
                private = library != "libtencent_cpu_features.so"
                self.assertEqual(private, info["non_exported"])
                self.assertEqual("fixture_local" if private else "fixture_export", info["function"])
        self.assertEqual(sorted(OWNED), [info["symbol_entry"] for info in report["owned"]])

    def test_rejects_comparison_library(self) -> None:
        self.bundle_members["base/lib/arm64-v8a/liblistening_whisper.so"] = self.runtime[TINY_ASR[0]]
        self.write_zip(self.bundle, self.bundle_members.items())
        self.rejects("Comparison library in release bundle")

    def test_missing_tiny_asr_symbols(self) -> None:
        self.bundle_members.pop(f"{SYMBOL_METADATA}{TINY_ASR[0]}.sym")
        self.write_zip(self.bundle, self.bundle_members.items())
        self.rejects("Missing bundled symbols: ['arm64-v8a/libtinyasr.so']")

    def test_mismatched_tiny_asr_symbols(self) -> None:
        self.bundle_members[f"{SYMBOL_METADATA}{TINY_ASR[0]}.sym"] = self.symbols[MOZILLA[0]]
        self.write_zip(self.bundle, self.bundle_members.items())
        self.rejects("ELF Build ID mismatch")

    def test_duplicate_tiny_asr_symbols(self) -> None:
        key = f"{SYMBOL_METADATA}{TINY_ASR[0]}.sym"
        with self.assertWarns(UserWarning):
            self.write_zip(self.bundle, [*self.bundle_members.items(), (key, self.symbols[TINY_ASR[0]])])
        self.rejects("Invalid or duplicate bundled symbols")

    def test_missing_sidecar(self) -> None:
        self.tencent.unlink()
        self.rejects("tencent.symbols.zip")

    def test_missing_symbol_pair(self) -> None:
        self.tencent_members.pop(TENCENT[2])
        self.write_zip(self.tencent, self.tencent_members.items())
        self.rejects("missing ['arm64-v8a/libtencent_jni_simd.so']")

    def test_missing_bundle_pair(self) -> None:
        self.bundle_members.pop(f"base/lib/{MOZILLA[0]}")
        self.write_zip(self.bundle, self.bundle_members.items())
        self.rejects("missing ['arm64-v8a/libmozilla_jni.so']")

    def test_swapped_symbols_for_same_abi(self) -> None:
        self.tencent_members[TENCENT[1]], self.tencent_members[TENCENT[2]] = (
            self.tencent_members[TENCENT[2]], self.tencent_members[TENCENT[1]])
        self.write_zip(self.tencent, self.tencent_members.items())
        self.rejects("ELF Build ID mismatch")

    def test_duplicate_symbol_input(self) -> None:
        with self.assertWarns(UserWarning):
            self.write_zip(self.tencent, [*self.tencent_members.items(), (TENCENT[0], self.symbols[TENCENT[0]])])
        self.rejects("Duplicate symbol member")

    def test_unexpected_sidecar_member(self) -> None:
        self.tencent_members["../unexpected.so"] = self.symbols[TENCENT[0]]
        self.write_zip(self.tencent, self.tencent_members.items())
        self.rejects("unexpected ['../unexpected.so']")

    def test_bundle_changes_after_its_inventory_is_read(self) -> None:
        wrapped = self.directory / "llvm-bin"
        wrapped.mkdir()
        readelf = shlex.quote(str(self.llvm_bin / "llvm-readelf"))
        bundle = shlex.quote(str(self.bundle))
        wrapper = wrapped / "llvm-readelf"
        wrapper.write_text(f'#!/bin/sh\nprintf x >> {bundle} || exit 3\nexec {readelf} "$@"\n', encoding="utf-8")
        wrapper.chmod(0o700)
        (wrapped / "llvm-symbolizer").symlink_to(self.llvm_bin / "llvm-symbolizer")
        self.llvm_bin = wrapped
        self.rejects("Bundle changed during native symbol verification")

    def test_duplicate_owned_bundle_pair_across_modules(self) -> None:
        self.bundle_members[f"feature/lib/{MOZILLA[0]}"] = self.runtime[MOZILLA[0]]
        self.write_zip(self.bundle, self.bundle_members.items())
        self.rejects("Duplicate owned bundle ABI/library pair")

    def test_missing_build_id(self) -> None:
        member = TENCENT[3]
        abi, library = member.split("/")
        no_id = self.directory / "no-id.so"
        self.llvm("llvm-objcopy", "--remove-section=.note.gnu.build-id",
                  str(self.root / abi / library / "runtime.so"), str(no_id))
        self.bundle_members[f"base/lib/{member}"] = no_id.read_bytes()
        self.write_zip(self.bundle, self.bundle_members.items())
        self.rejects("Missing or ambiguous ELF Build ID")

    def test_build_id_and_resolvable_export_do_not_replace_regular_table(self) -> None:
        member = TENCENT[3]
        abi, library = member.split("/")
        path = self.root / abi / library / "runtime.so"
        def build_id(object_path):
            [line] = [line.strip() for line in self.llvm("llvm-readelf", "--notes", str(object_path)).splitlines()
                      if "Build ID:" in line]
            return line

        self.assertEqual(build_id(path.with_name("symbols.so")), build_id(path))
        self.assertNotIn(".symtab", self.llvm("llvm-readelf", "--sections", str(path)))
        address, kind, name = self.llvm("llvm-nm", "--dynamic", "--defined-only", str(path)).split()
        self.assertEqual(("T", "fixture_export"), (kind, name))
        self.assertEqual(name, self.llvm("llvm-symbolizer", "--no-debuginfod", "--no-inlines",
                                         f"--obj={path}", f"0x{address}").splitlines()[0])
        self.tencent_members[member] = self.runtime[member]
        self.write_zip(self.tencent, self.tencent_members.items())
        self.rejects("No usable regular ELF .symtab")

    def test_never_overwrites_a_retained_report(self) -> None:
        self.output.mkdir()
        retained = self.output / "native-debug-symbols.json"
        retained.write_bytes(b"prior release evidence")
        result = self.package()
        self.assertEqual(1, result.returncode, result.stderr)
        self.assertEqual(b"prior release evidence", retained.read_bytes())
        self.assertFalse((self.output / "native-debug-symbols.zip").exists())


if __name__ == "__main__":
    unittest.main()
