#!/usr/bin/env python3
"""中国站 staging 售后与退款整链演示（C5-2a，变更 cn-#50）：复用 payment-chain.py 的登录、建货、下单、付款与发货。

场景：
  R 单（微信）：签收 → 申请个人抬头发票 → 确认收货（订单完成）→ 诺诺开具 → 七天无理由退货（上门取件：快递鸟收寄对调、IsNotice=0）
       → 退货件揽收、签收推送 → 验收 → 微信退款（PROCESSING → SUCCESS 回调）→ 售后单已退款 → 发票红冲转人工（诺诺包不支持红冲，cn-#39）→ 后台回填红票号码。
  Q 单（支付宝）：签收后申请已发货仅退款 → 支付宝同步退款。
  N 单（不支持七天无理由的商品）：结算行标记 returnable=false；签收后资格里不给“不想要了”等买家原因。

在 m6 上运行（读取同目录的 payment-chain.py，所以须在部署目录执行）：
  ssh m6 'cd ~/shop-deploy/cn-staging && python3 -u -' < scripts/demo/cn-site/aftersale-chain.py
  其他环境设 SHOP_DEMO_ENV（如 ssh cn-trial 'cd ~/shop-deploy/cn-trial && SHOP_DEMO_ENV=cn-trial python3 -u -' < …）
凭据、geo_region 样例与演示税率的处理同 payment-chain.py。
"""
from __future__ import annotations

import base64
import importlib.util
import json
import sys
import time
import urllib.request
import uuid
from pathlib import Path

_spec = importlib.util.spec_from_file_location("payment_chain", Path("scripts/demo/cn-site/payment-chain.py"))
pc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(pc)
DemoError, mock = pc.DemoError, pc.mock

BUYER_REASON = "NO_LONGER_NEEDED"
FAKE_RED_NO = "26120599999999999999"  # 演示用红票号码（20 位，运营在诺诺后台红冲后回填的真实号码在 staging 不存在）


