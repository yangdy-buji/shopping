"""发布基线执行器的公共部分：环境、买家、渠道驱动（Stripe 沙盒、PayPal 沙箱、EasyPost 测试模式）、钱货账核对、结果记录。

只用于 dev（compose 项目 shop）。复用 scripts/demo/iteration-3.py 的 Client、管理员登录（口令 + TOTP）、只读 SQL、
建商品 / 入库 / 发货冷静期调整。凭据只从仓库外文件或环境变量读，不打印：
  - 管理员口令：dev.secrets 的 BOOTSTRAP_ADMIN_PASSWORD；TOTP：--totp-file（缺省 ~/.config/yuanyuan/dev-admin-totp）
  - Stripe 沙盒 key：~/.config/yuanyuan/stripe-test.secrets 的 STRIPE_API_KEY（只调测试接口生成 ConfirmationToken、只读查询）
  - PayPal 沙箱应用：dev.secrets 的 PAYPAL_CLIENT_ID / PAYPAL_CLIENT_SECRET（只读查询订单状态）
规格见 docs/uat/baseline/。
"""

from __future__ import annotations

import base64
import importlib.util
import json
import os
import random
import re
import subprocess
import time
import traceback
import urllib.error
import urllib.parse
import urllib.request
import uuid
from decimal import ROUND_DOWN, Decimal
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
_spec = importlib.util.spec_from_file_location("demo_iteration3", REPO / "scripts" / "demo" / "iteration-3.py")
demo3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo3)  # type: ignore[union-attr]

DemoError = demo3.DemoError
Client = demo3.Client
d = demo3.d
CACHE = Path.home() / ".cache" / "shop-baseline"
STRIPE = "https://api.stripe.com"
PAYPAL = "https://api-m.sandbox.paypal.com"

# 真实可投递地址（EasyPost 会校验）。line2 加随机 Suite，避免退款滥用按地址把不同买家合并成同一身份。
SF_ADDRESSES = [
    ("417 Montgomery St", "94104"), ("101 California St", "94111"), ("555 California St", "94104"),
    ("345 Spear St", "94105"), ("50 Fremont St", "94105"), ("600 Montgomery St", "94111"),
    ("1 Embarcadero Ctr", "94111"), ("301 Howard St", "94105"), ("535 Mission St", "94105"),
    ("425 Market St", "94105"), ("150 California St", "94111"), ("1 Market St", "94105"),
]
OR_ADDRESS = {"line1": "1120 SW 5th Ave", "city": "Portland", "region": "OR", "postalCode": "97204"}
WAREHOUSE = {"line1": "388 Townsend St", "city": "San Francisco", "state": "CA", "postalCode": "94107"}


class Skip(Exception):
    """场景跳过（写原因）：前置条件不满足或待账号。"""


def read_kv(path: Path, prefix: str = "") -> dict:
    out = {}
    if path.exists():
        for line in path.read_text().splitlines():
            if "=" in line and not line.lstrip().startswith("#") and line.startswith(prefix):
                k, v = line.split("=", 1)
                out[k.strip()] = v.strip()
    return out


