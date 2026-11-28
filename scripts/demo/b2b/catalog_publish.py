#!/usr/bin/env python3
"""B2B 步 1 验收演示（T13）：商品发布链路在预览站上的端到端断言。只用标准库；只对 staging 与预览站运行，拒绝生产地址。

每一步独立可选（--only / --skip），打印 PASS / FAIL / SKIPPED 与实测秒数，写出 JSON 与 markdown 报告；任一步 FAIL 退出码 1。
每一步都会把自己改动的内容还原（finally），还原失败也算 FAIL。

步骤（名字或序号 1-8；顺序固定，回滚必须在封禁之前，否则回滚目标快照里的演示商品已封禁，回滚被拒 ROLLBACK_BLOCKED_PRODUCT）：
  1 preflight    登录、发布开关与存储已配置、站点 build-info 可达、选定演示用的已发布商品
  2 old_urls     master 站点地图里的旧地址（--old-urls 文件，70 条）映射到预览域名：全部跟随同域跳转后为 200，记录跳转；商品页无货源字样
  3 edit_title   改一个商品的中英文标题（带运行号）→ 自动发布 → 两种语言页面 ≤ 15 分钟更新；还原标题并等上线
  4 unpublish    下架 → 页面消失（404 或跳转）、类目页与站点地图（中英）都没有 → 重新发布 → 页面回来
  5 manual_noop  内容没变时手动发布 → SKIPPED
  6 rollback     回到上一个 LIVE 版本 → 站点显示旧版本；等两轮轮询仍停在旧版；再改一篇知识库草稿（站点不展示，结束后还原）让待发布标记亮起，
                 等随之而来的自动发布记 SKIPPED 且站点仍是旧版；最后手动发布回到最新。回滚记录 FAILED 时立刻报 failCode，不等超时
  7 block        封禁产品 → 商品自动下架、强制发布、页面消失。封禁不可逆（没有解封接口），所以只对本脚本新建的演示商品做，
                 且必须加 --allow-block；演示商品最终是“产品已封禁、展示已下架”
  8 backend_down 加 --backend-down 才跑：脚本不会停任何容器，只等操作员停掉 staging 后端（轮询 GET /api/admin/v1/session，
                 连不上或 502/503/504 = 已停，最长 --backend-down-wait 秒），然后核对预览站地图里每个地址 200、抽样 5 页的全部图片能加载

环境变量（地址与凭据只从环境读，不打印、不写报告）：
  B2B_DEMO_ADMIN_URL      管理后台地址（staging 如 http://vs.lykoi-qilin.ts.net:9001）
  B2B_DEMO_SITE_URL       站点地址，缺省 https://b2b.voyageseek.pages.dev
  DEMO_ADMIN_EMAIL / DEMO_ADMIN_PASSWORD       管理员账号（缺省邮箱 admin@example.test）；密码也可放 --secrets-file 的 BOOTSTRAP_ADMIN_PASSWORD
  DEMO_ADMIN_TOTP_SECRET  TOTP 密钥，或 --totp-file；一次性验证码用 B2B_DEMO_TOTP
  B2B_DEMO_CA_FILE        自签名证书（可选）
账号需有 b2b:publish、b2b:listing、b2b:kb（回滚步改知识库草稿）；封禁步另需 product:review。报告只含站点与后台的主机名，不含凭据。

用法：python3 -u scripts/demo/b2b/catalog_publish.py --old-urls /path/master-sitemap.xml --report /path/report [--allow-block] [--backend-down]
退出码：0 全部通过（含 SKIPPED）；1 有 FAIL；2 参数、环境变量或生产地址被拒。
"""
from __future__ import annotations

import argparse
import base64
import concurrent.futures
import hashlib
import hmac
import html
import http.cookiejar
import importlib.util
import json
import os
import re
import ssl
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
UA = "b2b-catalog-publish-demo/1"
DEFAULT_SITE = "https://b2b.voyageseek.pages.dev"
STEPS = ["preflight", "old_urls", "edit_title", "unpublish", "manual_noop", "rollback", "block", "backend_down"]
FORBIDDEN = re.compile(r"(?<![0-9A-Za-z])1688(?![0-9A-Za-z])|\bsourc(?:e|es|ed|ing)\b|货源")
ATTR_VALUES = re.compile(r"""\b(?:src|srcset|href|data-src|content|data-[a-z-]+)\s*=\s*(?:"[^"]*"|'[^']*')""", re.I)


def forbidden_hit(text: str) -> str | None:
    """页面可见内容里的货源字样；src / srcset / href / content 等属性值（媒体哈希、链接）先去掉，数字只按完整数字匹配。"""
    hit = FORBIDDEN.search(ATTR_VALUES.sub("", text))
    return hit.group(0) if hit else None
FINAL_RUN = {"LIVE", "SKIPPED", "FAILED"}
sleep = time.sleep
now = time.monotonic


class ConfigError(Exception):
    pass


class StepFail(Exception):
    pass


class Skip(Exception):
    pass


# ------------------------------------------------------------------ 复用导入脚本的后台客户端与 TOTP

sys.path.insert(0, str(REPO / "scripts" / "lib"))
import passport_login  # noqa: E402  员工登录 PASSPORT 模式时经 Passport 登录（变更 5-#785）


def _passport_mode(admin_base: str) -> bool:
    try:
        with urllib.request.urlopen(admin_base.rstrip("/") + "/api/admin/v1/auth/config", timeout=15) as r:
            return json.loads(r.read() or b"{}").get("mode") == "PASSPORT"
    except Exception:
        return False


_spec = importlib.util.spec_from_file_location("b2b_import_site_catalog", REPO / "scripts" / "b2b" / "import_site_catalog.py")
_imp = importlib.util.module_from_spec(_spec)
sys.modules.setdefault("b2b_import_site_catalog", _imp)
_spec.loader.exec_module(_imp)  # type: ignore[union-attr]
totp = _imp.totp
Admin = _imp.Admin
ImportFailed = _imp.ImportFailed


