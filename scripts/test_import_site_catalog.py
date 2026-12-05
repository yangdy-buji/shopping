#!/usr/bin/env python3
"""scripts/b2b/import_site_catalog.py 的自测：用假的后台 HTTP 服务器验证字段白名单（价格、货源链接等来源字段不会发出）、
预演不上传不写库、图片按内容去重与重跑跳过、凭据与地址不出现在输出里、缺环境变量退出码 2、--publish 只发布导入的草稿。"""
from __future__ import annotations

import base64
import contextlib
import hashlib
import importlib.util
import io
import json
import pathlib
import re
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

ROOT = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("import_site_catalog", ROOT / "b2b" / "import_site_catalog.py")
isc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(isc)

PASSWORD = "Sup3r-Secret-Pw"
# RFC 6238 的测试密钥 "12345678901234567890"，运行时生成，避免字面量被密钥扫描误报
TOTP_SECRET = base64.b32encode(b"1234567890" * 2).decode()
EMAIL = "importer@example.test"


def catalog() -> dict:
    def product(pid, ref, page, image):
        return {
            "id": pid, "page": page, "image": image, "ref": ref,
            "title_en": f"Title {pid}", "title_zh": f"标题 {pid}", "short_en": "s", "short_zh": "简",
            "badge_en": "Custom", "badge_zh": "可定制", "tags_en": ["a"], "tags_zh": ["甲"],
            "desc_en": "d", "desc_zh": "述", "highlights_en": ["h"], "highlights_zh": ["亮"],
            "custom_en": "c", "custom_zh": "定", "use_en": "u", "use_zh": "用",
            "specs_en": [["Material", "Iron"]], "specs_zh": [["材质", "铁"]],
            "custom_opts_en": ["o"], "custom_opts_zh": ["选"],
            # 来源与价格字段：不得发出
            "price": "9.99", "source_url": "https://detail.1688.com/offer/123.html", "supplier": "Acme Supplier",
            "source_item_id": "1688-998877", "moq_price": 3,
        }

    return {
        "version": "t", "displayPolicy": "no supplier names",
        "categories": [{"id": "gifts", "sort": 1, "label_en": "Gifts", "label_zh": "礼品", "intro_en": "i", "intro_zh": "介",
                        "items": ["one", "two"], "supplier_note": "from 1688"}],
        "products": [product("one", "VS-1", "product-one.html", "oneimg"),
                     product("two", "VS-2", "product-two.html", "twoimg")],
        "trade_info": {"note_en": "n", "note_zh": "注", "pack_en": ["p1", "p2"], "pack_zh": ["包1", "包2"],
                       "terms_en": ["t"], "terms_zh": ["条"], "flow_en": ["f"], "flow_zh": ["流"],
                       "faq_en": [["Q?", "A."]], "faq_zh": [["问？", "答。"]], "supplier": "x"},
    }


def write_site(root: pathlib.Path, cat: dict | None = None, skip: set[str] | None = None) -> None:
    (root / "PRODUCT_CATALOG.json").write_text(json.dumps(cat or catalog()), encoding="utf-8")
    gallery = root / "assets/images/catalog/gallery"
    gallery.mkdir(parents=True, exist_ok=True)
    for img in ("oneimg", "twoimg"):
        for n in range(1, 5):
            name = f"{img}-{n}-1000.webp"
            if skip and name in skip:
                continue
            # twoimg 的第 1 张与 oneimg 的第 1 张内容相同：按内容去重只传一次
            body = b"RIFFdup" if n == 1 else f"{img}-{n}".encode()
            (gallery / name).write_bytes(body)
            (gallery / f"{img}-{n}-400.webp").write_bytes(b"small")


