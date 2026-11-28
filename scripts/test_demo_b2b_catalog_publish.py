#!/usr/bin/env python3
"""scripts/demo/b2b/catalog_publish.py 的自测：用假的后台 + 假的站点（内存里模拟快照、自动发布、回滚、封禁）验证
各步的判定与还原、生产地址拒绝、选步参数、凭据不出现在输出与报告里。不连任何真实环境。"""
from __future__ import annotations

import base64
import contextlib
import hashlib
import html
import importlib.util
import io
import json
import pathlib
import re
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

ROOT = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("catalog_publish", ROOT / "demo" / "b2b" / "catalog_publish.py")
cp = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cp)

PASSWORD = "Sup3r-Secret-Pw"
TOTP_SECRET = base64.b32encode(b"1234567890" * 2).decode()
EMAIL = "demo@example.test"
AUTO_DELAY = 0.15
BUILD_TIME = 0.08


class World:
    """后台与站点共用的内存状态：listing、产品、快照、发布记录。"""

    def __init__(self):
        self.lock = threading.RLock()
        self.n = 0
        self.listings: dict[str, dict] = {}
        self.products: dict[str, dict] = {}
        self.runs: list[dict] = []          # 新到旧
        self.snapshots: dict[str, list] = {}
        self.live = None
        self.last_hash = None
        self.rolled_back = False
        self.dirty_at = None
        self.forced = False
        self.pending: dict | None = None    # 构建中的 run
        self.auto_enabled = True
        self.reject_next_publish = 0
        self.fail_puts_after = None         # 第 N 次 PUT listing 之后一律 500
        self.puts = 0
        self.down = False
        self.rollback_hash = None
        self.snapshot_products: dict[str, set] = {}
        self.catalog_broken = False
        self.expire_next = False
        self.logins = 0
        self.login_failures = 0
        self.kb = {"k1": {"id": "k1", "category": "FAQ", "code": "faq-1", "sort": 1,
                          "latest": {"title": {"en": "Terms", "zh": "条款"}, "body": {"en": "Body", "zh": "正文"},
                                     "versionNo": 1, "status": "PUBLISHED"}}}
        self.legacy = {"/legacy": (200, "<html><body><h1>Legacy</h1></body></html>"),
                       "/old-tote": (301, "/product-tote"),
                       "/old-chain": (301, "/old-tote")}
        self.product_extra = ""
        self.add_listing("tote", "Color-block tote", "彩色拼接帆布袋", "p1")
        self.add_listing("mug", "Ceramic mug", "陶瓷杯", "p2")
        self.do_publish("AUTO", instant=True)

    # ---- 数据
    def add_listing(self, slug, en, zh, pid, status="PUBLISHED"):
        self.n += 1
        lid = str(100 + self.n)
        self.products[pid] = {"status": "ACTIVE", "categoryId": "9"}
        self.listings[lid] = {"id": lid, "slug": slug, "refNo": f"VS-{slug}".upper(), "categoryId": "5", "status": status,
                              "version": 1, "sort": 0, "familyId": "f" + pid, "productIds": [pid],
                              "media": [{"objectKey": "a.webp"}], "content": {"title": {"en": en, "zh": zh}}}
        return lid

    def published_view(self):
        return sorted((l["slug"], l["content"]["title"]["en"], l["content"]["title"]["zh"])
                      for l in self.listings.values() if l["status"] == "PUBLISHED")

    def mark_dirty(self, force=False):
        if self.dirty_at is None:
            self.dirty_at = time.monotonic()
        if force:
            self.forced = True

    # ---- 发布
    def new_run(self, trigger):
        self.n += 1
        run = {"id": str(self.n), "status": "BUILDING", "trigger": trigger, "catalogVersion": None, "failCode": None}
        self.runs.insert(0, run)
        return run

    def do_publish(self, trigger, instant=False):
        with self.lock:
            run = self.new_run(trigger)
            if instant:
                self.finish(run)
            else:
                self.pending = run
                run["_due"] = time.monotonic() + BUILD_TIME
            return run

    def finish(self, run):
        view = self.published_view()
        h = hashlib.sha256(json.dumps(view).encode()).hexdigest()
        self.pending = None
        self.dirty_at = None
        self.forced = False
        if run["trigger"] == "ROLLBACK":
            ver = run["_target"]
            if any(self.products[p]["status"] == "BLOCKED" for p in self.snapshot_products[ver]):
                run.update(status="FAILED", failCode="ROLLBACK_BLOCKED_PRODUCT")
                return
            self.live, self.rolled_back, self.rollback_hash = ver, True, h
            run.update(status="LIVE", catalogVersion=ver)
            return
        base = self.rollback_hash if self.rolled_back else self.last_hash
        if h == base and not (self.rolled_back and run["trigger"] == "MANUAL"):
            run["status"] = "SKIPPED"
            return
        self.n += 1
        ver = f"v{self.n:04d}"
        self.snapshots[ver] = view
        self.snapshot_products[ver] = {pid for l in self.listings.values() if l["status"] == "PUBLISHED" for pid in l["productIds"]}
        self.live, self.last_hash, self.rolled_back = ver, h, False
        run.update(status="LIVE", catalogVersion=ver)

    def tick(self):
        with self.lock:
            p = self.pending
            if p and time.monotonic() >= p["_due"]:
                self.finish(p)
                return
            if (not p and self.auto_enabled and self.dirty_at is not None
                    and (self.forced or time.monotonic() - self.dirty_at >= AUTO_DELAY)):
                self.do_publish("AUTO")

    # ---- 站点渲染
    def page(self, slug, lang):
        for s, en, zh in self.snapshots.get(self.live, []):
            if s == slug:
                t = html.escape(en if lang == "en" else zh)
                return (f"<html><head><title>{t} | VoyageSeek</title></head><body><h1>{t}</h1>"
                        f'<img src="/media/a.webp" alt=""><img src="/media/b.webp" srcset="/media/b.webp 400w">'
                        f"{self.product_extra}</body></html>")
        return None

    def catalog(self, lang):
        pre = "/zh" if lang == "zh" else ""
        links = "".join(f'<a href="{pre}/product-{s}">{html.escape(en)}</a>' for s, en, _ in self.snapshots[self.live])
        return f"<html><body>{links}</body></html>"

    def sitemap(self):
        locs = ["/", "/product-catalog", "/zh/product-catalog"]
        for s, _, _ in self.snapshots[self.live]:
            locs += [f"/product-{s}", f"/zh/product-{s}"]
        return "<urlset>" + "".join(f"<url><loc>https://voyageseekllc.com{p}</loc></url>" for p in locs) + "</urlset>"

    def status_json(self):
        cur = self.pending
        return {"enabled": True, "configured": True, "dirty": self.dirty_at is not None, "forced": self.forced,
                "liveVersion": self.live, "rolledBack": self.rolled_back, "rolledBackHashUnknown": False,
                "current": None if cur is None else {k: v for k, v in cur.items() if not k.startswith("_")},
                "last": None}


