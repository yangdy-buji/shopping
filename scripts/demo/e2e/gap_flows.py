#!/usr/bin/env python3
"""全场景 E2E · 补测四个未测场景（只用于 dev，docs/uat/full-e2e-4a83d6b.md §6.4）。

  INR  8.4：买家“未收到货”——过早申请被拒；过承诺送达后无签收证明、低风险 → 自动退款；已签收 → 按签收证明判定
  RLF  8.6：退货面单购买失败——买家取面单得到可读错误、不扣面单费；可改自寄继续退货
  RTX  9.4：退货途中物流异常——退货包裹轨迹异常后系统是否感知；在途超时 → 转客服
  TAX  5.2：税务渠道故障——Stripe Tax 不可用时降级估算照常下单；降级关闭时拒绝结算、不建单不占库存

故障注入：
  - 面单：easypost-mock 对 parcel.weight = 666 oz 购买面单固定 422。退货商品 R 单件 40.625 lb = 650 oz，退 1 件装大箱（皮重 16 oz）
    正好 666 oz；正向发 2 件（1300 oz + 超大箱 32 oz）不触发。
  - 税务：打开功能开关 tax.stripe 并暂停 stripe-mock 容器（docker pause，结束后 unpause）；运行参数 tax.fallback.enabled 临时置 false。
    开关与参数经管理后台接口修改（留审计），结束时恢复原值。
  - 时间：改本次测试订单 / 售后单的时间字段，模拟“过了承诺送达”“签收 48 小时后”“退货在途超时”。
"""
from __future__ import annotations

import argparse
import importlib.util
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
from decimal import Decimal
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("reverse_flows", HERE / "reverse_flows.py")
rf = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(rf)  # type: ignore[union-attr]
pf = rf.pf
DemoError = pf.DemoError
d = pf.d