# ------------------------------------------------------------------ 配置与生产拒绝


def host_of(url: str) -> str:
    return (urllib.parse.urlparse(url).hostname or "").lower()


def is_production_host(host: str) -> bool:
    return (host == "voyageseekllc.com" or host.endswith(".voyageseekllc.com") or host.startswith("admin.")
            or host == "voyageseek.pages.dev")


def refuse_production(admin_url: str | None, site_url: str | None) -> None:
    for label, url in (("管理后台", admin_url), ("站点", site_url)):
        if url and is_production_host(host_of(url)):
            raise ConfigError(f"拒绝运行：{label}地址是生产环境（{host_of(url)}）。只允许 staging 与预览站（*.voyageseek.pages.dev）")


def parse_old_urls(text: str) -> list[str]:
    """地图 XML（取 <loc>）或每行一个地址 / 路径；返回路径（含查询串），去掉主机。"""
    locs = re.findall(r"<loc>\s*([^<\s]+)\s*</loc>", text)
    raw = locs if locs else [l.strip() for l in text.splitlines() if l.strip() and not l.strip().startswith("#")]
    out = []
    for u in raw:
        p = urllib.parse.urlparse(u)
        out.append((p.path or "/") + (f"?{p.query}" if p.query else ""))
    return out


# ------------------------------------------------------------------ 站点读取


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


class Resp:
    def __init__(self, status: int, headers, body: bytes, chain: list[str], offsite: str | None = None, error: str | None = None):
        self.status, self.headers, self.body, self.chain, self.offsite, self.error = status, headers, body, chain, offsite, error

    @property
    def text(self) -> str:
        return self.body.decode("utf-8", "replace")


class Site:
    def __init__(self, base: str, ctx: ssl.SSLContext | None):
        self.base = base.rstrip("/")
        self.host = urllib.parse.urlparse(base).netloc
        self.opener = urllib.request.build_opener(NoRedirect, urllib.request.HTTPSHandler(context=ctx))

    def once(self, url: str, timeout: float = 20) -> tuple[int, object, bytes]:
        req = urllib.request.Request(url, headers={"User-Agent": UA, "Cache-Control": "no-cache"})
        try:
            with self.opener.open(req, timeout=timeout) as r:
                return r.status, r.headers, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.headers, e.read()

    def get(self, path: str, bust: bool = True, follow: int = 0, timeout: float = 20) -> Resp:
        """follow>0：最多跟随这么多次同域跳转（chain 记录经过的路径）；跳到别的域名 offsite 记下目标。网络错误 status=0。"""
        url = self.base + path
        chain = [path.split("#")[0]]
        for _ in range(follow + 1):
            u = urllib.parse.urldefrag(url)[0]
            if bust:
                u += ("&" if "?" in u else "?") + "_cb=" + uuid.uuid4().hex[:12]
            try:
                status, headers, body = self.once(u, timeout)
            except (urllib.error.URLError, OSError, ValueError) as e:
                return Resp(0, {}, b"", chain, error=e.__class__.__name__)
            loc = headers.get("Location") if hasattr(headers, "get") else None
            if 300 <= status < 400 and loc and follow:
                nxt = urllib.parse.urljoin(url, loc)
                if urllib.parse.urlparse(nxt).netloc != self.host:
                    return Resp(status, headers, body, chain, offsite=nxt)
                url = nxt
                p = urllib.parse.urlparse(nxt)
                chain.append(urllib.parse.urldefrag(p.path + (f"?{p.query}" if p.query else ""))[0])
                continue
            return Resp(status, headers, body, chain)
        return Resp(status, headers, body, chain, error="TooManyRedirects")


# ------------------------------------------------------------------ 上下文