class Fake:
    """假的后台：记录所有请求，按需要返回。"""

    def __init__(self):
        self.calls: list[tuple[str, str, bytes]] = []
        self.uploads: list[str] = []
        self.known: dict[str, str] = {}
        self.import_bodies: list[dict] = []
        self.import_queries: list[dict] = []
        self.drafts = [{"id": "11", "version": 0, "refNo": "VS-1"}, {"id": "12", "version": 2, "refNo": "VS-2"},
                       {"id": "99", "version": 0, "refNo": "OTHER"}]
        self.kb = [{"id": "21", "code": "site-note", "latest": {"status": "DRAFT"}},
                   {"id": "22", "code": "unrelated", "latest": {"status": "DRAFT"}},
                   {"id": "23", "code": "faq-1", "latest": {"status": "PUBLISHED"}}]
        self.published: list[str] = []
        self.todos: list[dict] = []
        self.put_failures = 0   # 前 N 次 PUT 返回 503
        self.fail_publish: set[str] = set()
        self.login_ok = True
        self.login_code = "AUTH_BAD"
        self.login_failures = 0   # 前 N 次登录返回 AUTH_LOGIN_FAILED（同一步的验证码已用过）
        self.totps: list[str] = []
        self.auth_mode = None   # 设为 "PASSPORT" 时 /auth/config 返回 PASSPORT（员工登录切到 Passport，变更 5-#785）
        self.n = 0
        outer = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, status, body=None, headers=None):
                data = b"" if body is None else json.dumps(body).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                for k, v in (headers or {}).items():
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(data)

            def _body(self) -> bytes:
                return self.rfile.read(int(self.headers.get("Content-Length") or 0))

            def do_GET(self):
                outer.calls.append(("GET", self.path, b""))
                u = urlparse(self.path)
                if u.path == "/api/admin/v1/session":
                    return self._send(200, {}, {"Set-Cookie": "XSRF-TOKEN=tok; Path=/"})
                if u.path == "/api/admin/v1/auth/config" and outer.auth_mode:
                    return self._send(200, {"mode": outer.auth_mode})
                if u.path == "/api/admin/v1/b2b/listings":
                    page = int(parse_qs(u.query).get("page", ["1"])[0])
                    rows = outer.drafts[(page - 1) * 100: page * 100]
                    return self._send(200, {"items": rows, "total": len(outer.drafts), "page": page, "size": 100})
                if u.path == "/api/admin/v1/b2b/kb":
                    return self._send(200, outer.kb)
                self._send(404, {})

            def do_PUT(self):
                data = self._body()
                outer.calls.append(("PUT", self.path, b""))
                if outer.put_failures > 0:
                    outer.put_failures -= 1
                    return self._send(503, {})
                outer.uploads.append(hashlib.sha256(data).hexdigest())
                self._send(200, {})

            def do_POST(self):
                data = self._body()
                outer.calls.append(("POST", self.path, data))
                u = urlparse(self.path)
                if u.path == "/api/admin/v1/auth/login":
                    outer.totps.append(json.loads(data)["totp"])
                    if outer.login_failures > 0:
                        outer.login_failures -= 1
                        return self._send(401, {"code": "AUTH_LOGIN_FAILED"})
                    return self._send(200 if outer.login_ok else 401, {} if outer.login_ok else {"code": outer.login_code})
                if u.path == "/api/admin/v1/b2b/import/images":
                    wanted = json.loads(data)["sha256s"]
                    return self._send(200, {"keys": {h: outer.known[h] for h in wanted if h in outer.known}})
                if u.path == "/api/admin/v1/b2b/media/uploads":
                    outer.n += 1
                    host = self.headers["Host"]
                    return self._send(200, {"objectKey": f"product/b2b-import/{outer.n}.webp",
                                            "putUrl": f"http://{host}/put/{outer.n}", "publicUrl": "x",
                                            "contentType": "image/webp"})
                if u.path == "/api/admin/v1/b2b/import":
                    body = json.loads(data)
                    q = {k: v[0] for k, v in parse_qs(u.query).items()}
                    outer.import_bodies.append(body)
                    outer.import_queries.append(q)
                    if q.get("dryRun") != "true":
                        for p in body["products"]:
                            for i in p["images"]:
                                outer.known[i["sha256"]] = i["key"]
                        for c in body["categories"]:
                            if "cover" in c:
                                outer.known[c["cover"]["sha256"]] = c["cover"]["key"]
                    return self._send(200, {"created": len(body["products"]), "updated": 0, "unchanged": 0,
                                            "todos": outer.todos,
                                            "categories": {"created": 1, "updated": 0, "unchanged": 0},
                                            "kb": {"created": 5, "updated": 0, "unchanged": 0}})
                if u.path.endswith("/publish"):
                    pid = u.path.split("/")[-2]
                    if pid in outer.fail_publish:
                        return self._send(422, {"code": "B2B_LISTING_NOT_PUBLISHABLE",
                                                "details": {"reasons": [{"key": "k", "text": "缺图片"}]}})
                    outer.published.append(pid)
                    outer.drafts[:] = [d for d in outer.drafts if d["id"] != pid]
                    return self._send(200, {})
                self._send(404, {})

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()

    def env(self, **extra) -> dict:
        e = {"B2B_IMPORT_BASE_URL": self.url, "B2B_IMPORT_EMAIL": EMAIL, "B2B_IMPORT_PASSWORD": PASSWORD,
             "B2B_IMPORT_TOTP_SECRET": TOTP_SECRET}
        e.update(extra)
        return e

    def paths(self, method: str) -> list[str]:
        return [urlparse(p).path for m, p, _ in self.calls if m == method]


