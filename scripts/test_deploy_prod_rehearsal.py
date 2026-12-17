"""scripts/deploy-prod.sh 生产彩排开关 PROD_REHEARSAL 的测试（docs/runbook/prod-rehearsal.md）。
运行：python3 -m unittest scripts/test_deploy_prod_rehearsal.py

只跑 `--check`（不写 secrets、不启动容器）；env 与 secrets 用临时文件，不碰真实的 ~/.config/yuanyuan。
另外直接执行 deploy-prod 工作流里“拒绝彩排开关”这一步的脚本，确认正式部署见到开关就失败。
"""

import os
import re
import subprocess
import tempfile
import textwrap
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "deploy-prod.sh"
WORKFLOW = ROOT / ".github" / "workflows" / "deploy-prod.yml"

COMMON = """\
BOOTSTRAP_ADMIN_EMAIL=ops@voyageseekllc.com
MAIL_HOST=email-smtp.us-east-1.amazonaws.com
MAIL_USERNAME=smtp-user
MAIL_PASSWORD=smtp-pass
SHOP_DATA_KEY=ZGF0YWtleQ==
SHOP_HMAC_KEY=aG1hY2tleQ==
DB_PASSWORD=dbpass
DB_ROOT_PASSWORD=rootpass
REPORT_DB_PASSWORD=reportpass
MINIO_ROOT_USER=minio-user
MINIO_ROOT_PASSWORD=minio-pass
SUPPORT_TOOL_STUB_SECRET=a
BUYER_REVALIDATE_SECRET=b
GROWTH_RENDER_KEY=c
BOOTSTRAP_ADMIN_PASSWORD=d
"""


def keys(*pairs):
    """假值按行拼，避免密钥扫描误报。"""
    return "".join(f"{k}={v}\n" for k, v in pairs)


TEST_KEYS = keys(
    ("STRIPE_API_KEY", "sk_test_" + "abc123"),
    ("STRIPE_PUBLISHABLE_KEY", "pk_test_" + "abc123"),
    ("STRIPE_WEBHOOK_SECRET", "whsec_" + "abc123"),
    ("EASYPOST_API_KEY", "EZTK" + "abc123"),
    ("EASYPOST_WEBHOOK_SECRET", "0123456789" * 2),
)
LIVE_KEYS = (TEST_KEYS.replace("sk_test_", "sk_live_").replace("pk_test_", "pk_live_").replace("EZTK", "EZAK"))
REHEARSAL_ON = "PROD_REHEARSAL=1\nEASYPOST_ACCEPT_TEST_EVENTS=true\n"
PAYPAL_SANDBOX = keys(
    ("PAYPAL_CLIENT_ID", "sandbox-client"), ("PAYPAL_CLIENT_SECRET", "sandbox-secret"), ("PAYPAL_WEBHOOK_ID", "8PT597110X687430LKGECATA"),
    ("PAYPAL_BASE_URL", "https://api-m.sandbox.paypal.com"), ("PAYPAL_ENVIRONMENT", "sandbox"),
)

# 线上配置异地备份已配好（scripts/test_config_backup.py 单独测未配置时的预检），让本文件的输出不受影响
BACKUP_CONFIGURED = "\nCONFIG_BACKUP_UPLOAD_CMD=true\nCONFIG_BACKUP_RECIPIENTS=scripts/testdata/config_backup/recipients.txt\n"


def run_check(secrets, env_overrides="", extra_env=None, extra_args=(), marker=False):
    """deploy/env/prod.env 生成临时 env（TLS 在网关前终止）与 secrets，跑 --check；返回 (退出码, stdout, stderr)。"""
    with tempfile.TemporaryDirectory(prefix="deploy-prod-rehearsal-") as tmp:
        tmp = os.path.realpath(tmp)
        env_src = "deploy/env/prod-b2b.env" if "b2b" in extra_args else "deploy/env/prod.env"
        text = (ROOT / env_src).read_text()
        text = re.sub(r"^GATEWAY_TLS_DIR=.*$", "GATEWAY_TLS_DIR=", text, flags=re.M)
        text += BACKUP_CONFIGURED + "\nGATEWAY_TLS_OFFLOAD=1\nGATEWAY_DOMAIN_BIND=127.0.0.1\n" + env_overrides
        env_file = Path(tmp) / "test.env"
        env_file.write_text(text)
        sdir = Path(tmp) / "secrets"
        sdir.mkdir()
        (sdir / "prod.secrets").write_text(secrets)
        if marker:
            (sdir / "prod.rehearsal").write_text("2026-12-20T00:00:00Z abc1234\n")
        env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": tmp,
            "PROD_ENV_FILE": str(env_file), "SHOP_SECRETS_DIR": str(sdir),
            "DOCKER_CONFIG": os.environ.get("DOCKER_CONFIG", os.path.expanduser("~/.docker")),
            # 内部 Maven 仓库按“解析得到”处理（与跑测试的机器能否解析 repo.yangdy.com 无关）
            "INTERNAL_MAVEN_HOST": "localhost",
        }
        for k in ("DOCKER_HOST", "DOCKER_CONTEXT"):
            if k in os.environ:
                env[k] = os.environ[k]
        env.update(extra_env or {})
        p = subprocess.run([str(SCRIPT), "--check", *extra_args], cwd=ROOT, env=env, capture_output=True, text=True, check=False)
        return p.returncode, p.stdout.replace(tmp, "<TMP>"), p.stderr.replace(tmp, "<TMP>")