class QuietHandler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send(self, status, body=b"", ctype="application/json", extra=None):
        if isinstance(body, (dict, list)):
            body = json.dumps(body).encode()
        elif isinstance(body, str):
            body = body.encode()
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)


def site_handler(world: World):
    class H(QuietHandler):
        def do_GET(self):
            u = urlparse(self.path)
            p = u.path
            with world.lock:
                if p == "/":
                    return self.send(200, "<html><body><h1>Home</h1></body></html>", "text/html")
                if p == "/build-info.json":
                    return self.send(200, {"catalogVersion": world.live, "commit": "x"})
                if p == "/sitemap.xml":
                    return self.send(200, world.sitemap(), "application/xml")
                if p in ("/product-catalog", "/zh/product-catalog"):
                    if world.catalog_broken:
                        return self.send(500, "boom", "text/html")
                    return self.send(200, world.catalog("zh" if p.startswith("/zh") else "en"), "text/html")
                if p in ("/media/a.webp", "/media/b.webp"):
                    return self.send(200, b"RIFFxxxxWEBP", "image/webp")
                if p in world.legacy:
                    st, v = world.legacy[p]
                    return self.send(st, "" if st == 301 else v, "text/html", {"Location": v} if st == 301 else None)
                m = re.fullmatch(r"(/zh)?/product-([a-z0-9-]+)", p)
                if m:
                    body = world.page(m.group(2), "zh" if m.group(1) else "en")
                    if body is not None:
                        return self.send(200, body, "text/html")
                return self.send(404, "not found", "text/html")
    return H