class AftersaleDemo(pc.Demo):

    # ------------------------------------------------ 准备

    def setup_catalog(self):
        super().setup_catalog()
        a = self.admin
        self.kettle_returnable = self.kettle
        # 不支持七天无理由的商品：同一类目、品牌，退货政策 returnable=false
        family = a.post("/api/admin/v1/product-library/families", {
            "categoryId": self.leaf, "brandId": self.brand, "name": f"演示定制刻字杯 {self.tag}", "variantAttrIds": []})["id"]
        pid = a.post("/api/admin/v1/product-library/products", {
            "requestId": f"cn-demo-{self.tag}-CUP", "familyId": family, "type": "GOODS", "modelNumber": f"CNDEMO-{self.tag}-CUP",
            "title": f"演示定制刻字杯 {self.tag}", "variantAttrs": [], "attrs": [], "weightLb": 1, "mainImage": self.demo_image(),
        })["productId"]
        self.cup = a.post("/api/admin/v1/offers", {
            "sellerSku": f"CNDEMO-{self.tag}-CUP", "productId": pid, "fulfillmentType": "PHYSICAL",
            "returnPolicy": {"returnable": False, "returnDays": 0, "buyerPaysReturnShipping": True, "policyVersion": "v1", "exemptReason": "CUSTOM_MADE"},
            "publishIntent": True,
        })["offerId"]
        self.wait(lambda: any(r["offerId"] == self.cup for r in a.get(f"/api/admin/v1/inventory/stocks?keyword={self.cup}")["items"]), 30, "建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{self.cup}/content-review", {"approve": True})
        a.post("/api/admin/v1/prices/changes", {
            "requestId": str(uuid.uuid4()), "reason": "cn-site demo",
            "items": [{"offerId": self.cup, "type": "REGULAR", "amount": {"amount": "39.00", "currency": "CNY"}}],
        })
        no = a.post("/api/admin/v1/inventory/adjustments", {
            "requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "INBOUND", "supplierName": "演示供应商",
            "lines": [{"offerId": self.cup, "quantity": "5", "unitCost": "10.00"}],
        })["adjustmentNo"]
        a.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")
        self.wait(lambda: a.get(f"/api/admin/v1/offers/{self.cup}")["status"] == "ON_SHELF", 90, "刻字杯上架")
        print(f"  刻字杯 ¥39.00 × 5（不支持七天无理由）")

    def offer(self, leaf, brand, sku, title, weight, price):
        self.leaf, self.brand = leaf, brand
        return super().offer(leaf, brand, sku, title, weight, price)

    def config(self, key):
        return next((c.get("value") for c in self.admin.get("/api/admin/v1/system/configs") if c["key"] == key), None)

    # ------------------------------------------------ 工具

    def order_with(self, offer, label, method="WECHAT_PAY"):
        """下单指定商品；返回 submit 的结果与结算行（看 returnable）。"""
        saved, self.kettle = self.kettle, offer
        try:
            self.last_lines = None
            orig = self.buyer.post

            def spy(path, body=None):
                r = orig(path, body)
                if path == "/api/buyer/v1/checkout/sessions":
                    self.last_lines = [c.get("data") or {} for c in r["components"].values() if c.get("type") == "line"]
                return r
            self.buyer.post = spy
            try:
                return self.submit(label, method)
            finally:
                self.buyer.post = orig
        finally:
            self.kettle = saved

    def item_of(self, order, offer):
        return self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND offer_id = {int(offer)}")

    def eligibility(self, order, item):
        el = self.buyer.get(f"/api/buyer/v1/aftersales/eligibility?orderNo={order}&itemId={item}")
        print(f"  资格：类型 {el.get('allowedTypes')}，原因 {[r['code'] for r in el.get('reasons') or []]}，退货方式 {el.get('returnMethods')}，"
              f"可退 {(el.get('maxRefundable') or {}).get('amount')}，截止 {el.get('deadline')}，不可申请原因 {el.get('notAllowedReason')}")
        return el

    def as_row(self, no):
        s, total, refund_no = self.sql(f"SELECT status, refund_total, IFNULL(refund_no, '') FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")[0]
        return {"status": s, "refundTotal": total, "refundNo": refund_no}

    def line_amount(self, order, offer):
        return self.scalar(
            "SELECT SUM(d.amount) FROM order_amount_detail d JOIN order_item i ON i.item_id = d.item_id "
            f"WHERE d.order_no = '{self.q(order)}' AND i.offer_id = {int(offer)}")

    # ------------------------------------------------ R 单：开票后七天无理由退货（上门取件）

    def scenario_r(self):
        self.step("R 单：微信付款 → 发货签收")
        pr, orr, tr, self.amount_a, *_ = self.submit("R")
        self.pay("R", pr, orr, tr)
        self.ship(orr)
        self.invoice(orr)

        self.step("R 单：订单已完成，买家申请七天无理由退货（上门取件）")
        item = self.item_of(orr, self.kettle)
        el = self.eligibility(orr, item)
        codes = [r["code"] for r in el.get("reasons") or []]
        self.check("完成后 7 天内仍可退货退款", True, "RETURN_REFUND" in (el.get("allowedTypes") or []))
        self.check("买家原因含“不想要了”（七天无理由）", True, BUYER_REASON in codes)
        self.check("退货方式含平台预付面单（中国站 = 快递员上门取件）", True, "PREPAID_LABEL" in (el.get("returnMethods") or []))
        kd_before = {o["logisticCode"] for o in mock(self.args.kdniao, "GET", "/_mock/orders").get("orders", [])}
        r = self.buyer.post("/api/buyer/v1/aftersales", {
            "requestId": str(uuid.uuid4()), "orderNo": orr, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
            "reasonCode": BUYER_REASON, "returnMethod": "PREPAID_LABEL"})
        no = r["aftersaleNo"]
        self.check("政策内自动批准、等买家寄回", "WAIT_BUYER_RETURN", r.get("status"))
        label = self.wait(lambda: (lambda l: l if l.get("trackingNo") else None)(self.buyer.get(f"/api/buyer/v1/aftersales/{no}/return-label")), 120, "退货取件单")
        tracking = label["trackingNo"]
        self.check("退货运单号（快递鸟顺丰）", "SF…", tracking, tracking.startswith("SF") and tracking not in kd_before)
        kd = next((o for o in mock(self.args.kdniao, "GET", "/_mock/orders").get("orders", []) if o.get("logisticCode") == tracking), {})
        self.check("快递鸟下单通知快递员上门取件（IsNotice=0）", True, kd.get("notice"))
        url = label.get("labelUrl") or label.get("url")
        self.check("买家不打印面单：不下发快递鸟面单引用", "无或 http(s)", url, not url or str(url).startswith("http"))

        self.step("R 单：退货件揽收 → 签收（快递鸟推送）→ 验收 → 微信退款")
        fast_max = self.config("aftersale.fast-refund-max")
        expected = self.line_amount(orr, self.kettle)
        print(f"  首扫即退上限 aftersale.fast-refund-max = {fast_max}（缺省值按美元定、待运营按人民币重设）；本单应退 {expected}")
        p = mock(self.args.kdniao, "POST", f"/_mock/tracks/{tracking}/advance?state=1")
        self.check("退货揽收推送平台应答 Success", True, (p.get("push") or {}).get("delivered"))
        self.wait(lambda: self.sql(f"SELECT shipped_at IS NOT NULL FROM return_shipment WHERE aftersale_no = '{self.q(no)}'")[0][0] == "1", 60, "退货揽收")
        time.sleep(3)
        a = self.as_row(no)
        print(f"  揽收后售后单 {a['status']}，{'有' if a['refundNo'] else '无'}退款单")
        p = mock(self.args.kdniao, "POST", f"/_mock/tracks/{tracking}/advance?state=3")
        self.check("退货签收推送平台应答 Success", True, (p.get("push") or {}).get("delivered"))
        if not self.as_row(no)["refundNo"]:
            self.wait(lambda: "INSPECT" in json.dumps(self.admin.get(f"/api/admin/v1/aftersales/{no}").get("actions")), 90, "待验收")
            self.check("签收后进入待验收", True, True)
            ins = self.admin.post(f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "remark": "未拆封", "restockItemIds": [item]})
            self.check("验收（可二次销售）→ 退款中", "REFUNDING", ins.get("status"))
        else:
            print("  揽收即退（首扫即退）：跳过验收后退款")
        refund_no = self.wait(lambda: self.as_row(no)["refundNo"] or None, 60, "退款单")
        wx = self.wait(lambda: next((x for x in mock(self.args.wechatpay, "GET", "/_mock/orders").get("refunds", []) if x["out_trade_no"] == tr), None), 120, "微信退款请求")
        self.check("微信退款金额（分）", int(round(float(expected) * 100)), wx["amount"]["refund"])
        self.wait(lambda: any(n["eventType"] == "REFUND.SUCCESS" and n.get("ref") == wx["out_refund_no"] and n.get("delivered")
                              for n in mock(self.args.wechatpay, "GET", "/_mock/notifications")["notifications"]), 60, "退款成功回调")
        self.check("REFUND.SUCCESS 回调送达网关", True, True)
        self.wait(lambda: self.as_row(no)["status"] == "REFUNDED", 90, "售后单已退款")
        a = self.as_row(no)
        self.check("售后单已退款，退款额 = 行金额（商品，运费不退）", f"REFUNDED {expected}", f"{a['status']} {a['refundTotal']}")
        self.check("平台退款单", "SUCCEEDED", self.scalar(f"SELECT status FROM refund_order WHERE refund_no = '{self.q(refund_no)}'"))

        self.step("R 单发票：退款后红冲 → 诺诺不支持红冲转人工 → 后台回填红票号码")
        rows = self.wait(lambda: self.admin.get(f"/api/admin/v1/invoices?status=RED_MANUAL&orderNo={orr}") or None, 8 * 60, "红冲转人工", interval=10)
        view = rows[0]
        self.check("后台待人工红冲清单有这张发票", "RED_MANUAL", view.get("status"))
        rec = next((x for x in view.get("records") or [] if x.get("status") == "RED_MANUAL"), None)
        self.check("开票记录待人工红冲", "RED_MANUAL", (rec or {}).get("status"))
        if rec:
            self.admin.post(f"/api/admin/v1/invoices/records/{rec['recordNo']}/manual-red", {"redInvoiceNo": FAKE_RED_NO})
            after = self.admin.get(f"/api/admin/v1/invoices/{orr}")
            recs = after.get("records") or []
            print(f"  回填后：申请 {after.get('status')}，记录 {[(x.get('kind') or x.get('type'), x.get('status'), (x.get('amount') or {}).get('amount')) for x in recs]}")
            kind = lambda x: x.get("kind") or x.get("type")
            amt = lambda x: (x.get("amount") or {}).get("amount")
            # RED_MANUAL 在红票记录上：回填后红票 ISSUED，被冲的蓝票 REVERSED，再按剩余金额（运费行）重开一张蓝票
            self.check("回填后红票记录已开具", "ISSUED", next((x.get("status") for x in recs if x.get("recordNo") == rec["recordNo"]), None))
            red_amt = next((amt(x) for x in recs if x.get("recordNo") == rec["recordNo"]), None)
            self.check("被冲蓝票已红冲（与红票同额）", "REVERSED",
                       next((x.get("status") for x in recs if kind(x) == "BLUE" and amt(x) == red_amt), None))
            self.check("按剩余金额重开蓝票（退商品后只剩运费行）", True,
                       any(kind(x) == "BLUE" and x.get("status") != "REVERSED" and amt(x) not in (None, red_amt) for x in recs))
            self.r_invoice_after = after
        self.r_order = orr

    # ------------------------------------------------ Q 单：支付宝已签收仅退款

    def scenario_q(self):
        self.step("Q 单：支付宝付款 → 发货签收")
        pq, oq, tq, amount_q, query = self.order_with(self.kettle, "Q", "ALIPAY")
        with urllib.request.urlopen(f"{self.args.alipay}/gateway.do?{query}", timeout=30) as resp:
            self.check("[Q] 打开支付宝支付页", 200, resp.status)
        paid = mock(self.args.alipay, "POST", f"/_mock/trades/{tq}/pay")
        self.check("[Q] 异步通知送达并应答 success", True, paid["notification"].get("delivered"))
        self.wait(lambda: self.admin.get(f"/api/admin/v1/orders/{oq}")["status"] == "WAIT_SHIP", 60, "订单待发货")
        self.ship(oq)
        self.step("Q 单：签收后申请仅退款（已发货）")
        item = self.item_of(oq, self.kettle)
        el = self.eligibility(oq, item)
        types = el.get("allowedTypes") or []
        self.check("已签收可申请已发货仅退款", True, "REFUND_ONLY_SHIPPED" in types)
        # 已发货仅退款的买家原因（aftersale_reason.applicable_types 含 REFUND_ONLY_SHIPPED）都要凭证：少件 MISSING_ITEM + 一张照片
        reason = "MISSING_ITEM"
        png = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
        up = self.buyer.post("/api/buyer/v1/aftersales/evidence-uploads", {"contentType": "image/png", "contentLength": len(png)})
        put = urllib.request.Request(up["uploadUrl"], data=png, method="PUT", headers={"Content-Type": "image/png"})
        with urllib.request.urlopen(put, timeout=30) as resp:
            self.check("凭证照片上传（对象存储预签名 PUT）", 200, resp.status)
        st, r = self.buyer.request("POST", "/api/buyer/v1/aftersales", {
            "requestId": str(uuid.uuid4()), "orderNo": oq, "type": "REFUND_ONLY_SHIPPED", "items": [{"itemId": item, "quantity": "1"}],
            "reasonCode": reason, "description": "演示：少件", "evidenceFileKeys": [up["fileKey"]]}, check=False)
        print(f"  按原因 {reason} 申请仅退款：{st} {json.dumps(r, ensure_ascii=False)[:200]}")
        self.check("仅退款申请受理", True, st < 300)
        if st >= 300:
            return
        no = r["aftersaleNo"]
        if r.get("status") not in ("REFUNDING", "REFUNDED"):
            print(f"  售后单 {r.get('status')}：政策外转人工，运营批准")
            ap = self.admin.post(f"/api/admin/v1/aftersales/{no}/approve", {})
            print(f"  批准后 {ap.get('status')}")
        self.wait(lambda: self.as_row(no)["status"] == "REFUNDED", 120, "仅退款完成")
        a = self.as_row(no)
        self.check("售后单已退款", "REFUNDED", a["status"])
        self.check("平台退款单", "SUCCEEDED", self.scalar(f"SELECT status FROM refund_order WHERE refund_no = '{self.q(a['refundNo'])}'"))
        trade = next(t for t in mock(self.args.alipay, "GET", "/_mock/trades")["trades"] if t["out_trade_no"] == tq)
        refunded = sum(float(x.get("refund_amount") or 0) for x in trade.get("refunds") or [])
        self.check("支付宝同步退款金额", a["refundTotal"], f"{refunded:.2f}", abs(refunded - float(a["refundTotal"])) < 0.005)

    # ------------------------------------------------ N 单：不支持七天无理由

    def scenario_n(self):
        self.step("N 单：不支持七天无理由的商品（刻字杯）→ 结算标记 → 签收后资格")
        pn, on, tn, *_ = self.order_with(self.cup, "N")
        line = (self.last_lines or [{}])[0]
        self.check("结算行标记不支持七天无理由（returnable=false）", False, line.get("returnable"))
        self.pay("N", pn, on, tn)
        self.ship(on)
        el = self.eligibility(on, self.item_of(on, self.cup))
        codes = [r["code"] for r in el.get("reasons") or []]
        self.check("资格里没有“不想要了”（不支持无理由）", False, BUYER_REASON in codes)
        buyer_codes = [r["code"] for r in el.get("reasons") or [] if r.get("responsibility") == "BUYER"]
        self.check("资格里没有任何买家责任原因", [], buyer_codes)
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales", {
            "requestId": str(uuid.uuid4()), "orderNo": on, "type": "RETURN_REFUND", "items": [{"itemId": self.item_of(on, self.cup), "quantity": "1"}],
            "reasonCode": BUYER_REASON, "returnMethod": "PREPAID_LABEL"}, check=False)
        print(f"  仍按“不想要了”申请：{st} {json.dumps(body, ensure_ascii=False)[:200]}")
        self.check("按无理由申请被拒", True, st >= 400)

    def run(self):
        self.preflight()
        self.admin_login()
        self.ensure_tax_rates()
        self.setup_catalog()
        self.set_cooling(1)
        try:
            self.new_buyer()
            for s in (self.scenario_n, self.scenario_q, self.scenario_r):
                try:
                    s()
                except DemoError as e:
                    print(f"  [ABORT 场景] {e}", flush=True)
                    self.check(f"{s.__name__} 走完", "完成", f"中断：{str(e)[:120]}", False)
        finally:
            self.restore_cooling()
        failed = [c for c in self.checks if not c[3]]
        print(f"\n结果：{len(self.checks) - len(failed)} / {len(self.checks)} 通过")
        for c in failed:
            print(f"  FAIL {c[0]}：期望 {c[1]}，实际 {c[2]}")
        return 1 if failed else 0


if __name__ == "__main__":
    pc.Demo = AftersaleDemo
    pc.main()
