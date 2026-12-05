"""scripts/lib/deploy-common.sh derive_mocks、derive_public_host、load_local_overrides 的单元测试（platform-spi #920，
dev 模拟服务与 staging 迁到服务器 vs；docs/runbook/vs-server.md）。另核对 compose.yaml 里模拟服务的 profile 与可配地址。

用 bash 读取公共函数、调用后打印推导结果，逐项断言。运行：python3 -m unittest scripts/test_deploy_mocks.py
"""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"
MOCK_OUTPUTS = [
    "MOCKS_REMOTE", "MOCKS_PROJECT", "STRIPE_BASE_URL", "EASYPOST_BASE_URL", "EASYPOST_LABEL_FETCH_BASE_URL", "PAYPAL_BASE_URL",
    "ANTHROPIC_BASE_URL", "POSTHOG_HOST", "YOUTUBE_BASE_URL", "CJ_BASE_URL", "AYRSHARE_BASE_URL", "ZERNIO_BASE_URL",
    "EASYPOST_MOCK_WEBHOOK_URL", "PAYPAL_MOCK_WEBHOOK_URL", "CJ_MOCK_WEBHOOK_URL",
]
PUBLIC_OUTPUTS = [
    "PUBLIC_BUYER_URL", "PUBLIC_ADMIN_URL", "S3_PUBLIC_ENDPOINT", "CSP_IMG_SRC", "CSP_CONNECT_SRC", "MOCKS_PUBLIC_HOST",
    "POSTHOG_BROWSER_HOST", "MINIO_BIND_ADDR", "MOCKS_BIND_ADDR", "MAILPIT_BIND_ADDR",
]
VS = "vs.lykoi-qilin.ts.net"


def call(fn, outputs, **env):
    """在干净环境里调用公共函数 fn，返回 (退出码, 结果, stderr)。"""
    base_env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": os.environ.get("HOME", "/tmp")}
    base_env.update({k: v for k, v in env.items() if v is not None})
    script = f'. "{LIB}"; {fn}; rc=$?; ' + "".join(f'printf "%s=%s\\n" {k} "${{{k}-<unset>}}"; ' for k in outputs) + "exit $rc"
    p = subprocess.run(["bash", "-c", script], env=base_env, capture_output=True, text=True, check=False)
    values = dict(line.split("=", 1) for line in p.stdout.splitlines() if "=" in line)
    return p.returncode, values, p.stderr


REMOTE = {"MOCKS_HOST": VS, "MOCKS_DOCKER_HOST": "ssh://vs-ts", "MOCKS_CALLBACK_URL": "http://nym6.lykoi-qilin.ts.net:8000/"}


