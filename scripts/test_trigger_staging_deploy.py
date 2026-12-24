#!/usr/bin/env python3
"""scripts/ci/trigger-staging-deploy.sh 与 launchd 模板的自测（platform-spi #946）：gh 用桩，不联网。"""
from __future__ import annotations

import os
import pathlib
import plistlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "ci" / "trigger-staging-deploy.sh"
# 桩：记录调用；FAILS 次触发失败后成功；RUNS 是“本次开始后的运行数”；ERROR 是失败时的输出
GH = """#!/bin/bash
echo "$*" >> calls
case "$*" in
  *dispatches*)
    n=$(grep -c dispatches calls)
    [ "$n" -gt "$FAILS" ] || { echo "$ERROR" >&2; exit 1; } ;;
  *runs*) echo "$RUNS" ;;
esac
"""


class TriggerStagingDeployTest(unittest.TestCase):
    def run_script(self, *args: str, fails: int = 0, runs: int = 0, error: str = "HTTP 502") -> tuple[int, list[str]]:
        with tempfile.TemporaryDirectory() as d:
            gh = pathlib.Path(d) / "gh"
            gh.write_text(GH)
            gh.chmod(0o755)
            env = os.environ | {"STAGING_TRIGGER_GH": str(gh), "STAGING_TRIGGER_WAIT": "0", "FAILS": str(fails),
                                "RUNS": str(runs), "ERROR": error, "GH_REPO": "o/r"}
            r = subprocess.run(["bash", str(SCRIPT), *args], cwd=d, env=env, capture_output=True, text=True, timeout=30)
            return r.returncode, (pathlib.Path(d) / "calls").read_text().splitlines()

    def dispatches(self, calls: list[str]) -> int:
        return sum("dispatches" in c for c in calls)

    def test_triggers_once_on_main(self):
        code, calls = self.run_script()
        self.assertEqual((code, len(calls)), (0, 1))
        self.assertTrue(calls[0].endswith("dispatches -f ref=main"))

    def test_retries_after_failure(self):
        code, calls = self.run_script(fails=2)
        self.assertEqual((code, self.dispatches(calls)), (0, 3))

    def test_does_not_trigger_twice_when_the_failed_request_got_through(self):
        code, calls = self.run_script(fails=1, runs=1)
        self.assertEqual((code, self.dispatches(calls)), (0, 1))

    def test_opens_issue_after_five_failures(self):
        code, calls = self.run_script(fails=9)
        self.assertEqual((code, self.dispatches(calls)), (1, 5))
        self.assertIn("repos/o/r/issues", calls[-1])

    def test_check_tells_permission_from_no_permission_and_never_uses_main(self):
        for error, expected in (("No ref found (HTTP 422)", 0), ("Forbidden (HTTP 403)", 1)):
            code, calls = self.run_script("--check", fails=1, error=error)
            self.assertEqual((code, len(calls)), (expected, 1))
            self.assertNotIn("ref=main", calls[0])

    def test_launchd_runs_at_five_and_the_workflow_has_no_schedule_of_its_own(self):
        plist = plistlib.loads((ROOT / "deploy/launchd/com.yuanyuan.staging-deploy.plist").read_bytes())
        self.assertEqual(plist["StartCalendarInterval"], {"Hour": 5, "Minute": 0})
        self.assertFalse(plist["RunAtLoad"])
        self.assertIn("scripts/ci/trigger-staging-deploy.sh", plist["ProgramArguments"][2])
        workflow = (ROOT / ".github/workflows/deploy-staging.yml").read_text()
        self.assertNotIn("schedule:", workflow)


if __name__ == "__main__":
    unittest.main()
