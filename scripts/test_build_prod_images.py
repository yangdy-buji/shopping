"""scripts/build-prod-images.sh（生产镜像 build，docs/runbook/prod-images.md）的测试：参数与版本核对、可发布密钥与彩排开关、
镜像名与标签（须与 deploy-prod.sh 一致）。用 BUILD_DRY_RUN=1 只算镜像名，不构建。
在临时 git 仓库里跑（只放脚本与环境文件），与当前工作区是否干净无关。
运行：python3 -m unittest scripts/test_build_prod_images.py
"""

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIVE_PK = "pk_live_" + "abc123"
TEST_PK = "pk_test_" + "abc123"


class BuildPushImagesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="build-prod-")
        self.repo = Path(self.tmp) / "repo"
        (self.repo / "scripts" / "lib").mkdir(parents=True)
        (self.repo / "deploy" / "env").mkdir(parents=True)
        shutil.copy(ROOT / "scripts" / "build-prod-images.sh", self.repo / "scripts")
        shutil.copy(ROOT / "scripts" / "lib" / "prod-images.sh", self.repo / "scripts" / "lib")
        shutil.copy(ROOT / "deploy" / "env" / "prod.env", self.repo / "deploy" / "env")
        shutil.copy(ROOT / "deploy" / "env" / "cn-prod.env", self.repo / "deploy" / "env")
        self.secrets_dir = Path(self.tmp) / "secrets"
        self.secrets_dir.mkdir()
        git = ["git", "-C", str(self.repo), "-c", "user.name=t", "-c", "user.email=t@example.com"]
        subprocess.run(["git", "init", "-q", str(self.repo)], check=True)
        subprocess.run([*git, "add", "-A"], check=True)
        subprocess.run([*git, "commit", "-qm", "init"], check=True)
        self.sha = subprocess.run(["git", "-C", str(self.repo), "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def run_script(self, *args, secrets=None, env_extra=None):
        if secrets is not None:
            (self.secrets_dir / "prod.secrets").write_text(secrets)
        env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": self.tmp, "SHOP_SECRETS_DIR": str(self.secrets_dir),
               "BUILD_DRY_RUN": "1", **(env_extra or {})}
        return subprocess.run([str(self.repo / "scripts" / "build-prod-images.sh"), *args], cwd=self.repo, env=env,
                              capture_output=True, text=True, check=False)

    def test_production_image_names_and_12_char_tag(self):
        p = self.run_script("--sha", self.sha, secrets=f"STRIPE_PUBLISHABLE_KEY={LIVE_PK}\n")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        tag = self.sha[:12]
        self.assertEqual(p.stdout.split(), [
            f"shop-app:{tag}",
            f"shop-buyer-web-prod:{tag}",
            f"shop-admin-web:{tag}",
        ])

    def test_rehearsal_images_use_separate_names(self):
        p = self.run_script("--sha", self.sha, secrets=f"PROD_REHEARSAL=1\nSTRIPE_PUBLISHABLE_KEY={TEST_PK}\n")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("shop-buyer-web-rehearsal:", p.stdout)
        self.assertIn("shop-admin-web-rehearsal:", p.stdout)

    def test_cn_site_buyer_image_has_locale_suffix_and_no_stripe_key(self):
        # 中国站（cn-prod.env：SHOP_SITE=cn、SHOP_SITE_LOCALE=zh-CN）：买家站镜像名带 -zh-cn，不要也不接受 Stripe 可发布密钥
        tag = self.sha[:12]
        p = self.run_script("--sha", self.sha, secrets="PROD_REHEARSAL=1\n", env_extra={"PROD_ENV_FILE": "deploy/env/cn-prod.env"})
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(p.stdout.split(), [
            f"shop-app:{tag}",
            f"shop-buyer-web-rehearsal-zh-cn:{tag}",
            f"shop-admin-web-rehearsal:{tag}",
        ])
        p = self.run_script("--sha", self.sha, secrets=f"PROD_REHEARSAL=1\nSTRIPE_PUBLISHABLE_KEY={TEST_PK}\n",
                            env_extra={"PROD_ENV_FILE": "deploy/env/cn-prod.env"})
        self.assertEqual(p.returncode, 3)

    def test_publishable_key_must_match_mode(self):
        cases = [
            (f"STRIPE_PUBLISHABLE_KEY={TEST_PK}\n", "pk_live_"),             # 正式镜像带测试密钥
            (f"PROD_REHEARSAL=1\nSTRIPE_PUBLISHABLE_KEY={LIVE_PK}\n", "pk_test_"),  # 彩排镜像带 live 密钥
            ("", "pk_live_"),                                                 # 没有密钥
        ]
        for secrets, hint in cases:
            p = self.run_script("--sha", self.sha, secrets=secrets)
            self.assertEqual(p.returncode, 3, secrets)
            self.assertIn(hint, p.stderr)

    def test_env_var_overrides_secrets(self):
        p = self.run_script("--sha", self.sha, secrets=f"STRIPE_PUBLISHABLE_KEY={TEST_PK}\n",
                            env_extra={"STRIPE_PUBLISHABLE_KEY": LIVE_PK})
        self.assertEqual(p.returncode, 0, p.stderr)

    def test_only_reads_two_keys_from_secrets(self):
        # secrets 里别的生产密钥不会被读入（脚本不 source secrets 文件）：写一行会执行命令的内容，确认没有执行
        marker = Path(self.tmp) / "executed"
        p = self.run_script("--sha", self.sha, secrets=f"STRIPE_PUBLISHABLE_KEY={LIVE_PK}\n$(touch {marker})\n")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertFalse(marker.exists())

    def test_sha_checks(self):
        secrets = f"STRIPE_PUBLISHABLE_KEY={LIVE_PK}\n"
        self.assertEqual(self.run_script("--sha", self.sha[:12], secrets=secrets).returncode, 2)
        self.assertEqual(self.run_script("--sha", "0" * 40, secrets=secrets).returncode, 2)
        (self.repo / "dirty.txt").write_text("x")
        p = self.run_script("--sha", self.sha, secrets=secrets)
        self.assertEqual(p.returncode, 2)
        self.assertIn("工作区", p.stderr)


class ConsistentWithDeployProdTest(unittest.TestCase):
    """deploy-prod.sh 拉镜像时的名与标签须与构建脚本一致。"""

    def test_deploy_prod_uses_same_tag_length_and_repos(self):
        # 三个脚本的镜像名都来自 scripts/lib/prod-images.sh 的 prod_image_names
        text = (ROOT / "scripts" / "deploy-prod.sh").read_text()
        self.assertIn("TAG=$(git rev-parse --short=12 HEAD)", text)
        for script in ("deploy-prod.sh", "build-prod-images.sh", "ship-images.sh"):
            body = (ROOT / "scripts" / script).read_text()
            self.assertIn(". scripts/lib/prod-images.sh", body, script)
            self.assertIn("prod_image_names ", body, script)
        lib = (ROOT / "scripts" / "lib" / "prod-images.sh").read_text()
        for repo in ("shop-app:", "shop-buyer-web-prod", "shop-admin-web:", "shop-buyer-web-rehearsal", "shop-admin-web-rehearsal:"):
            self.assertIn(repo, lib)


if __name__ == "__main__":
    unittest.main()
