#!/usr/bin/env python3
"""平台 SPI 计划 S4 · 人工供应商演示（只用于 dev，经网关的真实接口）。

链路：后台建人工供应商与连接（manual-main）、供应商虚拟仓、货源商品与绑定（商品只在虚拟仓有货）、录入货源库存
      → 买家下单支付（子单业务身份 dropship.self.vsmall.2c）
      → 履约交接生成采购单（S6）→ 后台「人工采购单」接单、录入运单号 → 买家订单显示已发货与追踪信息。

S6（履约交接）合并前：没有交接就没有采购单，而且虚拟仓发货单仍按自营路径在冷静期后自动打单。所以脚本先检测 S6
（发货单表有没有 supplier_po_no 列）：
  - 没有 S6：跑第一段（建数据 → 下单支付 → 核对直发身份与虚拟仓预占），随后在冷静期内取消本单（立即退款，不让自营路径打单），
    第二段标「待 S6」，退出码 3；
  - 有 S6：先把发货设置冷静期临时调为 1 分钟（--fast-label，结束恢复），整段跑完。

人工供应商的数据可重复使用：部署配置只登记了一个人工连接 manual-main（连接 id 全局唯一），已有提供方为 manual、连接为
manual-main 的供应商时直接复用它与它的虚拟仓；商品、货源、绑定每次带随机后缀新建，结束时下架本次商品（E15 测试卫生）。
功能开关 inventory.supplier-warehouse、supply.enabled、supply.po.submit、supply.manual 经管理后台接口打开（留审计），dev 上保持打开。

凭据（不写入仓库、不打印）、只读 SQL 与买家 OTP 同 scripts/demo/iteration-3.py（复用其中的客户端、管理员登录、建商品与下单）。
OTP 每 IP 每小时 20 次：本脚本只建 1 个买家。
用法：python3 -u scripts/demo/platform-spi/supply_manual.py --fast-label [--totp-file ~/.config/yuanyuan/dev-admin-totp]
"""

from __future__ import annotations

import argparse
import importlib.util
import sys
import time
import urllib.error
import uuid
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("demo_iteration3", REPO / "scripts" / "demo" / "iteration-3.py")
demo3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo3)  # type: ignore[union-attr]
DemoError = demo3.DemoError
d = demo3.d

DROPSHIP = "dropship.self.vsmall.2c"
CONNECTION = "manual-main"
# supply.handoff：S6 直发交接开关，关着时第二段等不到采购单（总控 2026-11-19）
FLAGS = ("inventory.supplier-warehouse", "supply.enabled", "supply.po.submit", "supply.manual", "supply.handoff")
SUPPLY = "/api/admin/v1/supply"
MANUAL = "/api/admin/v1/supply/manual"
PENDING_S6 = 3


