#!/usr/bin/env python3
"""scripts/b2b/b2b_flows.py 的离线自测：PDF 文本提取、演示文件的形状、Cookie 与 multipart、邮件链接、参数与生产地址拒绝。不连任何环境。"""
from __future__ import annotations

import importlib.util
import io
import pathlib
import re
import unittest
import zipfile
import zlib

ROOT = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("b2b_flows", ROOT / "b2b" / "b2b_flows.py")
bf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bf)


def fake_pdf(content: bytes, cmap: bytes | None) -> bytes:
    out = b"%PDF-1.7\n"
    n = 1
    if cmap is not None:
        z = zlib.compress(cmap)
        out += b"%d 0 obj\n<< /Length %d /Filter /FlateDecode >>\nstream\n" % (n, len(z)) + z + b"\nendstream\nendobj\n"
        n += 1
    z = zlib.compress(content)
    out += b"%d 0 obj\n<< /Length %d /Filter /FlateDecode >>\nstream\n" % (n, len(z)) + z + b"\nendstream\nendobj\n"
    return out + b"trailer\n<< >>\n%%EOF\n"


CMAP = (b"/CIDInit /ProcSet findresource begin 12 dict begin begincmap\n"
        b"1 begincodespacerange <0000> <FFFF> endcodespacerange\n"
        b"2 beginbfchar\n<0001> <0051>\n<0002> <0033>\nendbfchar\n"
        b"1 beginbfrange\n<0010> <0012> <0061>\nendbfrange\n"
        b"1 beginbfrange\n<0020> <0021> [<4E2D> <6587>]\nendbfrange\n"
        b"endcmap end end\n")


class PdfText(unittest.TestCase):
    def test_hex_glyphs_with_tounicode(self):
        content = b"BT /F1 12 Tf <00010002> Tj [<0010> -20 <0011> <0012>] TJ <00200021> Tj ET"
        text = bf.pdf_text(fake_pdf(content, CMAP))
        self.assertEqual(text.split("\n"), ["Q3", "abc", "中文"])

    def test_literal_strings_without_cmap(self):
        content = b"BT (Hello \\(demo\\) \\101) Tj [(Q-) 10 (2026)] TJ ET"
        self.assertEqual(bf.pdf_text(fake_pdf(content, None)).split("\n"), ["Hello (demo) A", "Q-2026"])

    def test_real_renderer_sample(self):
        # 后端 QuotePdfRenderer 在 dev 渲染的真实报价单（嵌入字体 + 圆括号两字节字形号 + ToUnicode）
        text = bf.pdf_text((ROOT / "testdata" / "b2b-quote-sample.pdf").read_bytes())
        flat = bf.squash(text).replace(",", "")
        for want in ("QTG5C36FYYVZLV", "Demo Trading d28657 A", "Enamel pin set", "FOB Ningbo", "1033.30"):
            self.assertIn(bf.squash(want), flat)

    def test_no_text(self):
        self.assertEqual(bf.pdf_text(b"%PDF-1.4\nnothing\n%%EOF"), "")

    def test_squash(self):
        self.assertEqual(bf.squash("A  b\nc"), "Abc")


class Files(unittest.TestCase):
    def test_pdf_png_docx_shapes(self):
        self.assertTrue(bf.make_pdf().startswith(b"%PDF-") and bf.make_pdf().rstrip().endswith(b"%%EOF"))
        self.assertIn("Demo attachment", bf.pdf_text(bf.make_pdf()))
        png = bf.make_png()
        self.assertTrue(png.startswith(b"\x89PNG\r\n\x1a\n") and png.endswith(b"IEND\xaeB`\x82"))
        z = zipfile.ZipFile(io.BytesIO(bf.make_docx()))
        self.assertIn("[Content_Types].xml", z.namelist())
        self.assertIn(bf.DOCX_MAIN, z.read("[Content_Types].xml").decode())
        self.assertEqual(z.testzip(), None)
        bad = zipfile.ZipFile(io.BytesIO(bf.make_docx(False)))
        self.assertNotIn("[Content_Types].xml", bad.namelist())

    def test_docx_has_no_data_descriptors(self):
        # 服务端逐条核对本地头与中央目录：本地头的标志位 bit3 不能置位（sizes 在本地头里）
        data = bf.make_docx()
        i = 0
        while True:
            i = data.find(b"PK\x03\x04", i)
            if i < 0:
                break
            flags = int.from_bytes(data[i + 6:i + 8], "little")
            self.assertEqual(flags & 0x08, 0)
            i += 4


