"""脚本经 Passport 登录管理后台（员工登录 PASSPORT 模式，变更 5-#785；2026-11-27 走查第一步，见 docs/runbook/passport-staff-login.md
「脚本登录」一节）。

纯 HTTP 走一遍授权码流程，不需要浏览器：
  1. 后台 GET /api/admin/v1/auth/passport/start → 302 到 Passport /oauth2/authorize（后台把 state 与浏览器绑定 Cookie 记下）；
  2. Passport 表单登录 /api/auth/password/login，再取 authorize：要求二次验证时跳 /mfa，
     POST /api/auth/mfa/totp 提交 TOTP 后按返回的 redirectUrl 再取 authorize；
  3. authorize 302 到后台回调（地址是登记的公网域名）：换成本脚本能访问的后台根地址再请求，后台用授权码换令牌、建员工会话。

账号要先在浏览器里登录过一次、完成 TOTP 绑定（Passport 不允许脚本自己绑定首个二次验证因素），再把用户名、口令、TOTP 密钥
写进账号文件（JSON，权限 600）：{"<键>": {"username": "...", "password": "...", "totp": "<base32>"}}。
口令、TOTP 与令牌不打印、不写日志。
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import http.cookiejar
import json
import os
import struct
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

DEFAULT_STAFF_FILE = Path.home() / ".config" / "yuanyuan" / "staging-walk-staff.json"
UA = "shop-scripts/passport-login"


class PassportLoginError(RuntimeError):
    pass


def totp(secret: str, at: float | None = None) -> str:
    """RFC 6238（HMAC-SHA1、30 秒、6 位）。"""
    s = secret.strip().upper()
    key = base64.b32decode(s + "=" * (-len(s) % 8))
    h = hmac.new(key, struct.pack(">Q", int((at or time.time()) // 30)), hashlib.sha1).digest()
    o = h[-1] & 0x0F
    return f"{(struct.unpack('>I', h[o:o + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def load_account(key: str, path: str | os.PathLike | None = None) -> dict:
    """从账号文件取一个账号（键如 admin、cs、b2b_sales、synthetic）；文件路径缺省取 PASSPORT_STAFF_FILE 或 DEFAULT_STAFF_FILE。"""
    p = Path(path or os.environ.get("PASSPORT_STAFF_FILE") or DEFAULT_STAFF_FILE)
    if not p.exists():
        raise PassportLoginError(f"账号文件不存在：{p}")
    data = json.loads(p.read_text())
    a = data.get(key)
    if not a or not a.get("username") or not a.get("password"):
        raise PassportLoginError(f"账号文件 {p} 里没有可用的账号 {key!r}")
    if not a.get("totp"):
        raise PassportLoginError(f"账号 {key!r} 还没有 TOTP 密钥：先在浏览器里用它登录一次完成绑定，再把密钥写进 {p}")
    return a


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


def _open(opener, method: str, url: str, *, body: bytes | None = None, headers: dict | None = None, timeout: float = 30):
    req = urllib.request.Request(url, data=body, method=method, headers={"User-Agent": UA, **(headers or {})})
    try:
        r = opener.open(req, timeout=timeout)
    except urllib.error.HTTPError as e:
        r = e
    with r:
        return r.status if hasattr(r, "status") else r.code, dict(r.headers), r.read()


def _relax_secure(jar: http.cookiejar.CookieJar) -> None:
    """后台在 https 公网域名后面下发 Secure Cookie；脚本经内网 http 根地址访问时 CookieJar 不会回带 Secure Cookie，这里放开。"""
    for c in jar:
        c.secure = False


def admin_login(admin_base: str, jar: http.cookiejar.CookieJar, account: dict, *, timeout: float = 30) -> dict:
    """在 jar 里建立后台员工会话并返回 /api/admin/v1/session 的内容。admin_base 是脚本能访问的后台根地址
    （如 staging 机器上的 http://localhost:9001），Passport 地址取后台 /auth/config 的 consoleUrl。"""
    admin_base = admin_base.rstrip("/")
    admin = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar), _NoRedirect)
    st, _, b = _open(admin, "GET", admin_base + "/api/admin/v1/auth/config", timeout=timeout)
    cfg = json.loads(b or b"{}")
    if cfg.get("mode") != "PASSPORT":
        raise PassportLoginError(f"后台不是 PASSPORT 模式：{cfg.get('mode')}")
    issuer = (cfg.get("consoleUrl") or "").rstrip("/")
    if not issuer:
        raise PassportLoginError("后台 /auth/config 没有给出 Passport 地址")

    st, h, _ = _open(admin, "GET", admin_base + "/api/admin/v1/auth/passport/start", timeout=timeout)
    _relax_secure(jar)
    authorize = h.get("Location") or h.get("location")
    if st not in (302, 303) or not authorize or not authorize.startswith(issuer):
        raise PassportLoginError(f"后台没有跳转到 Passport：{st}")

    pjar = http.cookiejar.CookieJar()
    pp = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(pjar), _NoRedirect)

    def csrf() -> str:
        _, _, cb = _open(pp, "GET", issuer + "/api/csrf", timeout=timeout)
        return json.loads(cb)["token"]

    form = urllib.parse.urlencode({"username": account["username"], "password": account["password"]}).encode()
    st, _, b = _open(pp, "POST", issuer + "/api/auth/password/login", body=form, timeout=timeout,
                     headers={"Content-Type": "application/x-www-form-urlencoded", "X-CSRF-TOKEN": csrf()})
    if st != 200:
        raise PassportLoginError(f"Passport 口令登录失败：{st}")

    url = authorize
    for _ in range(6):
        st, h, b = _open(pp, "GET", url, timeout=timeout)
        loc = h.get("Location") or h.get("location") or ""
        if st in (302, 303) and loc and not loc.startswith(issuer) and not loc.startswith("/"):
            callback = urllib.parse.urlsplit(loc)
            if not callback.path.endswith("/api/admin/v1/auth/passport/callback"):
                raise PassportLoginError(f"Passport 跳到了意外的地址：{callback.scheme}://{callback.netloc}{callback.path}")
            st, _, _ = _open(admin, "GET", admin_base + callback.path + "?" + callback.query, timeout=timeout)
            _relax_secure(jar)
            if st not in (302, 303):
                raise PassportLoginError(f"后台回调失败：{st}")
            st, _, sb = _open(admin, "GET", admin_base + "/api/admin/v1/session", timeout=timeout)
            if st != 200:
                raise PassportLoginError(f"回调后没有员工会话：{st}")
            return json.loads(sb)
        if st in (302, 303) and "/mfa" in loc:
            for attempt in range(2):
                st2, _, mb = _open(pp, "POST", issuer + "/api/auth/mfa/totp", timeout=timeout,
                                   body=json.dumps({"code": totp(account["totp"])}).encode(),
                                   headers={"Content-Type": "application/json", "X-CSRF-TOKEN": csrf()})
                if st2 == 200:
                    break
                if attempt == 0 and st2 == 400:  # 验证码恰好跨窗口：等下一个 30 秒窗口再试一次
                    time.sleep(31 - time.time() % 30)
                    continue
                raise PassportLoginError(f"Passport 二次验证失败：{st2}")
            redirect = (json.loads(mb or b"{}") or {}).get("redirectUrl")
            url = issuer + redirect if redirect else authorize
            continue
        if st in (302, 303) and loc:
            url = issuer + loc if loc.startswith("/") else loc
            continue
        raise PassportLoginError(f"Passport 授权没有完成：{st}（账号可能还没被加入本应用或未完成 TOTP 绑定）")
    raise PassportLoginError("Passport 授权跳转次数过多")
