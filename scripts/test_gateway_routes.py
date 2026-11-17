# -*- coding: utf-8 -*-
"""网关路由的静态回归（不需要 Docker）：真实执行 deploy/docker/nginx/render-gateway.sh 渲染配置，断言 /mcp 的路由。

scripts/ops/gateway-domain-check.sh 用回显容器验证同样的路由，但需要 Docker 与证书，不在 script-tests 门禁内；这里守住最容易回归的部分：
/mcp 只在 open 主机与旧端口 8000 转发到后端且走开放接口限流区，www、admin、hooks 不转发（变更 iteration-5 #60、#187）。
运行：python3 -m unittest scripts/test_gateway_routes.py
"""

import os
import re
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
NGINX = ROOT / "deploy" / "docker" / "nginx"
HOSTS = {
    "SHOP_HOST_WWW": "www.a.test",
    "SHOP_HOST_APEX": "a.test",
    "SHOP_HOST_ADMIN": "admin.a.test",
    "SHOP_HOST_OPEN": "open.a.test",
    "SHOP_HOST_HOOKS": "hooks.a.test",
    "SHOP_HOST_STATIC": "static.a.test",
    "SHOP_HOST_MEDIA": "media.a.test",
    "SHOP_HOST_OPS": "ops.a.test",
    "SHOP_HOST_GO": "go.a.test",
}
# 没有 gettext 的环境（CI 精简镜像）用这个最小替身：只替换参数里列出的 ${VAR}，与 envsubst 的 SHELL-FORMAT 语义一致
ENVSUBST_SHIM = """#!/usr/bin/env python3
import os, re, sys
names = set(re.findall(r"\\$\\{(\\w+)\\}", sys.argv[1]))
sys.stdout.write(re.sub(r"\\$\\{(\\w+)\\}", lambda m: os.environ.get(m.group(1), "") if m.group(1) in names else m.group(0), sys.stdin.read()))
"""


def render(legacy="1", domains="1", **extra):
    """渲染网关配置，返回配置文本（extra：额外的环境变量，如限流参数）。"""
    with tempfile.TemporaryDirectory() as tmp:
        shim_dir = Path(tmp) / "bin"
        shim_dir.mkdir()
        shim = shim_dir / "envsubst"
        shim.write_text(ENVSUBST_SHIM, encoding="utf-8")
        shim.chmod(shim.stat().st_mode | stat.S_IXUSR)
        out = Path(tmp) / "default.conf"
        env = {
            "PATH": f"{shim_dir}{os.pathsep}{os.environ.get('PATH', '/usr/bin:/bin')}",
            "GATEWAY_TEMPLATE_DIR": str(NGINX / "templates"),
            "GATEWAY_OUTPUT": str(out),
            "GATEWAY_LEGACY_PORTS": legacy,
            "GATEWAY_DOMAINS": domains,
            "GATEWAY_TLS": "0",
            **HOSTS,
            **extra,
        }
        subprocess.run(["sh", str(NGINX / "render-gateway.sh")], env=env, check=True, capture_output=True, text=True)
        return out.read_text(encoding="utf-8")


def server_blocks(conf):
    """按花括号配对切出顶层 server { … } 块。"""
    blocks = []
    for m in re.finditer(r"^server\s*\{", conf, re.M):
        depth, i = 0, m.start()
        while True:
            if conf[i] == "{":
                depth += 1
            elif conf[i] == "}":
                depth -= 1
                if depth == 0:
                    break
            i += 1
        blocks.append(conf[m.start() : i + 1])
    return blocks


def block_for(conf, marker):
    found = [b for b in server_blocks(conf) if re.search(marker, b)]
    assert len(found) == 1, f"{marker} 命中 {len(found)} 个 server 块"
    return found[0]


MCP_LOCATION = re.compile(r"location = /mcp\s*\{([^}]*)\}")


