"""scripts/patch-pandora-sar.sh 的单元测试（platform-spi #947）：只替换列出的旧版本，应用版本不够新或找不到时失败。

运行：python3 -m unittest scripts/test_patch_pandora_sar.py
"""

import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "patch-pandora-sar.sh"


class PatchPandoraSarTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.shared = Path(self._tmp.name) / "mw.sar" / "shared"
        self.lib = Path(self._tmp.name) / "lib"
        self.shared.mkdir(parents=True)
        self.lib.mkdir()
        (self.shared / "httpcore5-5.4.3.jar").write_bytes(b"core")

    def tearDown(self):
        self._tmp.cleanup()

    def run_patch(self):
        return subprocess.run(["bash", str(SCRIPT), str(self.shared.parent), str(self.lib)],
                              capture_output=True, text=True, check=False)

    def names(self):
        return sorted(p.name for p in self.shared.iterdir())

    def test_the_vulnerable_jar_is_replaced(self):
        (self.shared / "httpclient5-5.6.1.jar").write_bytes(b"old")
        (self.lib / "httpclient5-5.6.5.jar").write_bytes(b"new")
        p = self.run_patch()
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertEqual(self.names(), ["httpclient5-5.6.5.jar", "httpcore5-5.4.3.jar"])
        self.assertEqual((self.shared / "httpclient5-5.6.5.jar").read_bytes(), b"new")

    def test_an_upgraded_or_empty_sar_is_left_alone(self):
        self.assertEqual(self.run_patch().returncode, 0)
        (self.shared / "httpclient5-5.6.4.jar").write_bytes(b"sar")
        self.assertEqual(self.run_patch().returncode, 0)
        self.assertEqual(self.names(), ["httpclient5-5.6.4.jar", "httpcore5-5.4.3.jar"])

    def test_the_spring_jars_are_replaced_as_a_group(self):
        modules = ("aop", "beans", "context", "core", "expression")
        for m in modules:
            (self.shared / f"spring-{m}-7.0.8.jar").write_bytes(b"old")
            (self.lib / f"spring-{m}-7.0.10.jar").write_bytes(b"new")
        (self.lib / "spring-context-support-7.0.10.jar").write_bytes(b"other")
        p = self.run_patch()
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertEqual(self.names(), ["httpcore5-5.4.3.jar"] + [f"spring-{m}-7.0.10.jar" for m in modules])

    def test_a_missing_ambiguous_or_old_app_version_fails(self):
        (self.shared / "httpclient5-5.6.1.jar").write_bytes(b"old")
        self.assertEqual(self.run_patch().returncode, 1)
        (self.lib / "httpclient5-5.6.3.jar").write_bytes(b"x")
        self.assertEqual(self.run_patch().returncode, 1)
        (self.lib / "httpclient5-5.6.10.jar").write_bytes(b"x")
        self.assertEqual(self.run_patch().returncode, 1)
        self.assertIn("httpclient5-5.6.1.jar", self.names())
        (self.lib / "httpclient5-5.6.3.jar").unlink()
        self.assertEqual(self.run_patch().returncode, 0)
        self.assertIn("httpclient5-5.6.10.jar", self.names())


if __name__ == "__main__":
    unittest.main()
