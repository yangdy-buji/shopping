"""scripts/lib/deploy-common.sh derive_domains 的单元测试（域名配置化，docs/runbook/domains.md）。

用 bash 读取公共函数、调用 derive_domains 后打印推导结果，逐项断言。运行：python3 -m unittest scripts/test_deploy_domains.py
"""

import os
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"
OUTPUTS = [
    "GATEWAY_DOMAINS", "GATEWAY_TLS", "COMPOSE_FILE", "SHOP_PUBLIC_PORT_SUFFIX",
    "SHOP_HOST_WWW", "SHOP_HOST_APEX", "SHOP_HOST_ADMIN", "SHOP_HOST_SELLER", "SHOP_HOST_OPEN", "SHOP_HOST_HOOKS",
    "SHOP_HOST_STATIC", "SHOP_HOST_MEDIA", "SHOP_HOST_OPS", "SHOP_HOST_GO", "SHOP_HOST_B2B_API",
    "PUBLIC_BUYER_URL", "PUBLIC_ADMIN_URL", "PUBLIC_SELLER_URL", "PUBLIC_OPEN_URL", "PUBLIC_HOOKS_URL", "PUBLIC_GO_URL",
    "S3_PUBLIC_BASE_URL", "S3_PUBLIC_ENDPOINT", "GRAFANA_ROOT_URL", "MAIL_FROM", "CSP_IMG_SRC", "CSP_CONNECT_SRC",
    "IMAGE_VARIANT_BASES",
]


def derive(**env):
    """在干净环境里调用 derive_domains，返回 (退出码, 推导结果, stderr)。"""
    base_env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": os.environ.get("HOME", "/tmp")}
    base_env.update({k: v for k, v in env.items() if v is not None})
    script = f'. "{LIB}"; derive_domains; rc=$?; ' + "".join(
        f'printf "%s=%s\\n" {k} "${{{k}-<unset>}}"; ' for k in OUTPUTS
    ) + "exit $rc"
    p = subprocess.run(["bash", "-c", script], env=base_env, capture_output=True, text=True, check=False)
    values = dict(line.split("=", 1) for line in p.stdout.splitlines() if "=" in line)
    return p.returncode, values, p.stderr


