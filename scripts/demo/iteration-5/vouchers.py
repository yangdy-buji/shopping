#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""迭代 5 切片 5A 演示：服务券（只用于 dev，经网关的真实接口）。

场景：
  A. 下单付款 → 发券（子单 Ready to use、发券邮件）→ 买家动态核销码 → 核销台查券、核销 1 次（requestId 幂等）、撤销与再核销
     → 买家申请退剩余次数（政策内自动同意，先冻结再退款）→ stripe-mock 退款 → 券 USED_UP、子单按权益终态完成；
     退款金额 = 行实付 − floor(行实付 × 已用次数 ÷ 总次数)
  B. 未核销的券全额退款 → 券 REFUNDED、子单关闭（交付后、买家获得价值前）

外部渠道全部是本地模拟（同迭代 3 演示）：付款用 webhook 签名密钥自签 payment_intent.succeeded 投递 /webhooks/stripe；退款经 stripe-mock 同步成功。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-5/vouchers.py
    scripts/demo/iteration-5/vouchers.py --only B

凭据（不写入仓库、不打印）：同迭代 3 演示——DEMO_ADMIN_PASSWORD（缺省读 ~/.config/yuanyuan/dev.secrets 的 BOOTSTRAP_ADMIN_PASSWORD）、
管理员 TOTP（DEMO_ADMIN_TOTP_SECRET / E2E_ADMIN_TOTP_SECRET 或 --totp-file）、STRIPE_WEBHOOK_SECRET、DB_PASSWORD。

数据库只读：stripe-mock 的 PaymentIntent id、券次数与退款金额等核对项经 `docker exec shop-mysql-1 mysql` 只读查询（单条 SELECT）。
唯一的写操作是 Redis 付款风控计数键清理（只删 pay:fail:* / pay:block:*）与业务接口。只操作 dev（compose 项目 shop），不碰 staging。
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

DEV = {"buyer": "http://localhost:8000", "admin": "http://localhost:8001", "mailpit": "http://localhost:8025", "project": "shop"}
REPO = Path(__file__).resolve().parents[3]
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36 yuanyuan-demo"
ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
TOTAL_USES = 4


class DemoError(RuntimeError):
    pass


class Client:
    """每个角色一个 Cookie 存储，自动带 XSRF 头。"""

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
            raise DemoError(f"{method} {path} → {status} {text[:300]}")
        try:
            return status, (json.loads(text) if text else None)
        except json.JSONDecodeError:
            return status, {"raw": text[:200]}

    def get(self, path):
        return self.request("GET", path)[1]

    def post(self, path, body=None, **kw):
        return self.request("POST", path, body, **kw)[1]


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