class Base(unittest.TestCase):
    def setUp(self):
        self.fake = Fake()
        self.addCleanup(self.fake.close)
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.site = pathlib.Path(self.tmp.name)
        write_site(self.site)

    def run_main(self, *args, env=None):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stderr(err):
            code = isc.main(["--site-dir", str(self.site), *args], env=self.fake.env() if env is None else env, out=out)
        return code, out.getvalue(), err.getvalue()


class SourceFieldsTest(Base):
    def test_only_whitelisted_site_fields_are_sent(self):
        code, _, _ = self.run_main()
        self.assertEqual(code, 0)
        raw = json.dumps(self.fake.import_bodies[0])
        for banned in ("price", "1688", "supplier", "source", "moq_price", "displayPolicy", "Acme"):
            self.assertNotIn(banned, raw)
        p = self.fake.import_bodies[0]["products"][0]
        self.assertEqual(p["ref"], "VS-1")
        self.assertEqual(p["page"], "product-one.html")
        self.assertEqual(p["specsEn"], [["Material", "Iron"]])
        self.assertEqual(p["customOptsZh"], ["选"])
        self.assertEqual(self.fake.import_bodies[0]["tradeInfo"]["faqEn"], [["Q?", "A."]])
        self.assertEqual(self.fake.import_bodies[0]["categories"][0]["items"], ["one", "two"])

    def test_whitelist_function_ignores_unknown_and_wrong_typed_fields(self):
        req = isc.whitelist({"categories": [{"id": "c", "sort": "x", "items": "nope"}],
                             "products": [{"id": "p", "ref": 5, "specs_en": "bad", "price": 1}]})
        self.assertEqual(req["categories"][0]["sort"], 0)
        self.assertEqual(req["categories"][0]["items"], [])
        self.assertEqual(req["products"][0]["ref"], "")
        self.assertEqual(req["products"][0]["specsEn"], [])
        self.assertNotIn("price", req["products"][0])
        self.assertNotIn("tradeInfo", req)


