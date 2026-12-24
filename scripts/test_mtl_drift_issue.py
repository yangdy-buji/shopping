"""scripts/ci/mtl-drift-issue.sh 的单元测试：用桩 gh 验证有差异时开 issue、已有时追加评论、无差异时不调用。

运行：python3 -m unittest scripts/test_mtl_drift_issue.py
"""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "ci" / "mtl-drift-issue.sh"
DRIFT = "MTL_CONFIG_DRIFT env=staging 值不同：PASSPORT_CLIENT_SECRET\n"


class MtlDriftIssueTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name)
        self.calls = self.dir / "calls"
        self.gh = self.dir / "gh"
        # 桩 gh：记录参数；issue list 输出 EXISTING（为空表示没有未关闭的 issue）
        self.gh.write_text(
            "#!/usr/bin/env bash\n"
            'printf "%s\\n" "$*" >> "$CALLS"\n'
            'if [ "$1 $2" = "issue list" ]; then printf "%s" "${EXISTING:-}"; fi\n'
        )
        self.gh.chmod(0o700)
        self.log = self.dir / "deploy.log"

    def tearDown(self):
        self._tmp.cleanup()

    def run_script(self, log_text, existing=""):
        self.log.write_text(log_text)
        env = {"PATH": os.environ["PATH"], "GH": str(self.gh), "CALLS": str(self.calls), "EXISTING": existing,
               "GITHUB_REPOSITORY": "o/r", "SHA": "abc123"}
        p = subprocess.run(["bash", str(SCRIPT), str(self.log), "staging"], env=env, capture_output=True, text=True)
        self.assertEqual(p.returncode, 0, p.stderr)
        return p, (self.calls.read_text() if self.calls.exists() else "")

    def test_no_drift_does_not_call_gh(self):
        p, calls = self.run_script("==> 部署\nMTL 下发的文件与现有 secrets 一致（55 项）\n")
        self.assertEqual(calls, "")
        self.assertIn("不提醒", p.stdout)

    def test_drift_opens_issue_with_key_names(self):
        _, calls = self.run_script("前面的日志\n" + DRIFT)
        self.assertIn("issue create --repo o/r --label mtl-config-drift --title 摩天轮配置与主机不一致：staging", calls)
        self.assertIn("值不同：PASSPORT_CLIENT_SECRET", calls)
        self.assertIn("abc123", calls)

    def test_existing_open_issue_gets_a_comment(self):
        _, calls = self.run_script(DRIFT, existing="42")
        self.assertIn("issue comment 42 --repo o/r", calls)
        self.assertNotIn("issue create", calls)

    def test_other_environment_is_ignored(self):
        _, calls = self.run_script(DRIFT.replace("env=staging", "env=cn-staging"))
        self.assertEqual(calls, "")


if __name__ == "__main__":
    unittest.main()