class DeriveMocksTest(unittest.TestCase):
    def test_local_by_default_derives_nothing(self):
        rc, v, _ = call("derive_mocks", MOCK_OUTPUTS)
        self.assertEqual(rc, 0)
        self.assertEqual(v["MOCKS_REMOTE"], "0")
        for k in MOCK_OUTPUTS[1:]:
            self.assertEqual(v[k], "<unset>", k)
        rc, v, _ = call("derive_mocks", MOCK_OUTPUTS, MOCKS_HOST="local")
        self.assertEqual((rc, v["MOCKS_REMOTE"], v["STRIPE_BASE_URL"]), (0, "0", "<unset>"))

    def test_remote_points_backend_at_host_and_callbacks_at_gateway(self):
        rc, v, err = call("derive_mocks", MOCK_OUTPUTS, **REMOTE)
        self.assertEqual(rc, 0, err)
        self.assertEqual(v["MOCKS_REMOTE"], "1")
        self.assertEqual(v["MOCKS_PROJECT"], "shop-mocks")
        self.assertEqual(v["STRIPE_BASE_URL"], f"http://{VS}:12111")
        self.assertEqual(v["EASYPOST_BASE_URL"], f"http://{VS}:12112")
        self.assertEqual(v["EASYPOST_LABEL_FETCH_BASE_URL"], f"http://{VS}:12112")
        self.assertEqual(v["PAYPAL_BASE_URL"], f"http://{VS}:12113")
        self.assertEqual(v["ANTHROPIC_BASE_URL"], f"http://{VS}:12114")
        self.assertEqual(v["POSTHOG_HOST"], f"http://{VS}:12115")
        self.assertEqual(v["CJ_BASE_URL"], f"http://{VS}:12116/api2.0/v1")
        self.assertEqual(v["YOUTUBE_BASE_URL"], f"http://{VS}:12117/youtube/v3")
        self.assertEqual(v["AYRSHARE_BASE_URL"], f"http://{VS}:12118/api")
        self.assertEqual(v["ZERNIO_BASE_URL"], f"http://{VS}:12119/api/v1")
        self.assertEqual(v["EASYPOST_MOCK_WEBHOOK_URL"], "http://nym6.lykoi-qilin.ts.net:8000/webhooks/logistics/easypost")
        self.assertEqual(v["PAYPAL_MOCK_WEBHOOK_URL"], "http://nym6.lykoi-qilin.ts.net:8000/webhooks/paypal")
        self.assertEqual(v["CJ_MOCK_WEBHOOK_URL"], "http://nym6.lykoi-qilin.ts.net:8000/webhooks/supply/cj/cj-main")

    def test_ports_follow_env_file(self):
        _, v, _ = call("derive_mocks", MOCK_OUTPUTS, STRIPE_MOCK_HOST_PORT="22111", CJ_MOCK_HOST_PORT="22116", **REMOTE)
        self.assertEqual(v["STRIPE_BASE_URL"], f"http://{VS}:22111")
        self.assertEqual(v["CJ_BASE_URL"], f"http://{VS}:22116/api2.0/v1")

    def test_explicit_values_win(self):
        # secrets 文件切到真实 Stripe、关闭面单改写时不被覆盖
        _, v, _ = call("derive_mocks", MOCK_OUTPUTS, STRIPE_BASE_URL="https://api.stripe.com", EASYPOST_LABEL_FETCH_BASE_URL="", **REMOTE)
        self.assertEqual(v["STRIPE_BASE_URL"], "https://api.stripe.com")
        self.assertEqual(v["EASYPOST_LABEL_FETCH_BASE_URL"], "")

    def test_remote_requires_docker_host_and_callback(self):
        rc, _, err = call("derive_mocks", MOCK_OUTPUTS, MOCKS_HOST=VS, MOCKS_CALLBACK_URL="http://x:8000")
        self.assertEqual(rc, 2)
        self.assertIn("MOCKS_DOCKER_HOST", err)
        rc, _, err = call("derive_mocks", MOCK_OUTPUTS, MOCKS_HOST=VS, MOCKS_DOCKER_HOST="ssh://vs-ts")
        self.assertEqual(rc, 2)
        self.assertIn("MOCKS_CALLBACK_URL", err)

    def test_rejects_bad_host(self):
        rc, _, _ = call("derive_mocks", MOCK_OUTPUTS, **{**REMOTE, "MOCKS_HOST": "vs;rm -rf /"})
        self.assertEqual(rc, 2)