class CoversAndContractTest(Base):
    def _with_beauty(self, cover_file: bool):
        cat = catalog()
        cat["categories"].append({"id": "beauty", "sort": 5, "label_en": "Beauty", "label_zh": "美妆",
                                  "intro_en": "i", "intro_zh": "介", "items": []})
        write_site(self.site, cat)
        if cover_file:
            (self.site / "assets/images/beauty-category.webp").write_bytes(b"beauty-cover")

    def test_site_category_cover_is_uploaded_and_sent_with_alt(self):
        self._with_beauty(True)
        code, _, _ = self.run_main()
        self.assertEqual(code, 0)
        cats = {c["id"]: c for c in self.fake.import_bodies[0]["categories"]}
        self.assertNotIn("cover", cats["gifts"])  # 没有对应站点类目图的类目取第一个商品的首图（后台决定）
        cover = cats["beauty"]["cover"]
        self.assertEqual(cover["sha256"], hashlib.sha256(b"beauty-cover").hexdigest())
        self.assertTrue(cover["key"].startswith("product/b2b-import/"))
        self.assertEqual((cats["beauty"]["coverAltEn"], cats["beauty"]["coverAltZh"]),
                         ("Beauty and personal care category", "美妆与个护品类"))
        self.assertIn(cover["sha256"], self.fake.known)
        self.assertEqual(len(self.fake.uploads), 8)

    def test_missing_category_cover_file_is_a_warning(self):
        self._with_beauty(False)
        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        self.assertIn("类目 beauty：缺图 assets/images/beauty-category.webp", out)
        self.assertNotIn("cover", {c["id"]: c for c in self.fake.import_bodies[0]["categories"]}["beauty"])

    def test_every_key_the_script_sends_is_a_property_of_the_published_api_schema(self):
        """服务端会忽略未知字段：脚本里写错一个驼峰键就会悄悄丢字段，这里对照生成的 OpenAPI 契约。"""
        spec = json.loads((ROOT.parent / "frontend/api-client/openapi/admin.json").read_text(encoding="utf-8"))
        schemas = spec["components"]["schemas"]
        self._with_beauty(True)
        self.run_main()
        body = self.fake.import_bodies[0]

        def check(obj: dict, schema: str) -> None:
            props = set(schemas[schema]["properties"])
            self.assertLessEqual(set(obj), props, schema)

        for c in body["categories"]:
            check(c, "B2bImportCategory")
            if "cover" in c:
                check(c["cover"], "B2bImportImage")
        for p in body["products"]:
            check(p, "B2bImportProduct")
            for i in p["images"]:
                check(i, "B2bImportImage")
        check(body["tradeInfo"], "B2bImportTradeInfo")
        # 站点白名单里的每个字段都发得出去（不是只有 ⊆）
        full = isc.whitelist(catalog())
        self.assertEqual(set(full["products"][0]), set(schemas["B2bImportProduct"]["properties"]) - {"images"})
        self.assertEqual(set(full["tradeInfo"]), set(schemas["B2bImportTradeInfo"]["properties"]))
        self.assertEqual(set(full["categories"][0]), set(schemas["B2bImportCategory"]["properties"]) - {
            "cover", "coverAltEn", "coverAltZh"})


class DryRunTest(Base):
    def test_dry_run_neither_uploads_nor_writes(self):
        code, out, _ = self.run_main("--dry-run")
        self.assertEqual(code, 0)
        self.assertEqual(self.fake.uploads, [])
        self.assertNotIn("/api/admin/v1/b2b/media/uploads", self.fake.paths("POST"))
        self.assertEqual(self.fake.import_queries[0]["dryRun"], "true")
        self.assertEqual(self.fake.known, {})
        keys = [i["key"] for i in self.fake.import_bodies[0]["products"][0]["images"]]
        self.assertEqual(len(keys), 4)
        self.assertTrue(all(k.startswith("product/b2b-import/dry-run/") for k in keys))
        self.assertIn("预演", out)
        self.assertIn("知识库：新建 5", out)

    def test_dry_run_with_publish_is_refused(self):
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            isc.parse_args(["--site-dir", "x", "--dry-run", "--publish"])


class ImagesTest(Base):
    def test_identical_content_is_uploaded_once_and_rerun_uploads_nothing(self):
        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        # 8 个文件，其中两个第 1 张内容相同：7 个不同内容
        self.assertEqual(len(self.fake.uploads), 7)
        self.assertEqual(len(set(self.fake.uploads)), 7)
        imgs = [i for p in self.fake.import_bodies[0]["products"] for i in p["images"]]
        self.assertEqual(len(imgs), 8)
        self.assertEqual(self.fake.import_queries[0]["dryRun"], "false")
        self.assertEqual(imgs[0]["key"], imgs[4]["key"])
        self.assertIn("新上传 7", out)

        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        self.assertEqual(len(self.fake.uploads), 7)  # 重跑不再上传
        self.assertIn("新上传 0", out)
        again = [i for p in self.fake.import_bodies[1]["products"] for i in p["images"]]
        self.assertEqual(again, imgs)

    def test_changed_image_is_uploaded_again(self):
        self.run_main()
        (self.site / "assets/images/catalog/gallery/oneimg-2-1000.webp").write_bytes(b"new content")
        self.run_main()
        self.assertEqual(len(self.fake.uploads), 8)

    def test_uses_the_1000_wide_originals_only(self):
        self.run_main()
        for h in self.fake.uploads:
            self.assertNotEqual(h, hashlib.sha256(b"small").hexdigest())

    def test_missing_image_is_a_warning_not_a_failure(self):
        for f in (self.site / "assets/images/catalog/gallery").glob("twoimg-4-*"):
            f.unlink()
        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        self.assertIn("VS-2：缺图 twoimg-4-1000.webp", out)
        self.assertEqual(len(self.fake.import_bodies[0]["products"][1]["images"]), 3)


