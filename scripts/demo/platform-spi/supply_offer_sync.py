#!/usr/bin/env python3
"""平台 SPI 计划 S10 · 供应商下架 / 成本暂停联动 offer 演示（只用于 dev，经网关的真实接口；CJ 侧是本机 cj-mock）。

链路（复用 S5 演示的 CJ 供应商 cj-main 与虚拟仓）：
  1. 目录入库 cj-mock 货源 CJP-LAMP-001（两个变体），两个新商品各绑一个变体、只在虚拟仓有货 → 库存 webhook 同步可售 → 自动上架
  2. 货源下架：cj-mock 推 VARIANT DELETE（CJV-LAMP-B）→ 虚拟仓清零、offer 下架（原因 SUPPLIER_DELISTED）
  3. 成本暂停：cj-mock 把 CJV-LAMP-W 改价 +20% 推 VARIANT UPDATE → 绑定暂停、虚拟仓清零、offer 下架（SUPPLIER_COST_PAUSED）、
     COST_PAUSED 工单（成本变化与建议价）→ 后台处理工单「重试」= 恢复货源，可售立即恢复、offer 不自动上架 → 运营重新上架
  4. 收尾：cj-mock 改回原价、重新入库货源（变体恢复在售）、下架本次商品

开关：S5 的五个开关加 supply.offer-sync，经管理后台接口打开（留审计），dev 上保持打开。
凭据、只读 SQL 同 scripts/demo/iteration-3.py；本脚本不建买家、不下单（买家不能购买的判定由 SupplierOfferSyncIntegrationTest 覆盖）。
用法：python3 -u scripts/demo/platform-spi/supply_offer_sync.py [--totp-file ~/.config/yuanyuan/dev-admin-totp]
"""

from __future__ import annotations

import argparse
import importlib.util
import sys
import urllib.error
from decimal import Decimal
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("demo_supply_cj", REPO / "scripts" / "demo" / "platform-spi" / "supply_cj.py")
cj = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(cj)  # type: ignore[union-attr]
DemoError = cj.DemoError
d = cj.d

SUPPLY = cj.SUPPLY
FLAGS = cj.FLAGS + ("supply.offer-sync",)
LAMP, DELIST_VID, COST_VID = "CJP-LAMP-001", "CJV-LAMP-B", "CJV-LAMP-W"
COST_FROM, COST_TO = "6.40", "7.68"  # +20%，超过 supply.cost.pause-threshold（0.05）


