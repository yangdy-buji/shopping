#!/usr/bin/env python3
"""B2B 步 1 T6：把站点（voyageseek）现有 24 个商品、5 个类目与贸易说明导入后台（设计 22-B2B 贸易站 §4.4）。

读站点目录（只读，不写站点仓库）里的 PRODUCT_CATALOG.json 与 assets/images/catalog/gallery/{image}-{1..4}-1000.webp，
经后台接口上传图片、再把商品与类目提交到 POST /api/admin/v1/b2b/import。写入的是草稿，不发布；
加 --publish 才会对导入的商品与知识库文章逐个调用普通的发布接口（发布不满足条件的原样报告，不强行发布）。

    export B2B_IMPORT_BASE_URL=http://localhost:8001        # 管理后台地址
    export B2B_IMPORT_EMAIL=...  B2B_IMPORT_PASSWORD=...    # 须有 b2b:publish 与 b2b:listing 权限
    export B2B_IMPORT_TOTP_SECRET=...   # 或一次性验证码 B2B_IMPORT_TOTP
    scripts/b2b/import_site_catalog.py --site-dir /path/to/voyageseek-export --dry-run   # 预演：不上传、不写库
    scripts/b2b/import_site_catalog.py --site-dir /path/to/voyageseek-export             # 导入草稿
    scripts/b2b/import_site_catalog.py --site-dir /path/to/voyageseek-export --publish   # 导入并发布

地址与凭据只从环境变量读取，不接受命令行参数，也不会打印或写入任何文件；可选 B2B_IMPORT_CA_FILE（自签名证书）。
可重跑：图片按内容 sha256 去重（后台记录了已传的，内容没变不重复上传）；商品与知识库内容没变后台不动；后台人工改过的默认不覆盖
（--overwrite-manual 才覆盖）。只取站点的展示字段：价格、库存、供应商、货源链接等即使出现在 JSON 里也不会被读取或发送。
退出码：0 成功（含有待补事项）；1 接口出错或有发布失败；2 参数或环境变量有问题。只用标准库。
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import http.cookiejar
import json
import os
import ssl
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

UA = "b2b-import-site-catalog/1"
RETRIES = 3          # 上传（签发地址、PUT）遇到网络错误或 5xx 的最多尝试次数
RETRY_SLEEP = 1.0    # 两次尝试之间等几秒（自测里设为 0）
# 只是提示、不影响商品与文章本身的待补编码（都是类目上的）。按编码判断而不是 field：同一个 field 下有的没导入成功、有的只是提示。
# 不在这里的一律拦住 --publish（没导入成功、后台改过、导入了但发布前须改，以及以后新增的编码）
NON_BLOCKING_CODES = {"BACKEND_WOULD_CREATE", "BACKEND_CREATED", "CATEGORY_NO_COVER", "CATEGORY_ITEM_UNKNOWN",
                      "CATEGORY_ID_INVALID", "CATEGORY_FIELDS_INVALID", "CATEGORY_BLOCKED", "MANUAL_CATEGORY"}
IMAGES_PER_PRODUCT = 4
GALLERY = Path("assets/images/catalog/gallery")
MAX_IMAGE_BYTES = 10 * 1024 * 1024

# 站点类目图：与站点自带的快照生成脚本（scripts/make-fixture.mjs）一致；没列出的类目取第一个商品的首图
CATEGORY_COVERS = {
    "gifts-crafts": ("assets/images/gifts-crafts-category.webp", "Gifts and custom crafts category", "礼品与工艺品定制品类"),
    "party": ("assets/images/party-category-neutral.webp", "Party supplies category", "派对用品品类"),
    "home": ("assets/images/catalog/gallery/hoodieblanket-1-1000.webp", "Home and living category", "家居生活品类"),
    "apparel": ("assets/images/catalog/gallery/puffer-1-1000.webp", "Apparel category", "服装品类"),
    "beauty": ("assets/images/beauty-category.webp", "Beauty and personal care category", "美妆与个护品类"),
}

# 站点字段白名单（snake_case）：只有这些会被读取并转成驼峰发给后台；其余（价格、来源、供应商……）一律丢弃
CATEGORY_STR = ["id", "label_en", "label_zh", "intro_en", "intro_zh"]
PRODUCT_STR = ["id", "page", "image", "ref", "title_en", "title_zh", "short_en", "short_zh", "badge_en", "badge_zh",
               "desc_en", "desc_zh", "custom_en", "custom_zh", "use_en", "use_zh"]
PRODUCT_LIST = ["tags_en", "tags_zh", "highlights_en", "highlights_zh", "custom_opts_en", "custom_opts_zh"]
PRODUCT_PAIRS = ["specs_en", "specs_zh"]
TRADE_STR = ["note_en", "note_zh"]
TRADE_LIST = ["pack_en", "pack_zh", "terms_en", "terms_zh", "flow_en", "flow_zh"]
TRADE_PAIRS = ["faq_en", "faq_zh"]


class ImportFailed(Exception):
    """接口出错或数据不对（消息里不含凭据与地址）。retryable：网络错误或 5xx，可以再试。"""

    def __init__(self, message: str, retryable: bool = False):
        super().__init__(message)
        self.retryable = retryable


def retrying(fn):
    """最多试 RETRIES 次：只对 retryable 的错误重试；上传是幂等的（重复上传只会多一个无人引用的对象）。"""
    for attempt in range(1, RETRIES + 1):
        try:
            return fn()
        except ImportFailed as e:
            if not e.retryable or attempt == RETRIES:
                raise
            time.sleep(RETRY_SLEEP)


class ConfigError(Exception):
    """参数或环境变量有问题。"""


# ------------------------------------------------------------------ 读站点目录


def camel(snake: str) -> str:
    head, *rest = snake.split("_")
    return head + "".join(p.capitalize() for p in rest)


def _str(v) -> str:
    return v if isinstance(v, str) else ""


def _str_list(v) -> list[str]:
    return [x for x in v if isinstance(x, str)] if isinstance(v, list) else []


def _pairs(v) -> list[list[str]]:
    return [[x for x in row if isinstance(x, str)] for row in v if isinstance(row, list)] if isinstance(v, list) else []


def read_catalog(site_dir: Path) -> dict:
    path = site_dir / "PRODUCT_CATALOG.json"
    if not path.is_file():
        raise ConfigError(f"站点目录里没有 PRODUCT_CATALOG.json：{site_dir}")
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as e:
        raise ConfigError(f"PRODUCT_CATALOG.json 不是合法的 JSON：{e}") from e


def whitelist(raw: dict) -> dict:
    """站点目录 → 后台导入请求（驼峰，仅白名单字段；images 稍后补）。"""
    categories = []
    for c in raw.get("categories") or []:
        o = {camel(k): _str(c.get(k)) for k in CATEGORY_STR}
        o["sort"] = c.get("sort") if isinstance(c.get("sort"), int) else 0
        o["items"] = _str_list(c.get("items"))
        categories.append(o)
    products = []
    for p in raw.get("products") or []:
        o = {camel(k): _str(p.get(k)) for k in PRODUCT_STR}
        o.update({camel(k): _str_list(p.get(k)) for k in PRODUCT_LIST})
        o.update({camel(k): _pairs(p.get(k)) for k in PRODUCT_PAIRS})
        products.append(o)
    req = {"categories": categories, "products": products}
    ti = raw.get("trade_info")
    if isinstance(ti, dict):
        t = {camel(k): _str(ti.get(k)) for k in TRADE_STR}
        t.update({camel(k): _str_list(ti.get(k)) for k in TRADE_LIST})
        t.update({camel(k): _pairs(ti.get(k)) for k in TRADE_PAIRS})
        req["tradeInfo"] = t
    return req


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def gallery_files(site_dir: Path, image: str) -> tuple[list[Path], list[str]]:
    """一个商品的 1000 宽原图：返回存在的文件（按序号）与缺的文件名。"""
    found, missing = [], []
    for n in range(1, IMAGES_PER_PRODUCT + 1):
        name = f"{image}-{n}-1000.webp"
        f = site_dir / GALLERY / name
        (found if f.is_file() else missing).append(f if f.is_file() else name)
    return found, missing


# ------------------------------------------------------------------ HTTP


def totp(secret: str, at: float | None = None) -> str:
    s = secret.upper().replace(" ", "")
    key = base64.b32decode(s + "=" * (-len(s) % 8))
    h = hmac.new(key, struct.pack(">Q", int((time.time() if at is None else at) // 30)), hashlib.sha1).digest()
    o = h[-1] & 0x0F
    return f"{(struct.unpack('>I', h[o:o + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def next_totp_step_in(at: float) -> float:
    """离下一个 30 秒步还有几秒（多等 1 秒，容忍两边时钟的小偏差）。"""
    return 30 - at % 30 + 1


def wait_next_totp_step() -> None:
    time.sleep(next_totp_step_in(time.time()))


def post_login(a: "Admin", email: str, password: str, code: str | None, secret: str | None):
    """登录，返回 (状态码, JSON)。验证码每 30 秒一步、每步只能用一次：同一账号刚登录过（另一个脚本、上一次运行）会得到
    AUTH_LOGIN_FAILED，给的是 TOTP 密钥时等到下一步重试一次；一次性验证码重试也没用，不重试。"""
    def attempt():
        body = {"email": email, "password": password, "totp": code or totp(secret or "")}
        return a.request("POST", "/api/admin/v1/auth/login", body, check=False)

    st, r = attempt()
    if st == 401 and secret and not code and (r or {}).get("code") == "AUTH_LOGIN_FAILED":
        wait_next_totp_step()
        st, r = attempt()
    return st, r


class Admin:
    def __init__(self, base: str, context: ssl.SSLContext | None):
        self.base = base.rstrip("/")
        self.ctx = context
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar),
                                                  urllib.request.HTTPSHandler(context=context))

    def _xsrf(self) -> str:
        tok = next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), None)
        if tok is None:
            self.request("GET", "/api/admin/v1/session", check=False)
            tok = next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), "")
        return tok

    def request(self, method: str, path: str, body=None, headers: dict | None = None, check: bool = True):
        h = {"Content-Type": "application/json", "User-Agent": UA, **(headers or {})}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self._xsrf()
        req = urllib.request.Request(self.base + path, data=None if body is None else json.dumps(body).encode(),
                                     method=method, headers=h)
        try:
            with self.opener.open(req, timeout=300) as r:
                status, text = r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            status, text = e.code, e.read().decode()
        except urllib.error.URLError as e:
            raise ImportFailed(f"{method} {path.split('?')[0]} 连不上：{e.reason.__class__.__name__}", retryable=True) from e
        try:
            data = json.loads(text) if text else None
        except json.JSONDecodeError:
            data = None
        if check and not 200 <= status < 300:
            code = data.get("code") if isinstance(data, dict) else None
            raise ImportFailed(f"{method} {path.split('?')[0]} → {status} {code or ''}".strip(), retryable=status >= 500)
        return status, data

    def upload(self, ticket: dict, data: bytes) -> None:
        """按预签名地址 PUT 到对象存储（带签发时的 Content-Type）；网络错误与 5xx 最多试 RETRIES 次。"""
        retrying(lambda: self._put(ticket, data))

    def _put(self, ticket: dict, data: bytes) -> None:
        req = urllib.request.Request(ticket["putUrl"], data=data, method="PUT",
                                     headers={"Content-Type": ticket["contentType"], "User-Agent": UA})
        try:
            with urllib.request.urlopen(req, timeout=300, context=self.ctx) as r:
                if not 200 <= r.status < 300:
                    raise ImportFailed(f"上传图片失败：{r.status}", retryable=r.status >= 500)
        except urllib.error.HTTPError as e:
            raise ImportFailed(f"上传图片失败：{e.code}", retryable=e.code >= 500) from e
        except urllib.error.URLError as e:
            raise ImportFailed(f"上传图片连不上：{e.reason.__class__.__name__}", retryable=True) from e


def staff_auth_mode(a: Admin) -> str:
    """后台员工登录方式（GET /api/admin/v1/auth/config 的 mode）：LOCAL 或 PASSPORT；取不到按 LOCAL。"""
    st, r = a.request("GET", "/api/admin/v1/auth/config", check=False)
    if not 200 <= st < 300 or not isinstance(r, dict):
        return "LOCAL"
    return r.get("mode") or "LOCAL"


def passport_login(a: Admin, env: dict) -> None:
    """员工登录 PASSPORT 模式（变更 5-#785，staging 已切换）：本地 /auth/login 返回 404，改用 scripts/lib/passport_login.py
    经授权码流程登录。账号取账号文件（PASSPORT_STAFF_FILE，缺省 ~/.config/yuanyuan/staging-walk-staff.json）里键为
    B2B_PASSPORT_ADMIN（缺省 admin）的员工；口令与 TOTP 不打印。"""
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "lib"))
    import passport_login as pl  # noqa: PLC0415

    key = env.get("B2B_PASSPORT_ADMIN") or "admin"
    try:
        pl.admin_login(a.base, a.jar, pl.load_account(key, env.get("PASSPORT_STAFF_FILE")))
    except pl.PassportLoginError as e:
        raise ImportFailed(f"管理员经 Passport 登录失败（账号键 {key}）：{e}") from e


def login(a: Admin, env: dict) -> None:
    if staff_auth_mode(a) == "PASSPORT":
        passport_login(a, env)
        return
    email, password = env.get("B2B_IMPORT_EMAIL"), env.get("B2B_IMPORT_PASSWORD")
    if not email or not password:
        raise ConfigError("缺少 B2B_IMPORT_EMAIL / B2B_IMPORT_PASSWORD")
    code, secret = env.get("B2B_IMPORT_TOTP"), env.get("B2B_IMPORT_TOTP_SECRET")
    if not code and not secret:
        raise ConfigError("缺少 B2B_IMPORT_TOTP / B2B_IMPORT_TOTP_SECRET")
    st, r = post_login(a, email, password, code, secret)
    if not 200 <= st < 300 or (r or {}).get("status") == "MFA_ENROLL_REQUIRED":
        raise ImportFailed(f"管理员登录失败：{st} {(r or {}).get('code') or (r or {}).get('status') or ''}".strip())


# ------------------------------------------------------------------ 导入


def attach_images(a: Admin, site_dir: Path, req: dict, dry_run: bool, out) -> list[str]:
    """给每个商品与类目挂上图片（sha256 + 对象键）：后台已记录的不再上传；预演不上传，用占位键。返回缺图提示。"""
    files: dict[str, list[tuple[str, Path]]] = {}
    covers: dict[str, tuple[str, Path]] = {}
    missing_notes: list[str] = []
    for c in req["categories"]:
        spec = CATEGORY_COVERS.get(c["id"])
        if spec is None:
            continue
        f = site_dir / spec[0]
        if f.is_file():
            covers[c["id"]] = (sha256_file(f), f)
            c["coverAltEn"], c["coverAltZh"] = spec[1], spec[2]
        else:
            missing_notes.append(f"类目 {c['id']}：缺图 {spec[0]}，改用第一个商品的首图")
    for p in req["products"]:
        found, missing = gallery_files(site_dir, p["image"])
        for name in missing:
            missing_notes.append(f"{p['ref']}：缺图 {name}")
        files[p["id"]] = [(sha256_file(f), f) for f in found]
    all_hashes = sorted({h for lst in files.values() for h, _ in lst} | {h for h, _ in covers.values()})
    known: dict[str, str] = {}
    for i in range(0, len(all_hashes), 1000):
        _, r = a.request("POST", "/api/admin/v1/b2b/import/images", {"sha256s": all_hashes[i:i + 1000]})
        known.update((r or {}).get("keys") or {})
    uploaded = skipped = 0
    keys: dict[str, str] = dict(known)
    unique = {(h, f) for lst in files.values() for h, f in lst} | set(covers.values())
    for h, path in sorted(unique, key=lambda t: t[0]):
        if h in keys:
            skipped += 1
            continue
        if dry_run:
            keys[h] = f"product/b2b-import/dry-run/{h}.webp"
            continue
        size = path.stat().st_size
        if size > MAX_IMAGE_BYTES:
            raise ImportFailed(f"图片超过 10 MB：{path.name}")
        _, ticket = retrying(lambda: a.request(
            "POST", "/api/admin/v1/b2b/media/uploads",
            {"fileName": f"{h[:16]}.webp", "contentType": "image/webp", "sizeBytes": size}))
        a.upload(ticket, path.read_bytes())
        keys[h] = ticket["objectKey"]
        uploaded += 1
    for p in req["products"]:
        p["images"] = [{"sha256": h, "key": keys[h]} for h, _ in files[p["id"]]]
    for c in req["categories"]:
        if c["id"] in covers:
            h = covers[c["id"]][0]
            c["cover"] = {"sha256": h, "key": keys[h]}
    print(f"图片：共 {len(all_hashes)} 张不同内容，已有 {skipped}，" + ("预演不上传" if dry_run else f"新上传 {uploaded}"), file=out)
    return missing_notes


def print_report(rep: dict, out) -> None:
    c, k = rep.get("categories") or {}, rep.get("kb") or {}
    print(f"商品：新建 {rep['created']}，更新 {rep['updated']}，没变 {rep['unchanged']}", file=out)
    print(f"类目：新建 {c.get('created', 0)}，更新 {c.get('updated', 0)}，没变 {c.get('unchanged', 0)}", file=out)
    print(f"知识库：新建 {k.get('created', 0)}，更新 {k.get('updated', 0)}，没变 {k.get('unchanged', 0)}", file=out)
    todos = rep.get("todos") or []
    print(f"待补事项 {len(todos)} 条" + ("：" if todos else ""), file=out)
    for t in todos:
        print(f"  - [{t['field']}] {t['refNo']} {t.get('code', '')}：{t['note']}", file=out)


def imported_articles(trade: dict) -> set[str]:
    """这次发给后台的知识库文章编码（与后台 CatalogImporter 的规则一致：两种语言都空的不导入，FAQ 按顺序编号）。"""
    def filled(*values) -> bool:
        return any(str(v or "").strip() for v in values)

    codes = set()
    if filled(trade.get("noteEn"), trade.get("noteZh")):
        codes.add("site-note")
    for code, key in (("site-packaging", "pack"), ("site-terms", "terms"), ("site-flow", "flow")):
        if filled(*(trade.get(key + "En") or []), *(trade.get(key + "Zh") or [])):
            codes.add(code)
    codes.update(f"faq-{i + 1}" for i in range(len(trade.get("faqEn") or [])))
    return codes


def publish_imported(a: Admin, req: dict, rep: dict, out) -> int:
    """对这次导入成功的商品与知识库文章逐个调普通的发布接口；返回失败数。

    先把所有页的草稿收齐再发布（发布会让条目离开 DRAFT 列表，边翻页边发布会漏）；
    导入报告里有拦截编码（不在 NON_BLOCKING_CODES 里）的条目跳过并报告。
    """
    refs = {p["ref"] for p in req["products"]}
    blocked: dict[str, str] = {}
    for t in rep.get("todos") or []:
        if t.get("code") not in NON_BLOCKING_CODES:
            blocked.setdefault(t.get("refNo"), t.get("code") or "")
    kb_codes = imported_articles(req.get("tradeInfo") or {})
    if "faq" in blocked:  # 中英文条数不一致：整组 FAQ 都没导入
        blocked.update({c: blocked["faq"] for c in kb_codes if c.startswith("faq-")})
    drafts, page = [], 1
    while True:
        _, r = a.request("GET", f"/api/admin/v1/b2b/listings?status=DRAFT&page={page}&size=100")
        drafts += [i for i in (r or {}).get("items") or [] if i["refNo"] in refs]
        if page * 100 >= (r or {}).get("total", 0):
            break
        page += 1
    articles = []
    if kb_codes:
        _, arts = a.request("GET", "/api/admin/v1/b2b/kb")
        articles = [x for x in arts or []
                    if x.get("code") in kb_codes and (x.get("latest") or {}).get("status") == "DRAFT"]
    failed = ok = skipped = 0
    for item in drafts:
        if item["refNo"] in blocked:
            skipped += 1
            print(f"  跳过 {item['refNo']}：导入报告里有待补事项 {blocked[item['refNo']]}", file=out)
            continue
        st, body = a.request("POST", f"/api/admin/v1/b2b/listings/{item['id']}/publish",
                             {"version": item["version"]}, {"Idempotency-Key": str(uuid.uuid4())}, check=False)
        if 200 <= st < 300:
            ok += 1
        else:
            failed += 1
            reasons = ((body or {}).get("details") or {}).get("reasons") or []
            why = ", ".join(x.get("text") or x.get("key") or "" for x in reasons if isinstance(x, dict))
            print(f"  发布失败 {item['refNo']}：{st} {(body or {}).get('code') or ''} {why}".rstrip(), file=out)
    for art in articles:
        code = art["code"]
        if code in blocked:
            skipped += 1
            print(f"  跳过 {code}：导入报告里有待补事项 {blocked[code]}", file=out)
            continue
        st, body = a.request("POST", f"/api/admin/v1/b2b/kb/{art['id']}/publish", None,
                             {"Idempotency-Key": str(uuid.uuid4())}, check=False)
        if 200 <= st < 300:
            ok += 1
        else:
            failed += 1
            print(f"  发布失败 {code}：{st} {(body or {}).get('code') or ''}".rstrip(), file=out)
    print(f"发布：成功 {ok}，失败 {failed}，跳过 {skipped}", file=out)
    return failed


def parse_args(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--site-dir", required=True, help="站点目录（含 PRODUCT_CATALOG.json 与 assets/…；只读）")
    p.add_argument("--dry-run", action="store_true", help="预演：不上传图片、不写库，只报告会发生什么")
    p.add_argument("--publish", action="store_true", help="导入后对导入的商品与知识库文章调普通发布接口")
    p.add_argument("--overwrite-manual", action="store_true", help="后台人工改过的也覆盖（默认不覆盖，进待补）")
    args = p.parse_args(argv)
    if args.publish and args.dry_run:
        p.error("--publish 不能与 --dry-run 同用")
    return args


def main(argv=None, env=None, out=None) -> int:
    out = out or sys.stdout
    env = os.environ if env is None else env
    args = parse_args(argv)
    try:
        base = env.get("B2B_IMPORT_BASE_URL")
        if not base:
            raise ConfigError("缺少 B2B_IMPORT_BASE_URL")
        if not base.startswith(("http://", "https://")):
            raise ConfigError("B2B_IMPORT_BASE_URL 必须以 http:// 或 https:// 开头")
        site_dir = Path(args.site_dir).expanduser()
        raw = read_catalog(site_dir)
        req = whitelist(raw)
        if not req["products"]:
            raise ConfigError("PRODUCT_CATALOG.json 里没有商品")
    except ConfigError as e:
        print(f"参数错误：{e}", file=sys.stderr)
        return 2
    if base.startswith("http://") and urllib.parse.urlparse(base).hostname not in ("localhost", "127.0.0.1", "::1"):
        print("警告：管理后台地址不是 https 也不是本机，管理员凭据与会话将以明文传输", file=sys.stderr)
    ctx = ssl.create_default_context(cafile=env["B2B_IMPORT_CA_FILE"]) if env.get("B2B_IMPORT_CA_FILE") else None
    a = Admin(base, ctx)
    print(("预演" if args.dry_run else "导入") + f"：{len(req['products'])} 个商品，{len(req['categories'])} 个类目", file=out)
    try:
        login(a, env)
        for note in attach_images(a, site_dir, req, args.dry_run, out):
            print(f"  警告：{note}", file=out)
        query = f"?dryRun={'true' if args.dry_run else 'false'}&overwriteManual={'true' if args.overwrite_manual else 'false'}"
        _, rep = a.request("POST", "/api/admin/v1/b2b/import" + query, req, {"Idempotency-Key": str(uuid.uuid4())})
        print_report(rep, out)
        failed = 0
        if args.publish:
            failed = publish_imported(a, req, rep, out)
    except ConfigError as e:
        print(f"参数错误：{e}", file=sys.stderr)
        return 2
    except ImportFailed as e:
        print(f"失败：{e}", file=sys.stderr)
        return 1
    except OSError as e:
        print(f"失败：{e.__class__.__name__}", file=sys.stderr)
        return 1
    if args.dry_run:
        print("（预演，未写入；去掉 --dry-run 执行）", file=out)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