class RetryTest(Base):
    def setUp(self):
        super().setUp()
        self._sleep = isc.RETRY_SLEEP
        isc.RETRY_SLEEP = 0
        self.addCleanup(lambda: setattr(isc, "RETRY_SLEEP", self._sleep))

    def test_upload_retries_on_5xx_then_succeeds(self):
        self.fake.put_failures = 2
        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        self.assertEqual(len(self.fake.uploads), 7)
        self.assertEqual(len(self.fake.paths("PUT")), 9)

    def test_upload_gives_up_after_three_attempts(self):
        self.fake.put_failures = 99
        code, _, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertEqual(len(self.fake.paths("PUT")), 3)
        self.assertEqual(self.fake.import_bodies, [])

    def test_client_errors_are_not_retried(self):
        calls = []

        def boom():
            calls.append(1)
            raise isc.ImportFailed("bad", retryable=False)

        with self.assertRaises(isc.ImportFailed):
            isc.retrying(boom)
        self.assertEqual(len(calls), 1)

    def test_plain_http_to_a_remote_host_warns(self):
        code, out, err = self.run_main(env=self.fake.env(B2B_IMPORT_BASE_URL="http://admin.example.invalid"))
        self.assertIn("警告", err)
        self.assertNotIn("admin.example.invalid", out + err)

    def test_local_http_does_not_warn(self):
        code, out, err = self.run_main()
        self.assertNotIn("警告", err)


