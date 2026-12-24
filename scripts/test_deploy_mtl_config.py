"""scripts/lib/mtl-config.sh（MTL 配置中心下发 secrets）与 ensure_secret 在 enforce 模式下的单元测试（docs/runbook/mtl-config.md）。

用本地假 MTL（只实现 POST /api/v1/delivery/releases）与桩 mtl-fetch（MTL_FETCH_BIN）验证：模式开关、影子比对只报 KEY、
失败时 shadow 继续而 enforce 中止、凭证与令牌不出现在输出与命令行参数里、enforce 下 ensure_secret 不再追加。

运行：python3 -m unittest scripts/test_deploy_mtl_config.py
"""

import json
import os
import stat
import subprocess
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "mtl-config.sh"
COMMON = ROOT / "scripts" / "lib" / "deploy-common.sh"

CREDENTIAL = "mtl_dlv_TESTCREDENTIAL0123456789abcdef0123"
TOKEN = "mtl_dt_TESTTOKEN9876543210fedcba"
CANARY = "S3cr3t-Canary-Value"


class FakeMtl(BaseHTTPRequestHandler):
    status = 200
    body = None
    requests = []

    def do_POST(self):  # noqa: N802
        FakeMtl.requests.append({
            "path": self.path,
            "auth": self.headers.get("Authorization"),
            "body": json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}"),
        })
        payload = FakeMtl.body if FakeMtl.body is not None else {
            "data": {
                "releaseIds": [7],
                "units": [{"releaseId": 7, "unitPath": "shopping/staging/shared"}],
                "token": TOKEN,
                "deliveryUrl": f"http://127.0.0.1:{self.server.server_port}/api/v1/delivery",
                "expiresAt": "2026-12-10T00:00:00Z",
            }
        }
        raw = json.dumps(payload).encode()
        self.send_response(FakeMtl.status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def log_message(self, *args):
        pass


class MtlConfigTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), FakeMtl)
        cls.url = f"http://127.0.0.1:{cls.server.server_port}"
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def setUp(self):
        FakeMtl.status, FakeMtl.body, FakeMtl.requests = 200, None, []
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name)
        self.secrets_dir = self.dir / "secrets"
        self.secrets_dir.mkdir(mode=0o700)
        self.secrets = self.secrets_dir / "staging.secrets"
        self.secrets.write_text(f"# 注释\nSTRIPE_API_KEY={CANARY}\nB_KEY=b\n")
        self.cred = self.secrets_dir / "mtl-staging.credential"
        self.cred.write_text(CREDENTIAL + "\n\n")
        self.cred.chmod(0o600)
        # 桩 mtl-fetch：把 STUB_CONTENT 写到 STUB_TARGET，记录参数与收到的环境变量
        self.stub = self.dir / "mtl-fetch-stub.sh"
        self.stub.write_text(
            "#!/usr/bin/env bash\n"
            'printf "%s\\n" "$*" > "$STUB_LOG.args"\n'
            'printf "%s|%s|%s\\n" "$MTL_DELIVERY_TOKEN" "$MTL_RELEASE_UNITS" "$MTL_DELIVERY_URL" > "$STUB_LOG.env"\n'
            '[ "${STUB_FAIL:-}" = 1 ] && exit 4\n'
            '[ -z "${STUB_SLEEP:-}" ] || sleep "$STUB_SLEEP"\n'
            'mkdir -p "$(dirname "$STUB_TARGET")" && (umask 077; printf "%s" "$STUB_CONTENT" > "$STUB_TARGET")\n'
        )
        self.stub.chmod(0o700)

    def tearDown(self):
        self._tmp.cleanup()

    def run_sync(self, mode, content="B_KEY=b\nSTRIPE_API_KEY=" + CANARY + "\n", extra=None, after=""):
        target = self.secrets if mode == "enforce" else self.secrets_dir / "mtl-pilot" / "staging.secrets"
        env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
            "HOME": str(self.dir),
            "TMPDIR": str(self.dir),
            "SECRETS_DIR": str(self.secrets_dir),
            "SECRETS_FILE": str(self.secrets),
            "DEPLOY_ENV": "staging",
            "MTL_CONFIG_MODE": mode,
            "MTL_CONFIG_URL": self.url + "/",
            "MTL_CONFIG_SHADOW_FILE": "mtl-pilot/staging.secrets",
            "MTL_FETCH_BIN": str(self.stub),
            "STUB_TARGET": str(target),
            "STUB_CONTENT": content,
            "STUB_LOG": str(self.dir / "stub"),
        }
        env.update(extra or {})
        script = f'set -euo pipefail; . "{COMMON}"; . "{LIB}"; mtl_sync_config staging; {after}'
        p = subprocess.run(["bash", "-c", script], env=env, capture_output=True, text=True, check=False, cwd=ROOT)
        self.assertNotIn(CREDENTIAL, p.stdout + p.stderr)
        self.assertNotIn(TOKEN, p.stdout + p.stderr)
        self.assertNotIn(CANARY, p.stdout + p.stderr)
        self.assertEqual(list(self.dir.glob("mtl-config.*")), [], "临时目录（含令牌）须在结束时删除")
        return p, target

    def test_off_mode_does_nothing(self):
        p, target = self.run_sync("off")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertEqual(FakeMtl.requests, [])
        self.assertFalse(target.exists())

    def test_invalid_mode_is_rejected(self):
        p, _ = self.run_sync("on")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("MTL_CONFIG_MODE", p.stderr)

    def test_shadow_creates_release_fetches_and_reports_match(self):
        p, target = self.run_sync("shadow")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("一致（2 项）", p.stdout)
        req = FakeMtl.requests[0]
        self.assertEqual(req["path"], "/api/v1/delivery/releases")
        self.assertEqual(req["auth"], "Bearer " + CREDENTIAL)
        self.assertEqual(req["body"]["artifactVersion"], "shopping-staging")
        self.assertEqual(len(req["body"]["hosts"]), 1)
        # 令牌经环境变量交给 mtl-fetch，不在参数里
        args = (self.dir / "stub.args").read_text()
        self.assertNotIn(TOKEN, args)
        self.assertIn("--host", args)
        self.assertEqual((self.dir / "stub.env").read_text().strip(),
                         f"{TOKEN}|7@shopping/staging/shared|{self.url}/api/v1/delivery")
        self.assertEqual(stat.S_IMODE(target.stat().st_mode), 0o600)
        self.assertIn(CANARY, self.secrets.read_text(), "shadow 不改动现有 secrets")

    def test_shadow_mismatch_lists_key_names_only_and_continues(self):
        p, _ = self.run_sync("shadow", content=f"STRIPE_API_KEY={CANARY}-new\nC_KEY=c\n")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("仅 MTL 有：C_KEY", p.stdout)
        self.assertIn("仅本机有：B_KEY", p.stdout)
        self.assertIn("值不同：STRIPE_API_KEY", p.stdout)
        self.assertIn("切换到 enforce 前须先在 MTL 修正", p.stderr)
        # 提醒：GitHub Actions 警告行、固定前缀行、600 标记文件，都只有 KEY 名
        self.assertIn("::warning title=MTL 配置与主机不一致（staging）::", p.stdout)
        self.assertIn("MTL_CONFIG_DRIFT env=staging 仅 MTL 有：C_KEY；仅本机有：B_KEY；值不同：STRIPE_API_KEY", p.stdout)
        drift = self.secrets_dir / "mtl-staging.drift"
        self.assertEqual(stat.S_IMODE(drift.stat().st_mode), 0o600)
        self.assertIn("值不同：STRIPE_API_KEY", drift.read_text())
        self.assertNotIn(CANARY, drift.read_text())

    def test_drift_marker_is_removed_once_consistent(self):
        drift = self.secrets_dir / "mtl-staging.drift"
        drift.write_text("旧的差异\n")
        p, _ = self.run_sync("shadow")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertFalse(drift.exists())
        self.assertNotIn("MTL_CONFIG_DRIFT", p.stdout)
        self.assertNotIn("::warning", p.stdout)

    def test_shadow_failures_only_warn(self):
        FakeMtl.status, FakeMtl.body = 401, {"code": "UNAUTHORIZED", "message": "delivery credential is invalid"}
        p, _ = self.run_sync("shadow")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("HTTP 401：delivery credential is invalid", p.stderr)
        self.assertIn("shadow 模式继续部署", p.stderr)

        FakeMtl.status, FakeMtl.body = 200, None
        p, _ = self.run_sync("shadow", extra={"STUB_FAIL": "1"})
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("mtl-fetch 下发失败", p.stderr)

    def test_enforce_failures_abort_without_touching_secrets(self):
        before = self.secrets.read_text()
        FakeMtl.status, FakeMtl.body = 500, {"message": "boom"}
        p, _ = self.run_sync("enforce", after="echo SHOULD-NOT-RUN")
        self.assertNotEqual(p.returncode, 0)
        self.assertNotIn("SHOULD-NOT-RUN", p.stdout)
        self.assertIn("已中止部署", p.stderr)
        self.assertEqual(self.secrets.read_text(), before)

        FakeMtl.status, FakeMtl.body = 200, {"data": {"releaseIds": [], "units": [], "token": None}}
        p, _ = self.run_sync("enforce")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("没有可下发的文件", p.stderr)

        FakeMtl.body = None
        p, _ = self.run_sync("enforce", extra={"STUB_FAIL": "1"})
        self.assertNotEqual(p.returncode, 0)

    def test_enforce_rejects_missing_or_world_readable_credential_and_non_https_url(self):
        self.cred.chmod(0o644)
        p, _ = self.run_sync("enforce")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("chmod 600", p.stderr)
        self.cred.unlink()
        p, _ = self.run_sync("enforce")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("缺少交付凭证文件", p.stderr)
        p, _ = self.run_sync("enforce", extra={"MTL_CONFIG_URL": "http://mtl.example.test"})
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("https", p.stderr)
        self.assertEqual(FakeMtl.requests, [])

    def test_credential_file_open_to_group_or_others_is_rejected(self):
        for mode in (0o640, 0o604, 0o620, 0o602):
            with self.subTest(mode=oct(mode)):
                self.cred.chmod(mode)
                p, _ = self.run_sync("enforce")
                self.assertNotEqual(p.returncode, 0)
                self.assertIn("chmod 600", p.stderr)
        self.assertEqual(FakeMtl.requests, [])
        self.cred.chmod(0o400)
        p, _ = self.run_sync("shadow")
        self.assertIn("一致（2 项）", p.stdout, p.stderr)

    def test_hanging_fetch_is_killed_after_the_time_limit(self):
        slow = {"STUB_SLEEP": "20", "MTL_FETCH_TIMEOUT": "1"}
        began = time.monotonic()
        p, target = self.run_sync("shadow", extra=slow)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("超时（1 秒）", p.stderr)
        self.assertIn("shadow 模式继续部署", p.stderr)
        self.assertFalse(target.exists())

        before = self.secrets.read_text()
        p, _ = self.run_sync("enforce", extra=slow, after="echo SHOULD-NOT-RUN")
        self.assertNotEqual(p.returncode, 0)
        self.assertNotIn("SHOULD-NOT-RUN", p.stdout)
        self.assertIn("超时（1 秒）", p.stderr)
        self.assertEqual(self.secrets.read_text(), before)
        # 连同它起的子进程一起结束，不等 sleep 跑完
        self.assertLess(time.monotonic() - began, 15)

    def test_invalid_time_limit_is_rejected(self):
        for value in ("abc", "0"):
            p, _ = self.run_sync("enforce", extra={"MTL_FETCH_TIMEOUT": value})
            self.assertNotEqual(p.returncode, 0)
            self.assertIn("MTL_FETCH_TIMEOUT", p.stderr)
        self.assertEqual(FakeMtl.requests, [])

    def test_enforce_writes_secrets_file_and_ensure_secret_refuses_to_append(self):
        p, _ = self.run_sync(
            "enforce",
            after='ensure_secret B_KEY x "已有项"; echo EXISTING-OK; ensure_secret NEW_KEY "$(echo generated)" "新密钥"; echo SHOULD-NOT-RUN',
        )
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("EXISTING-OK", p.stdout)
        self.assertNotIn("SHOULD-NOT-RUN", p.stdout)
        self.assertIn("缺少 NEW_KEY（新密钥）：请先在 MTL 的 staging 环境录入", p.stderr)
        self.assertEqual(self.secrets.read_text(), f"B_KEY=b\nSTRIPE_API_KEY={CANARY}\n")

    def test_ensure_secret_still_appends_when_not_managed_by_mtl(self):
        p, _ = self.run_sync("shadow", after='ensure_secret NEW_KEY generated "新密钥"')
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertTrue(self.secrets.read_text().endswith("NEW_KEY=generated\n"))


if __name__ == "__main__":
    unittest.main()