class SupplyOfferSyncDemo(cj.SupplyCjDemo):
    def __init__(self, args):
        super().__init__(args)
        self.scenario = "S10"
        self.offers: list[str] = []
        self.variants: dict[str, str] = {}

    def preflight(self):
        self.step("环境检查与功能开关")
        try:
            self.check("cj-mock 健康", True, self.mock("GET", "/_mock/health").get("ok"))
        except (urllib.error.URLError, OSError) as e:
            raise DemoError(f"cj-mock 不可达（{cj.CJ_MOCK}）：{e}")
        has = self.scalar("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
                          "AND table_name = 'offer' AND column_name = 'off_shelf_reason'") == "1"
        if not has:
            raise DemoError("dev 尚未部署 S10（offer.off_shelf_reason 不存在）")
        for f in FLAGS:
            self.flag(f)
        # 上一轮中断时 cj-mock 可能停在涨价后的价格：先复位（推一次成本变化，降价不暂停）
        self.mock("POST", f"/_mock/variants/{COST_VID}/price", {"price": float(COST_FROM)})

    def source(self):
        self.step(f"目录入库 cj-mock 货源 {LAMP}（重新入库会把上一轮下架的变体恢复在售）")
        sp = self.admin.post(f"{SUPPLY}/catalog/import", {"supplierId": str(self.supplier), "extProductId": LAMP})
        self.variants = {v["extVariantId"]: v["sourceVariantId"] for v in sp["variants"]}
        self.check("两个变体都已登记", True, DELIST_VID in self.variants and COST_VID in self.variants)
        cost = self.scalar(f"SELECT cost_amount FROM supply_source_variant WHERE id = {int(self.variants[COST_VID])}")
        self.check(f"{COST_VID} 当前成本", COST_FROM, str(Decimal(cost).quantize(Decimal("0.01"))))

    def listed_offer(self, leaf, brand, vid: str, key: str) -> str:
        offer = self.offer(leaf, brand, key, f"Demo S10 Lamp {key} {self.tag}", 2, "29.00")
        product = self.admin.get(f"/api/admin/v1/offers/{offer}").get("productId")
        self.admin.post(f"{SUPPLY}/bindings",
                        {"offerId": str(offer), "productId": str(product), "supplierId": str(self.supplier),
                         "sourceVariantId": str(self.variants[vid]), "packQty": 1, "priority": 1,
                         "warehouseId": str(self.wh)})
        r = self.mock("POST", f"/_mock/stock/{vid}", {"quantity": 60})
        self.check(f"{vid} 库存 webhook 推送到网关", 200, r["webhook"].get("status"))
        self.wait(lambda: self.vw_available(offer) == Decimal("54"), 90, f"offer {offer} 虚拟仓可售 54", interval=5)
        self.wait(lambda: self.admin.get(f"/api/admin/v1/offers/{offer}")["status"] == "ON_SHELF", 60, f"offer {offer} 上架")
        self.offers.append(offer)
        return offer

    def vw_available(self, offer) -> Decimal | None:
        row = next((x for x in self.admin.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]
                    if str(x["warehouseId"]) == str(self.wh)), None)
        return None if row is None else d(row["available"])

    def status_reason(self, offer) -> tuple[str, str]:
        row = self.sql(f"SELECT status, COALESCE(off_shelf_reason, '-') FROM offer WHERE id = {int(offer)}")[0]
        return row[0], row[1]

    def catalog_offers(self):
        self.step(f"商品与绑定（后缀 {self.tag}）：各绑一个 CJ 变体、只在虚拟仓有货")
        a = self.admin
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo S10 Home {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories",
                      {"parentId": root, "name": f"Demo S10 Lamps {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demos10 {self.tag}"})["id"]
        self.delist_offer = self.listed_offer(leaf, brand, DELIST_VID, "DLB")
        self.cost_offer = self.listed_offer(leaf, brand, COST_VID, "CPW")

    def delist(self):
        self.step(f"货源下架：cj-mock 推 VARIANT DELETE（{DELIST_VID}）")
        r = self.mock("POST", f"/_mock/variants/{DELIST_VID}/delist")
        self.check("webhook 推送到网关", 200, r["webhook"].get("status"))
        o = self.delist_offer
        self.wait(lambda: self.status_reason(o)[0] == "OFF_SHELF", 120, f"offer {o} 下架", interval=5)
        self.check("offer 状态 / 下架原因", "OFF_SHELF SUPPLIER_DELISTED", " ".join(self.status_reason(o)))
        self.check("虚拟仓可售清零", "0", str(self.vw_available(o)))
        self.check("货源变体已下架", "DELISTED",
                   self.scalar(f"SELECT status FROM supply_source_variant WHERE id = {int(self.variants[DELIST_VID])}"))

    def cost_pause(self):
        self.step(f"成本暂停：cj-mock 把 {COST_VID} 从 {COST_FROM} 改为 {COST_TO}（+20%）")
        r = self.mock("POST", f"/_mock/variants/{COST_VID}/price", {"price": float(COST_TO)})
        self.check("webhook 推送到网关", 200, r["webhook"].get("status"))
        o = self.cost_offer
        self.wait(lambda: self.status_reason(o)[0] == "OFF_SHELF", 120, f"offer {o} 下架", interval=5)
        self.check("offer 状态 / 下架原因", "OFF_SHELF SUPPLIER_COST_PAUSED", " ".join(self.status_reason(o)))
        self.check("虚拟仓可售清零", "0", str(self.vw_available(o)))
        hold = self.scalar(f"SELECT hold_reason FROM supply_sku_binding WHERE offer_id = {int(o)}")
        self.check("绑定暂停", "COST_PAUSED", hold)
        vid = str(self.variants[COST_VID])
        ticket = self.wait(lambda: next((e for e in self.admin.get(f"{SUPPLY}/exceptions?type=COST_PAUSED&status=OPEN")
                                         if e.get("refType") == "VARIANT" and str(e.get("refId")) == vid), None),
                           60, "COST_PAUSED 工单", interval=3)
        detail = ticket.get("detail") or ""
        self.check("工单写成本变化", True, f"cost {COST_FROM} -> {COST_TO}" in detail, f"cost {COST_FROM} -> {COST_TO}" in detail)
        expect = f"offer {o}: price 29.00, suggested 34.99, taken off shelf"
        self.check("工单写现价与建议价（29.00 × 1.2 → 34.99）", True, expect in detail, expect in detail)

        self.step("后台处理工单「重试」= 恢复货源：可售立即恢复，offer 不自动上架")
        self.admin.post(f"{SUPPLY}/exceptions/{ticket['id']}/resolve",
                        {"version": ticket["version"], "action": "RETRY", "note": "S10 demo: price reviewed"})
        self.wait(lambda: self.vw_available(o) == Decimal("54"), 60, "可售恢复 54", interval=3)
        self.check("绑定暂停已解除", "-",
                   self.scalar(f"SELECT COALESCE(hold_reason, '-') FROM supply_sku_binding WHERE offer_id = {int(o)}"))
        self.check("offer 仍未上架（恢复不自动上架）", "OFF_SHELF", self.status_reason(o)[0])
        self.step("运营沿现有上架接口重新上架")
        res = self.admin.post("/api/admin/v1/offers/on-shelf", {"offerIds": [o]})
        self.check("上架结果", True, str(o) in str(res.get("succeeded", res)), str(o) in str(res))
        self.wait(lambda: self.status_reason(o)[0] == "ON_SHELF", 30, f"offer {o} 上架")
        self.check("上架后原因码清空", "ON_SHELF -", " ".join(self.status_reason(o)))

    def cleanup(self):
        self.step("收尾：cj-mock 复原价格、重新入库货源（变体恢复在售）、下架本次商品")
        try:
            self.mock("POST", f"/_mock/variants/{COST_VID}/price", {"price": float(COST_FROM)})
            if self.supplier:
                self.admin.post(f"{SUPPLY}/catalog/import", {"supplierId": str(self.supplier), "extProductId": LAMP})
        except (DemoError, urllib.error.URLError, OSError) as e:
            print(f"  复原失败：{e}", file=sys.stderr)
        if self.offers:
            st, _ = self.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": self.offers}, check=False)
            print(f"  商品 {', '.join(self.offers)} 下架：{st}")


def main():
    p = argparse.ArgumentParser(description="平台 SPI S10 供应商下架 / 成本暂停联动 offer 演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=None)
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    demo = SupplyOfferSyncDemo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.cj_supplier()
        demo.source()
        demo.catalog_offers()
        demo.delist()
        demo.cost_pause()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError, StopIteration) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        aborted = True
    else:
        aborted = False
    try:
        demo.cleanup()
    except (DemoError, urllib.error.URLError, OSError) as e:
        print(f"  收尾失败：{e}", file=sys.stderr)
    return demo.report(aborted=aborted)


if __name__ == "__main__":
    sys.exit(main())