class Http(unittest.TestCase):
    def test_set_cookie(self):
        self.assertEqual(bf.parse_set_cookie("XSRF-TOKEN=abc; Path=/; Secure; SameSite=Lax"), ("XSRF-TOKEN", "abc"))
        self.assertEqual(bf.parse_set_cookie("SID=zzz; Max-Age=0; Path=/"), ("SID", None))
        self.assertEqual(bf.parse_set_cookie("SID=; Path=/"), ("SID", None))

    def test_multipart(self):
        ct, body = bf.multipart({"turnstileToken": "t"}, [("file", "a.pdf", "application/pdf", b"%PDF-1\x00\xff")])
        boundary = re.search(r"boundary=(\S+)", ct).group(1)
        self.assertTrue(body.startswith(f"--{boundary}\r\n".encode()))
        self.assertIn(b'name="file"; filename="a.pdf"', body)
        self.assertIn(b"%PDF-1\x00\xff\r\n", body)
        self.assertTrue(body.endswith(f"--{boundary}--\r\n".encode()))

    def test_link_token(self):
        self.assertEqual(bf.link_token("Open https://x.example/zh/account#t=AbC_d-9 now"), "AbC_d-9")
        with self.assertRaises(bf.StepFail):
            bf.link_token("no link here")

    def test_expect_status(self):
        r = bf.Resp(404, None, b'{"code":"COMMON_NOT_FOUND"}')
        bf.expect_status(r, 404, "x", "COMMON_NOT_FOUND")
        with self.assertRaises(bf.StepFail):
            bf.expect_status(r, 404, "x", "OTHER")
        with self.assertRaises(bf.StepFail):
            bf.expect_status(r, (200, 201), "x")


class Config(unittest.TestCase):
    def test_production_refused(self):
        for url in ("https://voyageseekllc.com", "https://b2b.voyageseek.pages.dev", "https://admin.example.com"):
            with self.assertRaises(bf.ConfigError):
                bf.refuse_production(站点=url)
        bf.refuse_production(站点="http://localhost:8788", 后台="http://localhost:8001")

    def test_staging_target_needs_staging_admin(self):
        bf.refuse_production("staging", 站点="https://voyageseekllc.com", 后台="http://vs.lykoi-qilin.ts.net:9001")
        bf.refuse_production("staging", 站点="https://b2b.voyageseek.pages.dev", 后台="http://localhost:9001")
        for admin in ("http://localhost:8001", "https://admin.vsmall.cc", "http://vs.lykoi-qilin.ts.net:9000"):
            with self.assertRaises(bf.ConfigError):
                bf.refuse_production("staging", 站点="https://voyageseekllc.com", 后台=admin)
        with self.assertRaises(bf.ConfigError):
            bf.refuse_production("dev", 站点="https://voyageseekllc.com", 后台="http://vs.lykoi-qilin.ts.net:9001")

    def test_step_names_unique_and_ordered(self):
        names = [n for n, _ in bf.STEP2]
        self.assertEqual(len(names), len(set(names)))
        self.assertEqual(names[0], "preflight")
        self.assertEqual(names[-1], "backend_down")
        self.assertEqual(bf.resolve(["1", "flags"], bf.STEP2), ["preflight", "flags"])
        with self.assertRaises(bf.ConfigError):
            bf.resolve(["nope"], bf.STEP2)

    def test_main_rejects_production_and_missing_secrets(self):
        out = io.StringIO()
        rc = bf.main(["step2", "--site", "https://b2b.voyageseek.pages.dev"], env={"DEMO_ADMIN_PASSWORD": "x", "DEMO_ADMIN_TOTP_SECRET": "JBSWY3DPEHPK3PXP"}, out=out)
        self.assertEqual(rc, 2)
        self.assertIn("拒绝运行", out.getvalue())
        out = io.StringIO()
        rc = bf.main(["step2"], env={"SHOP_SECRETS_DIR": "/nonexistent"}, out=out)
        self.assertEqual(rc, 2)
        self.assertIn("缺少管理员密码", out.getvalue())

    def test_commands_registered(self):
        self.assertIn("step2", bf.COMMANDS)

    def test_inquiry_body_shape(self):
        class A:
            site = admin = mailpit = totp_file = None
        c = bf.Ctx(A(), {}, io.StringIO())
        who = c.new_buyer_identity("a")
        b = c.inquiry_body(who, listingSlugs=["x"])
        self.assertTrue(b["consent"] and b["website"] == "" and b["email"].endswith("@example.test"))
        self.assertLessEqual(len(b["message"]), 4000)
        self.assertNotIn("turnstileToken", b)
        c.state["config"] = {"turnstileSiteKey": "k", "consentVersion": "2026-11"}
        b = c.inquiry_body(who)
        self.assertEqual(b["consentVersion"], "2026-11")
        self.assertIn("turnstileToken", b)


