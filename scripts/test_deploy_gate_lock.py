"""deploy-dev-local.sh 取门禁锁（scripts/lib/gate-lock-wait.sh）的单元测试。

部署的镜像构建与门禁同时跑会让 Colima VM OOM，部署全程持有门禁的 mkdir 锁；等锁的进程名不能让门禁包装脚本的
pgrep 模式匹配到，否则门禁持锁后等部署、部署等锁，互相等待（见 gate-lock-wait.sh 开头注释）。

运行：python3 -m unittest scripts/test_deploy_gate_lock.py
"""

import os
import re
import signal
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEPLOY = "scripts/deploy-dev-local.sh"
WAIT = "scripts/lib/gate-lock-wait.sh"
# 门禁包装脚本 run-gate.sh 判断"dev 部署进行中"所用的 pgrep -f 模式（原样）
RUN_GATE_DEPLOY_PATTERN = re.compile(r"^[^ ]*bash [^ ]*deploy-dev-local\.sh")


def command_of(pid: int) -> str:
    return subprocess.run(["ps", "-o", "command=", "-p", str(pid)], capture_output=True, text=True).stdout.strip()


def dead_pid() -> int:
    p = subprocess.Popen(["true"])
    p.wait()
    return p.pid


class GateLockTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name)
        self.lock = self.dir / "gate.lock"
        self.env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
            "HOME": str(self.dir),
            "SHOP_GATE_LOCK": str(self.lock),
            "SHOP_GATE_LOCK_POLL": "0.1",
            "SHOP_GATE_LOCK_REPORT": "0",
            # prod 在取锁之后立即退出（exit 2），不会真的构建或部署
            "DEPLOY_ENV": "prod",
        }
        self.holders = []

    def tearDown(self):
        for h in self.holders:
            h.kill()
            h.wait()
        self._tmp.cleanup()

    def hold_lock_with_live_process(self) -> int:
        holder = subprocess.Popen(["sleep", "60"])
        self.holders.append(holder)
        self.lock.mkdir()
        (self.lock / "pid").write_text(f"{holder.pid}\n")
        return holder.pid

    def run_deploy(self):
        return subprocess.run(["bash", DEPLOY], cwd=ROOT, env=self.env, capture_output=True, text=True, timeout=30)

    def test_free_lock_is_taken_and_released_on_exit(self):
        p = self.run_deploy()
        self.assertEqual(p.returncode, 2, p.stderr)
        self.assertIn("deploy-prod.sh", p.stderr)  # 确实执行到了部署脚本正文
        self.assertFalse(self.lock.exists(), "部署退出后应释放自己持有的锁")

    def test_stale_lock_with_dead_pid_is_cleared(self):
        self.lock.mkdir()
        (self.lock / "pid").write_text(f"{dead_pid()}\n")
        p = self.run_deploy()
        self.assertEqual(p.returncode, 2, p.stderr)
        self.assertFalse(self.lock.exists())

    def test_waits_while_live_holder_then_proceeds_and_reports_who(self):
        holder = self.hold_lock_with_live_process()
        p = subprocess.Popen(["bash", DEPLOY], cwd=ROOT, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        try:
            time.sleep(1.0)
            self.assertIsNone(p.poll(), "持锁进程存活时部署应等待")
            self.assertEqual((self.lock / "pid").read_text().strip(), str(holder))
            # 防死锁：等锁期间的命令行不能被 run-gate.sh 的部署检测模式匹配到
            cmd = command_of(p.pid)
            self.assertIn("gate-lock-wait.sh", cmd)
            self.assertIsNone(RUN_GATE_DEPLOY_PATTERN.search(cmd), cmd)
            # 持锁方放锁 → 部署取到锁、执行、退出时释放
            (self.lock / "pid").unlink()
            self.lock.rmdir()
            _, err = p.communicate(timeout=30)
        finally:
            if p.poll() is None:
                p.kill()
        self.assertEqual(p.returncode, 2, err)
        self.assertIn(f"持锁 pid {holder}", err)
        self.assertIn("sleep 60", err)
        self.assertFalse(self.lock.exists())

    def test_killed_while_waiting_does_not_remove_others_lock(self):
        holder = self.hold_lock_with_live_process()
        p = subprocess.Popen(["bash", DEPLOY], cwd=ROOT, env=self.env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(0.5)
        p.send_signal(signal.SIGTERM)
        p.wait(timeout=10)
        self.assertEqual((self.lock / "pid").read_text().strip(), str(holder))

    def test_lock_pid_is_the_process_that_runs_the_protected_script(self):
        target = self.dir / "target.sh"
        out = self.dir / "out.txt"
        target.write_text(f'echo "$$ $SHOP_GATE_LOCK_HELD $(cat "$SHOP_GATE_LOCK/pid")" > "{out}"\n')
        p = subprocess.Popen(["bash", WAIT, str(target)], cwd=ROOT, env=self.env)
        p.wait(timeout=10)
        self.assertEqual(out.read_text().split(), [str(p.pid), "1", str(p.pid)])

    def test_env_file_gate_lock_is_used_when_caller_sets_none(self):
        # 中国站 staging 在 m6 上与 m6 门禁共用 ~/gate/lock（env 文件 DEPLOY_GATE_LOCK，cn-#50）：等的是 $HOME/gate/lock，不是缺省的 /tmp 锁。
        # 用持锁的存活进程挡住，确认在等那把锁后终止（不让它真的部署）
        lock = self.dir / "gate" / "lock"
        lock.mkdir(parents=True)
        holder = subprocess.Popen(["sleep", "60"])
        self.holders.append(holder)
        (lock / "pid").write_text(f"{holder.pid}\n")
        env = dict(self.env, DEPLOY_ENV="cn-staging", SHOP_REMOTE_DEPLOY="1")
        del env["SHOP_GATE_LOCK"]
        p = subprocess.Popen(["bash", DEPLOY], cwd=ROOT, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        try:
            time.sleep(1.0)
            self.assertIsNone(p.poll(), "m6 门禁锁被占用时部署应等待")
        finally:
            p.send_signal(signal.SIGTERM)
            _, err = p.communicate(timeout=10)
        self.assertIn(f"等门禁锁 {lock}", err)
        self.assertEqual((lock / "pid").read_text().strip(), str(holder.pid))

    def test_lock_held_by_deploy_matches_run_gate_pattern(self):
        # 取到锁之后命令行恢复为 bash scripts/deploy-dev-local.sh，门禁据此知道部署在进行（只会在锁上排队）
        self.assertIsNotNone(RUN_GATE_DEPLOY_PATTERN.search(f"bash {DEPLOY}"))
        self.assertIsNone(RUN_GATE_DEPLOY_PATTERN.search(f"bash {WAIT} {DEPLOY}"))


if __name__ == "__main__":
    unittest.main()