class Ctx:
    def __init__(self, args, env: dict, out):
        self.args, self.env, self.out = args, env, out
        self.run = uuid.uuid4().hex[:6]
        self.marker = f"demo-{self.run}"
        self.cleanups: list = []
        self.admin_url = env.get("B2B_DEMO_ADMIN_URL")
        self.site_url = env.get("B2B_DEMO_SITE_URL") or DEFAULT_SITE
        cafile = env.get("B2B_DEMO_CA_FILE")
        self.ssl = ssl.create_default_context(cafile=cafile) if cafile else None
        self.site = Site(self.site_url, self.ssl)
        self._admin = None
        self._target = None
        self.log_lines: list[str] = []

    def say(self, msg: str) -> None:
        print(msg, file=self.out, flush=True)

    # ---- 后台
    def admin(self) -> Admin:
        if self._admin is None:
            if not self.admin_url:
                raise ConfigError("缺少 B2B_DEMO_ADMIN_URL")
            a = Admin(self.admin_url, self.ssl)
            self.login(a)
            self._admin = a
        return self._admin

    def credentials(self) -> tuple[str, str, str | None]:
        """(邮箱, 密码, TOTP 密钥)；缺密码或 TOTP 来源时抛 ConfigError（开跑前就退出，不等到第一个请求）。一次性验证码走 B2B_DEMO_TOTP。"""
        env, args = self.env, self.args
        password = env.get("DEMO_ADMIN_PASSWORD")
        if not password and args.secrets_file and Path(args.secrets_file).is_file():
            for line in Path(args.secrets_file).read_text().splitlines():
                if line.startswith("BOOTSTRAP_ADMIN_PASSWORD="):
                    password = line.split("=", 1)[1].strip().strip("'\"")
        if not password:
            raise ConfigError("缺少管理员密码：设 DEMO_ADMIN_PASSWORD 或 --secrets-file")
        secret = env.get("DEMO_ADMIN_TOTP_SECRET")
        if not secret and args.totp_file and Path(args.totp_file).is_file():
            secret = Path(args.totp_file).read_text().strip()
        if not secret and not env.get("B2B_DEMO_TOTP"):
            raise ConfigError("缺少 TOTP：设 DEMO_ADMIN_TOTP_SECRET、B2B_DEMO_TOTP，或用 --totp-file 指向密钥文件")
        return env.get("DEMO_ADMIN_EMAIL") or "admin@example.test", password, secret

    def login(self, a: Admin) -> None:
        if _passport_mode(a.base):
            # 员工登录 PASSPORT 模式（变更 5-#785）：用账号文件里的 Passport 测试员工（键 B2B_PASSPORT_ADMIN，缺省 admin）
            try:
                passport_login.admin_login(a.base, a.jar, passport_login.load_account(self.env.get("B2B_PASSPORT_ADMIN") or "admin"))
            except passport_login.PassportLoginError as e:
                raise StepFail(f"管理员经 Passport 登录失败：{e}") from e
            return
        try:
            email, password, secret = self.credentials()
        except ConfigError as e:
            raise StepFail(str(e)) from e
        st, r = _imp.post_login(a, email, password, self.env.get("B2B_DEMO_TOTP"), secret)
        if not 200 <= st < 300 or (r or {}).get("status") == "MFA_ENROLL_REQUIRED":
            raise StepFail(f"管理员登录失败：{st} {(r or {}).get('code') or (r or {}).get('status') or ''}".strip())

    def req(self, method: str, path: str, body=None, write: bool | None = None):
        """后台请求：写请求带新的 Idempotency-Key；401（会话过期）重新登录后重试一次。返回 (状态码, JSON)，不判定状态码。"""
        headers = {"Idempotency-Key": uuid.uuid4().hex} if (write if write is not None else method != "GET") else None
        for attempt in (0, 1):
            try:
                st, data = self.admin().request(method, path, body, headers=headers, check=False)
            except ImportFailed as e:
                raise StepFail(str(e)) from e
            if st == 401 and attempt == 0:
                self._admin = None
                continue
            return st, data
        return st, data

    def api(self, method: str, path: str, body=None, ok=(200, 201, 204), write: bool | None = None):
        st, data = self.req(method, path, body, write)
        if st not in ok:
            code = data.get("code") if isinstance(data, dict) else None
            reasons = ((data or {}).get("details") or {}).get("reasons") if isinstance(data, dict) else None
            extra = f" {[r.get('key') for r in reasons]}" if reasons else ""
            raise StepFail(f"{method} {path.split('?')[0]} → {st} {code or ''}{extra}".strip())
        return st, data

    def status(self) -> dict:
        return self.api("GET", "/api/admin/v1/b2b/publish/status")[1]

    def runs(self) -> list[dict]:
        return self.api("GET", "/api/admin/v1/b2b/publish/runs?size=50")[1]["items"]

    def listing(self, lid: str) -> dict:
        return self.api("GET", f"/api/admin/v1/b2b/listings/{lid}")[1]

    # ---- 轮询
    def poll(self, fn, deadline: float, what: str) -> float:
        """反复调用 fn 直到返回真；返回耗时秒。fn 返回字符串（问题描述）也视为未完成，超时时带进错误。"""
        t0 = now()
        last = ""
        while True:
            v = fn()
            if v is True:
                return now() - t0
            last = v if isinstance(v, str) else last
            if now() - t0 >= deadline:
                raise StepFail(f"{what}：{deadline:g}s 内没有完成" + (f"（最后状态：{last}）" if last else ""))
            sleep(self.args.poll_interval)

    def wait_idle(self) -> None:
        def idle():
            s = self.status()
            return True if (s.get("current") is None and not s.get("dirty")) else f"current={bool(s.get('current'))} dirty={s.get('dirty')}"
        self.poll(idle, self.args.idle_timeout, "等发布队列空闲")

    def publish_site(self) -> str:
        """手动发布；已有发布在排队或构建（409 B2B_PUBLISH_RUNNING）就等它结束再试。"""
        t0 = now()
        while True:
            st, data = self.req("POST", "/api/admin/v1/b2b/publish")
            if st == 200:
                return data["runId"]
            code = (data or {}).get("code") if isinstance(data, dict) else None
            if st == 409 and code == "B2B_PUBLISH_RUNNING" and now() - t0 < self.args.live_deadline:
                sleep(self.args.poll_interval)
                continue
            raise StepFail(f"POST /api/admin/v1/b2b/publish → {st} {code or ''}".strip())

    def wait_run(self, run_id: str) -> dict:
        found: dict = {}

        def done():
            r = next((x for x in self.runs() if x["id"] == run_id), None)
            if r and r["status"] in FINAL_RUN:
                found.update(r)
                return True
            return f"run {run_id} {r['status'] if r else '未出现'}"
        self.poll(done, self.args.live_deadline, f"等发布记录 {run_id} 结束")
        if found["status"] == "FAILED":
            raise StepFail(f"发布记录 {run_id} 失败：{found.get('failCode')}")
        return found

    # ---- 目标商品
    def target(self) -> dict:
        if self._target is None:
            q = "status=PUBLISHED&size=100"
            items = self.api("GET", f"/api/admin/v1/b2b/listings?{q}")[1]["items"]
            want = self.args.listing_slug
            for l in items:
                t = (l.get("content") or {}).get("title") or {}
                if (want and l["slug"] == want) or (not want and t.get("en") and t.get("zh")):
                    self._target = {"id": l["id"], "slug": l["slug"], "title": {"en": t["en"], "zh": t["zh"]}}
                    break
            if self._target is None:
                raise StepFail("没有可用的已发布商品" + (f"（slug {want}）" if want else ""))
        return self._target

    def save_listing(self, lid: str, mutate) -> dict:
        for _ in range(5):
            l = self.listing(lid)
            content = json.loads(json.dumps(l["content"]))
            mutate(content)
            body = {k: l[k] for k in ("categoryId", "familyId", "media", "productIds", "refNo", "slug", "sort", "version") if k in l and l[k] is not None}
            body["content"] = content
            st, data = self.req("PUT", f"/api/admin/v1/b2b/listings/{lid}", body)
            if st == 200:
                return data
            if st == 409:
                continue
            raise StepFail(f"PUT listing {lid} → {st} {(data or {}).get('code') if isinstance(data, dict) else ''}".strip())
        raise StepFail(f"listing {lid} 一直版本冲突")

    def listing_action(self, lid: str, action: str, extra: dict | None = None) -> dict:
        for _ in range(5):
            l = self.listing(lid)
            body = {"version": l["version"], **(extra or {})}
            st, data = self.req("POST", f"/api/admin/v1/b2b/listings/{lid}/{action}", body)
            if st == 200:
                return data
            if st == 409:
                continue
            reasons = ((data or {}).get("details") or {}).get("reasons") if isinstance(data, dict) else None
            raise StepFail(f"{action} listing {lid} → {st} {(data or {}).get('code') if isinstance(data, dict) else ''}"
                           + (f" {[r.get('key') for r in reasons]}" if reasons else ""))
        raise StepFail(f"listing {lid} 一直版本冲突")

    # ---- 页面判定
    def page(self, slug: str, lang: str, follow: int = 0) -> Resp:
        return self.site.get(("/zh" if lang == "zh" else "") + f"/product-{slug}", follow=follow)

    def has_titles(self, slug: str, titles: dict, absent: str | None = None):
        """两种语言页面都是 200 且含对应标题（absent：该标记不得出现）；返回 True 或未满足的描述。"""
        for lang in ("en", "zh"):
            r = self.page(slug, lang)
            if r.status != 200:
                return f"{lang} 页面 {r.status or r.error}"
            text = html.unescape(r.text)
            if titles[lang] not in text:
                return f"{lang} 页面还没有标题 {titles[lang]!r}"
            if absent and absent in text:
                return f"{lang} 页面仍含 {absent}"
        return True

    def gone_problems(self, slug: str) -> list[str]:
        out = []
        for lang in ("en", "zh"):
            r = self.page(slug, lang)
            if not (r.status in (404, 410) or 300 <= r.status < 400):
                out.append(f"{lang} 页面仍是 {r.status or r.error}")
            cat = self.site.get(("/zh" if lang == "zh" else "") + "/product-catalog")
            if cat.status != 200 or not re.search(r"/(?:zh/)?product-(?!catalog)[a-z0-9]", cat.text):
                out.append(f"{lang} 类目页读不到或没有任何商品链接（{cat.status or cat.error}）")
            elif re.search(rf"/product-{re.escape(slug)}(?![A-Za-z0-9-])", cat.text):
                out.append(f"{lang} 类目页仍有链接")
        sm = self.site.get("/sitemap.xml")
        locs = re.findall(r"<loc>\s*([^<\s]+)\s*</loc>", sm.text)
        if sm.status != 200 or not locs:
            out.append(f"站点地图读不到或没有地址（{sm.status or sm.error}）")
        paths = {urllib.parse.urlparse(u).path for u in locs}
        for pth in (f"/product-{slug}", f"/zh/product-{slug}"):
            if pth in paths:
                out.append(f"站点地图仍有 {pth}")
        return out

    def back_problems(self, slug: str, titles: dict):
        v = self.has_titles(slug, titles)
        return v

    def check_present_in_listing_pages(self, slug: str) -> list[str]:
        out = []
        for lang in ("en", "zh"):
            cat = self.site.get(("/zh" if lang == "zh" else "") + "/product-catalog")
            if not re.search(rf"/product-{re.escape(slug)}(?![A-Za-z0-9-])", cat.text):
                out.append(f"{lang} 类目页没有链接")
        return out


