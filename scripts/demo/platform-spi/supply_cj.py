#!/usr/bin/env python3
"""平台 SPI 计划 S5 · CJ 接入包演示（只用于 dev，经网关的真实接口；CJ 侧是本机 cj-mock）。

链路：后台登记 CJ 供应商与连接（cj-main，提供方 cj）、供应商虚拟仓 → 目录搜索并入库（S8 的目录接口已部署时；否则按 cj-mock 演示货源登记）
      → 绑定商品（商品只在虚拟仓有货）→ 买家下单支付（子单业务身份 dropship.self.vsmall.2c）
      → 冷静期后履约交接生成采购单（S6）→ 提交循环对 cj-mock 走下单四步与余额付款 → 采购单受理
      → cj-mock 推进到发货（webhook 推到网关 /webhooks/supply/cj/cj-main）→ 采购单已发货 → 买家订单显示已发货与运单号。

开关：inventory.supplier-warehouse、supply.enabled、supply.po.submit、supply.sync、supply.handoff 经管理后台接口打开（留审计），dev 上保持打开。
价格上限用缺省参数（supply.po.max-overrun 0.05，不再临时调大）：核心下单前向 CJ 预询运费，预期总额 = 货款 + 运费，付款前货款与运费
分开判定（平台 SPI S3c，platform-spi #348，解决 #368）；脚本核对参数是缺省值、调用轨迹有 QUOTE:OK、上限含运费、没有 PRICE_ABOVE_MAX 工单。
承运商映射（cj-mock 的 USPS → 平台 USPS）经 S8 的映射接口登记；S8 未部署时买家侧「已发货」一步标「待 S8」。

CJ 供应商可重复使用：连接 id 全局唯一，已有提供方为 cj、连接为 cj-main 的供应商时直接复用它与它的虚拟仓；商品与绑定每次新建，结束时下架。
凭据（不写入仓库、不打印）、只读 SQL 与买家 OTP 同 scripts/demo/iteration-3.py。OTP 每 IP 每小时 20 次：本脚本只建 1 个买家。
用法：python3 -u scripts/demo/platform-spi/supply_cj.py --fast-label [--totp-file ~/.config/yuanyuan/dev-admin-totp]
CJ 沙箱账号到位后：部署配置换成沙箱地址与密钥（docs/runbook/cj-sandbox.md），本脚本的 cj-mock 推进一步改成沙箱 updateStatus（待账号到位后复演）。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import sys
import urllib.error
import urllib.request
from decimal import Decimal
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("demo_iteration3", REPO / "scripts" / "demo" / "iteration-3.py")
demo3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo3)  # type: ignore[union-attr]
DemoError = demo3.DemoError
d = demo3.d

DROPSHIP = "dropship.self.vsmall.2c"
CONNECTION = "cj-main"
FLAGS = ("inventory.supplier-warehouse", "supply.enabled", "supply.po.submit", "supply.sync", "supply.handoff")
OVERRUN = "supply.po.max-overrun"
SUPPLY = "/api/admin/v1/supply"
CJ_MOCK = os.environ.get("CJ_MOCK_URL", "http://localhost:12116")
CJ_PRODUCT, CJ_VARIANT = "CJP-MUG-002", "CJV-MUG-BLUE"
PENDING = 3


class SupplyCjDemo(demo3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.scenario = "S5"
        self.item: str | None = None
        self.order_no: str | None = None
        self.supplier: str | None = None
        self.wh: str | None = None
        self.mapped = False

    # ------------------------------------------------ cj-mock 控制端点

    def mock(self, method: str, path: str, body: dict | None = None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(CJ_MOCK + path, data=data, method=method,
                                     headers={"Content-Type": "application/json"} if data else {})
        with urllib.request.urlopen(req, timeout=20) as r:
            return json.loads(r.read().decode())

    # ------------------------------------------------ 环境

    def flag(self, key: str):
        cur = next((f for f in self.admin.get("/api/admin/v1/system/feature-flags") if f.get("key") == key), None)
        if cur is None:
            raise DemoError(f"功能开关 {key} 不存在")
        if not cur.get("enabled"):
            self.admin.request("PUT", f"/api/admin/v1/system/feature-flags/{key}",
                               {"enabled": True, "rules": cur.get("rules"), "version": cur.get("version"),
                                "reason": "platform-spi S5 CJ supplier demo (dev)"})
            print(f"  打开功能开关 {key}")
        else:
            print(f"  功能开关 {key} 已打开")

    def config(self, key: str):
        return next((c for c in self.admin.get("/api/admin/v1/system/configs") if c.get("key") == key), None)

    def preflight(self):
        self.step("环境检查、功能开关与参数")
        try:
            self.check("cj-mock 健康", True, self.mock("GET", "/_mock/health").get("ok"))
        except (urllib.error.URLError, OSError) as e:
            raise DemoError(f"cj-mock 不可达（{CJ_MOCK}）：{e}")
        has_s6 = self.scalar(
            "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
            "AND table_name = 'delivery_order' AND column_name = 'supplier_po_no'") == "1"
        if not has_s6:
            raise DemoError("dev 尚未部署 S6（履约交接）")
        for f in FLAGS:
            self.flag(f)
        cur = self.config(OVERRUN)
        self.check(f"参数 {OVERRUN} 为缺省值（不临时调大）", "0.05", str(cur.get("value")) if cur else None)
        self.clear_risk_counters()

    # ------------------------------------------------ CJ 供应商、目录入库与绑定

    def cj_supplier(self):
        self.step("CJ 供应商、连接（cj-main）与供应商虚拟仓（已有则复用）")
        for s in self.admin.get(f"{SUPPLY}/suppliers"):
            if s.get("providerCode") != "cj":
                continue
            conns = self.admin.get(f"{SUPPLY}/suppliers/{s['supplierId']}/connections")
            if any(c.get("connectionId") == CONNECTION for c in conns) and s.get("warehouseId"):
                self.supplier, self.wh = s["supplierId"], s["warehouseId"]
                print(f"  复用 CJ 供应商 {s['code']}（{self.supplier}），虚拟仓 {self.wh}")
                break
        else:
            self.wh = self.admin.post(
                "/api/admin/v1/inventory/warehouses",
                {"code": f"CJW{self.tag}", "name": f"Demo CJ US WH {self.tag}", "type": "SUPPLIER",
                 "operatorType": "PLATFORM", "line1": "1 Supplier Way", "city": "Ontario", "state": "CA",
                 "postalCode": "91761", "timezone": "America/Los_Angeles", "cutoffTime": "14:00", "handlingDays": 2,
                 "capabilities": []},
            )["warehouseId"]
            s = self.admin.post(
                f"{SUPPLY}/suppliers",
                {"code": f"CJ{self.tag}", "name": f"Demo CJdropshipping {self.tag}", "providerCode": "cj",
                 "fulfillmentModes": ["DROPSHIP_TO_CONSUMER"], "paymentMode": "PREPAID_WALLET", "defaultShipFrom": "US",
                 "warehouseId": str(self.wh), "slaDays": 3},
            )
            self.supplier = s["supplierId"]
            c = self.admin.post(f"{SUPPLY}/suppliers/{self.supplier}/connections", {"connectionId": CONNECTION})
            self.check("连接登记（部署配置 cj-main，提供方 cj，声明校验通过）", "cj-main cj",
                       f"{c['connectionId']} {c['providerCode']}")
            print(f"  新建 CJ 供应商 {self.supplier}，虚拟仓 {self.wh}")
        st, body = self.admin.request("POST", f"{SUPPLY}/carrier-mappings",
                                      {"supplierId": str(self.supplier), "extCarrierName": "USPS", "carrierCode": "USPS",
                                       "active": True}, check=False)
        self.mapped = st == 200
        print(f"  承运商映射 USPS → USPS：{'已登记' if self.mapped else f'接口不可用（{st}），S8 未部署'}")

    def source_variant(self) -> str:
        self.step("目录搜索并入库（cj-mock 演示货源）")
        st, found = self.admin.request(
            "GET", f"{SUPPLY}/catalog/search?supplierId={self.supplier}&keyword=mug&page=1&pageSize=20", check=False)
        if st == 200:
            item = next((i for i in found["items"] if i["extProductId"] == CJ_PRODUCT), None)
            self.check("目录搜索命中 cj-mock 商品", CJ_PRODUCT, item and item["extProductId"])
            sp = self.admin.post(f"{SUPPLY}/catalog/import", {"supplierId": str(self.supplier), "extProductId": CJ_PRODUCT})
        else:
            print(f"  目录接口不可用（{st}，S8 未部署）：按 cj-mock 演示货源登记（目录端口路径由 CjSupplierFlowIntegrationTest 覆盖）")
            sp = self.admin.post(f"{SUPPLY}/source-products",
                                 {"supplierId": str(self.supplier), "extProductId": CJ_PRODUCT, "title": "Ceramic Coffee Mug 12oz",
                                  "variants": [{"extVariantId": CJ_VARIANT, "cost": "3.10"}]})
        v = next(x for x in sp["variants"] if x["extVariantId"] == CJ_VARIANT)
        return v["sourceVariantId"]

    def catalog(self):
        variant = self.source_variant()
        self.step(f"商品与绑定（后缀 {self.tag}）：商品只绑定 CJ 货源、只在虚拟仓有货")
        a = self.admin
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo S5 Kitchen {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories",
                      {"parentId": root, "name": f"Demo S5 Mugs {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demos5 {self.tag}"})["id"]
        self.item = self.offer(leaf, brand, "MUG", f"Demo CJ Mug {self.tag}", 1, "19.00")
        product = a.get(f"/api/admin/v1/offers/{self.item}").get("productId")
        b = a.post(f"{SUPPLY}/bindings",
                   {"offerId": str(self.item), "productId": str(product), "supplierId": str(self.supplier),
                    "sourceVariantId": str(variant), "packQty": 1, "priority": 1, "warehouseId": str(self.wh)})
        self.check("绑定（虚拟仓 = 供应商虚拟仓）", str(self.wh), b["warehouseId"])
        # cj-mock 推 STOCK webhook（经网关进收件箱，supply.sync 打开时同步虚拟仓可售数）
        r = self.mock("POST", f"/_mock/stock/{CJ_VARIANT}", {"quantity": 60})
        self.check("cj-mock 库存 webhook 推送到网关", 200, r["webhook"].get("status"))
        stock = self.wait(lambda: next((x for x in a.get(f"/api/admin/v1/inventory/stocks?keyword={self.item}")["items"]
                                        if str(x["warehouseId"]) == str(self.wh) and d(x["available"]) > 0), None),
                          90, "虚拟仓可售（库存 webhook 经收件箱同步）", interval=5)
        self.check("虚拟仓可售 = 60 − 安全水位 6", "54", str(d(stock["available"])))
        self.wait(lambda: a.get(f"/api/admin/v1/offers/{self.item}")["status"] == "ON_SHELF", 60, f"offer {self.item} 上架")

    # ------------------------------------------------ 下单 → 采购单 → 受理

    def buy(self):
        self.step("买家下单支付")
        self.new_buyer("SC")
        self.order_no = self.place_and_pay({self.item: 2}, "S5")
        row = self.sql(f"SELECT biz_code, warehouse_id FROM trade_order WHERE order_no = '{self.q(self.order_no)}'")[0]
        self.check("子单业务身份", DROPSHIP, row[0])
        self.check("子单发货仓 = 供应商虚拟仓", str(self.wh), row[1])

    def purchase_order(self) -> str:
        self.step("冷静期后履约交接生成采购单，提交循环对 cj-mock 走下单四步与付款")

        def po():
            rows = self.sql("SELECT po_no, status, provider_code FROM supply_purchase_order "
                            f"WHERE order_no = '{self.q(self.order_no)}' ORDER BY id DESC LIMIT 1")
            return rows[0] if rows and rows[0][1] == "ACCEPTED" else None

        row = self.wait(po, 8 * 60, "采购单受理", interval=10)
        po_no = row[0]
        self.check("采购单提供方 / 状态", "cj ACCEPTED", f"{row[2]} {row[1]}")
        trail = [r[0] for r in self.sql(
            "SELECT CONCAT(c.operation, ':', c.outcome) FROM supply_po_call c JOIN supply_purchase_order p ON p.id = c.po_id "
            f"WHERE p.po_no = '{self.q(po_no)}' ORDER BY c.id")]
        ok = "SUBMIT:AwaitingPayment" in trail and "PAY:PAID" in trail and trail[-1] == "SUBMIT:Accepted"
        self.check("调用轨迹：四步 → 待付款 → 付款 → 受理", True, ok, ok)
        order = self.mock("GET", "/_mock/requests")
        creates = [r for r in order["requests"] if r.get("op") == "shopping/order/createOrderV3" and r.get("orderNumber") == po_no]
        self.check("cj-mock 收到的 createOrderV3（同一单号）", 1, len(creates))
        self.check("先预询运费（QUOTE:OK）", True, "QUOTE:OK" in trail)
        q = self.sql("SELECT shipping_option, quoted_freight, max_acceptable_freight, expected_total, max_acceptable_total, "
                     f"actual_total FROM supply_purchase_order WHERE po_no = '{self.q(po_no)}'")[0]
        goods = sum(Decimal(r[0]) for r in self.sql(
            "SELECT l.expected_unit_cost * l.qty FROM supply_purchase_order_line l JOIN supply_purchase_order p ON p.id = l.po_id "
            f"WHERE p.po_no = '{self.q(po_no)}'"))
        expected = (goods + Decimal(q[1])).quantize(Decimal("0.01"))
        self.check("预期总额 = 货款 + 预询运费", str(expected), q[3], expected == Decimal(q[3]))
        cap_ok = Decimal(q[4]) >= Decimal(q[3]) and Decimal(q[2]) > Decimal(q[1])
        self.check("可接受上限含运费上限", True, f"上限 {q[4]}（运费上限 {q[2]}）", cap_ok)
        blocked = self.scalar("SELECT COUNT(*) FROM supply_exception WHERE type = 'PRICE_ABOVE_MAX' "
                              f"AND ref_id = '{self.q(po_no)}'")
        self.check("没有 PRICE_ABOVE_MAX 工单", "0", blocked)
        print(f"  物流方式 {q[0]}，预询运费 {q[1]}，实付 {q[5]}（cj-mock 应付：货款 + 运费）")
        return po_no

    def ship(self, po_no: str):
        self.step(f"cj-mock 推进到发货（采购单 {po_no}），webhook 经网关进收件箱")
        self.mock("POST", f"/_mock/orders/{po_no}/advance")
        r = self.mock("POST", f"/_mock/orders/{po_no}/advance")
        tracking = r["order"]["trackNumber"]
        self.check("webhook 推送到网关（ORDER、LOGISTIC）", "200 200",
                   " ".join(str(w.get("status")) for w in r["webhooks"]))
        self.wait(lambda: self.scalar(f"SELECT status FROM supply_purchase_order WHERE po_no = '{self.q(po_no)}'") == "SHIPPED",
                  120, "采购单已发货", interval=5)
        self.check("采购单状态", "SHIPPED", self.scalar(f"SELECT status FROM supply_purchase_order WHERE po_no = '{self.q(po_no)}'"))
        return tracking

    def buyer_sees_shipped(self, tracking: str) -> bool:
        self.step("买家订单显示已发货与运单号")
        if not self.mapped:
            issue = self.scalar(f"SELECT supplier_issue FROM delivery_order WHERE supplier_po_no IS NOT NULL "
                                f"AND order_no = '{self.q(self.order_no)}' LIMIT 1")
            print(f"  承运商映射接口未部署（S8）：发货单 supplier_issue = {issue or '-'}，买家侧「已发货」待 S8 后复跑")
            return False
        self.wait(lambda: self.order(self.order_no)["status"] == "SHIPPED", 180, "订单已发货", interval=5)
        self.check("订单状态", "SHIPPED", self.order(self.order_no)["status"])
        t = str(self.buyer.get(f"/api/buyer/v1/orders/{self.order_no}/tracking"))
        self.check("买家追踪信息含运单号", True, tracking in t, tracking in t)
        return True

    def cleanup(self):
        if not self.item:
            return
        self.step("收尾：下架本次测试商品（E15）")
        st, _ = self.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": [self.item]}, check=False)
        print(f"  商品 {self.item} 下架：{st}")


def main():
    p = argparse.ArgumentParser(description="平台 SPI S5 CJ 接入包演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=None)
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help="下单前把冷静期临时调为 1 分钟（结束后恢复）")
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    demo = SupplyCjDemo(args)
    pending = False
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.cj_supplier()
        demo.catalog()
        if args.fast_label:
            demo.step("交接冷静期临时调短（--fast-label）")
            demo.set_cooling(1)
        demo.buy()
        po_no = demo.purchase_order()
        tracking = demo.ship(po_no)
        pending = not demo.buyer_sees_shipped(tracking)
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError, StopIteration) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        for fn, what in ((demo.restore_cooling, "冷静期"),):
            try:
                fn()
            except (DemoError, urllib.error.URLError) as e:
                print(f"  恢复{what}失败，请在管理后台手工恢复：{e}", file=sys.stderr)
        try:
            demo.cleanup()
        except (DemoError, urllib.error.URLError) as e:
            print(f"  收尾失败：{e}", file=sys.stderr)
    rc = demo.report()
    if pending:
        print("\n买家侧「已发货」待 S8（承运商映射接口）部署后复跑：python3 -u scripts/demo/platform-spi/supply_cj.py --fast-label")
        return rc if rc else PENDING
    return rc


if __name__ == "__main__":
    sys.exit(main())
