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
    "SHOP_HOST_SELLER": "seller.a.test",
    "SHOP_HOST_OPEN": "open.a.test",
    "SHOP_HOST_HOOKS": "hooks.a.test",
    "SHOP_HOST_STATIC": "static.a.test",
    "SHOP_HOST_MEDIA": "media.a.test",
    "SHOP_HOST_OPS": "ops.a.test",
    "SHOP_HOST_GO": "go.a.test",
    "SHOP_HOST_B2B_API": "b2b-api.a.test",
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
        for host in ("www", "admin", "seller", "hooks", "static", "media", "ops"):
            block = block_for(self.conf, rf"server_name {host}\.a\.test;")
            self.assertIsNone(MCP_LOCATION.search(block), f"{host} 不应转发 /mcp")

    def test_legacy_admin_port_does_not_expose_mcp(self):
        self.assertIsNone(MCP_LOCATION.search(block_for(self.conf, r"listen 8001;")))

    def test_prod_shape_keeps_open_route_without_legacy_ports(self):
        conf = render(legacy="0")
        self.assertNotIn("listen 8000;", conf)
        self.assert_forwarded_with_limit(block_for(conf, r"server_name open\.a\.test;"))


class SellerConsoleRouteTest(unittest.TestCase):
    """商家后台（#1066）：只放 /api/seller 与静态文件，静态文件在 admin-web 镜像的 8081；其他主机不放 /api/seller。"""

    def setUp(self):
        self.conf = render()

    def test_seller_host_and_legacy_port_only_forward_seller_api(self):
        for marker in (r"server_name seller\.a\.test;", r"listen 8003;"):
            block = block_for(self.conf, marker)
            self.assertIn("location /api/seller/ { proxy_pass http://$web;", block)
            self.assertRegex(block, r"location /api/ +\{ return 404; \}")
            self.assertIn("admin-web$shop_sfx:8081", block)
            self.assertIn("path-guard.inc", block)
            for other in ("/api/admin/", "/api/buyer/", "/api/b2b/"):
                self.assertNotIn(other, block)

    def test_other_hosts_do_not_forward_seller_api(self):
        for marker in (r"server_name www\.a\.test;", r"server_name admin\.a\.test;", r"server_name open\.a\.test;", r"listen 8000;", r"listen 8001;"):
            self.assertNotIn("/api/seller", block_for(self.conf, marker))

    def test_image_serves_seller_console_on_undeclared_port(self):
        dockerfile = (ROOT / "frontend/admin-web/Dockerfile").read_text(encoding="utf-8")
        self.assertIn("listen 8081;", (ROOT / "frontend/seller-web/nginx.conf").read_text(encoding="utf-8"))
        # 声明 8081 会让 frontend_port 把它当成管理后台端口
        self.assertNotRegex(dockerfile, r"(?m)^EXPOSE.*8081")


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