def admin_handler(world: World):
    class H(QuietHandler):
        def body(self):
            n = int(self.headers.get("Content-Length") or 0)
            return json.loads(self.rfile.read(n)) if n else {}

        def route(self, method):
            u = urlparse(self.path)
            p, q = u.path, parse_qs(u.query)
            cookie = {"Set-Cookie": "XSRF-TOKEN=tok; Path=/"}
            if p == "/api/admin/v1/session":
                return self.send(200, {}, extra=cookie)
            if method == "POST" and not self.headers.get("X-XSRF-TOKEN"):
                return self.send(403, {"code": "CSRF"})
            if p == "/api/admin/v1/auth/login":
                b = self.body()
                w0 = world
                w0.logins += 1
                if w0.login_failures > 0:
                    w0.login_failures -= 1
                    return self.send(401, {"code": "AUTH_LOGIN_FAILED"})
                ok = b.get("email") == EMAIL and b.get("password") == PASSWORD and re.fullmatch(r"\d{6}", b.get("totp") or "")
                return self.send(200 if ok else 401, {"status": "OK"} if ok else {"code": "AUTH"})
            if p == "/api/admin/v1/auth/config":  # 公开接口（不受会话过期影响）：本地登录模式
                return self.send(200, {"mode": "LOCAL"})
            w = world
            with w.lock:
                if w.expire_next:
                    w.expire_next = False
                    return self.send(401, {"code": "SESSION_EXPIRED"})
                if p == "/api/admin/v1/b2b/kb" and method == "GET":
                    return self.send(200, {"items": list(w.kb.values()), "page": 0, "size": 50, "total": len(w.kb)})
                m = re.fullmatch(r"/api/admin/v1/b2b/kb/(\w+)", p)
                if m and method == "PUT":
                    b = self.body()
                    w.kb[m.group(1)]["latest"].update(title=b["title"], body=b["body"])
                    w.mark_dirty()
                    return self.send(200, w.kb[m.group(1)])
                if p == "/api/admin/v1/b2b/publish/status":
                    return self.send(200, w.status_json())
                if p == "/api/admin/v1/b2b/publish/runs":
                    items = [{k: v for k, v in r.items() if not k.startswith("_")} for r in w.runs]
                    return self.send(200, {"items": items, "page": 0, "size": len(items), "total": len(items)})
                if p == "/api/admin/v1/b2b/publish" and method == "POST":
                    if w.reject_next_publish > 0 or w.pending is not None:
                        w.reject_next_publish = max(0, w.reject_next_publish - 1)
                        return self.send(409, {"code": "B2B_PUBLISH_RUNNING"})
                    return self.send(200, {"runId": w.do_publish("MANUAL")["id"]})
                if p == "/api/admin/v1/b2b/publish/rollback" and method == "POST":
                    ver = self.body().get("catalogVersion")
                    if ver not in w.snapshots:
                        return self.send(422, {"code": "B2B_ROLLBACK_UNKNOWN"})
                    run = w.new_run("ROLLBACK")
                    run["_target"], run["_due"] = ver, time.monotonic() + BUILD_TIME
                    w.pending, w.dirty_at, w.forced = run, None, False
                    return self.send(200, {"runId": run["id"]})
                if p == "/api/admin/v1/b2b/listings" and method == "GET":
                    st = (q.get("status") or [None])[0]
                    items = [l for l in w.listings.values() if st in (None, l["status"])]
                    return self.send(200, {"items": items, "page": 0, "size": 50, "total": len(items)})
                if p == "/api/admin/v1/b2b/listings/with-product" and method == "POST":
                    b = self.body()
                    l = b["listing"]
                    pid = "p" + str(900 + w.n)
                    lid = w.add_listing(l["slug"], l["content"]["title"]["en"], l["content"]["title"]["zh"], pid, "DRAFT")
                    w.products[pid]["categoryId"] = b["backendCategoryId"]
                    w.listings[lid]["refNo"] = l["refNo"]
                    return self.send(200, w.listings[lid])
                m = re.fullmatch(r"/api/admin/v1/b2b/listings/(\d+)(?:/(publish|unpublish))?", p)
                if m:
                    l = w.listings.get(m.group(1))
                    if l is None:
                        return self.send(404, {"code": "NF"})
                    act = m.group(2)
                    if method == "GET":
                        return self.send(200, l)
                    b = self.body()
                    if b.get("version") != l["version"]:
                        return self.send(409, {"code": "B2B_CONFLICT"})
                    if act is None:
                        w.puts += 1
                        if w.fail_puts_after is not None and w.puts > w.fail_puts_after:
                            return self.send(500, {"code": "BOOM"})
                        l["content"] = b["content"]
                    elif act == "publish":
                        if w.products[l["productIds"][0]]["status"] == "BLOCKED":
                            return self.send(422, {"code": "B2B_NOT_PUBLISHABLE", "details": {"reasons": [{"key": "blocked", "text": "x"}]}})
                        l["status"] = "PUBLISHED"
                    else:
                        if not b.get("reason"):
                            return self.send(400, {"code": "BAD"})
                        l["status"] = "UNPUBLISHED"
                    l["version"] += 1
                    w.mark_dirty()
                    return self.send(200, l)
                m = re.fullmatch(r"/api/admin/v1/product-library/products/(\w+)(?:/(block|retire))?", p)
                if m:
                    prod = w.products.get(m.group(1))
                    if prod is None:
                        return self.send(404, {})
                    if method == "GET":
                        return self.send(200, {"productId": m.group(1), "categoryId": prod["categoryId"], "status": prod["status"]})
                    if m.group(2) == "block":
                        if not self.body().get("reason"):
                            return self.send(400, {})
                        prod["status"] = "BLOCKED"
                        for l in w.listings.values():
                            if m.group(1) in l["productIds"] and l["status"] == "PUBLISHED":
                                l["status"], l["version"] = "UNPUBLISHED", l["version"] + 1
                        w.mark_dirty(force=True)
                        return self.send(204, b"")
                    prod["status"] = "RETIRED"
                    return self.send(204, b"")
            return self.send(404, {"code": "NF"})

        def do_GET(self):
            self.route("GET")

        def do_POST(self):
            self.route("POST")

        def do_PUT(self):
            self.route("PUT")
    return H


