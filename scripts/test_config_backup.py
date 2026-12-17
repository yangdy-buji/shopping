"""scripts/ops/config-backup.sh（线上配置备份，docs/runbook/config-backup.md）与 deploy-prod.sh 预检的测试。

用临时 HOME / secrets 目录与本地目录充当“对象存储”：快照只在有变化时拍、上传后可用私钥解密并逐文件校验、
误删 SHOP_DATA_KEY 后 guard 拒绝重新生成（即使之后又拍了残缺的快照）、restore 先预览再写回、输出不含配置值；
deploy-prod --check 在未配置异地备份时正式模式拒绝、彩排模式只告警。

运行：python3 -m unittest scripts/test_config_backup.py（需要 age；没有时跳过加密相关用例）
"""

import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "ops" / "config-backup.sh"
DEPLOY = ROOT / "scripts" / "deploy-prod.sh"
HAS_AGE = shutil.which("age") is not None and shutil.which("age-keygen") is not None

CANARY = "Canary" + "Value0123456789"  # 拼接，避免密钥扫描误报


@unittest.skipUnless(HAS_AGE, "需要 age / age-keygen")
class ConfigBackupTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(os.path.realpath(tempfile.mkdtemp(prefix="config-backup-test-")))
        self.home = self.tmp / "home"
        self.sdir = self.home / ".config" / "yuanyuan"
        self.sdir.mkdir(parents=True)
        self.remote = self.tmp / "remote"
        self.remote.mkdir()
        self.key = self.tmp / "key.txt"
        subprocess.run(["age-keygen", "-o", str(self.key)], check=True, capture_output=True)
        pub = re.search(r"age1[0-9a-z]+", self.key.read_text()).group(0)
        (self.tmp / "recipients.txt").write_text(f"# test\n{pub}\n")
        self.env_file = self.tmp / "test.env"
        self.env_file.write_text("SHOP_ENV=prod\nCOMPOSE_PROJECT_NAME=shop-prod-test\n")
        self.secrets = self.sdir / "prod.secrets"
        self.write_secrets(f"SHOP_DATA_KEY={CANARY}\nDB_PASSWORD=pw-{CANARY}\n")
        (self.sdir / "prod.releases").write_text("2026-12-17 abc\n")

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def write_secrets(self, body):
        cfg = (f"CONFIG_BACKUP_UPLOAD_CMD='cp {{}} {self.remote}/{{name}}'\n"
               f"CONFIG_BACKUP_RECIPIENTS={self.tmp}/recipients.txt\n")
        self.secrets.write_text(body + cfg)
        self.secrets.chmod(0o600)

    def cb(self, *args, check=False):
        env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(self.home)}
        p = subprocess.run([str(SCRIPT), args[0], "--env-file", str(self.env_file), *args[1:]],
                           cwd=ROOT, env=env, capture_output=True, text=True, check=False)
        self.assertNotIn(CANARY, p.stdout + p.stderr, "输出里不能有配置值")
        if check:
            self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        return p

    def uploaded(self):
        return sorted(self.remote.glob("prod-*.tar.age"))

    def test_push_uploads_once_and_status_ok(self):
        self.cb("push", check=True)
        self.assertEqual(len(self.uploaded()), 1)
        p = self.cb("push", check=True)
        self.assertIn("无变化", p.stdout)
        self.assertEqual(len(self.uploaded()), 1)
        self.cb("status", check=True)
        # 改动后 status 报不一致，push 再传一份
        self.write_secrets(f"SHOP_DATA_KEY={CANARY}\nDB_PASSWORD=pw-{CANARY}\nNEW_KEY=x\n")
        self.assertEqual(self.cb("status").returncode, 1)
        self.cb("push", check=True)
        self.assertEqual(len(self.uploaded()), 2)

    def test_snapshots_are_private_and_outside_secrets_dir(self):
        self.cb("push", check=True)
        snaps = list((self.home / ".local" / "state" / "yuanyuan" / "config-snapshots" / "prod").glob("*.tar"))
        self.assertEqual(len(snaps), 1)
        self.assertEqual(snaps[0].stat().st_mode & 0o077, 0)
        self.assertEqual(snaps[0].parent.stat().st_mode & 0o077, 0)

    def test_encrypted_copy_has_no_plaintext(self):
        self.cb("push", check=True)
        self.assertNotIn(CANARY.encode(), self.uploaded()[0].read_bytes())

    def test_failed_upload_is_retried(self):
        self.secrets.write_text(self.secrets.read_text().replace(str(self.remote), str(self.tmp / "missing-dir")))
        self.assertEqual(self.cb("push").returncode, 1)
        self.write_secrets(f"SHOP_DATA_KEY={CANARY}\nDB_PASSWORD=pw-{CANARY}\n")
        self.cb("push", check=True)
        # 失败那一份（上传命令不同，内容也不同）和当前这一份都补传了
        self.assertEqual(len(self.uploaded()), 2)

    def test_drill_decrypts_and_compares_without_writing(self):
        self.cb("push", check=True)
        before = self.secrets.read_text()
        p = self.cb("drill", "--from", str(self.uploaded()[0]), "--identity", str(self.key), check=True)
        self.assertIn("全部一致", p.stdout)
        self.assertEqual(self.secrets.read_text(), before)

    def test_drill_with_wrong_key_fails(self):
        self.cb("push", check=True)
        other = self.tmp / "other.txt"
        subprocess.run(["age-keygen", "-o", str(other)], check=True, capture_output=True)
        p = self.cb("drill", "--from", str(self.uploaded()[0]), "--identity", str(other))
        self.assertEqual(p.returncode, 1)

    def test_guard_refuses_regeneration_after_accidental_delete(self):
        self.cb("push", check=True)
        self.write_secrets(f"DB_PASSWORD=pw-{CANARY}\n")  # 误删 SHOP_DATA_KEY
        self.cb("push", check=True)  # 定时任务又拍了一份残缺的快照
        p = self.cb("guard", "SHOP_DATA_KEY", "DB_PASSWORD")
        self.assertEqual(p.returncode, 3)
        self.assertIn("SHOP_DATA_KEY", p.stderr)
        self.assertNotIn("DB_PASSWORD", p.stderr.split("先恢复")[0].split("缺少")[1].split("，")[0])
        self.assertIn("restore", p.stderr)

    def test_guard_passes_on_first_deploy(self):
        self.assertEqual(self.cb("guard", "SHOP_DATA_KEY").returncode, 0)

    def test_restore_previews_then_writes_back(self):
        self.cb("push", check=True)
        backup = self.uploaded()[0]
        self.secrets.unlink()
        (self.sdir / "prod.releases").unlink()
        p = self.cb("restore", "--from", str(backup), "--identity", str(self.key), check=True)
        self.assertIn("预览", p.stdout)
        self.assertFalse(self.secrets.exists())
        self.cb("restore", "--from", str(backup), "--identity", str(self.key), "--yes", check=True)
        self.assertIn(f"SHOP_DATA_KEY={CANARY}", self.secrets.read_text())
        self.assertEqual(self.secrets.stat().st_mode & 0o777, 0o600)
        self.assertTrue((self.sdir / "prod.releases").exists())

    def test_restore_reports_key_names_only(self):
        self.cb("push", check=True)
        self.write_secrets(f"SHOP_DATA_KEY=changed\nDB_PASSWORD=pw-{CANARY}\n")
        p = self.cb("restore", "--from", str(self.uploaded()[0]), "--identity", str(self.key), check=True)
        self.assertIn("值不同：SHOP_DATA_KEY", p.stdout)
        self.assertNotIn("changed", p.stdout)


