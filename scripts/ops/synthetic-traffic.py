#!/usr/bin/env python3
"""staging 每日合成流量（迭代 4 切片 1；上线检查表“staging 连续 5 天零差异”的数据来源）。

每天经网关的真实接口在 staging 走一遍四类交易，次日洛杉矶 03:00–04:00 的巡检（report.consistency-check、report.amount-check）
与对账汇总（report.recon-summary）会核对这些订单；连续零差异天数见管理后台“资金与结算 · 每日对账”。

  1. 下单：下单 → 付款 → 自动打单 → 扫码出库 → 轨迹签收
  2. 冷静期取消：付款后冷静期内一键取消 → 售后拦截 → 原路退款
  3. 退货：下单发货签收 → 政策内退货 → 预付面单 → 退货签收 → 到仓验收 → 退款
  4. 满减加券单：满 100 减 10 + $5 券（范围只含合成商品）→ 发货签收 → 部分退货（首扫即退）

只操作 compose 项目 shop-staging（买家站 9000、管理后台 9001、Mailpit 18025，见 deploy/env/staging.env）。

外部渠道按 staging secrets 文件判定（2026-12-05 起 staging 接 Stripe 沙盒与 EasyPost 测试模式，模拟服务已删）：
  - STRIPE_BASE_URL 为 https://api.stripe.com 时走沙盒：用 STRIPE_API_KEY（必须是 sk_test_）经测试接口
    /v1/test_helpers/confirmation_tokens 以 pm_card_visa 生成 ConfirmationToken，按买家站同样的方式提交，付款结果由沙盒真实
    webhook（hooks-staging 隧道）回传；否则（stripe-mock）照旧自签 payment_intent.succeeded。
    沙盒里付款意图真的付过款，冷静期取消与退货的退款才会成功（自签付款时沙盒里的意图没有付款，退款必然失败，12-06 起每天中止）。
  - EASYPOST_BASE_URL 为 https://api.easypost.com 时走测试模式：EasyPost 对测试面单自动推送模拟轨迹（约每分钟一次，约 10 分钟到签收，
    不能手动推进），脚本只等待；否则经 easypost-mock（22112）的 /_mock/trackers/{运单号}/advance 自签推进。
  - 两者都只接受测试 key（sk_test_ / EZTK）；secrets 里出现正式 key 时中止。

数据：合成目录（仓库、两个商品）首次运行时创建，ID 记在状态文件（缺省 ~/.config/yuanyuan/staging-synthetic.json），之后复用并在可售不足时补货；
主图用 staging 上已有的演示商品图（买家搜索 / 首页楼层里第一个 http(s) 的 mainImage，跳过合成商品与占位图），取不到时退回占位图；
复用时主图不同就改成该图（不上传：对象存储的上传地址在 staging 机器上不可达；staging 走查“合成商品破图”）。
买家每次新建（退款率风控按账号计）；满减活动与券模板每次新建、结束时置为 ENDED。

已知风险的处理（同迭代 3 演示，变更 iteration-3 #141、#142）：
  - 每个买家的收货地址不同：退款滥用按合并身份统计（iteration-4 #323），staging 不按卡关联（#393，stripe-mock 指纹固定）。
  - stripe-mock 支付方式指纹固定，同一小时多单会触发付款风控计数：每次下单前经 `docker exec shop-staging-redis-1 redis-cli`
    只删除 pay:fail:* 与 pay:block:* 计数键（不 FLUSH，会话也在这个 Redis 里）
  - 自动打单冷静期写在发货单建单时：取消场景先在默认冷静期下单；其余场景下单前把发货设置冷静期临时调为 1 分钟，结束（含异常）恢复原值

凭据（不写入仓库、不打印）：
  - secrets 文件：--secrets-file，缺省 $SHOP_SECRETS_DIR/staging.secrets（部署脚本生成）；读 BOOTSTRAP_ADMIN_EMAIL / BOOTSTRAP_ADMIN_PASSWORD /
    STRIPE_WEBHOOK_SECRET / DB_PASSWORD（缺省 shop）
  - 管理员 TOTP 密钥：--totp-file，缺省 $SYNTHETIC_TOTP_FILE 或 $SHOP_SECRETS_DIR/staging-admin-totp（runner 机器上的文件，权限 600）
  - 管理员未绑定 TOTP 时默认失败；--allow-enroll 时绑定并把密钥写入 --totp-file

数据库只读：付款意图 id 与少量状态经 `docker exec shop-staging-mysql-1 mysql` 只读查询（只允许单条 SELECT）。

用法：scripts/ops/synthetic-traffic.py [--only order|cancel|return|promo ...] [--summary-file path]
退出码：0 全部完成；1 有核对项未通过；2 中途失败。
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import http.cookiejar
import json
import os
import re
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from decimal import Decimal
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "lib"))
import passport_login  # noqa: E402  员工登录 PASSPORT 模式（变更 5-#785）

STAGING = {
    "project": "shop-staging",
    "buyer": "http://localhost:9000",
    "admin": "http://localhost:9001",
    "mailpit": "http://localhost:18025",
    "easypost": "http://localhost:22112",
    "stripe": "https://api.stripe.com",
    "easypost_api": "https://api.easypost.com",
}
# EasyPost 测试模式模拟轨迹约 10 分钟到签收；留足余量
REAL_TRACKING_SECONDS = 25 * 60
# 真实存在的地址（2026-12-14 用 EasyPost 测试 key 校验 delivery 通过）：EasyPost 打单要校验收发地址，编造的门牌号报 ADDRESS_INVALID。
# 买家地址仍在丹佛 80202（税率与运费不变），每个买家另带不同的 Ste，退款滥用按合并身份统计时地址各不相同。
BUYER_STREETS = ("1701 Wynkoop St", "1600 Glenarm Pl", "1550 Wewatta St", "1801 California St", "1144 15th St", "1660 17th St")
WAREHOUSE_ADDRESS = {"line1": "2 Lincoln Hwy", "city": "Edison", "state": "NJ", "postalCode": "08820"}
OLD_WAREHOUSE_LINE1 = "1 Main St"  # 2026-12-14 前的合成仓地址（不存在，EasyPost 测试模式下打单失败）
SECRETS_DIR = Path(os.environ.get("SHOP_SECRETS_DIR", Path.home() / ".config" / "yuanyuan"))
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36 yuanyuan-synthetic"
ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
SCENARIOS = ("order", "cancel", "return", "promo")
# 取不到演示商品图时的占位主图（不存在的地址，买家站显示破图；只作最后的回退）
PLACEHOLDER_IMAGE = "https://img.example.invalid/synthetic.png"
# 编辑产品（PUT /api/admin/v1/product-library/products/{id}）时从详情原样带回的字段；主图、媒体与 version 单独处理
PRODUCT_FIELDS = ("familyId", "type", "gtin", "brandId", "modelNumber", "title", "variantAttrs", "attrs", "detailHtml", "taxCode",
                  "weightLb", "compliance", "shipRestriction", "bulletPoints", "inTheBox", "netContent")


class SyntheticError(RuntimeError):
    pass


# ---------------------------------------------------------------- 工具


class Client:
    """一个角色一个 Cookie 存储，自动带 XSRF 头。"""

    def __init__(self, base: str, bootstrap: str):
        self.base = base.rstrip("/")
        self.bootstrap = bootstrap
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))

    def xsrf(self) -> str:
        for _ in range(2):
            for c in self.jar:
                if c.name == "XSRF-TOKEN":
                    return c.value
            self.request("GET", self.bootstrap, check=False)
        return ""

    def request(self, method: str, path: str, body=None, check: bool = True):
        data = None if body is None else json.dumps(body).encode()
        h = {"Content-Type": "application/json", "User-Agent": UA}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self.xsrf()
        req = urllib.request.Request(self.base + path, data=data, method=method, headers=h)
        try:
            with self.opener.open(req, timeout=30) as r:
                status, text = r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            status, text = e.code, e.read().decode()
        if check and not 200 <= status < 300:
            raise SyntheticError(f"{method} {path} → {status} {text[:300]}")
        try:
            return status, (json.loads(text) if text else None)
        except json.JSONDecodeError:
            return status, {"raw": text[:200]}

    def get(self, path):
        return self.request("GET", path)[1]

    def post(self, path, body=None, **kw):
        return self.request("POST", path, body, **kw)[1]

    def put(self, path, body=None, **kw):
        return self.request("PUT", path, body, **kw)[1]


def image_cards(node):
    """递归找出接口返回里带 mainImage 的商品卡（搜索结果 items、首页楼层里的商品）。"""
    if isinstance(node, dict):
        if "mainImage" in node:
            yield node
        for v in node.values():
            yield from image_cards(v)
    elif isinstance(node, list):
        for v in node:
            yield from image_cards(v)


def pick_demo_image(*responses) -> str | None:
    """第一张可用的演示商品主图：http(s)，不是占位图（example.invalid），也不是合成商品自己的图。"""
    for body in responses:
        for card in image_cards(body):
            url = str(card.get("mainImage") or "").strip()
            title = str(card.get("title") or card.get("name") or "")
            if re.match(r"^https?://[^\s]+$", url) and ".invalid/" not in url and not title.startswith("Synthetic"):
                return url
    return None


def product_update_body(detail: dict, image: str) -> dict:
    """按产品详情拼编辑请求：其余字段原样带回（带 version 乐观锁），只换主图；媒体按原样转成 MediaInput。"""
    body = {k: detail.get(k) for k in PRODUCT_FIELDS}
    body["requestId"] = str(uuid.uuid4())
    body["version"] = detail["version"]
    body["mainImage"] = image
    body["media"] = [{"mediaType": m.get("mediaType"), "url": m.get("url"), "altText": m.get("altText")} for m in detail.get("media") or []]
    return body


def read_kv(path: Path) -> dict:
    out = {}
    if path.exists():
        for line in path.read_text().splitlines():
            if "=" in line and not line.lstrip().startswith("#"):
                k, v = line.split("=", 1)
                out[k.strip()] = v.strip()
    return out


def totp(secret: str, at: float | None = None) -> str:
    """RFC 6238（HMAC-SHA1、30 秒、6 位），与后端 Totp 一致。"""
    key = base64.b32decode(secret.upper() + "=" * (-len(secret) % 8))
    counter = struct.pack(">Q", int((at or time.time()) // 30))
    h = hmac.new(key, counter, hashlib.sha1).digest()
    o = h[-1] & 0x0F
    return f"{(struct.unpack('>I', h[o:o + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def d(v) -> Decimal:
    return Decimal(str(v)) if v not in (None, "", "NULL") else Decimal("0")


def guard_project(project: str) -> str:
    """只允许 shop-staging（任务用 docker exec 访问该项目的 MySQL / Redis 容器）。"""
    if project != STAGING["project"]:
        raise SyntheticError(f"unexpected compose project: {project}（合成流量只操作 shop-staging）")
    return project


# ---------------------------------------------------------------- 合成流量


class Synthetic:
    def __init__(self, args):
        self.args = args
        self.project = guard_project(args.project)
        self.secrets = read_kv(Path(args.secrets_file))
        self.admin = Client(STAGING["admin"], "/api/admin/v1/session")
        self.buyer: Client | None = None
        self.tag = uuid.uuid4().hex[:6].upper()
        self.state_file = Path(args.state_file)
        self.state = json.loads(self.state_file.read_text()) if self.state_file.exists() else {}
        self.checks: list[tuple[str, str, bool]] = []
        self.orders: list[str] = []
        self.scenario = "-"
        self.original_setting = None
        self._image: str | None = None
        self.real_stripe = self.secrets.get("STRIPE_BASE_URL", "").rstrip("/") == STAGING["stripe"]
        self.real_easypost = self.secrets.get("EASYPOST_BASE_URL", "").rstrip("/") == STAGING["easypost_api"]
        if self.real_stripe and not self.secrets.get("STRIPE_API_KEY", "").startswith("sk_test_"):
            raise SyntheticError("STRIPE_BASE_URL 指向 Stripe，但 STRIPE_API_KEY 不是测试 key（sk_test_），合成流量拒绝运行")
        if self.real_easypost and not self.secrets.get("EASYPOST_API_KEY", "").startswith("EZTK"):
            raise SyntheticError("EASYPOST_BASE_URL 指向 EasyPost，但 EASYPOST_API_KEY 不是测试 key（EZTK），合成流量拒绝运行")
        print(f"  渠道：Stripe {'沙盒' if self.real_stripe else 'stripe-mock'}，EasyPost {'测试模式' if self.real_easypost else 'easypost-mock'}")

    # ------------------------------------------------ 输出

    def step(self, text):
        print(f"\n==> {text}", flush=True)

    def check(self, item: str, ok: bool, detail: str = ""):
        self.checks.append((self.scenario, item, ok))
        print(f"  [{'OK' if ok else 'FAIL'}] {item}{('：' + detail) if detail else ''}", flush=True)

    def wait(self, fn, seconds, what, interval=2.0):
        deadline = time.time() + seconds
        last = None
        while time.time() < deadline:
            try:
                last = fn()
                if last:
                    return last
            except SyntheticError as e:
                last = e
            time.sleep(interval)
        raise SyntheticError(f"等待超时：{what}（{last}）")

    # ------------------------------------------------ 本机 Docker（只读 SQL 与 Redis 计数键清理）

    def sql(self, statement: str) -> list[list[str]]:
        if not re.match(r"^\s*SELECT\s", statement, re.I) or ";" in statement:
            raise SyntheticError("synthetic SQL must be a single SELECT")
        env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD") or self.secrets.get("DB_PASSWORD", "shop")}
        cmd = ["docker", "exec", "-e", "MYSQL_PWD", f"{self.project}-mysql-1", "mysql", "-ushop", "-N", "-B", "shop", "-e", statement]
        out = subprocess.run(cmd, capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise SyntheticError(f"查询 {self.project}-mysql-1 失败：{out.stderr.strip()[:200]}")
        return [line.split("\t") for line in out.stdout.rstrip("\n").split("\n") if line.strip()]

    def scalar(self, statement: str) -> str:
        rows = self.sql(statement)
        return rows[0][0] if rows else ""

    def clear_risk_counters(self):
        container = f"{self.project}-redis-1"
        removed = 0
        for pattern in ("pay:fail:*", "pay:block:*"):
            scan = subprocess.run(
                ["docker", "exec", container, "redis-cli", "--scan", "--pattern", pattern],
                capture_output=True, text=True, check=False,
            )
            if scan.returncode != 0:
                raise SyntheticError(f"扫描 {container} 失败：{scan.stderr.strip()[:200]}")
            keys = [k for k in scan.stdout.split() if re.fullmatch(r"pay:(fail|block):[A-Za-z_]+:[0-9a-f]{32}", k)]
            for i in range(0, len(keys), 100):
                subprocess.run(["docker", "exec", container, "redis-cli", "DEL", *keys[i:i + 100]], capture_output=True, check=True)
            removed += len(keys)
        print(f"  已删除付款风控计数键 {removed} 个（只删 pay:fail:* / pay:block:*）")

    @staticmethod
    def q(v: str) -> str:
        if not ID.fullmatch(str(v)):
            raise SyntheticError(f"unexpected identifier: {v!r}")
        return str(v)

    # ------------------------------------------------ 管理员

    def admin_login(self):
        if self.passport_mode():
            # 员工登录 PASSPORT 模式（变更 5-#785）：用 Passport 测试员工（账号文件 PASSPORT_STAFF_FILE，缺省
            # ~/.config/yuanyuan/staging-walk-staff.json；键 SYNTHETIC_PASSPORT_ACCOUNT，缺省 admin）经授权码流程登录
            try:
                passport_login.admin_login(STAGING["admin"], self.admin.jar, passport_login.load_account(
                    os.environ.get("SYNTHETIC_PASSPORT_ACCOUNT") or "admin"))
            except passport_login.PassportLoginError as e:
                raise SyntheticError(f"管理员经 Passport 登录失败：{e}") from e
            self.admin.get("/api/admin/v1/session")
            return
        email = os.environ.get("SYNTHETIC_ADMIN_EMAIL") or self.secrets.get("BOOTSTRAP_ADMIN_EMAIL")
        password = os.environ.get("SYNTHETIC_ADMIN_PASSWORD") or self.secrets.get("BOOTSTRAP_ADMIN_PASSWORD")
        if not email or not password:
            raise SyntheticError(f"缺少管理员邮箱或密码：检查 {self.args.secrets_file}")
        totp_file = Path(self.args.totp_file)
        secret = totp_file.read_text().strip() if totp_file.exists() else None
        body = {"email": email, "password": password}
        if secret:
            body["totp"] = totp(secret)
        status, r = self.admin.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if status == 401 and secret:
            time.sleep(31 - time.time() % 30)
            body["totp"] = totp(secret)
            status, r = self.admin.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if not 200 <= status < 300:
            raise SyntheticError(f"管理员登录失败：{status} {(r or {}).get('code')}")
        if r and r.get("status") == "MFA_ENROLL_REQUIRED":
            if not self.args.allow_enroll:
                raise SyntheticError(f"管理员尚未绑定 TOTP：先人工登录 staging 后台绑定并把密钥写入 {totp_file}，或加 --allow-enroll")
            self.admin.post("/api/admin/v1/auth/mfa/enroll", {"enrollToken": r["enrollToken"], "totp": totp(r["totpSecret"])})
            totp_file.parent.mkdir(parents=True, exist_ok=True)
            totp_file.write_text(r["totpSecret"])
            totp_file.chmod(0o600)
            print(f"  管理员首次绑定 TOTP，密钥已保存到 {totp_file}")
        self.admin.get("/api/admin/v1/session")

    def passport_mode(self) -> bool:
        status, cfg = self.admin.request("GET", "/api/admin/v1/auth/config", check=False)
        return status == 200 and (cfg or {}).get("mode") == "PASSPORT"

    # ------------------------------------------------ 合成目录（复用）

    def ensure_catalog(self):
        self.step("合成目录：仓库与两个商品（首次创建，之后复用并补货）")
        st = self.state
        if st.get("warehouseId") and self.offer_on_shelf(st.get("kettle")) and self.offer_on_shelf(st.get("filter")):
            self.wh, self.kettle, self.filter, self.zip = st["warehouseId"], st["kettle"], st["filter"], st.get("zip", "08817")
            print(f"  复用仓库 {self.wh}、商品 {self.kettle} / {self.filter}")
            self.fix_warehouse_address()
            for offer in (self.kettle, self.filter):
                self.ensure_image(offer)
        else:
            self.create_catalog()
        for offer in (self.kettle, self.filter):
            if self.stock(offer)["available"] < 10:
                self.inbound(offer, 30)
                print(f"  商品 {offer} 补货 30 件")

    def demo_image(self) -> str:
        """staging 上已有的演示商品图（经买家接口，不登录）；取不到时用占位图，不中止合成流量。"""
        if self._image is None:
            self._image = PLACEHOLDER_IMAGE
            guest = Client(STAGING["buyer"], "/api/buyer/v1/auth/providers")
            bodies = []
            for path in ("/api/buyer/v1/catalog/search?size=48", "/api/buyer/v1/catalog/home"):
                try:
                    status, body = guest.request("GET", path, check=False)
                except (OSError, ValueError) as e:  # urllib.error.URLError 是 OSError
                    print(f"  取演示商品图失败（{path}）：{e}", file=sys.stderr)
                    continue
                if status == 200:
                    bodies.append(body)
            picked = pick_demo_image(*bodies)
            if picked:
                self._image = picked
            print(f"  合成商品主图：{'演示商品图 ' + picked if picked else '未取到演示商品图，用占位图'}")
        return self._image

    def ensure_image(self, offer):
        """复用的合成商品：主图不是演示商品图时改过去（编辑产品不进内容审核；改后确认仍在售）。失败只告警。"""
        image = self.demo_image()
        if image == PLACEHOLDER_IMAGE:
            return
        a = self.admin
        try:
            product = (a.get(f"/api/admin/v1/offers/{self.q(offer)}") or {}).get("productId")
            if not product:
                return
            path = f"/api/admin/v1/product-library/products/{self.q(str(product))}"
            detail = a.get(path)
            if detail.get("mainImage") == image:
                return
            a.put(path, product_update_body(detail, image))
            self.wait(lambda: self.offer_on_shelf(offer), 60, f"offer {offer} 改主图后在售")
            print(f"  商品 {offer} 主图改为演示商品图")
        except (SyntheticError, KeyError) as e:
            print(f"  商品 {offer} 改主图失败（不影响合成流量）：{e}", file=sys.stderr)

    def offer_on_shelf(self, offer) -> bool:
        if not offer:
            return False
        status, body = self.admin.request("GET", f"/api/admin/v1/offers/{self.q(offer)}", check=False)
        return status == 200 and (body or {}).get("status") == "ON_SHELF"

    def fix_warehouse_address(self):
        """2026-12-14 前建的合成仓地址不存在（EasyPost 打单报 ADDRESS_INVALID）：复用时改成真实地址，只改一次。"""
        w = self.admin.get(f"/api/admin/v1/inventory/warehouses/{self.q(self.wh)}")
        if w.get("line1") != OLD_WAREHOUSE_LINE1:
            return
        keep = ("code", "name", "type", "operatorType", "line2", "timezone", "cutoffTime", "handlingDays", "capabilities", "priority",
                "isDefault", "version")
        self.admin.put(f"/api/admin/v1/inventory/warehouses/{self.q(self.wh)}", {**{k: w.get(k) for k in keep}, **WAREHOUSE_ADDRESS})
        self.zip = WAREHOUSE_ADDRESS["postalCode"]
        self.state["zip"] = self.zip
        self.state_file.write_text(json.dumps(self.state, indent=2))
        print(f"  合成仓地址改为 {WAREHOUSE_ADDRESS['line1']}, {WAREHOUSE_ADDRESS['city']} {WAREHOUSE_ADDRESS['postalCode']}")

    def create_catalog(self):
        a = self.admin
        self.zip = WAREHOUSE_ADDRESS["postalCode"]
        self.wh = a.post(
            "/api/admin/v1/inventory/warehouses",
            {
                "code": f"SYN{self.tag}", "name": f"Synthetic Edison NJ {self.tag}", "type": "SELF_OPERATED",
                "operatorType": "PLATFORM", **WAREHOUSE_ADDRESS,
                "timezone": "America/New_York", "cutoffTime": "14:00", "handlingDays": 1, "capabilities": [], "priority": 100,
            },
        )["warehouseId"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Synthetic Home {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Synthetic Kitchen {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Synthetic {self.tag}"})["id"]
        self.kettle = self.offer(leaf, brand, "KTL", f"Synthetic Kettle {self.tag}", 3, "129.00")
        self.filter = self.offer(leaf, brand, "FLT", f"Synthetic Filter {self.tag}", 1, "25.00")
        for o in (self.kettle, self.filter):
            self.inbound(o, 30)
        for o in (self.kettle, self.filter):
            self.wait(lambda o=o: self.offer_on_shelf(o), 90, f"offer {o} 上架")
        self.state = {"warehouseId": self.wh, "kettle": self.kettle, "filter": self.filter, "zip": self.zip}
        self.state_file.parent.mkdir(parents=True, exist_ok=True)
        self.state_file.write_text(json.dumps(self.state))
        print(f"  已创建仓库 {self.wh}、商品 {self.kettle}（$129）/ {self.filter}（$25），记入 {self.state_file}")

    def offer(self, leaf, brand, sku, title, weight, price):
        a = self.admin
        family = a.post("/api/admin/v1/product-library/families", {"categoryId": leaf, "brandId": brand, "name": title, "variantAttrIds": []})["id"]
        product = a.post(
            "/api/admin/v1/product-library/products",
            {
                "requestId": f"syn-{self.tag}-{sku}", "familyId": family, "type": "GOODS", "modelNumber": f"SYN-{self.tag}-{sku}",
                "title": title, "variantAttrs": [], "attrs": [], "weightLb": weight, "mainImage": self.demo_image(),
            },
        )["productId"]
        offer = a.post(
            "/api/admin/v1/offers",
            {
                "sellerSku": f"SYN-{self.tag}-{sku}", "productId": product, "fulfillmentType": "PHYSICAL",
                "returnPolicy": {"returnable": True, "returnDays": 30, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
                "publishIntent": True,
            },
        )["offerId"]
        self.wait(lambda: any(r["offerId"] == offer for r in a.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]),
                  60, f"offer {offer} 建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
        a.post(
            "/api/admin/v1/prices/changes",
            {"requestId": str(uuid.uuid4()), "reason": "synthetic traffic",
             "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "USD"}}]},
        )
        return offer

    def inbound(self, offer, qty):
        no = self.admin.post(
            "/api/admin/v1/inventory/adjustments",
            {"requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "INBOUND", "supplierName": "Synthetic Supplier",
             "lines": [{"offerId": offer, "quantity": str(qty), "unitCost": "50.00"}]},
        )["adjustmentNo"]
        self.admin.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")

    def stock(self, offer) -> dict:
        for r in self.admin.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]:
            if r["offerId"] == offer and str(r["warehouseId"]) == str(self.wh):
                return {k: d(r.get(k)) for k in ("available", "locked", "committed")}
        return {"available": Decimal("0"), "locked": Decimal("0"), "committed": Decimal("0")}

    # ------------------------------------------------ 发货设置冷静期

    def set_cooling(self, minutes: int):
        s = self.admin.get("/api/admin/v1/fulfillment/settings")
        if self.original_setting is None:
            self.original_setting = s
        if s["coolingMinutes"] == minutes:
            return
        self.admin.put(
            "/api/admin/v1/fulfillment/settings",
            {"autoLabelEnabled": s["autoLabelEnabled"], "coolingMinutes": minutes, "labelMode": s["labelMode"],
             "shipTrigger": s["shipTrigger"], "showTrackingBeforePickup": s["showTrackingBeforePickup"], "version": s["version"]},
        )
        print(f"  发货设置冷静期 {s['coolingMinutes']} → {minutes} 分钟")

    def restore_cooling(self):
        if self.original_setting is None:
            return
        o = self.original_setting
        s = self.admin.get("/api/admin/v1/fulfillment/settings")
        if s["coolingMinutes"] != o["coolingMinutes"]:
            self.admin.put(
                "/api/admin/v1/fulfillment/settings",
                {"autoLabelEnabled": o["autoLabelEnabled"], "coolingMinutes": o["coolingMinutes"], "labelMode": o["labelMode"],
                 "shipTrigger": o["shipTrigger"], "showTrackingBeforePickup": o["showTrackingBeforePickup"], "version": s["version"]},
            )
            print(f"  发货设置冷静期已恢复为 {o['coolingMinutes']} 分钟")

    # ------------------------------------------------ 买家、下单与付款

    def new_buyer(self, label: str):
        self.buyer = Client(STAGING["buyer"], "/api/buyer/v1/auth/providers")
        email = f"synthetic-{label.lower()}-{self.tag.lower()}-{uuid.uuid4().hex[:4]}@example.test"
        sent = self.buyer.post("/api/buyer/v1/auth/otp/send", {"email": email})
        code = self.wait(lambda: self.otp_code(email), 60, "验证码邮件")
        self.buyer.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code})
        self.buyer.post(
            "/api/buyer/v1/addresses",
            {"address": {"receiverName": "Synthetic Buyer", "phone": "+13035550100", "country": "US", "region": "CO", "city": "Denver",
                         **self.buyer_street(email), "postalCode": "80202"},
             "verified": False, "isDefault": True},
        )

    def buyer_street(self, email: str) -> dict:
        n = int(self.tag, 16) + int(email.split("@")[0][-4:], 16)
        return {"line1": BUYER_STREETS[n % len(BUYER_STREETS)], "line2": f"Ste {100 + n % 9800}"}

    def otp_code(self, email):
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{STAGING['mailpit']}/api/v1/search?query={q}", timeout=10) as r:
            for m in json.loads(r.read().decode()).get("messages") or []:
                hit = re.search(r"(\d{6})", m["Subject"])
                if hit:
                    return hit.group(1)
        return None

    def place_and_pay(self, lines: dict[str, int]) -> str:
        self.clear_risk_counters()
        b = self.buyer
        for offer, qty in lines.items():
            b.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": str(qty)})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
        s = page["components"]["summary"]["data"]
        r = b.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {"expectVersion": page["version"], "submitToken": page["components"]["submitBar"]["data"]["submitToken"],
             "expectedPayAmount": s["payAmount"],
             "paymentMethod": {"methodType": "CARD", "confirmationRef": self.confirmation_ref()}},
        )
        parent, orders = r["parentOrderNo"], r["orderNos"]
        order = orders[0]
        if self.real_stripe:
            self.wait(lambda: self.order(order)["status"] == "WAIT_SHIP", 180, "订单变为待发货（沙盒 webhook）", interval=3)
            self.check("付款（Stripe 沙盒 pm_card_visa，真实 webhook）", True)
        else:
            pi = self.scalar(
                "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
                f"WHERE o.parent_order_no = '{self.q(parent)}' ORDER BY t.attempt_no DESC LIMIT 1"
            )
            status, body = self.stripe_webhook(pi, d(s["payAmount"]["amount"]))
            self.check("付款 webhook（自签 payment_intent.succeeded）", status == 200, f"{status} {body.get('status', '')}")
            self.wait(lambda: self.order(order)["status"] == "WAIT_SHIP", 90, "订单变为待发货")
        self.orders.extend(orders)
        print(f"  父单 {parent}，子单 {', '.join(orders)}，应付 {s['payAmount']['amount']}")
        return order

    def confirmation_ref(self) -> str:
        """沙盒：测试接口生成真实 ConfirmationToken（与买家站 Elements 生成的同类）；stripe-mock：随机占位。"""
        if not self.real_stripe:
            return f"ctoken_syn_{uuid.uuid4().hex[:12]}"
        auth = base64.b64encode((self.secrets["STRIPE_API_KEY"] + ":").encode()).decode()
        req = urllib.request.Request(
            STAGING["stripe"] + "/v1/test_helpers/confirmation_tokens", data=b"payment_method=pm_card_visa", method="POST",
            headers={"Authorization": "Basic " + auth, "Content-Type": "application/x-www-form-urlencoded", "User-Agent": UA},
        )
        try:
            with urllib.request.urlopen(req, timeout=40) as r:
                token = json.loads(r.read().decode()).get("id", "")
        except urllib.error.HTTPError as e:
            raise SyntheticError(f"生成 ConfirmationToken 失败：{e.code} {e.read().decode()[:200]}") from None
        if not token.startswith("ctoken_"):
            raise SyntheticError("生成 ConfirmationToken 失败：响应没有 id")
        return token

    def stripe_webhook(self, pi: str, amount: Decimal):
        secret = os.environ.get("STRIPE_WEBHOOK_SECRET") or self.secrets.get("STRIPE_WEBHOOK_SECRET")
        if not secret:
            raise SyntheticError("缺少 STRIPE_WEBHOOK_SECRET（部署脚本首次部署时写入 staging secrets 文件）")
        cents = int((amount * 100).to_integral_exact())
        payload = json.dumps(
            {"id": f"evt_syn_{uuid.uuid4().hex[:16]}", "object": "event", "api_version": "2026-09-30.preview",
             "type": "payment_intent.succeeded", "created": int(time.time()),
             "data": {"object": {"id": pi, "object": "payment_intent", "amount": cents, "amount_received": cents, "currency": "usd",
                                 "status": "succeeded", "latest_charge": f"ch_syn_{uuid.uuid4().hex[:12]}", "metadata": {}}}},
            separators=(",", ":"),
        )
        ts = int(time.time())
        sig = hmac.new(secret.encode(), f"{ts}.{payload}".encode(), hashlib.sha256).hexdigest()
        req = urllib.request.Request(
            STAGING["buyer"] + "/webhooks/stripe", data=payload.encode(), method="POST",
            headers={"Content-Type": "application/json", "Stripe-Signature": f"t={ts},v1={sig}", "User-Agent": UA},
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return r.status, json.loads(r.read().decode() or "{}")
        except urllib.error.HTTPError as e:
            return e.code, {"body": e.read().decode()[:200]}

    def order(self, order_no):
        return self.admin.get(f"/api/admin/v1/orders/{self.q(order_no)}")

    # ------------------------------------------------ 履约（自动打单、出库、轨迹）

    def advance(self, tracking: str, status: str):
        req = urllib.request.Request(
            f"{STAGING['easypost']}/_mock/trackers/{urllib.parse.quote(tracking)}/advance?status={status}", data=b"", method="POST"
        )
        with urllib.request.urlopen(req, timeout=30) as r:
            body = json.loads(r.read().decode())
        hook = body.get("webhook") or {}
        return hook.get("status_code") or hook.get("error") or hook.get("reason")

    def ship_and_deliver(self, order):
        pkg = self.wait(
            lambda: next((p for p in self.admin.get(f"/api/admin/v1/fulfillment/orders/{self.q(order)}/packages")
                          if p.get("direction") == "OUTBOUND" and p.get("trackingNo")), None),
            5 * 60, "自动打单", interval=10,
        )
        tracking = pkg["trackingNo"]
        scan = self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": tracking})
        self.check("扫码出库", bool(scan.get("allShipped")))
        self.wait(lambda: self.order(order)["status"] == "SHIPPED", 90, "订单变为已发货")
        delivered = lambda: self.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{self.q(order)}'") == "1"
        if self.real_easypost:
            self.wait(delivered, REAL_TRACKING_SECONDS, "签收（EasyPost 测试模式模拟轨迹）", interval=20)
            self.check("轨迹到签收（EasyPost 测试模式 webhook）", True, tracking)
            return
        hooks = [self.advance(tracking, "in_transit"), self.advance(tracking, "delivered")]
        self.check("轨迹推进（easypost-mock 自签 webhook）", hooks == [200, 200], str(hooks))
        self.wait(delivered, 90, "签收")

    # ------------------------------------------------ 售后

    def apply_return(self, order, offer, qty) -> str:
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND offer_id = {int(offer)}")
        r = self.buyer.post(
            "/api/buyer/v1/aftersales",
            {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": str(qty)}],
             "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"},
        )
        self.check("退货申请政策内自动批准", r.get("status") == "WAIT_BUYER_RETURN", r.get("status", ""))
        return r["aftersaleNo"]

    def return_label(self, no) -> str:
        label = self.wait(lambda: (lambda l: l if l.get("trackingNo") else None)(self.buyer.get(f"/api/buyer/v1/aftersales/{no}/return-label")),
                          90, "预付退货面单")
        return label["trackingNo"]

    def aftersale_status(self, no) -> str:
        return self.scalar(f"SELECT status FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")

    # ------------------------------------------------ 场景

    def scenario_cancel(self):
        self.scenario = "cancel"
        self.step("冷静期取消：付款后一键取消 → 拦截 → 原路退款")
        self.new_buyer("C")
        order = self.place_and_pay({self.kettle: 1})
        status, _ = self.buyer.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"})
        self.check("取消请求", status == 204, str(status))
        self.wait(lambda: self.scalar(f"SELECT status FROM trade_order WHERE order_no = '{self.q(order)}'") == "CLOSED", 120, "退款关单")
        self.check("子单关闭且全额退款",
                   self.scalar(f"SELECT refund_status FROM trade_order WHERE order_no = '{self.q(order)}'") == "FULL")

    def scenario_order(self):
        self.scenario = "order"
        self.step("下单：付款 → 自动打单 → 出库 → 签收")
        self.new_buyer("O")
        order = self.place_and_pay({self.filter: 1})
        self.ship_and_deliver(order)
        status = self.order(order)["status"]
        if self.real_easypost:
            # 测试模式的轨迹时间戳是假的（倒推到约一个月前，easypost-test-mode runbook），签收后自动完成的时限立即到期
            self.check("签收后订单为已发货或已自动完成（测试模式签收时间在过去）", status in ("SHIPPED", "COMPLETED"), status)
        else:
            self.check("签收后订单仍为已发货（等待自动完成）", status == "SHIPPED", status)

    def scenario_return(self):
        self.scenario = "return"
        self.step("退货：发货签收 → 政策内退货 → 退货签收 → 到仓验收 → 退款")
        self.new_buyer("R")
        order = self.place_and_pay({self.kettle: 1})
        self.ship_and_deliver(order)
        no = self.apply_return(order, self.kettle, 1)
        tracking = self.return_label(no)
        if not self.real_easypost:
            self.advance(tracking, "in_transit")
            self.advance(tracking, "delivered")
        self.wait(lambda: "INSPECT" in json.dumps(self.admin.get(f"/api/admin/v1/aftersales/{no}").get("actions")),
                  REAL_TRACKING_SECONDS if self.real_easypost else 120, "待验收", interval=20 if self.real_easypost else 2)
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}'")
        self.admin.post(f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "remark": "synthetic", "restockItemIds": [item]})
        self.wait(lambda: self.aftersale_status(no) == "REFUNDED", 120, "退款成功")
        self.check("退货退款完成", True, no)

    def scenario_promo(self):
        self.scenario = "promo"
        self.step("满减加券单：满 100 减 10 + $5 券 → 发货签收 → 部分退货（首扫即退）")
        scope = {"offerIds": [self.kettle, self.filter]}
        promo = self.admin.post(
            "/api/admin/v1/promotion/promotions",
            {"type": "ORDER_THRESHOLD", "name": f"Synthetic spend 100 save 10 {self.tag}", "scope": scope,
             "tiers": [{"threshold": {"amount": "100.00", "currency": "USD"}, "discount": {"amount": "10.00", "currency": "USD"}}],
             "startAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(time.time() - 60)),
             "budget": {"amount": "1000.00", "currency": "USD"}},
        )["id"]
        self.admin.post(f"/api/admin/v1/promotion/promotions/{promo}/status", {"status": "ACTIVE"})
        template = self.admin.post(
            "/api/admin/v1/promotion/templates",
            {"name": f"Synthetic $5 off {self.tag}", "type": "AMOUNT_OFF", "faceValue": {"amount": "5.00", "currency": "USD"}, "scope": scope,
             "validityType": "RELATIVE", "validDays": 30, "distribution": "CLAIM", "perUserLimit": 1,
             "budget": {"amount": "500.00", "currency": "USD"}},
        )["id"]
        self.admin.post(f"/api/admin/v1/promotion/templates/{template}/status", {"status": "ACTIVE"})
        try:
            self.new_buyer("P")
            self.buyer.post("/api/buyer/v1/coupons/claim", {"templateId": template, "requestId": f"syn-{self.tag}"})
            order = self.place_and_pay({self.kettle: 1, self.filter: 2})
            price = self.order(order)["price"]
            self.check("满减与券均已抵扣",
                       d((price.get("orderPromo") or {}).get("amount")) != 0 and d((price.get("coupon") or {}).get("amount")) != 0)
            self.ship_and_deliver(order)
            no = self.apply_return(order, self.filter, 1)
            tracking = self.return_label(no)
            if not self.real_easypost:
                self.advance(tracking, "in_transit")
            self.wait(lambda: self.aftersale_status(no) == "REFUNDED",
                      REAL_TRACKING_SECONDS if self.real_easypost else 120, "首扫即退", interval=20 if self.real_easypost else 2)
            self.check("部分退货首扫即退", True, no)
            if not self.real_easypost:
                self.advance(tracking, "delivered")
        finally:
            for path in (f"promotions/{promo}", f"templates/{template}"):
                self.admin.request("POST", f"/api/admin/v1/promotion/{path}/status", {"status": "ENDED"}, check=False)
            print("  满减活动与券模板已结束（ENDED）")

    # ------------------------------------------------ 收尾

    def reconciliation(self) -> dict:
        """读取前一业务日的对账汇总（巡检结果来自上一轮合成流量）。"""
        self.scenario = "对账"
        status, body = self.admin.request("GET", "/api/admin/v1/reports/reconciliation", check=False)
        if status != 200:
            print(f"  对账汇总不可用：{status}")
            return {}
        s = body.get("summary") or {}
        print(f"  {body.get('businessDay')}：巡检 {s.get('consistencyDiffs')}、金额 {s.get('amountDiffs')}、税务补算 {s.get('taxRecalcDiffs')}、"
              f"事件未完成 {s.get('eventsIncomplete')}；连续零差异 {body.get('zeroDiffStreak')} 天"
              f"{'（快照）' if body.get('snapshot') else '（现算）'}")
        return body

    def run(self, only: set[str]) -> int:
        aborted = False
        recon = {}
        try:
            self.admin_login()
            self.ensure_catalog()
            if "cancel" in only:
                self.scenario_cancel()
            if only & {"order", "return", "promo"}:
                self.set_cooling(1)
                if "order" in only:
                    self.scenario_order()
                if "return" in only:
                    self.scenario_return()
                if "promo" in only:
                    self.scenario_promo()
        except (SyntheticError, urllib.error.URLError, KeyError) as e:
            aborted = True
            print(f"\n中止：{e}", file=sys.stderr)
        finally:
            try:
                self.restore_cooling()
            except (SyntheticError, urllib.error.URLError) as e:
                print(f"  恢复冷静期失败（请人工恢复）：{e}", file=sys.stderr)
            try:
                recon = self.reconciliation()
            except (SyntheticError, urllib.error.URLError) as e:
                print(f"  读取对账汇总失败：{e}", file=sys.stderr)
        failed = [c for c in self.checks if not c[2]]
        summary = {
            "tag": self.tag,
            "orders": self.orders,
            "checks": len(self.checks),
            "failed": [f"{sc}: {item}" for sc, item, _ in failed],
            "aborted": aborted,
            "reconciliation": {
                "businessDay": recon.get("businessDay"),
                "zeroDiff": (recon.get("summary") or {}).get("zeroDiff"),
                "zeroDiffStreak": recon.get("zeroDiffStreak"),
            },
        }
        if self.args.summary_file:
            Path(self.args.summary_file).write_text(json.dumps(summary, ensure_ascii=False, indent=2))
        print(f"\n结论：{'中途失败' if aborted else ('全部完成' if not failed else f'{len(failed)} 项未通过')}"
              f"（核对 {len(self.checks)} 项，子单 {len(self.orders)} 张）")
        return 2 if aborted else (1 if failed else 0)


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description="staging 每日合成流量（只操作 shop-staging，不打印任何密钥）")
    p.add_argument("--project", default=STAGING["project"], choices=[STAGING["project"]])
    p.add_argument("--secrets-file", default=os.environ.get("SYNTHETIC_SECRETS_FILE", str(SECRETS_DIR / "staging.secrets")))
    p.add_argument("--totp-file", default=os.environ.get("SYNTHETIC_TOTP_FILE", str(SECRETS_DIR / "staging-admin-totp")))
    p.add_argument("--state-file", default=os.environ.get("SYNTHETIC_STATE_FILE", str(SECRETS_DIR / "staging-synthetic.json")))
    p.add_argument("--summary-file", help="把结果摘要写成 JSON（工作流上传为构件）")
    p.add_argument("--allow-enroll", action="store_true", help="管理员未绑定 TOTP 时绑定并写入 --totp-file")
    p.add_argument("--only", action="append", choices=SCENARIOS, help="只跑指定场景（可重复）")
    args = p.parse_args(argv)
    return Synthetic(args).run(set(args.only or SCENARIOS))


if __name__ == "__main__":
    sys.exit(main())