class Demo:
    def __init__(self, args):
        self.args = args
        self.secrets = read_secrets()
        self.project = args.rehearsal_project or DEV["project"]
        self.buyer_url = (args.rehearsal_backend or DEV["buyer"]).rstrip("/")
        self.mailpit = (args.rehearsal_mailpit or DEV["mailpit"]).rstrip("/")
        self.admin = Client(args.rehearsal_backend or DEV["admin"], "/api/admin/v1/session")
        self.buyer: Client | None = None
        self.tag = uuid.uuid4().hex[:6].upper()
        self.checks: list[tuple[str, str, str, str, bool]] = []
        self.scenario = "-"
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
        if not re.fullmatch(r"shop|i5reh", self.project):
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
                ["docker", "exec", container, "redis-cli", "--scan", "--pattern", pattern], capture_output=True, text=True, check=False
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

    def admin_login(self):
        password = os.environ.get("DEMO_ADMIN_PASSWORD") or self.secrets.get("BOOTSTRAP_ADMIN_PASSWORD")
        if not password:
            raise DemoError("缺少管理员密码：设 DEMO_ADMIN_PASSWORD 或检查 secrets 文件")
        totp_file = Path(self.args.totp_file)
        secret = os.environ.get("DEMO_ADMIN_TOTP_SECRET") or os.environ.get("E2E_ADMIN_TOTP_SECRET")
        if not secret and totp_file.exists():
            secret = totp_file.read_text().strip()
        body = {"email": self.args.admin_email, "password": password}
        if secret:
            body["totp"] = totp(secret)
        status, r = self.admin.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if status == 401 and secret:
            time.sleep(31 - time.time() % 30)
            body["totp"] = totp(secret)
            status, r = self.admin.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if not 200 <= status < 300:
            raise DemoError(f"管理员登录失败：{status} {(r or {}).get('code')}")
        if r and r.get("status") == "MFA_ENROLL_REQUIRED":
            self.admin.post("/api/admin/v1/auth/mfa/enroll", {"enrollToken": r["enrollToken"], "totp": totp(r["totpSecret"])})
            totp_file.parent.mkdir(parents=True, exist_ok=True)
            totp_file.write_text(r["totpSecret"])
            totp_file.chmod(0o600)
            print(f"  管理员首次绑定 TOTP，密钥已保存到 {totp_file}（不入库）")
        self.admin.get("/api/admin/v1/session")

    def preflight(self):
        self.step("环境检查")
        image = subprocess.run(
            ["docker", "inspect", f"{self.project}-web-1", "--format", "{{.Config.Image}}"], capture_output=True, text=True, check=False
        ).stdout.strip()
        print(f"  dev 后端镜像：{image or '（未运行）'}")
        status, _ = self.admin.request("GET", "/api/admin/v1/fulfillment/vouchers/stores", check=False)
        if status == 404:
            raise DemoError(f"dev 尚未部署服务券（核销台接口 404，镜像 {image}）：先部署包含切片 5A 的 main")
        if self.args.keep_risk_counters:
            print("  保留付款风控计数（--keep-risk-counters）")
        else:
            self.clear_risk_counters()

    # ------------------------------------------------ 准备数据

    def setup_catalog(self):
        self.step(f"后台准备（后缀 {self.tag}）：门店、服务券商品（{TOTAL_USES} 次、30 天、过期自动退）、设价")
        a = self.admin
        self.store = a.post(
            "/api/admin/v1/merchant/stores",
            {"name": f"Demo Wash {self.tag}", "address": "500 Broadway", "city": "Oakland", "state": "CA", "zip": "94607",
             "timezone": "America/Los_Angeles"},
        )["id"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo I5 Services {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Demo I5 Car Wash {self.tag}", "taxCode": "txcd_20030000"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demowash {self.tag}"})["id"]
        title = f"Demo {TOTAL_USES}-Wash Pass {self.tag}"
        family = a.post("/api/admin/v1/product-library/families", {"categoryId": leaf, "brandId": brand, "name": title, "variantAttrIds": []})["id"]
        product = a.post(
            "/api/admin/v1/product-library/products",
            {"requestId": f"demo5a-{self.tag}", "familyId": family, "type": "VIRTUAL", "modelNumber": f"DEMO5A-{self.tag}",
             "title": title, "variantAttrs": [], "attrs": [], "mainImage": os.environ.get("DEMO_PRODUCT_IMAGE") or f"{self.buyer_url}/brand/home.webp"},
        )["productId"]
        self.offer = a.post(
            "/api/admin/v1/offers",
            {"sellerSku": f"DEMO5A-{self.tag}", "productId": product, "fulfillmentType": "VOUCHER",
             "fulfillmentConfig": {"totalUses": TOTAL_USES, "validDays": 30, "storeIds": [int(self.store)], "maxUsesPerRedemption": 2,
                                   "refundPolicy": "EXPIRE_AUTO_REFUND"},
             "returnPolicy": {"returnable": False, "returnDays": 0, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
             "publishIntent": True},
        )["offerId"]
        a.post(f"/api/admin/v1/product-reviews/offers/{self.offer}/content-review", {"approve": True})
        a.post(
            "/api/admin/v1/prices/changes",
            {"requestId": str(uuid.uuid4()), "reason": "iteration-5 voucher demo",
             "items": [{"offerId": self.offer, "type": "REGULAR", "amount": {"amount": "40.00", "currency": "USD"}}]},
        )
        self.wait(lambda: a.get(f"/api/admin/v1/offers/{self.offer}")["status"] == "ON_SHELF", 60, "服务券上架")
        print(f"  门店 {self.store}；服务券 {self.offer} $40.00（不限库存）")

    # ------------------------------------------------ 买家

    def new_buyer(self, scenario: str):
        self.buyer = Client(self.buyer_url, "/api/buyer/v1/auth/providers")
        email = f"demo5a.{scenario.lower()}.{self.tag.lower()}@example.test"
        sent = self.buyer.post("/api/buyer/v1/auth/otp/send", {"email": email})
        code = self.wait(lambda: self.otp_code(email), 30, "验证码邮件")
        self.buyer.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code})
        self.address = self.buyer.post(
            "/api/buyer/v1/addresses",
            {"address": {"receiverName": "Demo Buyer", "phone": "+13035550100", "country": "US", "region": "CO", "city": "Denver",
                         "line1": f"{1000 + (int(self.tag, 16) + ord(scenario[0])) % 8000} Glenarm Pl", "postalCode": "80202"},
             "verified": False, "isDefault": True},
        )["id"]
        self.email = email
        print(f"  买家 {email}（验证码从 Mailpit 读取）")

    def mail_subjects(self, email) -> list[str]:
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            return [m["Subject"] for m in json.loads(r.read().decode()).get("messages") or []]

    def otp_code(self, email):
        for s in self.mail_subjects(email):
            hit = re.search(r"(\d{6})", s)
            if hit:
                return hit.group(1)
        return None

    def place_and_pay(self, label: str) -> str:
        b = self.buyer
        page = b.post(
            "/api/buyer/v1/checkout/sessions",
            {"source": "BUY_NOW", "buyNowLines": [{"offerId": self.offer, "quantity": "1"}], "addressId": self.address},
        )
        s = page["components"]["summary"]["data"]
        pay = s["payAmount"]
        print(f"  [{label}] 结算：应付 {pay.get('amount')}（服务券无运费）")
        r = b.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {"expectVersion": page["version"], "submitToken": page["components"]["submitBar"]["data"]["submitToken"],
             "expectedPayAmount": pay, "paymentMethod": {"methodType": "CARD", "confirmationRef": f"ctoken_demo5a_{uuid.uuid4().hex[:12]}"}},
        )
        parent, order = r["parentOrderNo"], r["orderNos"][0]
        pi = self.scalar(
            "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}' ORDER BY t.attempt_no DESC LIMIT 1"
        )
        status, body = self.stripe_webhook(pi, d(pay["amount"]))
        self.check("付款 webhook（自签 payment_intent.succeeded）", "200 PUBLISHED", f"{status} {body.get('status', body)}")
        self.wait(lambda: self.order(order)["status"] == "SHIPPED", 60, "发券后子单进入已交付")
        detail = self.order(order)
        self.check("发券后子单状态与文案", "SHIPPED / Ready to use", f"{detail['status']} / {detail.get('statusText')}")
        self.orders.append(order)
        return order

    def order(self, order) -> dict:
        return self.buyer.get(f"/api/buyer/v1/orders/{order}")

    def stripe_webhook(self, pi: str, amount: Decimal):
        secret = os.environ.get("STRIPE_WEBHOOK_SECRET") or self.secrets.get("STRIPE_WEBHOOK_SECRET")
        if not secret:
            raise DemoError("缺少 STRIPE_WEBHOOK_SECRET（部署脚本首次部署时写入 secrets 文件）")
        cents = int((amount * 100).to_integral_exact())
        payload = json.dumps(
            {"id": f"evt_demo5a_{uuid.uuid4().hex[:16]}", "object": "event", "api_version": "2026-09-30.preview",
             "type": "payment_intent.succeeded", "created": int(time.time()),
             "data": {"object": {"id": pi, "object": "payment_intent", "amount": cents, "amount_received": cents, "currency": "usd",
                                 "status": "succeeded", "latest_charge": f"ch_demo5a_{uuid.uuid4().hex[:12]}", "metadata": {}}}},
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

    def voucher_row(self, voucher_no) -> dict:
        rows = self.sql(
            "SELECT status, used_uses, frozen_uses, refunded_uses, refunded_amount FROM voucher "
            f"WHERE voucher_no = '{self.q(voucher_no)}'"
        )
        if not rows:
            raise DemoError(f"no voucher {voucher_no}")
        r = rows[0]
        return {"status": r[0], "used": int(r[1]), "frozen": int(r[2]), "refunded": int(r[3]), "refundedAmount": d(r[4])}

    def apply_refund(self, order: str, item: str) -> str:
        r = self.buyer.post(
            "/api/buyer/v1/aftersales",
            {"requestId": f"demo5a-{uuid.uuid4().hex[:12]}", "orderNo": order, "type": "REFUND_ONLY_SHIPPED",
             "items": [{"itemId": item}], "reasonCode": "UNUSED_VOUCHER"},
        )
        no = r["aftersaleNo"]
        self.wait(lambda: self.buyer.get(f"/api/buyer/v1/aftersales/{no}")["summary"]["status"] == "REFUNDED", 90, "退款成功")
        return no

    # ------------------------------------------------ 场景

    def scenario_a(self):
        self.scenario = "A"
        self.step("A：下单 → 发券 → 核销 → 退剩余次数")
        self.new_buyer("A")
        order = self.place_and_pay("A")
        self.wait(lambda: any("vouchers for order" in s for s in self.mail_subjects(self.email)), 60, "发券邮件")
        self.check("发券邮件（只带查看链接）", "已发送", "已发送")
        vouchers = self.buyer.get(f"/api/buyer/v1/orders/{order}/vouchers")
        self.check("券张数与剩余次数", f"1 张 / {TOTAL_USES} 次", f"{len(vouchers)} 张 / {vouchers[0]['remainingUses']} 次")
        voucher_no, item = vouchers[0]["voucherNo"], vouchers[0]["itemId"]
        token = self.buyer.post(f"/api/buyer/v1/vouchers/{voucher_no}/redeem-token")
        self.check("动态核销码不含券号明文", True, voucher_no not in token["token"])
        found = self.admin.post("/api/admin/v1/fulfillment/vouchers/lookup", {"storeId": self.store, "redeemToken": token["token"]})
        self.check("核销台扫码查券", f"{voucher_no} 可核销", f"{found['voucherNo']} {'可核销' if found['redeemable'] else '不可核销'}")
        req = f"demo5a-rd-{uuid.uuid4().hex[:10]}"
        first = self.admin.post("/api/admin/v1/fulfillment/vouchers/redeem",
                                {"requestId": req, "voucherNo": voucher_no, "storeId": self.store, "uses": 1})
        again = self.admin.post("/api/admin/v1/fulfillment/vouchers/redeem",
                                {"requestId": req, "voucherNo": voucher_no, "storeId": self.store, "uses": 1})
        self.check("同一 requestId 重复核销只记一次", first["redemptionNo"], again["redemptionNo"])
        extra = self.admin.post("/api/admin/v1/fulfillment/vouchers/redeem",
                                {"requestId": req + "b", "voucherNo": voucher_no, "storeId": self.store, "uses": 1})
        self.admin.post(f"/api/admin/v1/fulfillment/vouchers/redemptions/{extra['redemptionNo']}/reverse")
        v = self.voucher_row(voucher_no)
        self.check("核销 1 次 + 误核销撤销后已用次数", 1, v["used"])
        el = self.buyer.get(f"/api/buyer/v1/aftersales/eligibility?orderNo={order}&itemId={item}")
        line_pay = d(self.scalar(f"SELECT pay_amount FROM order_item WHERE item_id = {int(item)}"))
        expected = line_pay - (line_pay * 1 / TOTAL_USES).quantize(Decimal("0.01"), rounding=ROUND_DOWN)
        self.check("可退次数与金额（行实付 − floor(行实付 × 1 ÷ 4)）", f"{TOTAL_USES - 1} 次 / {expected}",
                   f"{el['virtual']['maxUses']} 次 / {d(el['virtual']['amount']['amount'])}")
        no = self.apply_refund(order, item)
        refund_total = d(self.scalar(f"SELECT refund_total FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'"))
        self.check("退款金额", expected, refund_total)
        v = self.voucher_row(voucher_no)
        self.check("券次数（已用 / 已退 / 冻结）与状态", f"1 / {TOTAL_USES - 1} / 0 USED_UP",
                   f"{v['used']} / {v['refunded']} / {v['frozen']} {v['status']}")
        self.wait(lambda: self.order(order)["status"] == "COMPLETED", 60, "权益到终态后子单完成")
        self.check("子单完成方式", "COMPLETED VIRTUAL_SETTLED",
                   f"{self.order(order)['status']} {self.scalar(f'SELECT complete_type FROM trade_order WHERE order_no = {chr(39)}{self.q(order)}{chr(39)}')}")

    def scenario_b(self):
        self.scenario = "B"
        self.step("B：未核销的券全额退款 → 子单关闭")
        self.new_buyer("B")
        order = self.place_and_pay("B")
        vouchers = self.buyer.get(f"/api/buyer/v1/orders/{order}/vouchers")
        voucher_no, item = vouchers[0]["voucherNo"], vouchers[0]["itemId"]
        paid = d(self.scalar(f"SELECT pay_amount FROM trade_order WHERE order_no = '{self.q(order)}'"))
        self.apply_refund(order, item)
        self.wait(lambda: self.order(order)["status"] == "CLOSED", 60, "子单关闭")
        v = self.voucher_row(voucher_no)
        self.check("券状态与退款金额 = 子单实付", f"REFUNDED {paid}", f"{v['status']} {v['refundedAmount']}")
        refund_status = self.scalar(f"SELECT refund_status FROM trade_order WHERE order_no = '{self.q(order)}'")
        self.check("子单关闭（交付后、获得价值前全额退款）", "CLOSED FULL", f"{self.order(order)['status']} {refund_status}")
        status, r = self.admin.request("POST", "/api/admin/v1/fulfillment/vouchers/redeem",
                                       {"requestId": f"demo5a-rd-{uuid.uuid4().hex[:10]}", "voucherNo": voucher_no, "storeId": self.store,
                                        "uses": 1}, check=False)
        self.check("退款后不能再核销", "FUL_VOUCHER_NOT_REDEEMABLE", (r or {}).get("code"))

    # ------------------------------------------------ 收尾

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
        failed = [c for c in self.checks if not c[4]]
        if aborted:
            print(f"\n结论：演示未完成（已核对 {len(self.checks)} 项，其中 {len(failed)} 项未通过）")
            return 2
        print(f"\n结论：{'全部通过' if not failed else f'{len(failed)} 项未通过'}（共 {len(self.checks)} 项）")
        return 0 if not failed else 1


def main():
    p = argparse.ArgumentParser(description="迭代 5 切片 5A 服务券演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--keep-risk-counters", action="store_true", help="不清理 Redis 付款风控计数键")
    p.add_argument("--only", action="append", choices=["A", "B"], help="只跑指定场景（可重复）")
    # 本地预演（不是 dev）：后端直连（买家与后台同一端口）、独立的 Mailpit、容器名前缀 i5reh
    p.add_argument("--rehearsal-backend", help=argparse.SUPPRESS)
    p.add_argument("--rehearsal-mailpit", help=argparse.SUPPRESS)
    p.add_argument("--rehearsal-project", choices=["i5reh"], help=argparse.SUPPRESS)
    args = p.parse_args()
    rehearsal = [args.rehearsal_backend, args.rehearsal_mailpit, args.rehearsal_project]
    if any(rehearsal):
        if not all(rehearsal):
            p.error("--rehearsal-backend / --rehearsal-mailpit / --rehearsal-project 须同时给出")
        staging_ports = {9000, 9001, 18025}
        for url in rehearsal[:2]:
            parsed = urllib.parse.urlparse(url)
            if parsed.hostname not in ("localhost", "127.0.0.1") or parsed.port in staging_ports or parsed.port in (8000, 8001, 8025):
                p.error(f"预演地址只能是本机且不能是 dev / staging 的端口：{url}")
    only = set(args.only or ["A", "B"])
    demo = Demo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        if "A" in only:
            demo.scenario_a()
        if "B" in only:
            demo.scenario_b()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
