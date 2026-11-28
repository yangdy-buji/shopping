#!/usr/bin/env python3
"""VS Mall 演示数据（变更 iteration-5 #670–#676；docs/runbook/data-init.md“演示数据”）。只用于 dev / staging，拒绝生产。

经管理后台接口（与运营相同的校验、审计与领域事件）幂等写入官网 12 件有图商品：
  - 品牌、后台类目（Apparel / Home & Living 两棵树，叶子带税码与 30 天默认退货政策，沿用 deploy/init 的做法）
  - color / size 规格属性（缺失时创建；缺少的可选值只追加，不删已有值）
  - 12 件商品：名称、价格、描述取官网（voyageseekllc.com），货号作 sellerSku；Pointelle Knit Cardigan（颜色 × 尺码）与
    Cotton Crew Tee（尺码）为多规格，其余单规格；图片经商品图片上传接口真实传到对象存储（MinIO），不用外链
  - offer：内容审核通过、设标准价、默认仓入库（INBOUND，演示用；生产用期初库存）、上架
  - 前台类目（图标用对应商品图）与绑定；首页楼层 PRODUCT_LIST “New arrivals”（服饰 8 件）、“The home edit”（家居 4 件），已存在则跳过
不下架、不修改已有的其他商品；已存在的演示商品按状态补齐缺的步骤（审核、定价、入库、上架），不重复入库。

    scripts/ops/seed-demo-catalog.py --dry-run                         # 预演 dev（http://localhost:8001）：登录后只读比对，打印将要做的事
    scripts/ops/seed-demo-catalog.py                                   # 写入 dev
    scripts/ops/seed-demo-catalog.py --env staging --admin http://localhost:9001 --dry-run

凭据（不打印、不写入任何文件）：邮箱 SEED_ADMIN_EMAIL，或 secrets 文件的 BOOTSTRAP_ADMIN_EMAIL（缺省 admin@example.test）；
密码 SEED_ADMIN_PASSWORD，或 secrets 文件（--secrets-file，缺省 ~/.config/yuanyuan/{env}.secrets）的 BOOTSTRAP_ADMIN_PASSWORD
（首次登录改过密码的以环境变量为准）；TOTP 密钥 --totp-file（缺省 ~/.config/yuanyuan/{env}-admin-totp）或 SEED_ADMIN_TOTP_SECRET，
或一次性验证码 SEED_ADMIN_TOTP。管理员尚未绑定 TOTP 时失败（不替人绑定）。
退出码：0 成功；1 接口错误；2 参数错误或拒绝执行（生产、未知主机）。只用标准库。
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import http.cookiejar
import ipaddress
import json
import os
import ssl
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

UA = "yuanyuan-seed-demo-catalog/1.0"
SECRETS_DIR = Path(os.environ.get("SHOP_SECRETS_DIR", Path.home() / ".config" / "yuanyuan"))
DEFAULT_ADMIN = {"dev": "http://localhost:8001", "staging": "http://localhost:9001"}
DEFAULT_IMAGES = Path.home() / "works" / "voyageseek" / "assets" / "images" / "products"
ALLOWED_ENVS = ("dev", "staging")

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "lib"))
import passport_login  # noqa: E402  员工登录 PASSPORT 模式时经 Passport 登录
LOCAL_HOSTS = {"localhost", "host.docker.internal"}
NON_PROD_LABELS = {"dev", "staging"}

TAX_CODE = "txcd_99999999"  # 与 deploy/init/catalog.json 一致（General – Tangible Goods），专用税码待财务确认
RETURN_POLICY = {"returnable": True, "returnDays": 30, "buyerPaysReturnShipping": False, "policyVersion": "v1"}
BRAND = "VS Mall"
STOCK_PER_OFFER = 50
SIZE_ABBR = {"Small": "S", "Medium": "M", "Large": "L", "X-Large": "XL"}
ATTRIBUTES = {
    "color": {"name": "Color", "type": "VARIANT", "inputType": "SINGLE", "values": ["Green", "Oatmeal"]},
    "size": {"name": "Size", "type": "VARIANT", "inputType": "SINGLE", "values": ["Small", "Medium", "Large", "X-Large"]},
}

# 后台类目：根 → 叶子；前台类目同名同结构，叶子绑定同名后台叶子，图标用 icon 指定商品的图
CATEGORIES = {
    "Apparel": {"Tops & Tees": "cotton-crew-tee", "Knitwear": "pointelle-knit-cardigan",
                "Bottoms": "linen-drawstring-shorts", "Accessories": "ribbed-knit-beanie"},
    "Home & Living": {"Pillows & Throws": "stonewashed-linen-pillow-cover", "Bath": "cotton-bath-towel",
                      "Candles & Scents": "soy-wax-candle", "Kitchen & Table": "ceramic-mug"},
}
ROOT_ICON = {"Apparel": "linen-blend-relaxed-shirt", "Home & Living": "stonewashed-linen-pillow-cover"}

# 官网商品（~/.cache/shop-verify/vsmall-redesign/site-products.txt 与 voyageseekllc.com 商品页）：名称、价格、描述逐字取官网；
# 重量为演示用的合理值（磅）；variants 为演示规格（官网单规格，示意多规格选择器）
PRODUCTS = [
    {"slug": "linen-blend-relaxed-shirt", "sku": "VS-AP-001", "title": "Linen-Blend Relaxed Shirt", "price": "48.00",
     "category": "Apparel/Tops & Tees", "weightLb": "0.6",
     "description": "A short-sleeve shirt in a linen-blend fabric that works on its own in warm weather or layered open over a tee. "
                    "A band collar and straight hem keep it simple and versatile."},
    {"slug": "cotton-crew-tee", "sku": "VS-AP-002", "title": "Cotton Crew Tee", "price": "24.00",
     "category": "Apparel/Tops & Tees", "weightLb": "0.4",
     "variants": {"size": ["Small", "Medium", "Large", "X-Large"]},
     "description": "A wardrobe staple in cotton jersey with a ribbed crewneck and a regular fit that sits comfortably whether "
                    "tucked in or worn loose."},
    {"slug": "linen-drawstring-shorts", "sku": "VS-AP-003", "title": "Linen Drawstring Shorts", "price": "42.00",
     "category": "Apparel/Bottoms", "weightLb": "0.5",
     "description": "Lightweight linen shorts with a drawstring waistband and side pockets. A relaxed cut for warm days, "
                    "travel and weekends."},
    {"slug": "pointelle-knit-cardigan", "sku": "VS-AP-004", "title": "Pointelle Knit Cardigan", "price": "62.00",
     "category": "Apparel/Knitwear", "weightLb": "0.9",
     "variants": {"color": ["Green", "Oatmeal"], "size": ["Small", "Medium", "Large"]},
     "description": "A knit cardigan with an open pointelle pattern, a V-neck, ribbed cuffs and a button front. Light enough "
                    "to layer through the seasons."},
    {"slug": "everyday-midi-skirt", "sku": "VS-AP-005", "title": "Everyday Midi Skirt", "price": "46.00",
     "category": "Apparel/Bottoms", "weightLb": "0.6",
     "description": "A softly flared A-line skirt in a small floral print that falls to mid-calf, with a covered elastic "
                    "waistband. Easy to wear with tees or knits."},
    {"slug": "plaid-zip-overshirt", "sku": "VS-AP-006", "title": "Plaid Zip Overshirt", "price": "68.00",
     "category": "Apparel/Tops & Tees", "weightLb": "1.2",
     "description": "A brushed plaid overshirt that wears like a light jacket, with a zip front, a point collar and flap chest "
                    "pockets, and room to layer a tee or knit underneath."},
    {"slug": "french-terry-sweatshirt", "sku": "VS-AP-007", "title": "French Terry Sweatshirt", "price": "52.00",
     "category": "Apparel/Tops & Tees", "weightLb": "1.1",
     "description": "A classic crewneck sweatshirt in French terry, finished with a ribbed collar, cuffs and hem. A relaxed fit "
                    "for weekends, travel and everything in between."},
    {"slug": "ribbed-knit-beanie", "sku": "VS-AP-008", "title": "Ribbed Knit Beanie", "price": "22.00",
     "category": "Apparel/Accessories", "weightLb": "0.25",
     "description": "A rib-knit beanie with a deep fold-over cuff that can be worn slouchy or snug."},
    {"slug": "ceramic-mug", "sku": "VS-HO-001", "title": "Ceramic Mug", "price": "18.00",
     "category": "Home & Living/Kitchen & Table", "weightLb": "1.0",
     "description": "A glazed ceramic mug with a comfortable handle, sized for a generous cup of coffee or tea."},
    {"slug": "stonewashed-linen-pillow-cover", "sku": "VS-HO-002", "title": "Stonewashed Linen Pillow Cover",
     "price": "32.00", "category": "Home & Living/Pillows & Throws", "weightLb": "0.5",
     "description": "A pillow cover in stonewashed linen for a soft, lived-in texture, with a hidden zipper along one edge. "
                    "Insert not included."},
    {"slug": "cotton-bath-towel", "sku": "VS-HO-003", "title": "Cotton Bath Towel", "price": "28.00",
     "category": "Home & Living/Bath", "weightLb": "1.3",
     "description": "A bath towel in cotton terry, easy to fold or roll for the shelf."},
    {"slug": "soy-wax-candle", "sku": "VS-HO-004", "title": "Soy Wax Candle", "price": "24.00",
     "category": "Home & Living/Candles & Scents", "weightLb": "1.4",
     "description": "A soy wax candle in a reusable glass jar, with a warm cedar and fig scent for the living room, bedroom "
                    "or desk."},
]
FLOORS = [
    {"title": "New arrivals", "root": "Apparel"},
    {"title": "The home edit", "root": "Home & Living"},
]


class SeedError(RuntimeError):
    pass


class Refused(SeedError):
    """拒绝执行（生产或不在白名单的主机），退出码 2。"""


# ------------------------------------------------------------------ 纯逻辑（scripts/test_seed_demo_catalog.py 覆盖）


def guard_target(env: str, admin_url: str) -> str:
    """只允许 dev / staging，且管理后台主机在白名单：本机回环 / localhost，或域名里带 dev / staging 标签
    （如 admin.dev.example.com）。其余（含生产域名、任意外部主机）一律拒绝。返回主机名。"""
    if env not in ALLOWED_ENVS:
        raise Refused(f"拒绝在 {env!r} 执行：演示数据只用于 {'/'.join(ALLOWED_ENVS)}")
    parsed = urllib.parse.urlparse(admin_url)
    host = (parsed.hostname or "").lower()
    if parsed.scheme not in ("http", "https") or not host:
        raise Refused(f"管理后台地址不合法：{admin_url!r}")
    try:
        if ipaddress.ip_address(host).is_loopback:
            return host
        raise Refused(f"拒绝：{host} 不是本机地址（只允许回环地址或带 dev / staging 标签的域名）")
    except ValueError:
        pass
    if host in LOCAL_HOSTS or host.endswith(".localhost"):
        return host
    # 子域标签（去掉注册域与顶级域，dev.com 这类不算）；一级子域写法 admin-staging.example.com 按连字符拆开再看
    # （staging 经 Cloudflare Tunnel 用一级子域，2026-11-27 用户决定，vs-server.md 第 6 节）
    labels = set(host.split(".")[:-2])
    labels |= {part for label in list(labels) for part in label.split("-")}
    if labels & NON_PROD_LABELS:
        if env == "dev" and "staging" in labels and "dev" not in labels:
            raise Refused(f"拒绝：--env dev 却指向 staging 主机 {host}")
        return host
    raise Refused(f"拒绝：{host} 不在演示环境白名单（只允许回环地址或带 dev / staging 标签的域名）")


def variant_sku(base: str, combo: dict[str, str]) -> str:
    """规格货号：VS-AP-004 + 颜色前三个字母 + 尺码缩写，如 VS-AP-004-GRE-S。"""
    parts = [base]
    if "color" in combo:
        parts.append(combo["color"][:3].upper())
    if "size" in combo:
        parts.append(SIZE_ABBR.get(combo["size"], combo["size"].upper()))
    return "-".join(parts)


def expand_variants(product: dict) -> list[dict]:
    """商品 → offer 列表：单规格一个（货号即官网货号），多规格为 color × size 的笛卡儿积（顺序固定，第一个为默认变体）。"""
    dims = product.get("variants") or {}
    if not dims:
        return [{"sku": product["sku"], "combo": {}, "title": product["title"]}]
    combos: list[dict[str, str]] = [{}]
    for code in ("color", "size"):
        if code in dims:
            combos = [{**c, code: v} for c in combos for v in dims[code]]
    return [{"sku": variant_sku(product["sku"], c), "combo": c,
             "title": f"{product['title']} - {', '.join(c[k] for k in ('color', 'size') if k in c)}"} for c in combos]


def offer_steps(offer: dict | None, available: float | None, has_price: bool) -> list[str]:
    """已有 offer（或没有）按状态补齐缺的步骤，幂等：
    create → review（内容审核未通过）→ price（无有效价）→ inbound（可售为 0）→ shelf（草稿）。
    入库单的 requestId 固定（vsmall-demo:inbound:{offerId}），服务端按它去重：同一 offer 只会入库一次，卖空后重跑也不会再入。
    已上架的不动；BANNED / OFF_SHELF（有人手动下架）不再上架，交给人工。"""
    if offer is None:
        return ["create", "review", "price", "inbound", "shelf"]
    status = offer.get("status")
    if status == "BANNED":
        return []
    steps = []
    if offer.get("contentReviewStatus") != "APPROVED":
        steps.append("review")
    if not has_price:
        steps.append("price")
    if available is None or available <= 0:
        steps.append("inbound")
    if status == "DRAFT":
        steps.append("shelf")
    return steps


def missing_values(have: list[str], want: list[str]) -> list[str]:
    s = set(have)
    return [v for v in want if v not in s]


def unit_cost(price: str) -> str:
    """演示用单位成本：售价的 40%（两位小数）。"""
    cents = round(int(round(float(price) * 100)) * 0.4)
    return f"{cents / 100:.2f}"


def read_kv(path: Path) -> dict:
    if not path.exists():
        return {}
    out = {}
    for line in path.read_text().splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def totp(secret: str, at: float | None = None) -> str:
    key = base64.b32decode(secret.upper().replace(" ", "") + "=" * (-len(secret.replace(" ", "")) % 8))
    h = hmac.new(key, struct.pack(">Q", int((time.time() if at is None else at) // 30)), hashlib.sha1).digest()
    o = h[-1] & 0x0F
    return f"{(struct.unpack('>I', h[o:o + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def image_file(images: Path, slug: str) -> Path:
    return images / f"{slug}-1200.webp"


def check_images(images: Path) -> list[str]:
    return [str(image_file(images, p["slug"])) for p in PRODUCTS if not image_file(images, p["slug"]).is_file()]


# ------------------------------------------------------------------ HTTP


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

    def request(self, method: str, path: str, body=None, check: bool = True):
        h = {"Content-Type": "application/json", "User-Agent": UA}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self._xsrf()
        req = urllib.request.Request(self.base + path, data=None if body is None else json.dumps(body).encode(),
                                     method=method, headers=h)
        try:
            with self.opener.open(req, timeout=60) as r:
                status, text = r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            status, text = e.code, e.read().decode()
        if check and not 200 <= status < 300:
            raise SeedError(f"{method} {path} → {status} {text[:300]}")
        try:
            return status, (json.loads(text) if text else None)
        except json.JSONDecodeError:
            return status, None

    def get(self, path):
        return self.request("GET", path)[1]

    def post(self, path, body=None):
        return self.request("POST", path, body)[1]

    def put(self, path, body=None):
        return self.request("PUT", path, body)[1]

    def upload(self, ticket: dict, data: bytes):
        """按预签名地址 PUT 到对象存储（带签发时的 Content-Type）。"""
        req = urllib.request.Request(ticket["putUrl"], data=data, method="PUT",
                                     headers={"Content-Type": ticket["contentType"], "User-Agent": UA})
        try:
            with urllib.request.urlopen(req, timeout=120, context=self.ctx) as r:
                if not 200 <= r.status < 300:
                    raise SeedError(f"上传图片失败：{r.status}")
        except urllib.error.HTTPError as e:
            raise SeedError(f"上传图片失败：{e.code} {e.read().decode()[:200]}") from e


def wait(fn, seconds, what, interval=1.0):
    deadline = time.time() + seconds
    last = None
    while time.time() < deadline:
        try:
            last = fn()
            if last:
                return last
        except SeedError as e:
            last = e
        time.sleep(interval)
    raise SeedError(f"等待超时：{what}（{last}）")


# ------------------------------------------------------------------ 写入


class Seeder:
    def __init__(self, a: Admin, args):
        self.a = a
        self.dry = args.dry_run
        self.images = Path(args.images).expanduser()
        self.stock = args.stock
        self.planned = 0
        self.image_urls: dict[str, str | None] = {}
        self.product_ids: dict[str, str] = {}  # slug → 默认变体 productId（楼层用）

    def plan(self, text):
        self.planned += 1
        print(("  [PLAN]   " if self.dry else "  [DO]     ") + text)

    @staticmethod
    def same(text):
        print("  [OK]     " + text)

    # -------------------------------------------------------------- 图片

    def image(self, slug: str) -> str | None:
        """商品图上传到对象存储（每个 slug 一次），返回访问地址；预演时不上传。"""
        if slug in self.image_urls:
            return self.image_urls[slug]
        path = image_file(self.images, slug)
        if self.dry:
            self.plan(f"上传图片 {path.name}（{path.stat().st_size // 1024} KB）")
            self.image_urls[slug] = None  # 预演：同一张图只计一次
            return None
        data = path.read_bytes()
        t = self.a.post("/api/admin/v1/product-library/media/uploads",
                        {"fileName": path.name, "contentType": "image/webp", "sizeBytes": len(data)})
        self.a.upload(t, data)
        print(f"  [DO]     上传图片 {path.name} → {t['objectKey']}")
        self.image_urls[slug] = t["publicUrl"]
        return t["publicUrl"]

    # -------------------------------------------------------------- 基础数据

    def brand(self) -> str | None:
        print("==> 品牌")
        have = next((b for b in self.a.get("/api/admin/v1/catalog/brands") if b["name"] == BRAND), None)
        if have:
            self.same(f"品牌 {BRAND}")
            return have["brandId"]
        self.plan(f"品牌 {BRAND}")
        return None if self.dry else self.a.post("/api/admin/v1/catalog/brands", {"name": BRAND, "enabled": True})["id"]

    def attributes(self) -> dict[str, dict[str, str]]:
        """返回 code → {值: valueId}；缺的属性新建，缺的可选值追加（保留已有值）。"""
        print("==> 规格属性")
        existing = {x["code"]: x for x in self.a.get("/api/admin/v1/catalog/attributes")}
        for code, spec in ATTRIBUTES.items():
            have = existing.get(code)
            if have is None:
                self.plan(f"属性 {code}（{spec['values']}）")
                if not self.dry:
                    self.a.post("/api/admin/v1/catalog/attributes", {"code": code, **spec, "unit": None})
                continue
            if have.get("type") != "VARIANT":
                raise SeedError(f"属性 {code} 已存在但不是规格属性（{have.get('type')}），请人工处理")
            values = [v["value"] for v in have.get("values") or []]
            add = missing_values(values, spec["values"])
            if add:
                self.plan(f"属性 {code} 追加可选值 {add}")
                if not self.dry:
                    self.a.put(f"/api/admin/v1/catalog/attributes/{have['attributeId']}",
                               {"code": code, "name": have["name"], "type": have["type"], "inputType": have["inputType"],
                                "unit": have.get("unit"), "values": values + add})
            else:
                self.same(f"属性 {code}")
        if self.dry:
            return {}
        out = {}
        for x in self.a.get("/api/admin/v1/catalog/attributes"):
            if x["code"] in ATTRIBUTES:
                out[x["code"]] = {"id": x["attributeId"], **{v["value"]: v["valueId"] for v in x.get("values") or []}}
        return out

    def categories(self) -> dict[str, str]:
        print("==> 后台类目")
        tree = self.a.get("/api/admin/v1/catalog/categories")
        paths: dict[str, str] = {}
        for root, leaves in CATEGORIES.items():
            node = next((c for c in tree if c["name"] == root), None)
            rid = node["categoryId"] if node else None
            if node:
                self.same(f"类目 {root}")
            else:
                self.plan(f"类目 {root}")
                if not self.dry:
                    rid = self.a.post("/api/admin/v1/catalog/categories", {"name": root, "sort": None})["id"]
            for i, leaf in enumerate(leaves):
                have = next((c for c in (node or {}).get("children") or [] if c["name"] == leaf), None)
                if have:
                    self.same(f"类目 {root}/{leaf}")
                    paths[f"{root}/{leaf}"] = have["categoryId"]
                    continue
                self.plan(f"类目 {root}/{leaf}（税码 {TAX_CODE}，退货 30 天）")
                if not self.dry:
                    paths[f"{root}/{leaf}"] = self.a.post("/api/admin/v1/catalog/categories", {
                        "parentId": rid, "name": leaf, "sort": (i + 1) * 10, "taxCode": TAX_CODE,
                        "defaultReturnPolicy": RETURN_POLICY, "defaultHandlingDays": 1})["id"]
        return paths

    # -------------------------------------------------------------- 商品

    def warehouse(self) -> str:
        whs = self.a.get("/api/admin/v1/inventory/warehouses")
        default = next((w for w in whs if w.get("isDefault")), None)
        if default is None:
            raise SeedError("没有默认仓：先在管理后台“库存 / 仓库”设默认仓")
        return default["warehouseId"]

    def find_offer(self, sku: str) -> dict | None:
        rows = self.a.get(f"/api/admin/v1/offers?keyword={urllib.parse.quote(sku)}&size=100")["items"]
        return next((o for o in rows if o["sellerSku"] == sku), None)

    def stock_row(self, offer_id: str) -> dict | None:
        rows = self.a.get(f"/api/admin/v1/inventory/stocks?keyword={offer_id}&size=100")["items"]
        return next((r for r in rows if r["offerId"] == offer_id), None)

    def has_price(self, offer_id: str) -> bool:
        return bool((self.a.get(f"/api/admin/v1/prices/offers/{offer_id}") or {}).get("effective"))

    def products(self, cats, attrs, brand_id, warehouse_id):
        print("==> 商品（12 件，按货号 sellerSku 幂等）")
        for p in PRODUCTS:
            variants = expand_variants(p)
            print(f"  -- {p['title']}（{p['sku']}，${p['price']}，{len(variants)} 个规格）")
            family_id = None
            for idx, v in enumerate(variants):
                offer = self.find_offer(v["sku"])
                if offer is not None and offer.get("productId"):
                    if idx == 0:
                        self.product_ids[p["slug"]] = offer["productId"]
                        family_id = family_id or self.a.get(
                            f"/api/admin/v1/product-library/products/{offer['productId']}")["familyId"]
                    stock = self.stock_row(offer["offerId"])
                    avail = float(stock["available"]) if stock else None
                    steps = offer_steps(offer, avail, self.has_price(offer["offerId"]))
                    if not steps:
                        self.same(f"{v['sku']}（{offer['status']}）")
                        continue
                else:
                    steps = offer_steps(None, None, False)
                if self.dry:
                    self.plan(f"{v['sku']}：{' → '.join(steps)}")
                    if "create" in steps:
                        self.image(p["slug"])
                    continue
                if "create" in steps:
                    family_id = family_id or self.family(p, cats, attrs, brand_id)
                    offer = self.create(p, v, family_id, attrs, brand_id)
                    if idx == 0:
                        self.product_ids[p["slug"]] = offer["productId"]
                self.advance(p, v, offer, steps, warehouse_id)

    def family(self, p, cats, attrs, brand_id) -> str:
        cat = cats[p["category"]]
        rows = self.a.get(f"/api/admin/v1/product-library/families?categoryId={cat}"
                          f"&keyword={urllib.parse.quote(p['title'])}&size=100")["items"]
        have = next((f for f in rows if f["name"] == p["title"]), None)
        if have:
            return have["familyId"]
        dims = [attrs[c]["id"] for c in ("color", "size") if c in (p.get("variants") or {})]
        self.plan(f"款 {p['title']}" + (f"（规格维度 {list((p.get('variants') or {}).keys())}）" if dims else ""))
        return self.a.post("/api/admin/v1/product-library/families",
                           {"categoryId": cat, "brandId": brand_id, "name": p["title"], "variantAttrIds": dims})["id"]

    def create(self, p, v, family_id, attrs, brand_id) -> dict:
        url = self.image(p["slug"])
        variant_attrs = [{"attrId": attrs[c]["id"], "valueId": attrs[c][val]} for c, val in v["combo"].items()]
        product = self.a.post("/api/admin/v1/product-library/products", {
            "requestId": f"vsmall-demo:product:{v['sku']}", "familyId": family_id, "type": "GOODS", "brandId": brand_id,
            "modelNumber": v["sku"], "title": p["title"], "variantAttrs": variant_attrs, "attrs": [],
            "mainImage": url, "media": [{"mediaType": "IMAGE", "url": url, "altText": p["title"]}],
            "detailHtml": f"<p>{p['description']}</p>", "weightLb": p["weightLb"]})["productId"]
        self.plan(f"{v['sku']}：产品 {product}")
        offer_id = self.a.post("/api/admin/v1/offers", {
            "requestId": f"vsmall-demo:offer:{v['sku']}", "sellerSku": v["sku"], "productId": product,
            "fulfillmentType": "PHYSICAL", "returnPolicy": RETURN_POLICY, "publishIntent": True})["offerId"]
        wait(lambda: self.stock_row(offer_id), 60, f"offer {offer_id} 建库存行")
        return {"offerId": offer_id, "productId": product, "status": "DRAFT"}

    def advance(self, p, v, offer, steps, warehouse_id):
        oid = offer["offerId"]
        if "review" in steps and self.a.get(f"/api/admin/v1/offers/{oid}").get("contentReviewStatus") != "APPROVED":
            self.a.post(f"/api/admin/v1/product-reviews/offers/{oid}/content-review", {"approve": True})
        if "price" in steps:
            rid = f"vsmall-demo:price:{oid}"
            r = self.a.post("/api/admin/v1/prices/changes", {"requestId": rid, "reason": "VS Mall demo catalog", "items": [
                {"offerId": oid, "type": "REGULAR", "amount": {"amount": p["price"], "currency": "USD"}}]})
            status = {i.get("status") for i in (r or {}).get("items") or []}
            if "NEED_CONFIRM" in status:
                self.a.post(f"/api/admin/v1/prices/changes/{rid}/confirm")
            elif status - {"APPLIED"}:
                raise SeedError(f"{v['sku']} 设价未生效：{r}")
        if "inbound" in steps:
            no = self.a.post("/api/admin/v1/inventory/adjustments", {
                "requestId": f"vsmall-demo:inbound:{oid}", "warehouseId": warehouse_id, "type": "INBOUND",
                "supplierName": "VS Mall demo", "remark": "VS Mall demo catalog（演示数据，非期初）",
                "lines": [{"offerId": oid, "quantity": str(self.stock), "unitCost": unit_cost(p["price"])}]})["adjustmentNo"]
            st, body = self.a.request("POST", f"/api/admin/v1/inventory/adjustments/{no}/confirm", check=False)
            if not 200 <= st < 300 and st != 409:
                raise SeedError(f"确认入库单 {no} 失败：{st} {body}")
        if "shelf" in steps:
            def on_shelf():
                return self.a.get(f"/api/admin/v1/offers/{oid}")["status"] == "ON_SHELF"
            try:
                wait(on_shelf, 20, f"offer {oid} 自动上架")
            except SeedError:
                r = self.a.post("/api/admin/v1/offers/on-shelf", {"offerIds": [oid]})
                if (r or {}).get("failed"):
                    raise SeedError(f"{v['sku']} 上架失败：{r['failed']}")
        print(f"  [DO]     {v['sku']}：{' → '.join(steps)}")

    # -------------------------------------------------------------- 前台类目与楼层

    def frontend(self, cats):
        print("==> 前台类目（图标用商品图）与绑定")
        tree = self.a.get("/api/admin/v1/catalog/frontend-categories")
        for i, (root, leaves) in enumerate(CATEGORIES.items()):
            node = next((c for c in tree if c["name"] == root), None)
            rid = node["frontendCategoryId"] if node else None
            if node:
                self.same(f"前台类目 {root}")
            else:
                self.plan(f"前台类目 {root}")
                if not self.dry:
                    rid = self.a.post("/api/admin/v1/catalog/frontend-categories", {
                        "name": root, "icon": self.image(ROOT_ICON[root]), "sort": 100 + i * 10, "enabled": True})["id"]
            for j, (leaf, slug) in enumerate(leaves.items()):
                have = next((c for c in (node or {}).get("children") or [] if c["name"] == leaf), None)
                fid = have["frontendCategoryId"] if have else None
                if have:
                    self.same(f"前台类目 {root}/{leaf}")
                else:
                    self.plan(f"前台类目 {root}/{leaf}（图标 {slug}）")
                    if not self.dry:
                        fid = self.a.post("/api/admin/v1/catalog/frontend-categories", {
                            "parentId": rid, "name": leaf, "icon": self.image(slug), "sort": (j + 1) * 10,
                            "enabled": True})["id"]
                want = cats.get(f"{root}/{leaf}")
                current = (have or {}).get("categoryIds") or []
                if want and want in current:
                    continue
                if current:
                    print(f"  [SKIP]   前台类目 {root}/{leaf} 已绑定其他类目，不覆盖")
                    continue
                self.plan(f"前台类目 {root}/{leaf} 绑定 {root}/{leaf}")
                if not self.dry:
                    self.a.put(f"/api/admin/v1/catalog/frontend-categories/{fid}/bindings", {"categoryIds": [want]})

    def floors(self):
        print("==> 首页楼层")
        existing = self.a.get("/api/admin/v1/cms/home/floors?page=HOME")
        for f in FLOORS:
            have = next((x for x in existing if x["title"] == f["title"] and x["type"] == "PRODUCT_LIST"), None)
            if have:
                self.same(f"楼层 {f['title']}（{have['status']}，已存在则跳过）")
                continue
            slugs = [p["slug"] for p in PRODUCTS if p["category"].startswith(f["root"] + "/")]
            self.plan(f"楼层 PRODUCT_LIST {f['title']}（{len(slugs)} 件）并发布")
            if self.dry:
                continue
            ids = [self.product_ids[s] for s in slugs if s in self.product_ids]
            floor = self.a.post("/api/admin/v1/cms/home/floors", {
                "page": "HOME", "type": "PRODUCT_LIST", "title": f["title"], "content": {"productIds": ids}})
            self.a.post(f"/api/admin/v1/cms/home/floors/{floor['id']}/publish", {"version": floor["version"]})


def passport_mode(a: Admin) -> bool:
    st, cfg = a.request("GET", "/api/admin/v1/auth/config", check=False)
    return st == 200 and (cfg or {}).get("mode") == "PASSPORT"


def login(a: Admin, args) -> None:
    if passport_mode(a):
        # 员工登录 PASSPORT 模式（变更 5-#785）：用 Passport 测试员工（账号文件 PASSPORT_STAFF_FILE，键 SEED_PASSPORT_ACCOUNT，
        # 缺省 admin）经授权码流程登录，见 docs/runbook/passport-staff-login.md「脚本登录」
        try:
            passport_login.admin_login(a.base, a.jar, passport_login.load_account(os.environ.get("SEED_PASSPORT_ACCOUNT") or "admin"))
        except passport_login.PassportLoginError as e:
            raise SeedError(f"管理员经 Passport 登录失败：{e}") from e
        return
    secrets = read_kv(Path(args.secrets_file).expanduser())
    email = os.environ.get("SEED_ADMIN_EMAIL") or secrets.get("BOOTSTRAP_ADMIN_EMAIL") or "admin@example.test"
    password = os.environ.get("SEED_ADMIN_PASSWORD") or secrets.get("BOOTSTRAP_ADMIN_PASSWORD")
    if not password:
        raise SeedError(f"缺少管理员密码：设 SEED_ADMIN_PASSWORD 或检查 {args.secrets_file}")
    totp_file = Path(args.totp_file).expanduser()
    secret = os.environ.get("SEED_ADMIN_TOTP_SECRET") or (totp_file.read_text().strip() if totp_file.is_file() else None)
    code = os.environ.get("SEED_ADMIN_TOTP") or (totp(secret) if secret else None)
    if not code:
        raise SeedError(f"缺少 TOTP：设 SEED_ADMIN_TOTP / SEED_ADMIN_TOTP_SECRET 或检查 {totp_file}")
    st, r = a.request("POST", "/api/admin/v1/auth/login", {"email": email, "password": password, "totp": code}, check=False)
    if not 200 <= st < 300 or (r or {}).get("status") == "MFA_ENROLL_REQUIRED":
        raise SeedError(f"管理员登录失败：{st} {(r or {}).get('code') or (r or {}).get('status')}")


def parse_args(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--env", default="dev", help="目标环境：dev（默认）或 staging；其余一律拒绝")
    p.add_argument("--admin", help="管理后台地址（缺省 dev http://localhost:8001，staging http://localhost:9001）")
    p.add_argument("--images", default=str(DEFAULT_IMAGES), help="官网商品图目录（读 {slug}-1200.webp）")
    p.add_argument("--stock", type=int, default=STOCK_PER_OFFER, help="每个 offer 入库件数（默认 50）")
    p.add_argument("--dry-run", action="store_true", help="预演：登录后只读比对，打印将要做的事，不写入、不上传")
    p.add_argument("--secrets-file", help="缺省 ~/.config/yuanyuan/{env}.secrets")
    p.add_argument("--totp-file", help="管理员 TOTP 密钥文件，缺省 ~/.config/yuanyuan/{env}-admin-totp")
    p.add_argument("--ca-file", help="自签名证书（域名方式访问时）")
    args = p.parse_args(argv)
    args.admin = args.admin or DEFAULT_ADMIN.get(args.env, "")
    args.secrets_file = args.secrets_file or str(SECRETS_DIR / f"{args.env}.secrets")
    args.totp_file = args.totp_file or str(SECRETS_DIR / f"{args.env}-admin-totp")
    if args.stock <= 0:
        p.error("--stock 必须为正数")
    return args


def main(argv=None) -> int:
    args = parse_args(argv)
    try:
        host = guard_target(args.env, args.admin)
    except Refused as e:
        print(str(e), file=sys.stderr)
        return 2
    missing = check_images(Path(args.images).expanduser())
    if missing:
        print(f"缺少商品图：{missing}", file=sys.stderr)
        return 2
    ctx = ssl.create_default_context(cafile=args.ca_file) if args.ca_file else None
    a = Admin(args.admin, ctx)
    print(f"目标：{args.env}（{host}）{'预演' if args.dry_run else '写入'}")
    try:
        login(a, args)
        s = Seeder(a, args)
        brand_id = s.brand()
        attrs = s.attributes()
        cats = s.categories()
        warehouse_id = s.warehouse()
        s.products(cats, attrs, brand_id, warehouse_id)
        s.frontend(cats)
        s.floors()
    except SeedError as e:
        print(f"失败：{e}", file=sys.stderr)
        return 1
    print(f"\n完成：{'将执行' if args.dry_run else '已执行'} {s.planned} 项" + ("（预演，未写入；去掉 --dry-run 执行）" if args.dry_run else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
