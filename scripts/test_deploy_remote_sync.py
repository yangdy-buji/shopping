#!/usr/bin/env python3
"""deploy-remote.sh 的同步：远端部署仓库保持完整历史（platform-spi #929）。ssh 用桩在本机执行，不连任何主机。"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "deploy-remote.sh"


class DeployRemoteSyncTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.home = self.tmp / "home"
        self.home.mkdir()
        bin_dir = self.tmp / "bin"
        bin_dir.mkdir()
        ssh = bin_dir / "ssh"
        # 去掉选项与主机名，其余在“远端主目录”里执行
        ssh.write_text(
            '#!/usr/bin/env bash\n'
            'while [ $# -gt 0 ]; do case "$1" in -o|-p) shift 2 ;; -*) shift ;; *) break ;; esac; done\n'
            'shift\n'
            f'export HOME={self.home}\ncd "$HOME"\nexec bash -c "$*"\n'
        )
        ssh.chmod(0o755)
        self.env = {
            **{k: v for k, v in os.environ.items() if not k.startswith("GIT_")},
            "PATH": f"{bin_dir}:{os.environ['PATH']}",
            "GIT_CONFIG_GLOBAL": "/dev/null",
            "GIT_CONFIG_SYSTEM": "/dev/null",
            "GIT_SSH_COMMAND": str(ssh),
            "GIT_AUTHOR_NAME": "t",
            "GIT_AUTHOR_EMAIL": "t@example.test",
            "GIT_COMMITTER_NAME": "t",
            "GIT_COMMITTER_EMAIL": "t@example.test",
        }
        self.local = self.tmp / "local"
        self.git(self.tmp, "init", "-q", "-b", "main", str(self.local))
        (self.local / "deploy/env").mkdir(parents=True)
        (self.local / "scripts").mkdir()
        (self.local / "deploy/env/staging.env").write_text("DEPLOY_SSH_HOST=fake\nDEPLOY_REMOTE_DIR=deploy/staging\n")
        shutil.copy(SCRIPT, self.local / "scripts/deploy-remote.sh")
        self.base = self.commit(self.local, "base")
        self.remote = self.home / "deploy/staging"

    def git(self, cwd, *args):
        r = subprocess.run(["git", *args], cwd=cwd, env=self.env, capture_output=True, text=True, check=True)
        return r.stdout.strip()

    def commit(self, cwd, text):
        for i in range(20):
            (cwd / f"f{i}.txt").write_text("".join(f"line {i} {n}\n" for n in range(200)) + text)
        self.git(cwd, "add", "-A")
        self.git(cwd, "commit", "-q", "-m", text)
        return self.git(cwd, "rev-parse", "HEAD")

    def sync(self, cwd):
        return subprocess.run(
            ["bash", "scripts/deploy-remote.sh", "staging", "run", "true"],
            cwd=cwd, env=self.env, capture_output=True, text=True,
        )

    def assert_remote_full(self, sha):
        self.assertEqual(sha, self.git(self.remote, "rev-parse", "HEAD"))
        self.assertEqual("false", self.git(self.remote, "rev-parse", "--is-shallow-repository"))
        self.git(self.remote, "rev-list", "--objects", "HEAD")
        self.assertEqual("", self.git(self.remote, "status", "--porcelain"))

    def fork_and_merge(self):
        """从 base 分叉一条分支，合并到后来的 main：浅仓库缺 base 时推不上去。"""
        self.git(self.local, "checkout", "-q", "-b", "side", self.base)
        (self.local / "side.txt").write_text("side\n")
        self.git(self.local, "add", "-A")
        self.git(self.local, "commit", "-q", "-m", "side")
        self.git(self.local, "checkout", "-q", "main")
        self.git(self.local, "merge", "-q", "--no-ff", "-m", "merge", "side")
        return self.git(self.local, "rev-parse", "HEAD")

    def shallow_remote(self):
        """照旧行为做出只有一个提交的远端：浅克隆 + receive.shallowUpdate。"""
        shallow = self.tmp / "shallow"
        self.git(self.tmp, "clone", "-q", "--depth", "1", f"file://{self.local}", str(shallow))
        self.remote.mkdir(parents=True)
        self.git(self.remote, "init", "-q")
        self.git(self.remote, "config", "receive.shallowUpdate", "true")
        sha = self.git(shallow, "rev-parse", "HEAD")
        self.git(shallow, "push", "-q", str(self.remote), f"{sha}:refs/deploy/head")
        self.git(self.remote, "checkout", "-q", "-f", "--detach", sha)
        self.assertEqual("true", self.git(self.remote, "rev-parse", "--is-shallow-repository"))
        return shallow

    def test_first_and_next_sync_keep_full_history(self):
        r = self.sync(self.local)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assert_remote_full(self.base)
        self.commit(self.local, "two")
        sha = self.fork_and_merge()
        r = self.sync(self.local)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assert_remote_full(sha)

    def test_shallow_remote_is_repaired(self):
        self.commit(self.local, "two")
        self.shallow_remote()
        sha = self.fork_and_merge()
        r = self.sync(self.local)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assert_remote_full(sha)

    def test_shallow_local_is_refused(self):
        self.commit(self.local, "two")
        shallow = self.tmp / "shallow"
        self.git(self.tmp, "clone", "-q", "--depth", "1", f"file://{self.local}", str(shallow))
        r = self.sync(shallow)
        self.assertEqual(2, r.returncode)
        self.assertIn("fetch-depth: 0", r.stderr)
        self.assertFalse(self.remote.exists())

    def test_failed_push_stops_before_checkout(self):
        self.assertEqual(0, self.sync(self.local).returncode)
        sha = self.commit(self.local, "two")
        hook = self.remote / ".git/hooks/pre-receive"
        hook.write_text("#!/bin/sh\nexit 1\n")
        hook.chmod(0o755)
        self.assertNotEqual(0, self.sync(self.local).returncode)
        self.assertEqual(self.base, self.git(self.remote, "rev-parse", "HEAD"))
        self.assertNotEqual(sha, self.base)


if __name__ == "__main__":
    unittest.main()