class PruneSwitchedMocksTest(unittest.TestCase):
    """已切到真实测试环境的渠道（基址为 https://）不再构建与启动对应模拟服务；其余模拟服务照旧。"""

    MOCKS = 'BUILT_MOCKS=(easypost-mock paypal-mock claude-mock); ALL_MOCKS=(stripe-mock "${BUILT_MOCKS[@]}"); '
    OUT = 'printf "BUILT=%s\\n" "${BUILT_MOCKS[*]}"; printf "ALL=%s\\n" "${ALL_MOCKS[*]}"'

    def run_prune(self, **env):
        base_env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": os.environ.get("HOME", "/tmp"), **env}
        script = f'set -euo pipefail; . "{LIB}"; {self.MOCKS}prune_switched_mocks; {self.OUT}'
        p = subprocess.run(["bash", "-c", script], env=base_env, capture_output=True, text=True, check=True)
        return dict(line.split("=", 1) for line in p.stdout.splitlines())

    def test_keeps_all_while_pointing_at_mocks(self):
        v = self.run_prune(STRIPE_BASE_URL="http://stripe-mock:12111", PAYPAL_BASE_URL=f"http://{VS}:12113")
        self.assertEqual(v["ALL"], "stripe-mock easypost-mock paypal-mock claude-mock")
        self.assertEqual(v["BUILT"], "easypost-mock paypal-mock claude-mock")

    def test_drops_switched_channels(self):
        v = self.run_prune(STRIPE_BASE_URL="https://api.stripe.com", EASYPOST_BASE_URL="https://api.easypost.com",
                           PAYPAL_BASE_URL="https://api-m.sandbox.paypal.com")
        self.assertEqual(v["ALL"], "claude-mock")
        self.assertEqual(v["BUILT"], "claude-mock")

    def test_all_pruned_under_nounset(self):
        # 部署脚本 set -u、vs 与本机都是 bash 3.2：全部去掉后数组为空也不能报错
        script = (f'set -euo pipefail; . "{LIB}"; BUILT_MOCKS=(paypal-mock); ALL_MOCKS=(stripe-mock paypal-mock); '
                  'prune_switched_mocks; echo "n=${#ALL_MOCKS[@]}"')
        env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "STRIPE_BASE_URL": "https://api.stripe.com",
               "PAYPAL_BASE_URL": "https://api-m.sandbox.paypal.com"}
        p = subprocess.run(["/bin/bash", "-c", script], env=env, capture_output=True, text=True, check=False)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("n=0", p.stdout)

    def test_drops_only_the_switched_one(self):
        v = self.run_prune(PAYPAL_BASE_URL="https://api-m.sandbox.paypal.com")
        self.assertEqual(v["ALL"], "stripe-mock easypost-mock claude-mock")


class DerivePublicHostTest(unittest.TestCase):
    STAGING = {"BUYER_PORT": "9000", "ADMIN_PORT": "9001", "MINIO_HOST_PORT": "19100", "POSTHOG_MOCK_HOST_PORT": "22115"}

    def test_unset_derives_nothing(self):
        rc, v, _ = call("derive_public_host", PUBLIC_OUTPUTS, **self.STAGING)
        self.assertEqual(rc, 0)
        for k in PUBLIC_OUTPUTS:
            self.assertEqual(v[k], "<unset>", k)

    def test_host_replaces_localhost_and_opens_ports(self):
        rc, v, err = call("derive_public_host", PUBLIC_OUTPUTS, SHOP_PUBLIC_HOST=VS, **self.STAGING)
        self.assertEqual(rc, 0, err)
        self.assertEqual(v["PUBLIC_BUYER_URL"], f"http://{VS}:9000")
        self.assertEqual(v["PUBLIC_ADMIN_URL"], f"http://{VS}:9001")
        self.assertEqual(v["S3_PUBLIC_ENDPOINT"], f"http://{VS}:19100")
        self.assertEqual(v["CSP_IMG_SRC"], f"http://{VS}:19100")
        self.assertEqual(v["CSP_CONNECT_SRC"], f"http://{VS}:19100")
        self.assertEqual(v["MOCKS_PUBLIC_HOST"], VS)
        self.assertEqual(v["POSTHOG_BROWSER_HOST"], f"http://{VS}:22115")
        for k in ("MINIO_BIND_ADDR", "MOCKS_BIND_ADDR", "MAILPIT_BIND_ADDR"):
            self.assertEqual(v[k], "0.0.0.0", k)

    def test_domain_mode_wins(self):
        _, v, _ = call("derive_public_host", PUBLIC_OUTPUTS, SHOP_PUBLIC_HOST=VS, GATEWAY_DOMAINS="1", **self.STAGING)
        self.assertEqual(v["PUBLIC_BUYER_URL"], "<unset>")

    def test_explicit_values_win(self):
        _, v, _ = call("derive_public_host", PUBLIC_OUTPUTS, SHOP_PUBLIC_HOST=VS, PUBLIC_BUYER_URL="http://x:1", **self.STAGING)
        self.assertEqual(v["PUBLIC_BUYER_URL"], "http://x:1")


