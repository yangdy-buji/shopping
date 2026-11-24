#!/usr/bin/env python3
"""全场景 E2E · 支付与退款主链路（PayPal 模拟服务 + 故障注入）。只用于 dev。

场景（--only 可选，缺省全跑）：
  L02  支付失败恢复：PayPal 批准时卡被拒 → 订单待支付、库存仍占用 → 重新批准并重新支付 → 成功，只扣一次款
  DUP  重复提交与重复支付：同一提交令牌再提交不新建订单；已支付父单再支付被拒；PayPal capture webhook 重放不重复入账
  L03  订单取消退款：支付 → 冷静期内取消 → 原路退款 → 库存恢复 → 退款凭证借贷平衡
  RF   退款失败：模拟服务下一笔退款 FAILED → 取消已付订单 → 退款进异常队列（不显示退款成功），后台可见
  L05  多商品部分退款：两件商品一单 → 发货签收 → 只退其中一件 → 按行退款（含税分摊）、订单部分退款、库存回补一件

每个场景后核对订单 / 支付单 / 退款单 / 库存 / 账本，结果写入核对表。结束时下架本次测试商品（E15 测试卫生）。
凭据与数据库只读规则同 scripts/demo/iteration-3.py（复用其中的客户端、管理员登录、只读 SQL、建商品与发货签收）。
用法：scripts/demo/e2e/payment_flows.py [--only L02 --only L03 …] [--fast-label]
  --fast-label：L05 需要自动打单，临时把发货冷静期调为 1 分钟（结束后恢复）；不加则 L05 等默认冷静期
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from decimal import Decimal
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
PAYPAL_MOCK = "http://localhost:12113"

_spec = importlib.util.spec_from_file_location("demo_iteration3", REPO / "scripts" / "demo" / "iteration-3.py")
demo3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo3)  # type: ignore[union-attr]
DemoError = demo3.DemoError
d = demo3.d


class PaymentFlows(demo3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.scenario = "-"
        self.offers: list[str] = []

    def new_buyer(self, scenario: str):
        """注册限频（同一 IP 短时间注册过多 → 429 RISK_CHALLENGE_REQUIRED，风控设计行为）：按 retryAfterSeconds 等待后重试。"""
        import time
        for attempt in range(8):
            try:
                return super().new_buyer(scenario)
            except DemoError as e:
                if "RISK_CHALLENGE_REQUIRED" not in str(e) or attempt == 7:
                    raise
                print(f"  注册限频（429），{75} 秒后重试", flush=True)
                time.sleep(75)

    # ------------------------------------------------ 模拟服务

    def mock(self, method: str, path: str):
        if not path.startswith("/_mock/"):
            raise DemoError("only paypal-mock control endpoints")
        req = urllib.request.Request(PAYPAL_MOCK + path, data=b"" if method == "POST" else None, method=method)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.loads(r.read().decode() or "{}")
        except urllib.error.HTTPError as e:
            return {"httpStatus": e.code, "body": e.read().decode()[:300]}

    def preflight(self):
        self.step("环境检查")
        with urllib.request.urlopen(f"{PAYPAL_MOCK}/_mock/health", timeout=10) as r:
            print(f"  paypal-mock：{r.status}")

    # ------------------------------------------------ 下单与支付

    def session(self, lines: dict[str, int]):
        b = self.buyer
        for offer, qty in lines.items():
            b.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": str(qty)})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
        return page

    def submit_paypal(self, page, outcome="approve", token=None, paypal_order=None):
        token = token or page["components"]["submitBar"]["data"]["submitToken"]
        pay = page["components"]["summary"]["data"]["payAmount"]
        if paypal_order is None:
            paypal_order = self.buyer.post(f"/api/buyer/v1/checkout/sessions/{page['sid']}/paypal-order", {"submitToken": token})["orderId"]
            q = "" if outcome == "approve" else f"?outcome={outcome}"
            self.mock("POST", f"/_mock/orders/{paypal_order}/approve{q}")
        status, body = self.buyer.request(
            "POST",
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {"expectVersion": page["version"], "submitToken": token, "expectedPayAmount": pay,
             "paymentMethod": {"methodType": "PAYPAL", "confirmationRef": paypal_order}},
            check=False,
        )
        return status, body, paypal_order, d(pay["amount"])

    def repay_paypal(self, parent, outcome="approve"):
        st, created = self.buyer.request("POST", f"/api/buyer/v1/orders/parents/{parent}/paypal-order", check=False)
        if st >= 400:
            return (st, created), None
        po = created["orderId"]
        q = "" if outcome == "approve" else f"?outcome={outcome}"
        self.mock("POST", f"/_mock/orders/{po}/approve{q}")
        return self.buyer.request(
            "POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
            {"paymentMethod": {"methodType": "PAYPAL", "confirmationRef": po}}, check=False,
        ), po

    def pay_row(self, parent):
        rows = self.sql(f"SELECT status, paid_amount, refunded_amount FROM pay_order WHERE parent_order_no = '{self.q(parent)}'")
        return {"status": rows[0][0], "paid": d(rows[0][1] or 0), "refunded": d(rows[0][2] or 0)} if rows else None

    def txn_count(self, parent, status="SUCCEEDED"):
        return int(self.scalar(
            "SELECT COUNT(*) FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}' AND t.status = '{status}'"))

    def orders_of(self, parent):
        return [r[0] for r in self.sql(f"SELECT order_no FROM trade_order WHERE parent_order_no = '{self.q(parent)}'")]

    def refund_of(self, parent):
        return self.scalar(
            "SELECT IFNULL(MAX(r.refund_no), '') FROM refund_order r JOIN pay_order o ON o.pay_no = r.pay_no "
            f"WHERE o.parent_order_no = '{self.q(parent)}'")

    def balanced(self, biz_no, biz_type, label):
        j = self.journals(biz_no, biz_type)
        self.check(f"{label}凭证借贷平衡（{biz_type}，{len(j)} 张）", self.total(j, "D"), self.total(j, "C"), bool(j) and self.total(j, "D") == self.total(j, "C"))

    # ------------------------------------------------ 准备

    def setup(self):
        self.step(f"后台准备（后缀 {self.tag}）：仓库、两个测试商品 $30 / $20 × 20")
        a = self.admin
        self.zip = "08817"
        self.wh = a.post(
            "/api/admin/v1/inventory/warehouses",
            {"code": f"PF{self.tag}", "name": f"E2E Pay NJ {self.tag}", "type": "SELF_OPERATED", "operatorType": "PLATFORM",
             "line1": "1 Main St", "city": "Edison", "state": "NJ", "postalCode": self.zip, "timezone": "America/New_York",
             "cutoffTime": "14:00", "handlingDays": 1, "capabilities": [], "priority": 100},
        )["warehouseId"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"E2E Pay {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"E2E Pay Leaf {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"E2epay {self.tag}"})["id"]
        self.a = self.offer(leaf, brand, "PA", f"E2E Pay Item A {self.tag}", 1, "30.00")
        self.b = self.offer(leaf, brand, "PB", f"E2E Pay Item B {self.tag}", 1, "20.00")
        for o in (self.a, self.b):
            self.inbound(o, 20)
            self.wait(lambda o=o: a.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", 60, f"{o} 上架")
        # iteration-3 的 stock() 按 self.wh 取行；kettle / filter 名称只用于打印
        self.kettle, self.filter = self.a, self.b
        self.offers = [self.a, self.b]

    def cleanup(self):
        """收尾：下架本次测试商品（E15 测试卫生，同 reverse_flows.py）；本脚本不建活动。"""
        self.step("收尾：下架本次测试商品（E15）")
        if self.offers:
            st, _ = self.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": self.offers}, check=False)
            print(f"  {len(self.offers)} 个商品下架：{st}")

    # ------------------------------------------------ 场景

    def l02(self):
        self.scenario = "L02"
        self.step("L02 支付失败恢复：卡被拒 → 重新支付成功")
        self.new_buyer("L02")
        before = self.stock(self.a)
        page = self.session({self.a: 1})
        status, body, po, amount = self.submit_paypal(page, outcome="decline")
        print(f"  首次提交：{status} {json.dumps(body)[:240]}")
        parent = (body or {}).get("parentOrderNo")
        if not parent:
            parent = self.scalar(f"SELECT parent_order_no FROM parent_order WHERE user_id = (SELECT id FROM user WHERE email = 'demo3.l02.{self.tag.lower()}@example.test') ORDER BY id DESC LIMIT 1")
        self.check("卡被拒：生成待支付订单（不丢单）", True, bool(parent))
        pr = self.pay_row(parent)
        self.check("卡被拒：支付单仍待支付", "WAIT_PAY", (pr or {}).get("status"))
        self.check("卡被拒：没有成功扣款", 0, self.txn_count(parent))
        result = self.buyer.get(f"/api/buyer/v1/orders/parents/{parent}/payment-result")
        self.check("支付结果页：FAILED（可重新支付）", "FAILED", result.get("status"))
        self.check("卡被拒：库存仍为该单占用（付款时限内）", 1, self.stock(self.a)["locked"] - before["locked"])
        (st, rb), po2 = self.repay_paypal(parent)
        print(f"  重新支付：{st} {json.dumps(rb)[:200]}")
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 30, "支付单变为已支付")
        self.check("重新支付：支付单 PAID，实收 = 应付", f"PAID {amount}", f"{self.pay_row(parent)['status']} {self.pay_row(parent)['paid']}")
        self.check("只成功扣款 1 次", 1, self.txn_count(parent))
        for o in self.orders_of(parent):
            self.wait(lambda o=o: self.trade_row(o)["status"] == "WAIT_SHIP", 30, "订单待发货")
            self.orders.append(o)
        after = self.stock(self.a)
        self.check("付款后：库存 locked → committed（共 1 件）", 1, (after["committed"] - before["committed"]))
        self.balanced(parent, "PAY", "收款")
        self.l02_parent = parent

    def dup(self):
        self.scenario = "DUP"
        self.step("DUP 重复提交 / 重复支付 / webhook 重放")
        self.new_buyer("DUP")
        page = self.session({self.b: 1})
        status, body, po, amount = self.submit_paypal(page)
        self.check("首次提交成功", 200, status)
        parent = body["parentOrderNo"]
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 30, "已支付")
        status2, body2, _, _ = self.submit_paypal(page, token=page["components"]["submitBar"]["data"]["submitToken"], paypal_order=po)
        print(f"  同令牌再次提交：{status2} {json.dumps(body2)[:200]}")
        self.check("同一提交令牌再次提交：不新建父单", parent, (body2 or {}).get("parentOrderNo", parent if status2 >= 400 else "新单"))
        n = int(self.scalar(f"SELECT COUNT(*) FROM parent_order WHERE user_id = (SELECT user_id FROM parent_order WHERE parent_order_no = '{self.q(parent)}')"))
        self.check("该买家只有 1 张父单", 1, n)
        (st, rb), _ = self.repay_paypal(parent)
        print(f"  已支付父单再支付：{st} {json.dumps(rb)[:200]}")
        self.check("已支付父单再支付：被拒（4xx）", True, 400 <= st < 500)
        self.check("只成功扣款 1 次", 1, self.txn_count(parent))
        hooks = self.mock("GET", "/_mock/webhooks?full=1").get("deliveries") or []
        cap = [h for h in hooks if h.get("event_type") == "PAYMENT.CAPTURE.COMPLETED" and po in json.dumps(h)]
        if cap:
            r = self.mock("POST", f"/_mock/webhooks/{cap[-1]['event_id']}/resend")
            print(f"  重放 capture webhook：{json.dumps(r)[:160]}")
            self.wait(lambda: True, 3, "等待处理")
            self.check("webhook 重放后：仍只 1 笔成功交易、实收不变", f"1 {amount}", f"{self.txn_count(parent)} {self.pay_row(parent)['paid']}")
        else:
            self.check("找到该单的 capture webhook 以便重放", True, False)
        self.orders.extend(self.orders_of(parent))

    def l03(self):
        self.scenario = "L03"
        self.step("L03 订单取消退款：支付 → 冷静期内取消 → 退款 → 库存恢复")
        self.new_buyer("L03")
        before = self.stock(self.a)
        page = self.session({self.a: 2})
        status, body, po, amount = self.submit_paypal(page)
        self.check("提交成功", 200, status)
        parent = body["parentOrderNo"]
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 30, "已支付")
        order = self.orders_of(parent)[0]
        self.orders.append(order)
        self.wait(lambda: self.trade_row(order)["status"] == "WAIT_SHIP", 30, "待发货")
        self.check("付款后库存 committed +2", 2, self.stock(self.a)["committed"] - before["committed"])
        st, _ = self.buyer.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
        self.check("冷静期内取消：接受", 204, st)
        self.wait(lambda: (self.pay_row(parent) or {}).get("refunded") == amount, 60, "全额退款")
        self.check("支付单已退 = 实收", amount, self.pay_row(parent)["refunded"])
        self.wait(lambda: self.trade_row(order)["status"] == "CLOSED", 60, "订单关闭")
        self.check("订单关闭", "CLOSED", self.trade_row(order)["status"])
        after = self.stock(self.a)
        self.check("库存恢复：available 回到下单前", before["available"], after["available"])
        self.check("库存恢复：committed 回到下单前", before["committed"], after["committed"])
        refund_no = self.refund_of(parent)
        self.check("退款单成功、金额 = 实收", f"SUCCEEDED {amount}", " ".join(str(x) for x in self.refund_order(refund_no)))
        self.balanced(refund_no, "REFUND", "退款")
        mails = self.mail_subjects(f"demo3.l03.{self.tag.lower()}@example.test")
        print(f"  邮件：{mails}")
        self.check("买家收到取消 / 退款通知", True, any("cancel" in m.lower() or "refund" in m.lower() for m in mails))

    def rf(self):
        self.scenario = "RF"
        self.step("RF 退款失败：渠道退款 FAILED → 进异常队列")
        self.new_buyer("RF")
        page = self.session({self.b: 1})
        status, body, po, amount = self.submit_paypal(page)
        parent = body["parentOrderNo"]
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 30, "已支付")
        order = self.orders_of(parent)[0]
        self.orders.append(order)
        self.wait(lambda: self.trade_row(order)["status"] == "WAIT_SHIP", 30, "待发货")
        self.mock("POST", "/_mock/refunds/next?status=FAILED")
        st, _ = self.buyer.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
        self.check("取消请求被接受", 204, st)
        rno = self.wait(lambda: self.refund_of(parent), 60, "退款单")
        self.wait(lambda: self.refund_order(rno)[0] not in ("PROCESSING", "PENDING", "CREATED", "INIT"), 60, "退款终态")
        rs = self.refund_order(rno)[0]
        print(f"  退款单 {rno}：{rs}")
        self.check("退款单失败（不显示成功）", True, rs not in ("SUCCEEDED",))
        self.check("支付单已退金额未增加", Decimal("0"), Decimal(str(self.pay_row(parent)["refunded"] or 0)))
        detail = self.buyer.get(f"/api/buyer/v1/orders/{order}")
        print(f"  买家订单：{detail.get('status')} {detail.get('statusText')} progress={detail.get('progress')} refunded={detail.get('refundedAmount')}")
        # 退款失败待重试：买家看到“退款处理中”，不是 Ordered（E25）
        self.check("退款失败时买家看到退款处理中", "REFUND_IN_PROGRESS", detail.get("progress"))
        # 普通渠道失败进“支付与退款 · 运营”失败退款列表（重试 / 线下退款入口）；退款异常队列只收三类特殊异常
        failed = self.admin.get("/api/admin/v1/payment/refunds?status=FAILED&size=100")
        hit = [x for x in (failed.get("items") or []) if x.get("refundNo") == rno]
        self.check("后台失败退款列表可见该退款", True, bool(hit))
        self.check("运营计数含失败退款", True, self.admin.get("/api/admin/v1/payment/ops-counts").get("failedRefunds", 0) >= 1)
        self.rf_refund = rno

    def l05(self):
        self.scenario = "L05"
        self.step("L05 多商品部分退款：A×2 + B×1 → 发货签收 → 退 A×1")
        if self.args.fast_label:
            self.set_cooling(1)
        self.new_buyer("L05")
        page = self.session({self.a: 2, self.b: 1})
        status, body, po, amount = self.submit_paypal(page)
        parent = body["parentOrderNo"]
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 30, "已支付")
        order = self.orders_of(parent)[0]
        self.orders.append(order)
        self.ship_and_deliver(order, {self.a: 2, self.b: 1})
        before = self.stock(self.a)
        line = self.line_detail(order, self.a)
        print(f"  A 行金额明细：{line}")
        no = self.apply_return(order, self.a, 1)
        tracking = self.return_label(no)
        self.advance(tracking, "in_transit")
        self.advance(tracking, "delivered")
        row = self.wait(lambda: (lambda r: r if r["status"] in ("REFUNDED", "WAIT_INSPECT", "RECEIVED") else None)(self.as_row(no)), 90, "退货签收")
        if True:  # 首扫即退的单退款在前、验收在后：都要到仓验收才回补库存
            item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND offer_id = {int(self.a)}")
            self.wait(lambda: self.scalar(f"SELECT IFNULL(MAX(action), '') FROM aftersale_log WHERE aftersale_no = '{self.q(no)}' AND action = 'RETURN_SIGNED'"), 60, "退货签收")
            st, r = self.admin.request("POST", f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "restockItemIds": [item]}, check=False)
            print(f"  到仓验收：{st} {json.dumps(r)[:160]}")
        row = self.wait(lambda: (lambda r: r if r["status"] == "REFUNDED" else None)(self.as_row(no)), 90, "退款完成")
        expected = ((line.get("ITEM_PRICE", Decimal(0)) + line.get("TAX", Decimal(0)) + line.get("ITEM_PROMO", Decimal(0)) + line.get("COUPON", Decimal(0))) / 2).quantize(Decimal("0.01"))
        self.check("部分退款金额 = A 行实付的一半（含税分摊）", expected, row["refundTotal"])
        tr = self.trade_row(order)
        self.check("订单部分退款", "PARTIAL", tr["refundStatus"])
        self.check("订单已退金额 = 退款单金额", row["refundTotal"], tr["refunded"])
        self.wait(lambda: self.stock(self.a)["available"] - before["available"] == 1, 60, "验收回补")
        self.check("验收后 A 库存回补 1 件", 1, self.stock(self.a)["available"] - before["available"])
        self.balanced(row["refundNo"], "REFUND", "部分退款")

    def rts(self):
        self.scenario = "RTS"
        self.step("RTS 买家拒收：发货 → 承运商退回发件人（refused）→ 系统售后与退款")
        if self.args.fast_label:
            self.set_cooling(1)
        self.new_buyer("RTS")
        page = self.session({self.b: 1})
        status, body, po, amount = self.submit_paypal(page)
        parent = body["parentOrderNo"]
        self.wait(lambda: (self.pay_row(parent) or {}).get("status") == "PAID", 30, "已支付")
        order = self.orders_of(parent)[0]
        self.orders.append(order)
        pkg = self.wait_label(order)
        tracking = pkg["trackingNo"]
        self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": tracking})
        self.advance(tracking, "in_transit")
        req = urllib.request.Request(
            f"{self.easypost}/_mock/trackers/{urllib.parse.quote(tracking)}/advance?status=return_to_sender&status_detail=refused",
            data=b"", method="POST")
        urllib.request.urlopen(req, timeout=30).read()
        self.wait(lambda: self.scalar(f"SELECT IFNULL(MAX(track_status), '') FROM package WHERE order_no = '{self.q(order)}'") == "RETURN_TO_SENDER", 60, "轨迹退回")
        detail = self.buyer.get(f"/api/buyer/v1/orders/{order}")
        print(f"  退回途中买家订单：{detail.get('statusText')} / {detail.get('subText')} returningToSender={detail.get('returningToSender')}")
        self.check("退回途中买家看到 Returning to sender（E23）", True, detail.get("returningToSender"))
        # 退回件走“退回签收”，扫码出库拒绝（变更 iteration-5 #747）
        st, _ = self.admin.request("POST", "/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": tracking}, check=False)
        self.check("退回件不走扫码出库", 409, st)
        back = self.admin.post("/api/admin/v1/fulfillment/return-to-sender/receive", {"trackingNo": tracking})
        print(f"  仓库退回签收：{back}")
        self.check("退回签收：登记已退回入库", False, back.get("alreadyReceived"))
        no = self.wait(lambda: self.scalar(
            f"SELECT IFNULL(MAX(aftersale_no), '') FROM aftersale_order WHERE order_no = '{self.q(order)}' AND system_trigger = 'RETURN_TO_SENDER'"),
            60, "系统建退回售后单")
        self.check("拒收退回：系统自动建售后单", True, bool(no))
        row = self.sql(f"SELECT status, sub_node, refund_total FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")[0]
        print(f"  售后单 {no}：{row}")
        detail = self.buyer.get(f"/api/buyer/v1/orders/{order}")
        print(f"  买家订单：{detail.get('statusText')} / {detail.get('subText')} progress={detail.get('progress')} refunded={detail.get('refundedAmount')}")
        # 通知经事件异步投递，售后单建好后邮件可能晚到约一分钟，轮询等待（不改判定）
        notified = lambda ms: any("return" in m.lower() or "refund" in m.lower() or "deliver" in m.lower() for m in ms)
        deadline = time.time() + 120
        mails = self.mail_subjects(f"demo3.rts.{self.tag.lower()}@example.test")
        while not notified(mails) and time.time() < deadline:
            time.sleep(3)
            mails = self.mail_subjects(f"demo3.rts.{self.tag.lower()}@example.test")
        print(f"  邮件：{mails}")
        self.check("买家收到退回通知", True, notified(mails))

    def mail_subjects(self, email):
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            return [m["Subject"] for m in json.loads(r.read().decode()).get("messages") or []]


def main():
    p = argparse.ArgumentParser(description="全场景 E2E · 支付与退款（只用于 dev）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(Path.home() / ".config" / "yuanyuan" / "dev-admin-totp"))
    p.add_argument("--fast-label", action="store_true")
    p.add_argument("--only", action="append", choices=["L02", "DUP", "L03", "RF", "L05", "RTS"])
    args = p.parse_args()
    args.rehearsal_project = args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = None
    args.keep_risk_counters = True
    only = args.only or ["L02", "DUP", "L03", "RF", "L05", "RTS"]
    demo = PaymentFlows(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup()
        for name in only:
            try:
                getattr(demo, name.lower())()
            except (DemoError, KeyError, TypeError, ValueError, IndexError) as e:
                demo.check(f"{name} 场景执行", "完成", f"中止：{type(e).__name__}: {str(e)[:200]}", False)
                print(f"  {name} 中止：{e}", file=sys.stderr)
        demo.consistency()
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