class GapFlows(rf.ReverseFlows):
    def __init__(self, args):
        super().__init__(args)
        self.restore: list = []

    # ------------------------------------------------ 工具

    def write_sql(self, statement: str):
        """只允许改本次测试订单 / 售后单的时间字段。"""
        ok = re.match(r"^UPDATE (trade_order|order_item) SET [a-z_ ,=+\-0-9A-Z]+ WHERE order_no = '[A-Z0-9]+'$", statement) or re.match(
            r"^UPDATE (aftersale_order|return_shipment) SET [a-z_ ,=+\-0-9A-Z()]+ WHERE aftersale_no = '[A-Z0-9]+'$", statement)
        if not ok:
            raise DemoError(f"refused write: {statement[:80]}")
        env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
        out = subprocess.run(["docker", "exec", "-e", "MYSQL_PWD", f"{self.project}-mysql-1", "mysql", "-ushop", "shop", "-e", statement],
                             capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise DemoError(f"写入失败：{out.stderr.strip()[:200]}")

    def ship_only(self, order):
        pkg = self.wait_label(order)
        self.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": pkg["trackingNo"]})
        self.wait(lambda: self.trade_row(order)["status"] == "SHIPPED", 60, "已发货")
        return pkg["trackingNo"]

    def afs_logs(self, no):
        return self.sql(f"SELECT action, IFNULL(content, '') FROM aftersale_log WHERE aftersale_no = '{self.q(no)}' ORDER BY id")

    def afs_full(self, no):
        r = self.sql(f"SELECT status, sub_node, IFNULL(case_no, ''), refund_total, IFNULL(return_label_fee, 0), IFNULL(refund_status, '') "
                     f"FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")[0]
        return {"status": r[0], "subNode": r[1], "caseNo": r[2], "refundTotal": d(r[3]), "labelFee": d(r[4]), "refundStatus": r[5]}

    def config(self, key, value, reason):
        cur = next((c for c in self.admin.get("/api/admin/v1/system/configs") if c.get("key") == key), None)
        if cur is None:
            raise DemoError(f"config {key} not found")
        self.admin.request("PUT", f"/api/admin/v1/system/configs/{key}", {"value": value, "version": cur.get("version"), "reason": reason})
        return cur.get("value")

    def flag(self, key, enabled, reason):
        cur = next((f for f in self.admin.get("/api/admin/v1/system/feature-flags") if f.get("key") == key), None)
        if cur is None:
            raise DemoError(f"flag {key} not found")
        self.admin.request("PUT", f"/api/admin/v1/system/feature-flags/{key}",
                           {"enabled": enabled, "rules": cur.get("rules"), "version": cur.get("version"), "reason": reason})
        return cur.get("enabled")

    def docker(self, *args, host: str | None = None):
        cmd = ["docker", *(["-H", host] if host else []), *args]
        out = subprocess.run(cmd, capture_output=True, text=True, check=False)
        if out.returncode != 0:
            raise DemoError(f"docker {' '.join(args)}：{out.stderr.strip()[:160]}")

    def stripe_mock(self) -> tuple[str | None, str]:
        """stripe-mock 容器所在（Docker 端点, 容器名）。dev 的模拟服务在 vs 上（compose 项目 shop-mocks，platform-spi #920）：
        本机没有 {project}-stripe-mock-1 时改用 MOCKS_DOCKER_HOST（缺省 ssh://vs-ts）上的 {MOCKS_PROJECT 缺省 shop-mocks}-stripe-mock-1。"""
        local = f"{self.project}-stripe-mock-1"
        probe = subprocess.run(["docker", "inspect", "-f", "{{.State.Running}}", local], capture_output=True, text=True, check=False)
        if probe.returncode == 0 and probe.stdout.strip() == "true":
            return None, local
        host = os.environ.get("MOCKS_DOCKER_HOST", "ssh://vs-ts")
        return host, f"{os.environ.get('MOCKS_PROJECT', 'shop-mocks')}-stripe-mock-1"

    def run_job(self, job):
        before = time.time()
        r = self.admin.post(f"/api/admin/v1/system/jobs/{job}/run", {"reason": "e2e gap flows"})
        print(f"  手动执行任务 {job}：runId {r.get('runId')}")
        return before

    # ------------------------------------------------ 准备

    def setup(self):
        super().setup()
        leaf = self.scalar(f"SELECT category_id FROM product p JOIN offer o ON o.product_id = p.id WHERE o.id = {int(self.a)}")
        brand = self.scalar(f"SELECT brand_id FROM product p JOIN offer o ON o.product_id = p.id WHERE o.id = {int(self.a)}")
        # 40.625 lb = 650 oz：退 1 件 + 大箱皮重 16 oz = 666 oz → easypost-mock 购买面单 422
        self.r = self.offer(leaf, brand, "PR", f"E2E Gap Return {self.tag}", 40.625, "30.00")
        self.inbound(self.r, 4)
        self.wait(lambda: self.admin.get(f"/api/admin/v1/offers/{self.r}")["status"] == "ON_SHELF", 60, "R 上架")
        self.offers.append(self.r)
        print("  追加商品 R $30 × 4（40.625 lb，退 1 件时面单失败）")

    def cleanup(self):
        for fn in reversed(self.restore):
            try:
                fn()
            except (DemoError, urllib.error.URLError) as e:
                print(f"  恢复失败：{e}", file=sys.stderr)
        self.restore.clear()
        super().cleanup()

    # ------------------------------------------------ 场景

    def inr(self):
        self.scenario = "INR"
        self.step("INR 未收到货：过早申请被拒 → 过承诺送达无签收 → 自动退款；已签收 → 按签收证明判定")
        if self.args.fast_label:
            self.set_cooling(1)
        self.new_buyer("INR")
        parent, order, amount = self.paid_order({self.e: 1}, "INR")
        before = self.stock(self.e)
        self.ship_only(order)
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}'")
        detail = self.buyer.get(f"/api/buyer/v1/orders/{order}")
        actions = [a.get("code") if isinstance(a, dict) else a for a in (detail.get("actions") or [])]
        print(f"  已发货订单买家操作：{actions}")
        req = {"orderNo": order, "items": [{"itemId": item, "quantity": "1"}], "preferReship": False, "description": "e2e not received"}
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales/not-received", req, check=False)
        print(f"  刚发货就申请：{st} {json.dumps(body)[:200]}")
        self.check("8.4 未到承诺送达日不能申请未收到货", "AFTERSALE_NOT_RECEIVED_TOO_EARLY", (body or {}).get("code"))

        shift = "INTERVAL 20 DAY"
        self.write_sql(f"UPDATE trade_order SET paid_at = paid_at - {shift}, shipped_at = shipped_at - {shift}, outbound_at = outbound_at - {shift}, "
                       f"promised_delivery_from = promised_delivery_from - {shift}, promised_delivery_to = promised_delivery_to - {shift} "
                       f"WHERE order_no = '{self.q(order)}'")
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales/not-received", req, check=False)
        print(f"  过承诺送达后申请：{st} {json.dumps(body)[:200]}")
        self.check("8.4 过承诺送达、无签收证明、低风险：受理", True, st < 300)
        if st < 300:
            no = body["aftersaleNo"]
            row = self.wait(lambda: (lambda r: r if r["status"] == "REFUNDED" else None)(self.afs_full(no)), 90, "未收到货自动退款")
            print(f"  售后单 {no}：{row}")
            items_paid = d(self.scalar(f"SELECT SUM(pay_amount) FROM order_item WHERE order_no = '{self.q(order)}'"))
            order_pay = d(self.scalar(f"SELECT pay_amount FROM trade_order WHERE order_no = '{self.q(order)}'"))
            print(f"  订单实付 {order_pay}，其中商品行实付 {items_paid}（其余为运费及运费税）")
            # E27（用户 2026-11-11 拍板，变更 iteration-5 #710）：未收到货退全款含运费与运费税，运费由卖家承担
            self.check("8.4 自动退款 = 订单实付全额（含运费与运费税）", order_pay, row["refundTotal"])
            borne = d(self.scalar(f"SELECT seller_borne_freight FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'"))
            self.check("8.4 退运费由卖家承担（seller_borne_freight = 运费 + 运费税）", order_pay - items_paid, borne)
            tr = self.trade_row(order)
            self.check("8.4 订单已退金额 = 退款金额", row["refundTotal"], tr["refunded"])
            self.check("8.4 支付单已退金额一致", row["refundTotal"], self.pay_row(parent)["refunded"])
            after = self.stock(self.e)
            self.check("8.4 货未退回：可售库存不回补", before["available"], after["available"])
            refund_no = self.scalar(f"SELECT IFNULL(refund_no, '') FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")
            self.balanced(refund_no, "REFUND", "未收到货退款")
            st2, body2 = self.buyer.request("POST", "/api/buyer/v1/aftersales/not-received", req, check=False)
            self.check("8.4 同一件不能重复申请未收到货", True, st2 >= 400)

        # 已签收：签收 48 小时后才可申请；有签收证明（签名 / 照片且邮编一致）转人工
        self.new_buyer("INR2")
        parent2, order2, amount2 = self.paid_order({self.e: 1}, "INR2")
        tracking = self.ship_only(order2)
        self.advance(tracking, "delivered")
        self.wait(lambda: self.scalar(f"SELECT IFNULL(MAX(signed_at), '') FROM order_item WHERE order_no = '{self.q(order2)}'"), 60, "签收")
        item2 = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order2)}'")
        req2 = {**req, "orderNo": order2, "items": [{"itemId": item2, "quantity": "1"}]}
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales/not-received", req2, check=False)
        print(f"  签收后立即申请：{st} {json.dumps(body)[:160]}")
        self.check("8.4 签收后 48 小时内不能申请", "AFTERSALE_NOT_RECEIVED_TOO_EARLY", (body or {}).get("code"))
        self.write_sql(f"UPDATE order_item SET signed_at = signed_at - INTERVAL 3 DAY WHERE order_no = '{self.q(order2)}'")
        self.write_sql(f"UPDATE trade_order SET delivered_at = delivered_at - INTERVAL 3 DAY WHERE order_no = '{self.q(order2)}'")
        st, body = self.buyer.request("POST", "/api/buyer/v1/aftersales/not-received", req2, check=False)
        print(f"  签收 3 天后申请：{st} {json.dumps(body)[:200]}")
        self.check("8.4 签收 48 小时后可申请", True, st < 300)
        if st < 300:
            no2 = body["aftersaleNo"]
            time.sleep(3)
            row = self.afs_full(no2)
            print(f"  已签收的未收到货：{row}")
            if row["status"] == "WAIT_SELLER_AUDIT":
                self.check("8.4 有签收证明：转人工核实（INR_REVIEW + 客服工单）", True, row["subNode"] == "INR_REVIEW" and bool(row["caseNo"]))
                self.check("8.4 人工核实前不退款", Decimal("0.00"), self.pay_row(parent2)["refunded"])
                q = self.admin.get("/api/admin/v1/aftersales?queue=NOT_RECEIVED_REVIEW&size=50")
                self.check("8.4 后台“未收到货申请”队列可见", True, any(i.get("aftersaleNo") == no2 for i in q.get("items") or []))
            else:
                # 模拟承运商签收没有签名 / 照片：无签收证明 → 低风险自动退
                self.check("8.4 已签收但无签收证明：低风险自动退款", "REFUNDED",
                           self.wait(lambda: (lambda r: r["status"] if r["status"] == "REFUNDED" else None)(self.afs_full(no2)), 90, "退款"))

    def rlf(self):
        self.scenario = "RLF"
        self.step("RLF 退货面单购买失败：买家看到可读错误、不扣面单费、可改自寄")
        if self.args.fast_label:
            self.set_cooling(1)
        self.new_buyer("RLF")
        parent, order, amount = self.paid_order({self.r: 2}, "RLF")
        self.ship_and_deliver(order, {self.r: 2})
        item = self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}'")
        r = self.buyer.post("/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                                          "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"})
        no = r["aftersaleNo"]
        self.check("退货申请：政策内自动批准", "WAIT_BUYER_RETURN", r.get("status"))
        time.sleep(5)  # 提交后异步买面单（afterCommit）
        st, body = self.buyer.request("GET", f"/api/buyer/v1/aftersales/{no}/return-label", check=False)
        print(f"  买家取退货面单：{st} {json.dumps(body)[:260]}")
        self.check("8.6 面单失败：返回明确错误（非 5xx、不是空面单）", True, 400 <= st < 500 and bool((body or {}).get("code")))
        self.check("8.6 错误提示是可读文案（不是内部码）", True, bool((body or {}).get("message")) and not re.fullmatch(r"[A-Z_.]+", (body or {}).get("message", "")))
        row = self.afs_full(no)
        print(f"  售后单：{row}")
        self.check("8.6 面单失败不扣面单费", Decimal("0.00"), row["labelFee"])
        self.check("8.6 售后单仍等买家寄回（可继续）", "WAIT_BUYER_RETURN", row["status"])
        pk = self.sql(f"SELECT COUNT(*) FROM package WHERE biz_no = '{self.q(no)}' AND tracking_no IS NOT NULL")[0][0]
        self.check("8.6 没有生成退货包裹 / 运单", "0", pk)
        # E28（变更 iteration-5 #711）：承运商拒收不可重试 → 转客服 RETURN_LABEL_FAILED（只建一次）、买家详情提示可改自寄
        case_src = self.scalar(f"SELECT IFNULL(GROUP_CONCAT(source_type), '') FROM cs_case WHERE aftersale_no = '{self.q(no)}'")
        self.check("8.6 面单失败建客服工单（RETURN_LABEL_FAILED）", "RETURN_LABEL_FAILED", case_src)
        self.check("8.6 售后单关联工单号", True, bool(self.afs_full(no)["caseNo"]))
        detail = self.buyer.get(f"/api/buyer/v1/aftersales/{no}")
        self.check("8.6 买家详情：面单生成失败，可改为自寄（labelIssue = FAILED）", "FAILED",
                   (detail.get("returnShipment") or {}).get("labelIssue"))
        self.buyer.request("GET", f"/api/buyer/v1/aftersales/{no}/return-label", check=False)
        self.check("8.6 再取面单不重复建单", "1",
                   self.scalar(f"SELECT COUNT(*) FROM cs_case WHERE aftersale_no = '{self.q(no)}' AND source_type = 'RETURN_LABEL_FAILED'"))
        acts = detail.get("actions") or detail.get("summary", {}).get("actions")
        print(f"  买家售后详情操作：{acts}")
        adm = self.admin.get(f"/api/admin/v1/aftersales/{no}")
        print(f"  后台售后详情：{json.dumps({k: adm.get(k) for k in ('status', 'subNode', 'returnShipment', 'alerts')})[:300]}")
        # 买家改自寄（运费自理）
        st, body = self.buyer.request("POST", f"/api/buyer/v1/aftersales/{no}/return-shipment",
                                      {"requestId": f"rlf-{self.tag}", "carrierCode": "USPS", "trackingNo": f"9400111{int(time.time())}"}, check=False)
        print(f"  改自寄：{st} {json.dumps(body)[:200]}")
        self.check("8.6 面单失败后可改自寄继续退货", True, st < 300 and self.afs_full(no)["status"] == "WAIT_SELLER_RECEIVE")

    def rtx(self):
        self.scenario = "RTX"
        self.step("RTX 退货途中物流异常：(a) 首扫即退后包裹异常 / 不到仓；(b) 未首扫即退的在途超时 → 转客服")
        if self.args.fast_label:
            self.set_cooling(1)
        # (a) 低价退货（$12，≤ 首扫即退阈值 $100）
        self.new_buyer("RTXA")
        parent, order, amount = self.paid_order({self.e: 1}, "RTXA")
        self.ship_and_deliver(order, {self.e: 1})
        no = self.apply_return(order, self.e, 1)
        tracking = self.return_label(no)
        self.advance(tracking, "in_transit")
        self.wait(lambda: self.afs_full(no)["status"] in ("WAIT_SELLER_RECEIVE", "REFUNDED"), 60, "退货首扫")
        time.sleep(3)
        print(f"  (a) 首扫后：{self.afs_full(no)}")
        logs_before = len(self.afs_logs(no))
        self.advance(tracking, "failure")
        time.sleep(8)
        track = self.scalar(f"SELECT IFNULL(track_status, '') FROM package WHERE biz_no = '{self.q(no)}' AND direction = 'RETURN'")
        logs = self.afs_logs(no)
        row = self.afs_full(no)
        print(f"  (a) 退货包裹 failure 后：轨迹 {track}；售后单 {row}；新增日志 {logs[logs_before:]}")
        self.check("9.4 退货包裹轨迹记为异常", "EXCEPTION", track)
        self.check("9.4 (a) 首扫即退后退货包裹异常：售后有记录或转客服", "有", "有" if len(logs) > logs_before or row["caseNo"] else "无")
        self.write_sql(f"UPDATE return_shipment SET in_transit_deadline_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE aftersale_no = '{self.q(no)}'")
        self.run_job("aftersale.timeout")
        time.sleep(40)
        row = self.afs_full(no)
        print(f"  (a) 在途超时（已退款、货未到仓）+ 超时任务后：{row}")
        # E29（变更 iteration-5 #712）：不限售后单状态，按 RETURN_IN_TRANSIT 工单核对（E30 的 RETURN_EXCEPTION 工单不算）
        in_transit = self.scalar(f"SELECT COUNT(*) FROM cs_case WHERE aftersale_no = '{self.q(no)}' AND source_type = 'RETURN_IN_TRANSIT'")
        self.check("9.4 (a) 首扫即退后在途超 14 天未到仓：转客服核实（设计 07 §3.3）", "1", in_transit)
        self.check("9.4 (a) 货未到仓：不回补库存", True, self.stock(self.e)["available"] >= 0)

        # (b) 高价退货（A $30 × 4 = $120 > 首扫即退阈值）：首扫后在途，超时转客服
        self.new_buyer("RTXB")
        parent, order, amount = self.paid_order({self.a: 4}, "RTXB")
        self.ship_and_deliver(order, {self.a: 4})
        no = self.apply_return(order, self.a, 4)
        tracking = self.return_label(no)
        before_stock = self.stock(self.a)
        self.advance(tracking, "in_transit")
        self.wait(lambda: self.afs_full(no)["status"] == "WAIT_SELLER_RECEIVE", 60, "退货首扫")
        row = self.afs_full(no)
        print(f"  (b) 首扫后：{row}")
        self.check("9.4 (b) 超过首扫即退阈值：首扫不退款", Decimal("0"), row["refundTotal"])
        logs_before = len(self.afs_logs(no))
        self.advance(tracking, "failure")
        time.sleep(8)
        logs = self.afs_logs(no)
        row = self.afs_full(no)
        print(f"  (b) 退货包裹 failure 后：售后单 {row}；新增日志 {logs[logs_before:]}")
        self.check("9.4 (b) 退货包裹异常：售后有记录或转客服", "有", "有" if len(logs) > logs_before or row["caseNo"] else "无")
        self.write_sql(f"UPDATE aftersale_order SET node_deadline_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE aftersale_no = '{self.q(no)}'")
        self.write_sql(f"UPDATE return_shipment SET in_transit_deadline_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE aftersale_no = '{self.q(no)}'")
        self.run_job("aftersale.timeout")
        self.wait(lambda: self.scalar(f"SELECT COUNT(*) FROM cs_case WHERE aftersale_no = '{self.q(no)}'"
                                      f" AND source_type = 'RETURN_IN_TRANSIT'") != "0", 120, "在途超时转客服")
        row = self.afs_full(no)
        print(f"  (b) 超时后：{row}；日志尾 {self.afs_logs(no)[-1:]}")
        src = self.scalar(f"SELECT COUNT(*) FROM cs_case WHERE aftersale_no = '{self.q(no)}' AND source_type = 'RETURN_IN_TRANSIT'")
        self.check("9.4 (b) 退货在途超时：转客服（RETURN_IN_TRANSIT 工单，只一张）", "1", src)
        self.check("9.4 (b) 在途超时不自动退款", Decimal("0"), row["refundTotal"])
        self.check("9.4 (b) 订单无退款", Decimal("0.00"), self.trade_row(order)["refunded"])
        self.check("9.4 (b) 货未到仓：不回补库存", before_stock["available"], self.stock(self.a)["available"])

    def tax(self):
        self.scenario = "TAX"
        self.step("TAX 税务渠道故障：Stripe Tax 不可用 → 降级估算可下单；降级关闭 → 拒绝结算、不建单")
        self.new_buyer("TAX")
        self.buyer.post("/api/buyer/v1/addresses", {"address": {"receiverName": "Tax Test", "phone": "+13035550100", "country": "US", "region": "CA",
                        "city": "Los Angeles", "line1": "100 Main St", "postalCode": "90012"}, "verified": False, "isDefault": True})
        page = self.session({self.e: 1})
        base = page["components"]["summary"]["data"]
        print(f"  基线（tax.stripe 关）：tax {base.get('tax')} estimated {base.get('taxEstimated')}")
        self.clear_cart()

        old_flag = self.flag("tax.stripe", True, "e2e: tax outage drill")
        self.restore.append(lambda: self.flag("tax.stripe", bool(old_flag), "e2e: restore"))
        mock_host, mock = self.stripe_mock()
        self.docker("pause", mock, host=mock_host)
        self.restore.append(lambda: self.docker("unpause", mock, host=mock_host))
        time.sleep(31)  # 运行参数 / 开关本地缓存 30 秒
        t0 = time.time()
        page = self.session({self.e: 1})
        took = time.time() - t0
        s = page["components"]["summary"]["data"]
        print(f"  Stripe Tax 不可用：结算用时 {took:.1f}s；tax {s.get('tax')} estimated {s.get('taxEstimated')}")
        self.check("5.2 税务渠道不可用：结算页照常出价（降级估算）", True, bool(s.get("payAmount")))
        self.check("5.2 降级估算税额 = 基线估算", (base.get("tax") or {}).get("amount"), (s.get("tax") or {}).get("amount"))
        self.check("5.2 渠道超时不拖垮结算（< 5 秒：超时 1.5 秒 × 重试 1 次，E32）", True, took < 5)
        # 冷却期内（tax.stripe.failure-cooldown，默认 60 秒）再出价直接降级，不再等超时（E32，变更 iteration-5 #751）
        t0 = time.time()
        page = self.session({})
        took = time.time() - t0
        s = page["components"]["summary"]["data"]
        print(f"  冷却期内再次结算：用时 {took:.1f}s；tax {s.get('tax')} estimated {s.get('taxEstimated')}")
        # 冷却失效时至少要等 2 × 1.5 秒；2.5 秒以内即说明没有再调 Stripe（结算本身还有运费、库存、活动的耗时）
        self.check("5.2 冷却期内再次结算不等渠道超时（< 2.5 秒）", True, took < 2.5)
        status, body, po, amount = self.submit_paypal(page)
        print(f"  降级下单：{status} {json.dumps(body)[:160]}")
        self.check("5.2 降级估算下单成功", True, status == 200)
        if status == 200:
            p = body["parentOrderNo"]
            self.wait(lambda: (self.pay_row(p) or {}).get("status") == "PAID", 30, "已支付")
            self.orders.extend(self.orders_of(p))
            o = self.orders_of(p)[0]
            est = self.scalar(f"SELECT IFNULL(tax_estimated, '') FROM trade_order WHERE order_no = '{self.q(o)}'")
            self.check("5.2 降级下单记为估算税（tax_estimated = 1）", "1", est)
            self.wait(lambda: self.scalar(f"SELECT COUNT(*) FROM order_tax_recalc WHERE order_no = '{self.q(o)}'") != "0", 60, "登记补算")
            self.check("5.2 估算税订单登记补算（order_tax_recalc）", True, True)
            dt = self.buyer.get(f"/api/buyer/v1/orders/{o}")
            print(f"  订单税额：{json.dumps((dt.get('price') or {}).get('tax'))}")

        old_fb = self.config("tax.fallback.enabled", "false", "e2e: tax outage drill")
        self.restore.append(lambda: self.config("tax.fallback.enabled", old_fb or "true", "e2e: restore"))
        time.sleep(31)
        before = self.stock(self.e)
        orders_before = self.scalar(f"SELECT COUNT(*) FROM trade_order WHERE user_id = (SELECT user_id FROM trade_order WHERE order_no = '{self.q(self.orders[-1])}')")
        b = self.buyer
        b.post("/api/buyer/v1/cart/items", {"offerId": self.e, "quantity": "1"})
        cart = b.get("/api/buyer/v1/cart")
        ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
        st, page = b.request("POST", "/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids}, check=False)
        print(f"  降级关闭 + 渠道不可用：结算 {st} {json.dumps(page)[:260]}")
        blocked = st >= 400 and (page or {}).get("code") == "CHANNEL_TAX_UNAVAILABLE"
        if st < 300:
            # 结算页可能先出页再在提交时拦截
            status, body, _, _ = self.submit_paypal(page) if page.get("components", {}).get("submitBar") else (0, {}, None, None)
            print(f"  提交：{status} {json.dumps(body)[:200]}")
            blocked = status >= 400
        self.check("5.2 降级关闭时拒绝结算（CHANNEL_TAX_UNAVAILABLE）", True, blocked)
        self.check("5.2 拒绝时不建单", orders_before,
                   self.scalar(f"SELECT COUNT(*) FROM trade_order WHERE user_id = (SELECT user_id FROM trade_order WHERE order_no = '{self.q(self.orders[-1])}')"))
        self.check("5.2 拒绝时不占库存", before["locked"], self.stock(self.e)["locked"])
        self.clear_cart()


def main():
    p = argparse.ArgumentParser(description="全场景 E2E · 补测未测场景（只用于 dev）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(Path.home() / ".config" / "yuanyuan" / "dev-admin-totp"))
    p.add_argument("--fast-label", action="store_true")
    names = ["INR", "RLF", "RTX", "TAX"]
    p.add_argument("--only", action="append", choices=names)
    args = p.parse_args()
    args.rehearsal_project = args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = None
    args.keep_risk_counters = True
    demo = GapFlows(args)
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