class FloodBucketsTest(unittest.TestCase):
    """防洪两个桶（平台 SPI C2）：浏览桶与交易桶为全站合计（常量键），买家站与旧端口 8000 都生效，超限 JSON / 静态页 429。"""

    BROWSE_API = "location ~ ^/api/buyer/v1/(catalog|product-families|offers|site|promotions)(/|$) { limit_req zone=shop_browse burst=200 nodelay; error_page 429 = @shop_busy_json;"
    TRADE_API = "location ~ ^/api/buyer/v1/(cart|purchase-limits|checkout|orders|payment-methods)(/|$) { limit_req zone=shop_trade burst=400 nodelay; error_page 429 = @shop_busy_json;"
    BROWSE_PAGES = "location ~ ^/(p/|c/|search(/|$))   { limit_req zone=shop_browse burst=200 nodelay; error_page 429 = @shop_busy_page;"
    TRADE_PAGES = "location ~ ^/(cart|checkout|pay|orders)(/|$) { limit_req zone=shop_trade burst=400 nodelay; error_page 429 = @shop_busy_page;"

    def setUp(self):
        self.conf = render()

    def test_zones_are_site_wide_with_trade_above_browse_by_default(self):
        self.assertRegex(self.conf, r"map \$host \$shop_flood_key \{\s*default site;\s*\}")
        self.assertIn("limit_req_zone $shop_flood_key zone=shop_browse:1m rate=100r/s;", self.conf)
        self.assertIn("limit_req_zone $shop_flood_key zone=shop_trade:1m rate=200r/s;", self.conf)

    def test_buyer_site_and_legacy_port_have_both_buckets_and_busy_responses(self):
        for marker in (r"server_name www\.a\.test;", r"listen 8000;"):
            block = block_for(self.conf, marker)
            for loc in (self.BROWSE_API, self.TRADE_API, self.BROWSE_PAGES, self.TRADE_PAGES):
                self.assertIn(loc, block, marker)
            self.assertIn("location = /                      { limit_req zone=shop_browse", block)
            self.assertIn("location @shop_busy_json {", block)
            self.assertIn('"code":"COMMON_RATE_LIMITED"', block)
            self.assertIn("location @shop_busy_page {", block)
            self.assertIn("add_header Retry-After 10 always;", block)
            self.assertIsNone(re.search(r"^\s*proxy_intercept_errors", block, re.M), "不得拦截后端自己的 429")

    def test_other_hosts_have_no_flood_buckets(self):
        for marker in (r"server_name admin\.a\.test;", r"server_name open\.a\.test;", r"server_name go\.a\.test;", r"listen 8001;"):
            block = block_for(self.conf, marker)
            self.assertNotIn("shop_browse", block, marker)
            self.assertNotIn("shop_trade", block, marker)

    def test_thresholds_are_configurable(self):
        conf = render(GATEWAY_BROWSE_RATE="1r/m", GATEWAY_BROWSE_BURST="1", GATEWAY_TRADE_RATE="6000r/m", GATEWAY_TRADE_BURST="9",
                      GATEWAY_BUSY_RETRY_AFTER="30")
        self.assertIn("zone=shop_browse:1m rate=1r/m;", conf)
        self.assertIn("zone=shop_trade:1m rate=6000r/m;", conf)
        www = block_for(conf, r"server_name www\.a\.test;")
        self.assertIn("limit_req zone=shop_browse burst=1 nodelay;", www)
        self.assertIn("limit_req zone=shop_trade burst=9 nodelay;", www)
        self.assertIn("add_header Retry-After 30 always;", www)
        self.assertIn('content="30"', www)

    def test_invalid_thresholds_are_rejected(self):
        for extra in ({"GATEWAY_BROWSE_RATE": "1r/s;include /etc/passwd"}, {"GATEWAY_TRADE_RATE": "fast"}, {"GATEWAY_BROWSE_BURST": "-1"},
                      {"GATEWAY_TRADE_BURST": "1234567"}, {"GATEWAY_BUSY_RETRY_AFTER": "0"}, {"GATEWAY_BUSY_RETRY_AFTER": "3601"}):
            with self.subTest(extra=extra), self.assertRaises(subprocess.CalledProcessError):
                render(**extra)


def location_lines(block, pattern):
    """块内匹配 pattern 的 location 行（单行写法）。"""
    return [l.strip() for l in block.splitlines() if re.search(pattern, l)]