class Baseline(demo3.Demo):
    """基线上下文：所有场景共享一套测试商品与仓库，每个场景记自己的核对项。"""

    def __init__(self, args):
        super().__init__(args)
        self.results: dict[str, dict] = {}
        self.stripe_key = read_kv(Path.home() / ".config/yuanyuan/stripe-test.secrets").get("STRIPE_API_KEY") \
            or self.secrets.get("STRIPE_API_KEY", "")
        self.paypal = {k: v for k, v in self.secrets.items() if k.startswith("PAYPAL_")}
        self.offers: list[str] = []
        self.buyers: dict[str, dict] = {}
        self.mail_to: list[str] = []
        self.addr_i = random.randrange(len(SF_ADDRESSES))
        self.restore: list = []          # (说明, 回调)：收尾时逆序执行
        self.ctx: dict = {}              # 场景之间共享的单号（如 R01 复用 L03 的已签收订单）

    # ------------------------------------------------ 输出与结果

    def begin(self, sid: str, title: str):
        self.scenario = sid
        self.step(f"{sid} {title}")

    def ok(self, item: str, cond: bool, actual="", expected="是"):
        self.check(item, expected, actual if actual != "" else ("是" if cond else "否"), bool(cond))
        return bool(cond)

    # ------------------------------------------------ 环境

    def sha(self) -> str:
        image = subprocess.run(["docker", "inspect", "shop-web-1", "--format", "{{.Config.Image}}"],
                               capture_output=True, text=True, check=False).stdout.strip()
        return image.split(":")[-1] if ":" in image else image

    def preflight(self):
        self.step("环境检查")
        if Path("/tmp/shop-spi-gate.lock").exists():
            raise DemoError("有部署正在进行（/tmp/shop-spi-gate.lock），等它结束再跑")
        print(f"  dev 后端镜像 {self.sha()}")
        if not self.stripe_key.startswith("sk_test_"):
            raise DemoError("缺少 Stripe 沙盒 key（~/.config/yuanyuan/stripe-test.secrets）")
        acct = self.stripe("GET", "/v1/account")
        print(f"  Stripe 账户 {acct.get('id', '')[:10]}…（沙盒）")
        listen = subprocess.run(["launchctl", "list"], capture_output=True, text=True).stdout
        if "com.yuanyuan.stripe-listen" not in listen:
            raise DemoError("Stripe 转发 com.yuanyuan.stripe-listen 没在跑")
        tunnels = subprocess.run(["docker", "ps", "--format", "{{.Names}}"], capture_output=True, text=True).stdout
        if "shop-dev-hooks-tunnel" not in tunnels:
            print("  警告：hooks-dev 隧道没在跑，PayPal / EasyPost webhook 收不到")

    # ------------------------------------------------ 运行参数（改了就登记恢复）

    def config_set(self, key: str, value: str, reason: str):
        cur = next((c for c in self.admin.get("/api/admin/v1/system/configs") if c.get("key") == key), None)
        if cur is None:
            raise DemoError(f"config {key} not found")
        if cur.get("value") == value:
            return
        self.admin.put(f"/api/admin/v1/system/configs/{key}", {"value": value, "version": cur.get("version"), "reason": reason})
        old = cur.get("value")
        print(f"  运行参数 {key}: {old} → {value}")

        def back(key=key, old=old):
            c = next(c for c in self.admin.get("/api/admin/v1/system/configs") if c.get("key") == key)
            self.admin.put(f"/api/admin/v1/system/configs/{key}", {"value": old, "version": c.get("version"), "reason": "baseline restore"})
            print(f"  运行参数 {key} 已恢复为 {old}")
        self.restore.append((f"config {key}", back))

    def run_restore(self):
        while self.restore:
            what, fn = self.restore.pop()
            try:
                fn()
            except Exception as e:  # noqa: BLE001
                print(f"  恢复失败 {what}: {e}")

    # ------------------------------------------------ 商品

    def setup_catalog(self):
        self.step(f"后台准备（后缀 {self.tag}）：旧金山仓库、类目、4 个测试商品")
        a = self.admin
        self.zip = WAREHOUSE["postalCode"]
        self.wh = a.post("/api/admin/v1/inventory/warehouses", {
            "code": f"BL{self.tag}", "name": f"Baseline SF {self.tag}", "type": "SELF_OPERATED", "operatorType": "PLATFORM",
            **WAREHOUSE, "timezone": "America/Los_Angeles", "cutoffTime": "14:00", "handlingDays": 1, "capabilities": [], "priority": 1,
        })["warehouseId"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Baseline {self.tag}"})["id"]
        self.leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Baseline Leaf {self.tag}", "taxCode": "txcd_99999999"})["id"]
        self.brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Baseline {self.tag}"})["id"]
        # A $30、B $20：普通；C $90：满 $75 免运费；Z $12：库存少，用于超卖与缺货
        self.a = self.offer(self.leaf, self.brand, "A", f"Baseline Mug A {self.tag}", 1, "30.00")
        self.b = self.offer(self.leaf, self.brand, "B", f"Baseline Cup B {self.tag}", 1, "20.00")
        self.c = self.offer(self.leaf, self.brand, "C", f"Baseline Kettle C {self.tag}", 2, "90.00")
        self.z = self.offer(self.leaf, self.brand, "Z", f"Baseline Limited Z {self.tag}", 1, "12.00")
        for o, qty in ((self.a, 40), (self.b, 40), (self.c, 20), (self.z, 3)):
            self.inbound(o, qty)
        for o in (self.a, self.b, self.c, self.z):
            self.wait(lambda o=o: a.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", 90, f"{o} 上架")
        self.offers = [self.a, self.b, self.c, self.z]
        self.kettle, self.filter = self.a, self.b
        print(f"  仓库 {self.wh}（SF 94107）：A {self.a} $30×40、B {self.b} $20×40、C {self.c} $90×20、Z {self.z} $12×3")

    def offer(self, leaf, brand, sku, title, weight, price):
        # 同 iteration-3，只改 requestId / SKU 前缀
        a = self.admin
        family = a.post("/api/admin/v1/product-library/families", {"categoryId": leaf, "brandId": brand, "name": title, "variantAttrIds": []})["id"]
        product = a.post("/api/admin/v1/product-library/products", {
            "requestId": f"bl-{self.tag}-{sku}", "familyId": family, "type": "GOODS", "modelNumber": f"BL-{self.tag}-{sku}",
            "title": title, "variantAttrs": [], "attrs": [], "weightLb": weight, "mainImage": "https://img.example.invalid/demo.png"})["productId"]
        offer = a.post("/api/admin/v1/offers", {
            "sellerSku": f"BL-{self.tag}-{sku}", "productId": product, "fulfillmentType": "PHYSICAL",
            "returnPolicy": {"returnable": True, "returnDays": 30, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
            "publishIntent": True})["offerId"]
        self.wait(lambda: any(r["offerId"] == offer for r in a.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]),
                  30, f"offer {offer} 建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
        a.post("/api/admin/v1/prices/changes", {"requestId": str(uuid.uuid4()), "reason": "baseline",
               "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "USD"}}]})
        if not hasattr(self, "families"):
            self.families = {}
        self.families[offer] = family
        return offer

    def cleanup(self):
        self.step("收尾：取消未发货的测试订单、下架本轮测试商品、恢复参数")
        for o in sorted(set(self.orders)):
            try:
                if self.trade_row(o)["status"] in ("WAIT_SHIP",):
                    st, _ = self.admin.request("POST", f"/api/admin/v1/orders/{o}/cancel", {"reason": "OUT_OF_STOCK"}, check=False)
                    print(f"  取消未发货订单 {o}：{st}")
            except Exception as e:  # noqa: BLE001
                print(f"  取消 {o} 失败：{e}")
        if self.offers:
            st, _ = self.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": self.offers}, check=False)
            print(f"  {len(self.offers)} 个商品下架：{st}")
        self.restore_cooling()
        self.run_restore()

    # ------------------------------------------------ 买家

    def next_address(self, state="CA"):
        if state == "OR":
            a = dict(OR_ADDRESS)
        else:
            line1, zip_ = SF_ADDRESSES[self.addr_i % len(SF_ADDRESSES)]
            self.addr_i += 1
            a = {"line1": line1, "city": "San Francisco", "region": "CA", "postalCode": zip_}
        return {"receiverName": "Baseline Buyer", "phone": "+14155550100", "country": "US",
                "line2": f"Ste {random.randint(100, 9899)}", **a}

    def new_buyer(self, key: str, address: bool = True, state: str = "CA") -> Client:
        """新注册买家（OTP 从 Mailpit 取）；同一 IP 每小时 20 次，429 时按 retryAfterSeconds 等。"""
        c = self.buyer_probe()
        email = f"bl.{key.lower()}.{self.tag.lower()}@example.test"
        for attempt in range(6):
            st, sent = c.request("POST", "/api/buyer/v1/auth/otp/send", {"email": email}, check=False)
            if st == 429:
                wait = int(((sent or {}).get("details") or {}).get("retryAfterSeconds") or (sent or {}).get("retryAfterSeconds") or 120)
                print(f"  发码限频（429），{wait} 秒后重试")
                time.sleep(min(wait + 5, 900))
                continue
            if st >= 400:
                raise DemoError(f"发验证码失败 {st} {sent}")
            break
        code = self.wait(lambda: self.otp_code(email), 60, "验证码邮件")
        c.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code})
        info = {"email": email, "client": c}
        if address:
            addr = self.next_address(state)
            r = c.post("/api/buyer/v1/addresses", {"address": addr, "verified": False, "isDefault": True})
            info["address"] = addr
            info["addressId"] = (r or {}).get("addressId") or (r or {}).get("id")
        self.buyers[key] = info
        self.mail_to.append(email)
        self.buyer = c
        print(f"  买家 {email}" + (f"（{info['address']['line1']}, {info['address']['region']}）" if address else ""))
        return c

    def use(self, key: str) -> Client:
        self.buyer = self.buyers[key]["client"]
        return self.buyer

    # ------------------------------------------------ 结算

    def clear_cart(self, c: Client | None = None):
        c = c or self.buyer
        cart = c.get("/api/buyer/v1/cart")
        keys = [x["data"].get("lineKey") or x["data"].get("cartItemId") for x in (cart.get("components") or {}).values() if x.get("type") == "line"]
        if keys:
            st, body = c.request("POST", "/api/buyer/v1/cart/actions", {"actions": [{"type": "REMOVE", "lineKeys": keys}]}, check=False)
            if st >= 400:
                raise DemoError(f"清空购物车失败：{st} {json.dumps(body)[:160]}")

    def checkout(self, lines: dict[str, int], c: Client | None = None) -> dict:
        c = c or self.buyer
        self.clear_cart(c)
        for offer, qty in lines.items():
            c.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": str(qty)})
        cart = c.get("/api/buyer/v1/cart")
        ids = [x["data"]["cartItemId"] for x in cart["components"].values() if x.get("type") == "line"]
        return c.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})

    @staticmethod
    def summary(page) -> dict:
        s = page["components"]["summary"]["data"]
        return {k: d((s.get(k) or {}).get("amount", "0")) for k in
                ("itemAmount", "orderPromo", "coupon", "freight", "shippingDiscount", "tax", "regulatoryFee", "payAmount")}

    def submit_card(self, page, pm="pm_card_visa", c: Client | None = None, token=None):
        c = c or self.buyer
        s = page["components"]["summary"]["data"]
        st, body = c.request("POST", f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit", {
            "expectVersion": page["version"], "submitToken": token or page["components"]["submitBar"]["data"]["submitToken"],
            "expectedPayAmount": s["payAmount"],
            "paymentMethod": {"methodType": "CARD", "confirmationRef": self.ctoken(pm)}}, check=False)
        return st, body or {}

    def paid_order(self, lines: dict[str, int], pm="pm_card_visa", c: Client | None = None) -> tuple[str, str]:
        """卡付款下单，等到待发货；返回 (父单号, 子单号)。"""
        page = self.checkout(lines, c)
        st, body = self.submit_card(page, pm, c)
        if st >= 300 or not body.get("parentOrderNo"):
            raise DemoError(f"下单失败 {st} {json.dumps(body)[:300]}")
        parent = body["parentOrderNo"]
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 120, f"{parent} 已支付（webhook）", interval=2)
        order = self.orders_of(parent)[0]
        self.wait(lambda: self.trade_row(order)["status"] == "WAIT_SHIP", 60, "待发货")
        self.orders.append(order)
        return parent, order

    # ------------------------------------------------ Stripe 沙盒

    def stripe(self, method: str, path: str, form: dict | None = None):
        data = urllib.parse.urlencode(form or {}, doseq=True).encode() if method == "POST" else None
        url = STRIPE + path + ("" if method == "POST" or not form else "?" + urllib.parse.urlencode(form, doseq=True))
        req = urllib.request.Request(url, data=data, method=method,
                                     headers={"Authorization": "Basic " + base64.b64encode((self.stripe_key + ":").encode()).decode()})
        try:
            with urllib.request.urlopen(req, timeout=40) as r:
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            return {"error": json.loads(e.read() or b"{}").get("error", {}), "httpStatus": e.code}

    def ctoken(self, pm="pm_card_visa", setup_future_usage: str | None = None) -> str:
        """测试接口生成 ConfirmationToken；勾选保存卡时须带与 PaymentIntent 相同的 setup_future_usage（前端 Elements 同样设置）。"""
        form = {"payment_method": pm}
        if setup_future_usage:
            form["setup_future_usage"] = setup_future_usage
        r = self.stripe("POST", "/v1/test_helpers/confirmation_tokens", form)
        if "id" not in r:
            raise DemoError(f"生成 ConfirmationToken 失败：{r.get('error', {}).get('message')}")
        return r["id"]

    def pi_of(self, parent, status="SUCCEEDED") -> str:
        return self.scalar(
            "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}' AND t.status = '{status}' ORDER BY t.attempt_no DESC LIMIT 1")

    # ------------------------------------------------ PayPal 沙箱

    def paypal_token(self) -> str:
        auth = base64.b64encode(f"{self.paypal['PAYPAL_CLIENT_ID']}:{self.paypal['PAYPAL_CLIENT_SECRET']}".encode()).decode()
        req = urllib.request.Request(f"{PAYPAL}/v1/oauth2/token", data=b"grant_type=client_credentials", method="POST",
                                     headers={"Authorization": "Basic " + auth, "Content-Type": "application/x-www-form-urlencoded"})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())["access_token"]

    def paypal_get(self, path):
        req = urllib.request.Request(PAYPAL + path, headers={"Authorization": f"Bearer {self.paypal_token()}"})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())

    def paypal_approve(self, order_id: str):
        """沙箱买家批准：Playwright 用持久化登录态打开批准页并点批准（paypal_approve.mjs）。
        登录态失效时脚本用 PAYPAL_SANDBOX_BUYER_PASSWORD（只经环境变量）登录；没有就等人工在弹出的浏览器里登录批准。"""
        if self.paypal_get(f"/v2/checkout/orders/{order_id}").get("status") == "APPROVED":
            return
        url = f"https://www.sandbox.paypal.com/checkoutnow?token={order_id}"
        cmd = ["node", str(REPO / "scripts" / "baseline" / "paypal_approve.mjs"), url]
        print(f"  PayPal 沙箱批准：{order_id}")
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=1000, check=False)
        tail = (out.stdout + out.stderr).strip().splitlines()[-3:]
        print("  " + " | ".join(tail))
        if any("NEED_LOGIN" in x for x in tail) and self.paypal_get(f"/v2/checkout/orders/{order_id}").get("status") != "APPROVED":
            raise Skip("待账号：PayPal 沙箱买家未登录（登录不保留，每轮由协调人带 BL_HEADED=1 在弹出的浏览器里登录，或自设 PAYPAL_SANDBOX_BUYER_PASSWORD 后重跑）")
        self.wait(lambda: self.paypal_get(f"/v2/checkout/orders/{order_id}").get("status") == "APPROVED", 60, "PayPal 订单 APPROVED", interval=3)

    def submit_paypal(self, page, c: Client | None = None):
        c = c or self.buyer
        token = page["components"]["submitBar"]["data"]["submitToken"]
        pay = page["components"]["summary"]["data"]["payAmount"]
        po = c.post(f"/api/buyer/v1/checkout/sessions/{page['sid']}/paypal-order", {"submitToken": token})["orderId"]
        self.paypal_approve(po)
        st, body = c.request("POST", f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit", {
            "expectVersion": page["version"], "submitToken": token, "expectedPayAmount": pay,
            "paymentMethod": {"methodType": "PAYPAL", "confirmationRef": po}}, check=False)
        return st, body or {}, po

    # ------------------------------------------------ 查询（同 payment_flows.py）

    def pay_row(self, parent):
        rows = self.sql(f"SELECT status, paid_amount, refunded_amount FROM pay_order WHERE parent_order_no = '{self.q(parent)}'")
        return {"status": rows[0][0], "paid": d(rows[0][1] or 0), "refunded": d(rows[0][2] or 0)} if rows else None

    def txn_count(self, parent, status="SUCCEEDED"):
        return int(self.scalar("SELECT COUNT(*) FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
                               f"WHERE o.parent_order_no = '{self.q(parent)}' AND t.status = '{status}'"))

    def orders_of(self, parent):
        return [r[0] for r in self.sql(f"SELECT order_no FROM trade_order WHERE parent_order_no = '{self.q(parent)}'")]

    def refunds_of(self, parent):
        return [(r[0], r[1], d(r[2])) for r in self.sql(
            "SELECT r.refund_no, r.status, r.amount FROM refund_order r JOIN pay_order o ON o.pay_no = r.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}' ORDER BY r.id")]

    def parent_of(self, order):
        return self.scalar(f"SELECT parent_order_no FROM trade_order WHERE order_no = '{self.q(order)}'")

    def balanced(self, biz_no, biz_type, label):
        j = self.journals(biz_no, biz_type)
        dr, cr = self.total(j, "D"), self.total(j, "C")
        return self.ok(f"{label}凭证借贷平衡（{biz_type} {len(j)} 张，借 {dr} 贷 {cr}）", bool(j) and dr == cr, f"{len(j)} 张 {dr}/{cr}", "有凭证且平衡")

    def mail_subjects(self, email):
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}&limit=100", timeout=10) as r:
            return [m["Subject"] for m in json.loads(r.read().decode()).get("messages") or []]

    def pkg_row(self, pkg_no):
        r = self.sql("SELECT provider, carrier_code, IFNULL(provider_shipment_id,''), IFNULL(label_url,''), IFNULL(postage_cost,0), status, "
                     f"IFNULL(void_status,''), IFNULL(track_status,'') FROM package WHERE package_no = '{self.q(pkg_no)}'")
        if not r:
            return None
        k = ("provider", "carrier", "shipment", "label", "postage", "status", "void", "track")
        return dict(zip(k, r[0]))

    def ship(self, order) -> dict:
        """等自动打单 → 扫码出库；返回出库包裹。"""
        pkg = self.wait_label(order)
        scan = self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": pkg["trackingNo"]})
        self.wait(lambda: self.trade_row(order)["status"] == "SHIPPED", 60, "已发货")
        pkg["scan"] = scan
        return pkg

    def wait_delivered(self, order, pkg_no, seconds=1200):
        self.wait(lambda: self.scalar(f"SELECT track_status FROM package WHERE package_no = '{self.q(pkg_no)}'") == "DELIVERED",
                  seconds, "EasyPost 轨迹推进到签收", interval=15)
        self.wait(lambda: self.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{self.q(order)}'") == "1",
                  120, "订单签收")

    def item_of(self, order, offer):
        return self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND offer_id = {int(offer)}")

    def as_full(self, no):
        r = self.sql(f"SELECT status, sub_node, IFNULL(case_no,''), refund_total, IFNULL(refund_no,''), IFNULL(refund_status,'') "
                     f"FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")[0]
        return {"status": r[0], "subNode": r[1], "caseNo": r[2], "refundTotal": d(r[3]), "refundNo": r[4], "refundStatus": r[5]}


