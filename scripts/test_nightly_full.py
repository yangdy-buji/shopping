#!/usr/bin/env python3
"""scripts/ci/nightly-full.sh（每晚全量）与 scripts/lib/full-gate-check.sh（staging 部署前核对）的自测（platform-spi #930）。

local-ci、gh、docker 都用桩：不跑 Maven、不连 GitHub。用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
NIGHTLY = ROOT / "scripts" / "ci" / "nightly-full.sh"
CHECK = ROOT / "scripts" / "lib" / "full-gate-check.sh"
ALL = [
    "commitlint", "spotless", "table-owners", "migrations", "script-tests", "mocks", "gitleaks", "trivy-fs", "semgrep",
    "backend-verify", "images", "diff-coverage-backend", "frontend", "diff-coverage-frontend",
]

# local-ci 桩：light 段写模式行，heavy 段追加各道结果；FAIL_GATE 指定的道记失败并在日志里留一个失败用例
LOCAL_CI_STUB = r"""#!/bin/bash
wt=$1; base=$2; stage=$4
out=$wt/target/local-ci; mkdir -p "$out"
[ "$SHOP_GATE_FORCE_FULL" = 1 ] || { echo "没有强制全量" >&2; exit 9; }
echo "$stage $base" >> "$STUB_LOG"
if [ "$stage" = light ]; then
  printf '模式：全量\n| 门禁 | 结果 |\n| --- | --- |\n' > "$out/summary.md"
  exit 0
fi
for g in commitlint spotless table-owners migrations script-tests mocks gitleaks trivy-fs semgrep backend-verify images diff-coverage-backend frontend diff-coverage-frontend; do
  if [ "$g" = "${FAIL_GATE:-}" ]; then
    echo "| $g | **失败**（$out/$g.log） |" >> "$out/summary.md"
    echo "[ERROR] com.yuanyuan.PayFlowIntegrationTest.refund -- Time elapsed: 1.2 s <<< FAILURE!" > "$out/$g.log"
  else
    echo "| $g | 通过 |" >> "$out/summary.md"
  fi
done
[ "${SHOP_GATE_IMAGE_SCAN:-}" = 1 ] && echo "image-scan $base" >> "$STUB_LOG.image"
if [ "${SHOP_GATE_IMAGE_SCAN:-}" = 1 ] && [ -n "${IMAGE_HIGH:-}" ]; then
  printf '镜像扫描：高危 %s 条\n\n| 镜像 | 结果 |\n| --- | --- |\n| ci-app:local | 高危 %s 条 |\n' "$IMAGE_HIGH" "$IMAGE_HIGH" > "$out/image-scan.md"
elif [ "${SHOP_GATE_IMAGE_SCAN:-}" = 1 ]; then
  printf '镜像扫描：无高危\n' > "$out/image-scan.md"
fi
echo "" >> "$out/summary.md"; echo "本地 CI 于 2026-11-30T00:00:00Z 在 $(git -C "$wt" rev-parse --short HEAD) 上运行（基线 ${base}）" >> "$out/summary.md"
"""
# docker 桩：ps 按过滤条件列容器，stop / start 记日志
DOCKER_STUB = r"""#!/bin/bash
case "$1" in
  ps) case "$*" in
        *label=com.docker.compose.project=shop\ *) printf 'shop-mysql-1\nshop-web-1\n' ;;
        *name=shop-staging-*) echo shop-staging-web-1 ;;
      esac ;;
  stop|start) echo "$*" >> "$STUB_LOG" ;;
esac
"""
GH_STUB = r"""#!/bin/bash
echo "$*" >> "$GH_LOG"
case "$1 $2" in
  "issue list") cat "$GH_EXISTING" 2>/dev/null; exit 0 ;;
  "issue create") echo "https://github.com/x/y/issues/7" ;;