class SecretsTest(Base):
    def test_credentials_and_address_never_reach_output(self):
        code, out, err = self.run_main()
        text = out + err
        for secret in (PASSWORD, TOTP_SECRET, EMAIL, self.fake.url, "127.0.0.1"):
            self.assertNotIn(secret, text)
        # 登录请求体确实带了凭据（走的是 POST 体，不是 URL）
        login = next(b for m, p, b in self.fake.calls if p.endswith("/auth/login"))
        body = json.loads(login)
        self.assertEqual((body["email"], body["password"]), (EMAIL, PASSWORD))
        self.assertRegex(body["totp"], r"^\d{6}$")
        self.assertFalse(any(PASSWORD in p for _, p, _ in self.fake.calls))

    def test_login_failure_exits_1_without_echoing_secrets(self):
        self.fake.login_ok = False
        code, out, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertNotIn(PASSWORD, out + err)
        self.assertEqual(self.fake.import_bodies, [])

    def test_missing_environment_exits_2(self):
        for drop in ("B2B_IMPORT_BASE_URL", "B2B_IMPORT_EMAIL", "B2B_IMPORT_PASSWORD", "B2B_IMPORT_TOTP_SECRET"):
            env = self.fake.env()
            env.pop(drop)
            code, out, err = self.run_main(env=env)
            self.assertEqual(code, 2, drop)
            self.assertIn("缺少", err)
            self.assertNotIn(PASSWORD, out + err)
        self.assertEqual(self.fake.calls[:1] and self.fake.import_bodies, [])

    def test_one_time_code_is_used_as_is(self):
        env = self.fake.env(B2B_IMPORT_TOTP="123456")
        env.pop("B2B_IMPORT_TOTP_SECRET")
        self.assertEqual(self.run_main(env=env)[0], 0)
        login = next(b for m, p, b in self.fake.calls if p.endswith("/auth/login"))
        self.assertEqual(json.loads(login)["totp"], "123456")

    def _fake_passport(self, fail: str | None = None):
        """替换 scripts/lib/passport_login：记下调用参数（不连真的 Passport）；fail 非空时抛 PassportLoginError。"""
        import sys
        import types

        mod = types.ModuleType("passport_login")
        mod.calls = []

        class PassportLoginError(RuntimeError):
            pass

        def load_account(key, path=None):
            mod.calls.append(("load", key, path))
            return {"username": "u", "password": PASSWORD, "totp": TOTP_SECRET}

        def admin_login(base, jar, account):
            mod.calls.append(("login", base, account["username"]))
            if fail:
                raise PassportLoginError(fail)
            return {"permissions": ["*"]}

        mod.PassportLoginError, mod.load_account, mod.admin_login = PassportLoginError, load_account, admin_login
        old = sys.modules.get("passport_login")
        sys.modules["passport_login"] = mod
        self.addCleanup(lambda: sys.modules.pop("passport_login") if old is None else sys.modules.__setitem__("passport_login", old))
        return mod

    def test_passport_mode_logs_in_through_passport_not_local_login(self):
        self.fake.auth_mode = "PASSPORT"
        mod = self._fake_passport()
        env = self.fake.env(B2B_PASSPORT_ADMIN="b2b_lead", PASSPORT_STAFF_FILE="/x/staff.json")
        for k in ("B2B_IMPORT_EMAIL", "B2B_IMPORT_PASSWORD", "B2B_IMPORT_TOTP_SECRET"):
            env.pop(k)
        code, out, err = self.run_main(env=env)
        self.assertEqual(code, 0, err)
        self.assertIn(("load", "b2b_lead", "/x/staff.json"), mod.calls)
        self.assertEqual([c[0] for c in mod.calls], ["load", "login"])
        self.assertFalse(any(p.endswith("/auth/login") for _, p, _ in self.fake.calls))
        self.assertEqual(len(self.fake.import_bodies), 1)
        self.assertNotIn(PASSWORD, out + err)

    def test_passport_mode_defaults_to_admin_account_and_reports_failure(self):
        self.fake.auth_mode = "PASSPORT"
        mod = self._fake_passport(fail="authorize 401")
        code, out, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertEqual(mod.calls[0][:2], ("load", "admin"))
        self.assertIn("Passport", out + err)
        self.assertNotIn(PASSWORD, out + err)
        self.assertEqual(self.fake.import_bodies, [])

    def test_totp_matches_rfc6238_vector(self):
        self.assertEqual(isc.totp(TOTP_SECRET, at=59), "287082")
        self.assertEqual(isc.totp(TOTP_SECRET, at=1111111109), "081804")

    def test_base_url_must_be_http(self):
        code, _, err = self.run_main(env=self.fake.env(B2B_IMPORT_BASE_URL="ftp://x"))
        self.assertEqual(code, 2)

    def test_credentials_are_not_accepted_as_arguments(self):
        for flag in ("--password", "--email", "--base-url", "--totp"):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                isc.parse_args(["--site-dir", "x", flag, "v"])


class TotpRetryTest(Base):
    """验证码每 30 秒一步、每步只能用一次：刚用同一账号登录过时第一次会被拒，等到下一步重试一次。"""

    def setUp(self):
        super().setUp()
        self.waits = 0
        real = isc.wait_next_totp_step

        def fake_wait():
            self.waits += 1
        isc.wait_next_totp_step = fake_wait
        self.addCleanup(lambda: setattr(isc, "wait_next_totp_step", real))

    def test_retries_once_with_a_secret(self):
        self.fake.login_failures = 1
        self.assertEqual(self.run_main("--dry-run")[0], 0)
        self.assertEqual((self.waits, len(self.fake.totps)), (1, 2))

    def test_gives_up_after_one_retry(self):
        self.fake.login_failures = 9
        code, out, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertEqual((self.waits, len(self.fake.totps)), (1, 2))
        self.assertIn("AUTH_LOGIN_FAILED", err)
        self.assertNotIn(PASSWORD, out + err)

    def test_one_time_code_is_never_retried(self):
        self.fake.login_failures = 9
        for drop_secret in (True, False):  # 同时给了密钥也一样：用的是一次性验证码
            env = self.fake.env(B2B_IMPORT_TOTP="123456")
            if drop_secret:
                env.pop("B2B_IMPORT_TOTP_SECRET")
            self.assertEqual(self.run_main(env=env)[0], 1)
        self.assertEqual((self.waits, self.fake.totps), (0, ["123456", "123456"]))

    def test_other_errors_are_not_retried(self):
        self.fake.login_ok = False
        self.assertEqual(self.run_main()[0], 1)
        self.assertEqual(self.waits, 0)

    def test_waits_to_just_after_the_next_step(self):
        for at, want in ((0.0, 31.0), (29.5, 1.5), (30.0, 31.0), (59.0, 2.0)):
            self.assertAlmostEqual(isc.next_totp_step_in(at), want)


