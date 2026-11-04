#!/usr/bin/env python3
"""迭代 5 切片 5E 演示：PayPal 直连（只用于 dev，经网关的真实接口；PayPal 为本地模拟服务 paypal-mock）。

链路：PayPal 下单（落单前建 PayPal 订单）→ 买家批准（模拟服务的批准动作）→ 提交订单（capture）→ webhook（模拟服务按 PayPal 规则签名
投递到网关 /webhooks/paypal，后端调 verify-webhook-signature 验签）→ 部分退款（卖家对未发货的一行主动退款，按 capture 退回 PayPal）
→ 对账（Transaction Search 明细与本地资金流水逐笔核对；并触发一次 PayPal 日对账批次）。

外部渠道全部是本地模拟（用户决定 2026-11-03：PayPal 沙箱账号到位前用 paypal-mock）：
  - PayPal：paypal-mock（dev 本机 12113）。买家批准本应在 PayPal 窗口完成，这里调模拟服务的 POST /_mock/orders/{id}/approve 代替点击
  - 发信：Mailpit（买家 OTP）

日对账说明：对账只能对已结束的 UTC 日（ReconcileService），本演示当天产生的交易要次日才进批次；脚本先按渠道明细与本地 pay_flow 逐笔比对
（与对账同一口径：CHARGE ↔ COLLECT + FEE、REFUND ↔ REFUND），再对前一 UTC 日触发 PayPal 批次以验证任务链路可用。
次日重跑 `--reconcile-day YYYY-MM-DD` 即可看到当天交易的批次结果。完整的匹配（含 AUTO_FIXED / 差异）由 app 的 PayPalFlowIntegrationTest 覆盖。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-5/paypal.py
    scripts/demo/iteration-5/paypal.py --reconcile-day 2026-11-03   # 对指定 UTC 日触发 PayPal 对账批次并打印结果

凭据（不写入仓库、不打印）与数据库只读规则同 scripts/demo/iteration-3.py（本脚本复用其中的客户端、管理员登录、只读 SQL 与建商品）。
只操作 dev（compose 项目 shop）；不碰 staging。
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import importlib.util
import json
import os
import sys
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


class PayPalDemo(demo3.Demo):
    """复用迭代 3 演示的管理员登录、只读 SQL、建商品与买家；不改发货设置、不清理风控计数（PayPal 的 payer id 每个买家不同）。"""

    def __init__(self, args):
        super().__init__(args)
        self.paypal = PAYPAL_MOCK
        self.scenario = "PayPal"

    # ------------------------------------------------ 模拟服务

    def mock(self, method: str, path: str, body=None):
        if not path.startswith("/_mock/"):
            raise DemoError("demo may only call paypal-mock control endpoints")
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.paypal + path, data=data, method=method, headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read().decode() or "{}")

    def deliveries(self) -> list[dict]:
        return self.mock("GET", "/_mock/webhooks").get("deliveries") or []

    def delivered(self, event_type: str, since: int) -> dict | None:
        hits = [x for x in self.deliveries()[since:] if x.get("event_type") == event_type]
        return hits[-1] if hits else None

    def preflight(self):
        self.step("环境检查")
        with urllib.request.urlopen(f"{self.paypal}/_mock/health", timeout=10) as r:
            print(f"  paypal-mock：{r.status}")
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/info", timeout=10) as r:
            print(f"  Mailpit：{r.status}")

    # ------------------------------------------------ 主链路

    def run(self):
        self.setup_catalog()
        self.new_buyer("P")
        b = self.buyer
        for offer in (self.kettle, self.filter):
            b.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": "1"})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
        summary = page["components"]["summary"]["data"]
        pay = summary["payAmount"]
        token = page["components"]["submitBar"]["data"]["submitToken"]
        print(f"  结算：应付 {pay['amount']}（水壶 + 滤芯，同仓一张子单）")

        self.step("收银台支付方式（渠道路由）")
        options = b.get(f"/api/buyer/v1/payment-methods/options?amount={pay['amount']}")
        pp = next((o for o in options if o.get("method") == "PAYPAL"), None)
        self.check("收银台展示 PayPal（provider_route + 凭证就绪）", "paypal", (pp or {}).get("provider"))
        self.check("PayPal 环境（前端走模拟批准页）", "mock", ((pp or {}).get("clientConfig") or {}).get("environment"))

        self.step("PayPal 下单：落单前按应付金额建 PayPal 订单")
        mark = len(self.deliveries())
        order = b.post(f"/api/buyer/v1/checkout/sessions/{page['sid']}/paypal-order", {"submitToken": token})
        oid = order["orderId"]
        self.check("PayPal 订单金额 = 应付", pay["amount"], order["amount"]["amount"])
        again = b.post(f"/api/buyer/v1/checkout/sessions/{page['sid']}/paypal-order", {"submitToken": token})
        self.check("同一提交令牌幂等（同一 PayPal 订单）", oid, again["orderId"])
        print(f"  PayPal 订单 {oid}，批准页 {order['approveUrl']}")

        self.step("买家在 PayPal 批准（模拟服务的批准动作）")
        approved = self.mock("POST", f"/_mock/orders/{oid}/approve")
        self.check("PayPal 订单状态", "APPROVED", approved.get("status"))

        self.step("提交订单：核对金额与归属后 capture")
        r = b.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {"expectVersion": page["version"], "submitToken": token, "expectedPayAmount": pay,
             "paymentMethod": {"methodType": "PAYPAL", "confirmationRef": oid}},
        )
        parent, orders = r["parentOrderNo"], r["orderNos"]
        self.check("提交即支付成功（capture COMPLETED）", "SUCCEEDED", r.get("paymentStatus"))
        sub = orders[0]
        self.wait(lambda: self.order(sub)["status"] == "WAIT_SHIP", 60, "订单变为待发货")
        self.check("付款后订单状态", "WAIT_SHIP", self.order(sub)["status"])
        detail = b.get(f"/api/buyer/v1/orders/{sub}")
        self.check("订单详情的支付方式", "PayPal", detail.get("paymentMethodBrief"))
        txn = self.sql(
            "SELECT t.txn_no, t.provider, t.method, t.channel_payment_id, t.channel_charge_id, t.status FROM pay_transaction t "
            f"JOIN pay_order o ON o.pay_no = t.pay_no WHERE o.parent_order_no = '{self.q(parent)}' AND t.status = 'SUCCEEDED'"
        )[0]
        capture = txn[4]
        self.check("支付尝试：渠道 / 方式 / PayPal 订单号", f"paypal PAYPAL {oid}", f"{txn[1]} {txn[2]} {txn[3]}")

        self.step("webhook：PAYMENT.CAPTURE.COMPLETED（模拟服务签名投递 → verify-webhook-signature 验签）")
        hook = self.wait(lambda: self.delivered("PAYMENT.CAPTURE.COMPLETED", mark), 30, "capture webhook 投递")
        self.check("网关接收 capture webhook", 200, hook.get("status_code"))
        processed = self.wait(
            lambda: self.scalar(f"SELECT process_status FROM channel_event WHERE provider = 'paypal' AND event_id = '{self.q(hook['event_id'])}'"),
            30, "渠道事件入库",
        )
        # 同步 capture 与 webhook 谁先到都只推进一次：先到的 DONE，后到的按终态忽略（IGNORED），PaySucceeded 只发一次
        self.check("渠道事件已消费（DONE 或终态忽略 IGNORED）", "DONE / IGNORED", processed, processed in ("DONE", "IGNORED"))
        flows = {r[0]: d(r[1]) for r in self.sql(
            f"SELECT type, amount FROM pay_flow WHERE provider = 'paypal' AND channel_ref = '{self.q(capture)}'")}
        self.check("资金流水：收款 = 应付", d(pay["amount"]), flows.get("COLLECT"))
        expected_fee = (d(pay["amount"]) * Decimal("0.0349")).quantize(Decimal("0.01")) + Decimal("0.49")
        self.wait(lambda: self.scalar(f"SELECT amount FROM pay_flow WHERE provider = 'paypal' AND type = 'FEE' AND channel_ref = '{self.q(capture)}'"), 30, "手续费流水")
        fee = d(self.scalar(f"SELECT amount FROM pay_flow WHERE provider = 'paypal' AND type = 'FEE' AND channel_ref = '{self.q(capture)}'"))
        self.check("资金流水：手续费（capture 的 paypal_fee，3.49% + $0.49）", expected_fee, fee)

        self.step("部分退款：卖家对未发货的滤芯主动退款（按 capture 退回 PayPal）")
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(sub)}' AND offer_id = {int(self.filter)}")
        afs = self.admin.post(
            "/api/admin/v1/aftersales/seller-refunds",
            {"orderNo": sub, "items": [{"itemId": item, "quantity": "1"}], "reasonCode": "OUT_OF_STOCK", "description": "PayPal demo partial refund"},
        )
        no = afs["aftersaleNo"]
        self.wait(lambda: self.scalar(f"SELECT status FROM refund_order WHERE biz_no = '{self.q(no)}'") == "SUCCEEDED", 120, "退款成功")
        refund_no, amount, refund_id = self.sql(
            f"SELECT refund_no, amount, channel_refund_id FROM refund_order WHERE biz_no = '{self.q(no)}'")[0]
        self.check("退款为部分退款（小于实付）", True, Decimal(amount) < d(pay["amount"]))
        self.check("退款流水 = 退款金额", d(amount),
                   d(self.scalar(f"SELECT amount FROM pay_flow WHERE provider = 'paypal' AND type = 'REFUND' AND channel_ref = '{self.q(refund_id)}'")))
        rhook = self.wait(lambda: self.delivered("PAYMENT.CAPTURE.REFUNDED", mark), 30, "退款 webhook 投递")
        self.check("网关接收退款 webhook", 200, rhook.get("status_code"))
        b_detail = b.get(f"/api/buyer/v1/aftersales/{no}")
        self.check("买家售后详情：退款去向", "PayPal", b_detail.get("refundTo"))

        self.step("对账：Transaction Search 明细与本地流水逐笔核对")
        lines = self.transaction_search()
        charge = lines.get(capture)
        self.check("渠道明细：收款 T0006 金额", d(pay["amount"]), d((charge or {}).get("gross")))
        self.check("渠道明细：手续费（PayPal 记负数，本地记付出）", fee, -d((charge or {}).get("fee")))
        refund_line = lines.get(refund_id)
        self.check("渠道明细：退款 T1107 金额", -d(amount), d((refund_line or {}).get("gross")))
        day = self.args.reconcile_day or (dt.datetime.now(dt.timezone.utc).date() - dt.timedelta(days=1)).isoformat()
        status, batch = self.admin.request("POST", "/api/admin/v1/payment/reconcile/runs", {"provider": "paypal", "day": day}, check=False)
        self.check(f"PayPal 日对账批次（UTC {day}）可执行", 200, status)
        if status == 200:
            print(f"  批次 {day}：状态 {batch.get('status')}，明细 {batch.get('lineCount')} 条，差异 {batch.get('diffCount')} 条")

        self.step("财务报表按支付方式拆分")
        la_today = dt.datetime.now(dt.timezone(dt.timedelta(hours=-8))).date()
        rep = self.admin.get(f"/api/admin/v1/reports/finance/payment-methods?from={la_today - dt.timedelta(days=1)}&to={la_today + dt.timedelta(days=1)}")
        row = next((x for x in rep.get("totals") or [] if x.get("provider") == "paypal"), None)
        self.check("报表含 PayPal 一行（渠道 paypal / 方式 PAYPAL）", "PAYPAL", (row or {}).get("method"))

    def transaction_search(self) -> dict:
        """经模拟服务读 Transaction Search 明细（演示用：直接取 token 调 /v1/reporting/transactions，不经后端）。"""
        cid = os.environ.get("PAYPAL_CLIENT_ID") or self.secrets.get("PAYPAL_CLIENT_ID") or "mock_paypal_client_dev"
        secret = os.environ.get("PAYPAL_CLIENT_SECRET") or self.secrets.get("PAYPAL_CLIENT_SECRET") or "mock_paypal_placeholder"
        tok_req = urllib.request.Request(
            f"{self.paypal}/v1/oauth2/token", data=b"grant_type=client_credentials", method="POST",
            headers={"Authorization": "Basic " + base64.b64encode(f"{cid}:{secret}".encode()).decode(),
                     "Content-Type": "application/x-www-form-urlencoded"},
        )
        with urllib.request.urlopen(tok_req, timeout=30) as r:
            token = json.loads(r.read().decode())["access_token"]
        now = dt.datetime.now(dt.timezone.utc)
        q = urllib.parse.urlencode({"start_date": (now - dt.timedelta(hours=2)).strftime("%Y-%m-%dT%H:%M:%S+0000"),
                                    "end_date": (now + dt.timedelta(minutes=5)).strftime("%Y-%m-%dT%H:%M:%S+0000"),
                                    "fields": "all", "page_size": "500"})
        req = urllib.request.Request(f"{self.paypal}/v1/reporting/transactions?{q}", headers={"Authorization": f"Bearer {token}"})
        with urllib.request.urlopen(req, timeout=30) as r:
            body = json.loads(r.read().decode())
        out = {}
        for t in body.get("transaction_details") or []:
            info = t["transaction_info"]
            out[info["transaction_id"]] = {"code": info["transaction_event_code"], "gross": info["transaction_amount"]["value"],
                                           "fee": (info.get("fee_amount") or {}).get("value", "0")}
        return out


def main():
    p = argparse.ArgumentParser(description="迭代 5 切片 5E PayPal 演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--reconcile-day", help="对指定 UTC 日（YYYY-MM-DD，须早于今天）触发 PayPal 对账批次；缺省为昨天")
    args = p.parse_args()
    # 迭代 3 演示的参数：本脚本不用预演与冷静期（固定 dev）
    args.rehearsal_project = args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = None
    args.fast_label = False
    args.keep_risk_counters = True
    if args.reconcile_day:
        try:
            if dt.date.fromisoformat(args.reconcile_day) >= dt.datetime.now(dt.timezone.utc).date():
                p.error("--reconcile-day 须早于今天（UTC）")
        except ValueError:
            p.error("--reconcile-day 格式为 YYYY-MM-DD")
    demo = PayPalDemo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.run()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