class Fixture:
    def __init__(self):
        self.world = World()
        self.admin = ThreadingHTTPServer(("127.0.0.1", 0), admin_handler(self.world))
        self.site = ThreadingHTTPServer(("127.0.0.1", 0), site_handler(self.world))
        self.stop = threading.Event()
        for s in (self.admin, self.site):
            threading.Thread(target=s.serve_forever, daemon=True).start()
        threading.Thread(target=self.ticker, daemon=True).start()
        self.admin_url = f"http://127.0.0.1:{self.admin.server_address[1]}"
        self.site_url = f"http://127.0.0.1:{self.site.server_address[1]}"

    def ticker(self):
        while not self.stop.wait(0.02):
            self.world.tick()

    def close(self):
        self.stop.set()
        for s in (self.admin, self.site):
            with contextlib.suppress(Exception):
                s.shutdown()
                s.server_close()

    def env(self, **extra):
        e = {"B2B_DEMO_ADMIN_URL": self.admin_url, "B2B_DEMO_SITE_URL": self.site_url, "DEMO_ADMIN_EMAIL": EMAIL,
             "DEMO_ADMIN_PASSWORD": PASSWORD, "DEMO_ADMIN_TOTP_SECRET": TOTP_SECRET}
        e.update(extra)
        return e


FAST = ["--poll-interval", "0.02", "--round-seconds", "0.1", "--edit-deadline", "6", "--live-deadline", "6",
        "--idle-timeout", "6", "--backend-down-wait", "3", "--workers", "4", "--expect-old-urls", "0"]


