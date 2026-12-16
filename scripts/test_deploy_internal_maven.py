"""部署脚本取内部 Maven 构件（docs/runbook/github-packages-maven.md“部署主机”）的测试：
deploy-common.sh 的 prepare_internal_maven / cleanup_internal_maven，与 deploy-prod.sh --check 在解析不到 repo.yangdy.com 时要求 GHPKG_TOKEN。
运行：python3 -m unittest scripts/test_deploy_internal_maven.py
"""

import os
import re
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "deploy-prod.sh"
UNRESOLVABLE = "repo.invalid"  # RFC 2606 保留域名，任何机器都解析不到

# 假值按行拼，避免密钥扫描误报
SECRETS = "".join(f"{k}={v}\n" for k, v in (
    ("STRIPE_API_KEY", "sk_live_" + "abc123"), ("STRIPE_PUBLISHABLE_KEY", "pk_live_" + "abc123"),
    ("STRIPE_WEBHOOK_SECRET", "whsec_" + "abc123"), ("EASYPOST_API_KEY", "EZAK" + "abc123"),
    ("EASYPOST_WEBHOOK_SECRET", "0123456789" * 2), ("BOOTSTRAP_ADMIN_EMAIL", "ops@voyageseekllc.com"),
    ("MAIL_HOST", "email-smtp.us-east-1.amazonaws.com"), ("MAIL_USERNAME", "u"), ("MAIL_PASSWORD", "p"),
    ("SHOP_DATA_KEY", "ZGF0YQ=="), ("SHOP_HMAC_KEY", "aG1hYw=="), ("DB_PASSWORD", "a"), ("DB_ROOT_PASSWORD", "b"),
    ("REPORT_DB_PASSWORD", "c"), ("MINIO_ROOT_USER", "d"), ("MINIO_ROOT_PASSWORD", "e"), ("SUPPORT_TOOL_STUB_SECRET", "f"),
    ("BUYER_REVALIDATE_SECRET", "g"), ("GROWTH_RENDER_KEY", "h"), ("BOOTSTRAP_ADMIN_PASSWORD", "i"),
))
FAKE_TOKEN = "ghp_" + "x" * 36


def run_check(secrets, extra_env):
    with tempfile.TemporaryDirectory(prefix="deploy-prod-maven-") as tmp:
        text = (ROOT / "deploy/env/prod.env").read_text()
        text = re.sub(r"^GATEWAY_TLS_DIR=.*$", "GATEWAY_TLS_DIR=", text, flags=re.M)
        text += "\nGATEWAY_TLS_OFFLOAD=1\nGATEWAY_DOMAIN_BIND=127.0.0.1\n"
        env_file = Path(tmp) / "test.env"
        env_file.write_text(text)
        sdir = Path(tmp) / "secrets"
        sdir.mkdir()
        (sdir / "prod.secrets").write_text(secrets)
        env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": tmp,
            "PROD_ENV_FILE": str(env_file), "SHOP_SECRETS_DIR": str(sdir),
            "DOCKER_CONFIG": os.environ.get("DOCKER_CONFIG", os.path.expanduser("~/.docker")), **extra_env,
        }
        for k in ("DOCKER_HOST", "DOCKER_CONTEXT"):
            if k in os.environ:
                env[k] = os.environ[k]
        p = subprocess.run([str(SCRIPT), "--check"], cwd=ROOT, env=env, capture_output=True, text=True, check=False)
        return p.returncode, p.stdout, p.stderr


