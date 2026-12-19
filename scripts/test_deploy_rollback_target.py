"""回滚默认目标（scripts/lib/deploy-common.sh：record_release / record_rollback / previous_release）与蓝绿切流前失败收尾
（scripts/deploy-prod.sh bg_abort）的测试。不连主机、不启动容器。运行：python3 -m unittest scripts/test_deploy_rollback_target.py
"""

import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
COMMON = ROOT / "scripts" / "lib" / "deploy-common.sh"
DEPLOY_PROD = ROOT / "scripts" / "deploy-prod.sh"


def bash(script: str, cwd: Path) -> subprocess.CompletedProcess:
    return subprocess.run(["bash", "-c", "set -euo pipefail\n" + script], cwd=cwd, capture_output=True, text=True, timeout=60)


class RollbackTargetTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="rollback-target-"))
        self.releases = self.tmp / "prod.releases"
        self.rollbacks = self.tmp / "prod.rollbacks"

    def run_fn(self, body: str) -> str:
        r = bash(f'RELEASES_FILE={self.releases}\n. {COMMON}\n{body}', self.tmp)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def test_rollback_then_new_release_skips_rolled_back_version(self):
        out = self.run_fn(
            "record_release aaaaaaaaaaa1; record_release aaaaaaaaaaa2\n"
            "previous_release aaaaaaaaaaa2\n"  # 正常回滚目标：N−1
            "record_rollback aaaaaaaaaaa2 aaaaaaaaaaa1\n"
            "record_release aaaaaaaaaaa3\n"
            "previous_release aaaaaaaaaaa3\n"  # 回滚后又发新版：跳过被回滚掉的 a2
            "previous_release ''\n"  # 迁移基线：最后一条，不排除
        )
        self.assertEqual(out.split(), ["aaaaaaaaaaa1", "aaaaaaaaaaa1", "aaaaaaaaaaa3"])
        self.assertEqual(self.releases.read_text().split(), ["aaaaaaaaaaa1", "aaaaaaaaaaa2", "aaaaaaaaaaa3"])
        self.assertEqual(self.rollbacks.read_text().split(), ["aaaaaaaaaaa2"])

    def test_redeployed_version_is_no_longer_rolled_back(self):
        out = self.run_fn(
            "record_release aaaaaaaaaaa1; record_release aaaaaaaaaaa2\n"
            "record_rollback aaaaaaaaaaa2 aaaaaaaaaaa1\n"
            "record_release aaaaaaaaaaa3; record_release aaaaaaaaaaa2\n"  # 修好后有意重新部署 a2
            "previous_release aaaaaaaaaaa2\n"
        )
        self.assertEqual(out, "aaaaaaaaaaa3")
        self.assertEqual(self.rollbacks.read_text().split(), [])

    def test_no_target_when_everything_older_was_rolled_back(self):
        out = self.run_fn(
            "record_release aaaaaaaaaaa1\n"
            "record_rollback '' aaaaaaaaaaa1; record_rollback aaaaaaaaaaa1 aaaaaaaaaaa1\n"  # 为空或相同不记
            "test ! -e $(rollbacks_file) && echo none\n"
            "previous_release aaaaaaaaaaa1\n"
        )
        self.assertEqual(out, "none")


class BlueGreenAbortTest(unittest.TestCase):
    def test_abort_restores_gateway_and_stops_standby(self):
        text = DEPLOY_PROD.read_text()
        fn = re.search(r"^bg_abort\(\) \{\n.*?^\}\n", text, re.M | re.S)
        self.assertIsNotNone(fn, "deploy-prod.sh 须有 bg_abort")
        tmp = Path(tempfile.mkdtemp(prefix="bg-abort-"))
        (tmp / "color.conf").write_text("preview\n")
        stubs = (
            f"GATEWAY_COLOR_DIR={tmp}\nPREVIEW_HDR=(-H x)\n"
            f"LOG={tmp}/calls.log\n"
            "bg_write_color() { echo \"write $1 $2\" >> \"$LOG\"; }\n"
            "bg_reload_gateway() { echo reload >> \"$LOG\"; return 1; }\n"  # reload 也失败：只告警，照样停待命颜色
            "bg_dc() { echo \"dc $*\" >> \"$LOG\"; }\n"
        )
        r = bash(stubs + fn.group(0) + 'bg_abort blue green "预览冒烟失败"\necho "hdr ${#PREVIEW_HDR[@]}"\n', tmp)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual((tmp / "calls.log").read_text().splitlines(), ["write blue blue", "reload", "dc green stop"])
        self.assertEqual(r.stdout.strip(), "hdr 0")
        self.assertIn("线上仍是 blue", r.stderr)
        self.assertIn("网关 reload 失败", r.stderr)


if __name__ == "__main__":
    unittest.main()