class DemoTest(unittest.TestCase):
    def setUp(self):
        self.fx = Fixture()
        self.tmp = tempfile.TemporaryDirectory()
        self.old = pathlib.Path(self.tmp.name) / "old.txt"
        self.old.write_text("\n".join(f"https://voyageseekllc.com{p}" for p in
                                       ["/", "/legacy", "/old-tote", "/old-chain", "/product-tote", "/zh/product-tote", "/product-mug"]))
        self.report = pathlib.Path(self.tmp.name) / "report"

    def tearDown(self):
        self.fx.close()
        self.tmp.cleanup()

    def run_cli(self, *args, env=None):
        out = io.StringIO()
        code = cp.main(["--report", str(self.report), "--old-urls", str(self.old), *FAST, *args],
                       env=self.fx.env() if env is None else env, out=out)
        return code, out.getvalue()

    def results(self):
        return {s["name"]: s for s in json.loads(self.report.with_suffix(".json").read_text())["steps"]}

    # ---------------------------------------------------------------- 配置
    def test_refuses_production_hosts(self):
        for k, v in [("B2B_DEMO_ADMIN_URL", "https://admin.voyageseekllc.com"),
                     ("B2B_DEMO_ADMIN_URL", "https://admin.example.org"),
                     ("B2B_DEMO_ADMIN_URL", "https://www.voyageseekllc.com"),
                     ("B2B_DEMO_SITE_URL", "https://voyageseekllc.com"),
                     ("B2B_DEMO_SITE_URL", "https://www.voyageseekllc.com/"),
                     ("B2B_DEMO_SITE_URL", "https://voyageseek.pages.dev")]:
            code, out = self.run_cli(env=self.fx.env(**{k: v}))
            self.assertEqual(code, 2, (k, v, out))
            self.assertIn("生产", out)
        self.assertEqual(len(self.fx.world.runs), 1)  # 没发出任何请求

    def test_preview_host_allowed_by_guard(self):
        cp.refuse_production("http://vs.lykoi-qilin.ts.net:9001", "https://b2b.voyageseek.pages.dev")

    def test_missing_env_exit_2(self):
        code, out = self.run_cli(env={})
        self.assertEqual(code, 2)
        self.assertIn("B2B_DEMO_ADMIN_URL", out)

    def test_unknown_step_exit_2(self):
        code, _ = self.run_cli("--only", "nope")
        self.assertEqual(code, 2)

    def test_backend_down_requires_flag(self):
        code, out = self.run_cli("--only", "backend_down")
        self.assertEqual(code, 2)
        self.assertIn("--backend-down", out)

    # ---------------------------------------------------------------- 单步
    def test_preflight_and_old_urls_pass_with_redirects_recorded(self):
        code, out = self.run_cli("--only", "preflight,old_urls")
        self.assertEqual(code, 0, out)
        r = self.results()
        self.assertEqual(r["preflight"]["status"], "PASS")
        self.assertEqual(r["old_urls"]["status"], "PASS")
        redirects = r["old_urls"]["metrics"]["redirects"]
        self.assertEqual(redirects["/old-chain"], ["/old-chain", "/old-tote", "/product-tote"])
        self.assertIn("PASS", out)
        self.assertRegex(out, r"old_urls.*\d+(\.\d+)?s")

    def test_old_url_404_fails(self):
        self.old.write_text("https://voyageseekllc.com/legacy\nhttps://voyageseekllc.com/gone\n")
        code, out = self.run_cli("--only", "old_urls")
        self.assertEqual(code, 1)
        self.assertEqual(self.results()["old_urls"]["status"], "FAIL")
        self.assertIn("/gone", self.results()["old_urls"]["detail"])

    def test_old_url_redirect_to_other_host_fails(self):
        self.fx.world.legacy["/away"] = (301, "https://voyageseekllc.com/product-tote")
        self.old.write_text("https://voyageseekllc.com/away\n")
        code, _ = self.run_cli("--only", "old_urls")
        self.assertEqual(code, 1)

    def test_old_url_page_with_source_marker_fails(self):
        self.fx.world.product_extra = "<p>Source: 1688 supplier</p>"
        code, _ = self.run_cli("--only", "old_urls")
        self.assertEqual(code, 1)
        self.assertIn("1688", self.results()["old_urls"]["detail"])

    def test_edit_title_updates_both_languages_and_restores(self):
        w = self.fx.world
        before = {k: json.dumps(l["content"]) for k, l in w.listings.items()}
        code, out = self.run_cli("--only", "preflight,edit_title")
        self.assertEqual(code, 0, out)
        m = self.results()["edit_title"]["metrics"]
        self.assertGreater(m["seconds_to_live"], 0)
        self.assertLess(m["seconds_to_live"], 6)
        self.assertEqual({k: json.dumps(l["content"]) for k, l in w.listings.items()}, before)
        self.assertEqual(w.page("tote", "en") is not None or w.page("mug", "en") is not None, True)
        self.assertFalse(w.rolled_back)
        shown = "".join(t for s, en, zh in w.snapshots[w.live] for t in (en, zh))
        self.assertNotIn("demo", shown.lower())

    def test_edit_title_times_out_when_publishing_stalls(self):
        self.fx.world.auto_enabled = False
        code, out = self.run_cli("--only", "preflight,edit_title", "--edit-deadline", "0.5")
        self.assertEqual(code, 1)
        self.assertEqual(self.results()["edit_title"]["status"], "FAIL")
        # 还原的修改没有被站点发布也不算数：标题已在库里恢复
        self.fx.world.auto_enabled = True

    def test_restoration_failure_is_fail(self):
        self.fx.world.fail_puts_after = 1
        code, out = self.run_cli("--only", "preflight,edit_title")
        self.assertEqual(code, 1)
        r = self.results()["edit_title"]
        self.assertEqual(r["status"], "FAIL")
        self.assertIn("还原", r["detail"])
        self.fx.world.fail_puts_after = None

    def test_unpublish_removes_page_category_sitemap_and_brings_back(self):
        code, out = self.run_cli("--only", "preflight,unpublish")
        self.assertEqual(code, 0, out)
        w = self.fx.world
        self.assertTrue(all(l["status"] == "PUBLISHED" for l in w.listings.values()))
        self.assertIsNotNone(w.page("tote", "en"))

    def test_unpublish_fail_when_page_stays(self):
        self.fx.world.auto_enabled = False
        code, _ = self.run_cli("--only", "preflight,unpublish", "--edit-deadline", "0.5")
        self.assertEqual(code, 1)
        # 还原：上架状态已恢复
        self.assertTrue(all(l["status"] == "PUBLISHED" for l in self.fx.world.listings.values()))

    def test_block_skipped_without_allow_flag(self):
        code, _ = self.run_cli("--only", "preflight,block")
        self.assertEqual(code, 0)
        self.assertEqual(self.results()["block"]["status"], "SKIPPED")
        self.assertEqual(len(self.fx.world.products), 2)

    def test_block_unpublishes_and_leaves_only_blocked_demo_product(self):
        code, out = self.run_cli("--only", "preflight,block", "--allow-block")
        self.assertEqual(code, 0, out)
        w = self.fx.world
        blocked = [p for p in w.products.values() if p["status"] == "BLOCKED"]
        self.assertEqual(len(blocked), 1)
        demo = [l for l in w.listings.values() if l["slug"].startswith("demo-")]
        self.assertEqual(len(demo), 1)
        self.assertEqual(demo[0]["status"], "UNPUBLISHED")
        self.assertEqual(w.products["p1"]["status"], "ACTIVE")
        self.assertIsNone(w.page(demo[0]["slug"], "en"))
        self.assertEqual(demo[0]["productIds"][0] in w.products, True)
        self.assertEqual(w.products[demo[0]["productIds"][0]]["categoryId"], "9")
        self.assertIn("不可逆", self.results()["block"]["detail"])

    def test_manual_publish_without_change_is_skipped(self):
        code, out = self.run_cli("--only", "preflight,manual_noop")
        self.assertEqual(code, 0, out)
        self.assertEqual(self.results()["manual_noop"]["status"], "PASS")

    def test_manual_noop_fails_if_something_published(self):
        w = self.fx.world
        w.listings["101"]["content"]["title"]["en"] = "Changed behind the demo's back"
        w.last_hash = "stale"
        code, _ = self.run_cli("--only", "preflight,manual_noop")
        self.assertEqual(code, 1)

    def test_manual_publish_waits_out_publish_running(self):
        self.fx.world.reject_next_publish = 2
        code, out = self.run_cli("--only", "preflight,manual_noop")
        self.assertEqual(code, 0, out)

    def test_rollback_holds_then_manual_publish_restores_latest(self):
        w = self.fx.world
        # 先造出第二个上线版本
        w.listings["101"]["content"]["title"]["en"] = "Tote v2"
        w.mark_dirty()
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline and len(w.snapshots) < 2:
            time.sleep(0.02)
        newest = w.live
        kb_before = json.dumps(w.kb["k1"]["latest"])
        code, out = self.run_cli("--only", "preflight,rollback")
        self.assertEqual(code, 0, out)
        self.assertEqual(self.results()["rollback"]["metrics"]["autoRunStatus"], "SKIPPED")
        self.assertEqual(json.dumps(w.kb["k1"]["latest"]), kb_before)
        self.assertFalse(w.rolled_back)
        self.assertNotEqual(w.live, list(w.snapshots)[0])
        self.assertEqual(w.snapshots[w.live], w.published_view())
        self.assertIn(newest, w.snapshots)

    def test_rollback_fails_without_previous_live_version(self):
        code, out = self.run_cli("--only", "preflight,rollback")
        self.assertEqual(code, 1)
        self.assertIn("上一个", self.results()["rollback"]["detail"])

    def test_rollback_reports_fail_code_immediately(self):
        w = self.fx.world
        w.listings["101"]["content"]["title"]["en"] = "Tote v2"
        w.mark_dirty()
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline and len(w.snapshots) < 2:
            time.sleep(0.02)
        w.products["p1"]["status"] = "BLOCKED"
        t0 = time.monotonic()
        code, _ = self.run_cli("--only", "preflight,rollback", "--live-deadline", "30")
        self.assertEqual(code, 1)
        self.assertLess(time.monotonic() - t0, 10)
        d = self.results()["rollback"]["detail"]
        self.assertIn("ROLLBACK_BLOCKED_PRODUCT", d)
        self.assertNotIn("没有完成", d)

    def test_rollback_runs_before_block(self):
        self.assertLess(cp.STEPS.index("rollback"), cp.STEPS.index("block"))
        code, out = self.run_cli("--allow-block", "--only", "preflight,edit_title,rollback,block")
        self.assertEqual(code, 0, out)
        self.assertEqual(list(self.results()), ["preflight", "edit_title", "rollback", "block"])

    def test_gone_requires_readable_catalog_and_sitemap(self):
        self.fx.world.catalog_broken = True
        code, _ = self.run_cli("--only", "preflight,unpublish", "--edit-deadline", "0.5")
        self.assertEqual(code, 1)
        self.assertIn("类目页读不到", self.results()["unpublish"]["detail"])
        self.assertTrue(all(l["status"] == "PUBLISHED" for l in self.fx.world.listings.values()))

    def test_missing_totp_exits_before_any_request(self):
        env = self.fx.env()
        del env["DEMO_ADMIN_TOTP_SECRET"]
        code, out = self.run_cli("--only", "preflight", "--totp-file", "/nonexistent/totp", env=env)
        self.assertEqual(code, 2)
        self.assertIn("TOTP", out)
        self.assertEqual(self.fx.world.logins, 0)

    def test_relogin_once_on_401(self):
        self.fx.world.expire_next = True
        code, out = self.run_cli("--only", "preflight")
        self.assertEqual(code, 0, out)
        self.assertEqual(self.fx.world.logins, 2)

    def test_login_retries_once_at_the_next_totp_step(self):
        waits = []
        real = cp._imp.wait_next_totp_step
        cp._imp.wait_next_totp_step = lambda: waits.append(1)
        self.addCleanup(lambda: setattr(cp._imp, "wait_next_totp_step", real))
        self.fx.world.login_failures = 1
        code, out = self.run_cli("--only", "preflight")
        self.assertEqual(code, 0, out)
        self.assertEqual((len(waits), self.fx.world.logins), (1, 2))
        # 一次性验证码：重试也没用，不等
        self.fx.world.login_failures, self.fx.world.logins = 9, 0
        code, out = self.run_cli("--only", "preflight", env=self.fx.env(B2B_DEMO_TOTP="123456"))
        self.assertNotEqual(code, 0)
        self.assertEqual(len(waits), 1)

    def test_backend_down_step_passes_when_backend_stops(self):
        threading.Timer(0.3, lambda: (self.fx.admin.shutdown(), self.fx.admin.server_close())).start()
        code, out = self.run_cli("--only", "backend_down", "--backend-down")
        self.assertEqual(code, 0, out)
        m = self.results()["backend_down"]["metrics"]
        self.assertEqual(m["sitemapUrls"], 7)
        self.assertGreater(m["images"], 0)

    def test_backend_down_times_out_when_backend_stays_up(self):
        code, _ = self.run_cli("--only", "backend_down", "--backend-down", "--backend-down-wait", "0.3")
        self.assertEqual(code, 1)

    def test_backend_down_fails_on_broken_image(self):
        self.fx.world.product_extra = '<img src="/media/missing.webp">'
        threading.Timer(0.2, lambda: (self.fx.admin.shutdown(), self.fx.admin.server_close())).start()
        code, _ = self.run_cli("--only", "backend_down", "--backend-down")
        self.assertEqual(code, 1)
        self.assertIn("missing.webp", self.results()["backend_down"]["detail"])

    # ---------------------------------------------------------------- 整体
    def test_full_run_passes_reports_and_leaks_no_credentials(self):
        code, out = self.run_cli("--allow-block")
        self.assertEqual(code, 0, out)
        r = self.results()
        self.assertEqual([s for s in r if r[s]["status"] != "PASS"], [] if "backend_down" not in r else ["backend_down"])
        self.assertEqual(r["backend_down"]["status"], "SKIPPED")
        md = self.report.with_suffix(".md").read_text()
        blob = out + md + self.report.with_suffix(".json").read_text()
        for secret in (PASSWORD, TOTP_SECRET, EMAIL):
            self.assertNotIn(secret, blob)
        self.assertIn("| edit_title |", md)

    def test_only_and_skip_select_steps(self):
        code, out = self.run_cli("--skip", "old_urls,edit_title,unpublish,block,manual_noop,rollback")
        self.assertEqual(code, 0, out)
        self.assertEqual(set(self.results()), {"preflight", "backend_down"})

    def test_step_numbers_accepted(self):
        code, _ = self.run_cli("--only", "1,2")
        self.assertEqual(code, 0)
        self.assertEqual(list(self.results()), ["preflight", "old_urls"])

    def test_concurrent_edit_conflict_retries(self):
        w = self.fx.world
        orig = w.listings["101"]

        def bump():
            time.sleep(0.05)
            with w.lock:
                orig["version"] += 1
        threading.Thread(target=bump).start()
        code, out = self.run_cli("--only", "preflight,edit_title")
        self.assertEqual(code, 0, out)