class PrecheckTest(unittest.TestCase):
    def test_unresolvable_without_token_is_missing(self):
        rc, out, err = run_check(SECRETS, {"INTERNAL_MAVEN_HOST": UNRESOLVABLE})
        self.assertEqual(rc, 3, out + err)
        self.assertIn("GHPKG_TOKEN", err)
        self.assertIn("read:packages", err)

    def test_token_in_secrets_satisfies(self):
        rc, out, err = run_check(SECRETS + f"GHPKG_TOKEN={FAKE_TOKEN}\n", {"INTERNAL_MAVEN_HOST": UNRESOLVABLE})
        self.assertEqual(rc, 0, out + err)
        self.assertNotIn(FAKE_TOKEN, out + err)

    def test_resolvable_needs_no_token(self):
        rc, out, err = run_check(SECRETS, {"INTERNAL_MAVEN_HOST": "localhost"})
        self.assertEqual(rc, 0, out + err)
        self.assertNotIn("GHPKG_TOKEN", err)

    def test_no_build_needs_no_token(self):
        rc, out, err = run_check(SECRETS, {"INTERNAL_MAVEN_HOST": UNRESOLVABLE, "NO_BUILD": "1"})
        self.assertEqual(rc, 0, out + err)


class PrepareCleanupTest(unittest.TestCase):
    """在临时目录里 source deploy-common.sh（脚本目录用软链），检查生成与删除 .ci-maven-settings.xml。"""

    def run_bash(self, body, env_extra=None, existing=None):
        with tempfile.TemporaryDirectory(prefix="internal-maven-") as tmp:
            os.symlink(ROOT / "scripts", Path(tmp) / "scripts")
            if existing is not None:
                (Path(tmp) / ".ci-maven-settings.xml").write_text(existing)
            env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": tmp, **(env_extra or {})}
            script = "set -euo pipefail\n. scripts/lib/deploy-common.sh\n" + body
            p = subprocess.run(["bash", "-c", script], cwd=tmp, env=env, capture_output=True, text=True, check=False)
            return p

    def test_token_generates_mirror_settings_then_cleanup_removes(self):
        p = self.run_bash(
            "prepare_internal_maven\n"
            "stat -c %a .ci-maven-settings.xml 2>/dev/null || stat -f %Lp .ci-maven-settings.xml\n"
            "cat .ci-maven-settings.xml\n"
            "cleanup_internal_maven\n"
            "[ ! -e .ci-maven-settings.xml ] && echo REMOVED\n",
            {"GHPKG_TOKEN": FAKE_TOKEN},
        )
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("600", p.stdout)
        self.assertIn("<mirrorOf>yangdy-releases,yangdy-snapshots</mirrorOf>", p.stdout)
        self.assertIn("https://maven.pkg.github.com/yangdy-buji/shopping", p.stdout)
        self.assertIn("<username>yangdy-buji</username>", p.stdout)
        self.assertIn("REMOVED", p.stdout)
        # 令牌只写进文件，不出现在提示里
        self.assertEqual(p.stdout.count(FAKE_TOKEN), 1)
        self.assertNotIn(FAKE_TOKEN, p.stderr)

    def test_cleanup_on_exit_trap_after_failed_build(self):
        # 子 shell 里构建失败退出，EXIT 陷阱删掉生成的文件
        p = self.run_bash(
            "( trap cleanup_internal_maven EXIT; prepare_internal_maven; false ) || true\n"
            "[ ! -e .ci-maven-settings.xml ] && echo REMOVED\n",
            {"GHPKG_TOKEN": FAKE_TOKEN},
        )
        self.assertIn("REMOVED", p.stdout, p.stderr)

    def test_without_token_does_nothing_and_keeps_existing_file(self):
        p = self.run_bash(
            "prepare_internal_maven\ncleanup_internal_maven\ncat .ci-maven-settings.xml\n",
            existing="<settings>ci</settings>\n",
        )
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("<settings>ci</settings>", p.stdout)

    def test_custom_user(self):
        p = self.run_bash("prepare_internal_maven\ncat .ci-maven-settings.xml\n", {"GHPKG_TOKEN": FAKE_TOKEN, "GHPKG_USER": "someone"})
        self.assertIn("<username>someone</username>", p.stdout)

    def test_resolvable_probe(self):
        p = self.run_bash(
            "INTERNAL_MAVEN_HOST=localhost internal_maven_resolvable && echo YES\n"
            "INTERNAL_MAVEN_HOST=repo.invalid internal_maven_resolvable || echo NO\n"
        )
        self.assertIn("YES", p.stdout)
        self.assertIn("NO", p.stdout)


if __name__ == "__main__":
    unittest.main()