class B2bApiHostTest(unittest.TestCase):
    """b2b-api 主机（设计 22 §10）：只放 /api/b2b/，其余 404；聊天事件流关闭缓冲；边缘头只在本主机透传。"""

    SSE = r"location ~ \^/api/b2b/v1/chat/sessions"

    def setUp(self):
        self.conf = render()
        self.b2b = block_for(self.conf, r"server_name b2b-api\.a\.test;")

    def test_only_api_b2b_is_forwarded_and_the_rest_is_404(self):
        self.assertRegex(self.b2b, r"location /api/b2b/ \{ proxy_pass http://\$web; include /etc/nginx/conf.d/proxy.inc; \}")
        self.assertRegex(self.b2b, r"location /\s+\{ return 404; \}")
        self.assertRegex(self.b2b, r"location = /healthz \{ include /etc/nginx/conf.d/edge-clean.inc; proxy_pass http://\$web_mgmt/actuator/health/readiness; \}")
        for forbidden in ("/api/buyer", "/api/admin", "/open/", "/webhooks", "/mcp", "buyer_web", "admin_web"):
            self.assertNotIn(forbidden, self.b2b)

    def test_body_limit_12m_and_security_headers(self):
        self.assertIn("client_max_body_size 12m;", self.b2b)
        self.assertIn("Strict-Transport-Security", self.b2b)

    def test_chat_events_location_is_regex_unbuffered_and_inherits_proxy_inc(self):
        (line,) = location_lines(self.b2b, self.SSE)
        self.assertIn(r"^/api/b2b/v1/chat/sessions/[^/]+/events$", line)
        self.assertIn("proxy_buffering off;", line)
        self.assertIn("proxy_read_timeout 900s;", line)
        self.assertIn("include /etc/nginx/conf.d/proxy.inc;", line)
        # 正则 location 在前缀 location /api/b2b/ 之前出现，且只有这一处 900s
        self.assertLess(self.b2b.index("chat/sessions"), self.b2b.index("location /api/b2b/ "))

    def test_admin_chat_events_are_unbuffered_on_admin_host_and_legacy_admin_port(self):
        pattern = r"location ~ \^/api/admin/v1/chat/sessions"
        for marker in (r"server_name admin\.a\.test;", r"listen 8001;"):
            (line,) = location_lines(block_for(self.conf, marker), pattern)
            self.assertIn(r"^/api/admin/v1/chat/sessions/[^/]+/events$", line)
            self.assertIn("proxy_buffering off;", line)
            self.assertIn("proxy_read_timeout 900s;", line)
            self.assertIn("include /etc/nginx/conf.d/proxy.inc;", line)

    def test_read_timeout_is_not_duplicated_inside_one_location(self):
        # nginx 同一 location 内重复 proxy_read_timeout 会报错：proxy.inc 不能再写这条
        code = [l for l in (NGINX / "proxy.inc").read_text().splitlines() if not l.lstrip().startswith("#")]
        self.assertFalse([l for l in code if "proxy_read_timeout" in l], "proxy.inc 不得设置 proxy_read_timeout")
        for m in re.finditer(r"location [^{]*\{[^}]*\}", self.conf):
            self.assertLessEqual(m.group(0).count("proxy_read_timeout"), 1, m.group(0))

    def test_other_hosts_and_legacy_ports_do_not_expose_api_b2b(self):
        for marker in (r"server_name www\.a\.test;", r"server_name admin\.a\.test;", r"server_name open\.a\.test;",
                       r"server_name hooks\.a\.test;", r"server_name go\.a\.test;", r"server_name static\.a\.test;",
                       r"server_name media\.a\.test;"):
            block = block_for(self.conf, marker)
            self.assertNotRegex(block, r"proxy_pass[^;]*;[^\n]*api/b2b|location[^\n]*api/b2b[^\n]*proxy_pass", marker)
        # 前缀 /api/ 一律 404（www、admin），其余主机根路径 404
        for marker in (r"server_name www\.a\.test;", r"server_name admin\.a\.test;"):
            self.assertRegex(block_for(self.conf, marker), r"location /api/\s+\{ return 404; \}")
        for marker in (r"listen 8000;", r"listen 8001;"):
            self.assertRegex(block_for(self.conf, marker), r"location /api/b2b/ \{ return 404; \}")

    def test_edge_headers_are_passed_only_on_b2b_api_host(self):
        proxy_inc = (NGINX / "proxy.inc").read_text()
        self.assertIn("proxy_set_header X-Edge-Key $shop_edge_key;", proxy_inc)
        self.assertIn("proxy_set_header X-Edge-Client-IP $shop_edge_client_ip;", proxy_inc)
        # 两个 map：默认空，仅 b2b-api 主机取客户端头；按 $server_name，伪造 Host 无效
        self.assertRegex(self.conf, r'map \$server_name \$shop_edge_key \{\s+default "";\s+b2b-api\.a\.test \$http_x_edge_key;\s+\}')
        self.assertRegex(self.conf, r'map \$server_name \$shop_edge_client_ip \{\s+default "";\s+b2b-api\.a\.test \$http_x_edge_client_ip;\s+\}')

    def test_legacy_only_has_empty_edge_maps(self):
        conf = render(domains="0")
        self.assertNotIn("server_name b2b-api", conf)
        self.assertNotIn("b2b-api.a.test", conf)
        self.assertRegex(conf, r'map \$server_name \$shop_edge_key \{\s+default "";\s+\}')

    def test_host_is_required_and_must_be_unique_in_domain_mode(self):
        for extra in ({"SHOP_HOST_B2B_API": ""}, {"SHOP_HOST_B2B_API": "www.a.test"}, {"SHOP_HOST_B2B_API": "B2B.a.test"}):
            with self.assertRaises(subprocess.CalledProcessError, msg=str(extra)):
                render(**extra)

    def test_prod_shape_without_legacy_ports_has_b2b_api(self):
        conf = render(legacy="0")
        self.assertNotIn("listen 8000;", conf)
        block_for(conf, r"server_name b2b-api\.a\.test;")


