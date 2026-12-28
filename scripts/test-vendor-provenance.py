#!/usr/bin/env python3
"""Check the pinned AndroidX source files without downloading anything."""
import hashlib
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
GRAPHICS = ROOT / "graphics-path"


class VendorProvenanceTest(unittest.TestCase):
    def test_androidx_source_inventory_and_digests(self):
        files = [GRAPHICS / "proguard-rules.pro"]
        for directory in ("java", "jni", "resources"):
            for path in (GRAPHICS / "src/main" / directory).rglob("*"):
                self.assertFalse(path.is_symlink(), path)
                if path.is_file() and path.name not in {"Android.mk", "Application.mk"}:
                    files.append(path)
        actual = "".join(
            f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.relative_to(GRAPHICS)}\n"
            for path in sorted(files)
        )
        self.assertEqual((GRAPHICS / "SOURCES.sha256").read_text(), actual)

    def test_local_binary_repository_is_retired(self):
        self.assertFalse((ROOT / "vendor/soramitsu-maven").exists())
        self.assertNotIn("vendor/soramitsu-maven", (ROOT / "settings.gradle.kts").read_text())


if __name__ == "__main__":
    unittest.main()
