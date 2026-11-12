#!/usr/bin/env python3
"""全场景 E2E · 逆向与边界场景（只用于 dev，docs/uat/full-e2e-4a83d6b.md）。

补齐清单里只测了正向的编号：
  CPN  4.1 / 4.3 / 4.4 / 4.5 / 5.3：重复领券、券门槛不满足、作废券不可用、满减与券互斥、活动结束后不再优惠、整单取消后券返还
  STK  2.6 / 3.3 / 5.4 / 5.5：结算中途库存被调走 → 整单失败不锁其他商品；加购后下架 → 结算拒绝
  CXL  7.3 / 10.5：已出库订单买家取消被拒；运营（商家）取消已付订单 → 全额退款、库存恢复
  AFS  9.1 / 9.2 / 9.3 / 9.6：退货数量超限、超过无理由期限 → 人工审核 → 商家拒绝不退款、已退过的件不能再退
  LBL  8.1：面单购买失败 → 打单异常队列，不出库

复用 payment_flows.py 的 PayPal 下单、买家注册与核对工具。脚本改动 dev 数据库里本次测试订单的时间字段（只为模拟“超过退货期限”），不碰其他数据。
结束时下架本次测试商品、结束本次建的活动和券模板（E15 测试卫生）。
"""
from __future__ import annotations

import argparse
import importlib.util
import json
import os
import sys
import time
import urllib.error
import uuid
from decimal import Decimal
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("payment_flows", HERE / "payment_flows.py")
pf = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(pf)  # type: ignore[union-attr]
DemoError = pf.DemoError
d = pf.d


def iso(offset_seconds: float) -> str:
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(time.time() + offset_seconds))