class PathGuardAndEdgeCleanTest(unittest.TestCase):
    """路径护栏（b2b-api / open / hooks）与不含 proxy.inc 的代理 location 清空边缘头。"""

    GUARD = "include /etc/nginx/conf.d/path-guard.inc;"
    CLEAN = "include /etc/nginx/conf.d/edge-clean.inc;"

    def setUp(self):
        self.conf = render()

    def test_guarded_hosts(self):
        for host in ("b2b-api", "open", "hooks"):
            self.assertIn(self.GUARD, block_for(self.conf, rf"server_name {host}\.a\.test;"), host)
        for host in ("www", "admin", "go", "static", "media", "ops"):
            self.assertNotIn(self.GUARD, block_for(self.conf, rf"server_name {host}\.a\.test;"), host)

    def test_guard_include_only_returns(self):
        body = [l for l in (NGINX / "path-guard.inc").read_text().splitlines() if not l.startswith("#") and l.strip()]
        self.assertEqual(body, ["if ($shop_bad_path) { return 404; }"])

    def test_bad_path_map_regex_semantics(self):
        m = re.search(r'map \$request_uri \$shop_bad_path \{\s+default 0;\s+"~\*(.+)" 1;', self.conf)
        self.assertIsNotNone(m)
        rx = re.compile(m.group(1).replace(r"\x5c", r"\\"), re.I)  # nginx 的 \x5c = 反斜杠，Python 里写 \\
        for bad in ("/api/b2b/..;/admin/x", "/a;b", "/a%3Bb", "/a%3bb", "/a/%2e%2E/b", "/a/%2E/b", "/a//b", "/a\\b", "/a%5cb", "/a%5Cb", "/a/../b",
                    "/a/b;x?ok=1", "//x"):
            self.assertTrue(rx.search(bad), bad)
        for good in ("/api/b2b/v1/config", "/api/b2b/v1/x?next=a//b;c..d", "/open/listing/v1/spec?q=%2e%2e", "/webhooks/stripe?a=b",
                     "/api/b2b/v1/chat/sessions/abc/events", "/.well-known/agent-skills.json", "/llms.txt", "/skills/listing/v1/SKILL.md", "/"):
            self.assertIsNone(rx.search(good), good)

    def test_non_proxy_inc_proxy_locations_clear_edge_headers(self):
        # 凡是 proxy_pass 的 location，要么 include proxy.inc（经 map 处理），要么 include edge-clean.inc，二者不同时出现
        for m in re.finditer(r"location [^{]*\{([^{}]*proxy_pass[^{}]*)\}", self.conf):
            body = m.group(1)
            has_proxy, has_clean = "conf.d/proxy.inc" in body, "edge-clean.inc" in body
            self.assertTrue(has_proxy != has_clean or "@" in body, body)
        clean = [l for l in (NGINX / "edge-clean.inc").read_text().splitlines() if not l.startswith("#") and l.strip()]
        self.assertEqual(clean, ['proxy_set_header X-Edge-Key "";', 'proxy_set_header X-Edge-Client-IP "";',
                                 "proxy_hide_header Strict-Transport-Security;"])

    def test_legacy_ports_healthz_cleaned(self):
        self.assertIn(self.CLEAN, block_for(self.conf, r"listen 8000;"))


def nginx_blocks(conf):
    """按 nginx 语法（引号、注释感知）切出每个 {…} 块，返回 [(块头, 本层语句列表)]；本层语句不含子块里的语句。"""
    out, stack, stmt, i, n = [], [("<root>", [])], "", 0, len(conf)
    while i < n:
        c = conf[i]
        if c in "'\"":
            j = i + 1
            while j < n and conf[j] != c:
                j += 2 if conf[j] == "\\" else 1
            stmt += conf[i : j + 1]
            i = j + 1
            continue
        if c == "#":
            while i < n and conf[i] != "\n":
                i += 1
            continue
        if c == "{":
            stack.append((" ".join(stmt.split()), []))
            stmt = ""
        elif c == "}":
            if stmt.strip():
                stack[-1][1].append(" ".join(stmt.split()))
            stmt = ""
            out.append(stack.pop())
        elif c == ";":
            stack[-1][1].append(" ".join(stmt.split()))
            stmt = ""
        else:
            stmt += c
        i += 1
    return out


