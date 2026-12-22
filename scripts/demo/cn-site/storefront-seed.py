#!/usr/bin/env python3
"""中国站 staging 店面演示数据（小程序页面审计 BE-01 / BE-02，S4，cn-#61）：
- 演示商品：两个后台叶子类目下各 3 件，主图是对象存储里的真实图片（不同颜色），人民币价格，杭州仓入库；
- 前台类目：两个一级类目，各带两个二级类目（带图标），绑定到后台叶子类目；
- 首页楼层：BANNER（买家站自带 /brand/*.webp，站内相对路径）、CATEGORY_ENTRY、PRODUCT_LIST（新品推荐）、COUPON_ENTRY，全部发布；
- 下架主图是 img.example.invalid 的历史 E2E 商品（只下架，不删除）。
幂等：前台类目按名称、楼层按标题判断已存在就跳过；商品每次运行新建一批（后缀不同），前台类目只在首次绑定。
在 m6 上运行（工作目录 ~/shop-deploy/cn-staging；其他环境设 SHOP_DEMO_ENV，如 cn-trial）：python3 -u scripts/demo/cn-site/storefront-seed.py
参数与整链演示 payment-chain.py 相同（--buyer / --admin 等），管理员凭据也按它的方式取。
"""
import importlib.util
import json
import os
import struct
import sys
import urllib.request
import uuid
import zlib
from pathlib import Path

spec = importlib.util.spec_from_file_location("pc", Path(__file__).resolve().parent / "payment-chain.py")
pc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pc)

ROOTS = [
    ("家居厨具", [("厨房电器", (0xE8, 0x6A, 0x2E)), ("餐具水杯", (0x2E, 0x8B, 0x57))]),
    ("数码配件", [("充电设备", (0x1E, 0x6F, 0xD9)), ("耳机音箱", (0x8E, 0x44, 0xAD))]),
]
PRODUCTS = {
    "厨房电器": [("不锈钢电水壶 1.7L", "89.00"), ("多功能料理锅", "199.00"), ("迷你电饭煲 2L", "159.00")],
    "餐具水杯": [("陶瓷马克杯 两只装", "39.00"), ("保温杯 500ml", "69.00"), ("竹木餐具套装", "49.00")],
    "充电设备": [("20W 快充充电器", "59.00"), ("10000mAh 移动电源", "99.00"), ("编织数据线 1m", "19.90")],
    "耳机音箱": [("蓝牙耳机 降噪版", "299.00"), ("便携蓝牙音箱", "149.00"), ("有线耳机 Type-C", "29.00")],
}
FLOORS = ["精选推荐", "热门分类", "新品推荐", "领券中心"]


def png(rgb, w=400, h=400):
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    rows = bytearray()
    for y in range(h):
        rows.append(0)
        for x in range(w):
            band = (x // 40 + y // 40) % 2  # 棋盘格，便于肉眼区分是否加载成功
            rows.extend(rgb if band else tuple(min(255, c + 40) for c in rgb))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(rows), 9)) + chunk(b"IEND", b""))


