#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""波次 3 切片 U1 买家资产演示（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录、Mailpit 与守卫：只操作 compose 项目 shop（dev）、数据库只读（SELECT）、密钥不打印。

流程（数据带随机后缀，可重复执行；只用标准库）：
  1. 收藏：添加、重复添加无害、列表带价格、详情页状态、下架后标灰、取消
  2. 最近浏览：记录、合并本地记录（未来时间按现在）、公开卡片接口、清空；拒绝分析类同意后清空且不再记录
  3. 到货通知：有货不能订阅 → 盘点到 0 → 两个买家（都没同意营销）依次订阅 → 后台订阅人数 2 → 盘点补货 → Mailpit 收到到货邮件：
     标题、促销标识、实体地址、退订链接、List-Unsubscribe → 再补货不重发 → 重新订阅后第二封
     （批大小默认 50；分批与售罄停止要等 worker 任务，由集成测试 BuyerAssetIntegrationTest 覆盖）
  4. 邮件一键退订：只退到货通知；再次订阅后偏好重新打开
  5. 隐私：访问请求下载含收藏、最近浏览、到货通知

用法：

    scripts/demo/iteration-6/buyer-assets.py

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、DB_PASSWORD），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import re
import sys
import time
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
ACCOUNT = "/api/buyer/v1/account"