class RepoRecipientsTest(unittest.TestCase):
    def test_repo_has_two_valid_public_keys(self):
        keys = re.findall(r"(?m)^age1[0-9a-z]{58}$", (ROOT / "deploy/backup/config-recipients.txt").read_text())
        self.assertEqual(len(keys), 2)
        self.assertNotIn("AGE-SECRET-KEY", (ROOT / "deploy/backup/config-recipients.txt").read_text())


class DeployPrecheckTest(unittest.TestCase):
    """deploy-prod.sh --check：异地备份未配置时正式模式列为缺项、彩排只告警。"""

    def run_check(self, secrets_extra="", env_extra=""):
        from test_deploy_prod_rehearsal import COMMON, LIVE_KEYS, TEST_KEYS  # noqa: PLC0415
        with tempfile.TemporaryDirectory(prefix="config-backup-check-") as tmp:
            text = (ROOT / "deploy/env/prod.env").read_text()
            text = re.sub(r"^GATEWAY_TLS_DIR=.*$", "GATEWAY_TLS_DIR=", text, flags=re.M)
            text += "\nGATEWAY_TLS_OFFLOAD=1\nGATEWAY_DOMAIN_BIND=127.0.0.1\n" + env_extra
            env_file = Path(tmp) / "test.env"
            env_file.write_text(text)
            sdir = Path(tmp) / "secrets"
            sdir.mkdir()
            keys = TEST_KEYS if "PROD_REHEARSAL=1" in secrets_extra else LIVE_KEYS
            (sdir / "prod.secrets").write_text(COMMON + keys + secrets_extra)
            env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": tmp, "PROD_ENV_FILE": str(env_file),
                   "SHOP_SECRETS_DIR": str(sdir), "INTERNAL_MAVEN_HOST": "localhost",
                   "DOCKER_CONFIG": os.environ.get("DOCKER_CONFIG", os.path.expanduser("~/.docker"))}
            return subprocess.run([str(DEPLOY), "--check"], cwd=ROOT, env=env, capture_output=True, text=True, check=False)

    @classmethod
    def setUpClass(cls):
        import sys  # noqa: PLC0415
        sys.path.insert(0, str(ROOT / "scripts"))

    def test_missing_backup_config_refused(self):
        p = self.run_check(env_extra="CONFIG_BACKUP_RECIPIENTS=/nonexistent/recipients.txt\n")
        self.assertEqual(p.returncode, 3, p.stdout + p.stderr)
        self.assertIn("CONFIG_BACKUP_UPLOAD_CMD", p.stderr)
        self.assertIn("没有 age 公钥", p.stderr)

    def test_configured_backup_passes(self):
        p = self.run_check(env_extra="CONFIG_BACKUP_UPLOAD_CMD=true\n"
                                     "CONFIG_BACKUP_RECIPIENTS=scripts/testdata/config_backup/recipients.txt\n")
        self.assertNotIn("CONFIG_BACKUP", p.stdout + p.stderr)

    def test_rehearsal_only_warns(self):
        p = self.run_check(secrets_extra="PROD_REHEARSAL=1\n", env_extra="CONFIG_BACKUP_RECIPIENTS=/nonexistent/recipients.txt\n")
        self.assertIn("[WARN] CONFIG_BACKUP_UPLOAD_CMD", p.stdout)
        self.assertIn("没有 age 公钥", p.stdout)
        self.assertNotIn("CONFIG_BACKUP_UPLOAD_CMD", p.stderr)


if __name__ == "__main__":
    unittest.main()
