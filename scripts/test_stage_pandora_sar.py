"""scripts/stage-pandora-sar.sh 的单元测试（变更 b2b-#40 评审 M3、M6）：来源与入库清单逐文件比对，缺来源时按 PANDORA_SAR_REQUIRED 决定成败。

运行：python3 -m unittest scripts/test_stage_pandora_sar.py
"""

import hashlib
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "stage-pandora-sar.sh"


class StagePandoraSarTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)
        self.src = self.tmp / "mw.sar"
        for rel, body in (("lib/a.jar", b"A"), ("shared/b.jar", b"B"),
                          ("plugins/plugin-light-rpc/plugin.properties", b"name=plugin-light-rpc\n"),
                          ("version.properties", b"build.time=2026-11-25T14:44:21Z\n")):
            f = self.src / rel
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_bytes(body)
        self.manifest = self.tmp / "manifest.sha256"
        self.manifest.write_text(self.listing())
        self.dest = self.tmp / "stage" / "mw.sar"

    def tearDown(self):
        self._tmp.cleanup()

    def listing(self):
        lines = []
        for f in sorted(p for p in self.src.rglob("*") if p.is_file()):
            rel = "./" + f.relative_to(self.src).as_posix()
            lines.append(f"{hashlib.sha256(f.read_bytes()).hexdigest()}  {rel}")
        return "\n".join(lines) + "\n"

    def run_stage(self, **extra):
        env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(self.tmp / "home"),
               "PANDORA_SAR_SOURCE": str(self.src), "PANDORA_SAR_DEST": str(self.dest),
               "PANDORA_SAR_MANIFEST": str(self.manifest), **extra}
        return subprocess.run(["bash", str(SCRIPT)], env=env, capture_output=True, text=True, check=False, cwd=ROOT)

    def test_a_matching_source_is_copied(self):
        p = self.run_stage()
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertEqual((self.dest / "lib/a.jar").read_bytes(), b"A")
        self.assertIn("与清单一致", p.stdout)

    def test_a_changed_or_extra_file_fails(self):
        (self.src / "lib/a.jar").write_bytes(b"changed")
        p = self.run_stage()
        self.assertEqual(p.returncode, 1)
        self.assertIn("不一致", p.stderr)
        self.assertFalse((self.dest / "lib").exists())
        (self.src / "lib/a.jar").write_bytes(b"A")
        (self.src / "lib/extra.jar").write_bytes(b"X")
        self.assertEqual(self.run_stage().returncode, 1)

    def test_a_missing_source_is_skipped_unless_required(self):
        missing = str(self.tmp / "nowhere")
        p = self.run_stage(PANDORA_SAR_SOURCE=missing)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertTrue(self.dest.is_dir())
        self.assertEqual(list(self.dest.iterdir()), [])
        self.assertEqual(self.run_stage(PANDORA_SAR_SOURCE=missing, PANDORA_SAR_REQUIRED="1").returncode, 1)

    def test_the_committed_manifest_lists_an_extracted_sar(self):
        lines = (ROOT / "deploy/pandora/manifest.sha256").read_text().splitlines()
        names = [l.split("  ", 1)[1] for l in lines]
        self.assertIn("./version.properties", names)
        self.assertIn("./plugins/plugin-light-rpc/plugin.properties", names)
        self.assertTrue(any(n.startswith("./lib/") for n in names))
        self.assertTrue(any(n.startswith("./shared/") for n in names))
        self.assertEqual(names, sorted(names))


if __name__ == "__main__":
    unittest.main()