# ------------------------------------------------------------------ 步骤


def step_preflight(c: Ctx, m: dict) -> str:
    c.admin()
    s = c.status()
    if not s.get("enabled"):
        raise StepFail("发布开关 b2b.site-publish 没打开")
    if not s.get("configured"):
        raise StepFail("发布存储没配好（B2B_SITE_S3_* 为空）")
    bi = c.site.get("/build-info.json")
    if bi.status != 200:
        raise StepFail(f"站点 build-info.json 不可达：{bi.status or bi.error}")
    try:
        site_ver = json.loads(bi.text).get("catalogVersion")
    except ValueError:
        raise StepFail("build-info.json 不是 JSON")
    t = c.target()
    m.update(siteCatalogVersion=site_ver, liveVersion=s.get("liveVersion"), rolledBack=bool(s.get("rolledBack")),
             target=t["slug"], versionsMatch=site_ver == s.get("liveVersion"))
    note = "" if site_ver == s.get("liveVersion") else f"（站点 {site_ver} 与后台 liveVersion {s.get('liveVersion')} 不一致，可能正在构建）"
    return f"站点版本 {site_ver}，演示商品 {t['slug']}{note}"


def step_old_urls(c: Ctx, m: dict) -> str:
    a = c.args
    if not a.old_urls or not Path(a.old_urls).is_file():
        raise StepFail("需要 --old-urls 文件（master 的 sitemap.xml 或每行一个地址）")
    paths = parse_old_urls(Path(a.old_urls).read_text())
    if a.expect_old_urls and len(paths) != a.expect_old_urls:
        raise StepFail(f"旧地址 {len(paths)} 条，期望 {a.expect_old_urls} 条（--expect-old-urls）")

    def check(path: str):
        r = c.site.get(path, bust=False, follow=5)
        if r.offsite:
            return path, r.chain, f"跳到别的域名 {urllib.parse.urlparse(r.offsite).netloc}"
        if r.status != 200:
            return path, r.chain, f"最终 {r.status or r.error}"
        final = r.chain[-1]
        if re.match(r"^(/zh)?/product-(?!catalog)", final):
            hit = forbidden_hit(r.text)
            if hit:
                return path, r.chain, f"页面含 {hit!r}"
        return path, r.chain, None
    with concurrent.futures.ThreadPoolExecutor(max_workers=a.workers) as ex:
        results = list(ex.map(check, paths))
    bad = [(p, why) for p, _, why in results if why]
    redirects = {p: chain for p, chain, _ in results if len(chain) > 1}
    m.update(total=len(paths), redirectCount=len(redirects), redirects=redirects, failures=len(bad))
    if bad:
        raise StepFail(f"{len(bad)}/{len(paths)} 条不通过：" + "；".join(f"{p} {why}" for p, why in bad[:10]))
    return f"{len(paths)} 条全部 200，其中 {len(redirects)} 条经跳转"