class Seed(pc.Demo):
    def upload(self, name, data):
        t = self.admin.post("/api/admin/v1/product-library/media/uploads",
                            {"fileName": name, "contentType": "image/png", "sizeBytes": len(data)})
        req = urllib.request.Request(t["putUrl"], data=data, method="PUT", headers={"Content-Type": "image/png"})
        with urllib.request.urlopen(req, timeout=30) as r:
            if r.status >= 300:
                raise pc.DemoError(f"上传失败 {r.status}")
        return t["publicUrl"]

    def product(self, leaf, brand, sku, title, price, image):
        a = self.admin
        family = a.post("/api/admin/v1/product-library/families",
                        {"categoryId": leaf, "brandId": brand, "name": title, "variantAttrIds": []})["id"]
        product = a.post("/api/admin/v1/product-library/products", {
            "requestId": f"seed-{self.tag}-{sku}", "familyId": family, "type": "GOODS", "modelNumber": f"SEED-{self.tag}-{sku}",
            "title": title, "variantAttrs": [], "attrs": [], "weightLb": 2, "mainImage": image,
        })["productId"]
        offer = a.post("/api/admin/v1/offers", {
            "sellerSku": f"SEED-{self.tag}-{sku}", "productId": product, "fulfillmentType": "PHYSICAL",
            "returnPolicy": {"returnable": True, "returnDays": 7, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
            "publishIntent": True,
        })["offerId"]
        self.wait(lambda: any(r["offerId"] == offer for r in a.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"]), 30, "建库存行")
        a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
        a.post("/api/admin/v1/prices/changes", {
            "requestId": str(uuid.uuid4()), "reason": "storefront seed",
            "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "CNY"}}],
        })
        return offer, product

    def catalog(self):
        self.step(f"演示商品（后缀 {self.tag}）")
        a = self.admin
        self.setup_catalog()  # 杭州仓 + 一件电水壶（沿用整链演示），self.wh 为本次仓库
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"悦选 {self.tag}"})["id"]
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"店面演示 {self.tag}"})["id"]
        self.leaves, self.icons, self.products, offers = {}, {}, [], []
        for _, children in ROOTS:
            for name, rgb in children:
                leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"{name} {self.tag}", "taxCode": pc.TAX_CODE})["id"]
                self.leaves[name] = leaf
                self.icons[name] = self.upload(f"icon-{self.tag}-{len(self.icons)}.png", png(rgb, 120, 120))
                for i, (title, price) in enumerate(PRODUCTS[name]):
                    shade = tuple(max(0, c - 30 * i) for c in rgb)
                    image = self.upload(f"seed-{self.tag}-{name}-{i}.png", png(shade))
                    offer, product = self.product(leaf, brand, f"{len(offers)}", title, price, image)
                    offers.append(offer)
                    self.products.append(product)
        no = a.post("/api/admin/v1/inventory/adjustments", {
            "requestId": str(uuid.uuid4()), "warehouseId": self.wh, "type": "INBOUND", "supplierName": "演示供应商",
            "lines": [{"offerId": o, "quantity": "50", "unitCost": "10.00"} for o in offers],
        })["adjustmentNo"]
        a.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")
        for o in offers:
            self.wait(lambda o=o: a.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", 90, f"{o} 上架")
        self.check("演示商品上架", len(offers), len(offers))

    def frontend_categories(self):
        self.step("前台类目（两级、带图标、绑定后台叶子类目）")
        a = self.admin
        tree = a.get("/api/admin/v1/catalog/frontend-categories")
        flat = []

        def walk(nodes):
            for n in nodes or []:
                flat.append(n)
                walk(n.get("children"))
        walk(tree)
        by_name = {n["name"]: n for n in flat}
        self.front_roots = []
        for i, (root_name, children) in enumerate(ROOTS):
            root = by_name.get(root_name)
            rid = root["frontendCategoryId"] if root else a.post("/api/admin/v1/catalog/frontend-categories",
                                                 {"name": root_name, "sort": i, "enabled": True, "icon": self.icons[children[0][0]]})["id"]
            self.front_roots.append(rid)
            for j, (name, _) in enumerate(children):
                node = by_name.get(name)
                cid = node["frontendCategoryId"] if node else a.post("/api/admin/v1/catalog/frontend-categories",
                                                     {"name": name, "parentId": rid, "sort": j, "enabled": True, "icon": self.icons[name]})["id"]
                if not node:
                    a.put(f"/api/admin/v1/catalog/frontend-categories/{cid}/bindings", {"categoryIds": [self.leaves[name]]})
                print(f"  {root_name} / {name}：{'已存在' if node else '新建并绑定'}")
        cats = self.buyer.get("/api/buyer/v1/catalog/categories")
        self.check("买家类目树一级类目数 ≥ 2", True, len(cats) >= 2)

    def floors(self):
        self.step("首页楼层（BANNER、类目入口、商品、领券）并发布")
        a = self.admin
        items = a.get("/api/admin/v1/cms/home/floors?page=HOME")
        titles = {f.get("title") for f in items}
        # 轮播图用买家站自带的静态图；小程序要完整地址，SEED_ASSET_BASE（如 https://uxapp.yangdy.com）非空时拼成绝对地址
        asset = os.environ.get("SEED_ASSET_BASE", "").rstrip("/")
        specs = [
            ("精选推荐", "BANNER", {"items": [
                {"image": asset + "/brand/home.webp", "alt": "家居好物", "link": "/search?q=%E7%94%B5%E6%B0%B4%E5%A3%B6"},
                {"image": asset + "/brand/apparel.webp", "alt": "数码配件", "link": "/search?q=%E8%80%B3%E6%9C%BA"},
            ]}),
            ("热门分类", "CATEGORY_ENTRY", {"categoryIds": self.front_roots}),
            ("新品推荐", "PRODUCT_LIST", {"productIds": self.products[:12]}),
            ("领券中心", "COUPON_ENTRY", {}),
        ]
        for title, kind, content in specs:
            if title in titles:
                print(f"  {title}：已存在，跳过")
                continue
            f = a.post("/api/admin/v1/cms/home/floors", {"page": "HOME", "type": kind, "title": title, "content": content})
            fid = f["id"]
            a.post(f"/api/admin/v1/cms/home/floors/{fid}/publish", {"version": f.get("version", 0)})
            print(f"  {title}（{kind}）：已发布")
        home = self.buyer.get("/api/buyer/v1/catalog/home?page=HOME")
        kinds = [f.get("type") for f in home.get("floors", [])]
        print(f"  买家首页楼层：{kinds}")
        self.check("首页有 BANNER 楼层", True, "BANNER" in kinds)

    def offline_invalid_images(self):
        self.step("下架主图为 img.example.invalid 的历史 E2E 商品")
        a = self.admin
        bad, page = [], 1
        while True:
            r = a.get(f"/api/admin/v1/offers?status=ON_SHELF&page={page}&size=100")
            bad += [i["offerId"] for i in r["items"] if "example.invalid" in (i.get("mainImage") or "")]
            if page * 100 >= r["total"]:
                break
            page += 1
        if bad:
            a.post("/api/admin/v1/offers/off-shelf", {"offerIds": bad})
        print(f"  下架 {len(bad)} 件")

    def run(self):
        self.preflight()
        self.admin_login()
        self.ensure_tax_rates()
        self.catalog()
        self.frontend_categories()
        self.floors()
        self.offline_invalid_images()
        failed = [c for c in self.checks if not c[3]]
        print(f"\n结果：{len(self.checks) - len(failed)} / {len(self.checks)} 通过")
        return 1 if failed else 0


if __name__ == "__main__":
    import argparse
    p = argparse.ArgumentParser()
    for k, v in (("buyer", 9010), ("admin", 9011), ("wechatpay", 22120), ("kdniao", 22122), ("sms", 22121), ("alipay", 22123), ("nuonuo", 22124)):
        p.add_argument(f"--{k}", default=f"http://localhost:{v}")
    try:
        sys.exit(Seed(p.parse_args()).run())
    except pc.DemoError as e:
        print(f"\n[ABORT] {e}", flush=True)
        sys.exit(2)