def run_scenario(ctx: Baseline, sid: str, fn) -> dict:
    """执行一个场景：异常记失败（带原因），Skip 记跳过。结果 = 通过 / 不通过 / 跳过。"""
    before = len(ctx.checks)
    started = time.time()
    status, note = "通过", ""
    ctx.scenario = sid
    try:
        fn()
    except Skip as e:
        status, note = ("待账号" if str(e).startswith("待账号") else "跳过"), str(e)
        print(f"  [SKIP] {e}")
    except Exception as e:  # noqa: BLE001
        status, note = "不通过", f"{type(e).__name__}: {e}"[:400]
        print(f"  [ERROR] {note}")
        traceback.print_exc()
    mine = ctx.checks[before:]
    if status == "通过" and any(not c[4] for c in mine):
        status = "不通过"
        note = "; ".join(f"{c[1]}（期望 {c[2]}，实际 {c[3]}）" for c in mine if not c[4])[:400]
    res = {"id": sid, "status": status, "note": note, "checks": len(mine),
           "failed": sum(1 for c in mine if not c[4]), "seconds": int(time.time() - started)}
    ctx.results[sid] = res
    print(f"  ==> {sid} {status}（{res['checks']} 项，{res['seconds']} 秒）{(' ' + note) if note else ''}", flush=True)
    return res
