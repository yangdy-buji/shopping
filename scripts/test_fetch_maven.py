#!/usr/bin/env python3
"""scripts/ci/fetch-maven.sh 的自测（platform-spi #944）：mvnw 用桩，不联网。"""
from __future__ import annotations

import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "ci" / "fetch-maven.sh"
# 桩：记录每次用的下载地址；DIRECT_OK / MIRROR_OK 决定直连、走镜像源是否成功
MVNW = """#!/bin/bash
echo "${MVNW_REPOURL:-direct}" >> calls
if [ -z "${MVNW_REPOURL:-}" ]; then [ "$DIRECT_OK" = 1 ]; else [ "$MIRROR_OK" = 1 ]; fi
"""


class FetchMavenTest(unittest.TestCase):
    def run_script(self, direct_ok: int, mirror_ok: int) -> tuple[int, list[str], str]:
        with tempfile.TemporaryDirectory() as d:
            cwd = pathlib.Path(d)
            (cwd / "mvnw").write_text(MVNW)
            (cwd / "mvnw").chmod(0o755)
            github_env = cwd / "github_env"
            github_env.touch()
            env = {k: v for k, v in os.environ.items() if k != "MVNW_REPOURL"} | {
                "DIRECT_OK": str(direct_ok), "MIRROR_OK": str(mirror_ok), "FETCH_MAVEN_WAIT": "0",
                "MAVEN_FALLBACK_URL": "https://mirror.test/maven2", "GITHUB_ENV": str(github_env),
            }
            r = subprocess.run(["bash", str(SCRIPT)], cwd=cwd, env=env, capture_output=True, text=True, timeout=30)
            return r.returncode, (cwd / "calls").read_text().split(), github_env.read_text()

    def test_direct_download_leaves_environment_alone(self):
        self.assertEqual(self.run_script(1, 1), (0, ["direct"], ""))

    def test_falls_back_to_mirror_and_exports_it_for_later_steps(self):
        code, calls, env = self.run_script(0, 1)
        self.assertEqual(code, 0)
        self.assertEqual(calls, ["direct"] * 3 + ["https://mirror.test/maven2"])
        self.assertEqual(env, "MVNW_REPOURL=https://mirror.test/maven2\n")

    def test_fails_when_both_are_down(self):
        code, calls, env = self.run_script(0, 0)
        self.assertEqual((code, len(calls), env), (1, 6, ""))


if __name__ == "__main__":
    unittest.main()