class ParseTest(unittest.TestCase):
    def test_forbidden_ignores_media_hashes_and_attribute_values(self):
        page = ('<img src="/media/ab16885cd-1000.webp" srcset="/media/x1688y-400.webp 400w"><a href="/p?id=1688">x</a>'
                '<meta content="1688"><p>Order 168800 units</p>')
        self.assertIsNone(cp.forbidden_hit(page))
        self.assertEqual(cp.forbidden_hit("<p>Sourced from 1688</p>"), "1688")
        self.assertIsNotNone(cp.forbidden_hit("<p>we source this</p>"))
        self.assertIsNotNone(cp.forbidden_hit("<p>货源链接</p>"))

    def test_parse_old_urls_accepts_sitemap_and_lines(self):
        xml = '<urlset><url><loc>https://voyageseekllc.com/a</loc></url><url><loc>https://voyageseekllc.com/zh/b?x=1</loc></url></urlset>'
        self.assertEqual(cp.parse_old_urls(xml), ["/a", "/zh/b?x=1"])
        self.assertEqual(cp.parse_old_urls("https://voyageseekllc.com/a\n\n# c\n/b\n"), ["/a", "/b"])

    def test_totp_matches_rfc6238_vector(self):
        self.assertEqual(cp.totp(TOTP_SECRET, at=59), "287082")


if __name__ == "__main__":
    unittest.main()
