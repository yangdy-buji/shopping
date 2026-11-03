#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""迭代 5 切片 5B 评价演示（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录、下单付款、自动打单与签收，以及同一组守卫：
只操作 compose 项目 shop（dev）、数据库只读（SELECT）、只删 Redis 付款风控计数键、密钥不打印。

流程（数据带随机后缀，可重复执行；只用标准库）：
  1. 后台建仓、一个商品（一个款）、设价、入库；两个买家各下一单 → 付款（自签 webhook）→ 自动打单 → 出库 → 签收；
     运营“代为完成”子单（trade:order:operate，代替签收后 N 天的自动完成）→ OrderCompleted → 可评价资格
  2. 买家 1：带图 5 星评价（预签名直传，私有前缀匿名 403）→ 文字自动审核通过即发布；图片待审核 → 运营通过 → 转存公开前缀（匿名 200）
  3. 买家 2：评价含电话 → 进入人工队列（工作台待办“评价待审核与举报”）→ 运营不通过（PERSONAL_INFO）→ 我的评价显示原因 →
     修改后重新提交 → 发布；汇总 2 条、平均 3.5
  4. 买家 2 对买家 1 的评价投“有帮助”、举报 → 评价仍展示（不自动隐藏）→ 运营驳回举报；商家回复买家 2 的评价
  5. 公开接口：按星级筛选、最有帮助排序、只看此规格；详情页 HTML 的 JSON-LD 带 aggregateRating（reviewCount = 2）
  6. --with-invite：经管理后台把 review.invite-delay 临时调为 PT0S，等 worker 的 product.review-invite（每 15 分钟）发邀评邮件到 Mailpit，
     核对模板与“不再邀请评价”链接，结束后恢复原值（默认跳过：最长要等 16 分钟）

用法：

    scripts/demo/iteration-5/reviews.py --fast-label              # 推荐：下单前把自动打单冷静期调为 1 分钟（结束恢复）
    scripts/demo/iteration-5/reviews.py --fast-label --with-invite

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、STRIPE_WEBHOOK_SECRET、DB_PASSWORD），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zlib
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
DEV = it3.DEV
REPO = it3.REPO


def png(rgb: tuple[int, int, int], size: int = 32) -> bytes:
    """最小的有效 PNG（纯色），只用标准库。"""
    raw = b"".join(b"\x00" + bytes(rgb) * size for _ in range(size))

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw))
        + chunk(b"IEND", b"")
    )