class McpRouteTest(unittest.TestCase):
    def setUp(self):
        self.conf = render()

    def assert_forwarded_with_limit(self, block):
        m = MCP_LOCATION.search(block)
        self.assertIsNotNone(m, "缺少 location = /mcp")
        self.assertIn("limit_req zone=shop_open", m.group(1), "/mcp 须走开放接口限流区")
        self.assertIn("proxy_pass http://$web", m.group(1))

    def test_open_host_forwards_mcp_to_backend_with_rate_limit(self):
        self.assert_forwarded_with_limit(block_for(self.conf, r"server_name open\.a\.test;"))

    def test_legacy_buyer_port_forwards_mcp_with_rate_limit(self):
        self.assert_forwarded_with_limit(block_for(self.conf, r"listen 8000;"))

    def test_other_hosts_do_not_expose_mcp(self):
        for host in ("www", "admin", "hooks", "static", "media", "ops"):
            block = block_for(self.conf, rf"server_name {host}\.a\.test;")
            self.assertIsNone(MCP_LOCATION.search(block), f"{host} 不应转发 /mcp")

    def test_legacy_admin_port_does_not_expose_mcp(self):
        self.assertIsNone(MCP_LOCATION.search(block_for(self.conf, r"listen 8001;")))

    def test_prod_shape_keeps_open_route_without_legacy_ports(self):
        conf = render(legacy="0")
        self.assertNotIn("listen 8000;", conf)
        self.assert_forwarded_with_limit(block_for(conf, r"server_name open\.a\.test;"))


class GoShortLinkSiteTest(unittest.TestCase):
    """短链站点 go.{base}（平台 SPI C1）：只放行短码与 /bio，短码改写到后端 /go/{短码} 并按 IP 限流，不转发 / 不写 Cookie。"""

    def setUp(self):
        self.conf = render()
        self.go = block_for(self.conf, r"server_name go\.a\.test;")

    def test_short_code_rewritten_to_backend_with_rate_limit_and_no_cookie(self):
        m = re.search(r'location ~ "\^/\(\[A-Za-z0-9\]\{4,10\}\)\$" \{(.*?)\n    \}', self.go, re.S)
        self.assertIsNotNone(m, "缺少短码 location")
        body = m.group(1)
        self.assertIn("limit_req zone=shop_go burst=20 nodelay;", body)
        self.assertIn("proxy_pass http://$web/go/$1$is_args$args;", body)
        self.assertIn('proxy_set_header Cookie "";', body)
        self.assertIn("proxy_hide_header Set-Cookie;", body)

    def test_only_bio_and_its_assets_go_to_buyer_web_and_rest_is_404(self):
        to_buyer = re.findall(r"location (= /bio|/bio/|/_next/static/|= /_next/image)\s+\{[^\n]*proxy_pass http://\$buyer_web;", self.go)
        self.assertEqual(sorted(to_buyer), sorted(["= /bio", "/bio/", "/_next/static/", "= /_next/image"]))
        self.assertRegex(self.go, r"location /\s+\{ return 404; \}")
        self.assertNotIn("/api/", self.go)
        self.assertNotIn("/webhooks/", self.go)

    def test_go_zone_and_legacy_path(self):
        self.assertIn("limit_req_zone $binary_remote_addr zone=shop_go:10m rate=10r/s;", self.conf)
        legacy = block_for(self.conf, r"listen 8000;")
        self.assertRegex(legacy, r"location /go/\s+\{ limit_req zone=shop_go burst=20 nodelay; proxy_pass http://\$web;")

    def test_go_rate_is_configurable(self):
        conf = render(GATEWAY_GO_RATE="1r/m", GATEWAY_GO_BURST="1")
        self.assertIn("zone=shop_go:10m rate=1r/m;", conf)
        self.assertIn("limit_req zone=shop_go burst=1 nodelay;", block_for(conf, r"server_name go\.a\.test;"))

    def test_invalid_go_rate_or_missing_host_is_rejected(self):
        for extra in ({"GATEWAY_GO_RATE": "10r/s;include /etc/passwd"}, {"GATEWAY_GO_BURST": "x"}, {"SHOP_HOST_GO": ""}, {"SHOP_HOST_GO": "www.a.test"}):
            with self.subTest(extra=extra), self.assertRaises(subprocess.CalledProcessError):
                render(**extra)


if __name__ == "__main__":
    unittest.main()
