#!/usr/bin/env python3
"""压测数据准备（迭代 4 切片 3；docs/perf/iteration-4.md）。只对隔离的临时环境使用（load/run-local.sh 起的 i4load- 容器），
不要对 dev / staging / 生产执行：会创建大量商品与买家。

经后端接口（直连 web:8080，不经网关）准备：
  - 管理员首次登录并绑定 TOTP（临时环境的初始管理员）
  - 1 个叶子类目、1 个品牌、--products 个普通商品（每个库存 --stock）与 1 个热门单品（库存 --hot-stock），设价、审核、入库、上架
  - --buyers 个买家（OTP 从 Mailpit 读取）各自一个收货地址，导出会话 Cookie（SHOP_SID、XSRF-TOKEN）
输出 JSON（k6 场景读取）：offers、families、keywords、hot、buyers。

    python3 load/setup.py --api http://localhost:18080 --mailpit http://localhost:18025 --out target/load/data.json

凭据：初始管理员密码经环境变量 LOAD_ADMIN_PASSWORD 传入（run-local.sh 随机生成）；不写入输出文件。只用标准库。
"""

from __future__ import annotations

import argparse
import base64
import concurrent.futures
import hashlib
import hmac
import http.cookiejar
import json
import os
import re
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

UA = "yuanyuan-load-setup/1.0"
WORDS = ["Purifier", "Humidifier", "Filter", "Kettle", "Blender", "Charger", "Cable", "Lamp", "Fan", "Heater"]


class SetupError(RuntimeError):
    pass


class Client:
    def __init__(self, base: str, bootstrap: str):
        self.base = base.rstrip("/")
        self.bootstrap = bootstrap
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))

    def cookie(self, name: str) -> str | None:
        return next((c.value for c in self.jar if c.name == name), None)

    def xsrf(self) -> str:
        if not self.cookie("XSRF-TOKEN"):
            self.request("GET", self.bootstrap, check=False)
        return self.cookie("XSRF-TOKEN") or ""

    def request(self, method, path, body=None, check=True):
        h = {"Content-Type": "application/json", "User-Agent": UA}
        if method != "GET":
            h["X-XSRF-TOKEN"] = self.xsrf()
        req = urllib.request.Request(self.base + path, data=None if body is None else json.dumps(body).encode(),
                                     method=method, headers=h)
        try:
            with self.opener.open(req, timeout=60) as r:
                status, text = r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            status, text = e.code, e.read().decode()
        if check and not 200 <= status < 300:
            raise SetupError(f"{method} {path} → {status} {text[:300]}")
        return status, (json.loads(text) if text else None)

    def get(self, path):
        return self.request("GET", path)[1]

    def post(self, path, body=None):
        return self.request("POST", path, body)[1]