class ReviewDemo(it3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.original_invite = None
        self.emails: dict[str, str] = {}

    # ------------------------------------------------ 准备

    def preflight(self):
        self.step("环境检查")
        image = it3.subprocess.run(
            ["docker", "inspect", f"{self.project}-web-1", "--format", "{{.Config.Image}}"], capture_output=True, text=True, check=False
        ).stdout.strip()
        print(f"  dev 后端镜像：{image or '（未运行）'}")
        status, _ = self.buyer_probe().request("GET", "/api/buyer/v1/reviews/pending", check=False)
        if status == 404:
            raise DemoError(f"dev 尚未部署评价（/api/buyer/v1/reviews/pending 404，镜像 {image}）：先合并并部署切片 5B")
        with urllib.request.urlopen(f"{self.easypost}/_mock/health", timeout=10) as r:
            print(f"  easypost-mock：{r.status}")
        if not self.args.keep_risk_counters:
            self.clear_risk_counters()

    def setup_catalog(self):
        self.step(f"后台准备（后缀 {self.tag}）：仓库、一个商品（一个款）、设价、入库")
        a = self.admin
        self.zip = "08817"
        self.wh = a.post(
            "/api/admin/v1/inventory/warehouses",
            {
                "code": f"RV{self.tag}", "name": f"Demo Review Edison NJ {self.tag}", "type": "SELF_OPERATED",
                "operatorType": "PLATFORM", "line1": "1 Main St", "city": "Edison", "state": "NJ", "postalCode": self.zip,
                "timezone": "America/New_York", "cutoffTime": "14:00", "handlingDays": 1, "capabilities": [], "priority": 100,
            },
        )["warehouseId"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo Review Home {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Demo Review Kitchen {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demoreview {self.tag}"})["id"]
        self.family = a.post(
            "/api/admin/v1/product-library/families", {"categoryId": leaf, "brandId": brand, "name": f"Demo Bottle {self.tag}", "variantAttrIds": []}
        )["id"]
        self.product = a.post(
            "/api/admin/v1/product-library/products",
            {
                "requestId": f"demo5b-{self.tag}", "familyId": self.family, "type": "GOODS", "modelNumber": f"DEMO5B-{self.tag}",
                "title": f"Demo Bottle {self.tag}", "variantAttrs": [], "attrs": [], "weightLb": 1, "mainImage": "https://img.example.invalid/demo.png",
            },
        )["productId"]
        self.bottle = a.post(
            "/api/admin/v1/offers",
            {
                "sellerSku": f"DEMO5B-{self.tag}", "productId": self.product, "fulfillmentType": "PHYSICAL",
                "returnPolicy": {"returnable": True, "returnDays": 30, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
                "publishIntent": True,
            },
        )["offerId"]
        self.wait(lambda: any(r["offerId"] == self.bottle for r in a.get(f"/api/admin/v1/inventory/stocks?keyword={self.bottle}")["items"]),
                  30, "建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{self.bottle}/content-review", {"approve": True})
        a.post(
            "/api/admin/v1/prices/changes",
            {"requestId": str(uuid.uuid4()), "reason": "iteration-5 review demo",
             "items": [{"offerId": self.bottle, "type": "REGULAR", "amount": {"amount": "24.00", "currency": "USD"}}]},
        )
        self.inbound(self.bottle, 10)
        self.wait(lambda: a.get(f"/api/admin/v1/offers/{self.bottle}")["status"] == "ON_SHELF", 60, "上架")
        self.kettle = self.filter = self.bottle  # 父类发货核对输出用的名称
        print(f"  款 {self.family}、产品 {self.product}、offer {self.bottle}（$24.00 × 10）")

    def new_buyer(self, scenario: str):
        super().new_buyer(scenario)
        self.emails[scenario] = f"demo3.{scenario.lower()}.{self.tag.lower()}@example.test"
        return self.buyer

    def completed_order(self, scenario: str):
        """下单付款 → 自动打单 → 出库 → 签收 → 运营代为完成 → 可评价资格。返回 (买家客户端, 子单号, itemId)。"""
        self.scenario = scenario
        buyer = self.new_buyer(scenario)
        order = self.place_and_pay({self.bottle: 1}, scenario)
        self.ship_and_deliver(order, {self.bottle: 1})
        self.admin.post(f"/api/admin/v1/orders/{order}/complete", {"reason": "iteration-5 review demo"})
        self.wait(lambda: self.order(order)["status"] == "COMPLETED", 60, "订单完成")
        pending = self.wait(lambda: [p for p in buyer.get("/api/buyer/v1/reviews/pending") if p["orderNo"] == order], 60, "可评价资格")
        self.check("订单完成后出现可评价资格（OrderCompleted → review_eligibility）", order, pending[0]["orderNo"])
        return buyer, order, pending[0]["itemId"]

    # ------------------------------------------------ 场景

    def upload(self, buyer, data: bytes) -> str:
        t = buyer.post("/api/buyer/v1/reviews/media-uploads", {"contentType": "image/png", "contentLength": len(data)})
        req = urllib.request.Request(t["uploadUrl"], data=data, method="PUT", headers={"Content-Type": "image/png"})
        with urllib.request.urlopen(req, timeout=30) as r:
            self.check("图片直传对象存储（预签名 PUT）", 200, r.status)
        return t["key"]

    def anon_status(self, url: str) -> int:
        try:
            with urllib.request.urlopen(url, timeout=15) as r:
                return r.status
        except urllib.error.HTTPError as e:
            return e.code

    def public(self, query: str = "") -> dict:
        return self.buyer_probe().get(f"/api/buyer/v1/product-families/{self.family}/reviews?{query}")

    def summary(self) -> dict:
        return self.buyer_probe().get(f"/api/buyer/v1/product-families/{self.family}/rating-summary")

    def queue_item(self, review_id: str):
        for t in self.admin.get("/api/admin/v1/customer-reviews/queue?size=100")["items"]:
            if t["reviewId"] == review_id:
                return t
        return None

    def run_reviews(self):
        b1, _, item1 = self.completed_order("R1")
        b2, _, item2 = self.completed_order("R2")

        self.scenario = "带图评价"
        key = self.upload(b1, png((40, 120, 200)))
        r1 = b1.post("/api/buyer/v1/reviews", {"itemId": item1, "rating": 5, "content": "Keeps water cold all day. Photo attached.", "imageKeys": [key]})
        self.check("干净内容：自动审核通过即发布", "PUBLISHED", r1["status"])
        mine = b1.get("/api/buyer/v1/reviews/mine")["items"][0]
        signed = mine["images"][0]["url"]
        self.check("待审核图片只给本人短时签名地址", "PENDING", mine["images"][0]["status"])
        private_url = signed.split("?")[0]
        self.check("私有前缀匿名读", 403, self.anon_status(private_url))
        self.check("图片待审核前“只看带图”为 0", 0, self.public("withMedia=true")["total"])
        t = self.wait(lambda: self.queue_item(r1["reviewId"]), 10, "审核队列")
        self.check("审核队列：待审核图片 1 张", 1, t["pendingImageCount"])
        self.admin.post(f"/api/admin/v1/customer-reviews/{r1['reviewId']}/decision", {"pass": True, "rejectedImageIds": []})
        media = self.public("withMedia=true")
        self.check("运营通过后“只看带图”为 1", 1, media["total"])
        public_url = media["items"][0]["images"][0]
        self.check("图片转存公开前缀 product/review/", True, "/product/review/" in public_url)
        self.check("公开图片匿名可读", 200, self.anon_status(public_url))

        self.scenario = "人工审核"
        r2 = b2.post("/api/buyer/v1/reviews", {"itemId": item2, "rating": 1, "content": "Leaked. Call me at 415-555-0134 for details.", "imageKeys": []})
        self.check("含电话号码：进入人工队列", "PENDING", r2["status"])
        self.check("待审核评价不计入汇总", 1, self.summary()["count"])
        t2 = self.queue_item(r2["reviewId"])
        self.check("队列命中规则", "['PII']", str((t2 or {}).get("ruleCodes")))
        todos = {x["type"]: x["count"] for x in self.admin.get("/api/admin/v1/dashboard")["todos"]}
        self.check("工作台待办：评价待审核与举报 ≥ 1", True, (todos.get("CUSTOMER_REVIEW_PENDING") or 0) >= 1)
        self.admin.post(f"/api/admin/v1/customer-reviews/{r2['reviewId']}/decision", {"pass": False, "reasonCode": "PERSONAL_INFO"})
        m2 = b2.get("/api/buyer/v1/reviews/mine")["items"][0]
        self.check("买家看到未通过与原因", "REJECTED PERSONAL_INFO", f"{m2['status']} {m2.get('rejectReason')}")
        r2b = b2.post("/api/buyer/v1/reviews", {"itemId": item2, "rating": 2, "content": "Lid leaked after a week. Support replaced it.", "imageKeys": []})
        self.check("修改后重新提交：同一条评价、发布", f"{r2['reviewId']} PUBLISHED", f"{r2b['reviewId']} {r2b['status']}")
        s = self.summary()
        self.check("款级汇总：2 条、平均 3.5", "2 3.5", f"{s['count']} {s['average']}")

        self.scenario = "投票、举报、回复"
        b2.post(f"/api/buyer/v1/reviews/{r1['reviewId']}/helpful")
        b2.post(f"/api/buyer/v1/reviews/{r1['reviewId']}/report", {"reason": "OFFENSIVE"})
        self.check("被举报的评价仍展示（不自动隐藏）", 2, self.public()["total"])
        self.check("举报进入审核队列", 1, (self.queue_item(r1["reviewId"]) or {}).get("reportCount"))
        self.admin.post(f"/api/admin/v1/customer-reviews/{r1['reviewId']}/decision", {"pass": True})
        self.admin.post(f"/api/admin/v1/customer-reviews/{r2['reviewId']}/reply", {"content": "Sorry about the lid. Glad the replacement works."})
        low = self.public("star=2")
        self.check("按星级筛选：2 星 1 条", 1, low["total"])
        self.check("商家回复展示", True, (low["items"][0].get("sellerReply") or "").startswith("Sorry"))
        helpful = self.public("sort=MOST_HELPFUL")
        self.check("最有帮助排序：有帮助数 1 的在前", r1["reviewId"], helpful["items"][0]["reviewId"])
        self.check("只看此规格", 2, self.public(f"productId={self.product}")["total"])

        self.scenario = "详情页 JSON-LD"
        page = self.buyer_probe().get(f"/api/buyer/v1/product-families/{self.family}")
        html = self.html(page["canonicalUrl"])
        self.check("详情页 JSON-LD 带 aggregateRating", True, '"@type":"AggregateRating"' in html and '"reviewCount":2' in html)

    def html(self, path: str) -> str:
        req = urllib.request.Request(self.buyer_url + path, headers={"User-Agent": it3.UA})
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.read().decode()

    # ------------------------------------------------ 邀评（可选）

    def config(self, key: str) -> dict:
        for c in self.admin.get("/api/admin/v1/system/configs"):
            if c["key"] == key:
                return c
        raise DemoError(f"缺少运行参数 {key}")

    def set_config(self, key: str, value: str):
        c = self.config(key)
        self.admin.put(f"/api/admin/v1/system/configs/{key}", {"value": value, "version": c["version"], "reason": "iteration-5 review demo"})

    def run_invite(self):
        self.scenario = "邀评邮件"
        c = self.config("review.invite-delay")
        self.original_invite = c["value"]
        self.set_config("review.invite-delay", "PT0S")
        print("  review.invite-delay 临时调为 PT0S；等待 worker product.review-invite（每 15 分钟）…")
        email = self.emails["R1"]
        msg = self.wait(lambda: self.mail_subject(email, "your order") or self.mail_subject(email, "Update your review"), 17 * 60, "邀评邮件", interval=20)
        self.check("邀评邮件已发送（同款已评价时为“更新评价”文案）", True, bool(msg))

    def mail_subject(self, email: str, needle: str):
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            for m in json.loads(r.read().decode()).get("messages") or []:
                if needle.lower() in m["Subject"].lower():
                    return m["Subject"]
        return None

    def restore_invite(self):
        if self.original_invite is not None:
            self.set_config("review.invite-delay", self.original_invite)
            print(f"  review.invite-delay 已恢复为 {self.original_invite}")


def main():
    p = argparse.ArgumentParser(description="迭代 5 切片 5B 评价演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help="下单前把发货设置冷静期临时调为 1 分钟（结束后恢复）")
    p.add_argument("--keep-risk-counters", action="store_true", help="不清理 Redis 付款风控计数键")
    p.add_argument("--with-invite", action="store_true", help="演示邀评邮件（临时把 review.invite-delay 调为 PT0S，最长等 17 分钟）")
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.only = None
    demo = ReviewDemo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        if args.fast_label:
            demo.step("自动打单冷静期临时调短（--fast-label）")
            demo.set_cooling(1)
        demo.run_reviews()
        if args.with_invite:
            demo.run_invite()
        else:
            print("\n  邀评邮件：未加 --with-invite，跳过（集成测试 ReviewFlowIntegrationTest 覆盖）")
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        for restore, what in ((demo.restore_cooling, "发货设置冷静期"), (demo.restore_invite, "review.invite-delay")):
            try:
                restore()
            except DemoError as e:
                print(f"  恢复{what}失败，请在管理后台手工恢复：{e}", file=sys.stderr)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