class LocalOverridesTest(unittest.TestCase):
    def test_reads_env_local_file_when_present(self):
        with tempfile.TemporaryDirectory() as d:
            rc, v, _ = call("load_local_overrides dev", ["MOCKS_HOST"], SECRETS_DIR=d, MOCKS_HOST=VS)
            self.assertEqual((rc, v["MOCKS_HOST"]), (0, VS))
            Path(d, "dev.local.env").write_text("MOCKS_HOST=local\n")
            rc, v, _ = call("load_local_overrides dev", ["MOCKS_HOST"], SECRETS_DIR=d, MOCKS_HOST=VS)
            self.assertEqual((rc, v["MOCKS_HOST"]), (0, "local"))


class ComposeMocksProfileTest(unittest.TestCase):
    MOCKS = ["stripe-mock", "easypost-mock", "paypal-mock", "claude-mock", "posthog-mock", "trend-mock", "cj-mock",
             "ayrshare-mock", "zernio-mock"]

    def test_mocks_have_profile_and_optional_dependency(self):
        compose = (ROOT / "compose.yaml").read_text()
        for m in self.MOCKS:
            # 另带与服务同名的 profile：部署脚本按服务启用，已切到真实测试环境的模拟服务不启用（prune_switched_mocks）
            self.assertIn(f"\n  {m}:\n    restart: unless-stopped\n    profiles: [mocks, {m}]\n", compose, m)
            self.assertIn(f"    {m}:\n      condition: service_started\n      required: false\n", compose, m)
        self.assertEqual(compose.count('ports: ["${MOCKS_BIND_ADDR:-127.0.0.1}:'), len(self.MOCKS) + len(self.CN_MOCKS))

    # 中国站的模拟服务（cn-#50）：profile cn-mocks，只在中国站部署（env 文件 SHOP_SITE=cn）启动，美国站的 --profile mocks 不带它们
    CN_MOCKS = ["aliyun-sms-mock", "kdniao-mock", "wechatpay-mock", "alipay-mock", "nuonuo-mock"]

    def test_deploy_enables_mocks_per_service(self):
        # 本项目内起模拟服务时按服务启用 profile，不整组启用 --profile mocks（否则 depends_on 会把已跳过的模拟服务拉起）
        deploy = (ROOT / "scripts" / "deploy-dev-local.sh").read_text()
        self.assertNotIn('PROFILES+=(--profile "$MOCK_PROFILE")', deploy)
        self.assertIn('PROFILES+=(--profile "$m")', deploy)
        self.assertLess(deploy.index("prune_switched_mocks\n"), deploy.index('PROFILES+=(--profile "$m")'))

    def test_cn_mocks_have_their_own_profile(self):
        compose = (ROOT / "compose.yaml").read_text()
        for m in self.CN_MOCKS:
            self.assertIn(f"\n  {m}:\n    restart: unless-stopped\n    profiles: [cn-mocks, {m}]\n", compose, m)

    def test_callbacks_and_public_pages_configurable(self):
        compose = (ROOT / "compose.yaml").read_text()
        self.assertIn("EASYPOST_MOCK_WEBHOOK_URL: ${EASYPOST_MOCK_WEBHOOK_URL:-http://gateway:8000/webhooks/logistics/easypost}", compose)
        self.assertIn("PAYPAL_MOCK_WEBHOOK_URL: ${PAYPAL_MOCK_WEBHOOK_URL:-http://gateway:8000/webhooks/paypal}", compose)
        self.assertIn("PAYPAL_MOCK_PUBLIC_BASE_URL: http://${MOCKS_PUBLIC_HOST:-localhost}:", compose)
        self.assertIn("EASYPOST_MOCK_PUBLIC_BASE_URL: http://${MOCKS_PUBLIC_HOST:-localhost}:", compose)


if __name__ == "__main__":
    unittest.main()