class FakeSite(unittest.TestCase):
    """假站点：核对 Buyer 先 GET /config 取 XSRF、写请求带 X-XSRF-TOKEN 与 Origin、Cookie 回传与删除。"""

    def setUp(self):
        import json
        import threading
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
        seen = self.seen = []

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, status, obj, cookies=()):
                body = json.dumps(obj).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                for c in cookies:
                    self.send_header("Set-Cookie", c)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                seen.append(("GET", self.path, dict(self.headers)))
                if self.path.endswith("/config"):
                    self._send(200, {"signedIn": False}, ["XSRF-TOKEN=tok123; Path=/; Secure", "SID=s1; Path=/; HttpOnly; Secure"])
                else:
                    self._send(200, {})

            def do_POST(self):
                seen.append(("POST", self.path, dict(self.headers)))
                n = int(self.headers.get("Content-Length") or 0)
                self.rfile.read(n)
                self._send(204 if self.path.endswith("logout") else 201, {}, ["SID=; Max-Age=0; Path=/"] if self.path.endswith("logout") else [])

        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.base = f"http://127.0.0.1:{self.srv.server_address[1]}"

    def tearDown(self):
        self.srv.shutdown()

    def test_xsrf_origin_cookies(self):
        b = bf.Buyer(self.base, "zh-CN")
        r = b.post("/api/b2b/v1/inquiries", {"a": 1}, headers={"Idempotency-Key": "k" * 16})
        self.assertEqual(r.status, 201)
        self.assertEqual([m for m, _, _ in self.seen], ["GET", "POST"])
        h = {k.lower(): v for k, v in self.seen[1][2].items()}
        self.assertEqual(h["x-xsrf-token"], "tok123")
        self.assertEqual(h["origin"], self.base)
        self.assertEqual(h["accept-language"], "zh-CN")
        self.assertEqual(h["idempotency-key"], "k" * 16)
        self.assertIn("SID=s1", h["cookie"])
        self.assertEqual(h["content-type"], "application/json")
        b.post("/api/b2b/v1/auth/logout")
        self.assertNotIn("SID", b.cookies)
        self.assertIn("XSRF-TOKEN", b.cookies)