class RehearsalPrecheckTest(unittest.TestCase):
    def test_test_keys_pass_in_rehearsal(self):
        rc, out, err = run_check(COMMON + TEST_KEYS + REHEARSAL_ON)
        self.assertEqual(rc, 0, out + err)
        self.assertIn("彩排模式", out)
        self.assertIn("预检通过", out)
        self.assertIn("非正式环境", err)
        # SES 沙箱只告警
        self.assertIn("SES", out)

    def test_switch_can_come_from_env_var_or_env_file(self):
        secrets = COMMON + TEST_KEYS + "EASYPOST_ACCEPT_TEST_EVENTS=true\n"
        rc, out, err = run_check(secrets, extra_env={"PROD_REHEARSAL": "1"})
        self.assertEqual(rc, 0, out + err)
        rc, out, err = run_check(secrets, env_overrides="PROD_REHEARSAL=1\n")
        self.assertEqual(rc, 0, out + err)
        self.assertIn("彩排模式", out)

    def test_live_payment_credentials_rejected_in_rehearsal(self):
        rc, out, err = run_check(COMMON + LIVE_KEYS + REHEARSAL_ON)
        self.assertEqual(rc, 3, out + err)
        for key in ("STRIPE_API_KEY", "STRIPE_PUBLISHABLE_KEY", "EASYPOST_API_KEY"):
            self.assertIn(key, err)
        self.assertIn("不得用 live 密钥", err)

    def test_single_live_stripe_key_rejected(self):
        secrets = COMMON + TEST_KEYS.replace("sk_test_", "rk_live_") + REHEARSAL_ON
        rc, out, err = run_check(secrets)
        self.assertEqual(rc, 3, out + err)
        self.assertIn("STRIPE_API_KEY", err)
        self.assertNotIn("STRIPE_PUBLISHABLE_KEY", err)

    def test_restricted_test_key_accepted(self):
        rc, out, err = run_check(COMMON + TEST_KEYS.replace("sk_test_", "rk_test_") + REHEARSAL_ON)
        self.assertEqual(rc, 0, out + err)

    def test_easypost_test_events_must_be_accepted(self):
        rc, out, err = run_check(COMMON + TEST_KEYS + "PROD_REHEARSAL=1\n")
        self.assertEqual(rc, 3, out + err)
        self.assertIn("EASYPOST_ACCEPT_TEST_EVENTS", err)

    def test_paypal_sandbox_ok_live_rejected(self):
        rc, out, err = run_check(COMMON + TEST_KEYS + REHEARSAL_ON + PAYPAL_SANDBOX)
        self.assertEqual(rc, 0, out + err)
        live = PAYPAL_SANDBOX.replace("https://api-m.sandbox.paypal.com", "https://api-m.paypal.com").replace("=sandbox\n", "=live\n")
        rc, out, err = run_check(COMMON + TEST_KEYS + REHEARSAL_ON + live)
        self.assertEqual(rc, 3, out + err)
        self.assertIn("PAYPAL_BASE_URL", err)
        self.assertIn("PAYPAL_ENVIRONMENT", err)

    def test_paypal_unconfigured_only_warns(self):
        rc, out, err = run_check(COMMON + TEST_KEYS + REHEARSAL_ON)
        self.assertEqual(rc, 0, out + err)
        self.assertIn("PAYPAL_CLIENT_ID 未配置", out)

    def test_normal_mode_still_rejects_test_keys(self):
        rc, out, err = run_check(COMMON + TEST_KEYS + "PROD_REHEARSAL=0\n")
        self.assertEqual(rc, 3, out + err)
        self.assertIn("STRIPE_API_KEY", err)
        self.assertNotIn("彩排模式", out + err)

    def test_invalid_value_rejected(self):
        rc, out, err = run_check(COMMON + TEST_KEYS + "PROD_REHEARSAL=yes\n")
        self.assertEqual(rc, 2, out + err)
        self.assertIn("PROD_REHEARSAL", err)

    def test_b2b_profile_has_no_rehearsal(self):
        rc, out, err = run_check(COMMON + REHEARSAL_ON, extra_args=("--profile", "b2b"))
        self.assertEqual(rc, 2, out + err)
        self.assertIn("零售部署档", err)