class DeriveDomainsTest(unittest.TestCase):
    def test_disabled_by_default_keeps_localhost_mode(self):
        rc, v, _ = derive()
        self.assertEqual(rc, 0)
        self.assertEqual(v["GATEWAY_DOMAINS"], "0")
        self.assertEqual(v["GATEWAY_TLS"], "0")
        # 什么都不推导：compose 缺省值（localhost 端口）生效
        for k in ("PUBLIC_BUYER_URL", "S3_PUBLIC_ENDPOINT", "MAIL_FROM", "SHOP_HOST_WWW", "SHOP_HOST_GO", "PUBLIC_GO_URL", "COMPOSE_FILE", "SHOP_HOST_B2B_API"):
            self.assertEqual(v[k], "<unset>", k)

    def test_prod_defaults(self):
        rc, v, _ = derive(SHOP_DOMAIN_MODE="1", COMPOSE_FILE="compose.yaml:deploy/compose.prod.yaml", GATEWAY_TLS_DIR="/etc/shop/tls")
        self.assertEqual(rc, 0)
        self.assertEqual(v["SHOP_HOST_WWW"], "www.vsmall.cc")
        self.assertEqual(v["SHOP_HOST_APEX"], "vsmall.cc")
        self.assertEqual(v["SHOP_HOST_OPS"], "ops.vsmall.cc")
        self.assertEqual(v["PUBLIC_BUYER_URL"], "https://www.vsmall.cc")
        self.assertEqual(v["PUBLIC_ADMIN_URL"], "https://admin.vsmall.cc")
        self.assertEqual(v["PUBLIC_SELLER_URL"], "https://seller.vsmall.cc")
        self.assertEqual(v["PUBLIC_OPEN_URL"], "https://open.vsmall.cc")
        self.assertEqual(v["PUBLIC_HOOKS_URL"], "https://hooks.vsmall.cc")
        # 短链站点（平台 SPI C1）
        self.assertEqual(v["SHOP_HOST_GO"], "go.vsmall.cc")
        self.assertEqual(v["PUBLIC_GO_URL"], "https://go.vsmall.cc")
        # B2B 官网接口主机（设计 22）
        self.assertEqual(v["SHOP_HOST_B2B_API"], "b2b-api.vsmall.cc")
        self.assertEqual(v["S3_PUBLIC_BASE_URL"], "https://static.vsmall.cc")
        # 小图地址前缀缺省跟随公开图片地址（cn-#135）
        self.assertEqual(v["IMAGE_VARIANT_BASES"], "https://static.vsmall.cc")
        self.assertEqual(v["S3_PUBLIC_ENDPOINT"], "https://media.vsmall.cc")
        self.assertEqual(v["GRAFANA_ROOT_URL"], "https://ops.vsmall.cc")
        self.assertEqual(v["MAIL_FROM"], "VoyageSeek <system@vsmall.cc>")
        self.assertEqual(v["CSP_IMG_SRC"], "https://static.vsmall.cc")
        self.assertEqual(v["CSP_CONNECT_SRC"], "https://media.vsmall.cc")
        self.assertEqual(v["GATEWAY_DOMAINS"], "1")
        self.assertEqual(v["GATEWAY_TLS"], "1")
        self.assertEqual(v["COMPOSE_FILE"], "compose.yaml:deploy/compose.prod.yaml:deploy/compose.domains.yaml")

    def test_staging_subdomain_and_port(self):
        rc, v, _ = derive(SHOP_DOMAIN_MODE="1", SHOP_BASE_DOMAIN="example.com", SHOP_ENV_SUBDOMAIN="staging", SHOP_PUBLIC_PORT="9443")
        self.assertEqual(rc, 0)
        self.assertEqual(v["SHOP_HOST_WWW"], "www.staging.example.com")
        self.assertEqual(v["SHOP_HOST_APEX"], "staging.example.com")
        self.assertEqual(v["PUBLIC_BUYER_URL"], "https://www.staging.example.com:9443")
        self.assertEqual(v["SHOP_HOST_GO"], "go.staging.example.com")
        self.assertEqual(v["SHOP_HOST_B2B_API"], "b2b-api.staging.example.com")
        self.assertEqual(v["PUBLIC_GO_URL"], "https://go.staging.example.com:9443")
        self.assertEqual(v["SHOP_PUBLIC_PORT_SUFFIX"], ":9443")
        # 发信域不带环境子域
        self.assertEqual(v["MAIL_FROM"], "VoyageSeek <system@example.com>")
        self.assertEqual(v["GATEWAY_TLS"], "0")
        self.assertEqual(v["COMPOSE_FILE"], "compose.yaml:deploy/compose.domains.yaml")

    def test_default_ports_are_omitted(self):
        _, v, _ = derive(SHOP_DOMAIN_MODE="1", SHOP_PUBLIC_PORT="443")
        self.assertEqual(v["SHOP_PUBLIC_PORT_SUFFIX"], "")
        _, v, _ = derive(SHOP_DOMAIN_MODE="1", SHOP_PUBLIC_SCHEME="http", SHOP_PUBLIC_PORT="80")
        self.assertEqual(v["PUBLIC_BUYER_URL"], "http://www.vsmall.cc")
        _, v, _ = derive(SHOP_DOMAIN_MODE="1", SHOP_PUBLIC_SCHEME="http", SHOP_PUBLIC_PORT="443")
        self.assertEqual(v["PUBLIC_BUYER_URL"], "http://www.vsmall.cc:443")

    def test_overrides_win(self):
        _, v, _ = derive(
            SHOP_DOMAIN_MODE="1", SHOP_HOST_ADMIN="console.example.org", PUBLIC_BUYER_URL="https://shop.example.org", SHOP_HOST_GO="l.example.org",
            MAIL_FROM="Shop <noreply@example.org>", S3_PUBLIC_BASE_URL="https://cdn.example.org",
        )
        self.assertEqual(v["SHOP_HOST_ADMIN"], "console.example.org")
        self.assertEqual(v["PUBLIC_ADMIN_URL"], "https://console.example.org")
        self.assertEqual(v["PUBLIC_BUYER_URL"], "https://shop.example.org")
        self.assertEqual(v["MAIL_FROM"], "Shop <noreply@example.org>")
        self.assertEqual(v["CSP_IMG_SRC"], "https://cdn.example.org")
        self.assertEqual(v["PUBLIC_GO_URL"], "https://l.example.org")

    def test_b2b_api_host_can_be_overridden(self):
        _, v, _ = derive(SHOP_DOMAIN_MODE="1", SHOP_HOST_B2B_API="api.example.org")
        self.assertEqual(v["SHOP_HOST_B2B_API"], "api.example.org")

    def test_compose_file_not_appended_twice(self):
        _, v, _ = derive(SHOP_DOMAIN_MODE="1", COMPOSE_FILE="compose.yaml:deploy/compose.domains.yaml")
        self.assertEqual(v["COMPOSE_FILE"], "compose.yaml:deploy/compose.domains.yaml")

    def test_invalid_values_are_rejected(self):
        for env in (
            {"SHOP_BASE_DOMAIN": "Example.COM"},
            {"SHOP_BASE_DOMAIN": "localhost"},
            {"SHOP_BASE_DOMAIN": "a.com;rm"},
            {"SHOP_ENV_SUBDOMAIN": "stg.x"},
            {"SHOP_PUBLIC_SCHEME": "ftp"},
        ):
            rc, _, err = derive(SHOP_DOMAIN_MODE="1", **env)
            self.assertEqual(rc, 2, env)
            self.assertTrue(err.strip(), env)

    def test_trailing_dot_is_trimmed(self):
        _, v, _ = derive(SHOP_DOMAIN_MODE="1", SHOP_BASE_DOMAIN="example.com.")
        self.assertEqual(v["SHOP_HOST_WWW"], "www.example.com")


if __name__ == "__main__":
    unittest.main()