class PublishTest(Base):
    def test_todos_are_printed_with_code_and_text(self):
        self.fake.todos = [{"refNo": "VS-2", "field": "specs", "code": "SPECS_ROWS_MISMATCH", "note": "规格行数不一致"}]
        code, out, _ = self.run_main("--dry-run")
        self.assertIn("[specs] VS-2 SPECS_ROWS_MISMATCH：规格行数不一致", out)

    def test_items_with_manual_or_failed_todos_are_skipped_and_reported(self):
        self.fake.todos = [{"refNo": "VS-2", "field": "manual", "code": "MANUAL_LISTING", "note": "x"},
                           {"refNo": "site-note", "field": "manual", "code": "MANUAL_KB", "note": "x"},
                           {"refNo": "VS-1", "field": "backendCategory", "code": "BACKEND_CREATED", "note": "x"}]
        code, out, _ = self.run_main("--publish")
        self.assertEqual(code, 0)
        self.assertEqual(sorted(self.fake.published), ["11"])
        self.assertIn("跳过 VS-2", out)
        self.assertIn("跳过 site-note", out)
        self.assertIn("发布：成功 1，失败 0，跳过 2", out)

    def test_blocking_is_decided_by_code_not_field(self):
        # 同一个 field=images 下：IMAGE_KEY_INVALID 没导入成功（库里是旧草稿），NO_IMAGES 导入了但发不出去；都不发布
        for code_ in ("IMAGE_KEY_INVALID", "IMAGES_TOO_MANY", "NO_IMAGES", "CONTENT_BLOCKED", "CONTENT_INCOMPLETE",
                      "SLUG_RESERVED", "CATEGORY_NOT_BOUND", "FAILED", "SOME_FUTURE_CODE"):
            fake = Fake()
            self.addCleanup(fake.close)
            fake.todos = [{"refNo": "VS-2", "field": "images", "code": code_, "note": "x"}]
            fake.kb = []
            self.fake = fake
            code, out, _ = self.run_main("--publish")
            self.assertEqual(code, 0, code_)
            self.assertEqual(fake.published, ["11"], code_)
            self.assertIn("跳过 VS-2", out)
            self.assertIn(code_, out)

    def test_category_notes_do_not_block_products(self):
        # field 看着像拦截项（category），编码说明只是类目上的提示
        self.fake.todos = [{"refNo": "VS-1", "field": "category", "code": c, "note": "x"}
                           for c in ("BACKEND_CREATED", "CATEGORY_NO_COVER", "MANUAL_CATEGORY", "CATEGORY_BLOCKED",
                                     "CATEGORY_ITEM_UNKNOWN")]
        self.fake.kb = []
        code, _, _ = self.run_main("--publish")
        self.assertEqual(code, 0)
        self.assertEqual(sorted(self.fake.published), ["11", "12"])

    def test_only_articles_sent_by_this_import_are_published(self):
        # faq-2 与 site-flow 不在这次的 trade_info 里：后台自己建的草稿，不发布
        cat = catalog()
        cat["trade_info"]["flow_en"], cat["trade_info"]["flow_zh"] = [], []
        write_site(self.site, cat)
        self.fake.drafts = []
        self.fake.kb = [{"id": i, "code": c, "latest": {"status": "DRAFT"}}
                        for i, c in (("21", "site-note"), ("31", "site-flow"), ("32", "faq-1"), ("33", "faq-2"),
                                     ("34", "site-story"))]
        code, _, _ = self.run_main("--publish")
        self.assertEqual(code, 0)
        self.assertEqual(sorted(self.fake.published), ["21", "32"])

    def test_faq_count_mismatch_blocks_every_faq(self):
        self.fake.drafts = []
        self.fake.kb = [{"id": "21", "code": "site-note", "latest": {"status": "DRAFT"}},
                        {"id": "32", "code": "faq-1", "latest": {"status": "DRAFT"}}]
        self.fake.todos = [{"refNo": "faq", "field": "kb", "code": "FAQ_COUNT", "note": "x"}]
        code, out, _ = self.run_main("--publish")
        self.assertEqual(code, 0)
        self.assertEqual(self.fake.published, ["21"])
        self.assertIn("跳过 faq-1", out)

    def test_every_backend_todo_code_is_classified(self):
        """后台新增编码时要想清楚拦不拦发布：没列进 NON_BLOCKING 的一律拦（宁可漏发不误发）。"""
        props = (ROOT.parent / "common-core/src/main/resources/i18n/messages.properties").read_text(encoding="utf-8")
        known = set(re.findall(r"^B2B_IMPORT_TODO\.([A-Z_]+)=", props, re.M))
        self.assertLessEqual(isc.NON_BLOCKING_CODES, known)
        self.assertIn("IMAGE_KEY_INVALID", known - isc.NON_BLOCKING_CODES)

    def test_all_draft_pages_are_collected_before_publishing(self):
        self.fake.drafts = [{"id": str(1000 + i), "version": 0, "refNo": f"X{i}"} for i in range(150)] + \
            [{"id": "11", "version": 0, "refNo": "VS-1"}, {"id": "12", "version": 2, "refNo": "VS-2"}]
        self.fake.kb = []
        code, out, _ = self.run_main("--publish")
        self.assertEqual(code, 0)
        # VS-1 / VS-2 在第 2 页：边翻页边发布会因为第 1 页条目移出列表而漏掉
        self.assertEqual(sorted(self.fake.published), ["11", "12"])

    def test_publish_only_imported_drafts_through_the_normal_endpoints(self):
        code, out, _ = self.run_main("--publish")
        self.assertEqual(code, 0)
        self.assertEqual(sorted(self.fake.published), ["11", "12", "21"])  # 商品 VS-1 / VS-2 与 site-note；不含 OTHER、unrelated、已发布的 faq-1
        bodies = {p: json.loads(b) for m, p, b in self.fake.calls if p.endswith("/publish") and b}
        self.assertEqual(bodies["/api/admin/v1/b2b/listings/12/publish"], {"version": 2})
        self.assertIn("发布：成功 3，失败 0，跳过 0", out)

    def test_not_publishable_is_reported_and_exit_code_is_1(self):
        self.fake.fail_publish = {"12"}
        code, out, _ = self.run_main("--publish")
        self.assertEqual(code, 1)
        self.assertIn("发布失败 VS-2", out)
        self.assertIn("缺图片", out)
        self.assertEqual(sorted(self.fake.published), ["11", "21"])

    def test_without_flag_nothing_is_published(self):
        self.run_main()
        self.assertEqual(self.fake.published, [])
        self.assertFalse(any(p.endswith("/publish") for _, p, _ in self.fake.calls))

    def test_overwrite_manual_is_passed_through(self):
        self.run_main("--overwrite-manual")
        self.assertEqual(self.fake.import_queries[0]["overwriteManual"], "true")


class SiteDirTest(unittest.TestCase):
    def test_missing_catalog_exits_2_and_never_writes_to_the_site_dir(self):
        with tempfile.TemporaryDirectory() as tmp:
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                code = isc.main(["--site-dir", tmp], env={"B2B_IMPORT_BASE_URL": "http://127.0.0.1:1"},
                                out=io.StringIO())
            self.assertEqual(code, 2)
            self.assertEqual(list(pathlib.Path(tmp).iterdir()), [])

    def test_site_dir_is_unchanged_after_a_run(self):
        fake = Fake()
        self.addCleanup(fake.close)
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            write_site(root)
            before = sorted((str(p), p.stat().st_mtime_ns) for p in root.rglob("*"))
            with contextlib.redirect_stderr(io.StringIO()):
                isc.main(["--site-dir", tmp], env=fake.env(), out=io.StringIO())
            self.assertEqual(sorted((str(p), p.stat().st_mtime_ns) for p in root.rglob("*")), before)


if __name__ == "__main__":
    unittest.main()