def step_edit_title(c: Ctx, m: dict) -> str:
    t = c.target()
    lid, slug, orig = t["id"], t["slug"], t["title"]
    new = {"en": f"{orig['en']} [{c.marker}]", "zh": f"{orig['zh']} [{c.marker}]"}
    state = {"restored": False}

    def restore():
        if state["restored"]:
            return 0.0
        try:
            cur = c.listing(lid)["content"].get("title") or {}
            if cur.get("en") != orig["en"] or cur.get("zh") != orig["zh"]:
                c.save_listing(lid, lambda content: content.__setitem__("title", dict(orig)))
            secs = c.poll(lambda: c.has_titles(slug, orig, absent=c.marker), c.args.live_deadline, "还原标题后页面回到原标题")
        except (StepFail, ImportFailed) as e:
            raise StepFail(f"还原标题失败：{e}") from e
        state["restored"] = True
        return secs
    c.wait_idle()
    c.cleanups.append(restore)
    t0 = now()
    c.save_listing(lid, lambda content: content.__setitem__("title", dict(new)))
    c.poll(lambda: c.has_titles(slug, new), c.args.edit_deadline, "改标题后中英文页面更新")
    m["seconds_to_live"] = round(now() - t0, 2)
    m["restore_seconds"] = round(restore(), 2)
    return f"{slug}：中英文页面 {m['seconds_to_live']}s 更新（上限 {c.args.edit_deadline:g}s），还原后 {m['restore_seconds']}s 回到原标题"


def step_unpublish(c: Ctx, m: dict) -> str:
    t = c.target()
    lid, slug, titles = t["id"], t["slug"], t["title"]

    def restore():
        if c.listing(lid)["status"] != "PUBLISHED":
            c.listing_action(lid, "publish")
        c.poll(lambda: c.has_titles(slug, titles), c.args.edit_deadline, "重新发布后页面回来")
    c.wait_idle()
    c.cleanups.append(restore)
    t0 = now()
    c.listing_action(lid, "unpublish", {"reason": f"demo {c.run}"})

    def gone():
        p = c.gone_problems(slug)
        return True if not p else "；".join(p)
    c.poll(gone, c.args.edit_deadline, "下架后页面、类目页与站点地图消失")
    m["seconds_to_gone"] = round(now() - t0, 2)
    t1 = now()
    c.listing_action(lid, "publish")
    c.poll(lambda: c.has_titles(slug, titles), c.args.edit_deadline, "重新发布后页面回来")
    c.poll(lambda: not c.check_present_in_listing_pages(slug) or "；".join(c.check_present_in_listing_pages(slug)),
           c.args.edit_deadline, "重新发布后类目页回来")
    m["seconds_to_back"] = round(now() - t1, 2)
    return f"{slug}：下架 {m['seconds_to_gone']}s 后页面、类目页、站点地图（中英）都没有；重新发布 {m['seconds_to_back']}s 后回来"


def step_block(c: Ctx, m: dict) -> str:
    if not c.args.allow_block:
        raise Skip("封禁不可逆（没有解封接口），需加 --allow-block；只会封禁本脚本新建的演示商品")
    t = c.target()
    src = c.listing(t["id"])
    pid = src["productIds"][0]
    prod = c.api("GET", f"/api/admin/v1/product-library/products/{pid}")[1]
    slug = c.marker
    titles = {"en": f"Demo item {c.run}", "zh": f"演示商品 {c.run}"}
    content = json.loads(json.dumps(src["content"]))
    content["title"] = titles
    state = {"blocked": False, "lid": None, "pid": None}

    def restore():
        if state["blocked"] or not state["lid"]:
            return
        try:
            if c.listing(state["lid"])["status"] == "PUBLISHED":
                c.listing_action(state["lid"], "unpublish", {"reason": f"demo {c.run} cleanup"})
        finally:
            if state["pid"]:
                c.api("POST", f"/api/admin/v1/product-library/products/{state['pid']}/retire", {"reason": f"demo {c.run} cleanup"})
        c.poll(lambda: not c.gone_problems(slug) or "；".join(c.gone_problems(slug)), c.args.edit_deadline, "清理演示商品后页面消失")
    c.wait_idle()
    c.cleanups.append(restore)
    listing = {"categoryId": src["categoryId"], "content": content, "media": src.get("media") or [],
               "refNo": c.marker.upper()[:32], "slug": slug, "sort": 0}
    _, created = c.api("POST", "/api/admin/v1/b2b/listings/with-product",
                       {"backendCategoryId": str(prod["categoryId"]), "productTitleEn": titles["en"],
                        "requestId": uuid.uuid4().hex[:32], "listing": listing})
    state["lid"], state["pid"] = created["id"], created["productIds"][0]
    c.listing_action(state["lid"], "publish")
    c.poll(lambda: c.has_titles(slug, titles), c.args.edit_deadline, "演示商品发布后页面出现")
    t0 = now()
    c.api("POST", f"/api/admin/v1/product-library/products/{state['pid']}/block", {"reason": f"b2b demo {c.run}"})
    state["blocked"] = True
    forced = {"seen": False}

    def unpublished():
        if c.status().get("forced"):
            forced["seen"] = True
        return c.listing(state["lid"])["status"] == "UNPUBLISHED" or "展示仍是已发布"
    c.poll(unpublished, c.args.edit_deadline, "封禁后展示自动下架")
    m["seconds_to_unpublished"] = round(now() - t0, 2)
    c.poll(lambda: not c.gone_problems(slug) or "；".join(c.gone_problems(slug)), c.args.edit_deadline, "封禁后强制发布让页面消失")
    m["seconds_to_gone"] = round(now() - t0, 2)
    m["forcedSeen"] = forced["seen"]
    m["demoSlug"] = slug
    other = c.page(t["slug"], "en")
    if other.status != 200:
        raise StepFail(f"封禁演示商品后，别的商品 {t['slug']} 页面变成 {other.status}")
    return (f"不可逆：演示产品 {state['pid']} 已封禁（没有解封接口），展示 {slug} 保持下架；自动下架 {m['seconds_to_unpublished']}s，"
            f"页面消失 {m['seconds_to_gone']}s；别的商品不受影响")


