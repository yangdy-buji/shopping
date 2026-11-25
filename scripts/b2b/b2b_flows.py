#!/usr/bin/env python3
"""B2B 贸易站演示与验收脚本（子命令：step2；步 3、步 4 以后各加一个子命令，见文件末尾的 COMMANDS）。只用标准库。

step2（询盘、账户、商机、报价）：
  脚本像浏览器一样走站点同源接口（SITE，wrangler pages dev 起的站点，经 Function 转发到 dev 后端）：带 Cookie 与 XSRF，
  写请求带 Origin。边缘密钥只给 wrangler（.dev.vars），脚本不碰。后台走 ADMIN（dev 网关），邮件走 MAILPIT。

步骤（名字或序号；顺序固定，后面的步骤依赖前面的数据，前置失败则依赖它的步骤记 SKIPPED）：
   1 preflight     站点、后台、Mailpit 可达；预置角色 32 / 33 在；至少两个已发布展示商品
   2 flags         后台打开 b2b.inquiry 与 b2b.account（结束时恢复原值，--keep 不恢复）；关着时提交 404；等站点 /config 反映
   3 config        GET /config 字段与类型、未登录
   4 uploads       PDF / PNG / DOCX 正常；伪装文件拒绝（400 B2B_UPLOAD_TYPE）；超限 413
   5 inquiry       选品清单（两个商品）+ 三个附件 → 询盘；同键同内容重放同号；同键换内容 422；缺键 / 坏键 400；未同意 400；
                   honeypot 回 201 但不落库不发信；用过的上传令牌 400
   6 double_click  同一个键并发提交两次，只落一条
   7 confirm_login Mailpit 取确认信 → consume → /me、/me/inquiries（含附件与商品）；同一链接重放失效；乱令牌失效；
                   未登录 /me 401；（链接过期口径只验已用，不等 30 分钟）
   8 staff         建两个业务员（角色 32）与一个主管（33）：随机口令、绑定 TOTP、改初始密码
   9 backoffice    商机出现 → 转交业务员；另一个业务员 404；联系方式掩码 → 查看留痕（审计）；附件下载；备注、定跟进、推进状态
  10 quote         报价草稿 → PDF → 修改 → 发送 → 买家邮件 → 买家看到报价并下载 PDF（%PDF 与文本）→ 状态 QUOTED；发送后锁定
  11 other_buyer   别的买家：看不到别人的询盘（404）与报价 PDF（404）
  12 relogin       退出后再要登录链接 → 邮件 → 登录 → 重放失效；60 秒冷却内不重复发
  13 merge         同一买家两条询盘（中文确认信）→ 主管合并 → 列表只剩保留的一条，被并的指向它
  14 csv_export    CSV 导出只有掩码；明文导出须理由并留痕
  15 anonymize     主管匿名化联系人：买家会话立即失效、后台查不到明文、再次匿名化幂等、业务员无权
  16 backend_down  停转发容器（不是 shop 容器）→ 站点 /api 回 502 / 503 / 504 JSON；恢复后正常（邮件兜底在浏览器走查看）

环境（也可用同名选项）：
  B2B_SITE     站点，缺省 http://localhost:8788
  B2B_ADMIN    后台，缺省 http://localhost:8001
  B2B_MAILPIT  Mailpit，缺省 http://127.0.0.1:8025
  DEMO_ADMIN_EMAIL / DEMO_ADMIN_PASSWORD / DEMO_ADMIN_TOTP_SECRET（或 B2B_DEMO_TOTP 一次性码）
      缺省读 ~/.config/yuanyuan/dev.secrets 的 BOOTSTRAP_ADMIN_EMAIL / BOOTSTRAP_ADMIN_PASSWORD 与 dev-admin-totp
  B2B_DEMO_TURNSTILE_TOKEN  站点 /config 给了 turnstileSiteKey 时用（缺省 Cloudflare 测试令牌 XXXX.DUMMY.TOKEN.XXXX）
账号需有 system:account、system:audit、system:config 与全部 b2b 权限（dev 的管理员持 "*"）。只允许本机与内网地址，拒绝生产域名。
用法：python3 -u scripts/b2b/b2b_flows.py step2 [--only a,b] [--skip x] [--keep] [--report docs/demos/b2b-step2/run-1]
退出码：0 全部通过（含 SKIPPED）；1 有 FAIL；2 参数或环境不对。
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime
import importlib.util
import io
import json
import os
import re
import secrets
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zipfile
import zlib
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
UA = "b2b-flows/1"
DEFAULT_SITE = "http://localhost:8788"
DEFAULT_ADMIN = "http://localhost:8001"
DEFAULT_MAILPIT = "http://127.0.0.1:8025"
TURNSTILE_TEST_TOKEN = "XXXX.DUMMY.TOKEN.XXXX"
FWD_CONTAINER = "b2b-fwd"
sleep = time.sleep
now = time.monotonic


class ConfigError(Exception):
    pass


class StepFail(Exception):
    pass


class Skip(Exception):
    pass


# ------------------------------------------------------------------ 复用导入脚本的后台客户端与 TOTP

_spec = importlib.util.spec_from_file_location("b2b_import_site_catalog", REPO / "scripts" / "b2b" / "import_site_catalog.py")
_imp = importlib.util.module_from_spec(_spec)
sys.modules.setdefault("b2b_import_site_catalog", _imp)
_spec.loader.exec_module(_imp)  # type: ignore[union-attr]
totp = _imp.totp
Admin = _imp.Admin


# ------------------------------------------------------------------ 地址与断言


def host_of(url: str) -> str:
    return (urllib.parse.urlparse(url).hostname or "").lower()


def is_production_host(host: str) -> bool:
    return (host == "voyageseekllc.com" or host.endswith(".voyageseekllc.com") or host.startswith("admin.")
            or host == "voyageseek.pages.dev" or host.endswith(".voyageseek.pages.dev"))


def refuse_production(**urls: str) -> None:
    for label, url in urls.items():
        if is_production_host(host_of(url)):
            raise ConfigError(f"拒绝运行：{label} 地址是线上环境（{host_of(url)}），本脚本只对本机 dev 运行")


def expect(cond, msg: str) -> None:
    if not cond:
        raise StepFail(msg)


def expect_status(r: "Resp", statuses, what: str, code: str | None = None) -> None:
    ok = r.status in (statuses if isinstance(statuses, (tuple, list, set)) else (statuses,))
    if ok and code is not None:
        ok = r.code == code
    if not ok:
        raise StepFail(f"{what}：期望 {statuses}{(' ' + code) if code else ''}，实际 {r.status} {r.code or ''}".strip())


# ------------------------------------------------------------------ HTTP


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


_OPENER = urllib.request.build_opener(_NoRedirect)


class Resp:
    def __init__(self, status: int, headers, body: bytes):
        self.status, self.headers, self.body = status, headers, body
        self._json = None
        self._parsed = False

    @property
    def text(self) -> str:
        return self.body.decode("utf-8", "replace")

    @property
    def json(self):
        if not self._parsed:
            self._parsed = True
            try:
                self._json = json.loads(self.text) if self.body else None
            except ValueError:
                self._json = None
        return self._json

    @property
    def code(self):
        j = self.json
        return j.get("code") if isinstance(j, dict) else None

    def header(self, name: str) -> str:
        return (self.headers.get(name) or "") if self.headers is not None else ""


def http_call(method: str, url: str, headers: dict, body: bytes | None, timeout: float = 60) -> Resp:
    req = urllib.request.Request(url, data=body, method=method, headers={"User-Agent": UA, **headers})
    try:
        with _OPENER.open(req, timeout=timeout) as r:
            return Resp(r.status, r.headers, r.read())
    except urllib.error.HTTPError as e:
        return Resp(e.code, e.headers, e.read())
    except (urllib.error.URLError, OSError) as e:
        reason = getattr(e, "reason", e)
        raise StepFail(f"{method} {urllib.parse.urlparse(url).path} 连不上：{reason.__class__.__name__}") from e


def parse_set_cookie(value: str) -> tuple[str, str | None]:
    """返回 (名, 值)；值为 None 表示删除（空值或 Max-Age<=0）。不看 Secure、Domain、Path：本机 http 与浏览器的 localhost 行为一致。"""
    parts = [p.strip() for p in value.split(";")]
    name, _, val = parts[0].partition("=")
    for p in parts[1:]:
        k, _, v = p.partition("=")
        if k.lower() == "max-age" and v.strip().lstrip("-").isdigit() and int(v) <= 0:
            return name, None
    return name, (val if val != "" else None)


def multipart(fields: dict, files: list) -> tuple[str, bytes]:
    boundary = "----b2bflows" + uuid.uuid4().hex
    out = io.BytesIO()
    for k, v in fields.items():
        out.write(f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode())
    for field, filename, ctype, data in files:
        out.write(f'--{boundary}\r\nContent-Disposition: form-data; name="{field}"; filename="{filename}"\r\n'
                  f"Content-Type: {ctype}\r\n\r\n".encode())
        out.write(data)
        out.write(b"\r\n")
    out.write(f"--{boundary}--\r\n".encode())
    return f"multipart/form-data; boundary={boundary}", out.getvalue()


class Buyer:
    """一个浏览器：站点同源、自己的 Cookie；写请求带 X-XSRF-TOKEN（Cookie XSRF-TOKEN，没有就先 GET /config）与 Origin。"""

    def __init__(self, site: str, language: str = "en-US"):
        self.site = site.rstrip("/")
        self.language = language
        self.cookies: dict[str, str] = {}
        self.lock = threading.Lock()

    def _absorb(self, headers) -> None:
        with self.lock:
            for sc in headers.get_all("Set-Cookie") or []:
                name, val = parse_set_cookie(sc)
                if val is None:
                    self.cookies.pop(name, None)
                else:
                    self.cookies[name] = val

    def request(self, method: str, path: str, body=None, headers: dict | None = None, data: bytes | None = None,
                ctype: str | None = None, timeout: float = 60) -> Resp:
        if method != "GET" and "XSRF-TOKEN" not in self.cookies:
            self.request("GET", "/api/b2b/v1/config")
        h = {"Accept-Language": self.language, "Accept": "application/json"}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self.cookies.get("XSRF-TOKEN", "")
            h["Origin"] = self.site
        if self.cookies:
            h["Cookie"] = "; ".join(f"{k}={v}" for k, v in self.cookies.items())
        payload = data
        if body is not None:
            payload = json.dumps(body).encode()
            h["Content-Type"] = "application/json"
        elif ctype:
            h["Content-Type"] = ctype
        h.update(headers or {})
        r = http_call(method, self.site + path, h, payload, timeout)
        self._absorb(r.headers)
        return r

    def get(self, path: str, **kw) -> Resp:
        return self.request("GET", path, **kw)

    def post(self, path: str, body=None, **kw) -> Resp:
        return self.request("POST", path, body=body, **kw)


API = "/api/b2b/v1"


# ------------------------------------------------------------------ 后台

class AdminSession:
    """一个后台登录（复用步 1 的 Admin：Cookie、XSRF）；JSON 与二进制两种取法。"""

    def __init__(self, base: str, label: str = "admin"):
        self.base = base.rstrip("/")
        self.label = label
        self.a = Admin(self.base, None)

    def req(self, method: str, path: str, body=None, idem: bool | None = None):
        write = method != "GET"
        headers = {"Idempotency-Key": uuid.uuid4().hex} if (idem if idem is not None else write) else None
        try:
            st, data = self.a.request(method, path, body, headers=headers, check=False)
        except Exception as e:  # ImportFailed：连不上
            raise StepFail(f"后台 {method} {path.split('?')[0]} 失败：{e}") from e
        r = Resp(st, None, b"")
        r._json, r._parsed = data, True
        return r

    def raw(self, method: str, path: str, body=None) -> Resp:
        h = {"User-Agent": UA}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self.a._xsrf()
            h["Content-Type"] = "application/json"
        req = urllib.request.Request(self.base + path, data=None if body is None else json.dumps(body).encode(),
                                     method=method, headers=h)
        try:
            with self.a.opener.open(req, timeout=120) as r:
                return Resp(r.status, r.headers, r.read())
        except urllib.error.HTTPError as e:
            return Resp(e.code, e.headers, e.read())
        except urllib.error.URLError as e:
            raise StepFail(f"后台 {method} {path.split('?')[0]} 连不上：{e.reason.__class__.__name__}") from e

    def ok(self, method: str, path: str, body=None, statuses=(200, 201, 204), idem: bool | None = None):
        r = self.req(method, path, body, idem)
        expect_status(r, statuses, f"后台 {method} {path.split('?')[0]}")
        return r.json


def new_password() -> str:
    return "Demo-" + secrets.token_urlsafe(18)


# ------------------------------------------------------------------ Mailpit


def mp_json(base: str, path: str):
    r = http_call("GET", base + path, {}, None, 20)
    if r.status != 200:
        raise StepFail(f"Mailpit {path.split('?')[0]} → {r.status}")
    return r.json


def mp_messages(base: str, to: str) -> list[dict]:
    q = urllib.parse.quote(f'to:"{to}"')
    return (mp_json(base, f"/api/v1/search?query={q}&limit=50") or {}).get("messages") or []


def wait_mail(base: str, to: str, subject_part: str, timeout: float = 90, poll: float = 2) -> dict:
    """等收件人收到主题含 subject_part 的邮件，返回带 Text 的完整邮件。邮件走事务内登记的事件，通常几秒内到。"""
    t0 = now()
    while True:
        for m in mp_messages(base, to):
            if subject_part.lower() in (m.get("Subject") or "").lower():
                return mp_json(base, f"/api/v1/message/{m['ID']}")
        if now() - t0 >= timeout:
            raise StepFail(f"{timeout:g}s 内 {to} 没有收到主题含「{subject_part}」的邮件")
        sleep(poll)


def count_mails(base: str, to: str, subject_part: str) -> int:
    return sum(1 for m in mp_messages(base, to) if subject_part.lower() in (m.get("Subject") or "").lower())


def link_token(text: str) -> str:
    m = re.search(r"#t=([A-Za-z0-9_\-.~%]+)", text or "")
    if not m:
        raise StepFail("邮件里没有登录链接（#t=…）")
    return urllib.parse.unquote(m.group(1))


# ------------------------------------------------------------------ 演示文件

def make_pdf() -> bytes:
    body = b"BT /F1 12 Tf 72 720 Td (Demo attachment) Tj ET"
    objs = [b"<< /Type /Catalog /Pages 2 0 R >>", b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
            b"/Resources << /Font << /F1 5 0 R >> >> >>",
            b"<< /Length %d >>\nstream\n" % len(body) + body + b"\nendstream",
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
    out = b"%PDF-1.4\n"
    offsets = []
    for i, o in enumerate(objs, 1):
        offsets.append(len(out))
        out += b"%d 0 obj\n" % i + o + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1)
    for off in offsets:
        out += b"%010d 00000 n \n" % off
    return out + b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, xref)


def make_png() -> bytes:
    import struct

    def chunk(t: bytes, d: bytes) -> bytes:
        c = struct.pack(">I", len(d)) + t + d
        return c + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    raw = b"\x00" + b"\x20\x80\xe0"  # 1x1 RGB
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


DOCX_MAIN = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"


def make_docx(with_content_types: bool = True) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        if with_content_types:
            z.writestr("[Content_Types].xml",
                       '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                       '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                       '<Default Extension="xml" ContentType="application/xml"/>'
                       f'<Override PartName="/word/document.xml" ContentType="{DOCX_MAIN}"/></Types>')
            z.writestr("_rels/.rels",
                       '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                       '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>')
            z.writestr("word/document.xml",
                       '<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
                       "<w:body><w:p><w:r><w:t>Demo attachment</w:t></w:r></w:p></w:body></w:document>")
        else:
            z.writestr("readme.txt", "not an office document")
    return buf.getvalue()


# ------------------------------------------------------------------ PDF 文本提取（只为核对报价单内容，标准库，够用即可）

def _hex_text(h: bytes) -> str:
    return bytes.fromhex(re.sub(rb"\s+", b"", h).decode()).decode("utf-16-be", "replace")


def parse_cmap(s: bytes) -> dict:
    m: dict[str, str] = {}
    for blk in re.findall(rb"beginbfchar(.*?)endbfchar", s, re.S):
        for a, b in re.findall(rb"<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>", blk):
            m[a.decode().upper()] = _hex_text(b)
    for blk in re.findall(rb"beginbfrange(.*?)endbfrange", s, re.S):
        for it in re.finditer(rb"<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*(?:<([0-9A-Fa-f]+)>|\[(.*?)\])", blk, re.S):
            lo, hi = int(it.group(1), 16), int(it.group(2), 16)
            width = len(it.group(1))
            if it.group(3) is not None:
                base = _hex_text(it.group(3))
                for i in range(hi - lo + 1):
                    m[format(lo + i, f"0{width}X")] = (base[:-1] + chr(ord(base[-1]) + i)) if base else ""
            else:
                for i, d in enumerate(re.findall(rb"<([0-9A-Fa-f]+)>", it.group(4))):
                    m[format(lo + i, f"0{width}X")] = _hex_text(d)
    return m


def _pdf_unescape(lit: bytes) -> str:
    out = bytearray()
    i = 0
    esc = {ord("n"): 10, ord("r"): 13, ord("t"): 9, ord("b"): 8, ord("f"): 12}
    while i < len(lit):
        c = lit[i]
        if c == 0x5C and i + 1 < len(lit):
            i += 1
            n = lit[i]
            if n in esc:
                out.append(esc[n])
            elif 0x30 <= n <= 0x37:
                j = i
                while j < len(lit) and j < i + 3 and 0x30 <= lit[j] <= 0x37:
                    j += 1
                out.append(int(lit[i:j], 8) & 0xFF)
                i = j - 1
            else:
                out.append(n)
        else:
            out.append(c)
        i += 1
    return out.decode("latin-1")


def _streams(data: bytes) -> list[bytes]:
    out = []
    for m in re.finditer(rb"(?<!end)stream\r?\n", data):
        start = m.end()
        end = data.find(b"endstream", start)
        if end < 0:
            continue
        raw = data[start:end]
        try:
            raw = zlib.decompressobj().decompress(raw)
        except zlib.error:
            pass
        out.append(raw)
    return out


def pdf_text(data: bytes) -> str:
    """把 PDF 里的文字按 ToUnicode 映射还原（PDFBox 嵌入字体的写法：十六进制字形号 + ToUnicode）；标准字体的圆括号字符串按 latin-1。"""
    streams = _streams(data)
    cmap: dict[str, str] = {}
    for s in streams:
        if b"beginbfchar" in s or b"beginbfrange" in s:
            cmap.update(parse_cmap(s))
    width = len(next(iter(cmap))) if cmap else 4

    def hexs(h: bytes) -> str:
        t = re.sub(rb"\s+", b"", h).decode()
        if not cmap:
            return bytes.fromhex(t[: len(t) - len(t) % 2]).decode("latin-1")
        return "".join(cmap.get(t[i:i + width].upper(), "") for i in range(0, len(t) - width + 1, width))

    def tokens(blob: bytes) -> str:
        def lit(raw: bytes) -> str:
            t = _pdf_unescape(raw)
            # 嵌入字体（Identity-H）的圆括号字符串也是两字节字形号：按 ToUnicode 还原
            return hexs(t.encode("latin-1").hex().encode()) if cmap else t
        return "".join(hexs(m.group(1)) if m.group(1) is not None else lit(m.group(2))
                       for m in re.finditer(rb"<([0-9A-Fa-f\s]*)>|\(((?:[^()\\]|\\.)*)\)", blob, re.S))

    lines = []
    for s in streams:
        if b"beginbfchar" in s or b"beginbfrange" in s or (b"Tj" not in s and b"TJ" not in s):
            continue
        for m in re.finditer(rb"\[((?:[^\]\\]|\\.)*)\]\s*TJ|((?:<[0-9A-Fa-f\s]*>|\((?:[^()\\]|\\.)*\)))\s*(?:Tj|'|\")", s, re.S):
            lines.append(tokens(m.group(1) if m.group(1) is not None else m.group(2)))
    return "\n".join(lines)


def squash(s: str) -> str:
    return re.sub(r"\s+", "", s)


# ------------------------------------------------------------------ 上下文


class Ctx:
    def __init__(self, args, env: dict, out):
        self.args, self.env, self.out = args, env, out
        self.run = uuid.uuid4().hex[:6]
        self.site = (args.site or env.get("B2B_SITE") or DEFAULT_SITE).rstrip("/")
        self.admin_url = (args.admin or env.get("B2B_ADMIN") or DEFAULT_ADMIN).rstrip("/")
        self.mailpit = (args.mailpit or env.get("B2B_MAILPIT") or DEFAULT_MAILPIT).rstrip("/")
        self.state: dict = {}
        self.cleanups: list = []
        self._admin: AdminSession | None = None
        self.secrets_dir = Path(env.get("SHOP_SECRETS_DIR") or Path.home() / ".config" / "yuanyuan")

    def say(self, msg: str) -> None:
        print(msg, file=self.out, flush=True)

    # ---- 凭据与后台
    def credentials(self) -> tuple[str, str, str | None]:
        env = self.env
        file_vals: dict[str, str] = {}
        sf = self.secrets_dir / "dev.secrets"
        if sf.is_file():
            for line in sf.read_text().splitlines():
                k, _, v = line.partition("=")
                file_vals[k.strip()] = v.strip().strip("'\"")
        email = env.get("DEMO_ADMIN_EMAIL") or file_vals.get("BOOTSTRAP_ADMIN_EMAIL") or "admin@example.test"
        password = env.get("DEMO_ADMIN_PASSWORD") or file_vals.get("BOOTSTRAP_ADMIN_PASSWORD")
        if not password:
            raise ConfigError("缺少管理员密码：设 DEMO_ADMIN_PASSWORD，或在 dev.secrets 里放 BOOTSTRAP_ADMIN_PASSWORD")
        secret = env.get("DEMO_ADMIN_TOTP_SECRET")
        tf = Path(self.args.totp_file) if self.args.totp_file else self.secrets_dir / "dev-admin-totp"
        if not secret and tf.is_file():
            secret = tf.read_text().strip()
        if not secret and not env.get("B2B_DEMO_TOTP"):
            raise ConfigError("缺少 TOTP：设 DEMO_ADMIN_TOTP_SECRET、B2B_DEMO_TOTP，或 --totp-file")
        return email, password, secret

    def admin(self) -> AdminSession:
        if self._admin is None:
            email, password, secret = self.credentials()
            s = AdminSession(self.admin_url)
            st, r = _imp.post_login(s.a, email, password, self.env.get("B2B_DEMO_TOTP"), secret)
            if not 200 <= st < 300 or (r or {}).get("status") == "MFA_ENROLL_REQUIRED":
                raise StepFail(f"管理员登录失败：{st} {(r or {}).get('code') or (r or {}).get('status') or ''}".strip())
            self._admin = s
        return self._admin

    def adm(self, method: str, path: str, body=None, statuses=(200, 201, 204), idem: bool | None = None):
        """主管理员请求；会话过期（401）重新登录一次。"""
        for attempt in (0, 1):
            r = self.admin().req(method, path, body, idem)
            if r.status == 401 and attempt == 0:
                self._admin = None
                continue
            break
        expect_status(r, statuses, f"后台 {method} {path.split('?')[0]}")
        return r.json

    # ---- 站点
    def buyer(self, language: str = "en-US") -> Buyer:
        return Buyer(self.site, language)

    def config(self, b: Buyer | None = None) -> dict:
        r = (b or self.buyer()).get(f"{API}/config")
        expect_status(r, 200, "GET /config")
        return r.json

    def mail(self, to: str, subject_part: str, timeout: float | None = None) -> dict:
        return wait_mail(self.mailpit, to, subject_part, timeout or self.args.mail_timeout)

    # ---- 数据
    def need(self, key: str):
        if key not in self.state:
            raise Skip(f"依赖的数据「{key}」没有（前面的步骤没跑或失败）")
        return self.state[key]

    def new_buyer_identity(self, tag: str) -> dict:
        return {"email": f"demo-b2b-{self.run}-{tag}@example.test", "name": f"Demo Buyer {tag.upper()} {self.run}",
                "company": f"Demo Trading {self.run} {tag.upper()}"}

    def inquiry_body(self, who: dict, **over) -> dict:
        cfg = self.state.get("config") or {}
        b = {"type": "WHOLESALE", "company": who["company"], "contactName": who["name"], "email": who["email"],
             "phone": "+1 555 0100", "market": "United States", "productNote": "Enamel pin sets for spring retail",
             "quantityNote": "500 pcs per SKU", "message": f"Demo inquiry {self.run}: please quote MOQ and lead time.",
             "listingSlugs": [], "uploadTokens": [], "language": "en", "sourcePage": "/products/",
             "utm": {"source": "demo", "medium": "script", "campaign": f"b2b-step2-{self.run}"},
             "consentVersion": cfg.get("consentVersion") or "2026-11", "consent": True, "website": ""}
        if cfg.get("turnstileSiteKey"):
            b["turnstileToken"] = self.env.get("B2B_DEMO_TURNSTILE_TOKEN") or TURNSTILE_TEST_TOKEN
        b.update(over)
        return b

    def submit(self, b: Buyer, body: dict, key: str | None = None, headers: dict | None = None) -> Resp:
        h = {"Idempotency-Key": key or uuid.uuid4().hex}
        h.update(headers or {})
        r = b.post(f"{API}/inquiries", body, headers=h)
        if r.status == 429 and r.code == "COMMON_RATE_LIMITED":
            # 同 IP 10 分钟 20 次的窗口：连着跑两轮会撞上，按 Retry-After 等一次（上限 11 分钟）
            wait = float((r.json or {}).get("details", {}).get("retryAfterSeconds") or r.header("Retry-After") or 60) + 2
            if wait > 660:
                raise StepFail(f"询盘被限频 {wait:.0f}s（风控 velocity.B2B_INQUIRY 缺省 IP 10 分钟 5 条、24 小时 20 条）："
                               "演示前在后台「风控」把该键的阈值调高，演示后改回")
            self.say(f"  （询盘限频 429，等 {wait:.0f}s 后重试）")
            sleep(wait)
            r = b.post(f"{API}/inquiries", body, headers=h)
        return r

    def submit_ok(self, b: Buyer, body: dict, key: str | None = None) -> str:
        r = self.submit(b, body, key)
        expect_status(r, 201, "提交询盘")
        no = (r.json or {}).get("inquiryNo")
        expect(no, "回应里没有 inquiryNo")
        return no

    def find_opp(self, keyword: str, timeout: float = 30, who: AdminSession | None = None, expect_count: int | None = None) -> list[dict]:
        t0 = now()
        while True:
            q = f"/api/admin/v1/b2b/opportunities?keyword={urllib.parse.quote(keyword)}&size=50"
            if who is None:
                items = (self.adm("GET", q) or {}).get("items") or []
            else:
                r = who.req("GET", q)
                expect_status(r, 200, "商机列表")
                items = (r.json or {}).get("items") or []
            if items and (expect_count is None or len(items) >= expect_count):
                return items
            if now() - t0 >= timeout:
                return items
            sleep(2)

    def opp(self, no: str, who: AdminSession | None = None) -> dict:
        path = f"/api/admin/v1/b2b/opportunities/{no}"
        if who is None:
            return self.adm("GET", path)
        r = who.req("GET", path)
        expect_status(r, 200, f"商机 {no} 详情")
        return r.json


# ------------------------------------------------------------------ step2 各步

PREPARE = "/api/admin/v1/b2b"
FLAG_KEYS = ["b2b.inquiry", "b2b.account"]


def audit(c: Ctx, action: str, target_type: str | None = None, target_id: str | None = None) -> list[dict]:
    """按动作（可再按对象）取审计；多取几页内的最新记录，不依赖排序。"""
    q = f"action={urllib.parse.quote(action)}&size=100"
    if target_type:
        q += f"&targetType={urllib.parse.quote(target_type)}"
    if target_id:
        q += f"&targetId={urllib.parse.quote(str(target_id))}"
    return (c.adm("GET", f"/api/admin/v1/system/audit-logs?{q}") or {}).get("items") or []


def link_body(c: Ctx, email: str, language: str = "en") -> dict:
    b = {"email": email, "language": language}
    if (c.state.get("config") or {}).get("turnstileSiteKey"):
        b["turnstileToken"] = c.env.get("B2B_DEMO_TURNSTILE_TOKEN") or TURNSTILE_TEST_TOKEN
    return b


def s_preflight(c: Ctx) -> str:
    r = http_call("GET", c.site + "/", {}, None, 20)
    expect(r.status == 200, f"站点 {host_of(c.site)} 首页 → {r.status}（wrangler pages dev 起来了吗？scripts/b2b/run_local_site.sh）")
    cfg = c.buyer().get(f"{API}/config")
    expect(cfg.status in (200, 404), f"站点 /api/b2b/v1/config → {cfg.status} {cfg.code or ''}：Function 到后端不通（API_ORIGIN、转发容器、边缘密钥）")
    info = mp_json(c.mailpit, "/api/v1/info")
    expect(info is not None, "Mailpit 不可达")
    c.admin()
    roles = {x["roleId"]: x for x in c.adm("GET", "/api/admin/v1/system/roles")}
    for rid, label in (("32", "B2B 业务员"), ("33", "B2B 主管")):
        expect(rid in roles, f"预置角色 {rid}（{label}）不存在：dev 没部署步 2 的迁移")
    perms33 = set(roles["33"].get("permissions") or [])
    need = {"b2b:opportunity-lead", "b2b:contact"}
    expect("*" in perms33 or need <= perms33, f"角色 33 缺权限点 {sorted(need - perms33)}")
    listings = (c.adm("GET", f"{PREPARE}/listings?status=PUBLISHED&size=100") or {}).get("items") or []
    picked = []
    for l in listings:
        t = (l.get("content") or {}).get("title") or {}
        if l.get("slug") and t.get("en"):
            picked.append({"slug": l["slug"], "title": t["en"], "refNo": l.get("refNo")})
    expect(len(picked) >= 2, f"已发布的展示商品不足 2 个（{len(picked)}）")
    c.state["listings"] = picked[:2]
    return f"站点 {host_of(c.site)}、后台、Mailpit 可达；角色 32 / 33 在；选品 {picked[0]['slug']}、{picked[1]['slug']}"


def s_flags(c: Ctx) -> str:
    flags = {f["key"]: f for f in c.adm("GET", "/api/admin/v1/system/feature-flags")}
    missing = [k for k in FLAG_KEYS if k not in flags]
    expect(not missing, f"开关不存在：{missing}")
    notes = []
    off_first = not flags["b2b.inquiry"]["enabled"]
    if off_first:
        b = c.buyer()
        c.config(b)
        r = c.submit(b, c.inquiry_body(c.new_buyer_identity("off")))
        expect(r.status == 404, f"b2b.inquiry 关着时提交应 404，实际 {r.status}")
        notes.append("关着时提交 404")
    changed = []

    def restore():
        if c.args.keep or not changed:
            return
        cur = {f["key"]: f for f in c.adm("GET", "/api/admin/v1/system/feature-flags")}
        for k, orig in changed:
            c.adm("PUT", f"/api/admin/v1/system/feature-flags/{k}",
                  {"enabled": False, "rules": orig.get("rules"), "version": cur[k]["version"], "reason": f"b2b_flows {c.run} 恢复"})
    c.cleanups.append(restore)  # 先登记再改：中途失败也能恢复已改的
    for k in FLAG_KEYS:
        f = flags[k]
        if f["enabled"]:
            continue
        changed.append((k, f))
        c.adm("PUT", f"/api/admin/v1/system/feature-flags/{k}",
              {"enabled": True, "rules": f.get("rules"), "version": f["version"], "reason": f"b2b_flows {c.run}"})
        notes.append(f"{k} 已打开")
    t0 = now()
    while True:
        cfg = c.config()
        if cfg.get("inquiryEnabled") and cfg.get("accountEnabled"):
            break
        expect(now() - t0 < c.args.flag_wait, f"{c.args.flag_wait:g}s 内站点 /config 没反映开关（inquiryEnabled={cfg.get('inquiryEnabled')}）")
        sleep(3)
    return "；".join(notes or ["两个开关本来就开着"]) + f"，站点 /config 已反映（{now() - t0:.0f}s）"


def s_config(c: Ctx) -> str:
    b = c.buyer()
    cfg = c.config(b)
    for k in ("inquiryEnabled", "accountEnabled", "chatEnabled", "aiEnabled", "humanOnline", "signedIn"):
        expect(isinstance(cfg.get(k), bool), f"/config.{k} 不是布尔：{cfg.get(k)!r}")
    expect(cfg["inquiryEnabled"] and cfg["accountEnabled"], "开关没开")
    expect(cfg["signedIn"] is False, "新访客 signedIn 应为 false")
    expect(isinstance(cfg.get("uploadMaxBytes"), int) and cfg["uploadMaxBytes"] > 0, "uploadMaxBytes 不对")
    expect(isinstance(cfg.get("uploadMaxFiles"), int) and cfg["uploadMaxFiles"] >= 1, "uploadMaxFiles 不对")
    expect(cfg.get("consentVersion"), "缺 consentVersion")
    expect("XSRF-TOKEN" in b.cookies, "GET /config 没下发 XSRF-TOKEN Cookie（Function 丢了 Set-Cookie？）")
    c.state["config"] = cfg
    return (f"consentVersion={cfg['consentVersion']}，上传 ≤{cfg['uploadMaxBytes']} 字节 × {cfg['uploadMaxFiles']} 个，"
            f"turnstileSiteKey={'有' if cfg.get('turnstileSiteKey') else '无'}，XSRF Cookie 已下发")


def upload(c: Ctx, b: Buyer, name: str, ctype: str, data: bytes) -> Resp:
    fields = {}
    cfg = c.state.get("config") or {}
    if cfg.get("turnstileSiteKey") and "SHOP_B2B_SID" not in b.cookies:
        fields["turnstileToken"] = c.env.get("B2B_DEMO_TURNSTILE_TOKEN") or TURNSTILE_TEST_TOKEN
    ct, body = multipart(fields, [("file", name, ctype, data)])
    return b.request("POST", f"{API}/uploads", data=body, ctype=ct, timeout=120)


def s_uploads(c: Ctx) -> str:
    cfg = c.need("config")
    b = c.buyer()
    c.config(b)
    good = {"pdf": ("quote-request.pdf", "application/pdf", make_pdf()),
            "png": ("logo.png", "image/png", make_png()),
            "docx": ("spec.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", make_docx())}
    tokens = {}
    for k, (name, ct, data) in good.items():
        r = upload(c, b, name, ct, data)
        expect_status(r, 201, f"上传 {name}")
        j = r.json or {}
        expect(j.get("uploadToken") and j.get("fileName") == name and j.get("size") == len(data), f"上传 {name} 回应不对：{j}")
        tokens[k] = j["uploadToken"]
    bad = [("invoice.pdf", "application/pdf", b"MZ\x90\x00 this is not a pdf, just text pretending ........"),
           ("photo.png", "image/png", b"<html><script>alert(1)</script></html> padding padding"),
           ("sheet.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", make_docx(False)),
           ("macro.exe", "application/pdf", b"MZ" + b"\x00" * 64)]
    for name, ct, data in bad:
        r = upload(c, b, name, ct, data)
        expect_status(r, 400, f"伪装文件 {name}", "B2B_UPLOAD_TYPE")
    big = b"%PDF-1.4\n" + b"\x00" * cfg["uploadMaxBytes"]
    r = upload(c, b, "big.pdf", "application/pdf", big)
    expect_status(r, 413, "超限文件", "B2B_UPLOAD_TOO_LARGE")
    c.state["tokens"] = tokens
    c.state["files"] = {k: v[2] for k, v in good.items()}
    c.state["file_names"] = {k: v[0] for k, v in good.items()}
    return f"PDF / PNG / DOCX 正常；{len(bad)} 个伪装文件 400 B2B_UPLOAD_TYPE；{cfg['uploadMaxBytes'] + 9} 字节 413 B2B_UPLOAD_TOO_LARGE"


def s_inquiry(c: Ctx) -> str:
    tokens = c.need("tokens")
    lst = c.need("listings")
    who = c.new_buyer_identity("a")
    b = c.buyer()
    c.config(b)
    body = c.inquiry_body(who, listingSlugs=[x["slug"] for x in lst], uploadTokens=list(tokens.values()))
    key = uuid.uuid4().hex
    no = c.submit_ok(b, body, key)
    expect(re.match(r"^[A-Za-z0-9-]{4,}$", no), f"询盘号形状不对：{no}")
    again = c.submit_ok(b, body, key)
    expect(again == no, f"同键同内容重放应回同一号：{no} vs {again}")
    # 重放不看人机验证令牌、来源页、UTM：换掉再来也是同一号
    replay = dict(body, sourcePage="/other", utm={"source": "x"}, language="zh")
    replay.pop("turnstileToken", None)
    expect(c.submit_ok(c.buyer(), replay, key) == no, "换网络（新会话）与非内容字段后重放应同号")
    r = c.submit(b, dict(body, message=body["message"] + " (changed)"), key)
    expect_status(r, 422, "同键换内容", "COMMON_IDEMPOTENCY_KEY_REUSED")
    r = b.post(f"{API}/inquiries", body)
    expect_status(r, 400, "缺 Idempotency-Key", "COMMON_INVALID_ARGUMENT")
    r = c.submit(b, body, "short")
    expect_status(r, 400, "坏 Idempotency-Key", "COMMON_INVALID_ARGUMENT")
    r = c.submit(b, c.inquiry_body(c.new_buyer_identity("bad"), consent=False))
    expect_status(r, 400, "未勾选同意", "COMMON_INVALID_ARGUMENT")
    # 用过的上传令牌不能再用
    r = c.submit(b, c.inquiry_body(c.new_buyer_identity("bad2"), uploadTokens=[tokens["pdf"]]))
    expect_status(r, 400, "用过的上传令牌", "B2B_UPLOAD_INVALID")
    # honeypot：回成功的形状，不落库、不发信
    bot = c.new_buyer_identity("bot")
    r = c.submit(c.buyer(), c.inquiry_body(bot, website="https://spam.example.test"))
    expect_status(r, 201, "honeypot")
    decoy = (r.json or {}).get("inquiryNo")
    expect(decoy, "honeypot 回应里没有询盘号")
    c.state["a"] = {**who, "inquiryNo": no, "buyer": b, "key": key, "body": body}
    c.state["bot"] = {**bot, "inquiryNo": decoy}
    return f"{no}：同键重放同号（含换会话、换非内容字段）、换内容 422、缺键 / 坏键 / 未同意 400、用过的令牌 400；honeypot 回 {decoy}"


def s_double_click(c: Ctx) -> str:
    who = c.new_buyer_identity("d")
    b = c.buyer()
    c.config(b)
    body = c.inquiry_body(who, message=f"Double click {c.run}")
    key = uuid.uuid4().hex
    barrier = threading.Barrier(2)

    def go():
        barrier.wait(10)
        return c.submit(b, body, key)
    with concurrent.futures.ThreadPoolExecutor(2) as ex:
        rs = [f.result() for f in [ex.submit(go), ex.submit(go)]]
    sts = sorted(r.status for r in rs)
    expect(all(s in (201, 409) for s in sts) and 201 in sts, f"并发两次应是 201 与（201 或 409 处理中），实际 {sts} {[r.code for r in rs]}")
    nos = {r.json["inquiryNo"] for r in rs if r.status == 201}
    expect(len(nos) == 1, f"两次 201 应是同一个号：{nos}")
    no = nos.pop()
    expect(c.submit_ok(b, body, key) == no, "之后再重放应是同一个号")
    c.find_opp(who["company"], expect_count=1)
    sleep(2)  # 若有第二条，让它有时间出现
    items = c.find_opp(who["company"])
    expect(len(items) == 1, f"后台应只有一条商机，实际 {len(items)}")
    d = c.opp(items[0]["opportunityNo"])
    expect(len(d["inquiries"]) == 1, f"该商机应只有一条询盘，实际 {len(d['inquiries'])}")
    c.state["d"] = {**who, "inquiryNo": no}
    return f"并发 {sts}，同一个号 {no}，后台一条商机一条询盘"


def s_confirm_login(c: Ctx) -> str:
    a = c.need("a")
    anon = c.buyer()
    r = anon.get(f"{API}/me")
    expect_status(r, 401, "未登录 /me", "COMMON_UNAUTHENTICATED")
    mail = c.mail(a["email"], a["inquiryNo"])
    text = mail.get("Text") or ""
    expect(a["inquiryNo"] in text, "确认信里没有询盘号")
    items_hit = [x for x in c.need("listings") if x["title"] in text or (x.get("refNo") and x["refNo"] in text)]
    token = link_token(text)
    b = a["buyer"]  # 提交询盘的那个浏览器
    r = b.post(f"{API}/auth/consume", {"token": token})
    expect_status(r, 200, "consume 确认链接")
    expect((r.json or {}).get("displayName"), "consume 没回 displayName")
    me = b.get(f"{API}/me")
    expect_status(me, 200, "GET /me")
    expect(me.json.get("email", "").lower() == a["email"].lower(), "/me 的邮箱不是提交时的邮箱")
    expect(me.json.get("company") == a["company"], f"/me 公司不对：{me.json.get('company')}")
    lst = b.get(f"{API}/me/inquiries")
    expect_status(lst, 200, "GET /me/inquiries")
    row = next((x for x in lst.json["items"] if x["inquiryNo"] == a["inquiryNo"]), None)
    expect(row is not None, "我的询盘里没有刚提交的")
    expect(row["status"] == "RECEIVED" and row["hasQuote"] is False, f"新询盘应是 RECEIVED 且没有报价：{row['status']} {row['hasQuote']}")
    det = b.get(f"{API}/me/inquiries/{a['inquiryNo']}")
    expect_status(det, 200, "GET /me/inquiries/{no}")
    d = det.json
    expect(sorted(i["slug"] for i in d["items"]) == sorted(x["slug"] for x in c.need("listings")), "询盘详情里的商品与选品清单不一致")
    expect(sorted(x["fileName"] for x in d["attachments"]) == sorted(c.need("file_names").values()), f"附件不对：{d['attachments']}")
    # 同一链接重放：用过即失效，且不动现有会话
    r = b.post(f"{API}/auth/consume", {"token": token})
    expect_status(r, 400, "同一链接重放（原浏览器）", "B2B_LINK_INVALID")
    expect_status(b.get(f"{API}/me"), 200, "令牌无效时现有会话应保留")
    r = c.buyer().post(f"{API}/auth/consume", {"token": token})
    expect_status(r, 400, "同一链接重放（新浏览器）", "B2B_LINK_INVALID")
    r = c.buyer().post(f"{API}/auth/consume", {"token": secrets.token_urlsafe(32)})
    expect_status(r, 400, "乱令牌", "B2B_LINK_INVALID")
    expect_status(anon.get(f"{API}/me/inquiries"), 401, "未登录 /me/inquiries")
    return (f"确认信含询盘号（商品行{'含' if items_hit else '未识别到'}标题）；consume → /me 邮箱与公司正确；"
            f"我的询盘 RECEIVED，商品 2、附件 3；链接重放（两个浏览器）与乱令牌 400 B2B_LINK_INVALID，未登录 401（过期口径只验已用）")


def s_staff(c: Ctx) -> str:
    c.admin()
    roles = ("32", "32", "33")
    labels = ("sales1", "sales2", "lead")
    made = {}
    for label, role in zip(labels, roles):
        email = f"demo-b2b-{label}-{c.run}@example.test"
        name = f"Demo {label} {c.run}"
        created = c.adm("POST", "/api/admin/v1/system/accounts", {"loginEmail": email, "name": name, "roleIds": [role]})
        acct = created["accountId"]
        initial = created["initialPassword"]
        if not c.args.keep:
            c.cleanups.append(lambda acct=acct: c.adm("POST", f"/api/admin/v1/system/accounts/{acct}/disable", idem=False))
        s = AdminSession(c.admin_url, label)
        st, first = s.a.request("POST", "/api/admin/v1/auth/login", {"email": email, "password": initial}, check=False)
        expect(st == 200 and (first or {}).get("status") == "MFA_ENROLL_REQUIRED", f"{label} 首次登录应要求绑定 TOTP：{st} {(first or {}).get('code') or (first or {}).get('status')}")
        secret = first["totpSecret"]
        st, r = s.a.request("POST", "/api/admin/v1/auth/mfa/enroll", {"enrollToken": first["enrollToken"], "totp": totp(secret)}, check=False)
        expect(200 <= st < 300, f"{label} 绑定 TOTP 失败：{st} {(r or {}).get('code')}")
        st, sess = s.a.request("GET", "/api/admin/v1/session", check=False)
        if (sess or {}).get("mustChangePassword"):
            st, r = s.a.request("POST", "/api/admin/v1/auth/password",
                                {"currentPassword": initial, "newPassword": new_password()}, check=False)
            expect(200 <= st < 300, f"{label} 改初始密码失败：{st} {(r or {}).get('code')}")
        made[label] = {"id": acct, "name": name, "session": s, "email": email}
    c.state["staff"] = made
    return "建 sales1、sales2（角色 32）与 lead（33）：随机口令、绑定 TOTP、改初始密码；结束时停用（--keep 保留）"


def s_backoffice(c: Ctx) -> str:
    a = c.need("a")
    st = c.need("staff")
    s1, s2, lead = st["sales1"], st["sales2"], st["lead"]
    items = c.find_opp(a["company"])
    expect(len(items) == 1, f"后台应有 1 条商机（公司 {a['company']}），实际 {len(items)}")
    no = items[0]["opportunityNo"]
    # honeypot：提交过去这么久了，后台不该有它（公司与询盘号都查），邮箱也没收到信
    bot = c.need("bot")
    expect(not c.find_opp(bot["company"], timeout=0), "honeypot 的询盘落库了（按公司查到）")
    expect(not c.find_opp(bot["inquiryNo"], timeout=0), "honeypot 的诱饵询盘号在后台查得到")
    expect(not mp_messages(c.mailpit, bot["email"]), "honeypot 的邮箱收到了信")
    d = c.opp(no)
    expect(d["status"] == "NEW", f"新商机应是 NEW：{d['status']}")
    expect(any(i["inquiryNo"] == a["inquiryNo"] for i in d["inquiries"]), "商机里没有这条询盘")
    notes = [f"商机 {no} 状态 NEW 队列 {d['queue']}", "honeypot 不落库不发信"]
    # 转交给 sales1（dev 可能已有别的业务员，轮转不一定落到演示账号上）
    staff_list = c.adm("GET", f"{PREPARE}/assignable-staff")
    ids = {x["id"] for x in staff_list}
    expect(s1["id"] in ids and s2["id"] in ids and lead["id"] in ids, f"演示员工不在可转交名单里：{[x['name'] for x in staff_list]}")
    if (d.get("owner") or {}).get("id") != s1["id"]:
        c.adm("POST", f"{PREPARE}/opportunities/{no}/transfer", {"version": d["version"], "staffId": s1["id"], "note": "b2b_flows 演示"})
        notes.append("转交 sales1")
    # sales2 看不到（404），列表里也没有
    r = s2["session"].req("GET", f"{PREPARE}/opportunities/{no}")
    expect_status(r, 404, "sales2 看别人的商机", "B2B_NOT_FOUND")
    lst = s2["session"].req("GET", f"{PREPARE}/opportunities?keyword={urllib.parse.quote(a['company'])}")
    expect_status(lst, 200, "sales2 商机列表")
    expect(not (lst.json or {}).get("items"), "sales2 的列表里不该有别人的商机")
    d = c.opp(no, s1["session"])
    expect((d["owner"] or {}).get("id") == s1["id"], "负责人不是 sales1")
    expect("NOTE" in d["actions"] and "QUOTE" in d["actions"], f"sales1 的动作不全：{d['actions']}")
    ct = d["contacts"][0]
    expect(ct["email"].lower() != a["email"].lower() and a["email"].split("@")[0].lower() not in ct["email"].lower(),
           f"联系方式应掩码：{ct['email']}")
    expect(a["name"] not in json.dumps(d, ensure_ascii=False), "详情里不该有联系人姓名明文")
    expect(ct["verified"] is True, "买家已点确认链接，邮箱应是已验证")
    expect(len(d["inquiries"][0]["attachments"]) == 3 and len(d["inquiries"][0]["items"]) == 2, "详情里应有 3 个附件与 2 个商品")
    # 查看联系方式：要理由，留痕
    r = s1["session"].req("POST", f"{PREPARE}/opportunities/{no}/contact/reveal", {}, idem=False)
    expect(r.status == 400, f"reveal 缺理由应 400，实际 {r.status}")
    r = s1["session"].req("POST", f"{PREPARE}/opportunities/{no}/contact/reveal", {"reason": "b2b_flows 演示：核对买家邮箱"}, idem=False)
    expect_status(r, 200, "reveal")
    expect(r.json["email"].lower() == a["email"].lower() and r.json["name"] == a["name"], "reveal 的明文与提交时不一致")
    mine = [x for x in audit(c, "b2b:contact:view", "b2b_contact", ct["contactId"]) if x["accountId"] == s1["id"]]
    expect(mine, "审计里没有 sales1 对该联系人的 b2b:contact:view")
    # 附件下载：先写审计，内容与上传一致
    att = d["inquiries"][0]["attachments"]
    pdf_att = next(x for x in att if x["fileName"].endswith(".pdf"))
    r = s1["session"].raw("GET", f"{PREPARE}/opportunities/{no}/attachments/{pdf_att['attachmentId']}")
    expect(r.status == 200 and r.body == c.state["files"]["pdf"], f"附件下载内容与上传不一致（{r.status}，{len(r.body)} 字节）")
    expect("attachment" in r.header("Content-Disposition").lower(), "附件应以 attachment 下发")
    expect(any(x["accountId"] == s1["id"] for x in audit(c, "b2b:attachment:download")), "审计里没有 sales1 的附件下载")
    # 跟进：备注、定跟进、推进状态
    sess = s1["session"]
    r = sess.req("POST", f"{PREPARE}/opportunities/{no}/notes", {"text": f"演示备注 {c.run}：已电话联系，等买家发规格"})
    expect_status(r, (200, 201), "记备注")
    d = c.opp(no, sess)
    when = (datetime.datetime.utcnow() + datetime.timedelta(days=2)).strftime("%Y-%m-%dT%H:%M:%SZ")
    r = sess.req("POST", f"{PREPARE}/opportunities/{no}/follow-up", {"version": d["version"], "nextFollowAt": when})
    expect_status(r, (200, 201), "定下次跟进")
    d = c.opp(no, sess)
    expect(d["nextFollowAt"], "下次跟进时间没有记上")
    if d["status"] == "NEW":
        expect("FOLLOWING" in d["targets"], f"NEW 应能推进到 FOLLOWING：{d['targets']}")
        r = sess.req("POST", f"{PREPARE}/opportunities/{no}/status", {"version": d["version"], "status": "FOLLOWING"})
        expect_status(r, (200, 201), "推进到 FOLLOWING")
        d = c.opp(no, sess)
    types = {t["type"] for t in d["timeline"]}
    expect(d["status"] == "FOLLOWING" and {"NOTE", "FOLLOW_UP", "STATUS"} <= types, f"跟进后的时间线不全：{d['status']} {sorted(types)}")
    expect(d["firstFollowedAt"], "首次跟进时间没有记上")
    c.state["opp_a"] = no
    notes.append("sales2 看不到（详情 404、列表空）；联系方式掩码；reveal 要理由并进审计；附件下载一致并进审计；备注、定跟进、推进 FOLLOWING，时间线齐")
    return "；".join(notes)


def s_quote(c: Ctx) -> str:
    a, st, no = c.need("a"), c.need("staff"), c.need("opp_a")
    sess = st["sales1"]["session"]
    valid = (datetime.datetime.utcnow().date() + datetime.timedelta(days=30)).isoformat()
    lines = [{"title": "Enamel pin set (demo)", "quantity": 500, "unit": "pcs", "unitPrice": "1.2500"},
             {"title": "Custom gift box (demo)", "quantity": 1000, "unit": "pcs", "unitPrice": "0.3333"}]
    content = {"currency": "USD", "tradeTerms": "FOB Ningbo", "validUntil": valid, "leadTime": "25 days after deposit",
               "paymentTerms": "30% deposit, 70% before shipment", "remark": f"b2b_flows {c.run}", "lines": lines}
    # 草稿
    r = sess.req("POST", f"{PREPARE}/opportunities/{no}/quotes", content)
    expect_status(r, (200, 201), "建报价草稿")
    q = r.json
    qno = q["quoteNo"]
    expect(q["total"]["amount"] == "958.30" and q["total"]["currency"] == "USD", f"合计应是 958.30 USD（500×1.25 + 1000×0.3333）：{q['total']}")
    expect(q["sent"] is False and q["editable"] is True, "草稿应可编辑、未发送")
    r = sess.req("POST", f"{PREPARE}/opportunities/{no}/quotes", content)
    expect_status(r, 409, "同一商机第二份草稿", "B2B_QUOTE_DRAFT_EXISTS")
    r = sess.raw("GET", f"{PREPARE}/opportunities/{no}/quotes/{qno}/pdf")
    expect(r.status == 200 and r.body.startswith(b"%PDF") and "pdf" in r.header("Content-Type").lower(), f"草稿 PDF 不对：{r.status} {r.header('Content-Type')}")
    # 改草稿（改一个单价）→ 合计重算
    lines2 = [dict(lines[0], unitPrice="1.4000"), lines[1]]
    r = sess.req("PUT", f"{PREPARE}/opportunities/{no}/quotes/{qno}", dict(content, lines=lines2, version=q["version"]))
    expect_status(r, 200, "改草稿")
    q = r.json
    expect(q["total"]["amount"] == "1033.30", f"改价后合计应是 1033.30：{q['total']['amount']}")
    # 缺贸易术语不能发（草稿允许先留空）
    bad = sess.req("PUT", f"{PREPARE}/opportunities/{no}/quotes/{qno}", dict(content, lines=lines2, tradeTerms="", version=q["version"]))
    incomplete = ""
    if bad.status == 200:
        r = sess.req("POST", f"{PREPARE}/opportunities/{no}/quotes/{qno}/send", {"version": bad.json["version"]})
        expect_status(r, 422, "缺贸易术语发送", "B2B_QUOTE_INCOMPLETE")
        r = sess.req("PUT", f"{PREPARE}/opportunities/{no}/quotes/{qno}", dict(content, lines=lines2, version=bad.json["version"]))
        expect_status(r, 200, "补回贸易术语")
        q = r.json
        incomplete = "，缺贸易术语发送 422"
    # 发送
    r = sess.req("POST", f"{PREPARE}/opportunities/{no}/quotes/{qno}/send", {"version": q["version"]})
    expect_status(r, 200, "发送报价")
    sent = r.json
    expect(sent["sent"] is True and sent["sentAt"] and sent["editable"] is False, "发送后应锁定")
    r = sess.req("PUT", f"{PREPARE}/opportunities/{no}/quotes/{qno}", dict(content, lines=lines2, version=sent["version"]))
    expect_status(r, 409, "发送后修改", "B2B_QUOTE_LOCKED")
    d = c.opp(no, sess)
    expect(d["status"] == "QUOTED", f"发送后商机状态应是 QUOTED：{d['status']}")
    expect(any(t["type"] == "QUOTE" for t in d["timeline"]), "时间线没有报价事件")
    # 买家邮件
    mail = c.mail(a["email"], qno)
    expect(qno in (mail.get("Text") or "") or qno in (mail.get("Subject") or ""), "报价邮件里没有报价号")
    # 买家看到报价
    b = a["buyer"]
    det = b.get(f"{API}/me/inquiries/{a['inquiryNo']}")
    expect_status(det, 200, "买家看询盘详情")
    expect(det.json["status"] == "QUOTED", f"买家看到的状态应是 QUOTED：{det.json['status']}")
    bq = next((x for x in det.json["quotes"] if x["quoteNo"] == qno), None)
    expect(bq is not None, "买家的询盘里没有这份报价")
    expect("1033.3" in json.dumps(bq["total"]), f"买家看到的合计不对：{bq}")
    row = next(x for x in b.get(f"{API}/me/inquiries").json["items"] if x["inquiryNo"] == a["inquiryNo"])
    expect(row["hasQuote"] is True and row["status"] == "QUOTED", f"列表里应 hasQuote 且 QUOTED：{row}")
    pdf = b.get(bq["pdfUrl"], timeout=120)
    expect(pdf.status == 200 and pdf.body.startswith(b"%PDF") and b"%%EOF" in pdf.body[-64:], f"买家下载 PDF 不对：{pdf.status} {len(pdf.body)} 字节")
    expect("pdf" in pdf.header("Content-Type").lower() and "attachment" in pdf.header("Content-Disposition").lower(), "PDF 应以 attachment 下发")
    text = pdf_text(pdf.body)
    flat = squash(text).replace(",", "")
    note = ""
    wants = (qno, a["company"], "Enamel pin set", "FOB Ningbo", "1033.30")
    hits = [w for w in wants if squash(w) in flat]
    if hits:
        missing = [w for w in wants if w not in hits]
        expect(not missing, f"PDF 文本里没有 {missing}：{text[:200]!r}")
        for banned in (a["email"], a["name"]):
            expect(squash(banned) not in flat, "PDF 里不该有联系人邮箱或姓名")
    else:
        raise StepFail(f"PDF 文本提取没有得到报价号等内容（提取器已对真实样张验证过，说明 PDF 内容不对）：{text[:200]!r}")
    adm_pdf = sess.raw("GET", f"{PREPARE}/opportunities/{no}/quotes/{qno}/pdf")
    expect(adm_pdf.status == 200 and adm_pdf.body.startswith(b"%PDF"), "后台下载已发送报价 PDF 失败")
    same = squash(pdf_text(adm_pdf.body)).replace(",", "") == flat
    c.state["quote"] = {"quoteNo": qno, "pdfUrl": bq["pdfUrl"]}
    return (f"报价 {qno}：合计 958.30 → 改价 1033.30（后端算），第二份草稿 409{incomplete}，发送后锁定 409；商机 QUOTED；"
            f"买家邮件到、买家看到报价并下载 PDF（{len(pdf.body)} 字节，%PDF）{'，文本含报价号、公司、品名、贸易术语、合计' if hits else ''}"
            f"，后台与买家两份{'文本一致' if same else '文本不一致（核对）'}{note}")


def s_other_buyer(c: Ctx) -> str:
    a, q = c.need("a"), c.need("quote")
    who = c.new_buyer_identity("c")
    b = c.buyer()
    c.config(b)
    no = c.submit_ok(b, c.inquiry_body(who, listingSlugs=[c.need("listings")[0]["slug"]]))
    token = link_token(c.mail(who["email"], no)["Text"])
    expect_status(b.post(f"{API}/auth/consume", {"token": token}), 200, "买家 C 登录")
    own = b.get(f"{API}/me/inquiries/{no}")
    expect_status(own, 200, "买家 C 看自己的询盘")
    other = b.get(f"{API}/me/inquiries/{a['inquiryNo']}")
    expect_status(other, 404, "买家 C 看别人的询盘")
    pdf = b.get(q["pdfUrl"])
    expect_status(pdf, 404, "买家 C 下别人的报价 PDF")
    c.state["c"] = {**who, "inquiryNo": no, "buyer": b}
    return f"买家 C（{no}）能看自己的；别人的询盘 404、别人的报价 PDF 404"


def s_relogin(c: Ctx) -> str:
    a = c.need("a")
    b = a["buyer"]
    r = b.post(f"{API}/auth/logout")
    expect_status(r, 204, "退出")
    expect_status(b.get(f"{API}/me"), 401, "退出后 /me")
    r = b.post(f"{API}/auth/link", link_body(c, a["email"]))
    expect_status(r, 202, "要登录链接")
    expect(isinstance((r.json or {}).get("cooldownSeconds"), int), "没回 cooldownSeconds")
    mail = c.mail(a["email"], "sign-in link")
    token = link_token(mail["Text"])
    r = b.post(f"{API}/auth/consume", {"token": token})
    expect_status(r, 200, "登录链接登录")
    expect_status(b.get(f"{API}/me/inquiries/{a['inquiryNo']}"), 200, "重新登录后仍能看到询盘")
    r = c.buyer().post(f"{API}/auth/consume", {"token": token})
    expect_status(r, 400, "登录链接重放", "B2B_LINK_INVALID")
    # 冷却：紧接着再要一次，回 202 但不再发
    r = c.buyer().post(f"{API}/auth/link", link_body(c, a["email"]))
    expect_status(r, 202, "冷却内再要登录链接")
    sleep(c.args.cooldown_check)
    n = count_mails(c.mailpit, a["email"], "sign-in link")
    expect(n == 1, f"60 秒冷却内不应再发登录链接，收到 {n} 封")
    # 不存在的邮箱：同样 202，不发信
    ghost = f"demo-b2b-{c.run}-ghost@example.test"
    r = c.buyer().post(f"{API}/auth/link", link_body(c, ghost))
    expect_status(r, 202, "未登记邮箱要登录链接")
    sleep(c.args.cooldown_check)
    expect(not mp_messages(c.mailpit, ghost), "未登记的邮箱不该收到信")
    return "退出 → 401；登录链接 → 邮件 → 登录；重放 400；冷却内不重复发；未登记邮箱同样 202 且不发信"


def s_merge(c: Ctx) -> str:
    lead = c.need("staff")["lead"]["session"]
    who = c.new_buyer_identity("m")
    b = c.buyer("zh-CN")
    c.config(b)
    n1 = c.submit_ok(b, c.inquiry_body(who, language="zh", message=f"第一条：想了解起订量 {c.run}",
                                       listingSlugs=[c.need("listings")[0]["slug"]]))
    n2 = c.submit_ok(b, c.inquiry_body(who, language="zh", message=f"第二条：补充交期问题 {c.run}",
                                       listingSlugs=[c.need("listings")[1]["slug"]]))
    expect(n1 != n2, "两条不同内容的询盘应是两个号")
    zh = c.mail(who["email"], "已收到您的询盘")
    expect(zh and "您好" in (zh.get("Text") or ""), "中文询盘的确认信应是中文")
    items = c.find_opp(who["company"], who=lead, expect_count=2)
    expect(len(items) == 2, f"两条询盘应是两条商机，实际 {len(items)}")
    older, newer = sorted(items, key=lambda x: x["createdAt"])
    keep = c.opp(older["opportunityNo"], lead)
    expect(any(d["opportunityNo"] == newer["opportunityNo"] for d in keep["duplicates"]), "保留的商机详情里应列出重复的那条")
    r = lead.req("POST", f"{PREPARE}/opportunities/{older['opportunityNo']}/merge",
                 {"version": keep["version"], "sourceNo": newer["opportunityNo"]})
    expect_status(r, (200, 201), "合并")
    left = (lead.req("GET", f"{PREPARE}/opportunities?keyword={urllib.parse.quote(who['company'])}").json or {}).get("items") or []
    expect([x["opportunityNo"] for x in left] == [older["opportunityNo"]], f"合并后列表只该剩保留的一条：{[x['opportunityNo'] for x in left]}")
    allx = (lead.req("GET", f"{PREPARE}/opportunities?keyword={urllib.parse.quote(who['company'])}&includeMerged=true").json or {}).get("items") or []
    expect(len(allx) == 2, "includeMerged 应看到两条")
    src = next(x for x in allx if x["opportunityNo"] == newer["opportunityNo"])
    expect(src["mergedInto"] == older["opportunityNo"], f"被并的应指向保留的：{src['mergedInto']}")
    keep = c.opp(older["opportunityNo"], lead)
    expect(len(keep["inquiries"]) == 2 and newer["opportunityNo"] in keep["mergedFrom"], "保留的商机应带两条询盘并记录来源")
    expect(any(t["type"] == "MERGED" for t in keep["timeline"]), "时间线没有 MERGED")
    c.state["m"] = {**who, "keep": older["opportunityNo"]}
    return f"{n1}、{n2} 两条商机，中文确认信；主管合并 {newer['opportunityNo']} → {older['opportunityNo']}：默认列表只剩一条，includeMerged 两条，来源可追溯"


def s_csv_export(c: Ctx) -> str:
    a = c.need("a")
    lead = c.need("staff")["lead"]
    sales2 = c.need("staff")["sales2"]
    kw = urllib.parse.quote(a["company"])
    r = lead["session"].raw("GET", f"{PREPARE}/opportunities.csv?keyword={kw}")
    expect(r.status == 200 and "csv" in r.header("Content-Type").lower(), f"CSV 导出失败：{r.status} {r.header('Content-Type')}")
    text = r.text
    expect(c.need("opp_a") in text, "CSV 里没有商机号")
    expect(a["email"].lower() not in text.lower() and a["name"] not in text, "CSV 里不该有邮箱或姓名明文")
    r = lead["session"].req("POST", f"{PREPARE}/opportunities/export", {"keyword": a["company"]}, idem=False)
    expect(r.status == 400, f"明文导出缺理由应 400，实际 {r.status}")
    r = lead["session"].raw("POST", f"{PREPARE}/opportunities/export", {"keyword": a["company"], "reason": "b2b_flows 演示：核对导出"})
    expect(r.status == 200 and a["email"].lower() in r.text.lower(), f"明文导出应含邮箱：{r.status}")
    aud = audit(c, "b2b:contact:export")
    expect(any(x["accountId"] == lead["id"] for x in aud), "审计里没有明文导出")
    # 范围：业务员有 b2b:contact，但只能导出自己看得到的；sales2 看不到 A，导出里不该有 A 的明文
    r = sales2["session"].raw("POST", f"{PREPARE}/opportunities/export", {"keyword": a["company"], "reason": "b2b_flows 范围核对"})
    expect(r.status == 200, f"sales2 带理由的明文导出应 200（内容只含其可见范围）：{r.status}")
    expect(a["email"].lower() not in r.text.lower() and c.need("opp_a") not in r.text, "sales2 的导出里出现了别人的商机")
    return "CSV 只有掩码（无邮箱、姓名）；明文导出缺理由 400、有理由含邮箱并进审计；sales2 的导出不含别人的商机"


def s_anonymize(c: Ctx) -> str:
    cc = c.need("c")
    lead = c.need("staff")["lead"]["session"]
    sales1 = c.need("staff")["sales1"]["session"]
    items = c.find_opp(cc["company"], who=lead)
    expect(len(items) == 1, f"买家 C 应有 1 条商机，实际 {len(items)}")
    no = items[0]["opportunityNo"]
    d = c.opp(no, lead)
    cid = d["contacts"][0]["contactId"]
    r = sales1.req("POST", f"{PREPARE}/contacts/{cid}/anonymize", {"reason": "b2b_flows 越权尝试"}, idem=False)
    expect(r.status in (403, 404), f"业务员匿名化应被拒（403）：{r.status}")
    expect_status(cc["buyer"].get(f"{API}/me"), 200, "匿名化前买家 C 的会话有效")
    r = lead.req("POST", f"{PREPARE}/contacts/{cid}/anonymize", {"reason": "b2b_flows 演示：买家要求删除"}, idem=False)
    expect_status(r, (200, 201), "匿名化")
    first = r.json
    expect(first["alreadyAnonymized"] is False and first["inquiries"] >= 1, f"匿名化回应不对：{first}")
    r = lead.req("POST", f"{PREPARE}/contacts/{cid}/anonymize", {"reason": "b2b_flows 重复"}, idem=False)
    expect_status(r, (200, 201), "再次匿名化")
    expect(r.json["alreadyAnonymized"] is True, "再次匿名化应幂等（alreadyAnonymized）")
    expect_status(cc["buyer"].get(f"{API}/me"), 401, "匿名化后买家 C 的会话应立即失效")
    expect_status(cc["buyer"].get(f"{API}/me/inquiries"), 401, "匿名化后 /me/inquiries")
    r = lead.req("POST", f"{PREPARE}/opportunities/{no}/contact/reveal", {"reason": "b2b_flows 匿名化后查看"}, idem=False)
    expect_status(r, 422, "匿名化后 reveal", "B2B_CONTACT_ANONYMIZED")
    d = c.opp(no, lead)
    dump = json.dumps(d, ensure_ascii=False).lower()
    for plain in (cc["email"].lower(), cc["name"].lower()):
        expect(plain not in dump, "匿名化后商机详情里还能查到明文")
    expect(d["contacts"][0]["anonymized"] is True, "联系人卡片应标已匿名化")
    csv = lead.raw("GET", f"{PREPARE}/opportunities.csv?keyword={urllib.parse.quote(cc['company'])}&includeMerged=true").text.lower()
    expect(cc["email"].lower() not in csv and cc["name"].lower() not in csv, "匿名化后 CSV 里还有明文")
    expect(audit(c, "b2b:contact:anonymize", "b2b_contact", cid), "审计里没有该联系人的匿名化记录")
    # 想再登录：同样 202，但不再有信
    before = count_mails(c.mailpit, cc["email"], "sign-in link")
    r = c.buyer().post(f"{API}/auth/link", link_body(c, cc["email"]))
    expect_status(r, 202, "匿名化后要登录链接")
    sleep(c.args.cooldown_check)
    expect(count_mails(c.mailpit, cc["email"], "sign-in link") == before, "匿名化后不该再发登录链接")
    return f"主管匿名化 {cid}（业务员被拒）：会话 401、reveal 422、详情与 CSV 无明文、重复匿名化幂等、审计有记录、不再发登录链接"


def s_backend_down(c: Ctx) -> str:
    if c.args.no_backend_down:
        raise Skip("按 --no-backend-down 跳过")
    ps = subprocess.run(["docker", "ps", "--filter", f"name=^{FWD_CONTAINER}$", "--format", "{{.Names}}"],
                        capture_output=True, text=True)
    if FWD_CONTAINER not in ps.stdout:
        raise Skip(f"没有转发容器 {FWD_CONTAINER}（用 scripts/b2b/run_local_site.sh 起的才有），不停别的容器")
    fwd = Path(c.args.local_site_script)

    def start():
        # 刚 stop 的容器名可能还在释放（--rm），重试几次
        for _ in range(5):
            if subprocess.run([str(fwd), "fwd-start"], capture_output=True, text=True).returncode == 0:
                return
            sleep(2)
        raise StepFail("转发容器没能恢复：手工运行 scripts/b2b/run_local_site.sh fwd-start")
    c.cleanups.append(lambda: None if FWD_CONTAINER in subprocess.run(
        ["docker", "ps", "--format", "{{.Names}}"], capture_output=True, text=True).stdout else start())
    subprocess.run(["docker", "stop", FWD_CONTAINER], capture_output=True, text=True, check=True)
    try:
        t0 = now()
        r = None
        while now() - t0 < 30:
            r = c.buyer().get(f"{API}/config")
            if r.status in (502, 503, 504):
                break
            sleep(1)
        expect(r is not None and r.status in (502, 503, 504), f"后端断开时 /api 应 502 / 503 / 504，实际 {r.status if r else None}")
        expect(isinstance(r.json, dict) and r.json.get("code"), f"断开时应回 JSON 错误体，实际 {r.text[:80]!r}")
        expect("json" in r.header("Content-Type").lower(), "断开时 Content-Type 应是 JSON")
        w = c.buyer()
        w.cookies["XSRF-TOKEN"] = "x"
        p = c.submit(w, c.inquiry_body(c.new_buyer_identity("down")))
        expect(p.status in (502, 503, 504) and isinstance(p.json, dict), f"断开时提交询盘应 502 / 503 / 504 JSON，实际 {p.status}")
        page = http_call("GET", c.site + "/", {}, None, 20)
        expect(page.status == 200, f"后端断开时静态页面应照常 200，实际 {page.status}")
        detail = f"断开 {now() - t0:.0f}s：/config → {r.status} {r.code}，提交 → {p.status}，静态首页仍 200"
    finally:
        start()
    t0 = now()
    while now() - t0 < 60:
        if c.buyer().get(f"{API}/config").status == 200:
            return detail + "；转发容器恢复后 /config 200（邮件兜底在浏览器走查里看）"
        sleep(2)
    raise StepFail("转发容器恢复后 60 秒内 /config 仍不是 200")


STEP2 = [
    ("preflight", s_preflight), ("flags", s_flags), ("config", s_config), ("uploads", s_uploads),
    ("inquiry", s_inquiry), ("double_click", s_double_click), ("confirm_login", s_confirm_login),
    ("staff", s_staff), ("backoffice", s_backoffice), ("quote", s_quote), ("other_buyer", s_other_buyer),
    ("relogin", s_relogin), ("merge", s_merge), ("csv_export", s_csv_export), ("anonymize", s_anonymize),
    ("backend_down", s_backend_down),
]

# 子命令表：步 3、步 4 加进来即可（名字 → (标题, 步骤表)）。
COMMANDS = {
    "step2": ("B2B 步 2 演示（询盘、账户、商机、报价）", STEP2),
}


# ------------------------------------------------------------------ 运行与报告


def run_step(c: Ctx, name: str, fn) -> dict:
    t0 = now()
    status, detail = "PASS", ""
    try:
        detail = fn(c) or ""
    except Skip as e:
        status, detail = "SKIPPED", str(e)
    except StepFail as e:
        status, detail = "FAIL", str(e)
    except Exception as e:  # 脚本自己的错也记 FAIL，不中断后面的还原
        status, detail = "FAIL", f"{e.__class__.__name__}: {e}"
    return {"name": name, "status": status, "seconds": round(now() - t0, 2), "detail": detail}


def split(vals) -> list[str]:
    return [x.strip() for v in vals or [] for x in v.split(",") if x.strip()]


def resolve(spec: list[str], steps) -> list[str]:
    names = [n for n, _ in steps]
    out = []
    for s in spec:
        name = names[int(s) - 1] if s.isdigit() and 1 <= int(s) <= len(names) else s
        if name not in names:
            raise ConfigError(f"未知步骤 {s}（可选：{', '.join(names)} 或 1-{len(names)}）")
        out.append(name)
    return out


def add_common(p: argparse.ArgumentParser) -> None:
    p.add_argument("--site", help=f"站点（缺省 B2B_SITE 或 {DEFAULT_SITE}）")
    p.add_argument("--admin", help=f"后台（缺省 B2B_ADMIN 或 {DEFAULT_ADMIN}）")
    p.add_argument("--mailpit", help=f"Mailpit（缺省 B2B_MAILPIT 或 {DEFAULT_MAILPIT}）")
    p.add_argument("--only", action="append", help="只跑这些步骤（逗号分隔，名字或序号）")
    p.add_argument("--skip", action="append", help="跳过这些步骤")
    p.add_argument("--keep", action="store_true", help="结束时不恢复开关、不停用演示员工")
    p.add_argument("--report", help="报告路径（写 <路径>.md 与 .json），如 docs/demos/b2b-step2/run-1")
    p.add_argument("--totp-file", help="管理员 TOTP 密钥文件（缺省 ~/.config/yuanyuan/dev-admin-totp）")
    p.add_argument("--mail-timeout", type=float, default=90.0, help="等邮件的最长秒数")
    p.add_argument("--flag-wait", type=float, default=60.0, help="等开关在站点 /config 生效的最长秒数")
    p.add_argument("--cooldown-check", type=float, default=6.0, help="核对“不发信”前等待的秒数")
    p.add_argument("--no-backend-down", action="store_true", help="跳过断后端一步")
    p.add_argument("--local-site-script", default=str(REPO / "scripts" / "b2b" / "run_local_site.sh"),
                   help="断后端后用它的 fwd-start 恢复转发容器")


def parse_args(argv):
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = p.add_subparsers(dest="command", required=True)
    for name, (title, _) in COMMANDS.items():
        add_common(sub.add_parser(name, help=title))
    return p.parse_args(argv)


def write_report(path: str, title: str, c: Ctx, results: list, started: str) -> None:
    base = Path(path)
    if base.suffix in (".json", ".md"):
        base = base.with_suffix("")
    base.parent.mkdir(parents=True, exist_ok=True)
    fails = [r["name"] for r in results if r["status"] == "FAIL"]
    doc = {"runId": c.run, "startedAt": started, "site": host_of(c.site), "failed": fails, "steps": results}
    base.with_suffix(".json").write_text(json.dumps(doc, ensure_ascii=False, indent=2))
    rows = [f"# {title}", "", f"运行号 {c.run}，开始 {started}，站点 {c.site}，后台 {c.admin_url}，Mailpit {c.mailpit}", "",
            "| 步骤 | 结果 | 秒 | 说明 |", "| --- | --- | --- | --- |"]
    for r in results:
        rows.append(f"| {r['name']} | {r['status']} | {r['seconds']} | {r['detail'].replace('|', '/').replace(chr(10), ' ')} |")
    base.with_suffix(".md").write_text("\n".join(rows) + "\n")


def main(argv=None, env=None, out=None) -> int:
    out = out or sys.stdout
    env = os.environ if env is None else env
    args = parse_args(argv)
    title, steps = COMMANDS[args.command]
    names = [n for n, _ in steps]
    try:
        only, skip = resolve(split(args.only), steps), resolve(split(args.skip), steps)
        selected = [n for n in names if (not only or n in only) and n not in skip]
        c = Ctx(args, env, out)
        refuse_production(站点=c.site, 后台=c.admin_url)
        c.credentials()
    except ConfigError as e:
        print(f"配置错误：{e}", file=out)
        return 2
    started = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    c.say(f"{title} run={c.run} 站点={c.site} 步骤={','.join(selected)}")
    fns = dict(steps)
    results = []
    try:
        for name in selected:
            r = run_step(c, name, fns[name])
            results.append(r)
            c.say(f"[{r['status']}] {r['name']} {r['seconds']}s  {r['detail']}")
    finally:
        errors = []
        for fn in reversed(c.cleanups):
            try:
                fn()
            except Exception as e:
                errors.append(str(e) or e.__class__.__name__)
        if errors:
            results.append({"name": "cleanup", "status": "FAIL", "seconds": 0, "detail": "还原失败：" + "；".join(errors)})
            c.say(f"[FAIL] cleanup  还原失败：{'；'.join(errors)}")
    fails = [r["name"] for r in results if r["status"] == "FAIL"]
    c.say(f"结果：{len(results) - len(fails)}/{len(results)} 通过" + (f"，FAIL：{', '.join(fails)}" if fails else ""))
    if args.report:
        write_report(args.report, title, c, results, started)
        c.say("报告已写出（.md / .json）")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