class ForbiddenInWorkflowTest(unittest.TestCase):
    """deploy-prod 工作流设 SHOP_FORBID_REHEARSAL=1：开关出现在任何来源都拒绝（退出码 2），且在预检之前。"""

    FORBID = {"SHOP_FORBID_REHEARSAL": "1"}

    def assert_refused(self, rc, out, err):
        self.assertEqual(rc, 2, out + err)
        self.assertIn("正式部署（deploy-prod 工作流）不得带彩排开关", err)
        self.assertNotIn("预检通过", out)

    def test_from_secrets(self):
        self.assert_refused(*run_check(COMMON + TEST_KEYS + REHEARSAL_ON, extra_env=self.FORBID))

    def test_from_quoted_export_in_secrets(self):
        self.assert_refused(*run_check(COMMON + TEST_KEYS + 'export PROD_REHEARSAL="1"\n', extra_env=self.FORBID))

    def test_from_env_var(self):
        self.assert_refused(*run_check(COMMON + TEST_KEYS, extra_env={**self.FORBID, "PROD_REHEARSAL": "1"}))

    def test_from_env_file(self):
        self.assert_refused(*run_check(COMMON + TEST_KEYS, env_overrides="PROD_REHEARSAL=true\n", extra_env=self.FORBID))

    def test_without_switch_is_unaffected(self):
        rc, out, err = run_check(COMMON + LIVE_KEYS, extra_env=self.FORBID)
        self.assertEqual(rc, 0, out + err)


class RehearsalMarkerTest(unittest.TestCase):
    def test_check_warns_when_marker_present(self):
        rc, out, err = run_check(COMMON + LIVE_KEYS, marker=True)
        self.assertEqual(rc, 0, out + err)
        self.assertIn("彩排标记", out)

    def test_no_warning_while_still_rehearsing(self):
        rc, out, err = run_check(COMMON + TEST_KEYS + REHEARSAL_ON, marker=True)
        self.assertEqual(rc, 0, out + err)
        self.assertNotIn("彩排标记", out)


class WorkflowGuardStepTest(unittest.TestCase):
    """执行工作流“拒绝彩排开关”步骤的脚本（HOME 指向临时目录，仓库的 deploy/env/prod.env 不得带开关）。"""

    @classmethod
    def setUpClass(cls):
        # 不依赖 PyYAML：按缩进取出该步骤的 run 块
        text = WORKFLOW.read_text()
        m = re.search(r"^      - name: 拒绝彩排开关\n        run: \|\n(.*?)(?=^      - )", text, flags=re.M | re.S)
        assert m, "工作流缺少“拒绝彩排开关”步骤"
        cls.step = textwrap.dedent(m.group(1))
        cls.workflow = text

    def run_step(self, secrets=None, env_extra=None):
        with tempfile.TemporaryDirectory(prefix="deploy-prod-wf-") as home:
            if secrets is not None:
                d = Path(home) / ".config" / "yuanyuan"
                d.mkdir(parents=True)
                (d / "prod.secrets").write_text(secrets)
            env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": home, **(env_extra or {})}
            return subprocess.run(["bash", "-c", self.step], cwd=ROOT, env=env, capture_output=True, text=True, check=False)

    def test_job_sets_forbid_flag(self):
        self.assertRegex(self.workflow, r'(?m)^      SHOP_FORBID_REHEARSAL: "1"$')

    def test_clean_passes(self):
        self.assertEqual(self.run_step(COMMON + LIVE_KEYS).returncode, 0)
        self.assertEqual(self.run_step(None, {"PROD_REHEARSAL": "0"}).returncode, 0)

    def test_switch_in_secrets_fails(self):
        for line in ("PROD_REHEARSAL=1", "export PROD_REHEARSAL='1'", "PROD_REHEARSAL=true"):
            p = self.run_step(COMMON + line + "\n")
            self.assertEqual(p.returncode, 1, line)
            self.assertIn("PROD_REHEARSAL", p.stdout)

    def test_switch_in_runner_env_fails(self):
        p = self.run_step(None, {"PROD_REHEARSAL": "1"})
        self.assertEqual(p.returncode, 1)


if __name__ == "__main__":
    unittest.main()