def totp(secret: str) -> str:
    key = base64.b32decode(secret.upper() + "=" * (-len(secret) % 8))
    h = hmac.new(key, struct.pack(">Q", int(time.time() // 30)), hashlib.sha1).digest()
    o = h[-1] & 0x0F
    return f"{(struct.unpack('>I', h[o:o + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def wait(fn, seconds, what, interval=1.0):
    deadline = time.time() + seconds
    last = None
    while time.time() < deadline:
        try:
            last = fn()
            if last:
                return last
        except SetupError as e:
            last = e
        time.sleep(interval)
    raise SetupError(f"等待超时：{what}（{last}）")


def admin_login(api: str, password: str) -> Client:
    a = Client(api, "/api/admin/v1/session")
    status, r = a.request("POST", "/api/admin/v1/auth/login", {"email": "admin@example.test", "password": password}, check=False)
    if r and r.get("status") == "MFA_ENROLL_REQUIRED":
        a.post("/api/admin/v1/auth/mfa/enroll", {"enrollToken": r["enrollToken"], "totp": totp(r["totpSecret"])})
    elif not 200 <= status < 300:
        raise SetupError(f"管理员登录失败：{status} {r}")
    a.get("/api/admin/v1/session")
    return a


def create_offer(a: Client, leaf: str, brand: str, tag: str, i: int, title: str, price: str, stock: int, warehouse: str):
    family = a.post("/api/admin/v1/product-library/families",
                    {"categoryId": leaf, "brandId": brand, "name": f"{title} family", "variantAttrIds": []})["id"]
    product = a.post("/api/admin/v1/product-library/products", {
        "requestId": f"load-{tag}-{i}", "familyId": family, "type": "GOODS", "modelNumber": f"LOAD-{tag}-{i}",
        "title": title, "variantAttrs": [], "attrs": [], "weightLb": 2, "mainImage": "https://img.example.invalid/load.png"})["productId"]
    offer = a.post("/api/admin/v1/offers", {
        "sellerSku": f"LOAD-{tag}-{i}", "productId": product, "fulfillmentType": "PHYSICAL",
        "returnPolicy": {"returnable": True, "returnDays": 30, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
        "publishIntent": True})["offerId"]
    wait(lambda: [r for r in a.get(f"/api/admin/v1/inventory/stocks?keyword={offer}")["items"] if r["offerId"] == offer],
         60, f"offer {offer} 建库存行")
    a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
    a.post("/api/admin/v1/prices/changes", {"requestId": str(uuid.uuid4()), "reason": "load test",
                                            "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "USD"}}]})
    no = a.post("/api/admin/v1/inventory/adjustments", {
        "requestId": str(uuid.uuid4()), "warehouseId": warehouse, "type": "INBOUND", "supplierName": "Load Supplier",
        "lines": [{"offerId": offer, "quantity": str(stock), "unitCost": "5.00"}]})["adjustmentNo"]
    a.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")
    wait(lambda: a.get(f"/api/admin/v1/offers/{offer}")["status"] == "ON_SHELF", 60, f"offer {offer} 上架")
    return {"offerId": offer, "familyId": family, "title": title}


def otp_code(mailpit: str, email: str):
    q = urllib.parse.quote(f'to:"{email}"')
    with urllib.request.urlopen(f"{mailpit}/api/v1/search?query={q}", timeout=10) as r:
        for m in json.loads(r.read().decode()).get("messages") or []:
            hit = re.search(r"(\d{6})", m["Subject"])
            if hit:
                return hit.group(1)
    return None


def create_buyer(api: str, mailpit: str, tag: str, i: int) -> dict:
    b = Client(api, "/api/buyer/v1/auth/providers")
    email = f"load.{tag}.{i}@example.test"
    sent = None
    for attempt in range(3):  # 偶发 5xx（实例预热期）重试；4xx 直接失败
        status, sent = b.request("POST", "/api/buyer/v1/auth/otp/send", {"email": email}, check=False)
        if 200 <= status < 300:
            break
        if status < 500 or attempt == 2:
            raise SetupError(f"发送验证码失败 {email}: {status} {sent}")
        time.sleep(2)
    code = wait(lambda: otp_code(mailpit, email), 60, f"验证码 {email}", 0.5)
    b.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code})
    b.post("/api/buyer/v1/addresses", {"address": {
        "receiverName": f"Load Buyer {i}", "phone": "+13035550100", "country": "US", "region": "CO", "city": "Denver",
        "line1": f"{1000 + i} Glenarm Pl", "postalCode": "80202"}, "verified": False, "isDefault": True})
    return {"i": i, "cookies": {c.name: c.value for c in b.jar}}


def main() -> int:
    p = argparse.ArgumentParser()
    p.add_argument("--api", required=True)
    p.add_argument("--mailpit", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--products", type=int, default=30)
    p.add_argument("--stock", type=int, default=100000)
    p.add_argument("--hot-stock", type=int, default=20)
    p.add_argument("--buyers", type=int, default=120)
    args = p.parse_args()
    password = os.environ.get("LOAD_ADMIN_PASSWORD")
    if not password:
        print("缺少 LOAD_ADMIN_PASSWORD", file=sys.stderr)
        return 2
    tag = uuid.uuid4().hex[:6]
    a = admin_login(args.api, password)
    warehouse = next(w for w in a.get("/api/admin/v1/inventory/warehouses") if w["isDefault"])["warehouseId"]
    root = a.post("/api/admin/v1/catalog/categories", {"name": f"Load Home {tag}"})["id"]
    leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Load Leaf {tag}", "taxCode": "txcd_99999999"})["id"]
    brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Loadbrand {tag}"})["id"]
    print(f"创建商品（{args.products} 个普通 + 1 个热门，后缀 {tag}）…", flush=True)
    offers = []
    for i in range(args.products):
        word = WORDS[i % len(WORDS)]
        offers.append(create_offer(a, leaf, brand, tag, i, f"Loadbrand {word} {tag} {i}", f"{19 + i % 30}.99", args.stock, warehouse))
    hot = create_offer(a, leaf, brand, tag, 9999, f"Loadbrand Flash Deal {tag}", "9.99", args.hot_stock, warehouse)
    print(f"创建买家 {args.buyers} 个…", flush=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        buyers = list(ex.map(lambda i: create_buyer(args.api, args.mailpit, tag, i), range(args.buyers)))
    out = {"tag": tag, "warehouseId": warehouse, "offers": offers, "hot": {**hot, "stock": args.hot_stock},
           "keywords": ["Loadbrand"] + WORDS, "buyers": buyers}
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(out))
    os.chmod(args.out, 0o600)
    print(f"完成：{args.out}（商品 {len(offers)}、热门 {hot['offerId']} 库存 {args.hot_stock}、买家 {len(buyers)}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