esac
"""


def git(cwd: pathlib.Path, *args: str) -> str:
    return subprocess.run(
        ["git", "-c", "user.name=t", "-c", "user.email=t@example.test", *args], cwd=cwd, check=True, capture_output=True, text=True
    ).stdout.strip()


class NightlyTestCase(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.remote = self.tmp / "remote.git"
        git(self.tmp, "init", "-q", "--bare", "-b", "main", str(self.remote))
        self.repo = self.tmp / "repo"
        self.repo.mkdir()
        git(self.repo, "init", "-q", "-b", "main")
        (self.repo / "scripts" / "ci").mkdir(parents=True)
        shutil.copy(ROOT / "scripts" / "ci" / "merge-check.sh", self.repo / "scripts" / "ci" / "merge-check.sh")
        (self.repo / "a.txt").write_text("1\n")
        git(self.repo, "add", "-A")
        git(self.repo, "commit", "-q", "-m", "chore: init")
        git(self.repo, "remote", "add", "github", str(self.remote))
        git(self.repo, "push", "-q", "github", "main")
        bin_ = self.tmp / "bin"
        bin_.mkdir()
        for name, text in (("local-ci", LOCAL_CI_STUB), ("gh", GH_STUB), ("docker", DOCKER_STUB)):
            (bin_ / name).write_text(text)
            (bin_ / name).chmod(0o755)
        self.out = self.tmp / "nightly"
        self.env = dict(
            os.environ,
            SHOP_NIGHTLY_REPO=str(self.repo),
            SHOP_NIGHTLY_WT=str(self.tmp / "wt"),
            SHOP_NIGHTLY_DIR=str(self.out),
            SHOP_NIGHTLY_LOCAL_CI=str(bin_ / "local-ci"),
            SHOP_NIGHTLY_GH=str(bin_ / "gh"),
            SHOP_NIGHTLY_DOCKER="true",
            SHOP_NIGHTLY_PAUSE_STAGING="0",
            SHOP_NIGHTLY_PAUSE_DEV="0",
            SHOP_NIGHTLY_FETCH_WAIT="0",
            SHOP_NIGHTLY_FETCH_URL="",  # 自测不连真实 GitHub
            SHOP_NIGHTLY_POLL="1",
            SHOP_NIGHTLY_YIELD_TO_DEPLOY="0",  # 本机可能真有部署在等门禁锁
            SHOP_GATE_LOCK=str(self.tmp / "gate.lock"),
            SHOP_GATE_QUEUE=str(self.tmp / "gate.queue"),
            SHOP_GATE_LIGHT_LOCK=str(self.tmp / "light.lock"),
            STUB_LOG=str(self.tmp / "stub.log"),
            GH_LOG=str(self.tmp / "gh.log"),
            GH_EXISTING=str(self.tmp / "gh-existing"),
        )

    def tearDown(self):
        subprocess.run(["git", "worktree", "prune"], cwd=self.repo, capture_output=True)
        shutil.rmtree(self.tmp)

    def nightly(self, *args: str, **env: str) -> subprocess.CompletedProcess:
        return subprocess.run(
            ["/bin/bash", str(NIGHTLY), *args], capture_output=True, text=True, env=self.env | env, timeout=120
        )

    def advance_main(self, msg: str = "feat: x") -> str:
        (self.repo / "a.txt").write_text(msg + "\n")
        git(self.repo, "commit", "-qam", msg)
        git(self.repo, "push", "-q", "github", "main")
        return git(self.repo, "rev-parse", "HEAD")

    def head(self) -> str:
        return git(self.repo, "rev-parse", "HEAD")


class NightlyFullTest(NightlyTestCase):
    def test_green_run_updates_last_green_and_skips_rerun(self):
        r = self.nightly()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual((self.out / "last-green").read_text().strip(), self.head())
        reports = list(self.out.glob("*-*.md"))
        self.assertEqual(len(reports), 1)
        self.assertIn("通过", reports[0].read_text())
        stub = (self.tmp / "stub.log").read_text().split("\n")
        self.assertEqual([l.split()[0] for l in stub if l], ["light", "heavy"])
        self.assertIn(self.head(), stub[0])  # 基线 = 提交本身
        self.assertFalse((self.tmp / "gate.lock").exists())  # 放锁
        r = self.nightly()
        self.assertIn("跳过", r.stdout)
        self.assertEqual((self.tmp / "stub.log").read_text().count("light"), 1)
        self.assertEqual(self.nightly("--now").returncode, 0)
        self.assertEqual((self.tmp / "stub.log").read_text().count("light"), 2)

    def test_red_run_opens_issue_once(self):
        self.nightly()  # 先绿一次
        green = self.head()
        sha = self.advance_main("feat: break payment")
        r = self.nightly(FAIL_GATE="backend-verify")
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual((self.out / "last-green").read_text().strip(), green)  # 不推进
        report = next(self.out.glob(f"*-{sha[:7]}*.md")).read_text()
        self.assertIn("backend-verify", report)
        self.assertIn("com.yuanyuan.PayFlowIntegrationTest.refund", report)
        self.assertIn("feat: break payment", report)  # last-green..sha 的提交列表
        gh = (self.tmp / "gh.log").read_text()
        self.assertIn("issue create --repo yangdy-buji/shopping --label nightly-gate", gh)
        self.assertIn("label create nightly-gate", gh)
        self.assertTrue((self.out / f"issued-{sha}").exists())
        self.nightly("--now", FAIL_GATE="backend-verify")
        self.assertEqual((self.tmp / "gh.log").read_text().count("issue create"), 1)  # 同一提交不重复开

    def test_image_scan_high_opens_own_issue_but_stays_green(self):
        r = self.nightly(IMAGE_HIGH="3")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)  # 只报告，不影响通过
        self.assertEqual((self.out / "last-green").read_text().strip(), self.head())
        self.assertIn("image-scan", (self.tmp / "stub.log.image").read_text())  # 重段带 SHOP_GATE_IMAGE_SCAN=1
        report = next(self.out.glob("2*-*.md")).read_text()
        self.assertIn("镜像漏洞扫描", report)
        self.assertIn("高危 3 条", report)
        gh = (self.tmp / "gh.log").read_text()
        self.assertIn("--label nightly-image-scan", gh)
        self.assertNotIn("--label nightly-gate", gh)
        self.nightly("--now", IMAGE_HIGH="3")
        self.assertEqual((self.tmp / "gh.log").read_text().count("issue create"), 1)  # 同一提交不重复开

    def test_image_scan_clean_opens_nothing(self):
        self.assertEqual(self.nightly().returncode, 0)
        self.assertIn("无高危", next(self.out.glob("2*-*.md")).read_text())
        self.assertFalse((self.tmp / "gh.log").exists() and "issue create" in (self.tmp / "gh.log").read_text())

    def test_existing_issue_found_on_github(self):
        (self.tmp / "gh-existing").write_text("https://github.com/x/y/issues/3\n")
        r = self.nightly(FAIL_GATE="images")
        self.assertEqual(r.returncode, 1)
        self.assertNotIn("issue create", (self.tmp / "gh.log").read_text())

    def test_docker_unreachable_is_red(self):
        r = self.nightly(SHOP_NIGHTLY_DOCKER="false")
        self.assertEqual(r.returncode, 1)
        self.assertIn("docker 不可达", next(self.out.glob("*.md")).read_text())
        self.assertFalse((self.tmp / "stub.log").exists())

    def pausing_env(self) -> dict[str, str]:
        return dict(SHOP_NIGHTLY_DOCKER=str(self.tmp / "bin" / "docker"), SHOP_NIGHTLY_PAUSE_DEV="1", SHOP_NIGHTLY_PAUSE_STAGING="1")

    def steps(self) -> list[str]:
        return (self.tmp / "stub.log").read_text().splitlines()

    def test_dev_and_staging_paused_during_heavy_stage_only(self):
        r = self.nightly(**self.pausing_env())
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        names = "shop-mysql-1 shop-staging-web-1 shop-web-1"
        light, stop, heavy, start = self.steps()  # 恰好四步：恢复只做一次
        self.assertTrue(light.startswith("light"))
        self.assertEqual(stop, f"stop {names}")
        self.assertTrue(heavy.startswith("heavy"))
        self.assertEqual(start, f"start {names}")

    def test_paused_containers_resume_when_gate_fails(self):
        self.assertEqual(self.nightly(FAIL_GATE="backend-verify", **self.pausing_env()).returncode, 1)
        self.assertTrue(self.steps()[-1].startswith("start shop-mysql-1"))

    def test_paused_containers_resume_when_terminated(self):
        slow = self.tmp / "bin" / "slow-ci"
        slow.write_text('#!/bin/bash\necho "$4" >> "$STUB_LOG"\n[ "$4" = heavy ] && kill -TERM "$PPID"\nexit 0\n')
        slow.chmod(0o755)
        r = self.nightly(SHOP_NIGHTLY_LOCAL_CI=str(slow), **self.pausing_env())
        self.assertEqual(r.returncode, 143, r.stdout + r.stderr)
        self.assertTrue(self.steps()[-1].startswith("start shop-mysql-1"))
        self.assertFalse((self.tmp / "gate.lock").exists())

    def test_fetch_retries_until_remote_is_back(self):
        away = self.tmp / "away.git"
        self.remote.rename(away)
        p = subprocess.Popen(
            ["/bin/bash", str(NIGHTLY)], env=self.env | {"SHOP_NIGHTLY_FETCH_TRIES": "30", "SHOP_NIGHTLY_FETCH_WAIT": "1"},
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
        )
        self.assertIsNotNone(p.stdout)
        seen = ""
        while "后重试" not in seen:
            line = p.stdout.readline()
            self.assertTrue(line, seen)
            seen += line
        away.rename(self.remote)
        out, _ = p.communicate(timeout=60)
        self.assertEqual(p.returncode, 0, seen + out)
        self.assertEqual((self.out / "last-green").read_text().strip(), self.head())

    def test_fetch_falls_back_to_second_url(self):
        sha = self.advance_main()
        git(self.repo, "update-ref", "refs/remotes/github/main", "HEAD~1")  # 本地记录落后一个提交
        away = self.tmp / "away.git"
        self.remote.rename(away)
        r = self.nightly(SHOP_NIGHTLY_FETCH_URL=str(away), SHOP_NIGHTLY_FETCH_TRIES="1")
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual((self.out / "last-green").read_text().strip(), sha)

    def test_fetch_gives_up_after_limit(self):
        self.remote.rename(self.tmp / "away.git")
        r = self.nightly(SHOP_NIGHTLY_FETCH_TRIES="3")
        self.assertEqual(r.returncode, 2)
        self.assertIn("已试 3 次", r.stdout)
        self.assertFalse((self.tmp / "stub.log").exists())

    def test_waits_for_gate_lock_held_by_live_process(self):
        lock = self.tmp / "gate.lock"
        lock.mkdir()
        holder = subprocess.Popen(["sleep", "4"])
        (lock / "pid").write_text(str(holder.pid))
        try:
            p = subprocess.Popen(["/bin/bash", str(NIGHTLY)], env=self.env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            holder.wait()
            out, _ = p.communicate(timeout=60)  # 持有者退出后陈旧锁被清掉，nightly 取锁继续
            self.assertEqual(p.returncode, 0, out)
            self.assertIn("排队等门禁锁", out)
        finally:
            holder.kill()

    def test_old_ref_does_not_move_last_green_backwards(self):
        old = self.head()
        new = self.advance_main()
        self.nightly()
        self.assertEqual((self.out / "last-green").read_text().strip(), new)
        self.assertEqual(self.nightly("--now", "--ref", old).returncode, 0)
        self.assertEqual((self.out / "last-green").read_text().strip(), new)
        self.assertIn(old, (self.out / "green.log").read_text())


class FullGateCheckTest(NightlyTestCase):
    def check(self, rev: str = "HEAD", **env: str) -> subprocess.CompletedProcess:
        return subprocess.run(["bash", str(CHECK), rev], cwd=self.repo, capture_output=True, text=True, env=self.env | env)

    def test_refuses_without_full_run(self):
        r = self.check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("scripts/ci/nightly-full.sh --now", r.stderr)

    def test_green_and_ancestors_pass(self):
        old = self.head()
        self.advance_main()
        self.nightly()
        self.assertEqual(self.check().returncode, 0)
        self.assertEqual(self.check(old).returncode, 0)  # last-green 的祖先
        self.advance_main("feat: newer")
        r = self.check()
        self.assertEqual(r.returncode, 1)  # last-green 之后的新提交

    def test_green_log_listed_commit_passes(self):
        self.out.mkdir()
        (self.out / "green.log").write_text(f"{self.head()} 2026-11-30T00:00:00Z\n")
        self.assertEqual(self.check().returncode, 0)

    def test_explicit_skip_is_logged(self):
        r = self.check(SHOP_SKIP_FULL_GATE_CHECK="1")
        self.assertEqual(r.returncode, 0)
        self.assertIn(self.head(), (self.out / "skip.log").read_text())


class DeployHookTest(unittest.TestCase):
    """staging 部署脚本在转出 / 同步之前调用核对；vs 那一侧（SHOP_REMOTE_DEPLOY=1）不调用。"""

    def test_hooks_present(self):
        local = (ROOT / "scripts" / "deploy-dev-local.sh").read_text(encoding="utf-8")
        hook = local.index("scripts/lib/full-gate-check.sh")
        self.assertLess(hook, local.index("exec bash scripts/deploy-remote.sh"))
        self.assertIn('"${SHOP_REMOTE_DEPLOY:-}" != 1', local[local.rindex("if", 0, hook):hook])
        remote = (ROOT / "scripts" / "deploy-remote.sh").read_text(encoding="utf-8")
        deploy = remote.index("  deploy)")
        self.assertLess(remote.index("scripts/lib/full-gate-check.sh", deploy), remote.index("sync_head", deploy))


if __name__ == "__main__":
    unittest.main()
