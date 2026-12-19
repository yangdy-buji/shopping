#!/usr/bin/env python3
"""scripts/ops/cleanup-merged-branches.sh（每晚清理已合并分支）的自测。

gh 用桩、远程用本地裸仓库：不连 GitHub。用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "ops" / "cleanup-merged-branches.sh"

# gh 桩：open PR 分支来自 $OPEN_PRS（每行一个）；GH_FAIL=1 时 pr list 失败
GH_STUB = r"""#!/bin/bash
case "$1 $2" in
  "pr list") [ "${GH_FAIL:-}" = 1 ] && exit 1; cat "$OPEN_PRS" 2>/dev/null; exit 0 ;;
  "api repos/x/y") echo main ;;
  *) exit 0 ;;
esac
"""


def git(cwd: pathlib.Path, *args: str) -> str:
    return subprocess.run(
        ["git", "-c", "user.name=t", "-c", "user.email=t@example.test", *args], cwd=cwd, check=True, capture_output=True, text=True
    ).stdout.strip()


class CleanupTestCase(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.remotes = {}
        for name in ("github", "origin"):
            r = self.tmp / f"{name}.git"
            git(self.tmp, "init", "-q", "--bare", "-b", "main", str(r))
            self.remotes[name] = r
        self.repo = self.tmp / "repo"
        self.repo.mkdir()
        git(self.repo, "init", "-q", "-b", "main")
        self.commit("a.txt", "1")
        for name, r in self.remotes.items():
            git(self.repo, "remote", "add", name, str(r))
        bin_ = self.tmp / "bin"
        bin_.mkdir()
        (bin_ / "gh").write_text(GH_STUB)
        (bin_ / "gh").chmod(0o755)
        self.open_prs = self.tmp / "open-prs.txt"
        self.open_prs.write_text("")
        self.env = {
            **os.environ,
            "SHOP_CLEANUP_REPO": str(self.repo),
            "SHOP_CLEANUP_GH": str(bin_ / "gh"),
            "GH_REPO": "x/y",
            "SHOP_CLEANUP_FRESH_HOURS": "0",
            "SHOP_CLEANUP_LOCK": str(self.tmp / "lock"),
            "OPEN_PRS": str(self.open_prs),
        }

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def commit(self, path: str, content: str, cwd: pathlib.Path | None = None) -> None:
        cwd = cwd or self.repo
        (cwd / path).write_text(content + "\n")
        git(cwd, "add", "-A")
        git(cwd, "commit", "-q", "-m", f"chore: {path} {content}")

    def branch(self, name: str, file: str, merge: bool, push: bool = True) -> None:
        git(self.repo, "checkout", "-q", "-b", name, "main")
        self.commit(file, name)
        git(self.repo, "checkout", "-q", "main")
        if merge:
            git(self.repo, "merge", "-q", "--no-ff", "-m", f"Merge {name}", name)
        if push:
            for r in self.remotes:
                git(self.repo, "push", "-q", r, name)

    def push_main(self) -> None:
        for r in self.remotes:
            git(self.repo, "push", "-q", r, "main")

    def run_cleanup(self, *args: str, **env: str) -> subprocess.CompletedProcess:
        return subprocess.run(
            ["/bin/bash", str(SCRIPT), *args], env={**self.env, **env}, capture_output=True, text=True, timeout=120
        )

    def local(self) -> set[str]:
        return set(git(self.repo, "for-each-ref", "--format=%(refname:short)", "refs/heads/").split())

    def remote(self, name: str) -> set[str]:
        return set(git(self.remotes[name], "for-each-ref", "--format=%(refname:short)", "refs/heads/").split())

    def test_deletes_merged_keeps_the_rest(self):
        self.branch("feat/done", "d.txt", merge=True)
        self.branch("feat/wip", "w.txt", merge=False)
        self.branch("feat/open-pr", "o.txt", merge=True)
        self.open_prs.write_text("feat/open-pr\n")
        self.push_main()
        wt = self.repo / ".worktrees" / "done"
        git(self.repo, "worktree", "add", "-q", str(wt), "feat/done")

        res = self.run_cleanup()
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertEqual(self.local(), {"main", "feat/wip", "feat/open-pr"})
        self.assertFalse(wt.exists())
        for r in self.remotes:
            self.assertEqual(self.remote(r), {"main", "feat/wip", "feat/open-pr"})
        self.assertIn("本地分支 1、worktree 1", res.stdout)

    def test_dry_run_changes_nothing(self):
        self.branch("feat/done", "d.txt", merge=True)
        self.push_main()
        res = self.run_cleanup("--dry-run")
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("feat/done", self.local())
        self.assertIn("feat/done", self.remote("github"))
        self.assertIn("[github] feat/done", res.stdout)

    def test_dirty_or_fresh_worktree_is_kept(self):
        self.branch("feat/dirty", "d.txt", merge=True)
        self.branch("feat/fresh", "f.txt", merge=True)
        self.push_main()
        dirty = self.repo / ".worktrees" / "dirty"
        git(self.repo, "worktree", "add", "-q", str(dirty), "feat/dirty")
        (dirty / "d.txt").write_text("changed\n")
        fresh = self.repo / ".worktrees" / "fresh"
        git(self.repo, "worktree", "add", "-q", str(fresh), "feat/fresh")
        (fresh / "__pycache__").mkdir()
        (fresh / "__pycache__" / "x.pyc").write_text("")

        res = self.run_cleanup()
        self.assertTrue(dirty.exists())
        self.assertIn("feat/dirty", self.local())
        self.assertIn("未提交改动", res.stdout)
        self.assertFalse(fresh.exists(), "只有缓存文件不算改动")

        self.branch("feat/recent", "r.txt", merge=True)
        self.push_main()
        recent = self.repo / ".worktrees" / "recent"
        git(self.repo, "worktree", "add", "-q", str(recent), "feat/recent")
        res = self.run_cleanup(SHOP_CLEANUP_FRESH_HOURS="6")
        self.assertTrue(recent.exists())
        self.assertIn("6 小时内有过 git 操作", res.stdout)

    def test_worktree_used_by_process_is_kept(self):
        # lsof 桩：先列出以该 worktree 为当前目录的进程，再输出大量其他行（旧写法 lsof | grep -q 在 pipefail 下
        # grep 先退出、lsof 收到 SIGPIPE，整条管道判失败而漏判“有进程在用”）；前缀相同的兄弟目录不算
        self.branch("feat/busy", "b.txt", merge=True)
        self.branch("feat/busy2", "b2.txt", merge=True)
        self.push_main()
        busy = self.repo / ".worktrees" / "busy"
        git(self.repo, "worktree", "add", "-q", str(busy), "feat/busy")
        sibling = self.repo / ".worktrees" / "busy2"
        git(self.repo, "worktree", "add", "-q", str(sibling), "feat/busy2")
        stub_dir = self.tmp / "lsof-bin"
        stub_dir.mkdir()
        stub = stub_dir / "lsof"
        stub.write_text(
            "#!/bin/bash\n"
            f"printf 'p1\\nfcwd\\nn%s/sub\\n' {str(busy)!r}\n"
            "for i in $(seq 1 200000); do printf 'p%d\\nfcwd\\nn/tmp/other-%d\\n' \"$i\" \"$i\"; done\n"
        )
        stub.chmod(0o755)
        res = self.run_cleanup(PATH=f"{stub_dir}:{os.environ['PATH']}")
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertTrue(busy.exists(), res.stdout)
        self.assertIn("有进程在用", res.stdout)
        self.assertIn("feat/busy", self.local())
        self.assertFalse(sibling.exists(), "前缀相同的兄弟目录不算在用")

    def test_patch_equivalent_local_branch_is_deleted(self):
        git(self.repo, "checkout", "-q", "-b", "docs/part", "main")
        self.commit("p.txt", "part")
        git(self.repo, "checkout", "-q", "main")
        git(self.repo, "cherry-pick", "docs/part")
        self.push_main()
        self.run_cleanup()
        self.assertNotIn("docs/part", self.local())

    def test_local_kept_when_remote_has_newer_commits(self):
        self.branch("feat/more", "m.txt", merge=True)
        self.push_main()
        other = self.tmp / "other"
        git(self.tmp, "clone", "-q", "-b", "feat/more", str(self.remotes["github"]), str(other))
        self.commit("m2.txt", "more", cwd=other)
        git(other, "push", "-q", "origin", "feat/more")

        res = self.run_cleanup()
        self.assertIn("feat/more", self.local())
        self.assertIn("feat/more", self.remote("github"), "远程有新提交、没合并，不删")
        self.assertNotIn("feat/more", self.remote("origin"))
        self.assertIn("远程同名分支有新提交", res.stdout)

    def test_open_pr_list_unavailable_deletes_nothing(self):
        self.branch("feat/done", "d.txt", merge=True)
        self.push_main()
        res = self.run_cleanup(GH_FAIL="1")
        self.assertEqual(res.returncode, 3)
        self.assertIn("feat/done", self.local())
        self.assertIn("feat/done", self.remote("github"))

    def test_checked_out_in_main_worktree_is_kept(self):
        self.branch("feat/here", "h.txt", merge=True)
        self.push_main()
        git(self.repo, "checkout", "-q", "feat/here")
        res = self.run_cleanup()
        self.assertIn("feat/here", self.local())
        self.assertIn("主 worktree", res.stdout)
        self.assertNotIn("feat/here", self.remote("github"))


if __name__ == "__main__":
    unittest.main()