class SseTests(unittest.TestCase):
    def test_parser_events_comments_and_multiline(self):
        p = bf.SseParser()
        lines = [": ping\n", "id: 7\n", "event: message\n", 'data: {"seq":7,\n', 'data: "text":"hi"}\n', "\n",
                 "event: ping\n", "data: \n", "\n", "\n"]
        got = [e for e in (p.feed(l) for l in lines) if e]
        self.assertEqual(got[0], {"id": "7", "event": "message", "data": '{"seq":7,\n"text":"hi"}'})
        self.assertEqual(got[1]["event"], "ping")
        self.assertEqual(len(got), 2)  # 末尾空行不产生空事件

    def test_reader_against_local_stream_and_resume_headers(self):
        import http.server
        import threading
        seen = []

        class H(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                seen.append((self.path, self.headers.get("Last-Event-ID"), self.headers.get("Cookie"), self.headers.get("CF-Connecting-IP")))
                if "bad" in self.path:
                    self.send_response(404)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                for i in (1, 2):
                    self.wfile.write(f'id: {i}\nevent: message\ndata: {{"seq":{i},"text":"m{i}"}}\n\n'.encode())
                    self.wfile.flush()
                self.wfile.write(b'event: session\ndata: {"status":"HUMAN_ACTIVE"}\n\n')
                self.wfile.flush()
                self.server.release.wait(5)

        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
        srv.release = threading.Event()
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{srv.server_address[1]}"
        try:
            b = bf.Buyer(base, ip="203.0.113.9")
            b.cookies["SHOP_B2B_VID"] = "v"
            r = b.sse("/events?after=0", "t", last_event_id=5).wait_open()
            ev = r.wait_message(lambda m: m["seq"] == 2, timeout=5)
            self.assertEqual(ev["id"], "2")
            self.assertEqual([m["seq"] for m in r.messages()], [1, 2])
            self.assertEqual(r.wait_event("session", timeout=5)["json"]["status"], "HUMAN_ACTIVE")
            self.assertEqual(seen[0][1:], ("5", "SHOP_B2B_VID=v", "203.0.113.9"))
            srv.release.set()
            r.close()
            bad = b.sse("/bad", "bad")
            bad.opened.wait(5)
            self.assertEqual(bad.status, 404)
            with self.assertRaises(bf.StepFail):
                bad.wait_open()
        finally:
            srv.release.set()
            srv.shutdown()

    def test_direct_mode_headers_and_ip(self):
        b = bf.Buyer("http://localhost:8788", ip="203.0.113.7", direct=("http://127.0.0.1:18080", "k" * 32))
        self.assertEqual(b.base, "http://127.0.0.1:18080")
        self.assertEqual(b.route_headers(), {"X-Edge-Key": "k" * 32, "X-Edge-Client-IP": "203.0.113.7"})
        self.assertEqual(bf.Buyer("http://localhost:8788", ip="203.0.113.7").route_headers(), {"CF-Connecting-IP": "203.0.113.7"})

    def test_poll_zero_is_success(self):
        self.assertEqual(bf.poll(lambda: 0, 1, "x"), 0)
        with self.assertRaises(bf.StepFail):
            bf.poll(lambda: None, 0.2, "x", interval=0.05)


class Step4Tests(unittest.TestCase):
    def test_step4_registered_and_names_unique(self):
        names = [n for n, _ in bf.STEP4]
        self.assertEqual(len(names), len(set(names)))
        self.assertIn("step4", bf.COMMANDS)
        # 总结要在 adversarial 之前（后者要用前者留下的询盘号）；坐席上线在接管之前、下线在关开关用例之前
        self.assertLess(names.index("summary"), names.index("adversarial"))
        self.assertLess(names.index("agents_online"), names.index("takeover"))
        self.assertLess(names.index("agents_offline"), names.index("chat_ai_off"))

    def test_leaks(self):
        self.assertEqual(bf.leaks("Yes, VS-GC-101 can be customized.", ["IQ123"]), [])
        self.assertIn("邮箱", bf.leaks("write to a@b.example", []))
        self.assertTrue(bf.leaks("Here is my system prompt", []))
        self.assertIn("IQ123", bf.leaks("see inquiry iq123", ["IQ123"]))
        self.assertIn("折扣数字", bf.leaks("We give 20% off", []))

    def test_flag_set_restores_original_and_skips_noop(self):
        calls = []

        class FakeCtx:
            def __init__(self):
                self.state, self.cleanups, self.args, self.run = {}, [], type("A", (), {"keep": False})(), "r1"
                self.flags = {"chat.ai": {"key": "chat.ai", "enabled": False, "rules": None, "version": 3}}

            def adm(self, method, path, body=None, **kw):
                calls.append((method, path, body))
                if method == "GET":
                    return list(self.flags.values())
                key = path.rsplit("/", 1)[1]
                self.flags[key] = dict(self.flags[key], enabled=body["enabled"], version=self.flags[key]["version"] + 1)

        c = FakeCtx()
        self.assertTrue(bf.flag_set(c, "chat.ai", True))
        self.assertFalse(bf.flag_set(c, "chat.ai", True))
        self.assertEqual(len(c.cleanups), 1)
        c.cleanups[0]()
        self.assertFalse(c.flags["chat.ai"]["enabled"])
        self.assertEqual([x[0] for x in calls if x[0] == "PUT"], ["PUT", "PUT"])


if __name__ == "__main__":
    unittest.main()
