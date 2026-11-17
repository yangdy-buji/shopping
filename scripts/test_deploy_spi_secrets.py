"""scripts/lib/deploy-common.sh export_spi_secrets 的单元测试（业务包凭证注入，docs/runbook/spi-plugins.md）。

运行：python3 -m unittest scripts/test_deploy_spi_secrets.py
"""

import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"


def export_spi_secrets(secrets_dir: Path, secrets_file: Path, env_name: str = "dev"):
    """在干净环境里调用 export_spi_secrets，返回 (退出码, SHOP_SPI_SECRETS_FILE, stderr)。"""
    env = {
        "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
        "SECRETS_DIR": str(secrets_dir),
        "SECRETS_FILE": str(secrets_file),
    }
    script = f'. "{LIB}"; export_spi_secrets {env_name}; rc=$?; printf "%s" "$SHOP_SPI_SECRETS_FILE"; exit $rc'
    p = subprocess.run(["bash", "-c", script], env=env, capture_output=True, text=True, check=False)
    return p.returncode, p.stdout, p.stderr


class ExportSpiSecretsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self._tmp.name)
        self.secrets = self.dir / "dev.secrets"

    def tearDown(self):
        self._tmp.cleanup()

    def test_only_shop_secret_lines_are_written_with_owner_only_permissions(self):
        self.secrets.write_text(
            "SHOP_DATA_KEY=abc\n"
            "SHOP_SECRET_PAYMENT_STRIPE_API_KEY=sk_test_x\n"
            "# SHOP_SECRET_COMMENTED=no\n"
            "BOOTSTRAP_ADMIN_PASSWORD=pw\n"
            "SHOP_SECRET_LOGISTICS_EASYPOST=ek=with=equals\n"
            "shop_secret_lower=no\n"
        )
        rc, out, err = export_spi_secrets(self.dir, self.secrets)
        self.assertEqual(rc, 0, err)
        path = Path(out)
        self.assertEqual(path, self.dir / "dev.spi-secrets.env")
        self.assertEqual(
            path.read_text().splitlines(),
            ["SHOP_SECRET_PAYMENT_STRIPE_API_KEY=sk_test_x", "SHOP_SECRET_LOGISTICS_EASYPOST=ek=with=equals"],
        )
        self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)

    def test_no_shop_secret_lines_or_missing_secrets_file_gives_an_empty_file(self):
        rc, out, err = export_spi_secrets(self.dir, self.dir / "missing.secrets", "staging")
        self.assertEqual(rc, 0, err)
        self.assertEqual(Path(out), self.dir / "staging.spi-secrets.env")
        self.assertEqual(Path(out).read_text(), "")

    def test_rewritten_on_each_deploy_so_removed_entries_disappear(self):
        self.secrets.write_text("SHOP_SECRET_A=1\nSHOP_SECRET_B=2\n")
        export_spi_secrets(self.dir, self.secrets)
        self.secrets.write_text("SHOP_SECRET_B=2\n")
        rc, out, _ = export_spi_secrets(self.dir, self.secrets)
        self.assertEqual(rc, 0)
        self.assertEqual(Path(out).read_text().splitlines(), ["SHOP_SECRET_B=2"])


if __name__ == "__main__":
    unittest.main()
