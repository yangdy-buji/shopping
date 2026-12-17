#!/usr/bin/env python3
"""迭代 3 退出演示（只用于 dev，经网关的真实接口）。

退出标准（docs/plans/iteration-3.md）：
  A. 下单 → 自动打单 → 出库 → 签收 → 退货自动批准 → 寄回 → 到仓退款，账本、库存、订单状态全部正确；
  B. 冷静期内取消订单立即退款；
  C. 满减加券的订单部分退货后退款金额正确。

外部渠道全部是本地模拟（迭代 3 用户决定 #1、迭代 2 决定 #1）：
  - 付款：stripe-mock 下用 webhook 签名密钥自签 payment_intent.succeeded 投递 /webhooks/stripe（同迭代 2 演示）；退款经 stripe-mock 同步成功
  - 面单与轨迹：easypost-mock（12112）。打单由 worker 的 fulfillment.auto-label 自动完成；轨迹用模拟控制接口
    POST /_mock/trackers/{运单号}/advance 推进，模拟服务按 EasyPost 签名方式自签投递 webhook 到网关 /webhooks/logistics/easypost

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-3.py                 # 真实等待自动打单冷静期（发货设置默认 30 分钟）
    scripts/demo/iteration-3.py --fast-label    # A、C 下单前把发货设置冷静期临时调为 1 分钟（管理后台接口），演示结束恢复原值
    scripts/demo/iteration-3.py --only B        # 只跑某个场景（可写多个：--only A --only C）

已知风险的处理（变更 iteration-3 #141、#142）：
  - stripe-mock 支付方式指纹固定，提交时的同步确认一律记失败，同一小时约 5 单后付款风控要求人机验证、10 单后暂停（迭代 2 #104）。
    演示前经 `docker exec shop-redis-1 redis-cli` 只删除 pay:fail:* 与 pay:block:* 计数键（不 FLUSH，会话也在这个 Redis 里）；
    --keep-risk-counters 跳过清理。不为 stripe-mock 加 dev 专用阈值（失败计数是防盗卡测试的设计行为）。
  - 自动打单冷静期写在发货单建单时（auto_label_at = 支付 + 冷静期），所以要在下单前调整；--fast-label 经
    PUT /api/admin/v1/fulfillment/settings 调为 1 分钟并在 finally 中按读到的原值恢复（同迭代 2 --fast-timeout 的做法）。
    B 场景在调短之前执行（默认冷静期内一键取消）。
  - 每个场景一个新买家：退款滥用判定按账号退款率计，同一买家连续退款会让后面的退货转人工（风控的正确行为，不是本演示要核对的）。
    退款滥用另按合并身份（地址、设备、支付方式）统计（iteration-4 #323），所以每个场景的收货地址也不同；
    stripe-mock 卡指纹相同，dev 环境不按卡关联（RISK_IDENTITY_LINK_TYPES=ADDRESS,DEVICE，#393）。

凭据（不写入仓库、不打印）：
  - 管理员密码：DEMO_ADMIN_PASSWORD，缺省读 ~/.config/yuanyuan/dev.secrets 的 BOOTSTRAP_ADMIN_PASSWORD
  - 管理员 TOTP：DEMO_ADMIN_TOTP_SECRET / E2E_ADMIN_TOTP_SECRET，或 --totp-file（缺省 frontend/buyer-web/.e2e-auth/admin-totp）
  - Stripe webhook 签名密钥：STRIPE_WEBHOOK_SECRET，缺省读 secrets 文件
  - 数据库密码：DB_PASSWORD（缺省 shop），经子进程环境传给 docker exec，不出现在命令行参数中

数据库只读：stripe-mock 的 PaymentIntent id、订单金额明细 / 退款账本 / 券状态等不经业务接口暴露的核对项经
`docker exec shop-mysql-1 mysql` 只读查询（SELECT）。唯一的写操作是上面的 Redis 计数键清理与管理后台接口。
钱货互锁巡检（worker 任务 report.consistency-check，迭代 4 迁自 trade）每日洛杉矶 03:00 运行，脚本只读 consistency_diff；链路末尾调用巡检服务
断言零差异由 app 的 FulfillmentReturnChainIntegrationTest 覆盖。

只操作 dev（compose 项目 shop）；不碰 staging。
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
from decimal import ROUND_DOWN, Decimal
from pathlib import Path

DEV = {
    "buyer": "http://localhost:8000",
    "admin": "http://localhost:8001",
    "mailpit": "http://localhost:8025",
    "easypost": "http://localhost:12112",
    "project": "shop",
}
REPO = Path(__file__).resolve().parents[2]
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36 yuanyuan-demo"
ID = re.compile(r"[A-Za-z0-9_-]{1,64}")


class DemoError(RuntimeError):
    pass


# ---------------------------------------------------------------- HTTP（每个角色一个 Cookie 存储，自动带 XSRF 头）


class Client:
    def __init__(self, base: str, bootstrap: str):
        self.base = base.rstrip("/")
        self.bootstrap = bootstrap
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        # 会话过期（401 COMMON_UNAUTHENTICATED）时的重新登录回调；只有管理员客户端设置（验证修复 iteration-5 #593）
        self.relogin = None

    def xsrf(self) -> str:
        for c in self.jar:
            if c.name == "XSRF-TOKEN":
                return c.value
        self.request("GET", self.bootstrap, check=False)
        for c in self.jar:
            if c.name == "XSRF-TOKEN":
                return c.value
        return ""

    # 登录与会话探测本身靠 401 判断会话是否有效，不触发重新登录
    NO_RELOGIN = ("/api/admin/v1/auth/", "/api/admin/v1/session")

    def request(self, method: str, path: str, body=None, check: bool = True, _retried: bool = False):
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
        if (
            status == 401
            and self.relogin is not None
            and not _retried
            and not path.startswith(self.NO_RELOGIN)
            and '"COMMON_UNAUTHENTICATED"' in text
        ):
            # 长时间等待（如 FTC 截止任务每小时一次）后管理员会话空闲过期：重新登录一次再重试（XSRF 随新会话重新取）
            print(f"  管理员会话已过期（{method} {path} → 401），重新登录后重试", flush=True)
            self.relogin()
            return self.request(method, path, body, check, _retried=True)
        if check and not 200 <= status < 300:
            raise DemoError(f"{method} {path} → {status} {text[:300]}")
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


def read_secrets() -> dict:
    path = Path(os.environ.get("SHOP_SECRETS_DIR", Path.home() / ".config" / "yuanyuan")) / "dev.secrets"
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


# ---------------------------------------------------------------- 演示


class Demo:
    def __init__(self, args):
        self.args = args
        self.secrets = read_secrets()
        # 缺省 dev；--rehearsal-* 只用于本地预演（docker run 起的独立容器，名称前缀 i3reh），不能指向 staging
        self.project = args.rehearsal_project or DEV["project"]
        self.buyer_url = (args.rehearsal_backend or DEV["buyer"]).rstrip("/")
        self.mailpit = (args.rehearsal_mailpit or DEV["mailpit"]).rstrip("/")
        self.easypost = (args.rehearsal_easypost or DEV["easypost"]).rstrip("/")
        self.admin = Client(args.rehearsal_backend or DEV["admin"], "/api/admin/v1/session")
        self.admin.relogin = self._relogin_admin
        self.buyer: Client | None = None
        self.tag = uuid.uuid4().hex[:6].upper()
        self.checks: list[tuple[str, str, str, str, bool]] = []
        self.amounts: list[tuple[str, str, str, str, str]] = []
        self.scenario = "-"
        self.original_setting = None
        self.orders: list[str] = []

    # ------------------------------------------------ 输出

    def step(self, text):
        print(f"\n==> {text}", flush=True)

    def check(self, item: str, expected, actual, ok: bool | None = None):
        ok = (str(expected) == str(actual)) if ok is None else ok
        self.checks.append((self.scenario, item, str(expected), str(actual), ok))
        print(f"  [{'OK' if ok else 'FAIL'}] {item}: 期望 {expected}，实际 {actual}", flush=True)

    # ------------------------------------------------ 本机 Docker（只读 SQL 与 Redis 计数键清理）

    def _guard(self):
        if not re.fullmatch(r"shop|i3reh", self.project):
            raise DemoError(f"unexpected compose project: {self.project}（本脚本只操作 dev 或本地预演，不碰 staging）")

    def sql(self, statement: str) -> list[list[str]]:
        """只读查询 dev 数据库；拒绝非 SELECT。"""
        self._guard()
        if not re.match(r"^\s*SELECT\s", statement, re.I) or ";" in statement:
            raise DemoError("demo SQL must be a single SELECT")
        env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
        cmd = ["docker", "exec", "-e", "MYSQL_PWD", f"{self.project}-mysql-1", "mysql", "-ushop", "-N", "-B", "shop", "-e", statement]
        out = subprocess.run(cmd, capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise DemoError(f"查询 {self.project}-mysql-1 失败：{out.stderr.strip()[:200]}")
        return [line.split("\t") for line in out.stdout.rstrip("\n").split("\n") if line.strip()]

    def scalar(self, statement: str) -> str:
        rows = self.sql(statement)
        return rows[0][0] if rows else ""

    def clear_risk_counters(self):
        self._guard()
        container = f"{self.project}-redis-1"
        removed = 0
        for pattern in ("pay:fail:*", "pay:block:*"):
            scan = subprocess.run(
                ["docker", "exec", container, "redis-cli", "--scan", "--pattern", pattern],
                capture_output=True, text=True, check=False,
            )
            if scan.returncode != 0:
                raise DemoError(f"扫描 {container} 失败：{scan.stderr.strip()[:200]}")
            keys = [k for k in scan.stdout.split() if re.fullmatch(r"pay:(fail|block):[A-Za-z_]+:[0-9a-f]{32}", k)]
            for i in range(0, len(keys), 100):
                subprocess.run(["docker", "exec", container, "redis-cli", "DEL", *keys[i:i + 100]], capture_output=True, check=True)
            removed += len(keys)
        print(f"  已删除 stripe-mock 阶段累积的付款风控计数键 {removed} 个（只删 pay:fail:* / pay:block:*）")

    @staticmethod
    def q(v: str) -> str:
        if not ID.fullmatch(str(v)):
            raise DemoError(f"unexpected identifier: {v!r}")
        return str(v)

    # ------------------------------------------------ 管理员

    def _session_file(self) -> Path:
        return Path(self.args.totp_file).with_name("admin-session.json")

    def _reuse_admin_session(self) -> bool:
        """复用上一次演示的管理员会话：登录限频窗口 15 分钟，连续跑多个演示不反复登录（变更 iteration-5 #342）。Cookie 只存本机 0600 文件（.e2e-auth 不入库）。"""
        f = self._session_file()
        if not f.exists():
            return False
        try:
            saved = json.loads(f.read_text())
            for c in saved:
                self.admin.jar.set_cookie(
                    http.cookiejar.Cookie(
                        0, c["name"], c["value"], None, False, c["domain"], True, False, c["path"], True, c["secure"],
                        None, True, None, None, {},
                    )
                )
        except (ValueError, KeyError, TypeError):
            return False
        status, _ = self.admin.request("GET", "/api/admin/v1/session", check=False)
        if status == 200:
            print("  复用上次的管理员会话")
            return True
        self.admin.jar.clear()
        return False

    def _save_admin_session(self):
        f = self._session_file()
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(json.dumps([
            {"name": c.name, "value": c.value, "domain": c.domain, "path": c.path, "secure": c.secure}
            for c in self.admin.jar
        ]))
        f.chmod(0o600)

    def _login_with_wait(self, body):
        """429（登录限频）时等窗口过去再试，最长 16 分钟。"""
        deadline = time.time() + 16 * 60
        while True:
            status, r = self.admin.request("POST", "/api/admin/v1/auth/login", body, check=False)
            if status != 429 or time.time() > deadline:
                return status, r
            print("  登录限频（15 分钟窗口），60 秒后重试", flush=True)
            time.sleep(60)
            secret = os.environ.get("DEMO_ADMIN_TOTP_SECRET") or os.environ.get("E2E_ADMIN_TOTP_SECRET")
            totp_file = Path(self.args.totp_file)
            if not secret and totp_file.exists():
                secret = totp_file.read_text().strip()
            if secret:
                body["totp"] = totp(secret)

    def _relogin_admin(self):
        """会话过期后的重新登录：不复用会话文件（里面就是过期的会话），清空 Cookie 后走完整登录（含 429 等待、TOTP 换窗口），成功后覆盖会话文件。"""
        self.admin.jar.clear()
        self.admin_login(reuse=False)

    def admin_login(self, reuse: bool = True):
        if reuse and self._reuse_admin_session():
            return
        password = os.environ.get("DEMO_ADMIN_PASSWORD") or self.secrets.get("BOOTSTRAP_ADMIN_PASSWORD")
        if not password:
            raise DemoError("缺少管理员密码：设 DEMO_ADMIN_PASSWORD 或检查 secrets 文件")
        totp_file = Path(self.args.totp_file)
        secret = os.environ.get("DEMO_ADMIN_TOTP_SECRET") or os.environ.get("E2E_ADMIN_TOTP_SECRET")
        if not secret and totp_file.exists():
            secret = totp_file.read_text().strip()
        # 个别演示的参数里没有 --admin-email（如 small-functions.py），按同一缺省兜底
        email = getattr(self.args, "admin_email", None) or os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test")
        body = {"email": email, "password": password}
        if secret:
            body["totp"] = totp(secret)
        status, r = self._login_with_wait(body)
        if status == 401 and secret:
            time.sleep(31 - time.time() % 30)
            body["totp"] = totp(secret)
            status, r = self._login_with_wait(body)
        if not 200 <= status < 300:
            raise DemoError(f"管理员登录失败：{status} {(r or {}).get('code')}")
        if r and r.get("status") == "MFA_ENROLL_REQUIRED":
            self.admin.post("/api/admin/v1/auth/mfa/enroll", {"enrollToken": r["enrollToken"], "totp": totp(r["totpSecret"])})
            totp_file.parent.mkdir(parents=True, exist_ok=True)
            totp_file.write_text(r["totpSecret"])
            totp_file.chmod(0o600)
            print(f"  管理员首次绑定 TOTP，密钥已保存到 {totp_file}（不入库）")
        self.admin.get("/api/admin/v1/session")
        self._save_admin_session()

    def preflight(self):
        self.step("环境检查")
        image = subprocess.run(
            ["docker", "inspect", f"{self.project}-web-1", "--format", "{{.Config.Image}}"], capture_output=True, text=True, check=False
        ).stdout.strip()
        print(f"  dev 后端镜像：{image or '（未运行）'}")
        status, _ = self.buyer_probe().request("GET", "/api/buyer/v1/aftersales", check=False)
        if status == 404:
            raise DemoError(f"dev 尚未部署售后（/api/buyer/v1/aftersales 404，镜像 {image}）：A / B / C 都依赖售后，先部署包含切片 3 的 main")
        with urllib.request.urlopen(f"{self.easypost}/_mock/health", timeout=10) as r:
            print(f"  easypost-mock：{r.status}")
        if self.args.keep_risk_counters:
            print("  保留付款风控计数（--keep-risk-counters）")
        else:
            self.clear_risk_counters()

    def buyer_probe(self) -> Client:
        return Client(self.buyer_url, "/api/buyer/v1/auth/providers")

    # ------------------------------------------------ 准备数据

    def setup_catalog(self):
        self.step(f"后台准备（后缀 {self.tag}）：仓库、两个商品（卖家包邮退）、设价、入库")
        a = self.admin
        self.zip = "08817"
        self.wh = a.post(
            "/api/admin/v1/inventory/warehouses",
            {
                "code": f"EX{self.tag}", "name": f"Demo Exit3 Edison NJ {self.tag}", "type": "SELF_OPERATED",
                "operatorType": "PLATFORM", "line1": "1 Main St", "city": "Edison", "state": "NJ", "postalCode": self.zip,
                "timezone": "America/New_York", "cutoffTime": "14:00", "handlingDays": 1, "capabilities": [], "priority": 100,
            },
        )["warehouseId"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo Exit3 Home {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Demo Exit3 Kitchen {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demoexit {self.tag}"})["id"]
        self.kettle = self.offer(leaf, brand, "KTL", f"Demo Kettle {self.tag}", 3, "129.00")
        self.filter = self.offer(leaf, brand, "FLT", f"Demo Filter {self.tag}", 1, "25.00")
        for o in (self.kettle, self.filter):
            self.inbound(o, 20)
        for o in (self.kettle, self.filter):
            self.wait(lambda o=o: a.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", 60, f"offer {o} 上架")
        print(f"  仓库 {self.wh}（NJ {self.zip}）：水壶 $129.00 × 20、滤芯 $25.00 × 20（水壶超过首扫即退上限 $100，A 须到仓验收后退款）")

    def product_image(self) -> str:
        """测试商品主图：缺省用买家站自带、各环境都能打开的图；DEMO_PRODUCT_IMAGE 可换成已上传的图。"""
        return os.environ.get("DEMO_PRODUCT_IMAGE") or f"{self.buyer_url}/brand/home.webp"

    def offer(self, leaf, brand, sku, title, weight, price):
        a = self.admin
        family = a.post("/api/admin/v1/product-library/families", {"categoryId": leaf, "brandId": brand, "name": title, "variantAttrIds": []})["id"]
        product = a.post(
            "/api/admin/v1/product-library/products",
            {
                "requestId": f"demo3-{self.tag}-{sku}", "familyId": family, "type": "GOODS", "modelNumber": f"DEMO3-{self.tag}-{sku}",
                "title": title, "variantAttrs": [], "attrs": [], "weightLb": weight, "mainImage": self.product_image(),
            },
        )["productId"]
        offer = a.post(
            "/api/admin/v1/offers",
            {
                "sellerSku": f"DEMO3-{self.tag}-{sku}", "productId": product, "fulfillmentType": "PHYSICAL",
                "returnPolicy": {"returnable": True, "returnDays": 30, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
                "publishIntent": True,
            },
        )["offerId"]
        # 库存监听 OfferChanged 在默认仓建 0 库存行后才能往新仓入库
        self.wait(lambda: any(r["offerId"] == offer for r in self.admin.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]),
                  30, f"offer {offer} 建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
        a.post(
            "/api/admin/v1/prices/changes",
            {"requestId": str(uuid.uuid4()), "reason": "iteration-3 demo",
             "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "USD"}}]},
        )
        return offer

    def inbound(self, offer, qty):
        no = self.admin.post(
            "/api/admin/v1/inventory/adjustments",
            {"requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "INBOUND", "supplierName": "Demo Supplier",
             "lines": [{"offerId": offer, "quantity": str(qty), "unitCost": "50.00"}]},
        )["adjustmentNo"]
        self.admin.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")

    def stock(self, offer, default=...):
        rows = self.admin.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]
        for r in rows:
            if r["offerId"] == offer and str(r["warehouseId"]) == str(getattr(self, "wh", r["warehouseId"])):
                return {k: d(r.get(k)) for k in ("available", "locked", "committed", "defective")}
        if default is ...:
            raise DemoError(f"no stock row for {offer}")
        return default

    # ------------------------------------------------ 发货设置冷静期（管理后台接口）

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
        print(f"  发货设置冷静期 {s['coolingMinutes']} → {minutes} 分钟（自动打单 = 支付 + 冷静期，worker 每分钟第 20 秒扫描）")

    def restore_cooling(self):
        if self.original_setting is None:
            return
        o = self.original_setting
        s = self.admin.get("/api/admin/v1/fulfillment/settings")
        if s["coolingMinutes"] != o["coolingMinutes"] or s["labelMode"] != o["labelMode"]:
            self.admin.put(
                "/api/admin/v1/fulfillment/settings",
                {"autoLabelEnabled": o["autoLabelEnabled"], "coolingMinutes": o["coolingMinutes"], "labelMode": o["labelMode"],
                 "shipTrigger": o["shipTrigger"], "showTrackingBeforePickup": o["showTrackingBeforePickup"], "version": s["version"]},
            )
        print(f"  发货设置冷静期已恢复为 {o['coolingMinutes']} 分钟")

    # ------------------------------------------------ 买家

    def new_buyer(self, scenario: str):
        self.buyer = self.buyer_probe()
        email = f"demo3.{scenario.lower()}.{self.tag.lower()}@example.test"
        sent = self.buyer.post("/api/buyer/v1/auth/otp/send", {"email": email})
        code = self.wait(lambda: self.otp_code(email), 30, "验证码邮件")
        self.buyer.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code})
        self.buyer.post(
            "/api/buyer/v1/addresses",
            {"address": {"receiverName": "Demo Buyer", "phone": "+13035550100", "country": "US", "region": "CO", "city": "Denver",
                         "line1": f"{1000 + (int(self.tag, 16) + ord(scenario[0])) % 8000} Glenarm Pl", "postalCode": "80202"},
             "verified": False, "isDefault": True},
        )
        print(f"  买家 {email}（OTP 验证码从 Mailpit 读取），科罗拉多收货地址")

    def otp_code(self, email):
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            for m in json.loads(r.read().decode()).get("messages") or []:
                hit = re.search(r"(\d{6})", m["Subject"])
                if hit:
                    return hit.group(1)
        return None

    def place_and_pay(self, lines: dict[str, int], label: str) -> str:
        b = self.buyer
        for offer, qty in lines.items():
            b.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": str(qty)})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
        s = page["components"]["summary"]["data"]
        m = lambda k: (s.get(k) or {}).get("amount", "0.00")  # noqa: E731
        print(f"  [{label}] 结算：商品 {m('itemAmount')}，满减 {m('orderPromo')}，券 {m('coupon')}，运费 {m('freight')}，"
              f"销售税 {m('tax')}，州规定费用 {m('regulatoryFee')}，应付 {m('payAmount')}")
        r = b.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {"expectVersion": page["version"], "submitToken": page["components"]["submitBar"]["data"]["submitToken"],
             "expectedPayAmount": s["payAmount"],
             "paymentMethod": {"methodType": "CARD", "confirmationRef": f"ctoken_demo3_{uuid.uuid4().hex[:12]}"}},
        )
        parent, orders = r["parentOrderNo"], r["orderNos"]
        self.check("子单数（同仓不拆单）", 1, len(orders))
        pi = self.scalar(
            "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}' ORDER BY t.attempt_no DESC LIMIT 1"
        )
        status, body = self.stripe_webhook(pi, Decimal(m("payAmount")))
        self.check("付款 webhook（自签 payment_intent.succeeded）", "200 PUBLISHED", f"{status} {body.get('status', body)}")
        order = orders[0]
        self.wait(lambda: self.order(order)["status"] == "WAIT_SHIP", 60, "订单变为待发货")
        self.check("付款后订单状态", "WAIT_SHIP", self.order(order)["status"])
        self.orders.append(order)
        return order

    def stripe_webhook(self, pi: str, amount: Decimal):
        secret = os.environ.get("STRIPE_WEBHOOK_SECRET") or self.secrets.get("STRIPE_WEBHOOK_SECRET")
        if not secret:
            raise DemoError("缺少 STRIPE_WEBHOOK_SECRET（部署脚本首次部署时写入 secrets 文件）")
        cents = int((amount * 100).to_integral_exact())
        payload = json.dumps(
            {"id": f"evt_demo3_{uuid.uuid4().hex[:16]}", "object": "event", "api_version": "2026-09-30.preview",
             "type": "payment_intent.succeeded", "created": int(time.time()),
             "data": {"object": {"id": pi, "object": "payment_intent", "amount": cents, "amount_received": cents, "currency": "usd",
                                 "status": "succeeded", "latest_charge": f"ch_demo3_{uuid.uuid4().hex[:12]}", "metadata": {}}}},
            separators=(",", ":"),
        )
        ts = int(time.time())
        sig = hmac.new(secret.encode(), f"{ts}.{payload}".encode(), hashlib.sha256).hexdigest()
        req = urllib.request.Request(
            self.buyer_url + "/webhooks/stripe", data=payload.encode(), method="POST",
            headers={"Content-Type": "application/json", "Stripe-Signature": f"t={ts},v1={sig}", "User-Agent": UA},
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return r.status, json.loads(r.read().decode() or "{}")
        except urllib.error.HTTPError as e:
            return e.code, {"body": e.read().decode()[:200]}

    # ------------------------------------------------ 履约（自动打单、出库、轨迹）

    def wait_label(self, order) -> dict:
        limit = 4 * 60 if self.args.fast_label else 35 * 60
        print(f"  等待 worker 自动打单（最长 {limit // 60} 分钟）…")
        started = time.time()
        pkg = self.wait(lambda: self.outbound_package(order, labeled=True), limit, "自动打单", interval=10)
        print(f"  自动打单用时（自付款起）约 {int(time.time() - started)} 秒")
        return pkg

    def outbound_package(self, order, labeled=False):
        for p in self.admin.get(f"/api/admin/v1/fulfillment/orders/{order}/packages"):
            if p.get("direction") == "OUTBOUND" and (not labeled or p.get("trackingNo")):
                return p
        return None

    def advance(self, tracking: str, status: str):
        req = urllib.request.Request(
            f"{self.easypost}/_mock/trackers/{urllib.parse.quote(tracking)}/advance?status={status}", data=b"", method="POST"
        )
        with urllib.request.urlopen(req, timeout=30) as r:
            body = json.loads(r.read().decode())
        hook = body.get("webhook") or {}
        return hook.get("status_code") or hook.get("error") or hook.get("reason")

    def ship_and_deliver(self, order, offer_qty: dict[str, int]):
        before = {o: self.stock(o) for o in offer_qty}
        pkg = self.wait_label(order)
        tracking = pkg["trackingNo"]
        self.check("自动打单：面单（easypost-mock）", "LABELED", "LABELED" if tracking else "无运单号", bool(tracking))
        scan = self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": tracking})
        self.check("扫码出库：包裹全部出库", True, scan.get("allShipped"))
        for o, qty in offer_qty.items():
            after = self.stock(o)
            self.check(f"出库：库存 committed −{qty}（{'水壶' if o == self.kettle else '滤芯'}）", -qty, after["committed"] - before[o]["committed"])
        self.wait(lambda: self.order(order)["status"] == "SHIPPED", 60, "订单变为已发货")
        self.check("出库后订单状态（OrderShipped）", "SHIPPED", self.order(order)["status"])
        rr = self.wait(lambda: self.recognition(order) if (self.recognition(order) or {}).get("point") else None, 60, "收入确认")
        self.check("发货时确认收入：已转收入 = 合同负债入账", self.money(rr, "deferredBooked"), self.money(rr, "recognized"))
        rev = self.journals(order, "REVENUE")
        self.check("收入凭证借贷平衡", self.total(rev, "D"), self.total(rev, "C"))
        hooks = [self.advance(tracking, "in_transit"), self.advance(tracking, "delivered")]
        self.check("轨迹 webhook（模拟服务自签投递到网关）", "200, 200", ", ".join(str(h) for h in hooks))
        self.wait(lambda: self.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{self.q(order)}'") == "1", 60, "签收")
        self.check("签收：订单 delivered_at 已记录（OrderDelivered）", "是", "是")

    # ------------------------------------------------ 售后

    def apply_return(self, order, offer, qty) -> str:
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND offer_id = {int(offer)}")
        el = self.buyer.get(f"/api/buyer/v1/aftersales/eligibility?orderNo={order}&itemId={item}")
        self.check("退货资格：政策内", True, el.get("policyIn"))
        r = self.buyer.post(
            "/api/buyer/v1/aftersales",
            {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": str(qty)}],
             "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"},
        )
        self.check("退货申请：政策内自动批准", "WAIT_BUYER_RETURN", r.get("status"))
        return r["aftersaleNo"]

    def return_label(self, no) -> str:
        label = self.wait(lambda: (lambda l: l if l.get("trackingNo") else None)(self.buyer.get(f"/api/buyer/v1/aftersales/{no}/return-label")), 60, "预付退货面单")
        self.check("预付退货面单（easypost-mock）", "有运单号", "有运单号" if label.get("trackingNo") else "无")
        return label["trackingNo"]

    def aftersale(self, no) -> dict:
        return self.admin.get(f"/api/admin/v1/aftersales/{no}")

    def as_row(self, no) -> dict:
        rows = self.sql(f"SELECT status, refund_total, IFNULL(refund_no, '') FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")
        s, total, refund_no = rows[0]
        return {"status": s, "refundTotal": d(total), "refundNo": refund_no}

    def refund_order(self, refund_no) -> tuple[str, Decimal]:
        rows = self.sql(f"SELECT status, amount FROM refund_order WHERE refund_no = '{self.q(refund_no)}'")
        return rows[0][0], d(rows[0][1])

    # ------------------------------------------------ 查询

    def order(self, order_no):
        return self.admin.get(f"/api/admin/v1/orders/{order_no}")

    def trade_row(self, order) -> dict:
        s, rs, ra, pay = self.sql(f"SELECT status, refund_status, refunded_amount, pay_amount FROM trade_order WHERE order_no = '{self.q(order)}'")[0]
        return {"status": s, "refundStatus": rs, "refunded": d(ra), "pay": d(pay)}

    def recognition(self, order):
        status, body = self.admin.request("GET", f"/api/admin/v1/settlement/ledger/revenue-recognition?orderNo={order}", check=False)
        return body if status == 200 else None

    def journals(self, biz_no, biz_type):
        return self.admin.get(f"/api/admin/v1/settlement/ledger/journals?bizType={biz_type}&bizNo={biz_no}") or []

    @staticmethod
    def money(node, key) -> Decimal:
        m = (node or {}).get(key)
        return d(m["amount"]) if m else Decimal("0")

    @staticmethod
    def total(journals, direction, account=None) -> Decimal:
        return sum(
            (d(p["amount"]["amount"]) for j in journals for p in j["postings"]
             if p["direction"] == direction and (account is None or p["accountCode"] == account)),
            Decimal("0"),
        )

    def line_detail(self, order, offer) -> dict[str, Decimal]:
        rows = self.sql(
            "SELECT d.type, SUM(d.amount) FROM order_amount_detail d JOIN order_item i ON i.item_id = d.item_id "
            f"WHERE d.order_no = '{self.q(order)}' AND i.offer_id = {int(offer)} GROUP BY d.type"
        )
        return {t: d(a) for t, a in rows}

    # ------------------------------------------------ 场景 B

    def scenario_b(self):
        self.scenario = "B"
        self.step("B. 冷静期内取消订单立即退款（发货设置默认冷静期，打单前）")
        self.new_buyer("B")
        before = self.stock(self.kettle)
        order = self.place_and_pay({self.kettle: 1}, "B")
        paid = self.trade_row(order)["pay"]
        self.check("付款后库存 committed +1", 1, self.stock(self.kettle)["committed"] - before["committed"])
        detail = self.buyer.get(f"/api/buyer/v1/orders/{order}")
        act = next((a for a in detail["actions"] if a["code"] == "CANCEL_AFTER_PAY"), {})
        self.check("订单页：冷静期内可一键取消（CANCEL_AFTER_PAY）", True, act.get("enabled"))
        status, _ = self.buyer.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"})
        self.check("取消请求", 204, status)
        started = time.time()
        self.wait(lambda: self.trade_row(order)["status"] == "CLOSED", 60, "订单关闭")
        print(f"  从取消到退款关单约 {int(time.time() - started)} 秒")
        t = self.trade_row(order)
        self.check("子单状态 / 退款状态", "CLOSED / FULL", f"{t['status']} / {t['refundStatus']}")
        self.check("子单已退 = 实付（商品 + 税 + 运费全退）", paid, t["refunded"])
        no = self.scalar(f"SELECT aftersale_no FROM aftersale_order WHERE order_no = '{self.q(order)}'")
        a = self.as_row(no)
        self.check("售后系统单（BUYER_CANCEL_IN_COOLING）", "REFUNDED", a["status"])
        rs, ramt = self.refund_order(a["refundNo"])
        self.check("支付退款单（stripe-mock 原路退款）", f"SUCCEEDED {paid}", f"{rs} {ramt}")
        deliveries = self.sql(f"SELECT status FROM delivery_order WHERE order_no = '{self.q(order)}'")
        self.check("发货单被拦截（未买面单）", "INTERCEPTED", ", ".join(r[0] for r in deliveries))
        after = self.stock(self.kettle)
        self.check("库存：committed 释放、可售恢复", "committed 0，可售 +0", f"committed {after['committed'] - before['committed']}，可售 {after['available'] - before['available']:+}",
                   after["committed"] == before["committed"] and after["available"] == before["available"])
        rr = self.wait(lambda: (lambda x: x if x and self.money(x, "refundedBeforeRecognition") > 0 else None)(self.recognition(order)), 60, "退款分录")
        self.check("账本：收入未确认、退款冲合同负债，余额 0",
                   f"已确认 0，冲减 {self.money(rr, 'deferredBooked')}，余额 0",
                   f"已确认 {self.money(rr, 'recognized')}，冲减 {self.money(rr, 'refundedBeforeRecognition')}，余额 {self.money(rr, 'deferredBalance')}",
                   self.money(rr, "recognized") == 0 and self.money(rr, "refundedBeforeRecognition") == self.money(rr, "deferredBooked")
                   and self.money(rr, "deferredBalance") == 0)
        refund_j = self.journals(order, "REFUND")
        self.check("退款凭证借贷平衡", self.total(refund_j, "D"), self.total(refund_j, "C"))
        self.amounts.append(("B", order, str(paid), str(paid), str(a["refundTotal"])))

    # ------------------------------------------------ 场景 A

    def scenario_a(self):
        self.scenario = "A"
        self.step("A. 下单 → 自动打单 → 出库 → 签收 → 退货自动批准 → 寄回 → 到仓退款")
        self.new_buyer("A")
        order = self.place_and_pay({self.kettle: 1}, "A")
        t0 = self.trade_row(order)
        self.ship_and_deliver(order, {self.kettle: 1})
        expected = sum(self.line_detail(order, self.kettle).values(), Decimal("0"))
        no = self.apply_return(order, self.kettle, 1)
        tracking = self.return_label(no)
        self.check("退货揽收 webhook", 200, self.advance(tracking, "in_transit"))
        self.wait(lambda: self.sql(f"SELECT shipped_at IS NOT NULL FROM return_shipment WHERE aftersale_no = '{self.q(no)}'")[0][0] == "1", 60, "退货揽收")
        a = self.as_row(no)
        self.check("退货揽收后不退款（退款额超过首扫即退上限 $100）", "WAIT_SELLER_RECEIVE，无退款单", f"{a['status']}，{'有' if a['refundNo'] else '无'}退款单",
                   a["status"] == "WAIT_SELLER_RECEIVE" and not a["refundNo"])
        self.check("退货签收 webhook", 200, self.advance(tracking, "delivered"))
        self.wait(lambda: "INSPECT" in json.dumps(self.aftersale(no).get("actions")), 60, "待验收")
        zip_ = self.scalar(f"SELECT signed_zip FROM return_shipment WHERE aftersale_no = '{self.q(no)}'")
        self.check("退货签收地 = 退货仓邮编", self.zip, zip_)
        before = self.stock(self.kettle)
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}'")
        r = self.admin.post(f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "remark": "sealed", "restockItemIds": [item]})
        self.check("到仓验收（可二次销售）→ 退款中", "REFUNDING", r.get("status"))
        self.wait(lambda: self.as_row(no)["status"] == "REFUNDED", 60, "退款成功")
        a = self.as_row(no)
        self.check("退款额 = 行金额明细之和（商品 + 税，运费不退）", expected, a["refundTotal"])
        rs, ramt = self.refund_order(a["refundNo"])
        self.check("支付退款单（stripe-mock）", f"SUCCEEDED {expected}", f"{rs} {ramt}")
        self.wait(lambda: self.stock(self.kettle)["available"] - before["available"] == 1, 60, "回补可售")
        self.check("库存：退货回补可售 +1", 1, self.stock(self.kettle)["available"] - before["available"])
        t = self.wait(lambda: (lambda x: x if x["refunded"] == expected else None)(self.trade_row(order)), 60, "交易退款账本")
        self.check("订单：交付后部分退款不关单", "SHIPPED / PARTIAL", f"{t['status']} / {t['refundStatus']}")
        rr = self.wait(lambda: (lambda x: x if self.money(x, "refundedAfterRecognition") > 0 else None)(self.recognition(order)), 60, "退款分录")
        self.check("账本：已确认收入后的退款冲收入", "确认前冲减 0，确认后冲减 > 0",
                   f"确认前冲减 {self.money(rr, 'refundedBeforeRecognition')}，确认后冲减 {self.money(rr, 'refundedAfterRecognition')}",
                   self.money(rr, "refundedBeforeRecognition") == 0 and self.money(rr, "refundedAfterRecognition") > 0)
        refund_j = self.journals(order, "REFUND")
        self.check("退款凭证借贷平衡", self.total(refund_j, "D"), self.total(refund_j, "C"))
        self.check("退款凭证：贷 待退款 = 退款额", expected, self.total(refund_j, "C", "REFUND_SUSPENSE"))
        self.amounts.append(("A", order, str(t0["pay"]), str(expected), str(a["refundTotal"])))

    # ------------------------------------------------ 场景 C

    def scenario_c(self):
        self.scenario = "C"
        self.step("C. 满减加券的订单部分退货后退款金额正确")
        scope = {"offerIds": [self.kettle, self.filter]}
        promo = self.admin.post(
            "/api/admin/v1/promotion/promotions",
            {"type": "ORDER_THRESHOLD", "name": f"Demo3 spend 100 save 10 {self.tag}", "scope": scope,
             "tiers": [{"threshold": {"amount": "100.00", "currency": "USD"}, "discount": {"amount": "10.00", "currency": "USD"}}],
             "startAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(time.time() - 60)),
             "budget": {"amount": "1000.00", "currency": "USD"}},
        )["id"]
        self.admin.post(f"/api/admin/v1/promotion/promotions/{promo}/status", {"status": "ACTIVE"})
        template = self.admin.post(
            "/api/admin/v1/promotion/templates",
            {"name": f"Demo3 $5 off {self.tag}", "type": "AMOUNT_OFF", "faceValue": {"amount": "5.00", "currency": "USD"}, "scope": scope,
             "validityType": "RELATIVE", "validDays": 30, "distribution": "CLAIM", "perUserLimit": 1,
             "budget": {"amount": "500.00", "currency": "USD"}},
        )["id"]
        self.admin.post(f"/api/admin/v1/promotion/templates/{template}/status", {"status": "ACTIVE"})
        print(f"  满减活动 {promo}（满 100 减 10）与券模板 {template}（$5），范围只含本次演示的两个商品，不影响 dev 其他订单")
        try:
            self.new_buyer("C")
            coupon = self.buyer.post("/api/buyer/v1/coupons/claim", {"templateId": template, "requestId": f"demo3-{self.tag}"})["couponId"]
            order = self.place_and_pay({self.kettle: 1, self.filter: 2}, "C")
            price = self.order(order)["price"]
            self.check("满减 −10.00、券 −5.00", "10.00 / 5.00",
                       f"{abs(d((price.get('orderPromo') or {}).get('amount')))} / {abs(d((price.get('coupon') or {}).get('amount')))}")
            self.wait(lambda: self.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}") == "USED", 60, "券核销")
            self.check("付款后券状态", "USED", self.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}"))
            self.ship_and_deliver(order, {self.kettle: 1, self.filter: 2})
            line = self.line_detail(order, self.filter)
            line_total = sum(line.values(), Decimal("0"))
            expected = (line_total / 2).quantize(Decimal("0.01"), rounding=ROUND_DOWN)
            print(f"  滤芯行（2 件）金额明细：{', '.join(f'{k} {v}' for k, v in sorted(line.items()))}，合计 {line_total}；"
                  f"退 1 件期望 = 合计 × 1/2 向下取整 = {expected}")
            no = self.apply_return(order, self.filter, 1)
            tracking = self.return_label(no)
            self.check("退货揽收 webhook", 200, self.advance(tracking, "in_transit"))
            self.wait(lambda: self.as_row(no)["status"] == "REFUNDED", 60, "首扫即退")
            a = self.as_row(no)
            self.check("退款额 = 行金额明细 × 1/2 向下取整（首扫即退）", expected, a["refundTotal"])
            rs, ramt = self.refund_order(a["refundNo"])
            self.check("支付退款单（stripe-mock）", f"SUCCEEDED {expected}", f"{rs} {ramt}")
            refunded = {}
            item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND offer_id = {int(self.filter)}")
            self.wait(lambda: self.sql(f"SELECT COUNT(*) FROM order_refund_detail WHERE order_no = '{self.q(order)}' AND item_id = {int(item)}")[0][0] != "0", 60, "退款账本")
            for comp, amt in self.sql(f"SELECT component, SUM(amount) FROM order_refund_detail WHERE order_no = '{self.q(order)}' AND item_id = {int(item)} GROUP BY component"):
                refunded[comp] = d(amt)
            self.check("退款账本合计 = 退款额", expected, sum(refunded.values(), Decimal("0")))
            for comp in ("ORDER_PROMO", "COUPON"):
                half = (line.get(comp, Decimal("0")) / 2).quantize(Decimal("0.01"), rounding=ROUND_DOWN)
                got = refunded.get(comp, Decimal("0"))
                self.check(f"优惠按比例拆回：{comp}（尾差 ≤ 0.01）", half, got, got < 0 and abs(got - half) <= Decimal("0.01"))
            parent = self.order(order)["parentOrderNo"]
            self.wait(lambda: self.scalar(f"SELECT COUNT(*) FROM promotion_refund WHERE parent_order_no = '{self.q(parent)}'") == "1", 60, "营销记已退分摊")
            usage = dict((k, d(v)) for k, v in self.sql(f"SELECT promo_kind, refunded_amount FROM promotion_usage WHERE parent_order_no = '{self.q(parent)}'"))
            self.check("营销已退分摊：满减 / 券", f"{-refunded.get('ORDER_PROMO', 0)} / {-refunded.get('COUPON', 0)}",
                       f"{usage.get('ORDER_PROMO')} / {usage.get('COUPON')}")
            self.check("部分退货不退回券", "USED", self.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}"))
            t = self.trade_row(order)
            self.check("订单退款状态 / 已退", f"PARTIAL / {expected}", f"{t['refundStatus']} / {t['refunded']}")
            refund_j = self.journals(order, "REFUND")
            self.check("退款凭证借贷平衡", self.total(refund_j, "D"), self.total(refund_j, "C"))
            before = self.stock(self.filter)
            self.check("退货签收 webhook", 200, self.advance(tracking, "delivered"))
            self.wait(lambda: self.scalar(f"SELECT signed_zip FROM return_shipment WHERE aftersale_no = '{self.q(no)}'") == self.zip, 60, "退货签收")
            self.admin.post(f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "remark": "ok", "restockItemIds": [item]})
            self.wait(lambda: self.stock(self.filter)["available"] - before["available"] == 1, 60, "补验收回补")
            self.check("到仓补验收：回补可售 +1、不重复退款", "+1，退款单 1 张",
                       f"+{self.stock(self.filter)['available'] - before['available']}，退款单 "
                       f"{self.scalar(f'SELECT COUNT(*) FROM refund_order WHERE biz_no = {chr(39)}{self.q(no)}{chr(39)}')} 张")
            self.amounts.append(("C", order, str(t["pay"]), str(expected), str(a["refundTotal"])))
        finally:
            for path in (f"promotions/{promo}", f"templates/{template}"):
                self.admin.request("POST", f"/api/admin/v1/promotion/{path}/status", {"status": "ENDED"}, check=False)
            print("  满减活动与券模板已结束（ENDED）")

    # ------------------------------------------------ 收尾

    def consistency(self):
        self.scenario = "巡检"
        if not self.orders:
            return
        nos = ", ".join(f"'{self.q(o)}'" for o in self.orders)
        n = self.scalar(f"SELECT COUNT(*) FROM consistency_diff WHERE order_no IN ({nos})")
        self.check("钱货互锁禁止组合：演示订单无差异记录（任务每日 03:00 洛杉矶运行）", 0, n, n == "0")

    def wait(self, fn, seconds, what, interval=1.0):
        deadline = time.time() + seconds
        last = None
        while time.time() < deadline:
            try:
                last = fn()
                if last:
                    return last
            except DemoError as e:
                last = e
            time.sleep(interval)
        raise DemoError(f"等待超时：{what}（{last}）")

    def report(self, aborted: bool = False):
        print("\n## 核对表\n")
        print("| 场景 | 核对项 | 期望 | 实际 | 结果 |")
        print("| --- | --- | --- | --- | --- |")
        for sc, item, exp, act, ok in self.checks:
            print(f"| {sc} | {item} | {exp} | {act} | {'✅' if ok else '❌'} |")
        if self.amounts:
            print("\n## 退款金额\n")
            print("| 场景 | 子单 | 实付 | 期望退款 | 实际退款 |")
            print("| --- | --- | --- | --- | --- |")
            for row in self.amounts:
                print("| " + " | ".join(row) + " |")
        failed = [c for c in self.checks if not c[4]]
        if aborted:
            print(f"\n结论：演示未完成（已核对 {len(self.checks)} 项，其中 {len(failed)} 项未通过）")
            return 2
        print(f"\n结论：{'全部通过' if not failed else f'{len(failed)} 项未通过'}（共 {len(self.checks)} 项）")
        return 0 if not failed else 1


def main():
    p = argparse.ArgumentParser(description="迭代 3 退出演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help="A、C 下单前把发货设置冷静期临时调为 1 分钟（结束后恢复）")
    p.add_argument("--keep-risk-counters", action="store_true", help="不清理 Redis 付款风控计数键")
    p.add_argument("--only", action="append", choices=["A", "B", "C"], help="只跑指定场景（可重复）")
    # 本地预演（不是 dev）：后端直连（买家与后台同一端口）、独立的 Mailpit / easypost-mock、容器名前缀 i3reh
    p.add_argument("--rehearsal-backend", help=argparse.SUPPRESS)
    p.add_argument("--rehearsal-mailpit", help=argparse.SUPPRESS)
    p.add_argument("--rehearsal-easypost", help=argparse.SUPPRESS)
    p.add_argument("--rehearsal-project", choices=["i3reh"], help=argparse.SUPPRESS)
    args = p.parse_args()
    rehearsal = [args.rehearsal_backend, args.rehearsal_mailpit, args.rehearsal_easypost, args.rehearsal_project]
    if any(rehearsal):
        # 预演参数必须成组出现（否则会出现“写 A 环境、读 dev 数据库”的混搭），且不能指向 staging 的端口
        if not all(rehearsal):
            p.error("--rehearsal-backend / --rehearsal-mailpit / --rehearsal-easypost / --rehearsal-project 须同时给出")
        staging_ports = {9000, 9001, 18025, 22112}
        for url in rehearsal[:3]:
            parsed = urllib.parse.urlparse(url)
            if parsed.hostname not in ("localhost", "127.0.0.1") or parsed.port in staging_ports or parsed.port in (8000, 8001, 8025, 12112):
                p.error(f"预演地址只能是本机且不能是 dev / staging 的端口：{url}")
    only = set(args.only or ["A", "B", "C"])
    demo = Demo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        if "B" in only:
            demo.scenario_b()
        if args.fast_label and only & {"A", "C"}:
            demo.step("自动打单冷静期临时调短（--fast-label）")
            demo.set_cooling(1)
        if "A" in only:
            demo.scenario_a()
        if "C" in only:
            demo.scenario_c()
        demo.consistency()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        try:
            demo.restore_cooling()
        except DemoError as e:
            print(f"  恢复发货设置失败，请在管理后台手工恢复冷静期：{e}", file=sys.stderr)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
