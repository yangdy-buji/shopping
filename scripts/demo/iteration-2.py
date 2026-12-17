#!/usr/bin/env python3
"""迭代 2 退出演示（dev / staging，经网关的真实接口）。

退出标准（docs/plans/iteration-2.md）：多商品、多仓拆单订单完成支付；未付订单 15 分钟后自动关单并释放库存；
订单金额、税额与账本合同负债逐笔一致。stripe-mock 阶段用 webhook 签名密钥自签 payment_intent.succeeded 模拟 Stripe 回调
（设计变更 iteration-2 决定 #1；切到真实 Stripe 测试环境后由 `stripe listen` 转发真实事件，见 docs/runbook/stripe-test-mode.md）。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-2.py                       # dev：买家站 8000、管理后台 8001、Mailpit 8025；真实等待 15 分钟关单
    scripts/demo/iteration-2.py --fast-timeout        # 不付款的那一单下单前把 sys_config trade.pay-timeout 临时调为 PT2M（变更 #103）
    scripts/demo/iteration-2.py --env staging         # staging：9000 / 9001 / 18025，密钥文件 staging.secrets
    scripts/demo/iteration-2.py --skip-close          # 只演示拆单支付与账本核对

凭据（不写入仓库、不打印）：
  - 管理员密码：环境变量 DEMO_ADMIN_PASSWORD，缺省读 ~/.config/yuanyuan/{env}.secrets 的 BOOTSTRAP_ADMIN_PASSWORD
  - 管理员 TOTP：与 E2E 相同——DEMO_ADMIN_TOTP_SECRET / E2E_ADMIN_TOTP_SECRET，或 --totp-file（缺省 frontend/buyer-web/.e2e-auth/admin-totp）；
    管理员尚未绑定 TOTP 时本脚本完成绑定并把密钥写入该文件（权限 600）
  - webhook 签名密钥：环境变量 STRIPE_WEBHOOK_SECRET，缺省读 secrets 文件（部署脚本首次部署时生成）

stripe-mock 的 PaymentIntent id 不经任何业务接口暴露（真实 Stripe 由其自己投递事件）。模拟回调时本脚本经
`docker exec {compose 项目}-mysql-1` 只读查询 pay_transaction.channel_payment_id；--fast-timeout 同样经它写 sys_config 并在下单后恢复。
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

ENVS = {
    "dev": {"buyer": "http://localhost:8000", "admin": "http://localhost:8001", "mailpit": "http://localhost:8025", "project": "shop"},
    "staging": {
        "buyer": "http://localhost:9000",
        "admin": "http://localhost:9001",
        "mailpit": "http://localhost:18025",
        "project": "shop-staging",
    },
}
REPO = Path(__file__).resolve().parents[2]
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36 yuanyuan-demo"


class DemoError(RuntimeError):
    pass


# ---------------------------------------------------------------- HTTP（每个角色一个 Cookie 存储，自动带 XSRF 头）


class Client:
    def __init__(self, base: str, bootstrap: str):
        self.base = base.rstrip("/")
        self.bootstrap = bootstrap
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))

    def xsrf(self) -> str:
        for c in self.jar:
            if c.name == "XSRF-TOKEN":
                return c.value
        self.request("GET", self.bootstrap, check=False)
        for c in self.jar:
            if c.name == "XSRF-TOKEN":
                return c.value
        return ""

    def request(self, method: str, path: str, body=None, check: bool = True, headers: dict | None = None):
        data = None if body is None else json.dumps(body).encode()
        h = {"Content-Type": "application/json", "User-Agent": UA, **(headers or {})}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self.xsrf()
        req = urllib.request.Request(self.base + path, data=data, method=method, headers=h)
        try:
            with self.opener.open(req, timeout=30) as r:
                status, text = r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            status, text = e.code, e.read().decode()
        if check and not 200 <= status < 300:
            raise DemoError(f"{method} {path} → {status} {text[:300]}")
        return status, (json.loads(text) if text else None)

    def get(self, path):
        return self.request("GET", path)[1]

    def post(self, path, body=None, **kw):
        return self.request("POST", path, body, **kw)[1]


# ---------------------------------------------------------------- 凭据


def read_secrets(env: str) -> dict:
    path = Path(os.environ.get("SHOP_SECRETS_DIR", Path.home() / ".config" / "yuanyuan")) / f"{env}.secrets"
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


# ---------------------------------------------------------------- 演示


class Demo:
    def __init__(self, args):
        self.args = args
        conf = ENVS[args.env]
        self.secrets = read_secrets(args.env)
        self.project = args.compose_project or conf["project"]
        self.mailpit = (args.mailpit_url or conf["mailpit"]).rstrip("/")
        self.admin = Client(args.admin_url or conf["admin"], "/api/admin/v1/session")
        self.buyer = Client(args.buyer_url or conf["buyer"], "/api/buyer/v1/auth/providers")
        self.tag = uuid.uuid4().hex[:6].upper()
        self.checks: list[tuple[str, str, str, bool]] = []

    # ------------------------------------------------ 输出

    def step(self, text):
        print(f"\n==> {text}", flush=True)

    def check(self, item: str, expected, actual, ok: bool | None = None):
        ok = (str(expected) == str(actual)) if ok is None else ok
        self.checks.append((item, str(expected), str(actual), ok))
        print(f"  [{'OK' if ok else 'FAIL'}] {item}: 期望 {expected}，实际 {actual}", flush=True)

    # ------------------------------------------------ 管理员

    def admin_login(self):
        email = self.args.admin_email
        password = os.environ.get("DEMO_ADMIN_PASSWORD") or self.secrets.get("BOOTSTRAP_ADMIN_PASSWORD")
        if not password:
            raise DemoError("缺少管理员密码：设 DEMO_ADMIN_PASSWORD 或检查 secrets 文件")
        totp_file = Path(self.args.totp_file)
        secret = os.environ.get("DEMO_ADMIN_TOTP_SECRET") or os.environ.get("E2E_ADMIN_TOTP_SECRET")
        if not secret and totp_file.exists():
            secret = totp_file.read_text().strip()
        body = {"email": email, "password": password}
        if secret:
            body["totp"] = totp(secret)
        status, r = self.admin.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if status == 401 and secret:
            # 同一验证码在 30 秒窗口内只能用一次（刚跑过 E2E 等）：等到下一个窗口再试一次
            time.sleep(31 - time.time() % 30)
            body["totp"] = totp(secret)
            status, r = self.admin.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if not 200 <= status < 300:
            raise DemoError(f"管理员登录失败：{status} {(r or {}).get('code')}")
        if r and r.get("status") == "MFA_ENROLL_REQUIRED":
            self.admin.post(
                "/api/admin/v1/auth/mfa/enroll", {"enrollToken": r["enrollToken"], "totp": totp(r["totpSecret"])}
            )
            totp_file.parent.mkdir(parents=True, exist_ok=True)
            totp_file.write_text(r["totpSecret"])
            totp_file.chmod(0o600)
            print(f"  管理员首次绑定 TOTP，密钥已保存到 {totp_file}（不入库）")
        self.admin.get("/api/admin/v1/session")

    # ------------------------------------------------ 准备数据

    def setup_catalog(self):
        self.step(f"后台准备（后缀 {self.tag}）：两个不同州的仓、两个商品、设价、拆仓入库")
        a = self.admin
        self.nj = self.warehouse(f"NJ{self.tag}", f"Demo Edison NJ {self.tag}", "NJ", "Edison", "08817", "America/New_York")
        self.tx = self.warehouse(f"TX{self.tag}", f"Demo Dallas TX {self.tag}", "TX", "Dallas", "75201", "America/Chicago")
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo Home {self.tag}"})["id"]
        leaf = a.post(
            "/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Demo Air Care {self.tag}", "taxCode": "txcd_99999999"}
        )["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demoair {self.tag}"})["id"]
        self.offer_a, self.title_a = self.offer(leaf, brand, "PUR", f"Demoair Purifier {self.tag}", 10, "129.00")
        self.offer_b, self.title_b = self.offer(leaf, brand, "FLT", f"Demoair HEPA Filter {self.tag}", 2, "19.99")
        self.inbound(self.nj, self.offer_a, 20)
        self.inbound(self.tx, self.offer_b, 20)
        for o in (self.offer_a, self.offer_b):
            self.wait(lambda o=o: a.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", 30, f"offer {o} 上架")
        print(f"  NJ 仓 {self.nj}：{self.title_a} × 20；TX 仓 {self.tx}：{self.title_b} × 20")
        templates = a.get("/api/admin/v1/fulfillment/freight-templates")
        default = next((t for t in templates if t.get("isDefault") and t.get("deliveryBy", "PLATFORM") == "PLATFORM"), None)
        print(f"  平台配送默认运费模板：{default['name'] if default else '（无）'}（演示不修改 dev 的运费模板）")

    def warehouse(self, code, name, state, city, zip_, tz):
        return self.admin.post(
            "/api/admin/v1/inventory/warehouses",
            {
                "code": code,
                "name": name,
                "type": "SELF_OPERATED",
                "operatorType": "PLATFORM",
                "line1": "1 Main St",
                "city": city,
                "state": state,
                "postalCode": zip_,
                "timezone": tz,
                "cutoffTime": "14:00",
                "handlingDays": 1,
                "capabilities": [],
                "priority": 100,
            },
        )["warehouseId"]

    def offer(self, leaf, brand, sku, title, weight, price):
        a = self.admin
        family = a.post(
            "/api/admin/v1/product-library/families",
            {"categoryId": leaf, "brandId": brand, "name": f"{title} family", "variantAttrIds": []},
        )["id"]
        product = a.post(
            "/api/admin/v1/product-library/products",
            {
                "requestId": f"demo-{self.tag}-{sku}",
                "familyId": family,
                "type": "GOODS",
                "modelNumber": f"DEMO-{self.tag}-{sku}",
                "title": title,
                "variantAttrs": [],
                "attrs": [],
                "weightLb": weight,
                "mainImage": os.environ.get("DEMO_PRODUCT_IMAGE") or f"{self.buyer.base}/brand/home.webp",
            },
        )["productId"]
        offer = a.post(
            "/api/admin/v1/offers",
            {
                "sellerSku": f"DEMO-{self.tag}-{sku}",
                "productId": product,
                "fulfillmentType": "PHYSICAL",
                "returnPolicy": {"returnable": True, "returnDays": 30, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
                "publishIntent": True,
            },
        )["offerId"]
        # 库存监听 OfferChanged 在默认仓建 0 库存行后才能往新仓入库
        self.wait(lambda: self.stocks(offer), 30, f"offer {offer} 建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
        a.post(
            "/api/admin/v1/prices/changes",
            {
                "requestId": str(uuid.uuid4()),
                "reason": "iteration-2 demo",
                "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "USD"}}],
            },
        )
        return offer, title

    def inbound(self, warehouse, offer, qty):
        no = self.admin.post(
            "/api/admin/v1/inventory/adjustments",
            {
                "requestId": str(uuid.uuid4()),
                "warehouseId": warehouse,
                "type": "INBOUND",
                "supplierName": "Demo Supplier",
                "lines": [{"offerId": offer, "quantity": str(qty), "unitCost": "50.00"}],
            },
        )["adjustmentNo"]
        self.admin.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")

    def stocks(self, offer) -> dict:
        rows = self.admin.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]
        return {r["warehouseId"]: r for r in rows if r["offerId"] == offer}

    # ------------------------------------------------ 买家

    def buyer_login(self):
        self.email = f"demo.buyer.{self.tag.lower()}@example.test"
        self.step(f"买家 OTP 登录 {self.email}（验证码从 Mailpit 读取），新增科罗拉多收货地址")
        sent = self.buyer.post("/api/buyer/v1/auth/otp/send", {"email": self.email})
        code = self.wait(lambda: self.otp_code(self.email), 30, "验证码邮件")
        self.buyer.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": self.email, "code": code})
        self.buyer.post(
            "/api/buyer/v1/addresses",
            {
                "address": {
                    "receiverName": "Demo Buyer",
                    "phone": "+13035550100",
                    "country": "US",
                    "region": "CO",
                    "city": "Denver",
                    # 门牌号随机：待付款配额按标准化地址计数（每个地址最多 3 张待付款订单），重复执行不互相占用
                    "line1": f"{1000 + int(self.tag, 16) % 8000} Glenarm Pl",
                    "postalCode": "80202",
                },
                "verified": False,
                "isDefault": True,
            },
        )

    def otp_code(self, email):
        for m in self.mails(email):
            hit = re.search(r"(\d{6})", m["Subject"])
            if hit:
                return hit.group(1)
        return None

    def mails(self, email):
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            return json.loads(r.read().decode()).get("messages") or []

    def place_order(self, label: str):
        b = self.buyer
        b.post("/api/buyer/v1/cart/items", {"offerId": self.offer_a, "quantity": "1"})
        b.post("/api/buyer/v1/cart/items", {"offerId": self.offer_b, "quantity": "2"})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
        s = page["components"]["summary"]["data"]
        money = lambda k: (s.get(k) or {}).get("amount", "0.00")  # noqa: E731
        print(
            f"  [{label}] 结算：商品 {money('itemAmount')}，运费 {money('freight')}，销售税 {money('tax')}，"
            f"州规定费用 {money('regulatoryFee')}，应付 {money('payAmount')}；子单数 {page['components']['submitBar']['data'].get('orderCount')}"
        )
        if any(m.get("code") == "TAX_ESTIMATED" for m in page.get("messages") or []):
            print("  （Stripe Tax 不可用 / 未开启：按州基础税率估算并打标，支付后由补算任务重算）")
        r = b.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {
                "expectVersion": page["version"],
                "submitToken": page["components"]["submitBar"]["data"]["submitToken"],
                "expectedPayAmount": s["payAmount"],
                "paymentMethod": {"methodType": "CARD", "confirmationRef": f"ctoken_demo_{uuid.uuid4().hex[:12]}"},
            },
        )
        print(
            f"  [{label}] 已提交：父单 {r['parentOrderNo']}，子单 {', '.join(r['orderNos'])}，同步确认 {r['paymentStatus']}"
            + (
                f"（{r['failReason']}：stripe-mock 阶段同步确认不会成功——固定样例记 CHANNEL_ERROR，同一小时内累计失败后为人机验证 / "
                "暂停 PAY_RISK_REJECTED；PaymentIntent 已创建，真实结果由 webhook 推进，见设计变更 #104）"
                if r.get("failReason")
                else ""
            )
        )
        return r

    # ------------------------------------------------ 数据库（只用于模拟 Stripe 与 --fast-timeout）

    def sql(self, statement: str) -> str:
        if not re.fullmatch(r"shop(-staging)?", self.project):
            raise DemoError(f"unexpected compose project: {self.project}")
        container = f"{self.project}-mysql-1"
        # 密码经子进程环境传给 docker（`-e MYSQL_PWD` 不带值时继承调用方环境），不出现在命令行参数与进程列表中
        env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
        cmd = ["docker", "exec", "-e", "MYSQL_PWD", container, "mysql", "-ushop", "-N", "-B", "shop", "-e", statement]
        out = subprocess.run(cmd, capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise DemoError(f"查询 {container} 失败：{out.stderr.strip()[:200]}")
        return out.stdout.strip()

    def payment_intent(self, parent: str) -> str:
        if not re.fullmatch(r"P\d+", parent):
            raise DemoError("unexpected parent order no")
        return self.sql(
            "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{parent}' ORDER BY t.attempt_no DESC LIMIT 1"
        )

    # ------------------------------------------------ Stripe webhook（自签）

    def send_webhook(self, pi: str, amount: Decimal):
        secret = os.environ.get("STRIPE_WEBHOOK_SECRET") or self.secrets.get("STRIPE_WEBHOOK_SECRET")
        if not secret:
            raise DemoError("缺少 STRIPE_WEBHOOK_SECRET（部署脚本首次部署时写入 secrets 文件）")
        cents = int((amount * 100).to_integral_exact())
        payload = json.dumps(
            {
                "id": f"evt_demo_{uuid.uuid4().hex[:16]}",
                "object": "event",
                "api_version": "2026-09-30.preview",
                "type": "payment_intent.succeeded",
                "created": int(time.time()),
                "data": {
                    "object": {
                        "id": pi,
                        "object": "payment_intent",
                        "amount": cents,
                        "amount_received": cents,
                        "currency": "usd",
                        "status": "succeeded",
                        "latest_charge": f"ch_demo_{uuid.uuid4().hex[:12]}",
                        "metadata": {},
                    }
                },
            },
            separators=(",", ":"),
        )
        ts = int(time.time())
        sig = hmac.new(secret.encode(), f"{ts}.{payload}".encode(), hashlib.sha256).hexdigest()
        req = urllib.request.Request(
            self.buyer.base + "/webhooks/stripe",
            data=payload.encode(),
            method="POST",
            headers={"Content-Type": "application/json", "Stripe-Signature": f"t={ts},v1={sig}", "User-Agent": UA},
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return r.status, json.loads(r.read().decode() or "{}")
        except urllib.error.HTTPError as e:
            return e.code, {"body": e.read().decode()[:200]}

    # ------------------------------------------------ 核对

    def order(self, order_no):
        return self.admin.get(f"/api/admin/v1/orders/{order_no}")

    def journals(self, biz_no):
        return self.admin.get(f"/api/admin/v1/settlement/ledger/journals?bizType=PAY&bizNo={biz_no}")

    @staticmethod
    def posting(journal, account, direction) -> Decimal:
        return sum(
            (Decimal(p["amount"]["amount"]) for p in journal["postings"] if p["accountCode"] == account and p["direction"] == direction),
            Decimal("0"),
        )

    @staticmethod
    def amt(price, key) -> Decimal:
        m = price.get(key)
        return abs(Decimal(m["amount"])) if m else Decimal("0")

    def verify_paid(self, r):
        parent, orders = r["parentOrderNo"], r["orderNos"]
        self.check("多仓拆单：子单数", 2, len(orders))
        pay = Decimal(r["payAmount"]["amount"])
        self.step("模拟 Stripe：用 webhook 签名密钥自签 payment_intent.succeeded 投递到 /webhooks/stripe")
        pi = self.payment_intent(parent)
        status, body = self.send_webhook(pi, pay)
        self.check("webhook 验签与收件", "200 PUBLISHED", f"{status} {body.get('status', body)}")
        self.wait(lambda: all(self.order(o)["status"] == "WAIT_SHIP" for o in orders), 60, "订单变为待发货")
        self.check("父单已支付：子单状态", "WAIT_SHIP, WAIT_SHIP", ", ".join(self.order(o)["status"] for o in orders))
        a_stock, b_stock = self.stocks(self.offer_a), self.stocks(self.offer_b)
        self.check("NJ 仓扣减（已出库待发 committed）", "1", a_stock[self.nj]["committed"], Decimal(a_stock[self.nj]["committed"]) == 1)
        self.check("TX 仓扣减（已出库待发 committed）", "2", b_stock[self.tx]["committed"], Decimal(b_stock[self.tx]["committed"]) == 2)
        self.wait(
            lambda: any(m["Subject"] == f"Order confirmed: {parent}" for m in self.mails(self.email)), 60, "订单确认邮件"
        )
        self.check("订单确认邮件（按父单一封）", 1, sum(1 for m in self.mails(self.email) if m["Subject"] == f"Order confirmed: {parent}"))

        self.step("账本逐笔核对（管理后台 /settlement/ledger，settlement:read）")
        self.wait(lambda: self.journals(parent) and all(self.journals(o) for o in orders), 60, "凭证生成")
        collect = self.journals(parent)[0]
        self.check("父单收款：借 渠道清算 = 应付", pay, self.posting(collect, "PLATFORM_CLEARING:STRIPE", "D"))
        suspense = self.posting(collect, "BUYER_RECEIPT_SUSPENSE", "C")
        self.rows = []
        for o in orders:
            d = self.order(o)
            price = d["price"]
            contract = (
                self.amt(price, "itemAmount")
                - self.amt(price, "orderPromo")
                - self.amt(price, "coupon")
                + self.amt(price, "freight")
                - self.amt(price, "shippingDiscount")
            )
            taxes = self.amt(price, "tax") + self.amt(price, "regulatoryFee")
            j = self.journals(o)[0]
            debit = sum((Decimal(p["amount"]["amount"]) for p in j["postings"] if p["direction"] == "D"), Decimal("0"))
            credit = sum((Decimal(p["amount"]["amount"]) for p in j["postings"] if p["direction"] == "C"), Decimal("0"))
            deferred = self.posting(j, "DEFERRED_REVENUE", "C")
            tax_payable = self.posting(j, "SALES_TAX_PAYABLE", "C")
            suspense -= self.posting(j, "BUYER_RECEIPT_SUSPENSE", "D")
            self.check(f"{o} 借贷平衡", debit, credit)
            self.check(f"{o} 合同负债 = 商品与运费净额", contract, deferred, contract == deferred)
            self.check(f"{o} 应交销售税 = 税 + 州规定费用", taxes, tax_payable, taxes == tax_payable)
            self.rows.append((o, self.amt(price, "payAmount"), contract, deferred, taxes, tax_payable, debit == credit))
        self.check("待匹配收款在父单上抵消为 0（Σ 子单实付 = 父单实付）", Decimal("0"), suspense, suspense == 0)

    def close_unpaid(self):
        self.step("另一张订单不付款：付款时限到期后由 worker 的 trade.pay-timeout-close 自动关单")
        restore = None
        if self.args.fast_timeout:
            old = self.sql("SELECT config_value FROM sys_config WHERE config_key = 'trade.pay-timeout'")
            restore = old or None
            self.sql(
                "INSERT INTO sys_config (config_key, config_value, value_type, description, created_at, updated_at) VALUES "
                "('trade.pay-timeout', 'PT2M', 'DURATION', 'iteration-2 demo (temporary)', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)) "
                "ON DUPLICATE KEY UPDATE config_value = 'PT2M', updated_at = UTC_TIMESTAMP(3)"
            )
            print("  sys_config trade.pay-timeout 临时调为 PT2M，等待 35 秒让各实例的运行参数缓存刷新")
            time.sleep(35)
        before_a = Decimal(self.stocks(self.offer_a)[self.nj]["locked"])
        before_b = Decimal(self.stocks(self.offer_b)[self.tx]["locked"])
        try:
            r = self.place_order("不付款")
        finally:
            if self.args.fast_timeout:
                if restore:
                    self.sql(f"UPDATE sys_config SET config_value = '{restore}' WHERE config_key = 'trade.pay-timeout'")
                else:
                    self.sql("DELETE FROM sys_config WHERE config_key = 'trade.pay-timeout'")
                print("  sys_config trade.pay-timeout 已恢复")
        orders = r["orderNos"]
        detail = self.order(orders[0])
        locked_a = Decimal(self.stocks(self.offer_a)[self.nj]["locked"])
        locked_b = Decimal(self.stocks(self.offer_b)[self.tx]["locked"])
        self.check("下单后两仓预占增加", "NJ +1，TX +2", f"NJ +{locked_a - before_a}，TX +{locked_b - before_b}",
                   locked_a - before_a == 1 and locked_b - before_b == 2)
        print(f"  付款截止 {detail['payDeadline']}（下单 {detail['createdAt']}）；轮询关单（宽限 1 分钟 + 任务每分钟一次）…")
        limit = 6 * 60 if self.args.fast_timeout else 20 * 60
        started = time.time()
        self.wait(lambda: all(self.order(o)["status"] == "CLOSED" for o in orders), limit, "超时关单", interval=15)
        print(f"  关单用时（自下单起）约 {int(time.time() - started)} 秒")
        self.check("子单关闭原因", "PAY_TIMEOUT", self.order(orders[0]).get("closeReason"))
        after_a = Decimal(self.stocks(self.offer_a)[self.nj]["locked"])
        after_b = Decimal(self.stocks(self.offer_b)[self.tx]["locked"])
        self.check("关单后两仓预占释放", "NJ −1，TX −2", f"NJ −{locked_a - after_a}，TX −{locked_b - after_b}",
                   locked_a - after_a == 1 and locked_b - after_b == 2)

    # ------------------------------------------------ 工具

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
        print("| 核对项 | 期望 | 实际 | 结果 |")
        print("| --- | --- | --- | --- |")
        for item, exp, act, ok in self.checks:
            print(f"| {item} | {exp} | {act} | {'✅' if ok else '❌'} |")
        if getattr(self, "rows", None):
            print("\n## 账本逐笔（子单）\n")
            print("| 子单 | 实付 | 商品与运费净额 | 合同负债（贷） | 税 + 州规定费用 | 应交销售税（贷） | 借贷平衡 |")
            print("| --- | --- | --- | --- | --- | --- | --- |")
            for o, pay, contract, deferred, taxes, payable, balanced in self.rows:
                print(f"| {o} | {pay} | {contract} | {deferred} | {taxes} | {payable} | {'是' if balanced else '否'} |")
        failed = [c for c in self.checks if not c[3]]
        if aborted:
            print(f"\n结论：演示未完成（已核对 {len(self.checks)} 项，其中 {len(failed)} 项未通过）")
            return 2
        print(f"\n结论：{'全部通过' if not failed else f'{len(failed)} 项未通过'}（共 {len(self.checks)} 项）")
        return 0 if not failed else 1


def main():
    p = argparse.ArgumentParser(description="迭代 2 退出演示（不打印任何密钥）")
    p.add_argument("--env", choices=sorted(ENVS), default="dev")
    p.add_argument("--buyer-url")
    p.add_argument("--admin-url")
    p.add_argument("--mailpit-url")
    p.add_argument("--compose-project", help="MySQL 容器所属 compose 项目（缺省 dev=shop、staging=shop-staging）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-timeout", action="store_true", help="不付款的那一单用 2 分钟付款时限（下单后立即恢复）")
    p.add_argument("--skip-close", action="store_true", help="跳过超时关单演示")
    args = p.parse_args()
    demo = Demo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.setup_catalog()
        demo.buyer_login()
        demo.step("下单（多商品、两仓拆单）并支付")
        paid = demo.place_order("付款")
        demo.verify_paid(paid)
        if not args.skip_close:
            demo.close_unpaid()
    except DemoError as e:
        print(f"\n演示中止：{e}", file=sys.stderr)
        return demo.report(aborted=True)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