def step_manual_noop(c: Ctx, m: dict) -> str:
    c.wait_idle()
    run_id = c.publish_site()
    r = c.wait_run(run_id)
    m["runId"], m["runStatus"] = run_id, r["status"]
    if r["status"] != "SKIPPED":
        raise StepFail(f"内容没变，手动发布期望 SKIPPED，实际 {r['status']}（可能有别的修改同时在发）")
    return f"发布记录 {run_id}：SKIPPED"


def step_rollback(c: Ctx, m: dict) -> str:
    c.wait_idle()
    live = c.status().get("liveVersion")
    prev = next((r["catalogVersion"] for r in c.runs() if r["status"] == "LIVE" and r.get("catalogVersion") and r["catalogVersion"] != live), None)
    if not prev:
        raise StepFail("没有上一个 LIVE 版本可回滚（发布记录里只有当前版本）")
    m.update(liveVersion=live, rollbackTo=prev)

    def site_version():
        r = c.site.get("/build-info.json")
        try:
            return json.loads(r.text).get("catalogVersion") if r.status == 200 else None
        except ValueError:
            return None

    def run_failed(run_id: str, what: str) -> None:
        r = next((x for x in c.runs() if x["id"] == run_id), None)
        if r and r["status"] == "FAILED":
            raise StepFail(f"{what}记录 {run_id} 失败：{r.get('failCode')} {r.get('failDetail') or ''}".strip())

    kb = {"id": None, "orig": None, "restored": True}

    def kb_restore():
        if kb["restored"]:
            return
        c.api("PUT", f"/api/admin/v1/b2b/kb/{kb['id']}", kb["orig"])
        kb["restored"] = True

    def restore():
        try:
            kb_restore()
        finally:
            if c.status().get("rolledBack"):
                c.wait_run(c.publish_site())
                c.poll(lambda: site_version() != prev or "站点仍是回滚版本", c.args.live_deadline, "手动发布后站点离开回滚版本")
    c.cleanups.append(restore)
    t0 = now()
    _, req = c.api("POST", "/api/admin/v1/b2b/publish/rollback", {"catalogVersion": prev})
    rb_id = req["runId"]

    def rolled():
        run_failed(rb_id, "回滚")
        return site_version() == prev or f"站点版本 {site_version()}"
    c.poll(rolled, c.args.live_deadline, "回滚后站点显示旧版本")
    m["seconds_to_rollback"] = round(now() - t0, 2)
    sleep(c.args.rounds * c.args.round_seconds)
    if site_version() != prev or not c.status().get("rolledBack"):
        raise StepFail(f"等 {c.args.rounds} 轮后站点不再停在回滚版本 {prev}（现在 {site_version()}）")

    # 非站点内容的修改（知识库草稿）让待发布标记亮起：随之而来的自动发布要记 SKIPPED，站点仍停在旧版
    data = c.api("GET", "/api/admin/v1/b2b/kb")[1]
    arts = data if isinstance(data, list) else (data or {}).get("items") or []
    art = next((a for a in arts if a.get("latest")), None)
    if art is None:
        raise StepFail("没有知识库文章可用来制造“非站点内容的修改”（先导入知识库）")
    lat = art["latest"]
    kb["id"] = art["id"]
    kb["orig"] = {"category": art["category"], "code": art["code"], "sort": art.get("sort") or 0,
                  "title": lat["title"], "body": lat["body"]}
    edited = json.loads(json.dumps(kb["orig"]))
    edited["body"]["en"] = f"{edited['body'].get('en') or ''} [{c.marker}]"
    last_id = max((int(r["id"]) for r in c.runs()), default=0)
    kb["restored"] = False
    t1 = now()
    c.api("PUT", f"/api/admin/v1/b2b/kb/{kb['id']}", edited)
    auto: dict = {}

    def auto_done():
        for r in c.runs():
            if int(r["id"]) > last_id and r.get("trigger") == "AUTO" and r["status"] in FINAL_RUN:
                auto.update(r)
                return True
        return "还没有自动发布记录"
    c.poll(auto_done, c.args.live_deadline, "知识库草稿修改后的自动发布")
    m["seconds_to_auto_run"] = round(now() - t1, 2)
    m["autoRunStatus"] = auto["status"]
    if auto["status"] != "SKIPPED":
        raise StepFail(f"回滚后的无关修改触发的自动发布期望 SKIPPED，实际 {auto['status']} {auto.get('failCode') or ''}".strip())
    if site_version() != prev or not c.status().get("rolledBack"):
        raise StepFail(f"自动发布 SKIPPED 之后站点不再停在回滚版本 {prev}（现在 {site_version()}）")
    kb_restore()

    run_id = c.publish_site()
    c.wait_run(run_id)
    c.poll(lambda: site_version() not in (prev, None) or f"站点版本 {site_version()}", c.args.live_deadline, "手动发布后站点回到最新")
    if c.status().get("rolledBack"):
        raise StepFail("手动发布后后台仍显示停在回滚版本")
    m["newestVersion"] = site_version()
    return (f"{live} → {prev}（{m['seconds_to_rollback']}s），等 {c.args.rounds} 轮仍停留；知识库草稿修改后自动发布 {auto['status']}"
            f"（{m['seconds_to_auto_run']}s）站点仍在旧版；手动发布后回到 {m['newestVersion']}")


