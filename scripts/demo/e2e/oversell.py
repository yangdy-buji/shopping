#!/usr/bin/env python3
"""全场景 E2E · 主链路 07 库存并发（防超卖）。只用于 dev。

场景：新建测试商品（库存 3），6 个买家各买 1 件，先在 PayPal 模拟服务批准付款，再同时提交订单。
核对（结束时下架本次测试商品，E15 测试卫生）：
  - 只有 3 单提交成功，其余 3 单因库存不足失败；
  - 失败的 3 单没有扣款（PayPal 订单未 capture），成功的 3 单已 capture；
  - 库存 available = 0，已售 3 件（locked + committed = 3），不出现负数；
  - 失败买家的结算会话给出缺货提示，不生成订单。

凭据（不写入仓库、不打印）与数据库只读规则同 scripts/demo/iteration-3.py（复用其中的客户端、管理员登录、只读 SQL 与建商品）。
用法：scripts/demo/e2e/oversell.py --totp-file ~/.config/yuanyuan/dev-admin-totp [--buyers 6] [--stock 3]
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import sys
import threading
import urllib.error
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
PAYPAL_MOCK = "http://localhost:12113"

_spec = importlib.util.spec_from_file_location("demo_iteration3", REPO / "scripts" / "demo" / "iteration-3.py")
demo3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo3)  # type: ignore[union-attr]
DemoError = demo3.DemoError
d = demo3.d


class OversellDemo(demo3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.scenario = "07 防超卖"
        self.item: str | None = None

    def cleanup(self):
        """收尾：下架本次测试商品（E15 测试卫生，同 reverse_flows.py）；本脚本不建活动。"""
        if not self.item:
            return
        self.step("收尾：下架本次测试商品（E15）")
        st, _ = self.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": [self.item]}, check=False)
        print(f"  商品 {self.item} 下架：{st}")

    def mock(self, method: str, path: str):
        if not path.startswith("/_mock/"):
            raise DemoError("only paypal-mock control endpoints")
        req = urllib.request.Request(PAYPAL_MOCK + path, data=b"" if method == "POST" else None, method=method)
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read().decode() or "{}")

    def preflight(self):
        self.step("环境检查")
        with urllib.request.urlopen(f"{PAYPAL_MOCK}/_mock/health", timeout=10) as r:
            print(f"  paypal-mock：{r.status}")

    def run(self):
        n, stock = self.args.buyers, self.args.stock
        self.setup_catalog_small(stock)
        self.step(f"{n} 个买家各自加购 1 件、建结算会话、在 PayPal 批准付款")
        buyers = []
        for i in range(n):
            # 各买家收货地址不同（new_buyer 按场景首字母派生门牌号）：待付款配额按账号 / 地址 / 设备计，同一地址最多 3 张待付款单
            self.new_buyer(f"{chr(65 + i)}O")
            b = self.buyer
            b.post("/api/buyer/v1/cart/items", {"offerId": self.item, "quantity": "1"})
            cart = b.get("/api/buyer/v1/cart")
            ids = [c["data"]["cartItemId"] for c in cart["components"].values() if c.get("type") == "line"]
            page = b.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids})
            token = page["components"]["submitBar"]["data"]["submitToken"]
            pay = page["components"]["summary"]["data"]["payAmount"]
            order = b.post(f"/api/buyer/v1/checkout/sessions/{page['sid']}/paypal-order", {"submitToken": token})
            self.mock("POST", f"/_mock/orders/{order['orderId']}/approve")
            buyers.append({"client": b, "page": page, "token": token, "pay": pay, "paypal": order["orderId"]})
        print(f"  已就绪 {len(buyers)} 单，库存 {stock}")

        self.step("同时提交")
        results: list[tuple[int, int, str]] = [None] * n  # type: ignore[list-item]
        gate = threading.Barrier(n)

        def submit(i):
            x = buyers[i]
            gate.wait()
            status, body = x["client"].request(
                "POST",
                f"/api/buyer/v1/checkout/sessions/{x['page']['sid']}/submit",
                {"expectVersion": x["page"]["version"], "submitToken": x["token"], "expectedPayAmount": x["pay"],
                 "paymentMethod": {"methodType": "PAYPAL", "confirmationRef": x["paypal"]}},
                check=False,
            )
            results[i] = (i, status, json.dumps(body)[:200] if not isinstance(body, str) else body[:200])

        threads = [threading.Thread(target=submit, args=(i,)) for i in range(n)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        ok = [r for r in results if r[1] == 200]
        bad = [r for r in results if r[1] != 200]
        for i, status, body in results:
            print(f"  买家 {i}: {status} {body}")
        self.check("提交成功单数 = 库存", stock, len(ok))
        self.check("提交失败单数", n - stock, len(bad))

        self.step("扣款与库存")
        captured = 0
        rows = self.sql(
            "SELECT o.status, COUNT(DISTINCT o.pay_no) FROM pay_order o JOIN trade_order t ON t.parent_order_no = o.parent_order_no "
            f"JOIN order_item i ON i.order_no = t.order_no WHERE i.offer_id = {int(self.item)} GROUP BY o.status"
        )
        print(f"  支付单状态：{rows}")
        for status, count in rows:
            if status == "PAID":
                captured += int(count)
        self.check("扣款成功笔数 = 成功单数", len(ok), captured)
        self.check("失败的提交给出库存不足（不是其他原因）", True, all("STOCK" in r[2] or "INVENTORY" in r[2] or "OUT_OF" in r[2] for r in bad))
        orders = int(self.scalar(f"SELECT COUNT(DISTINCT order_no) FROM order_item WHERE offer_id = {int(self.item)}"))
        self.check("生成订单数 = 成功单数", len(ok), orders)
        s = self.stock(self.item)
        print(f"  库存：{s}")
        self.check("可售 = 0", d(0), s["available"])
        self.check("已占用 + 已扣 = 库存", d(stock), s["locked"] + s["committed"])
        self.check("无负库存", True, min(s.values()) >= 0)

    def setup_catalog_small(self, stock):
        self.step(f"后台准备（后缀 {self.tag}）：仓库、测试商品、设价、入库 {stock}")
        a = self.admin
        self.zip = "08817"
        self.wh = a.post(
            "/api/admin/v1/inventory/warehouses",
            {
                "code": f"OS{self.tag}", "name": f"E2E Oversell NJ {self.tag}", "type": "SELF_OPERATED",
                "operatorType": "PLATFORM", "line1": "1 Main St", "city": "Edison", "state": "NJ", "postalCode": self.zip,
                "timezone": "America/New_York", "cutoffTime": "14:00", "handlingDays": 1, "capabilities": [], "priority": 100,
            },
        )["warehouseId"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"E2E Oversell {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"E2E Oversell Leaf {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"E2eos {self.tag}"})["id"]
        self.item = self.offer(leaf, brand, "OS", f"E2E Oversell Item {self.tag}", 1, "20.00")
        self.inbound(self.item, stock)
        self.wait(lambda: a.get(f"/api/admin/v1/offers/{self.item}")["status"] == "ON_SHELF", 60, "上架")
        print(f"  商品 {self.item} $20.00 × {stock}")


def main():
    p = argparse.ArgumentParser(description="全场景 E2E · 07 防超卖（只用于 dev）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(Path.home() / ".config" / "yuanyuan" / "dev-admin-totp"))
    p.add_argument("--buyers", type=int, default=6)
    p.add_argument("--stock", type=int, default=3)
    args = p.parse_args()
    args.rehearsal_project = args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = None
    args.fast_label = False
    args.keep_risk_counters = True
    demo = OversellDemo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.run()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        try:
            demo.cleanup()
        except (DemoError, urllib.error.URLError) as e:
            print(f"  收尾失败：{e}", file=sys.stderr)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