class ReverseFlows(pf.PaymentFlows):
    def __init__(self, args):
        super().__init__(args)
        self.promos: list[str] = []
        self.templates: list[str] = []
        self.offers: list[str] = []

    # ------------------------------------------------ 工具

    def summary(self, page) -> dict:
        s = page["components"]["summary"]["data"]
        return {k: abs(d((s.get(k) or {}).get("amount", "0"))) for k in ("itemAmount", "orderPromo", "coupon", "freight", "payAmount")}

    def clear_cart(self):
        cart = self.buyer.get("/api/buyer/v1/cart")
        keys = [c["data"].get("lineKey") or c["data"].get("cartItemId") for c in cart["components"].values() if c.get("type") == "line"]
        if keys:
            st, body = self.buyer.request("POST", "/api/buyer/v1/cart/actions", {"actions": [{"type": "REMOVE", "lineKeys": keys}]}, check=False)
            if st >= 400:
                raise DemoError(f"清空购物车失败：{st} {json.dumps(body)[:160]}")

    def scope(self, *offers):
        return {"offerIds": list(offers)}

    def promo(self, name, offers, threshold, discount, start, end=None):
        body = {"type": "ORDER_THRESHOLD", "name": f"E2E {name} {self.tag}", "scope": self.scope(*offers),
                "tiers": [{"threshold": {"amount": threshold, "currency": "USD"}, "discount": {"amount": discount, "currency": "USD"}}],
                "startAt": start, "budget": {"amount": "1000.00", "currency": "USD"}}
        if end:
            body["endAt"] = end
        pid = self.admin.post("/api/admin/v1/promotion/promotions", body)["id"]
        self.admin.post(f"/api/admin/v1/promotion/promotions/{pid}/status", {"status": "ACTIVE"})
        self.promos.append(pid)
        return pid

    def template(self, name, offers, face, threshold=None, stack=True, return_on_refund=True):
        body = {"name": f"E2E {name} {self.tag}", "type": "AMOUNT_OFF", "faceValue": {"amount": face, "currency": "USD"},
                "scope": self.scope(*offers), "validityType": "RELATIVE", "validDays": 30, "distribution": "CLAIM", "perUserLimit": 1,
                "stackWithThreshold": stack, "returnOnRefund": return_on_refund, "budget": {"amount": "500.00", "currency": "USD"}}
        if threshold:
            body["threshold"] = {"amount": threshold, "currency": "USD"}
        tid = self.admin.post("/api/admin/v1/promotion/templates", body)["id"]
        self.admin.post(f"/api/admin/v1/promotion/templates/{tid}/status", {"status": "ACTIVE"})
        self.templates.append(tid)
        return tid

    def claim(self, template):
        return self.buyer.request("POST", "/api/buyer/v1/coupons/claim", {"templateId": template, "requestId": str(uuid.uuid4())}, check=False)

    def coupon_status(self, coupon):
        return self.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}")

    def adjust(self, offer, qty: int):
        """调整库存（负数 = 调减）。"""
        no = self.admin.post(
            "/api/admin/v1/inventory/adjustments",
            {"requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "ADJUST", "reason": "e2e",
             "lines": [{"offerId": offer, "quantity": str(qty), "unitCost": "10.00"}]},
        )["adjustmentNo"]
        self.admin.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")

    def write_sql(self, statement: str):
        """只给 AFS 模拟“超期”用：只允许改本次测试订单的时间字段。"""
        import re, subprocess
        if not re.match(r"^UPDATE (trade_order|order_item) SET [a-z_ ,=+\-0-9A-Z]+ WHERE order_no = '[A-Z0-9]+'$", statement):
            raise DemoError(f"refused write: {statement[:80]}")
        env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
        out = subprocess.run(["docker", "exec", "-e", "MYSQL_PWD", f"{self.project}-mysql-1", "mysql", "-ushop", "shop", "-e", statement],
                             capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise DemoError(f"写入失败：{out.stderr.strip()[:200]}")

    def paid_order(self, lines, scenario):
        page = self.session(lines)
        status, body, po, amount = self.submit_paypal(page)
        if status != 200:
            raise DemoError(f"{scenario} 下单失败：{status} {json.dumps(body)[:200]}")
        parent = body["parentOrderNo"]
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 30, "已支付")
        order = self.orders_of(parent)[0]
        self.wait(lambda: self.trade_row(order)["status"] == "WAIT_SHIP", 30, "待发货")
        self.orders.append(order)
        return parent, order, amount

    # ------------------------------------------------ 准备

    def setup(self):
        super().setup()
        a = self.admin
        leaf = self.scalar(f"SELECT category_id FROM product p JOIN offer o ON o.product_id = p.id WHERE o.id = {int(self.a)}")
        brand = self.scalar(f"SELECT brand_id FROM product p JOIN offer o ON o.product_id = p.id WHERE o.id = {int(self.a)}")
        self.c = self.offer(leaf, brand, "PC", f"E2E Rev Item C {self.tag}", 1, "15.00")
        self.e = self.offer(leaf, brand, "PE", f"E2E Rev Item E {self.tag}", 1, "12.00")
        # 666 oz（41.625 lb）：easypost-mock 购买面单固定 422 SHIPMENT.POSTAGE.FAILURE
        self.h = self.offer(leaf, brand, "PH", f"E2E Rev Heavy {self.tag}", 41.625, "40.00")
        self.inbound(self.c, 1)
        self.inbound(self.e, 5)
        self.inbound(self.h, 5)
        for o in (self.c, self.e, self.h):
            self.wait(lambda o=o: a.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", 60, f"{o} 上架")
        self.offers = [self.a, self.b, self.c, self.e, self.h]
        print(f"  追加商品 C $15 × 1、E $12 × 5、重货 H $40 × 5（41.625 lb）")

    def cleanup(self):
        self.step("收尾：结束本次活动与券模板、下架测试商品（E15）")
        for p in self.promos:
            self.admin.request("POST", f"/api/admin/v1/promotion/promotions/{p}/status", {"status": "ENDED"}, check=False)
        for t in self.templates:
            self.admin.request("POST", f"/api/admin/v1/promotion/templates/{t}/status", {"status": "ENDED"}, check=False)
        if self.offers:
            st, _ = self.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": self.offers}, check=False)
            print(f"  活动 {len(self.promos)}、券模板 {len(self.templates)} 已结束；{len(self.offers)} 个商品下架：{st}")

    # ------------------------------------------------ 场景

    def cpn(self):
        self.scenario = "CPN"
        self.step("CPN 优惠券与活动逆向：重复领取、门槛、作废、互斥、活动结束、取消后返还")
        t_th = self.template("coupon $5 over $50", [self.a, self.b], "5.00", threshold="50.00", stack=False)
        t_void = self.template("coupon $3", [self.e], "3.00")
        t_ret = self.template("coupon $4 return", [self.b], "4.00")
        self.new_buyer("CPN")
        st, c1 = self.claim(t_th)
        self.check("4.1 领券成功", 200, st)
        st2, body2 = self.claim(t_th)
        print(f"  再次领取：{st2} {json.dumps(body2)[:160]}")
        self.check("4.3 同一券每人限领 1 张：再次领取被拒", True, st2 >= 400)

        page = self.session({self.b: 1})
        s = self.summary(page)
        self.check("5.3 未达券门槛（$20 < $50）：不抵扣", Decimal("0.00"), s["coupon"])
        self.clear_cart()

        st, cv = self.claim(t_void)
        self.check("领取待作废的券", 200, st)
        vst, vb = self.admin.request("POST", f"/api/admin/v1/promotion/coupons/{cv['couponId']}/void", {"reason": "e2e"}, check=False)
        print(f"  后台作废券：{vst}")
        page = self.session({self.e: 1})
        self.check("4.1 作废（失效）券不可用：不抵扣", Decimal("0.00"), self.summary(page)["coupon"])
        self.clear_cart()

        self.promo("spend 50 save 6", [self.a, self.b], "50.00", "6.00", iso(-60))
        page = self.session({self.a: 2})
        s = self.summary(page)
        print(f"  A×2 $60：满减 {s['orderPromo']}，券 {s['coupon']}（券设为不与满减叠加）")
        self.check("4.3 满减与不可叠加券互斥：只用一种", True, (s["orderPromo"] > 0) != (s["coupon"] > 0))
        self.clear_cart()

        self.promo("short sale", [self.e], "10.00", "2.00", iso(-60), iso(75))
        page = self.session({self.e: 1})
        before = self.summary(page)["orderPromo"]
        self.check("4.4 限时活动期内：减 $2", Decimal("2.00"), before)
        print("  等待活动结束（约 80 秒）…")
        time.sleep(80)
        page = self.session({})
        self.check("4.4 活动结束后：不再优惠", Decimal("0.00"), self.summary(page)["orderPromo"])
        st, body, _, _ = self.submit_paypal(page)
        print(f"  活动结束后按旧会话提交：{st}")
        if st == 200:
            p = body["parentOrderNo"]
            for o in self.orders_of(p):
                self.orders.append(o)
                promo = abs(d(((self.order(o).get("price") or {}).get("orderPromo") or {}).get("amount", "0")))
                self.check("4.4 结束后按旧会话成交：不含活动优惠", Decimal("0.00"), promo.quantize(Decimal("0.01")))
        self.clear_cart()

        st, cr = self.claim(t_ret)
        self.check("领取可返还券", 200, st)
        coupon = cr["couponId"]
        parent, order, amount = self.paid_order({self.b: 1}, "CPN")
        self.wait(lambda: self.coupon_status(coupon) == "USED", 60, "券核销")
        self.check("4.5 付款后券核销", "USED", self.coupon_status(coupon))
        st, _ = self.buyer.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
        self.check("冷静期内取消", 204, st)
        self.wait(lambda: self.trade_row(order)["status"] == "CLOSED", 90, "关单")
        self.wait(lambda: self.coupon_status(coupon) != "USED", 60, "券返还")
        self.check("4.5 整单取消退款后券返还（可再用）", "AVAILABLE", self.coupon_status(coupon))

    def stk(self):
        self.scenario = "STK"
        self.step("STK 库存与上下架逆向：结算中库存被调走、加购后下架")
        self.new_buyer("STK")
        before_a = self.stock(self.a)
        page = self.session({self.a: 1, self.c: 1})
        self.adjust(self.c, -1)
        self.wait(lambda: self.stock(self.c)["available"] == 0, 30, "C 库存调为 0")
        st, body, _, _ = self.submit_paypal(page)
        print(f"  提交：{st} {json.dumps(body)[:200]}")
        self.check("5.5 部分商品缺货：整单提交失败", True, st >= 400)
        self.check("5.4 失败原因：库存不足", "TRADE_STOCK_NOT_ENOUGH", (body or {}).get("code"))
        self.check("失败后 A 未被占用", before_a["locked"], self.stock(self.a)["locked"])
        self.check("失败后买家没有新订单", "0", self.scalar(
            f"SELECT COUNT(*) FROM parent_order WHERE user_id = (SELECT id FROM user WHERE email = 'demo3.stk.{self.tag.lower()}@example.test')"))
        self.clear_cart()

        self.buyer.post("/api/buyer/v1/cart/items", {"offerId": self.e, "quantity": "1"})
        self.admin.post("/api/admin/v1/offers/off-shelf", {"offerIds": [self.e]})
        self.wait(lambda: self.admin.get(f"/api/admin/v1/offers/{self.e}")["status"] != "ON_SHELF", 30, "E 下架")
        cart = self.buyer.get("/api/buyer/v1/cart")
        lines = [c["data"] for c in cart["components"].values() if c.get("type") == "line"]
        print(f"  下架后购物车行：{json.dumps([{k: l.get(k) for k in ('status', 'available', 'invalidReason', 'selectable')} for l in lines])[:240]}")
        self.check("2.6 / 3.3 购物车标出下架商品", "OFFER_UNAVAILABLE", (lines[0] if lines else {}).get("invalidReason"))
        ids = [l["cartItemId"] for l in lines]
        st, body = self.buyer.request("POST", "/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids}, check=False)
        comps = (body or {}).get("components") or {}
        sline = [c.get("data") for c in comps.values() if c.get("type") in ("line", "item", "lines", "package")]
        print(f"  下架商品建结算会话：{st}；组件 {sorted(comps.keys())}；提交栏 {json.dumps((comps.get('submitBar') or {}).get('data'))[:200]}")
        if st < 300:
            sst, sb, _, _ = self.submit_paypal(body)
            print(f"  下架商品提交：{sst} {json.dumps(sb)[:200]}")
            self.check("2.6 / 3.3 下架商品不能下单", True, sst >= 400)
        else:
            self.check("2.6 / 3.3 下架商品不能下单", True, True)
        pdp_status, _ = self.buyer.request("GET", f"/api/buyer/v1/offers/{self.e}/price-estimate", check=False)
        print(f"  下架商品取价：{pdp_status}")
        self.admin.post("/api/admin/v1/offers/on-shelf", {"offerIds": [self.e]})
        self.clear_cart()

    def cxl(self):
        self.scenario = "CXL"
        self.step("CXL 运营取消已付订单（全额退款、库存恢复）；已出库订单买家取消被拒")
        self.new_buyer("CXL")
        before = self.stock(self.e)
        parent, order, amount = self.paid_order({self.e: 2}, "CXL")
        st, body = self.admin.request("POST", f"/api/admin/v1/orders/{order}/cancel", {"reason": "OUT_OF_STOCK"}, check=False)
        print(f"  运营取消：{st} {json.dumps(body)[:160] if body else ''}")
        self.check("10.5 运营取消已付订单：接受", True, st < 300)
        self.wait(lambda: (self.pay_row(parent) or {}).get("refunded") == amount, 90, "全额退款")
        self.check("运营取消：已退 = 实收", amount, self.pay_row(parent)["refunded"])
        self.wait(lambda: self.trade_row(order)["status"] == "CLOSED", 60, "关单")
        self.check("运营取消：订单关闭", "CLOSED", self.trade_row(order)["status"])
        after = self.stock(self.e)
        self.check("运营取消：库存恢复（available / committed）", (before["available"], before["committed"]), (after["available"], after["committed"]))
        self.balanced(self.refund_of(parent), "REFUND", "运营取消退款")

        if self.args.fast_label:
            self.set_cooling(1)
        parent, order, amount = self.paid_order({self.e: 1}, "CXL2")
        pkg = self.wait_label(order)
        self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": pkg["trackingNo"]})
        self.wait(lambda: self.trade_row(order)["status"] == "SHIPPED", 60, "已发货")
        st, body = self.buyer.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
        print(f"  已出库后买家取消：{st} {json.dumps(body)[:160]}")
        self.check("7.3 已发货订单买家取消被拒", True, st >= 400)
        self.check("7.3 被拒后不退款", Decimal("0.00"), self.pay_row(parent)["refunded"])
        self.cxl_shipped = (order, pkg["trackingNo"])

    def afs(self):
        self.scenario = "AFS"
        self.step("AFS 售后逆向：数量超限、超期 → 人工审核 → 拒绝；已退过的件不能再退")
        if self.args.fast_label:
            self.set_cooling(1)
        self.new_buyer("AFS")
        parent, order, amount = self.paid_order({self.a: 2}, "AFS")
        self.ship_and_deliver(order, {self.a: 2})
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND offer_id = {int(self.a)}")

        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales",
                                      {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "3"}],
                                       "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
        print(f"  退 3 件（只买 2 件）：{st} {json.dumps(body)[:160]}")
        self.check("9.6 退货数量超过购买数量被拒", True, st >= 400)

        # 模拟 45 天前（9 月）付款签收：超过 30 天无理由期限、未到 90 天质量期；11–12 月下单的节日延期不适用
        shift = "INTERVAL 45 DAY"
        self.write_sql(f"UPDATE trade_order SET paid_at = paid_at - {shift}, shipped_at = shipped_at - {shift}, outbound_at = outbound_at - {shift}, "
                 f"delivered_at = delivered_at - {shift} WHERE order_no = '{self.q(order)}'")
        self.write_sql(f"UPDATE order_item SET signed_at = signed_at - {shift} WHERE order_no = '{self.q(order)}'")
        el = self.buyer.get(f"/api/buyer/v1/aftersales/eligibility?orderNo={order}&itemId={item}")
        codes = {r["code"]: r for r in el.get("reasons") or []}
        print(f"  超期资格：可选原因 {sorted(codes)}，截止 {el.get('deadline') or el.get('returnDeadline')}")
        self.check("9.2 超过无理由期限：不再提供买家原因（NO_LONGER_NEEDED）", False, "NO_LONGER_NEEDED" in codes)
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales",
                                      {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                       "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
        print(f"  超期仍按“不想要了”申请：{st} {json.dumps(body)[:160]}")
        self.check("9.2 超期无理由退货被拒", "AFTERSALE_WINDOW_EXPIRED", (body or {}).get("code"))
        seller = next((c for c, r in codes.items() if r.get("responsibility") == "SELLER" and not r.get("requireEvidence")), None)
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales",
                                      {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                       "reasonCode": seller, "description": "e2e quality claim", "returnMethod": "PREPAID_LABEL"}, check=False)
        print(f"  超期按质量原因 {seller} 申请：{st} {json.dumps(body)[:200]}")
        self.check("9.1 超期质量问题申请：受理（卖家责任，自动批准）", True, st < 300)
        if st < 300:
            self.buyer.request("POST", f"/api/buyer/v1/aftersales/{body['aftersaleNo']}/cancel", {}, check=False)

        self.write_sql(f"UPDATE trade_order SET paid_at = paid_at + {shift}, shipped_at = shipped_at + {shift}, outbound_at = outbound_at + {shift}, "
                 f"delivered_at = delivered_at + {shift} WHERE order_no = '{self.q(order)}'")
        self.write_sql(f"UPDATE order_item SET signed_at = signed_at + {shift} WHERE order_no = '{self.q(order)}'")
        # 9.3 / 10.6 商家拒绝：退款滥用名单上的买家申请转人工审核，商家拒绝
        buyer_id = self.scalar(f"SELECT user_id FROM trade_order WHERE order_no = '{self.q(order)}'")
        self.admin.post(f"/api/admin/v1/aftersales/buyers/{buyer_id}/refund-abuse", {"status": "LISTED", "reason": "e2e manual review"})
        try:
            st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales",
                                          {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                           "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
            print(f"  滥用名单买家申请：{st} {json.dumps(body)[:200]}")
            self.check("9.1 风险买家申请转人工审核（不自动批准）", True, st < 300 and body.get("status") not in ("WAIT_BUYER_RETURN", "REFUNDED"))
            if st < 300:
                no = body["aftersaleNo"]
                rst, rb = self.admin.request("POST", f"/api/admin/v1/aftersales/{no}/reject", {"reason": "Return reviewed and declined"}, check=False)
                print(f"  商家拒绝：{rst} {json.dumps(rb)[:160]}")
                self.check("9.3 / 10.6 商家拒绝退货", "REJECTED", self.as_row(no)["status"])
                self.check("9.3 拒绝后不退款", Decimal("0.00"), self.pay_row(parent)["refunded"])
                detail = self.buyer.get(f"/api/buyer/v1/aftersales/{no}")
                print(f"  买家看到：{json.dumps(detail)[:300]}")
        finally:
            self.admin.post(f"/api/admin/v1/aftersales/buyers/{buyer_id}/refund-abuse", {"status": "CLEARED", "reason": "e2e done"})
        el = self.buyer.get(f"/api/buyer/v1/aftersales/eligibility?orderNo={order}&itemId={item}")
        print(f"  拒绝后资格：{json.dumps({k: el.get(k) for k in ('notAllowedReason', 'maxQuantity', 'policyIn')})}")
        self.check("拒绝后买家看到已拒绝", "REJECTED", (self.buyer.get(f"/api/buyer/v1/aftersales/{no}").get("summary") or {}).get("status"))
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales",
                                      {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                       "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
        print(f"  同一件已有售后单时再申请：{st} {json.dumps(body)[:160]}")
        self.check("9.6 同一件不能重复申请（防重复退款）", "AFTERSALE_ITEM_LOCKED", (body or {}).get("code"))

    def lbl(self):
        self.scenario = "LBL"
        self.step("LBL 面单购买失败：进打单异常，不出库")
        if self.args.fast_label:
            self.set_cooling(1)
        self.new_buyer("LBL")
        # easypost-mock：收件 ZIP 00666 购买面单固定 422 SHIPMENT.POSTAGE.FAILURE（重量触发会被包材重量改变）。
        # 006 前缀属 PR：地址簿校验 ZIP 与州一致（变更 iteration-5 #734），州用 PR（标准配送可达，运费 $12.99）
        self.buyer.post("/api/buyer/v1/addresses", {"address": {"receiverName": "Label Fail", "phone": "+13035550100", "country": "US", "region": "PR",
                        "city": "San Juan", "line1": "1 Fail St", "postalCode": "00666"}, "verified": False, "isDefault": True})
        parent, order, amount = self.paid_order({self.e: 1}, "LBL")
        limit = 4 * 60 if self.args.fast_label else 35 * 60

        def failed():
            r = self.admin.get(f"/api/admin/v1/fulfillment/deliveries?tab=LABEL_FAILED&keyword={order}")
            return (r.get("items") or [None])[0]

        row = self.wait(failed, limit, "打单失败", interval=10)
        print(f"  打单异常：{json.dumps(row)[:260]}")
        self.check("8.1 面单失败进“打单异常”", True, bool(row))
        self.check("8.1 无运单号、未出库", None, (self.outbound_package(order, labeled=True) or {}).get("trackingNo"))
        self.check("8.1 订单仍待发货（不误发）", "WAIT_SHIP", self.trade_row(order)["status"])


def main():
    p = argparse.ArgumentParser(description="全场景 E2E · 逆向与边界（只用于 dev）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(Path.home() / ".config" / "yuanyuan" / "dev-admin-totp"))
    p.add_argument("--fast-label", action="store_true")
    names = ["CPN", "STK", "CXL", "AFS", "LBL"]
    p.add_argument("--only", action="append", choices=names)
    args = p.parse_args()
    args.rehearsal_project = args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = None
    args.keep_risk_counters = True
    demo = ReverseFlows(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup()
        for name in args.only or names:
            try:
                getattr(demo, name.lower())()
            except (DemoError, KeyError, TypeError, ValueError, IndexError) as e:
                demo.check(f"{name} 场景执行", "完成", f"中止：{type(e).__name__}: {str(e)[:200]}", False)
                print(f"  {name} 中止：{e}", file=sys.stderr)
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        for fn in (demo.restore_cooling, demo.cleanup):
            try:
                fn()
            except (DemoError, urllib.error.URLError) as e:
                print(f"  收尾失败：{e}", file=sys.stderr)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