def admin_down(c: Ctx) -> bool:
    try:
        req = urllib.request.Request(c.admin_url.rstrip("/") + "/api/admin/v1/session", headers={"User-Agent": UA})
        opener = urllib.request.build_opener(NoRedirect, urllib.request.HTTPSHandler(context=c.ssl))
        try:
            with opener.open(req, timeout=3) as r:
                return r.status in (502, 503, 504)
        except urllib.error.HTTPError as e:
            return e.code in (502, 503, 504)
    except (urllib.error.URLError, OSError):
        return True


def step_backend_down(c: Ctx, m: dict) -> str:
    if not c.args.backend_down:
        raise Skip("没加 --backend-down")
    if not c.admin_url:
        raise ConfigError("缺少 B2B_DEMO_ADMIN_URL")
    c.say(f"  请现在停掉后端（脚本不会自己停）：最多等 {c.args.backend_down_wait:g}s，轮询后台地址不可达……")
    t0 = now()
    c.poll(lambda: admin_down(c) or "后台仍可达", c.args.backend_down_wait, "等操作员停掉后端")
    m["seconds_until_down"] = round(now() - t0, 1)
    sm = c.site.get("/sitemap.xml")
    if sm.status != 200:
        raise StepFail(f"站点地图 {sm.status or sm.error}")
    paths = []
    for u in re.findall(r"<loc>\s*([^<\s]+)\s*</loc>", sm.text):
        p = urllib.parse.urlparse(u)
        paths.append(p.path or "/")
    if not paths:
        raise StepFail("站点地图里没有地址")

    def check(path):
        r = c.site.get(path, follow=5)
        return path, r.status, r.text if r.status == 200 else ""
    with concurrent.futures.ThreadPoolExecutor(max_workers=c.args.workers) as ex:
        pages = list(ex.map(check, paths))
    bad = [f"{p} {st}" for p, st, _ in pages if st != 200]
    if bad:
        raise StepFail(f"后端停止期间 {len(bad)}/{len(paths)} 个地址不是 200：" + "；".join(bad[:10]))
    prod_pages = [(p, t) for p, _, t in pages if re.match(r"^(/zh)?/product-(?!catalog)", p)] or [(p, t) for p, _, t in pages]
    step = max(1, len(prod_pages) // 5)
    sample = prod_pages[::step][:5]
    imgs: set[str] = set()
    for p, text in sample:
        for src in re.findall(r"""<img[^>]+?(?:src|data-src)=["']([^"']+)["']""", text):
            imgs.add(urllib.parse.urlparse(urllib.parse.urljoin(c.site.base + p, src)).geturl())
        for ss in re.findall(r"""srcset=["']([^"']+)["']""", text):
            for part in ss.split(","):
                if part.strip():
                    imgs.add(urllib.parse.urljoin(c.site.base + p, part.strip().split()[0]))

    def img(u):
        pu = urllib.parse.urlparse(u)
        r = c.site.get(pu.path + (f"?{pu.query}" if pu.query else ""), bust=False) if f"{pu.scheme}://{pu.netloc}" == c.site.base else Resp(0, {}, b"", [], error="外站")
        ctype = (r.headers.get("Content-Type") or "") if hasattr(r.headers, "get") else ""
        return u, r.status, ctype
    with concurrent.futures.ThreadPoolExecutor(max_workers=c.args.workers) as ex:
        res = list(ex.map(img, sorted(imgs)))
    badi = [f"{pu} {st} {ct}".strip() for pu, st, ct in res if st != 200 or not ct.startswith("image/")]
    m.update(sitemapUrls=len(paths), sampledPages=[p for p, _ in sample], images=len(res), badImages=len(badi))
    if badi:
        raise StepFail(f"{len(badi)}/{len(res)} 张图片加载失败：" + "；".join(badi[:10]))
    return f"后端停止后（{m['seconds_until_down']}s）站点地图 {len(paths)} 个地址全部 200，抽样 {len(sample)} 页的 {len(res)} 张图片全部可加载（请操作员恢复后端）"


FUNCS = {"preflight": step_preflight, "old_urls": step_old_urls, "edit_title": step_edit_title, "unpublish": step_unpublish,
         "block": step_block, "manual_noop": step_manual_noop, "rollback": step_rollback, "backend_down": step_backend_down}
NEEDS_ADMIN = {"preflight", "edit_title", "unpublish", "block", "manual_noop", "rollback"}


def run_step(c: Ctx, name: str) -> dict:
    c.cleanups = []
    t0 = now()
    status, detail, metrics = "PASS", "", {}
    try:
        detail = FUNCS[name](c, metrics) or ""
    except Skip as e:
        status, detail = "SKIPPED", str(e)
    except ConfigError:
        raise
    except StepFail as e:
        status, detail = "FAIL", str(e)
    except Exception as e:  # 意外错误也是 FAIL，不带堆栈（可能含地址）
        status, detail = "FAIL", f"{type(e).__name__}: {e}"
    finally:
        errors = []
        for fn in reversed(c.cleanups):
            try:
                fn()
            except Exception as e:
                errors.append(str(e) or e.__class__.__name__)
        if errors:
            status = "FAIL"
            detail = (detail + "；" if detail else "") + "还原失败：" + "；".join(errors)
    return {"name": name, "status": status, "seconds": round(now() - t0, 2), "detail": detail, "metrics": metrics}


# ------------------------------------------------------------------ 入口


def split(vals) -> list[str]:
    return [x.strip() for v in vals or [] for x in v.split(",") if x.strip()]


def resolve_steps(spec: list[str]) -> list[str]:
    out = []
    for s in spec:
        name = STEPS[int(s) - 1] if s.isdigit() and 1 <= int(s) <= len(STEPS) else s
        if name not in STEPS:
            raise ConfigError(f"未知步骤 {s}（可选：{', '.join(STEPS)} 或 1-{len(STEPS)}）")
        out.append(name)
    return out


def parse_args(argv):
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--only", action="append", help="只跑这些步骤（逗号分隔，名字或序号）")
    p.add_argument("--skip", action="append", help="跳过这些步骤")
    p.add_argument("--old-urls", help="master 站点地图（XML）或每行一个地址的文件")
    p.add_argument("--expect-old-urls", type=int, default=70, help="旧地址条数（缺省 70；0 = 不核对）")
    p.add_argument("--report", help="报告路径（写 <路径>.json 与 <路径>.md）")
    p.add_argument("--allow-block", action="store_true", help="允许第 5 步封禁演示商品（不可逆）")
    p.add_argument("--backend-down", action="store_true", help="跑第 8 步：等操作员停后端")
    p.add_argument("--backend-down-wait", type=float, default=600, help="等后端停掉的最长秒数")
    p.add_argument("--listing-slug", help="指定用来演示的已发布商品 slug（缺省取第一个中英文标题齐全的）")
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--secrets-file", help="含 BOOTSTRAP_ADMIN_PASSWORD 的文件（缺 DEMO_ADMIN_PASSWORD 时读）")
    p.add_argument("--poll-interval", type=float, default=15.0, help="轮询间隔秒")
    p.add_argument("--round-seconds", type=float, default=30.0, help="worker 发布轮询周期秒（回滚后等待用）")
    p.add_argument("--rounds", type=int, default=2, help="回滚后等待几轮")
    p.add_argument("--edit-deadline", type=float, default=900.0, help="改标题 / 下架 / 封禁到页面变化的上限秒（缺省 15 分钟）")
    p.add_argument("--live-deadline", type=float, default=1200.0, help="发布记录上线、回滚与还原的上限秒")
    p.add_argument("--idle-timeout", type=float, default=1500.0, help="等发布队列空闲的上限秒")
    p.add_argument("--workers", type=int, default=8)
    return p.parse_args(argv)


def write_report(path: str, ctx: Ctx, results: list[dict], started: str) -> None:
    base = Path(path)
    if base.suffix in (".json", ".md"):
        base = base.with_suffix("")
    base.parent.mkdir(parents=True, exist_ok=True)
    doc = {"runId": ctx.run, "startedAt": started, "siteHost": host_of(ctx.site_url), "adminHost": host_of(ctx.admin_url or ""),
           "failed": [r["name"] for r in results if r["status"] == "FAIL"], "steps": results}
    base.with_suffix(".json").write_text(json.dumps(doc, ensure_ascii=False, indent=2))
    rows = ["# B2B 步 1 验收演示报告", "", f"运行号 {ctx.run}，开始 {started}，站点 {doc['siteHost']}", "",
            "| 步骤 | 结果 | 秒 | 说明 |", "| --- | --- | --- | --- |"]
    for r in results:
        rows.append(f"| {r['name']} | {r['status']} | {r['seconds']} | {r['detail'].replace('|', '/')} |")
    base.with_suffix(".md").write_text("\n".join(rows) + "\n")


def main(argv=None, env=None, out=None) -> int:
    out = out or sys.stdout
    env = os.environ if env is None else env
    args = parse_args(argv)
    try:
        only, skip = resolve_steps(split(args.only)), resolve_steps(split(args.skip))
        if only and "backend_down" in only and not args.backend_down:
            raise ConfigError("第 8 步 backend_down 需要同时加 --backend-down（防止误以为会自动停后端）")
        selected = [s for s in STEPS if (not only or s in only) and s not in skip]
        ctx = Ctx(args, env, out)
        if any(s in NEEDS_ADMIN or (s == "backend_down" and args.backend_down) for s in selected) and not ctx.admin_url:
            raise ConfigError("缺少环境变量 B2B_DEMO_ADMIN_URL")
        refuse_production(ctx.admin_url, ctx.site_url)
        if any(s in NEEDS_ADMIN for s in selected):
            ctx.credentials()
    except ConfigError as e:
        print(f"配置错误：{e}", file=out)
        return 2
    started = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    ctx.say(f"B2B 步 1 验收演示 run={ctx.run} 站点={host_of(ctx.site_url)} 步骤={','.join(selected)}")
    results = []
    for name in selected:
        try:
            r = run_step(ctx, name)
        except ConfigError as e:
            print(f"配置错误：{e}", file=out)
            return 2
        results.append(r)
        ctx.say(f"[{r['status']}] {r['name']} {r['seconds']}s  {r['detail']}")
    fails = [r["name"] for r in results if r["status"] == "FAIL"]
    ctx.say(f"结果：{len(results) - len(fails)}/{len(results)} 通过" + (f"，FAIL：{', '.join(fails)}" if fails else ""))
    if args.report:
        write_report(args.report, ctx, results, started)
        ctx.say("报告已写出（.json / .md）")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
