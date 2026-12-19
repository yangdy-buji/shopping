#!/usr/bin/env python3
"""scripts/release/build-ship*.sh 的参数校验与 prod-build 不可部署（不连任何主机、不构建）。"""
import os
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def run(*args, env=None):
    return subprocess.run(
        ["bash", *args], cwd=ROOT, capture_output=True, text=True,
        env={**os.environ, **(env or {})}, timeout=60,
    )


class BuildShipArgsTest(unittest.TestCase):
    def test_remote_requires_full_sha(self):
        r = run("scripts/release/build-ship-remote.sh", "--sha", "abc")
        self.assertEqual(r.returncode, 2)
        self.assertIn("40 位", r.stderr)

    def test_remote_refuses_sha_not_checked_out(self):
        r = run("scripts/release/build-ship-remote.sh", "--sha", "0" * 40)
        self.assertEqual(r.returncode, 2)
        self.assertIn("拒绝", r.stderr)

    def test_build_ship_needs_registry_or_target(self):
        env = {"SHOP_GATE_LOCK_HELD": "1", "SHOP_GATE_LOCK": "/nonexistent-lock", "REGISTRY": ""}
        r = run("scripts/release/build-ship.sh", "--sha", "0" * 40, env=env)
        self.assertEqual(r.returncode, 2)
        self.assertIn("REGISTRY", r.stderr)

    def test_prod_build_is_not_deployable(self):
        r = run("scripts/deploy-remote.sh", "prod-build", "deploy")
        self.assertEqual(r.returncode, 2)
        self.assertIn("不是部署环境", r.stderr)


if __name__ == "__main__":
    unittest.main()
