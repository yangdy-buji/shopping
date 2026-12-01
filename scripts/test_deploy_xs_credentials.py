"""scripts/lib/deploy-common.sh export_xs_credentials 的单元测试（B2B 发信经 xs，变更 b2b-#40，docs/runbook/b2b-api.md「发信」）。

运行：python3 -m unittest scripts/test_deploy_xs_credentials.py
"""

import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"

# 测试值用拼接，免得被当成真实密钥（gitleaks）
PASSWORD = "nacos-" + "x" * 12


def export_xs_credentials(secrets_dir: Path, extra: dict, env_name: str = "dev"):
    """在干净环境里调用 export_xs_credentials，返回 (退出码, SHOP_XS_CREDENTIALS_FILE, PANDORA_ENABLED, stdout+stderr)。"""
    env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "SECRETS_DIR": str(secrets_dir)}
    env.update(extra)
    script = (
        f'. "{LIB}"; export_xs_credentials {env_name} >"$SECRETS_DIR/out.log" 2>&1; rc=$?; '
        'printf "%s\\n%s\\n%s" "$SHOP_XS_CREDENTIALS_FILE" "${PANDORA_ENABLED:-}" "${PANDORA_SAR_REQUIRED:-}"; exit $rc'
    )
    p = subprocess.run(["bash", "-c", script], env=env, capture_output=True, text=True, check=False)
    file, enabled, required = (p.stdout.split("\n") + ["", ""])[:3]
    export_xs_credentials.required = required
    return p.returncode, file, enabled, (secrets_dir / "out.log").read_text()


class ExportXsCredentialsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name)
        self.full = {
            "XS_NACOS_SERVER_ADDR": "192.0.2.25:8848",
            "XS_NACOS_USERNAME": "shop",
            "XS_NACOS_PASSWORD": PASSWORD,
        }

    def tearDown(self):
        self._tmp.cleanup()

    def test_full_credentials_write_a_nacos_group_in_a_private_directory_and_enable_pandora_for_xs(self):
        rc, file, enabled, log = export_xs_credentials(
            self.dir, {**self.full, "XS_NACOS_NAMESPACE": "staging", "B2B_MAIL_CONNECTION": "xs-b2b"}
        )
        self.assertEqual(rc, 0, log)
        path = Path(file)
        self.assertEqual(path, self.dir / "xs-credentials" / "dev.credentials")
        self.assertEqual(
            path.read_text().splitlines(),
            ["[nacos]", "serverAddr=192.0.2.25:8848", "username=shop", "password=" + PASSWORD, "namespace=staging"],
        )
        # 文件 0644（容器里的 app 用户要能读），目录 0700（宿主机上只有本用户能进）
        self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o644)
        self.assertEqual(stat.S_IMODE(path.parent.stat().st_mode), 0o700)
        self.assertEqual(enabled, "true")
        self.assertEqual(export_xs_credentials.required, "1")
        self.assertNotIn(PASSWORD, log)

    def test_credentials_without_the_xs_connection_do_not_turn_pandora_on(self):
        rc, file, enabled, log = export_xs_credentials(self.dir, {**self.full, "B2B_MAIL_CONNECTION": "smtp-b2b"})
        self.assertEqual(rc, 0, log)
        self.assertNotIn("namespace=", Path(file).read_text())
        self.assertEqual(enabled, "")
        self.assertEqual(export_xs_credentials.required, "")

    def test_xs_without_a_namespace_warns_and_keeps_pandora_off(self):
        rc, file, enabled, log = export_xs_credentials(self.dir, {**self.full, "B2B_MAIL_CONNECTION": "xs-b2b"})
        self.assertEqual(rc, 0, log)
        self.assertTrue(Path(file).is_file())
        self.assertEqual(enabled, "")
        self.assertIn("XS_NACOS_NAMESPACE", log)

    def test_an_explicit_pandora_switch_is_kept(self):
        rc, _, enabled, log = export_xs_credentials(
            self.dir,
            {**self.full, "XS_NACOS_NAMESPACE": "staging", "B2B_MAIL_CONNECTION": "xs-b2b", "PANDORA_ENABLED": "false"},
        )
        self.assertEqual(rc, 0, log)
        self.assertEqual(enabled, "false")

    def test_incomplete_credentials_mount_the_empty_placeholder_and_warn_for_xs(self):
        (self.dir / "xs-credentials").mkdir()
        (self.dir / "xs-credentials" / "dev.credentials").write_text("[nacos]\nserverAddr=old\n")
        partial = {k: v for k, v in self.full.items() if k != "XS_NACOS_PASSWORD"}
        rc, file, enabled, log = export_xs_credentials(self.dir, {**partial, "B2B_MAIL_CONNECTION": "xs-b2b"})
        self.assertEqual(rc, 0, log)
        self.assertEqual(file, "./deploy/env/xs-credentials.none")
        self.assertEqual((ROOT / "deploy/env/xs-credentials.none").read_text(), "")
        self.assertFalse((self.dir / "xs-credentials" / "dev.credentials").exists(), "stale credentials are removed")
        self.assertEqual(enabled, "")
        self.assertIn("XS_NACOS_PASSWORD", log)

    def test_no_credentials_and_no_xs_connection_is_quiet(self):
        rc, file, _, log = export_xs_credentials(self.dir, {}, "staging")
        self.assertEqual(rc, 0, log)
        self.assertEqual(file, "./deploy/env/xs-credentials.none")
        self.assertEqual(log, "")

    # AI 模型经 Octopus（变更 ao-#8）：AI_PROVIDER_2B / 2C 选 octopus 时与 xs 一样打开 Pandora，并核对调用方密钥
    def _secrets_file(self, lines):
        f = self.dir / "dev.secrets"
        f.write_text("".join(line + "\n" for line in lines))
        return str(f)

    def test_octopus_for_2b_enables_pandora_and_requires_the_sar(self):
        secrets = self._secrets_file(["SHOP_SECRET_DEV_OCTOPUS_COMPLETION_SECRET=" + "s" * 16])
        rc, file, enabled, log = export_xs_credentials(
            self.dir, {**self.full, "XS_NACOS_NAMESPACE": "staging", "AI_PROVIDER_2B": "octopus", "SECRETS_FILE": secrets}
        )
        self.assertEqual(rc, 0, log)
        self.assertTrue(Path(file).is_file())
        self.assertEqual(enabled, "true")
        self.assertEqual(export_xs_credentials.required, "1")
        self.assertNotIn("警告", log)
        self.assertNotIn("s" * 16, log)

    def test_octopus_for_2c_alone_also_enables_pandora(self):
        secrets = self._secrets_file(["SHOP_SECRET_STAGING_OCTOPUS_COMPLETION_SECRET=" + "s" * 16])
        rc, _, enabled, log = export_xs_credentials(
            self.dir,
            {**self.full, "XS_NACOS_NAMESPACE": "staging", "AI_PROVIDER_2C": "octopus", "SECRETS_FILE": secrets},
            "staging",
        )
        self.assertEqual(rc, 0, log)
        self.assertEqual(enabled, "true")
        self.assertNotIn("警告", log)

    def test_octopus_without_the_caller_secret_warns_with_the_key_name(self):
        secrets = self._secrets_file(["SHOP_SECRET_DEV_OTHER=x"])
        rc, _, enabled, log = export_xs_credentials(
            self.dir, {**self.full, "XS_NACOS_NAMESPACE": "staging", "AI_PROVIDER_2B": "octopus", "SECRETS_FILE": secrets}
        )
        self.assertEqual(rc, 0, log)
        self.assertEqual(enabled, "true")
        self.assertIn("SHOP_SECRET_DEV_OCTOPUS_COMPLETION_SECRET", log)

    def test_octopus_without_nacos_credentials_warns_and_keeps_pandora_off(self):
        secrets = self._secrets_file(["SHOP_SECRET_DEV_OCTOPUS_COMPLETION_SECRET=" + "s" * 16])
        rc, file, enabled, log = export_xs_credentials(self.dir, {"AI_PROVIDER_2B": "octopus", "SECRETS_FILE": secrets})
        self.assertEqual(rc, 0, log)
        self.assertEqual(file, "./deploy/env/xs-credentials.none")
        self.assertEqual(enabled, "")
        self.assertEqual(export_xs_credentials.required, "1")
        self.assertIn("Octopus", log)

    def test_claude_providers_leave_pandora_alone(self):
        rc, _, enabled, log = export_xs_credentials(
            self.dir, {**self.full, "XS_NACOS_NAMESPACE": "staging", "AI_PROVIDER_2B": "claude", "AI_PROVIDER_2C": "claude"}
        )
        self.assertEqual(rc, 0, log)
        self.assertEqual(enabled, "")
        self.assertEqual(export_xs_credentials.required, "")


if __name__ == "__main__":
    unittest.main()