class SecurityHeadersTest(unittest.TestCase):
    """安全响应头每个响应只出现一次、值一致（staging 走查 SEC7-1）：HSTS 由网关统一下发（只在 https，旧端口不下发），
    上游带的 HSTS 去掉；nosniff / Referrer-Policy / X-Frame-Options 只在上游没带时补。"""

    VARS = {
        "Strict-Transport-Security": "$shop_hsts",
        "X-Content-Type-Options": "$shop_nosniff",
        "Referrer-Policy": "$shop_referrer_policy",
        "X-Frame-Options": "$shop_frame_options",
    }
    HOSTS = {
        r"server_name www\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options", "Referrer-Policy"),
        r"server_name admin\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options", "X-Frame-Options"),
        r"server_name open\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options"),
        r"server_name b2b-api\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options"),
        r"server_name hooks\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options"),
        r"server_name go\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options", "Referrer-Policy"),
        r"server_name static\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options"),
        r"server_name media\.a\.test": ("Strict-Transport-Security", "X-Content-Type-Options"),
        # 旧端口是 http：server 级不加 HSTS（防洪页的 $shop_hsts 在 http 下为空，不输出）
        r"listen 8000": ("X-Content-Type-Options", "Referrer-Policy"),
        r"listen 8001": ("X-Content-Type-Options", "X-Frame-Options"),
    }

    def setUp(self):
        self.conf = render()
        self.blocks = nginx_blocks(self.conf)

    def server(self, marker):
        # server 块头都叫 server，按本层语句（server_name / listen）区分
        (stmts,) = [st for head, st in self.blocks if head == "server" and any(re.fullmatch(marker, s) for s in st)]
        return stmts

    def test_maps_only_https_gets_hsts_and_fallbacks_apply_when_upstream_has_none(self):
        self.assertRegex(self.conf, r'map \$shop_forwarded_proto \$shop_hsts \{\s*default "";\s*https\s+"max-age=31536000";\s*\}')
        for upstream, var, value in (("x_content_type_options", "shop_nosniff", "nosniff"),
                                     ("referrer_policy", "shop_referrer_policy", "strict-origin-when-cross-origin"),
                                     ("x_frame_options", "shop_frame_options", "DENY")):
            self.assertRegex(self.conf, rf'map \$upstream_http_{upstream} \${var} \{{\s*default "";\s*""\s+{value};\s*\}}')
        self.assertNotRegex(self.conf, r"(?m)^\s*(add_header|map)[^#\n]*includeSubDomains")

    def test_security_headers_use_the_map_variables_only(self):
        for header, var in self.VARS.items():
            for m in re.finditer(rf"add_header {header} (\S+)", self.conf):
                self.assertEqual(m.group(1), var, header)

    def test_upstream_hsts_is_hidden_wherever_the_gateway_proxies(self):
        for inc in ("proxy.inc", "edge-clean.inc"):
            self.assertIn("proxy_hide_header Strict-Transport-Security;", (NGINX / inc).read_text(), inc)
        # location 里另写了 proxy_hide_header（Set-Cookie）时不再继承上一级，所以必须在同一个 location 里 include 两个文件之一
        for head, stmts in self.blocks:
            if any(s.startswith("proxy_pass ") for s in stmts):
                includes = [s for s in stmts if s.startswith("include ")]
                self.assertTrue(any(s.endswith(("conf.d/proxy.inc", "conf.d/edge-clean.inc")) for s in includes), head)

    def test_no_header_is_added_twice_at_one_level(self):
        for head, stmts in self.blocks:
            names = [s.split()[1].lower() for s in stmts if s.startswith("add_header ")]
            self.assertEqual(len(names), len(set(names)), f"{head}: {names}")

    def test_hosts_keep_their_headers_and_legacy_ports_send_no_hsts(self):
        for marker, headers in self.HOSTS.items():
            stmts = self.server(marker)
            added = sorted(s.split()[1] for s in stmts if s.startswith("add_header "))
            self.assertEqual(added, sorted(headers), marker)
            for h in headers:
                self.assertIn(f"add_header {h} {self.VARS[h]} always", stmts, marker)

    def test_prod_shape_without_legacy_ports(self):
        conf = render(legacy="0")
        self.assertNotIn("listen 8000;", conf)
        self.assertIn("add_header Strict-Transport-Security $shop_hsts always;", block_for(conf, r"server_name www\.a\.test;"))