class BuyerAssetDemo(it3.Demo):
    def buyer_client(self, label: str):
        email = f"demo.asset.{label}.{self.tag.lower()}@example.test"
        client = self.buyer_probe()
        sent = client.post("/api/buyer/v1/auth/otp/send", {"email": email})
        code = self.wait(lambda: self.otp_code(email), 30, "验证码邮件")
        client.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code})
        return client, email

    def mails(self, email: str, subject_part: str) -> list[dict]:
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            found = json.loads(r.read().decode()).get("messages") or []
        return [m for m in found if subject_part in m["Subject"]]

    def mail_detail(self, message_id: str) -> tuple[dict, dict]:
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/message/{message_id}", timeout=10) as r:
            body = json.loads(r.read().decode())
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/message/{message_id}/headers", timeout=10) as r:
            headers = json.loads(r.read().decode())
        return body, headers

    def stocktake(self, offer: str, qty: int):
        no = self.admin.post(
            "/api/admin/v1/inventory/adjustments",
            {"requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "STOCKTAKE",
             "lines": [{"offerId": offer, "quantity": str(qty)}]},
        )["adjustmentNo"]
        self.admin.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")

    def stock_row(self, offer: str) -> dict:
        for r in self.admin.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]:
            if r["offerId"] == offer:
                return r
        raise DemoError(f"no stock row for {offer}")

    def wait_stock(self, offer: str, in_stock: bool):
        self.wait(lambda: self.stock_row(offer)["inStock"] == in_stock, 30, f"offer {offer} inStock={in_stock}")

    def setup_items(self):
        self.step(f"后台准备（后缀 {self.tag}）：类目、两个商品，各设价入库上架")
        a = self.admin
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo Asset {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Demo Asset Lamps {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demoasset {self.tag}"})["id"]
        self.lamp_title = f"Demo Lamp {self.tag}"
        self.lamp = self.offer(leaf, brand, "LMP", self.lamp_title, 2, "49.00")
        self.chair = self.offer(leaf, brand, "CHR", f"Demo Chair {self.tag}", 3, "89.00")
        # 新 offer 的 0 库存行建在默认仓
        self.wh = self.stock_row(self.lamp)["warehouseId"]
        for o in (self.lamp, self.chair):
            self.inbound(o, 5)
        for o in (self.lamp, self.chair):
            self.wait(lambda o=o: a.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", 60, f"offer {o} 上架")
        self.lamp_product = self.stock_row(self.lamp)["productId"]
        self.chair_product = self.stock_row(self.chair)["productId"]
        print(f"  台灯 offer {self.lamp}，椅子 offer {self.chair}")

    def run_favorites(self):
        self.step("1 收藏")
        b, _ = self.buyer_client("fav")
        for _ in range(2):
            b.put(f"{ACCOUNT}/favorites/{self.chair_product}")
        page = b.get(f"{ACCOUNT}/favorites")
        item = page["items"][0]["product"]
        self.check("收藏 1 件（重复添加无害）", 1, page["total"])
        self.check("价格", "89.00", item["price"]["amount"])
        state = b.get(f"{ACCOUNT}/product-asset-state?productId={self.chair_product}")
        self.check("详情页状态", True, state["favorited"])
        self.admin.post("/api/admin/v1/offers/off-shelf", {"offerIds": [self.chair]})
        self.check("下架后标灰", False, b.get(f"{ACCOUNT}/favorites")["items"][0]["product"]["available"])
        self.admin.post("/api/admin/v1/offers/on-shelf", {"offerIds": [self.chair]})
        b.request("DELETE", f"{ACCOUNT}/favorites/{self.chair_product}")
        self.check("取消后为空", 0, b.get(f"{ACCOUNT}/favorites")["total"])

    def run_views(self):
        self.step("2 最近浏览")
        b, _ = self.buyer_client("view")
        recorded = b.post(f"{ACCOUNT}/recent-views", {"productId": self.lamp_product})
        self.check("记录（未决定视为未拒绝）", True, recorded["recorded"])
        future = (datetime.now(timezone.utc) + timedelta(days=3)).isoformat().replace("+00:00", "Z")
        b.post(f"{ACCOUNT}/recent-views/merge", {"items": [{"productId": self.chair_product, "viewedAt": future}]})
        items = b.get(f"{ACCOUNT}/recent-views")["items"]
        self.check("合并后最新在前（未来时间按现在）", self.chair_product, items[0]["product"]["productId"])
        self.check("共 2 条", 2, len(items))
        cards = self.buyer_probe().get(f"/api/buyer/v1/catalog/product-cards?productIds={self.lamp_product}")
        self.check("公开卡片接口（游客）", self.lamp_title, cards["items"][0]["title"])
        b.post(
            "/api/buyer/v1/privacy/consents",
            {"visitorId": f"visitor-{self.tag}-a", "analytics": False, "advertising": False, "textVersion": "cookie-v1"},
        )
        self.check("拒绝分析类同意 → 已清空", 0, len(b.get(f"{ACCOUNT}/recent-views")["items"]))
        denied = b.post(f"{ACCOUNT}/recent-views", {"productId": self.lamp_product})
        self.check("之后不再记录", False, denied["recorded"])
        other, _ = self.buyer_client("view2")
        other.post(f"{ACCOUNT}/recent-views", {"productId": self.lamp_product})
        other.request("DELETE", f"{ACCOUNT}/recent-views")
        self.check("买家清空", 0, len(other.get(f"{ACCOUNT}/recent-views")["items"]))

    def subscribe(self, client):
        client.post(f"{ACCOUNT}/stock-alerts", {"productId": self.lamp_product, "offerId": self.lamp})

    def run_alerts(self):
        self.step("3 到货通知")
        first, first_email = self.buyer_client("alert1")
        second, second_email = self.buyer_client("alert2")
        status, _ = first.request(
            "POST", f"{ACCOUNT}/stock-alerts", {"productId": self.lamp_product, "offerId": self.lamp}, check=False
        )
        self.check("有货不能订阅", 422, status)
        self.stocktake(self.lamp, 0)
        self.wait_stock(self.lamp, False)
        self.subscribe(first)
        self.subscribe(second)
        self.check("后台订阅人数", 2, self.stock_row(self.lamp)["stockAlertSubscribers"])
        self.stocktake(self.lamp, 3)
        subject = "is back in stock"
        self.wait(lambda: self.mails(first_email, subject) and self.mails(second_email, subject), 90, "到货邮件")
        detail, headers = self.mail_detail(self.mails(first_email, subject)[0]["ID"])
        text = detail.get("Text", "")
        for part in (self.lamp_title, "promotional email", "asked us to tell you", "/unsubscribe?token=", "utm_campaign=back_in_stock"):
            if part not in text:
                raise DemoError(f"邮件缺少：{part}")
        if "List-Unsubscribe" not in headers or "List-Unsubscribe-Post" not in headers:
            raise DemoError("邮件缺少一键退订头")
        print("  两个未同意营销的买家都收到邮件；正文、页脚、退订头齐全")
        self.check("发完后订阅人数", 0, self.stock_row(self.lamp)["stockAlertSubscribers"])

        self.stocktake(self.lamp, 0)
        self.wait_stock(self.lamp, False)
        self.stocktake(self.lamp, 3)
        self.wait_stock(self.lamp, True)
        time.sleep(5)
        self.check("一次订阅只通知一次", 1, len(self.mails(first_email, subject)))

        self.stocktake(self.lamp, 0)
        self.wait_stock(self.lamp, False)
        self.subscribe(first)
        self.stocktake(self.lamp, 3)
        self.wait(lambda: len(self.mails(first_email, subject)) == 2, 90, "重新订阅后的第二封")
        print("  重新订阅（复用同一行）后收到第二封")
        return first, first_email, headers

    def run_unsubscribe(self, client, headers: dict):
        self.step("4 邮件一键退订")
        url = re.search(r"<([^>]+)>", headers["List-Unsubscribe"][0]).group(1)
        req = urllib.request.Request(
            url, data=b"List-Unsubscribe=One-Click", headers={"Content-Type": "application/x-www-form-urlencoded"}, method="POST"
        )
        with urllib.request.urlopen(req, timeout=10) as r:
            self.check("只退到货通知", "BACK_IN_STOCK_EMAIL", json.loads(r.read().decode())["topic"])
        prefs = {i["key"]: i["optedIn"] for i in client.get(f"{ACCOUNT}/notification-preferences")["items"]}
        self.check("偏好关闭", False, prefs["BACK_IN_STOCK_EMAIL"])
        self.stocktake(self.lamp, 0)
        self.wait_stock(self.lamp, False)
        self.subscribe(client)
        prefs = {i["key"]: i["optedIn"] for i in client.get(f"{ACCOUNT}/notification-preferences")["items"]}
        self.check("再次订阅后偏好打开", True, prefs["BACK_IN_STOCK_EMAIL"])

    def run_privacy(self, client):
        self.step("5 隐私导出")
        client.put(f"{ACCOUNT}/favorites/{self.chair_product}")
        client.post(f"{ACCOUNT}/recent-views", {"productId": self.chair_product})
        no = client.post("/api/buyer/v1/privacy/requests", {"requestId": f"asset-{self.tag}", "type": "ACCESS"})["requestNo"]

        def download():
            status, body = client.request("GET", f"/api/buyer/v1/privacy/requests/{no}/export", check=False)
            return body if status == 200 else None

        export = self.wait(download, 60, "导出可下载")
        self.check("收藏", 1, len(export["favorites"]))
        self.check("最近浏览", 1, len(export["recentlyViewed"]))
        self.check("到货通知", "WAITING", export["stockAlerts"][0]["status"])


def main():
    p = argparse.ArgumentParser(description="波次 3 切片 U1 买家资产演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    demo = BuyerAssetDemo(args)
    started = time.time()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_items()
        demo.run_favorites()
        demo.run_views()
        client, _, headers = demo.run_alerts()
        demo.run_unsubscribe(client, headers)
        demo.run_privacy(client)
    except DemoError as e:
        print(f"\n演示失败：{e}", file=sys.stderr)
        return 1
    failed = [c for c in demo.checks if not c[4]]
    if failed:
        print(f"\n演示失败：{len(failed)} 项不符", file=sys.stderr)
        return 1
    print(f"\n演示通过（{time.time() - started:.0f} 秒）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
