#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""通知模板真实链路核对（功能验证 D，变更 iteration-5 #396；只用于 dev，经网关的真实接口）。

在 dev 上触发真实业务事件（easypost-mock、自签 Stripe webhook、后台操作），到 Mailpit 逐封核对：
收件人、主题、正文占位符全部渲染（主题 / 文本 / HTML 都没有 {{）、没有明文敏感信息（姓名、电话、街道、完整邮编、卡号、收件邮箱）、
营销类（notification_template.category = MARKETING）有 List-Unsubscribe 与 List-Unsubscribe-Post 头和实体地址，交易类不带退订头。

覆盖：ORDER_ADDRESS_CHANGED、ORDER_CANCELED、LOGISTICS_ISSUE、RETURN_APPROVED、REFUND_ISSUED、PROMOTION_ALERT、
COMPENSATION_COUPON_ISSUED、COMPENSATION_APPROVED、COUPON_REFUND_REISSUED、BACK_IN_STOCK；PAYMENT_ACTION_REQUIRED 在接真实 Stripe 测试环境时走自签 webhook，stripe-mock 下跳过。

dev 上不能真实触发（要快进 120 小时或承诺送达时间，dev 数据库只读）的由集成测试走“事件 → 真实 SMTP → Mailpit”：
app 的 NotificationMailpitIntegrationTest（TRACKING_NOT_ACTIVATED、PACKAGE_LOST_CHOICE、PAYMENT_ACTION_REQUIRED）。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-6/mail-templates.py
    scripts/demo/iteration-6/mail-templates.py --only cancel --only promo

发货设置冷静期临时调为 1 分钟，结束恢复（同 iteration-3.py --fast-label）。付款与 OTP 的测试累积计数只删 pay:fail / pay:block / risk:v:SEND_OTP|SIGN_UP:IP|DEVICE。
凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、DB_PASSWORD、STRIPE_WEBHOOK_SECRET），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import importlib.util
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
OPS_EMAIL = "ops@dev.yuanyuan.test"  # deploy/env/dev.env
ALL = ["address", "cancel", "logistics", "promo", "compensation", "payment", "stock"]


class MailDemo(it3.Demo):
    # ------------------------------------------------ Mailpit

    def _get(self, path: str):
        with urllib.request.urlopen(f"{self.mailpit}{path}", timeout=10) as r:
            return r.read().decode()

    def search(self, to: str, subject: str) -> list[dict]:
        q = urllib.parse.quote(f'to:"{to}" subject:"{subject}"')
        return json.loads(self._get(f"/api/v1/search?query={q}")).get("messages") or []

    def verify(self, template: str, to: str, subject: str, must: list[str], pii: list[str] | None = None, timeout: int = 90, count: int | None = 1):
        """等到这封邮件并逐项核对；缺邮件记失败不中止，后面的模板继续。"""
        self.scenario = template
        try:
            hits = self.wait(lambda: self.search(to, subject), timeout, f"{template} 邮件")
        except DemoError as e:
            self.check("收到邮件", f"to {to}，主题含 {subject}", str(e)[:120], False)
            return None
        self.check("收件人与主题", f"{to} / 含“{subject}”", f"{hits[0]['To'][0]['Address']} / {hits[0]['Subject']}",
                   hits[0]["To"][0]["Address"] == to and subject in hits[0]["Subject"])
        if count is not None:
            self.check("只发一封（重投不重发）", count, len(hits))
        msg = json.loads(self._get(f"/api/v1/message/{hits[0]['ID']}"))
        headers = json.loads(self._get(f"/api/v1/message/{hits[0]['ID']}/headers"))
        text, html, subj = msg.get("Text") or "", msg.get("HTML") or "", msg.get("Subject") or ""
        self.check("占位符全部渲染", "主题 / 文本 / HTML 无 {{", "无" if "{{" not in subj + text + html else "有 {{", "{{" not in subj + text + html)
        self.check("没有空值字样", "无 null / undefined", "无" if not re.search(r"\b(null|undefined|None)\b", subj + text) else "有",
                   not re.search(r"\b(null|undefined|None)\b", subj + text))
        missing = [m for m in must if m not in subj + text]
        self.check("正文要点", "全部出现", "全部出现" if not missing else f"缺 {missing}", not missing)
        blob = subj + text + html
        leaks = [p for p in [*self.base_pii(to), *(pii or [])] if p and p in blob]
        self.check("无明文敏感信息", "姓名 / 电话 / 街道 / 完整邮编 / 收件邮箱都不出现", "无" if not leaks else f"泄露 {leaks}", not leaks)
        category = self.scalar(
            f"SELECT category FROM notification_template WHERE template_code = '{self.q(template)}' AND channel = 'EMAIL' AND status = 'ACTIVE' LIMIT 1"
        )
        has_unsub = "List-Unsubscribe" in headers and "List-Unsubscribe-Post" in headers
        if category == "MARKETING":
            self.check("营销类：一键退订头", True, has_unsub)
            self.check("营销类：退订链接与实体地址", "有", "有" if "/unsubscribe?token=" in text and re.search(r"\b[A-Z]{2} \d{5}\b", text) else "无",
                       "/unsubscribe?token=" in text and bool(re.search(r"\b[A-Z]{2} \d{5}\b", text)))
        else:
            self.check(f"{category}：不带退订头", False, has_unsub)
        return msg

    def base_pii(self, to: str) -> list[str]:
        if to == OPS_EMAIL:
            return []
        return [to, "Demo Buyer", "+13035550100", "3035550100", "Glenarm", "4242424242424242"]

    # ------------------------------------------------ 准备

    def preflight(self):
        self.step("环境检查（清理测试累积的付款与 OTP 频控计数键）")
        self._guard()
        removed = 0
        for pattern in ("pay:fail:*", "pay:block:*", "risk:v:SEND_OTP:IP:*", "risk:v:SEND_OTP:DEVICE:*", "risk:v:SIGN_UP:IP:*", "risk:v:SIGN_UP:DEVICE:*"):
            keys = subprocess.run(["docker", "exec", f"{self.project}-redis-1", "redis-cli", "--scan", "--pattern", pattern],
                                  capture_output=True, text=True, check=True).stdout.split()
            for i in range(0, len(keys), 100):
                subprocess.run(["docker", "exec", f"{self.project}-redis-1", "redis-cli", "DEL", *keys[i:i + 100]], capture_output=True, check=True)
            removed += len(keys)
        print(f"  已删除计数键 {removed} 个")

    def buyer_id(self) -> str:
        return self.buyer.get("/api/buyer/v1/auth/session")["userId"]

    def email_of(self, scenario: str) -> str:
        return f"demo3.{scenario.lower()}.{self.tag.lower()}@example.test"

    def session_and_submit(self, lines: dict[str, int]) -> tuple[str, str, str]:
        b = self.buyer
        for offer, qty in lines.items():
            b.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": str(qty)})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
        pay = page["components"]["summary"]["data"]["payAmount"]
        r = b.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {"expectVersion": page["version"], "submitToken": page["components"]["submitBar"]["data"]["submitToken"], "expectedPayAmount": pay,
             "paymentMethod": {"methodType": "CARD", "confirmationRef": f"ctoken_mail_{uuid.uuid4().hex[:12]}"}},
        )
        return r["parentOrderNo"], r["orderNos"][0], pay["amount"]

    def ship(self, order: str) -> str:
        pkg = self.wait_label(order)
        self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": pkg["trackingNo"]})
        self.wait(lambda: self.order(order)["status"] == "SHIPPED", 60, "订单变为已发货")
        return pkg["trackingNo"]

    def deliver(self, order: str, tracking: str):
        self.advance(tracking, "in_transit")
        self.advance(tracking, "delivered")
        self.wait(lambda: self.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{self.q(order)}'") == "1", 60, "签收")

    # ------------------------------------------------ 场景

    def scenario_address(self) -> tuple[str, str]:
        self.step("改收货地址（冷静期内）→ ORDER_ADDRESS_CHANGED")
        self.new_buyer("Addr")
        email = self.email_of("Addr")
        order = self.place_and_pay({self.kettle: 1}, "地址")
        parent = self.scalar(f"SELECT parent_order_no FROM trade_order WHERE order_no = '{self.q(order)}'")
        addr = self.buyer.post(
            "/api/buyer/v1/addresses",
            {"address": {"receiverName": "Demo Buyer", "phone": "+13035550100", "country": "US", "region": "CO", "city": "Boulder",
                         "line1": f"{1000 + int(self.tag, 16) % 8000} Glenarm Ave", "postalCode": "80301"},
             "verified": False, "isDefault": False},
        )
        preview = self.buyer.get(f"/api/buyer/v1/orders/parents/{parent}/address-change/preview?addressId={addr.get('addressId') or addr.get('id')}")
        self.check("改地址试算", True, preview.get("modifiable"), bool(preview.get("modifiable")))
        self.buyer.post(
            f"/api/buyer/v1/orders/parents/{parent}/address-change",
            {"addressId": addr.get("addressId") or addr.get("id"), "expectedVersion": preview["addressVersion"]},
        )
        self.verify("ORDER_ADDRESS_CHANGED", email, "address", ["CO", "803"], pii=["80301", "Boulder"])
        return email, order

    def scenario_cancel(self, email: str | None, order: str | None):
        self.step("冷静期取消 → ORDER_CANCELED")
        if not order:
            self.new_buyer("Cancel")
            email = self.email_of("Cancel")
            order = self.place_and_pay({self.kettle: 1}, "取消")
        self.buyer.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"})
        self.verify("ORDER_CANCELED", email, f"Your order {order} was canceled", [order, "refunded", "$"])

    def scenario_logistics(self):
        self.step("物流异常 → LOGISTICS_ISSUE；签收 → 退货批准 RETURN_APPROVED；首扫退款 REFUND_ISSUED")
        self.new_buyer("Log")
        email = self.email_of("Log")
        order = self.place_and_pay({self.filter: 1}, "物流")
        tracking = self.ship(order)
        self.check("异常轨迹 webhook", 200, self.advance(tracking, "failure"))
        self.verify("LOGISTICS_ISSUE", email, f"A delivery problem with order {order}", [order, f"/orders/{order}"])
        self.advance(tracking, "failure")  # 同一包裹再次异常不再发
        self.deliver(order, tracking)
        no = self.apply_return(order, self.filter, 1)
        self.verify("RETURN_APPROVED", email, f"Your return for order {order} is approved", [no, order, "/returns/" + no, "prepaid label"])
        label = self.return_label(no)
        self.advance(label, "in_transit")
        self.verify("REFUND_ISSUED", email, "We refunded", ["refunded", order, "/returns/" + no, "scanned your return"], timeout=120)

    def scenario_promo(self):
        self.step("预算告警 → PROMOTION_ALERT（活动 80%、券模板 100%）")
        scope = {"offerIds": [self.promo_offer]}
        promo = self.admin.post(
            "/api/admin/v1/promotion/promotions",
            {"type": "ORDER_THRESHOLD", "name": f"Mail alert {self.tag}", "scope": scope,
             "tiers": [{"threshold": {"amount": "20.00", "currency": "USD"}, "discount": {"amount": "5.00", "currency": "USD"}}],
             "startAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(time.time() - 60)),
             "budget": {"amount": "6.00", "currency": "USD"}},
        )["id"]
        self.admin.post(f"/api/admin/v1/promotion/promotions/{promo}/status", {"status": "ACTIVE"})
        template = self.admin.post(
            "/api/admin/v1/promotion/templates",
            {"name": f"Mail alert $5 {self.tag}", "type": "AMOUNT_OFF", "faceValue": {"amount": "5.00", "currency": "USD"}, "scope": scope,
             "validityType": "RELATIVE", "validDays": 30, "distribution": "CLAIM", "perUserLimit": 1, "budget": {"amount": "5.00", "currency": "USD"}},
        )["id"]
        self.admin.post(f"/api/admin/v1/promotion/templates/{template}/status", {"status": "ACTIVE"})
        self.new_buyer("Promo")
        self.buyer.post("/api/buyer/v1/coupons/claim", {"templateId": template, "requestId": f"mail-{self.tag}"})
        self.place_and_pay({self.promo_offer: 1}, "预算")
        try:
            self.verify("PROMOTION_ALERT", OPS_EMAIL, str(template), ["100%", "stopped automatically", "/promotion"], count=None)
            self.verify("PROMOTION_ALERT", OPS_EMAIL, str(promo), ["It will stop automatically", "/promotion"], count=None)
        finally:
            self.admin.post(f"/api/admin/v1/promotion/promotions/{promo}/status", {"status": "ENDED"}, check=False)

    def scenario_compensation(self):
        self.step("赔付券 COMPENSATION_COUPON_ISSUED、人工打款 COMPENSATION_APPROVED；用券下单后部分退款 COUPON_REFUND_REISSUED")
        self.new_buyer("Comp")
        email = self.email_of("Comp")
        uid = self.buyer_id()

        def create(method: str, amount: str) -> str:
            no = self.admin.post(
                "/api/admin/v1/cs/compensations",
                {"requestId": str(uuid.uuid4()), "userId": uid, "type": "GOODWILL", "bearer": "PLATFORM",
                 "amount": {"amount": amount, "currency": "USD"}, "payoutMethod": method, "reason": "mail template check"},
            )["no"]
            # 第 1 级额度内创建即通过，此时 approve 返回 409 CS_COMPENSATION_STATE
            status, body = self.admin.request("POST", f"/api/admin/v1/cs/compensations/{no}/approve", {"approved": True, "comment": "ok"}, check=False)
            if status >= 300 and (body or {}).get("code") != "CS_COMPENSATION_STATE":
                raise DemoError(f"审批赔付单失败：{status} {body}")
            return no

        create("COUPON", "10.00")
        coupon_mail = self.verify("COMPENSATION_COUPON_ISSUED", email, "store credit coupon", ["$10.00", "/account/coupons"])
        create("MANUAL_PAYOUT", "7.00")
        self.verify("COMPENSATION_APPROVED", email, "compensation has been approved", ["$7.00"])
        if coupon_mail is None:
            return
        order = self.place_and_pay({self.filter: 2}, "赔付券")
        price = self.order(order)["price"]
        self.check("结算用上赔付券", "券 > 0", (price.get("coupon") or {}).get("amount"), bool(float((price.get("coupon") or {}).get("amount") or 0)))
        tracking = self.ship(order)
        self.deliver(order, tracking)
        no = self.apply_return(order, self.filter, 1)
        label = self.return_label(no)
        self.advance(label, "in_transit")
        self.verify("COUPON_REFUND_REISSUED", email, "reissued", [no, "$", "Valid until"], timeout=120)

    def scenario_payment(self):
        self.step("3DS 待验证 → PAYMENT_ACTION_REQUIRED（自签 payment_failed + authentication_required）")
        self.new_buyer("Pay")
        email = self.email_of("Pay")
        parent, _, amount = self.session_and_submit({self.filter: 1})
        pi = self.scalar(
            "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}' ORDER BY t.attempt_no DESC LIMIT 1"
        )
        status = self.scalar(
            "SELECT t.status FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}' ORDER BY t.attempt_no DESC LIMIT 1"
        )
        print(f"  支付尝试状态：{status}")
        if status == "FAILED":
            # stripe-mock 的同步确认固定样例已把尝试记为失败（原因不是 AUTH_REQUIRED），已失败的尝试不接受后到的失败事件：dev 上触发不了
            print("  跳过：stripe-mock 下触发不了，由 NotificationMailpitIntegrationTest 覆盖")
            return
        secret = os.environ.get("STRIPE_WEBHOOK_SECRET") or self.secrets.get("STRIPE_WEBHOOK_SECRET")
        cents = int(float(amount) * 100)
        payload = json.dumps(
            {"id": f"evt_mail_{uuid.uuid4().hex[:16]}", "object": "event", "api_version": "2026-09-30.preview", "type": "payment_intent.payment_failed",
             "created": int(time.time()),
             "data": {"object": {"id": pi, "object": "payment_intent", "amount": cents, "currency": "usd", "status": "requires_payment_method", "metadata": {},
                                 "last_payment_error": {"code": "authentication_required", "type": "card_error"}}}},
            separators=(",", ":"),
        )
        ts = int(time.time())
        sig = hmac.new(secret.encode(), f"{ts}.{payload}".encode(), hashlib.sha256).hexdigest()
        req = urllib.request.Request(self.buyer_url + "/webhooks/stripe", data=payload.encode(), method="POST",
                                     headers={"Content-Type": "application/json", "Stripe-Signature": f"t={ts},v1={sig}", "User-Agent": it3.UA})
        with urllib.request.urlopen(req, timeout=30) as r:
            print(f"  webhook：{r.status}")
        self.verify("PAYMENT_ACTION_REQUIRED", email, parent, ["/pay?parent=" + parent], timeout=30)

    def scenario_stock(self):
        self.step("到货通知 → BACK_IN_STOCK（营销类）")
        self.new_buyer("Stock")
        email = self.email_of("Stock")
        offer = self.back_offer
        product = self.scalar(f"SELECT product_id FROM offer WHERE id = {int(offer)}")

        def stocktake(qty: int):
            no = self.admin.post(
                "/api/admin/v1/inventory/adjustments",
                {"requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "STOCKTAKE", "lines": [{"offerId": offer, "quantity": str(qty)}]},
            )["adjustmentNo"]
            self.admin.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")

        stocktake(0)
        self.wait(lambda: self.buyer.request("POST", "/api/buyer/v1/account/stock-alerts", {"productId": product, "offerId": offer}, check=False)[0] < 300, 60, "可以订阅到货通知")
        stocktake(3)
        self.verify("BACK_IN_STOCK", email, "is back in stock", [f"Mail Lamp {self.tag}", "utm_campaign=back_in_stock"])

    def setup_more(self):
        self.promo_offer = self.extra("PRM", f"Mail Budget {self.tag}", "25.00", 10)
        self.back_offer = self.extra("LMP", f"Mail Lamp {self.tag}", "30.00", 5)

    def extra(self, sku: str, title: str, price: str, qty: int) -> str:
        leaf = self.scalar(f"SELECT id FROM category WHERE name = 'Demo Exit3 Kitchen {self.q(self.tag)}'")
        brand = self.scalar(f"SELECT id FROM brand WHERE name = 'Demoexit {self.q(self.tag)}'")
        offer = self.offer(leaf, brand, sku, title, 1, price)
        self.inbound(offer, qty)
        self.wait(lambda: self.admin.get(f"/api/admin/v1/offers/{offer}")["status"] == "ON_SHELF", 60, f"offer {offer} 上架")
        return offer


def main():
    p = argparse.ArgumentParser(description="通知模板真实链路核对（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--only", action="append", choices=ALL)
    args = p.parse_args()
    args.fast_label = True
    args.keep_risk_counters = False
    for name in ("rehearsal_backend", "rehearsal_mailpit", "rehearsal_easypost", "rehearsal_project"):
        setattr(args, name, None)
    only = set(args.only or ALL)
    demo = MailDemo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        demo.setup_more()
        email, order = (None, None)
        if "address" in only:
            email, order = demo.scenario_address()
        if "cancel" in only:
            demo.scenario_cancel(email, order)
        if only & {"logistics", "compensation"}:
            demo.set_cooling(1)
        if "promo" in only:
            demo.scenario_promo()
        if "stock" in only:
            demo.scenario_stock()
        if "payment" in only:
            demo.scenario_payment()
        if "logistics" in only:
            demo.scenario_logistics()
        if "compensation" in only:
            demo.scenario_compensation()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, subprocess.CalledProcessError) as e:
        print(f"\n中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        try:
            demo.restore_cooling()
        except DemoError as e:
            print(f"  恢复发货设置失败，请在管理后台手工恢复冷静期：{e}", file=sys.stderr)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
