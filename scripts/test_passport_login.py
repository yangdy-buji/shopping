"""scripts/lib/passport_login.py：用本地假服务器扮演后台与 Passport，走一遍授权码流程（口令 → 二次验证 → 回调 → 员工会话）。"""
import http.cookiejar
import http.server
import json
import sys
import threading
import unittest
import urllib.parse
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "lib"))
import passport_login as pl  # noqa: E402

SECRET = "JBSWY3DPEHPK3PXP"


class _Fake(http.server.BaseHTTPRequestHandler):
    """同一端口：/api/admin/... 是后台，其余是 Passport。"""
    state = {}

    def log_message(self, *a):
        pass

    def _send(self, status, body=b"", headers=None):
        self.send_response(status)
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _cookies(self):
        c = http.cookies.SimpleCookie(self.headers.get("Cookie", ""))
        return {k: m.value for k, m in c.items()}

    def do_GET(self):
        u = urllib.parse.urlsplit(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        base = f"http://127.0.0.1:{self.server.server_port}"
        st = _Fake.state
        if u.path == "/api/admin/v1/auth/config":
            return self._send(200, json.dumps({"mode": st.get("mode", "PASSPORT"), "consoleUrl": base}).encode())
        if u.path == "/api/admin/v1/auth/passport/start":
            # 后台下发的是 Secure Cookie（公网 https），工具须能经 http 回带
            return self._send(302, headers={"Location": base + "/oauth2/authorize?state=S1",
                                            "Set-Cookie": "SHOP_PP_BIND=b1; Path=/; Secure; HttpOnly"})
        if u.path == "/api/admin/v1/auth/passport/callback":
            ok = q.get("code") == "C1" and q.get("state") == "S1" and self._cookies().get("SHOP_PP_BIND") == "b1"
            st["callback_ok"] = ok
            return self._send(302 if ok else 400, headers={"Location": "/", "Set-Cookie": "SHOP_ADMIN_SID=sid1; Path=/; Secure"})
        if u.path == "/api/admin/v1/session":
            if self._cookies().get("SHOP_ADMIN_SID") == "sid1":
                return self._send(200, json.dumps({"staffId": "42", "displayName": "walk-cs", "permissions": ["cs:case"]}).encode())
            return self._send(401)
        if u.path == "/api/csrf":
            return self._send(200, json.dumps({"token": "csrf1"}).encode())
        if u.path == "/oauth2/authorize":
            if not st.get("password"):
                return self._send(302, headers={"Location": "/login"})
            if not st.get("mfa"):
                return self._send(302, headers={"Location": "/mfa?req=%2Foauth2%2Fauthorize%3Fstate%3DS1"})
            # 登记的回调是公网域名：工具应换成自己能访问的后台根地址
            return self._send(302, headers={"Location": "https://admin.example.test/api/admin/v1/auth/passport/callback?code=C1&state=S1"})
        return self._send(404)

    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(n)
        st = _Fake.state
        if self.headers.get("X-CSRF-TOKEN") != "csrf1":
            return self._send(403)
        if self.path == "/api/auth/password/login":
            f = dict(urllib.parse.parse_qsl(body.decode()))
            st["password"] = f == {"username": "walk-cs", "password": "pw"}
            return self._send(200 if st["password"] else 401, json.dumps({"username": "walk-cs"}).encode())
        if self.path == "/api/auth/mfa/totp":
            code = json.loads(body).get("code")
            st["mfa"] = code in (pl.totp(SECRET), pl.totp(SECRET, at=__import__("time").time() - 30))
            return self._send(200 if st["mfa"] else 400,
                              json.dumps({"redirectUrl": "/oauth2/authorize?state=S1"}).encode())
        return self._send(404)


import http.cookies  # noqa: E402


class PassportLoginTest(unittest.TestCase):
    def setUp(self):
        _Fake.state = {}
        self.srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Fake)
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.base = f"http://127.0.0.1:{self.srv.server_port}"
        self.account = {"username": "walk-cs", "password": "pw", "totp": SECRET}

    def tearDown(self):
        self.srv.shutdown()
        self.srv.server_close()

    def test_full_flow_builds_admin_session(self):
        jar = http.cookiejar.CookieJar()
        s = pl.admin_login(self.base, jar, self.account)
        self.assertEqual(s["staffId"], "42")
        self.assertTrue(_Fake.state["callback_ok"])
        self.assertIn("SHOP_ADMIN_SID", {c.name for c in jar})

    def test_wrong_password_is_reported_without_echoing_it(self):
        with self.assertRaises(pl.PassportLoginError) as e:
            pl.admin_login(self.base, http.cookiejar.CookieJar(), {**self.account, "password": "nope-secret"})
        self.assertNotIn("nope-secret", str(e.exception))

    def test_local_mode_is_refused(self):
        _Fake.state["mode"] = "LOCAL"
        with self.assertRaises(pl.PassportLoginError):
            pl.admin_login(self.base, http.cookiejar.CookieJar(), self.account)

    def test_load_account_requires_totp(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "staff.json"
            f.write_text(json.dumps({"cs": {"username": "walk-cs", "password": "pw"}}))
            with self.assertRaises(pl.PassportLoginError):
                pl.load_account("cs", f)
            f.write_text(json.dumps({"cs": self.account}))
            self.assertEqual(pl.load_account("cs", f)["username"], "walk-cs")


if __name__ == "__main__":
    unittest.main()
