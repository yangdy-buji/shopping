#!/usr/bin/env python3
"""中国站 staging 整链演示（C5-1c1，变更 cn-#50）：手机号验证码买家 → 微信支付（模拟服务扫码付款、加密回调）→ 快递鸟打单、轨迹签收
→ 另一单付款后取消、微信退款（PROCESSING → SUCCESS 回调）→ 支付宝电脑网站支付（模拟服务支付页、异步通知）后取消、支付宝退款（C5-1c2）→ A 单申请个人抬头发票、确认收货后经诺诺开具（C5-1d）。

在 m6 上运行（管理员凭据不离开 m6）：
  ssh m6 'cd ~/shop-deploy/cn-staging && python3 -u scripts/demo/cn-site/payment-chain.py'
其他中国站环境（如阿里云验证机 cn-trial）设 SHOP_DEMO_ENV：ssh cn-trial 'cd ~/shop-deploy/cn-trial && SHOP_DEMO_ENV=cn-trial python3 -u scripts/demo/cn-site/payment-chain.py'
读取 ~/.config/yuanyuan/cn-staging.secrets 的管理员邮箱与密码；首次登录绑定 TOTP，密钥存 ~/.config/yuanyuan/cn-staging.admin-totp（600，不入库）。
geo_region 正式数据待用户同意下载（cn-site 计划 C0-5）；缺区县代码 330106 时脚本补三行样例（浙江省 / 杭州市 / 西湖区，与集成测试同一组），只写这三行。
价内税税率表 tax.cn-inclusive.rates、运费发票税收分类编码 invoice.freight-tax-code 为空时设演示值（正式值待会计确认）。
只对 compose 项目 shop-cn-staging 操作；SQL 只读（geo_region 样例除外）。
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import http.cookiejar
import json
import os
import random
import re
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

# 环境名：compose 项目 shop-<环境>、secrets 文件 <环境>.secrets。只认已知环境（名字会进 docker exec 命令）
KNOWN_ENVS = ("cn-staging", "cn-trial")
_env = os.environ.get("SHOP_DEMO_ENV", "cn-staging")
ENV_NAME = next((n for n in KNOWN_ENVS if n == _env), None)
if ENV_NAME is None:
    sys.exit(f"SHOP_DEMO_ENV 只能是 {', '.join(KNOWN_ENVS)}：{_env!r}")
PROJECT = f"shop-{ENV_NAME}"
CONFIG = Path(os.environ.get("SHOP_SECRETS_DIR", Path.home() / ".config" / "yuanyuan"))
UA = "cn-site-demo/1.0"
ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
TAX_CODE = "1090511010000000000"
DEMO_TAX_RATES = f"{TAX_CODE}=0.13,SHIPPING=0.09"
DEMO_FREIGHT_TAX_CODE = "3040408020000000000"


class DemoError(Exception):
    pass


def totp(secret: str) -> str:
    key = base64.b32decode(secret.upper() + "=" * (-len(secret) % 8))
    h = hmac.new(key, struct.pack(">Q", int(time.time() // 30)), hashlib.sha1).digest()
    o = h[-1] & 0x0F
    return f"{(struct.unpack('>I', h[o:o + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


class Client:
    def __init__(self, base: str, bootstrap: str):
        self.base, self.bootstrap = base.rstrip("/"), bootstrap
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))

    def xsrf(self) -> str:
        for _ in range(2):
            for c in self.jar:
                if c.name == "XSRF-TOKEN":
                    return c.value
            self.request("GET", self.bootstrap, check=False)
        return ""

    def request(self, method, path, body=None, check=True):
        h = {"Content-Type": "application/json", "User-Agent": UA, "Accept-Language": "zh-CN"}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self.xsrf()
        data = None if body is None else json.dumps(body).encode()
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

    def post(self, path, body=None):
        return self.request("POST", path, body)[1]

    def put(self, path, body=None):
        return self.request("PUT", path, body)[1]


def mock(base: str, method: str, path: str, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(base + path, data=data if method != "GET" else None, method=method, headers={"Content-Type": "application/json"})
    if method == "POST" and data is None:
        req.data = b""
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read().decode())


class Demo:
    def __init__(self, args):
        self.args = args
        self.secrets = self.read_kv(CONFIG / f"{ENV_NAME}.secrets")
        self.admin = Client(args.admin, "/api/admin/v1/session")
        self.buyer = Client(args.buyer, "/api/buyer/v1/auth/providers")
        self.tag = uuid.uuid4().hex[:6].upper()
        self.checks: list[tuple[str, str, str, bool]] = []
        self.original_setting = None

    @staticmethod
    def read_kv(path: Path) -> dict:
        out = {}
        if path.exists():
            for line in path.read_text().splitlines():
                if "=" in line and not line.lstrip().startswith("#"):
                    k, v = line.split("=", 1)
                    out[k.strip()] = v.strip()
        return out

    # ------------------------------------------------ 输出与工具

    def step(self, text):
        print(f"\n==> {text}", flush=True)

    def check(self, item, expected, actual, ok=None):
        ok = (str(expected) == str(actual)) if ok is None else ok
        self.checks.append((item, str(expected), str(actual), ok))
        print(f"  [{'OK' if ok else 'FAIL'}] {item}: 期望 {expected}，实际 {actual}", flush=True)

    def wait(self, fn, seconds, what, interval=1.0):
        end = time.time() + seconds
        last = None
        while time.time() < end:
            try:
                last = fn()
                if last:
                    return last
            except DemoError as e:
                last = e
            time.sleep(interval)
        raise DemoError(f"等待超时（{seconds}s）：{what}；最后结果 {str(last)[:200]}")

    @staticmethod
    def q(v) -> str:
        if not ID.fullmatch(str(v)):
            raise DemoError(f"unexpected identifier: {v!r}")
        return str(v)

    def _mysql(self, statement: str) -> str:
        env = {**os.environ, "MYSQL_PWD": self.secrets.get("DB_PASSWORD", "shop")}
        cmd = ["docker", "exec", "-e", "MYSQL_PWD", f"{PROJECT}-mysql-1", "mysql", "--default-character-set=utf8mb4", "-ushop", "-N", "-B", "shop", "-e", statement]
        out = subprocess.run(cmd, capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise DemoError(f"查询 {PROJECT}-mysql-1 失败：{out.stderr.strip()[:200]}")
        return out.stdout

    def sql(self, statement: str) -> list[list[str]]:
        if not re.match(r"^\s*SELECT\s", statement, re.I) or ";" in statement:
            raise DemoError("demo SQL must be a single SELECT")
        text = self._mysql(statement)
        return [line.split("\t") for line in text.rstrip("\n").split("\n") if line.strip()]

    def scalar(self, statement: str) -> str:
        rows = self.sql(statement)
        return rows[0][0] if rows else ""

    # ------------------------------------------------ 准备

    def preflight(self):
        self.step("环境检查")
        for name, base in (("wechatpay-mock", self.args.wechatpay), ("alipay-mock", self.args.alipay), ("nuonuo-mock", self.args.nuonuo), ("kdniao-mock", self.args.kdniao), ("aliyun-sms-mock", self.args.sms)):
            st = mock(base, "GET", "/_mock/health").get("status")
            self.check(f"{name} 健康", "ok / UP", st, str(st).lower() in ("ok", "up"))
        site = json.dumps(self.buyer.get("/api/buyer/v1/site/settings"))
        self.check("站点币种", "CNY", "CNY" if '"CNY"' in site else site[:120])
        if self.scalar("SELECT COUNT(*) FROM geo_region WHERE code = '330106'") != "1":
            self._mysql(
                "INSERT IGNORE INTO geo_region (code, name, level, parent_code, sort_order, enabled, created_at, updated_at) VALUES "
                "('330000', '浙江省', 1, NULL, 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),"
                "('330100', '杭州市', 2, '330000', 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),"
                "('330106', '西湖区', 3, '330100', 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))"
            )
            print("  geo_region 缺 330106：已补浙江省 / 杭州市 / 西湖区三行样例（正式数据待用户同意下载）")

    def admin_login(self):
        email = self.secrets.get("BOOTSTRAP_ADMIN_EMAIL", "admin@example.test")
        password = self.secrets.get("BOOTSTRAP_ADMIN_PASSWORD")
        if not password:
            raise DemoError(f"缺少管理员密码：{CONFIG / (ENV_NAME + '.secrets')}")
        totp_file = CONFIG / f"{ENV_NAME}.admin-totp"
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
            raise DemoError(f"管理员登录失败：{status} {(r or {}).get('code')}")
        if r and r.get("status") == "MFA_ENROLL_REQUIRED":
            self.admin.post("/api/admin/v1/auth/mfa/enroll", {"enrollToken": r["enrollToken"], "totp": totp(r["totpSecret"])})
            totp_file.write_text(r["totpSecret"])
            totp_file.chmod(0o600)
            print(f"  管理员首次绑定 TOTP，密钥已保存到 {totp_file}（不入库）")
        self.admin.get("/api/admin/v1/session")

    def ensure_tax_rates(self):
        """价内税税率表为空时商品不能上架与结算、运费税收分类编码为空时发票缺运费行：staging 补演示值（与集成测试同一组；正式值待会计确认，生产不经本脚本）。"""
        for key, value in (("tax.cn-inclusive.rates", DEMO_TAX_RATES), ("invoice.freight-tax-code", DEMO_FREIGHT_TAX_CODE)):
            item = next(c for c in self.admin.get("/api/admin/v1/system/configs") if c["key"] == key)
            if (item.get("value") or "").strip():
                continue
            self.admin.put(f"/api/admin/v1/system/configs/{key}", {"value": value, "version": item["version"], "reason": f"{ENV_NAME} 演示：待会计确认"})
            print(f"  {key} 为空：已设演示值 {value}（只在 {ENV_NAME}；正式值待会计确认）")

    def setup_catalog(self):
        self.step(f"后台准备（后缀 {self.tag}）：杭州仓（含发货地址）、商品、人民币价格、入库")
        a = self.admin
        self.wh = a.post("/api/admin/v1/inventory/warehouses", {
            "code": f"HZ{self.tag}", "name": f"演示杭州仓 {self.tag}", "type": "SELF_OPERATED", "operatorType": "PLATFORM",
            "line1": "文三路 1 号", "regionCode": "330106", "timezone": "Asia/Shanghai", "cutoffTime": "16:00",
            "handlingDays": 1, "capabilities": [], "priority": 1,
        })["warehouseId"]
        a.put(f"/api/admin/v1/inventory/warehouses/{self.wh}/ship-from", {
            "name": "演示发货人", "company": "演示商贸", "street1": "文三路 1 号", "regionCode": "330106", "phone": "13800138000",
        })
        a.put(f"/api/admin/v1/inventory/warehouses/{self.wh}/province-transit", {"rows": [{"provinceCode": "33", "transitDays": 1}]})
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"演示家居 {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"演示厨具 {self.tag}", "taxCode": TAX_CODE})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"演示品牌 {self.tag}"})["id"]
        self.kettle = self.offer(leaf, brand, "KTL", f"演示电水壶 {self.tag}", 3, "59.00")
        no = a.post("/api/admin/v1/inventory/adjustments", {
            "requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "INBOUND", "supplierName": "演示供应商",
            "lines": [{"offerId": self.kettle, "quantity": "10", "unitCost": "20.00"}],
        })["adjustmentNo"]
        a.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")
        try:
            self.wait(lambda: a.get(f"/api/admin/v1/offers/{self.kettle}")["status"] == "ON_SHELF", 90, "商品上架")
        except DemoError:
            print(f"  上架阻塞：{json.dumps(a.get(f'/api/admin/v1/offers/{self.kettle}').get('blockers'), ensure_ascii=False)}")
            raise
        print(f"  仓库 {self.wh}（杭州西湖区）：电水壶 ¥59.00 × 10")

    def demo_image(self):
        """商品主图：经后台预签名直传对象存储（MinIO），买家站能真实显示（走查 W13）；同一次运行只传一张。"""
        if getattr(self, "_demo_image", None):
            return self._demo_image
        import struct
        import zlib

        def chunk(kind, data):
            return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

        w = h = 400
        rows = b"".join(b"\x00" + bytes((0xE8, 0x6A, 0x2E)) * w for _ in range(h))  # 纯色 400×400，橙色
        png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
               + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))
        t = self.admin.post("/api/admin/v1/product-library/media/uploads",
                            {"fileName": f"cn-demo-{self.tag}.png", "contentType": "image/png", "sizeBytes": len(png)})
        put = urllib.request.Request(t["putUrl"], data=png, method="PUT", headers={"Content-Type": "image/png"})
        with urllib.request.urlopen(put, timeout=30) as resp:
            if resp.status >= 300:
                raise DemoError(f"商品图上传失败：HTTP {resp.status}")
        self._demo_image = t["publicUrl"]
        print(f"  商品主图已传对象存储：{self._demo_image}")
        return self._demo_image

    def offer(self, leaf, brand, sku, title, weight, price):
        a = self.admin
        family = a.post("/api/admin/v1/product-library/families", {"categoryId": leaf, "brandId": brand, "name": title, "variantAttrIds": []})["id"]
        product = a.post("/api/admin/v1/product-library/products", {
            "requestId": f"cn-demo-{self.tag}-{sku}", "familyId": family, "type": "GOODS", "modelNumber": f"CNDEMO-{self.tag}-{sku}",
            "title": title, "variantAttrs": [], "attrs": [], "weightLb": weight, "mainImage": self.demo_image(),
        })["productId"]
        offer = a.post("/api/admin/v1/offers", {
            "sellerSku": f"CNDEMO-{self.tag}-{sku}", "productId": product, "fulfillmentType": "PHYSICAL",
            "returnPolicy": {"returnable": True, "returnDays": 7, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
            "publishIntent": True,
        })["offerId"]
        self.wait(lambda: any(r["offerId"] == offer for r in a.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]), 30, "建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
        a.post("/api/admin/v1/prices/changes", {
            "requestId": str(uuid.uuid4()), "reason": "cn-site demo",
            "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "CNY"}}],
        })
        return offer

    def set_cooling(self, minutes):
        s = self.admin.get("/api/admin/v1/fulfillment/settings")
        if self.original_setting is None:
            self.original_setting = s
        self.admin.put("/api/admin/v1/fulfillment/settings", {
            "autoLabelEnabled": True, "coolingMinutes": minutes, "labelMode": s["labelMode"], "shipTrigger": s["shipTrigger"],
            "showTrackingBeforePickup": s["showTrackingBeforePickup"], "version": s["version"],
        })

    def restore_cooling(self):
        if self.original_setting is None:
            return
        o, s = self.original_setting, self.admin.get("/api/admin/v1/fulfillment/settings")
        self.admin.put("/api/admin/v1/fulfillment/settings", {
            "autoLabelEnabled": o["autoLabelEnabled"], "coolingMinutes": o["coolingMinutes"], "labelMode": o["labelMode"],
            "shipTrigger": o["shipTrigger"], "showTrackingBeforePickup": o["showTrackingBeforePickup"], "version": s["version"],
        })
        print(f"  发货设置已恢复（冷静期 {o['coolingMinutes']} 分钟）")

    # ------------------------------------------------ 买家

    def new_buyer(self):
        self.step("买家：手机号验证码注册（阿里云短信模拟服务），杭州西湖区收货地址")
        phone = f"139{random.randint(0, 99_999_999):08d}"
        sent = self.buyer.post("/api/buyer/v1/auth/register/otp", {"phone": phone})

        def code():
            for m in mock(self.args.sms, "GET", f"/_mock/messages?phone={phone}").get("messages") or []:
                param = m.get("templateParam") or m.get("TemplateParam") or ""
                hit = re.search(r'"code"\s*:\s*"(\d{6})"', param if isinstance(param, str) else json.dumps(param))
                if hit:
                    return hit.group(1)
            return None

        c = self.wait(code, 30, "验证码短信")
        r = self.buyer.post("/api/buyer/v1/auth/register", {"challengeId": sent["challengeId"], "phone": f"+86{phone}", "code": c, "agreementAccepted": True})
        self.check("手机号验证码注册", True, r.get("newlyRegistered"))
        self.buyer.post("/api/buyer/v1/addresses", {
            "address": {"receiverName": "演示买家", "phone": phone, "country": "CN", "line1": "文三路 90 号", "postalCode": "310000",
                        "regionCode": "330106"},
            "verified": False, "isDefault": True,
        })
        self.phone = phone
        print(f"  买家 {phone[:3]}****{phone[-4:]}")

    def submit(self, label: str, method: str = "WECHAT_PAY"):
        b = self.buyer
        b.post("/api/buyer/v1/cart/items", {"offerId": self.kettle, "quantity": "1"})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
        s = page["components"]["summary"]["data"]
        token = page["components"]["submitBar"]["data"]["submitToken"]
        print(f"  [{label}] 结算：商品 {s['itemAmount']['amount']}，运费 {(s.get('freight') or {}).get('amount')}，应付 {s['payAmount']['amount']} {s['payAmount']['currency']}")
        r = b.post(f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit", {
            "expectVersion": page["version"], "submitToken": token, "expectedPayAmount": s["payAmount"],
            "paymentMethod": {"methodType": method},
        })
        if r and "order" in r and "status" in r:  # 异步提交：轮询结果
            r = self.wait(lambda: (lambda x: x.get("order") if x.get("status") not in ("PENDING", "PROCESSING") else None)(
                b.get(f"/api/buyer/v1/checkout/submit-results/{token}")) or r.get("order"), 60, "提交结果")
        action = r.get("nextAction") or {}
        if method == "ALIPAY":
            self.check(f"[{label}] 收银台下发支付宝支付页跳转地址", "REDIRECT_URL", action.get("type"))
            url = urllib.parse.urlsplit(action["value"])
            biz = json.loads(urllib.parse.parse_qs(url.query)["biz_content"][0])
            self.check(f"[{label}] 电脑网站支付", "FAST_INSTANT_TRADE_PAY", biz.get("product_code"))
            return r["parentOrderNo"], r["orderNos"][0], biz["out_trade_no"], s["payAmount"]["amount"], url.query
        self.check(f"[{label}] 收银台下发微信扫码链接", "QR_CODE", action.get("type"))
        txn = action["value"].rsplit("pr=", 1)[-1]
        self.check(f"[{label}] 扫码链接", "weixin://wxpay/bizpayurl", action["value"].split("?")[0])
        return r["parentOrderNo"], r["orderNos"][0], txn, s["payAmount"]["amount"]

    def pay(self, label, parent, order, txn):
        paid = mock(self.args.wechatpay, "POST", f"/_mock/transactions/{txn}/pay")
        self.check(f"[{label}] 支付成功回调（加密、平台签名）送达网关", True, paid["notification"].get("delivered"))
        self.wait(lambda: self.admin.get(f"/api/admin/v1/orders/{order}")["status"] == "WAIT_SHIP", 60, "订单待发货")
        res = self.buyer.get(f"/api/buyer/v1/orders/parents/{parent}/payment-result")
        self.check(f"[{label}] 支付结果页", "SUCCEEDED", res.get("status"))
        self.check(f"[{label}] 支付流水", "SUCCEEDED", self.scalar(f"SELECT status FROM pay_transaction WHERE txn_no = '{self.q(txn)}'"))

    def alipay_pay(self, label, parent, order, txn, query):
        # 支付页地址里是容器内名字 alipay-mock:12123，从 m6 本机经宿主端口打开（与浏览器里换成 Tailscale 名同理）
        with urllib.request.urlopen(f"{self.args.alipay}/gateway.do?{query}", timeout=30) as r:
            self.check(f"[{label}] 打开支付宝支付页（模拟服务验签、建交易）", 200, r.status)
        paid = mock(self.args.alipay, "POST", f"/_mock/trades/{txn}/pay")
        self.check(f"[{label}] 异步通知（RSA2 签名表单）送达网关并应答 success", True, paid["notification"].get("delivered"))
        self.wait(lambda: self.admin.get(f"/api/admin/v1/orders/{order}")["status"] == "WAIT_SHIP", 60, "订单待发货")
        self.check(f"[{label}] 支付结果页", "SUCCEEDED", self.buyer.get(f"/api/buyer/v1/orders/parents/{parent}/payment-result").get("status"))
        self.step(f"{label} 单：付款后买家取消 → 支付宝退款（同步应答 fund_change=Y）")
        self.buyer.post(f"/api/buyer/v1/orders/{order}/cancel", {"reason": "不想要了"})
        self.wait(lambda: self.scalar(f"SELECT status FROM refund_order WHERE txn_no = '{self.q(txn)}' ORDER BY created_at DESC LIMIT 1") == "SUCCEEDED",
                  120, "平台退款单成功")
        self.check(f"[{label}] 平台退款单", "SUCCEEDED", "SUCCEEDED")
        trade = next(t for t in mock(self.args.alipay, "GET", "/_mock/trades")["trades"] if t["out_trade_no"] == txn)
        self.check(f"[{label}] 支付宝交易全额退款后关闭", "TRADE_CLOSED", trade["trade_status"])
        self.wait(lambda: self.admin.get(f"/api/admin/v1/orders/{order}")["status"] == "CLOSED", 60, "订单关闭")
        self.check(f"[{label}] 订单状态（全额退款后关闭）", "CLOSED", "CLOSED")

    def package(self, order):
        for p in self.admin.get(f"/api/admin/v1/fulfillment/orders/{order}/packages"):
            if p.get("direction") == "OUTBOUND" and p.get("trackingNo"):
                return p
        return None

    def ship(self, order):
        self.step("履约：自动打单（快递鸟 1007）→ 扫码出库 → 揽收、签收推送")
        pkg = self.wait(lambda: self.package(order), 5 * 60, "自动打单", interval=10)
        tracking = pkg["trackingNo"]
        self.check("快递鸟顺丰运单号", "SF…", tracking, tracking.startswith("SF"))
        kd = [o for o in mock(self.args.kdniao, "GET", "/_mock/orders").get("orders", []) if o.get("logisticCode") == tracking]
        self.check("快递鸟模拟服务收到电子面单请求", 1, len(kd))
        scan = self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": tracking})
        self.check("扫码出库：包裹全部出库", True, scan.get("allShipped"))
        self.wait(lambda: self.admin.get(f"/api/admin/v1/orders/{order}")["status"] == "SHIPPED", 60, "订单已发货")
        for state in ("1", "3"):
            r = mock(self.args.kdniao, "POST", f"/_mock/tracks/{tracking}/advance?state={state}")
            self.check(f"轨迹推送 state={state} 平台应答 Success", True, (r.get("push") or {}).get("delivered"))
        self.wait(lambda: self.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{self.q(order)}'") == "1", 90, "签收")
        self.check("签收：订单 delivered_at 已记录", "是", "是")
        uploads = mock(self.args.wechatpay, "GET", "/_mock/shipping").get("uploads", [])
        print(f"  小程序发货信息录入：{len(uploads)} 条（网页扫码单不上传，属预期）")

    def cancel_refund(self, parent, order, txn, amount):
        self.step("另一单：付款后买家取消 → 微信退款（先 PROCESSING，约 3 秒后 SUCCESS 回调）")
        self.buyer.post(f"/api/buyer/v1/orders/{order}/cancel", {"reason": "不想要了"})
        refund = self.wait(lambda: next((r for r in mock(self.args.wechatpay, "GET", "/_mock/orders").get("refunds", [])
                                         if r["out_trade_no"] == txn), None), 120, "微信退款请求")
        self.check("退款金额（分）", int(round(float(amount) * 100)), refund["amount"]["refund"])
        self.wait(lambda: any(n["eventType"] == "REFUND.SUCCESS" and n.get("ref") == refund["out_refund_no"] and n.get("delivered")
                              for n in mock(self.args.wechatpay, "GET", "/_mock/notifications")["notifications"]), 60, "退款成功回调")
        self.check("REFUND.SUCCESS 回调送达网关", True, True)
        self.wait(lambda: self.scalar(f"SELECT status FROM refund_order WHERE txn_no = '{self.q(txn)}' ORDER BY created_at DESC LIMIT 1") == "SUCCEEDED",
                  90, "平台退款单成功")
        self.check("平台退款单", "SUCCEEDED", self.scalar(f"SELECT status FROM refund_order WHERE txn_no = '{self.q(txn)}' ORDER BY created_at DESC LIMIT 1"))
        # 已付款未发货取消 = 仅退款全额退完，订单关闭（OrderStatus：WAIT_SHIP → CLOSED）
        self.wait(lambda: self.admin.get(f"/api/admin/v1/orders/{order}")["status"] == "CLOSED", 60, "订单关闭")
        self.check("订单状态（全额退款后关闭）", "CLOSED", self.admin.get(f"/api/admin/v1/orders/{order}")["status"])

    def invoice(self, order):
        self.step("A 单发票：申请个人抬头 → 买家确认收货（订单完成）→ 诺诺开具（模拟服务受理后约 3 秒开具，平台每分钟第 20 秒处理）")
        v = self.buyer.put(f"/api/buyer/v1/invoices/{order}", {"company": False, "special": False, "name": "演示买家", "mobile": self.phone})
        self.check("开票申请登记（订单未完成只登记）", "PENDING", v.get("status"))
        self.buyer.post(f"/api/buyer/v1/orders/{order}/confirm-receipt")
        self.wait(lambda: self.admin.get(f"/api/admin/v1/orders/{order}")["status"] == "COMPLETED", 60, "订单完成")
        inv = self.wait(lambda: (lambda x: x if x.get("status") == "ISSUED" else None)(self.buyer.get(f"/api/buyer/v1/invoices/{order}")),
                        8 * 60, "发票开具", interval=10)
        rec = inv["records"][0]
        self.check("发票已开具：数电发票号码 20 位", 20, len(rec.get("invoiceNo") or ""))
        self.check("发票金额 = 实付（商品 + 运费行）", self.amount_a, rec["amount"]["amount"])
        self.check("版式文件链接", "…/_mock/invoices/<流水号>.pdf", rec.get("pdfUrl"), ".pdf" in (rec.get("pdfUrl") or ""))
        mine = [i for i in mock(self.args.nuonuo, "GET", "/_mock/invoices")["invoices"] if i.get("allElectronicInvoiceNumber") == rec.get("invoiceNo")]
        self.check("诺诺模拟服务有这张发票（已开具）", "2", mine[0]["status"] if mine else "无")

    def bill(self):
        self.step("微信交易账单（北京时间今天，模拟服务生成）")
        today = time.strftime("%Y-%m-%d", time.gmtime(time.time() + 8 * 3600))
        rows = mock(self.args.wechatpay, "GET", "/_mock/orders")
        print(f"  今天模拟服务里的订单 {len(rows['orders'])}、退款 {len(rows['refunds'])}；平台按 bill-ready-hour 次日拉 {today} 的账单对账（本演示不等）")

    def run(self):
        self.preflight()
        self.admin_login()
        self.ensure_tax_rates()
        self.setup_catalog()
        self.set_cooling(1)
        try:
            self.new_buyer()
            self.step("A 单：微信扫码付款")
            pa, oa, ta, self.amount_a, *_ = self.submit("A")
            self.pay("A", pa, oa, ta)
            self.step("B 单：微信扫码付款")
            pb, ob, tb, amount_b, *_ = self.submit("B")
            self.pay("B", pb, ob, tb)
            self.cancel_refund(pb, ob, tb, amount_b)
            self.step("C 单：支付宝电脑网站支付")
            pc, oc, tc, _, query = self.submit("C", "ALIPAY")
            self.alipay_pay("C", pc, oc, tc, query)
            self.ship(oa)
            self.invoice(oa)
            self.bill()
        finally:
            self.restore_cooling()
        failed = [c for c in self.checks if not c[3]]
        print(f"\n结果：{len(self.checks) - len(failed)} / {len(self.checks)} 通过")
        return 1 if failed else 0


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--buyer", default="http://localhost:9010")
    p.add_argument("--admin", default="http://localhost:9011")
    p.add_argument("--wechatpay", default="http://localhost:22120")
    p.add_argument("--kdniao", default="http://localhost:22122")
    p.add_argument("--sms", default="http://localhost:22121")
    p.add_argument("--alipay", default="http://localhost:22123")
    p.add_argument("--nuonuo", default="http://localhost:22124")
    args = p.parse_args()
    try:
        sys.exit(Demo(args).run())
    except DemoError as e:
        print(f"\n[ABORT] {e}", flush=True)
        sys.exit(2)


if __name__ == "__main__":
    main()