class SupplyManualDemo(demo3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.scenario = "S4"
        self.item: str | None = None
        self.order_no: str | None = None
        self.supplier: str | None = None
        self.wh: str | None = None
        self.s6 = False

    # ------------------------------------------------ 环境

    def flag(self, key: str):
        cur = next((f for f in self.admin.get("/api/admin/v1/system/feature-flags") if f.get("key") == key), None)
        if cur is None:
            raise DemoError(f"功能开关 {key} 不存在（dev 尚未部署 S4？）")
        if not cur.get("enabled"):
            self.admin.request("PUT", f"/api/admin/v1/system/feature-flags/{key}",
                               {"enabled": True, "rules": cur.get("rules"), "version": cur.get("version"),
                                "reason": "platform-spi S4 manual supplier demo (dev)"})
            print(f"  打开功能开关 {key}")
        else:
            print(f"  功能开关 {key} 已打开")

    def preflight(self):
        self.step("环境检查与功能开关")
        status, _ = self.admin.request("GET", f"{MANUAL}/purchase-orders?tab=AWAITING_ACCEPT", check=False)
        if status == 404:
            raise DemoError("dev 尚未部署 S4（/api/admin/v1/supply/manual 404）")
        for f in FLAGS:
            self.flag(f)
        self.s6 = self.scalar(
            "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
            "AND table_name = 'delivery_order' AND column_name = 'supplier_po_no'") == "1"
        print(f"  履约交接（S6）：{'已部署' if self.s6 else '未部署 → 只跑第一段，第二段标「待 S6」'}")
        self.clear_risk_counters()

    # ------------------------------------------------ 人工供应商、虚拟仓、货源与绑定

    def manual_supplier(self):
        self.step("人工供应商、连接与供应商虚拟仓（已有则复用）")
        for s in self.admin.get(f"{SUPPLY}/suppliers"):
            if s.get("providerCode") != "manual":
                continue
            conns = self.admin.get(f"{SUPPLY}/suppliers/{s['supplierId']}/connections")
            if any(c.get("connectionId") == CONNECTION for c in conns) and s.get("warehouseId"):
                self.supplier, self.wh = s["supplierId"], s["warehouseId"]
                print(f"  复用人工供应商 {s['code']}（{self.supplier}），虚拟仓 {self.wh}")
                return
        self.wh = self.admin.post(
            "/api/admin/v1/inventory/warehouses",
            {"code": f"MSW{self.tag}", "name": f"Demo Manual Supplier WH {self.tag}", "type": "SUPPLIER",
             "operatorType": "PLATFORM", "line1": "1 Supplier Way", "city": "Ontario", "state": "CA", "postalCode": "91761",
             "timezone": "America/Los_Angeles", "cutoffTime": "14:00", "handlingDays": 2, "capabilities": []},
        )["warehouseId"]
        s = self.admin.post(
            f"{SUPPLY}/suppliers",
            {"code": f"MAN{self.tag}", "name": f"Demo Manual Supplier {self.tag}", "providerCode": "manual",
             "fulfillmentModes": ["DROPSHIP_TO_CONSUMER"], "paymentMode": "OFFLINE", "defaultShipFrom": "US",
             "warehouseId": str(self.wh), "slaDays": 2},
        )
        self.supplier = s["supplierId"]
        c = self.admin.post(f"{SUPPLY}/suppliers/{self.supplier}/connections", {"connectionId": CONNECTION})
        self.check("连接登记（部署配置 manual-main，提供方 manual）", "manual-main manual", f"{c['connectionId']} {c['providerCode']}")
        print(f"  新建人工供应商 {self.supplier}，虚拟仓 {self.wh}")

    def catalog(self):
        self.step(f"商品与货源（后缀 {self.tag}）：商品只绑定人工货源、只在虚拟仓有货")
        a = self.admin
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo S4 Home {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories",
                      {"parentId": root, "name": f"Demo S4 Planters {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demos4 {self.tag}"})["id"]
        self.item = self.offer(leaf, brand, "PLT", f"Demo Dropship Planter {self.tag}", 2, "39.00")
        product = a.get(f"/api/admin/v1/offers/{self.item}").get("productId")
        if not product:
            raise DemoError(f"offer {self.item} 没有 productId")
        ext = f"S4V-{self.tag}"
        sp = a.post(f"{SUPPLY}/source-products",
                    {"supplierId": str(self.supplier), "extProductId": f"S4P-{self.tag}", "title": f"Manual planter {self.tag}",
                     "variants": [{"extVariantId": ext, "cost": "12.00"}]})
        variant = sp["variants"][0]["sourceVariantId"]
        b = a.post(f"{SUPPLY}/bindings",
                   {"offerId": str(self.item), "productId": str(product), "supplierId": str(self.supplier),
                    "sourceVariantId": str(variant), "packQty": 1, "priority": 1, "warehouseId": str(self.wh)})
        self.check("绑定（虚拟仓 = 供应商虚拟仓）", str(self.wh), b["warehouseId"])
        r = a.post(f"{MANUAL}/stock", {"supplierId": str(self.supplier), "extVariantId": ext, "available": 20})
        self.check("录入货源库存 20 件 → 同步 1 个绑定", 1, r["syncedBindings"])
        stock = self.wait(lambda: next((x for x in a.get(f"/api/admin/v1/inventory/stocks?keyword={self.item}")["items"]
                                        if str(x["warehouseId"]) == str(self.wh)), None), 30, "虚拟仓库存行")
        self.check("虚拟仓可售 = 20 − 默认安全水位 5", "15", str(d(stock["available"])))
        other = [x for x in a.get(f"/api/admin/v1/inventory/stocks?keyword={self.item}")["items"]
                 if str(x["warehouseId"]) != str(self.wh)]
        self.check("其他仓无货（商品只在虚拟仓有货）", "0", str(sum(d(x["available"]) for x in other)))
        self.wait(lambda: a.get(f"/api/admin/v1/offers/{self.item}")["status"] == "ON_SHELF", 60, f"offer {self.item} 上架")

    # ------------------------------------------------ 下单

    def buy(self):
        self.step("买家下单支付")
        self.new_buyer("SM")
        self.order_no = self.place_and_pay({self.item: 1}, "S4")
        row = self.sql(f"SELECT biz_code, warehouse_id FROM trade_order WHERE order_no = '{self.q(self.order_no)}'")[0]
        self.check("子单业务身份", DROPSHIP, row[0])
        self.check("子单发货仓 = 供应商虚拟仓", str(self.wh), row[1])
        self.check("订单状态（付款后）", "WAIT_SHIP", self.order(self.order_no)["status"])

    # ------------------------------------------------ 第二段：采购单 → 接单 → 运单 → 买家已发货

    def purchase_order(self):
        self.step("等待履约交接生成采购单，并出现在「人工采购单 · 待接单」")

        def found():
            return next((p for p in self.admin.get(f"{MANUAL}/purchase-orders?tab=AWAITING_ACCEPT")
                         if p.get("orderNo") == self.order_no and p.get("stage") == "WAITING_OPERATOR"), None)

        po = self.wait(found, 6 * 60, "采购单等待人工", interval=10)
        self.check("采购单状态 / 进度", "SUBMITTING WAITING_OPERATOR", f"{po['status']} {po['stage']}")
        self.check("列表里收件人已掩码（不含门牌）", True, "Glenarm" not in (po.get("shipToMasked") or ""))
        ship_to = self.admin.get(f"{MANUAL}/purchase-orders/{po['poNo']}/ship-to")
        self.check("查看收件信息（明文，记审计）", "Denver CO", f"{ship_to['city']} {ship_to['state']}")
        return po

    def accept_and_ship(self, po):
        po_no = po["poNo"]
        self.step(f"后台接单并录入运单号（采购单 {po_no}）")
        ext = f"MS-{self.tag}"
        r = self.admin.post(f"{MANUAL}/purchase-orders/{po_no}/accept",
                            {"extOrderId": ext, "actualTotal": {"amount": "11.50", "currency": "USD"}})
        self.check("接单后采购单已受理、实付 = 录入值", "ACCEPTED 11.50", f"{r['status']} {r['actualTotal']['amount']}")
        trail = [r[0] for r in self.sql(
            "SELECT CONCAT(c.operation, ':', c.outcome) FROM supply_po_call c JOIN supply_purchase_order p ON p.id = c.po_id "
            f"WHERE p.po_no = '{self.q(po_no)}' ORDER BY c.id")]
        self.check("调用轨迹：等待人工 → 运营接单 → 包返回受理", True,
                   trail[-2:] == ["OPERATOR:OPERATOR_ACCEPT", "SUBMIT:Accepted"], trail[-2:] == ["OPERATOR:OPERATOR_ACCEPT", "SUBMIT:Accepted"])
        carriers = [c["carrierCode"] for c in self.admin.get(f"{MANUAL}/carriers")]
        carrier = "USPS" if "USPS" in carriers else carriers[0]
        tracking = f"9400{int(time.time()) % 10**10:010d}{uuid.uuid4().int % 10**8:08d}"
        r = self.admin.post(f"{MANUAL}/purchase-orders/{po_no}/ship",
                            {"carrierCode": carrier, "carrierName": f"{carrier} via supplier", "trackingNo": tracking})
        self.check("录入运单号后采购单已发货", "SHIPPED", r["status"])
        return carrier, tracking

    def buyer_sees_shipped(self, carrier, tracking):
        self.step("买家订单显示已发货与追踪信息")
        self.wait(lambda: self.order(self.order_no)["status"] == "SHIPPED", 120, "订单已发货", interval=3)
        self.check("订单状态", "SHIPPED", self.order(self.order_no)["status"])
        buyer_view = str(self.buyer.get(f"/api/buyer/v1/orders/{self.order_no}"))
        self.check("买家订单页显示已发货", True, "SHIPPED" in buyer_view, "SHIPPED" in buyer_view)
        t = self.buyer.get(f"/api/buyer/v1/orders/{self.order_no}/tracking")
        text = str(t)
        self.check("买家追踪信息含运单号", True, tracking in text, tracking in text)
        print(f"  承运商 {carrier}，运单号 {tracking}")

    # ------------------------------------------------ 没有 S6：取消本单

    def cancel_without_s6(self):
        self.step("S6 未部署：冷静期内取消本单（不让自营路径给直发单打单）")
        status, _ = self.buyer.request("POST", f"/api/buyer/v1/orders/{self.order_no}/cancel", {"reason": "changed mind"}, check=False)
        self.check("取消请求", 204, status)
        self.wait(lambda: self.trade_row(self.order_no)["status"] == "CLOSED", 60, "订单关闭")
        t = self.trade_row(self.order_no)
        self.check("子单关闭并全额退款", "CLOSED / FULL", f"{t['status']} / {t['refundStatus']}")
        pos = self.scalar(f"SELECT COUNT(*) FROM supply_purchase_order WHERE order_no = '{self.q(self.order_no)}'")
        self.check("没有履约交接时不生成采购单", "0", pos)

    def cleanup(self):
        if not self.item:
            return
        self.step("收尾：下架本次测试商品（E15）")
        st, _ = self.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": [self.item]}, check=False)
        print(f"  商品 {self.item} 下架：{st}")


def main():
    p = argparse.ArgumentParser(description="平台 SPI S4 人工供应商演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=None)
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help="S6 已部署时下单前把冷静期临时调为 1 分钟（结束后恢复）")
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # iteration-3 的 Demo 读这些参数（本脚本只操作 dev）
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    demo = SupplyManualDemo(args)
    pending = False
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.manual_supplier()
        demo.catalog()
        if demo.s6 and args.fast_label:
            demo.step("自动打单 / 交接冷静期临时调短（--fast-label）")
            demo.set_cooling(1)
        demo.buy()
        if demo.s6:
            po = demo.purchase_order()
            carrier, tracking = demo.accept_and_ship(po)
            demo.buyer_sees_shipped(carrier, tracking)
        else:
            demo.cancel_without_s6()
            pending = True
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError, StopIteration) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        try:
            demo.restore_cooling()
        except DemoError as e:
            print(f"  恢复发货设置失败，请在管理后台手工恢复冷静期：{e}", file=sys.stderr)
        try:
            demo.cleanup()
        except (DemoError, urllib.error.URLError) as e:
            print(f"  收尾失败：{e}", file=sys.stderr)
    rc = demo.report()
    if pending:
        print("\n第二段（采购单 → 接单 → 运单 → 买家已发货）待 S6 合并部署后复跑：python3 -u scripts/demo/platform-spi/supply_manual.py --fast-label")
        return rc if rc else PENDING_S6
    return rc


if __name__ == "__main__":
    sys.exit(main())