class LegacyMediaTest(unittest.TestCase):
    """旧端口 8000 同时提供对象存储（GATEWAY_LEGACY_MEDIA，cn-#80）。"""

    def test_off_by_default(self):
        self.assertNotIn("location /shop-media/", block_for(render(), r"listen 8000;"))

    def test_buyer_port_serves_bucket_when_enabled(self):
        conf = render(GATEWAY_LEGACY_MEDIA="1")
        buyer = block_for(conf, r"listen 8000;")
        self.assertIn("location ~ ^/shop-media/(product|assets)/", buyer)
        self.assertIn("location /shop-media/", buyer)
        self.assertIn("X-Amz-Signature", buyer)
        self.assertIn("proxy_set_header Host $http_host;", buyer)
        self.assertNotIn("location /shop-media/", block_for(conf, r"listen 8001;"))

    def test_public_media_is_cacheable_but_signed_requests_are_not(self):
        buyer = block_for(render(GATEWAY_LEGACY_MEDIA="1"), r"listen 8000;")
        public, private = re.split(r"location /shop-media/ \{", buyer, maxsplit=1)
        public = public[public.index("location ~ ^/shop-media/(product|assets)/") :]
        self.assertIn("set $shop_media_expires 1d;", public)
        self.assertRegex(public, r"X-Amz-Signature=[^\n]*set \$shop_media_expires off;")
        self.assertIn("expires $shop_media_expires;", public)
        # add_header 会让 server 级的安全响应头失效
        self.assertNotRegex(public, r"(?m)^\s*add_header ")
        self.assertNotIn("expires", private.split("location ", 1)[0])


class ImageVariantTest(unittest.TestCase):
    """小图地址（cn-#135）：只开放固定宽度与公开前缀，失败退回原图。"""

    def location(self, block, prefix=""):
        start = block.index(f"location ~ ^{prefix}/img/(240|480|960|1600)/")
        return block[start : block.index("location @shop_img_original", start)]

    def test_static_host_and_legacy_media_port_serve_variants(self):
        conf = render(GATEWAY_LEGACY_MEDIA="1")
        self.location(block_for(conf, r"server_name static\.a\.test"))
        self.location(block_for(conf, r"listen 8000;"), "/shop-media")
        self.assertEqual(conf.count("location @shop_img_original"), 2)
        self.assertIn("keys_zone=shop_img:", conf)

    def test_legacy_port_without_media_has_no_variants(self):
        self.assertNotIn("/img/(240", block_for(render(), r"listen 8000;"))

    def test_only_public_prefixes_and_fixed_widths(self):
        body = self.location(block_for(render(), r"server_name static\.a\.test"))
        pattern = re.compile(re.search(r"location ~ (\S+) \{", body).group(1))
        self.assertEqual(pattern.match("/img/480/product/2026/12/a.jpg.webp").groups(), ("480", "product/2026/12/a.jpg"))
        for uri in ("/img/500/product/a.jpg.webp", "/img/480/aftersale/a.jpg.webp", "/img/480/product/a.jpg", "/img/480/product/a%20b.jpg.webp", "/img/480/product/a@png.webp"):
            self.assertIsNone(pattern.match(uri), uri)

    def test_widths_match_buyer_web(self):
        source = (ROOT / "frontend/buyer-web/src/lib/image-variant.ts").read_text(encoding="utf-8")
        widths = re.search(r"VARIANT_WIDTHS = \[([\d, ]+)\]", source).group(1).replace(", ", "|")
        self.assertIn(f"/img/({widths})/", render())

    def test_captures_are_saved_before_the_method_check(self):
        # if 里的正则会覆盖 $1、$2：先存再判断，否则取到空的对象键
        body = self.location(block_for(render(), r"server_name static\.a\.test"))
        self.assertLess(body.index("set $shop_img_key $2;"), body.index("if ($request_method"))

    def test_failure_falls_back_to_original_with_short_cache(self):
        block = block_for(render(), r"server_name static\.a\.test")
        self.assertRegex(self.location(block), r"error_page [\d ]*502[\d ]* = @shop_img_original;")
        original = block[block.index("location @shop_img_original") :]
        self.assertIn("expires 1m;", original)
        self.assertNotRegex(self.location(block), r"(?m)^\s*add_header ")


if __name__ == "__main__":
    unittest.main()
