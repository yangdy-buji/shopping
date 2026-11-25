"""scripts/lib/deploy-common.sh reclaim_vm_disk 的单元测试（platform-spi #927，部署后把 Colima 虚拟机空出的磁盘还给宿主机）。

用假的 colima / docker 命令跑公共函数，不碰真实虚拟机。运行：python3 -m unittest scripts/test_deploy_reclaim_disk.py
"""

import os
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"


class ReclaimVmDiskTest(unittest.TestCase):
    def run_reclaim(self, docker_name="colima", colima="echo '/mnt/lima-colima: 20.1 GiB trimmed'", timeout=None):
        """返回 (退出码, stdout, stderr, colima 收到的参数行)。colima 为 None 时不放假命令。"""
        with tempfile.TemporaryDirectory() as tmp:
            bindir = Path(tmp) / "bin"
            bindir.mkdir()
            calls = Path(tmp) / "calls"
            fakes = {"docker": f"echo '{docker_name}'"}
            if colima is not None:
                # 读完标准输入再返回：真实 colima ssh 会吞掉调用方的标准输入
                fakes["colima"] = f'echo "$*" >> "{calls}"; cat >> "{calls}"; {colima}'
            for name, body in fakes.items():
                f = bindir / name
                f.write_text(f"#!/bin/sh\n{body}\n", encoding="utf-8")
                f.chmod(0o755)
            env = {"PATH": f"{bindir}:/usr/bin:/bin", "HOME": tmp}
            if timeout is not None:
                env["VM_TRIM_TIMEOUT"] = str(timeout)
            p = subprocess.run(
                ["bash", "-c", f'set -euo pipefail; . "{LIB}"; reclaim_vm_disk; echo after'],
                env=env, input="caller-stdin\n", capture_output=True, text=True, check=False, timeout=30,
            )
            return p.returncode, p.stdout, p.stderr, calls.read_text(encoding="utf-8") if calls.exists() else ""

    def test_trims_all_filesystems_without_reading_caller_stdin(self):
        rc, out, err, calls = self.run_reclaim()
        self.assertEqual(rc, 0, err)
        self.assertEqual(calls, "ssh -- sudo -n fstrim -a -v\n")
        self.assertIn("20.1 GiB trimmed", out)
        self.assertTrue(out.endswith("after\n"), out)

    def test_skips_when_colima_is_not_installed(self):
        rc, out, err, calls = self.run_reclaim(colima=None)
        self.assertEqual((rc, out, err, calls), (0, "after\n", "", ""))

    def test_skips_when_docker_is_not_colima(self):
        rc, out, err, calls = self.run_reclaim(docker_name="docker-desktop")
        self.assertEqual((rc, out, err, calls), (0, "after\n", "", ""))

    def test_failure_only_warns(self):
        rc, out, err, _ = self.run_reclaim(colima="echo 'sudo: a password is required' >&2; exit 1")
        self.assertEqual((rc, out), (0, "after\n"))
        self.assertIn("警告", err)
        self.assertIn("a password is required", err)

    def test_hang_is_cut_off(self):
        rc, out, err, _ = self.run_reclaim(colima="exec sleep 20", timeout=1)
        self.assertEqual((rc, out), (0, "after\n"))
        self.assertIn("警告", err)

    def test_hang_in_child_process_holding_output_is_cut_off(self):
        """真实的 colima ssh 卡住时，占着输出的是它的子进程 limactl / ssh：只结束 colima 不够，要结束整个进程组。"""
        with tempfile.TemporaryDirectory() as tmp:
            pidfile = Path(tmp) / "child"
            start = time.monotonic()
            rc, out, err, _ = self.run_reclaim(colima=f'sleep 20 & echo $! > "{pidfile}"; wait', timeout=1)
            self.assertLess(time.monotonic() - start, 10)
            self.assertEqual((rc, out), (0, "after\n"))
            self.assertIn("警告", err)
            time.sleep(0.2)
            with self.assertRaises(ProcessLookupError):
                os.kill(int(pidfile.read_text(encoding="utf-8")), 0)

    def test_dev_deploy_calls_it_after_image_cleanup_and_prod_does_not(self):
        dev = (ROOT / "scripts" / "deploy-dev-local.sh").read_text(encoding="utf-8")
        self.assertRegex(dev, r"\n    cleanup_images\n    reclaim_vm_disk\n    exit 0\n")
        prod = (ROOT / "scripts" / "deploy-prod.sh").read_text(encoding="utf-8")
        self.assertNotIn("reclaim_vm_disk", prod)


if __name__ == "__main__":
    unittest.main()
