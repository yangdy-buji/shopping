#!/usr/bin/env python3
"""scripts/ci/image-scan.sh（每晚镜像漏洞扫描汇总，platform-spi #933）的自测：docker 与 trivy 用桩。"""
from __future__ import annotations

import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "ci" / "image-scan.sh"

# 桩：trivy 按镜像名写明细表；镜像名含 vuln 时两段各 1 条，含 broken 时失败且不写文件
TRIVY_STUB = r"""#!/bin/bash
img=$2; name=$(echo "$img" | tr '/:' '__'); f=target/security/trivy-image-$name.txt
case "$img" in
  *broken*) exit 3 ;;
  *vuln*) printf 'ubuntu (Total: 1 (HIGH: 1))\nJava (Total: 1 (HIGH: 1))\n' > "$f"; exit 1 ;;
  *) printf 'ubuntu (Total: 0)\n' > "$f"; exit 0 ;;
esac
"""
DOCKER_STUB = """#!/bin/bash
case "$*" in *missing*) exit 1 ;; esac
exit 0
"""


class ImageScanTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        subprocess.run(["git", "init", "-q"], cwd=self.tmp, check=True)
        bin_ = self.tmp / "bin"
        bin_.mkdir()
        for name, text in (("trivy-stub", TRIVY_STUB), ("docker", DOCKER_STUB)):
            (bin_ / name).write_text(text)
            (bin_ / name).chmod(0o755)
        self.env = dict(os.environ, PATH=f"{bin_}:{os.environ['PATH']}", SHOP_IMAGE_SCAN_TRIVY=f"{bin_}/trivy-stub image")
        self.out = self.tmp / "out"

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def scan(self, *images: str) -> str:
        r = subprocess.run(["bash", str(SCRIPT), str(self.out), *images], cwd=self.tmp, env=self.env, capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)  # 总是 0，不阻断
        return (self.out / "image-scan.md").read_text()

    def test_clean(self):
        self.assertTrue(self.scan("ci-app:local", "ci-web:local").startswith("镜像扫描：无高危"))

    def test_counts_high_and_attaches_detail(self):
        md = self.scan("ci-app:local", "ci-vuln:local")
        self.assertTrue(md.startswith("镜像扫描：高危 2 条"), md)
        self.assertIn("### ci-vuln:local", md)
        self.assertIn("| ci-app:local | 无 |", md)

    def test_missing_or_failed_scan_is_incomplete(self):
        md = self.scan("ci-missing:local", "ci-broken:local")
        self.assertTrue(md.startswith("镜像扫描：未完成"), md)
        self.assertIn("未构建", md)
        self.assertIn("扫描失败", md)


if __name__ == "__main__":
    unittest.main()
