"""发布基线 T0 场景（编号与 docs/uat/baseline/scenarios.md 一致）。

执行顺序有依赖：前面场景造的订单留给后面场景用（例如 P01 的订单走 L01–L03 再退货 R01）。
单独跑某个场景时（--only），缺的前置订单由 need() 现造。
"""

from __future__ import annotations

import json
import random
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from decimal import ROUND_DOWN, Decimal

from bl_core import Baseline, Client, DemoError, Skip, d, demo3

SCENARIOS: list[tuple[str, str, str, str]] = []   # (编号, 标题, 层, 方式)


def sc(sid: str, title: str, tier: str = "T0", mode: str = "自"):
    def deco(fn):
        SCENARIOS.append((sid, title, tier, mode))
        fn.sid, fn.title = sid, title
        REGISTRY[sid] = fn
        return fn
    return deco


REGISTRY: dict = {}


def iso(offset: float = 0) -> str:
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(time.time() + offset))


def money(v: str) -> dict:
    return {"amount": v, "currency": "USD"}


# ====================================================================== S / G：登录与商品

@sc("BL-S03", "员工登录（口令 + TOTP）")
def s03(b: Baseline):
    st, r = Client(b.admin.base, "/api/admin/v1/session").request(
        "POST", "/api/admin/v1/auth/login", {"email": "admin@example.test", "password": "wrong-password-x", "totp": "000000"}, check=False)
    b.ok("错误口令被拒（401 / 400）", st in (400, 401), st)
    sess = b.admin.get("/api/admin/v1/session")
    b.ok("管理员会话有效（口令 + TOTP）", bool(sess), str(sess.get("email") or sess.get("loginEmail") or sess)[:60])


@sc("BL-G01", "发品到上架")
def g01(b: Baseline):
    b.setup_catalog()
    for o in b.offers:
        b.ok(f"offer {o} 已上架", b.admin.get(f"/api/admin/v1/offers/{o}")["status"] == "ON_SHELF", "ON_SHELF")
    probe = b.buyer_probe()
    fam = probe.get(f"/api/buyer/v1/product-families/{b.families[b.a]}")
    b.ok("买家能打开商品详情", bool(fam), str(fam.get("title") or fam.get("name") or "")[:40])


@sc("BL-G02", "入库、调减、成本")
def g02(b: Baseline):
    before = b.stock(b.b)
    no = b.admin.post("/api/admin/v1/inventory/adjustments", {
        "requestId": str(uuid.uuid4()), "warehouseId": b.wh, "type": "ADJUST_OUT", "reason": "DAMAGED",
        "lines": [{"offerId": b.b, "quantity": "1"}]}, check=False) if False else None
    st, r = b.admin.request("POST", "/api/admin/v1/inventory/adjustments", {
        "requestId": str(uuid.uuid4()), "warehouseId": b.wh, "type": "INBOUND", "supplierName": "Baseline",
        "lines": [{"offerId": b.b, "quantity": "2", "unitCost": "8.00"}]}, check=False)
    b.ok("入库单建立", st < 300 and bool((r or {}).get("adjustmentNo")), st)
    b.admin.post(f"/api/admin/v1/inventory/adjustments/{r['adjustmentNo']}/confirm")
    after = b.stock(b.b)
    b.ok("入库后可售 +2", after["available"] - before["available"] == 2, after["available"] - before["available"], 2)


# ====================================================================== A：账号

@sc("BL-A01", "OTP 注册、登录、登出")
def a01(b: Baseline):
    c = b.new_buyer("reg", address=False)
    s = c.get("/api/buyer/v1/auth/session")
    b.ok("登录后会话为已登录买家", bool(s) and (s.get("authenticated") is not False), json.dumps(s)[:120])
    subjects = b.wait(lambda: b.mail_subjects(b.buyers["reg"]["email"]) or None, 30, "邮件")
    b.ok("收到验证码邮件", any(ch.isdigit() for m in subjects for ch in m), subjects[:3])
    st, _ = c.request("POST", "/api/buyer/v1/auth/logout", {}, check=False)
    b.ok("登出成功", st < 300, st)
    st, _ = c.request("GET", "/api/buyer/v1/orders", check=False)
    b.ok("登出后访问订单 401", st == 401, st, 401)


@sc("BL-A03", "地址簿与 EasyPost 地址校验")
def a03(b: Baseline):
    c = b.new_buyer("main")
    base = {"receiverName": "Baseline Buyer", "phone": "+14155550100", "country": "US"}
    cases = {
        "real": {**base, "region": "CA", "city": "san francisco", "line1": "417 montgomery st", "postalCode": "94104"},
        "fake": {**base, "region": "CA", "city": "Springfield", "line1": "98765 Nowhere Imaginary Blvd", "postalCode": "90999"},
        "pobox": {**base, "region": "CA", "city": "San Francisco", "line1": "PO Box 7000", "postalCode": "94120"},
    }
    out = {}
    for k, addr in cases.items():
        st, body = c.request("POST", "/api/buyer/v1/addresses/verify", addr, check=False)
        out[k] = body or {}
        print(f"  verify {k}: {st} {json.dumps(body)[:200]}")
    r = out["real"]
    b.ok("真实地址：经 EasyPost 校验可投递", r.get("skipped") is False and r.get("deliverable") is True,
         f"skipped={r.get('skipped')} deliverable={r.get('deliverable')}")
    sug = ((r.get("suggested") or {}).get("line1") or "")
    b.ok("真实地址：返回标准化建议", "MONTGOMERY" in sug.upper(), sug)
    f = out["fake"]
    b.ok("虚构地址：不可投递并给出原因", f.get("deliverable") is False and bool(f.get("messages")), f"deliverable={f.get('deliverable')}")
    b.ok("PO Box 被识别", out["pobox"].get("poBox") is True, out["pobox"].get("poBox"))
    st, body = c.request("POST", "/api/buyer/v1/addresses", {"address": {**base, "region": "CA", "city": "New York", "line1": "1 Main St",
                                                                         "postalCode": "10001"}, "verified": False}, check=False)
    b.ok("ZIP 与州不一致（CA + 10001）被拒", st == 400 and "postalCode" in json.dumps(body), f"{st} {json.dumps(body)[:120]}")


# ====================================================================== D：浏览

@sc("BL-D01", "首页、类目、不存在的类目")
def d01(b: Baseline):
    p = b.buyer_probe()
    home = p.get("/api/buyer/v1/catalog/home")
    b.ok("首页接口有楼层", bool(home) and len(json.dumps(home)) > 200, len(json.dumps(home)))
    cats = p.get("/api/buyer/v1/catalog/categories")
    b.ok("类目树非空", bool(cats), len(json.dumps(cats)))
    req = urllib.request.Request(b.buyer_url + "/c/nothing-999", headers={"User-Agent": demo3.UA})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            code = r.status
    except urllib.error.HTTPError as e:
        code = e.code
    b.ok("不存在的类目页 404", code == 404, code, 404)


@sc("BL-D02", "搜索与筛选")
def d02(b: Baseline):
    p = b.buyer_probe()
    q = f"Baseline {b.tag}"
    hit = b.wait(lambda: (lambda r: r if b.a in json.dumps(r) else None)(p.get(f"/api/buyer/v1/catalog/search?q={urllib.parse.quote(q)}")),
                 120, "搜索索引收录本轮商品", interval=5)
    b.ok("关键词搜到本轮商品", bool(hit), "命中")
    r1 = p.get(f"/api/buyer/v1/catalog/search?q={urllib.parse.quote(q)}&minPrice=10&maxPrice=40")
    r2 = p.get(f"/api/buyer/v1/catalog/search?q={urllib.parse.quote(q)}&minPrice=40&maxPrice=10")
    n = lambda r: r.get("total") if isinstance(r, dict) and "total" in r else len(json.dumps(r))  # noqa: E731
    b.ok("min > max 自动交换（结果与正常区间一致）", n(r1) == n(r2), f"{n(r1)} / {n(r2)}")
    b.ok("价格区间 10–40 不含 $90 商品", b.c not in json.dumps(r1), "不含")
    none = p.get("/api/buyer/v1/catalog/search?q=zzqxwvnonexistent")
    b.ok("无结果词返回空结果（不报错）", isinstance(none, dict), str(none)[:80])


@sc("BL-D03", "商品详情与配送预估")
def d03(b: Baseline):
    p = b.buyer_probe()
    est = p.get(f"/api/buyer/v1/offers/{b.a}/delivery-estimate?zip=94107")
    b.ok("94107 有配送预估", bool(est) and "error" not in json.dumps(est).lower()[:50], json.dumps(est)[:160])
    st, bad = p.request("GET", f"/api/buyer/v1/offers/{b.a}/delivery-estimate?zip=9410", check=False)
    b.ok("4 位邮编提示格式错误", st == 400 or "INVALID" in json.dumps(bad).upper(), f"{st} {json.dumps(bad)[:100]}")
    st, mil = p.request("GET", f"/api/buyer/v1/offers/{b.a}/delivery-estimate?zip=09001", check=False)
    b.ok("军邮邮编给出不可配送", st >= 400 or "deliverable\": false" in json.dumps(mil) or "UNDELIVERABLE" in json.dumps(mil).upper()
         or "NOT_" in json.dumps(mil).upper(), f"{st} {json.dumps(mil)[:120]}")
    pe = p.get(f"/api/buyer/v1/offers/{b.a}/price-estimate")
    b.ok("价格预估为 $30.00", "30.00" in json.dumps(pe), json.dumps(pe)[:120])


# ====================================================================== K：购物车与结算

@sc("BL-K01", "购物车增删改")
def k01(b: Baseline):
    c = b.use("main")
    b.clear_cart(c)
    for qty, label in (("0", "0"), ("-1", "负数"), ("1.5", "小数")):
        st, _ = c.request("POST", "/api/buyer/v1/cart/items", {"offerId": b.a, "quantity": qty}, check=False)
        b.ok(f"加购数量 {label} 被拒", st == 400, st, 400)
    c.post("/api/buyer/v1/cart/items", {"offerId": b.a, "quantity": "1"})
    c.post("/api/buyer/v1/cart/items", {"offerId": b.a, "quantity": "1"})
    c.post("/api/buyer/v1/cart/items", {"offerId": b.b, "quantity": "1"})
    cnt = c.get("/api/buyer/v1/cart/count")
    b.ok("角标按行数（A、B 两行）= 2", cnt.get("count") == 2, json.dumps(cnt))
    cart = c.get("/api/buyer/v1/cart")
    lines = {str(x["data"].get("offerId")): str(x["data"].get("quantity")) for x in cart["components"].values() if x.get("type") == "line"}
    b.ok("同一商品两次加购合并为 2 件", lines.get(str(b.a)) in ("2", "2.0"), lines.get(str(b.a)))
    b.clear_cart(c)
    cnt = c.get("/api/buyer/v1/cart/count")
    b.ok("删除后购物车为空", json.dumps(cnt).replace(" ", "") in ('{"count":0}', '0', '{"count":"0"}') or '"count": 0' in json.dumps(cnt), json.dumps(cnt))


@sc("BL-K02", "游客车登录后合并")
def k02(b: Baseline):
    c = b.use("main")
    b.clear_cart(c)
    c.post("/api/buyer/v1/cart/items", {"offerId": b.b, "quantity": "1"})
    g = b.buyer_probe()
    g.post("/api/buyer/v1/cart/items", {"offerId": b.a, "quantity": "2"})
    email = b.buyers["main"]["email"]
    since = len(b.mail_subjects(email))
    sent = g.post("/api/buyer/v1/auth/otp/send", {"email": email})
    code = b.wait(lambda: (lambda s: b.otp_code(email) if len(s) > since else None)(b.mail_subjects(email)), 60, "验证码")
    g.post("/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code})
    for _ in range(2):
        cart = g.get("/api/buyer/v1/cart")
    lines = {x["data"].get("offerId"): x["data"].get("quantity") for x in cart["components"].values() if x.get("type") == "line"}
    print(f"  合并后：{lines}")
    b.ok("游客车 A×2 合并一次（不翻倍）", str(lines.get(b.a) or lines.get(int(b.a))) in ("2", "2.0"), lines.get(b.a))
    b.ok("原有 B×1 保留", str(lines.get(b.b) or lines.get(int(b.b))) in ("1", "1.0"), lines.get(b.b))
    b.buyers["main"]["client"] = g
    b.clear_cart(g)


@sc("BL-K03", "运费与 Stripe Tax 实时算税")
def k03(b: Baseline):
    c = b.use("main")
    small = b.summary(b.checkout({b.b: 1}, c))
    big = b.summary(b.checkout({b.c: 1}, c))
    print(f"  $20 单：{small}\n  $90 单：{big}")
    b.ok("$20 单收运费 $5.95", small["freight"] - small["shippingDiscount"] == Decimal("5.95"), f"{small['freight']} − {small['shippingDiscount']}")
    b.ok("$90 单满 $75 免运费", big["freight"] - big["shippingDiscount"] == 0, f"{big['freight']} − {big['shippingDiscount']}")
    b.ok("CA 地址有销售税", small["tax"] > 0, small["tax"])
    for label, x in (("$20", small), ("$90", big)):
        tot = x["itemAmount"] - x["orderPromo"] - x["coupon"] + x["freight"] - x["shippingDiscount"] + x["tax"] + x["regulatoryFee"]
        b.ok(f"{label} 单应付 = 商品 − 优惠 + 运费 − 运费优惠 + 税 + 规定费用", tot == x["payAmount"], f"{tot} vs {x['payAmount']}")
    o = b.new_buyer("or", state="OR")
    s_or = b.summary(b.checkout({b.b: 1}, o))
    print(f"  OR $20 单：{s_or}")
    b.ok("OR 地址无销售税", s_or["tax"] == 0, s_or["tax"], 0)
    calc = b.stripe("GET", "/v1/tax/calculations", {"limit": 3}) if False else None
    n = b.scalar("SELECT COUNT(*) FROM tax_calculation WHERE created_at > NOW() - INTERVAL 10 MINUTE") if b.scalar(
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='shop' AND table_name='tax_calculation'") == "1" else None
    if n is not None:
        b.ok("税额来自 Stripe Tax（近 10 分钟有计算记录）", int(n) > 0, n)


@sc("BL-K04", "优惠券与满减")
def k04(b: Baseline):
    a = b.admin
    scope = {"offerIds": [b.a, b.b]}
    promo = a.post("/api/admin/v1/promotion/promotions", {
        "type": "ORDER_THRESHOLD", "name": f"BL spend 50 save 5 {b.tag}", "scope": scope,
        "tiers": [{"threshold": money("50.00"), "discount": money("5.00")}], "startAt": iso(-60), "budget": money("500.00")})["id"]
    a.post(f"/api/admin/v1/promotion/promotions/{promo}/status", {"status": "ACTIVE"})
    tpl = a.post("/api/admin/v1/promotion/templates", {
        "name": f"BL $3 off {b.tag}", "type": "AMOUNT_OFF", "faceValue": money("3.00"), "scope": scope,
        "thresholdAmount": money("20.00"), "validityType": "RELATIVE", "validDays": 30, "distribution": "CLAIM", "perUserLimit": 1,
        "budget": money("300.00")})["id"]
    a.post(f"/api/admin/v1/promotion/templates/{tpl}/status", {"status": "ACTIVE"})
    for path in (f"promotions/{promo}", f"templates/{tpl}"):
        b.restore.append((f"promotion {path}", lambda path=path: a.request("POST", f"/api/admin/v1/promotion/{path}/status", {"status": "ENDED"}, check=False)))
    b.ctx["promo"], b.ctx["tpl"] = promo, tpl
    c = b.new_buyer("cpn")
    r1 = c.post("/api/buyer/v1/coupons/claim", {"templateId": tpl, "requestId": f"bl-{b.tag}-1"})
    st, r2 = c.request("POST", "/api/buyer/v1/coupons/claim", {"templateId": tpl, "requestId": f"bl-{b.tag}-2"}, check=False)
    b.ok("领券成功", bool(r1.get("couponId")), r1.get("couponId"))
    b.ok("每人限领 1 张（再领被拒）", st >= 400, st)
    b.ctx["coupon"] = r1["couponId"]
    s = b.summary(b.checkout({b.a: 2, b.b: 1}, c))
    print(f"  A×2 + B×1：{s}")
    b.ok("满 $50 减 $5 生效", s["orderPromo"] == Decimal("5.00"), s["orderPromo"], "5.00")
    b.ok("券 $3 自动抵扣", s["coupon"] == Decimal("3.00"), s["coupon"], "3.00")
    s2 = b.summary(b.checkout({b.b: 1}, c))
    b.ok("$20 单未达满减门槛不减", s2["orderPromo"] == 0, s2["orderPromo"], 0)


@sc("BL-K05", "失效商品拦截")
def k05(b: Baseline):
    c = b.use("main")
    st, _ = b.admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": [b.z]}, check=False)
    try:
        page = b.checkout({b.a: 1}, c)
        c.post("/api/buyer/v1/cart/items", {"offerId": b.a, "quantity": "1"})
        st2, _ = c.request("POST", "/api/buyer/v1/cart/items", {"offerId": b.z, "quantity": "1"}, check=False)
        b.ok("已下架商品不能加购（或购物车标失效）", st2 >= 400 or "OFFER_UNAVAILABLE" in json.dumps(c.get("/api/buyer/v1/cart")), st2)
        st3, body = c.request("POST", "/api/buyer/v1/cart/items", {"offerId": b.c, "quantity": "999"}, check=False)
        cart = c.get("/api/buyer/v1/cart")
        b.ok("超过库存的数量被拒或截断", st3 >= 400 or '"999' not in json.dumps(cart), st3)
    finally:
        b.clear_cart(c)
        b.admin.request("POST", "/api/admin/v1/offers/on-shelf", {"offerIds": [b.z]}, check=False)
        b.wait(lambda: b.admin.get(f"/api/admin/v1/offers/{b.z}")["status"] == "ON_SHELF", 60, "Z 重新上架")


@sc("BL-K06", "重复提交只建一单")
def k06(b: Baseline):
    c = b.use("main")
    page = b.checkout({b.b: 1}, c)
    st, body = b.submit_card(page, "pm_card_visa", c)
    b.ok("首次提交成功", st < 300 and body.get("parentOrderNo"), st)
    parent = body["parentOrderNo"]
    st2, body2 = b.submit_card(page, "pm_card_visa", c)
    b.ok("同一令牌再次提交不新建父单", body2.get("parentOrderNo") in (None, parent), f"{st2} {body2.get('parentOrderNo')}")
    b.wait(lambda: (b.pay_row(parent) or {}).get("status") == "PAID", 120, "已支付", interval=2)
    b.ok("只扣款一次", b.txn_count(parent) == 1, b.txn_count(parent), 1)
    b.ctx["k06_parent"] = parent
    b.orders.extend(b.orders_of(parent))


# ====================================================================== P：支付

@sc("BL-P01", "Stripe 卡付款成功")
def p01(b: Baseline):
    c = b.use("main")
    before = b.stock(b.a)
    parent, order = b.paid_order({b.a: 1}, "pm_card_visa", c)
    pr = b.pay_row(parent)
    b.ok("支付单 PAID，实收 = 应付", pr["status"] == "PAID" and pr["paid"] == b.trade_row(order)["pay"], f"{pr['status']} {pr['paid']}")
    pi = b.pi_of(parent)
    rpi = b.stripe("GET", f"/v1/payment_intents/{pi}")
    b.ok("Stripe 沙盒 PaymentIntent succeeded", rpi.get("status") == "succeeded", f"{pi[:14]}… {rpi.get('status')}")
    b.ok("渠道事件经 stripe listen 到达（payment_intent.succeeded 已处理）",
         b.scalar(f"SELECT COUNT(*) FROM channel_event WHERE provider='stripe' AND payload LIKE '%{b.q(pi)}%'") != "0", "有事件")
    after = b.stock(b.a)
    b.ok("库存：committed +1", after["committed"] - before["committed"] == 1, after["committed"] - before["committed"], 1)
    b.balanced(parent, "PAY", "收款")
    b.ctx["p01"] = (parent, order)


@sc("BL-P02", "卡被拒后补付")
def p02(b: Baseline):
    c = b.use("main")
    before = b.stock(b.b)
    page = b.checkout({b.b: 1}, c)
    st, body = b.submit_card(page, "pm_card_chargeDeclined", c)
    print(f"  被拒提交：{st} {json.dumps(body)[:200]}")
    parent = body.get("parentOrderNo")
    b.ok("卡被拒仍生成待付款订单（不丢单）", bool(parent), parent)
    b.ok("支付单 WAIT_PAY、无成功交易", (b.pay_row(parent) or {}).get("status") == "WAIT_PAY" and b.txn_count(parent) == 0, (b.pay_row(parent) or {}).get("status"))
    b.ok("库存仍锁定 1 件", b.stock(b.b)["locked"] - before["locked"] == 1, b.stock(b.b)["locked"] - before["locked"], 1)
    res = c.get(f"/api/buyer/v1/orders/parents/{parent}/payment-result")
    b.ok("支付结果页 FAILED（可重新支付）", res.get("status") == "FAILED", res.get("status"))
    st, rb = c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
                       {"paymentMethod": {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa")}}, check=False)
    print(f"  补付：{st} {json.dumps(rb)[:200]}")
    b.wait(lambda: (b.pay_row(parent) or {}).get("status") == "PAID", 120, "补付成功", interval=2)
    b.ok("补付后只有一笔成功交易", b.txn_count(parent) == 1, b.txn_count(parent), 1)
    order = b.orders_of(parent)[0]
    b.orders.append(order)
    b.ctx["p02_parent"] = parent


@sc("BL-P09", "已付款再付被拒")
def p09(b: Baseline):
    parent = b.ctx.get("p02_parent") or b.ctx.get("k06_parent")
    if not parent:
        raise Skip("缺前置已付款订单（P02 / K06）")
    c = b.use("main")
    st, body = c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
                         {"paymentMethod": {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa")}}, check=False)
    b.ok("已付款父单再付被拒（4xx）", 400 <= st < 500, f"{st} {(body or {}).get('code')}")
    b.ok("仍只有一笔成功交易", b.txn_count(parent) == 1, b.txn_count(parent), 1)


@sc("BL-P03", "3DS 验证（requires_action）", mode="半")
def p03(b: Baseline):
    c = b.use("main")
    page = b.checkout({b.b: 1}, c)
    st, body = b.submit_card(page, "pm_card_authenticationRequired", c)
    print(f"  3DS 提交：{st} {json.dumps({k: v for k, v in body.items() if k != 'nextActionClientSecret'})[:240]}")
    na = body.get("nextAction") or {}
    b.ok("返回下一步动作 CLIENT_SECRET（3DS）", na.get("type") == "CLIENT_SECRET", na.get("type"))
    parent = body.get("parentOrderNo")
    b.ok("订单待付款", (b.pay_row(parent) or {}).get("status") == "WAIT_PAY", (b.pay_row(parent) or {}).get("status"))
    b.ctx["p03_parent"] = parent   # P08 用它验证超时关单（浏览器完成 3DS 一步为人工选做）


@sc("BL-P08", "未付款超时关单")
def p08(b: Baseline):
    parent = b.ctx.get("p03_parent")
    if not parent:
        raise Skip("缺 P03 的待付款订单")
    order = b.orders_of(parent)[0]
    deadline = b.scalar(f"SELECT pay_deadline FROM parent_order WHERE parent_order_no = '{b.q(parent)}'")
    print(f"  付款截止 {deadline}（trade.pay-timeout 在下单前临时调短）")
    b.wait(lambda: b.trade_row(order)["status"] == "CLOSED", 20 * 60, "超时关单（3DS 未完成：截止 + 10 分钟放弃窗口）", interval=15)
    b.ok("超时后订单关闭", b.trade_row(order)["status"] == "CLOSED", b.trade_row(order)["status"])
    pi = b.scalar("SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
                  f"WHERE o.parent_order_no = '{b.q(parent)}' ORDER BY t.attempt_no DESC LIMIT 1")
    if pi:
        st = b.wait(lambda: (lambda s: s if s == "canceled" else None)(b.stripe("GET", f"/v1/payment_intents/{pi}").get("status")), 120, "PI canceled", interval=10)
        b.ok("PaymentIntent 已取消", st == "canceled", st)


@sc("BL-P06", "PayPal 沙箱付款", mode="半")
def p06(b: Baseline):
    c = b.new_buyer("pp")
    page = b.checkout({b.b: 1}, c)
    opts = c.get(f"/api/buyer/v1/payment-methods/options?amount={page['components']['summary']['data']['payAmount']['amount']}")
    o = next((x for x in opts if x.get("method") == "PAYPAL"), {})
    b.ok("收银台有 PayPal（sandbox）", (o.get("clientConfig") or {}).get("environment") == "sandbox", (o.get("clientConfig") or {}).get("environment"))
    st, body, po = b.submit_paypal(page, c)
    b.ok("批准后提交成功（capture）", st < 300 and body.get("parentOrderNo"), f"{st} {json.dumps(body)[:160]}")
    parent = body["parentOrderNo"]
    b.wait(lambda: (b.pay_row(parent) or {}).get("status") == "PAID", 60, "已支付")
    remote = b.paypal_get(f"/v2/checkout/orders/{po}")
    b.ok("PayPal 沙箱订单 COMPLETED", remote.get("status") == "COMPLETED", remote.get("status"))
    b.balanced(parent, "PAY", "收款")
    order = b.orders_of(parent)[0]
    b.orders.append(order)
    b.ctx["p06"] = (parent, order, po)


@sc("BL-R10", "PayPal 订单取消退款", mode="半")
def r10(b: Baseline):
    if "p06" not in b.ctx:
        raise Skip("待账号：缺 P06 的 PayPal 订单（P06 待账号或未通过）")
    parent, order, po = b.ctx["p06"]
    c = b.use("pp")
    st, _ = c.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
    b.ok("冷静期内取消被接受", st < 300, st)
    paid = b.pay_row(parent)["paid"]
    b.wait(lambda: b.pay_row(parent)["refunded"] == paid, 120, "PayPal 退款", interval=3)
    rf = b.refunds_of(parent)
    b.ok("退款单成功、金额 = 实收", bool(rf) and rf[-1][1] == "SUCCEEDED" and rf[-1][2] == paid, rf)
    b.balanced(rf[-1][0], "REFUND", "退款")
    b.wait(lambda: b.scalar("SELECT COUNT(*) FROM channel_event WHERE provider='paypal' AND raw_type='PAYMENT.CAPTURE.REFUNDED' "
                            "AND received_at > NOW() - INTERVAL 15 MINUTE") != "0", 180, "PayPal 退款 webhook", interval=10)
    b.ok("收到 PAYMENT.CAPTURE.REFUNDED webhook（hooks-dev）", True)


# ====================================================================== O：订单（冷静期调短之前）

@sc("BL-O01", "订单列表、详情、收据、越权")
def o01(b: Baseline):
    parent, order = b.ctx.get("p01") or (None, None)
    if not order:
        raise Skip("缺 P01 订单")
    c = b.use("main")
    lst = c.get("/api/buyer/v1/orders")
    b.ok("订单列表含本单", order in json.dumps(lst), "含")
    det = c.get(f"/api/buyer/v1/orders/{order}")
    b.ok("详情有金额分解", "payAmount" in json.dumps(det) or "price" in det, list(det.keys())[:8])
    rc = c.get(f"/api/buyer/v1/orders/parents/{parent}/receipt")
    b.ok("收据号为 R + 父单号", f"R{parent}" in json.dumps(rc), json.dumps(rc)[:80])
    o = b.use("or")
    st, _ = o.request("GET", f"/api/buyer/v1/orders/{order}", check=False)
    b.ok("其他买家查看本单 404", st == 404, st, 404)
    st, _ = b.buyer_probe().request("GET", f"/api/buyer/v1/orders/{order}", check=False)
    b.ok("未登录查看 401", st == 401, st, 401)


@sc("BL-O02", "冷静期取消、原路退款（含券返还）")
def o02(b: Baseline):
    c = b.use("cpn")
    before = b.stock(b.a)
    parent, order = b.paid_order({b.a: 2, b.b: 1}, "pm_card_visa", c)
    coupon = b.ctx.get("coupon")
    if coupon:
        b.wait(lambda: b.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}") == "USED", 60, "券核销")
    det = c.get(f"/api/buyer/v1/orders/{order}")
    act = next((x for x in det.get("actions", []) if x.get("code") == "CANCEL_AFTER_PAY"), {})
    b.ok("冷静期内可一键取消", act.get("enabled") is True, act.get("enabled"))
    st, _ = c.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
    b.ok("取消被接受", st < 300, st)
    paid = b.pay_row(parent)["paid"]
    b.wait(lambda: b.pay_row(parent)["refunded"] == paid, 120, "Stripe 退款", interval=2)
    rf = b.refunds_of(parent)
    b.ok("退款单 SUCCEEDED、金额 = 实收", rf and rf[-1][1] == "SUCCEEDED" and rf[-1][2] == paid, rf)
    re_ = b.stripe("GET", "/v1/refunds", {"payment_intent": b.pi_of(parent), "limit": 3})
    b.ok("Stripe 沙盒退款 succeeded", any(x.get("status") == "succeeded" for x in re_.get("data", [])), [x.get("status") for x in re_.get("data", [])])
    b.wait(lambda: b.trade_row(order)["status"] == "CLOSED", 60, "订单关闭")
    after = b.stock(b.a)
    b.ok("库存恢复（available、committed 回到下单前）", after["available"] == before["available"] and after["committed"] == before["committed"],
         f"{after['available'] - before['available']} / {after['committed'] - before['committed']}", "0 / 0")
    b.balanced(rf[-1][0], "REFUND", "退款")
    if coupon:
        b.wait(lambda: b.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}") != "USED", 60, "券返还")
        b.ok("整单取消后券返还为可用", b.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}") in ("UNUSED", "AVAILABLE", "CLAIMED"),
             b.scalar(f"SELECT status FROM coupon WHERE id = {int(coupon)}"))
    mails = b.wait(lambda: (lambda m: m if any("refund" in s.lower() or "cancel" in s.lower() for s in m) else None)(b.mail_subjects(b.buyers["cpn"]["email"])), 60, "退款邮件")
    b.ok("收到取消 / 退款邮件", bool(mails), mails[:3])


@sc("BL-R05", "退款异步失败（成功后转失败 → 退款异常待办）")
def r05(b: Baseline):
    """pm_card_refundFail：Stripe 先报退款 succeeded，几分钟后 refund.failed。设计（iteration-4 #183）：不自动冲回，
    登记退款异常 FAILED_AFTER_SUCCEEDED（后台“退款异常”可见、计入待办），由财务线下处理。"""
    c = b.use("main")
    parent, order = b.paid_order({b.b: 1}, "pm_card_refundFail", c)
    st, _ = c.request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
    b.ok("取消被接受", st < 300, st)
    rno = b.wait(lambda: (b.refunds_of(parent) or [[None]])[-1][0], 60, "退款单")
    exc = b.wait(lambda: b.sql(f"SELECT type, status FROM pay_refund_exception WHERE refund_no = '{b.q(rno)}'") or None,
                 8 * 60, "refund.failed webhook → 退款异常", interval=10)
    b.ok("登记退款异常 FAILED_AFTER_SUCCEEDED（待处理）", exc[0][0] == "FAILED_AFTER_SUCCEEDED" and exc[0][1] == "OPEN", exc[0])
    lst = b.admin.get("/api/admin/v1/payment/refund-exceptions?size=100")
    b.ok("后台“退款异常”列表可见", rno in json.dumps(lst), rno)
    re_ = b.stripe("GET", "/v1/refunds", {"payment_intent": b.pi_of(parent), "limit": 3})
    b.ok("Stripe 沙盒退款为 failed（与异常一致）", any(x.get("status") == "failed" for x in re_.get("data", [])), [x.get("status") for x in re_.get("data", [])])
    b.ctx["r05_refund"] = rno


@sc("BL-F04", "Stripe 拒付")
def f04(b: Baseline):
    c = b.use("or")
    parent, order = b.paid_order({b.b: 1}, "pm_card_createDispute", c)
    row = b.wait(lambda: (lambda r: r if r.get("items") else None)(b.admin.get(f"/api/admin/v1/payment/disputes?keyword={parent}")),
                 300, "拒付 webhook（charge.dispute.created）", interval=10)
    dsp = row["items"][0]
    print(f"  拒付：{json.dumps(dsp)[:300]}")
    b.ok("拒付单建立", bool(dsp.get("disputeNo")), dsp.get("disputeNo"))
    b.ok("有举证截止时间", bool(dsp.get("evidenceDueBy") or dsp.get("dueBy") or dsp.get("evidenceDueAt")), json.dumps(dsp)[:80])
    n = b.scalar("SELECT COUNT(*) FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
                 f"WHERE o.parent_order_no = '{b.q(parent)}' AND t.type = 'DISPUTE'") if False else None
    st, r = b.admin.request("POST", f"/api/admin/v1/payment/disputes/{dsp['disputeNo']}/accept", {"remark": "baseline"}, check=False)
    b.ok("发起接受拒付（待复核）", st < 300, f"{st} {(r or {}).get('status')}")
    st, r = b.admin.request("POST", f"/api/admin/v1/payment/disputes/{dsp['disputeNo']}/accept/review", {"approved": True}, check=False)
    b.ok("本人复核被拒（双人复核）", st >= 400, f"{st} {(r or {}).get('code')}")
    rev = b.ctx.get("staff", {}).get("finance")
    if rev:
        st, r = rev.request("POST", f"/api/admin/v1/payment/disputes/{dsp['disputeNo']}/accept/review", {"approved": True}, check=False)
        b.ok("另一名财务复核通过", st < 300, f"{st} {(r or {}).get('status')}")


# ====================================================================== L：履约（冷静期 1 分钟）

@sc("BL-L01", "自动打单（EasyPost）")
def l01(b: Baseline):
    parent, order = b.ctx.get("p01l") or (None, None)
    if not order:
        raise Skip("缺 L 链路订单")
    pkg = b.wait_label(order)
    row = b.pkg_row(pkg["packageNo"])
    print(f"  包裹 {pkg['packageNo']}：{row}")
    b.ok("EasyPost 真实打单（shp_、面单在 easypost 主机）", row["shipment"].startswith("shp_") and "easypost" in row["label"], row["shipment"][:12])
    b.ok("承运商 USPS、运单号已回写", row["carrier"].upper() == "USPS" and bool(pkg.get("trackingNo")), f"{row['carrier']} {pkg.get('trackingNo')}")
    b.ok("面单运费入账（postage_cost > 0）", d(row["postage"]) > 0, row["postage"])
    b.ctx["l_pkg"] = pkg


@sc("BL-L02", "扫码出库")
def l02(b: Baseline):
    parent, order = b.ctx.get("p01l") or (None, None)
    pkg = b.ctx.get("l_pkg")
    if not pkg:
        raise Skip("缺 L01 的包裹")
    scan = b.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": pkg["trackingNo"]})
    b.ok("扫码出库：包裹全部出库", scan.get("allShipped") is True, scan.get("allShipped"))
    b.wait(lambda: b.trade_row(order)["status"] == "SHIPPED", 60, "已发货")
    b.ok("订单已发货", b.trade_row(order)["status"] == "SHIPPED", b.trade_row(order)["status"])
    email = b.buyers["main"]["email"]
    m = b.wait(lambda: (lambda s: s if any("ship" in x.lower() for x in s) else None)(b.mail_subjects(email)), 120, "发货邮件")
    b.ok("发货邮件", bool(m), [x for x in m if "ship" in x.lower()][:1])
    st, _ = b.use("main").request("POST", f"/api/buyer/v1/orders/{order}/cancel", {"reason": "changed mind"}, check=False)
    b.ctx["o03"] = st


@sc("BL-O03", "出库后取消被拒")
def o03(b: Baseline):
    st = b.ctx.get("o03")
    if st is None:
        raise Skip("缺 L02 已出库订单")
    parent, order = b.ctx["p01l"]
    b.ok("已出库订单取消被拒（4xx）", 400 <= st < 500, st)
    b.ok("订单仍为已发货", b.trade_row(order)["status"] == "SHIPPED", b.trade_row(order)["status"])


@sc("BL-L03", "轨迹推进到签收、收入确认")
def l03(b: Baseline):
    parent, order = b.ctx.get("p01l") or (None, None)
    pkg = b.ctx.get("l_pkg")
    if not pkg:
        raise Skip("缺 L01 的包裹")
    b.wait_delivered(order, pkg["packageNo"])
    b.ok("EasyPost webhook 推进到 DELIVERED、订单记签收", True, "DELIVERED")
    ev = b.sql(f"SELECT raw_code, description, event_time FROM tracking_event WHERE tracking_no = '{b.q(pkg['trackingNo'])}' ORDER BY event_time")
    keys = [(r[0], r[1], r[2]) for r in ev]
    dup = len(keys) - len(set(keys))
    b.ok(f"轨迹事件不重复入库（{len(keys)} 条）", dup == 0, f"重复 {dup}", "重复 0")
    rr = b.recognition(order)
    b.ok("收入已确认（凭证）", b.money(rr, "recognized") > 0, b.money(rr, "recognized"))
    b.balanced(order, "REVENUE", "收入")


@sc("BL-L11", "多商品同单发货")
def l11(b: Baseline):
    parent, order = b.ctx.get("l11") or (None, None)
    if not order:
        raise Skip("缺 L11 订单")
    pkg = b.ship(order)
    n = b.scalar(f"SELECT COUNT(*) FROM package WHERE order_no = '{b.q(order)}' AND direction = 'OUTBOUND'") if False else \
        len([p for p in b.admin.get(f"/api/admin/v1/fulfillment/orders/{order}/packages") if p.get("direction") == "OUTBOUND"])
    b.ok("A×2 + B×1 同仓一个包裹", n == 1, n, 1)
    b.ctx["l11_pkg"] = pkg


@sc("BL-O04", "运营取消已打单订单（面单作废、先锁货再退钱）")
def o04(b: Baseline):
    parent, order = b.ctx.get("o04") or (None, None)
    if not order:
        raise Skip("缺 O04 订单")
    pkg = b.wait_label(order)
    st, body = b.admin.request("POST", f"/api/admin/v1/orders/{order}/cancel", {"reason": "OUT_OF_STOCK"}, check=False)
    b.ok("运营取消被接受", st < 300, f"{st} {json.dumps(body)[:120]}")
    paid = b.pay_row(parent)["paid"]
    b.wait(lambda: b.pay_row(parent)["refunded"] == paid, 180, "退款", interval=3)
    b.ok("全额退款", b.pay_row(parent)["refunded"] == paid, b.pay_row(parent)["refunded"])
    st, _ = b.admin.request("POST", "/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": pkg["trackingNo"]}, check=False)
    b.ok("取消后扫码出库被拒", st >= 400, st)
    row = b.wait(lambda: (lambda r: r if r["status"] == "VOIDED" or r["void"] not in ("", "NONE") else None)(b.pkg_row(pkg["packageNo"])), 120, "面单作废")
    b.ok("面单作废（VOIDED / EasyPost 退款已提交）", True, f"{row['status']} {row['void']}")
    b.ctx["o04_pkg"] = pkg


@sc("BL-L05", "面单作废状态")
def l05(b: Baseline):
    pkg = b.ctx.get("o04_pkg")
    if not pkg:
        raise Skip("缺 O04 的包裹")
    row = b.pkg_row(pkg["packageNo"])
    shp = row["shipment"]
    key = b.secrets.get("EASYPOST_API_KEY", "")
    if key and shp.startswith("shp_"):
        import base64
        req = urllib.request.Request(f"https://api.easypost.com/v2/shipments/{shp}",
                                     headers={"Authorization": "Basic " + base64.b64encode((key + ":").encode()).decode()})
        with urllib.request.urlopen(req, timeout=30) as r:
            s = json.loads(r.read())
        b.ok("EasyPost refund_status 为 submitted / refunded", s.get("refund_status") in ("submitted", "refunded"), s.get("refund_status"))
    b.ok("本地包裹为 VOIDED", row["status"] == "VOIDED", row["status"], "VOIDED")


@sc("BL-L04", "地址无法校验时打单失败进异常")
def l04(b: Baseline):
    parent, order = b.ctx.get("l04") or (None, None)
    if not order:
        raise Skip("缺 L04 订单")
    def failed():
        rows = b.sql(f"SELECT status, IFNULL(label_fail_reason,'') FROM delivery_order WHERE order_no = '{b.q(order)}'")
        return rows if rows and rows[0][1] else None
    rows = b.wait(failed, 6 * 60, "打单失败", interval=10)
    b.ok("打单失败原因 ADDRESS_INVALID、发货单停在待打单", rows[0] == ["PENDING_LABEL", "ADDRESS_INVALID"], rows[0])
    b.ok("没有生成可出库的运单号", not b.outbound_package(order, labeled=True), "无")
    # 买家付款后改为真实地址 → 仓库重新打单成功
    c = b.use("bad")
    addr = b.next_address("CA")
    a = c.post("/api/buyer/v1/addresses", {"address": addr, "verified": False, "isDefault": True}) or {}
    addr_id = a.get("addressId") or a.get("id")
    version = int(b.scalar(f"SELECT address_version FROM delivery_order WHERE order_no = '{b.q(order)}'") or 0)
    st, ch = c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/address-change",
                       {"addressId": str(addr_id), "expectedVersion": version}, check=False)
    b.ok("买家改收货地址被接受", st < 300, f"{st} {(ch or {}).get('code') or (ch or {}).get('changeNo')}")
    delivery = b.scalar(f"SELECT delivery_no FROM delivery_order WHERE order_no = '{b.q(order)}'")
    out = b.admin.post("/api/admin/v1/fulfillment/labels/batch", {"deliveryNos": [delivery]}) or []
    o = out[0] if out else {}
    b.ok("改地址后重新打单成功（EasyPost 运单号）", o.get("success") is True and bool(o.get("trackingNo")),
         f"{o.get('success')} {o.get('trackingNo') or o.get('failReason')}")
    # 收尾：运营取消（已打单的作废面单），避免 dev 留下待发货单
    b.admin.request("POST", f"/api/admin/v1/orders/{order}/cancel", {"reason": "ADDRESS_INVALID"}, check=False)


# ====================================================================== R：售后

@sc("BL-R01", "退货：预付面单 → 验收 → 退款")
def r01(b: Baseline):
    parent, order = b.ctx.get("p01l") or (None, None)
    if not order or b.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{b.q(order)}'") != "1":
        raise Skip("缺已签收订单（L03）")
    c = b.use("main")
    item = b.item_of(order, b.c)
    el = c.get(f"/api/buyer/v1/aftersales/eligibility?orderNo={order}&itemId={item}")
    b.ok("政策内可退", el.get("policyIn") is True, el.get("policyIn"))
    r = c.post("/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                           "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"})
    no = r["aftersaleNo"]
    b.ok("政策内自动批准", r.get("status") == "WAIT_BUYER_RETURN", r.get("status"))
    lab = b.wait(lambda: (lambda l: l if (l or {}).get("trackingNo") else None)(c.request("GET", f"/api/buyer/v1/aftersales/{no}/return-label", check=False)[1]), 180, "预付退货面单")
    rr = b.sql(f"SELECT IFNULL(provider_shipment_id,''), IFNULL(label_url,''), package_no FROM package WHERE biz_no = '{b.q(no)}' AND direction = 'RETURN'")
    b.ok("EasyPost is_return 退货面单", bool(rr) and rr[0][0].startswith("shp_") and "easypost" in rr[0][1], rr[0][0][:12] if rr else "无")
    expected = sum(b.line_detail(order, b.c).values(), Decimal("0"))
    before = b.stock(b.c)
    b.wait(lambda: "INSPECT" in json.dumps(b.aftersale(no).get("actions")) or b.as_full(no)["status"] in ("REFUNDING", "REFUNDED"),
           20 * 60, "退货件轨迹签收（EasyPost 测试轨迹）", interval=15)
    if "INSPECT" in json.dumps(b.aftersale(no).get("actions")):
        r2 = b.admin.post(f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "remark": "baseline", "restockItemIds": [item]})
        b.ok("仓库验收（可二次销售）", r2.get("status") in ("REFUNDING", "REFUNDED"), r2.get("status"))
    b.wait(lambda: b.as_full(no)["status"] == "REFUNDED", 180, "退款成功", interval=3)
    a = b.as_full(no)
    b.ok("退款 = 行实付（商品 + 税）", a["refundTotal"] == expected, f"{a['refundTotal']} vs {expected}")
    rs, ramt = b.refund_order(a["refundNo"])
    b.ok("退款单 SUCCEEDED", rs == "SUCCEEDED", rs)
    b.wait(lambda: b.stock(b.c)["available"] - before["available"] == 1, 60, "回补")
    b.ok("库存回补 +1", True, 1)
    b.balanced(order, "REFUND", "退款")
    # 时间线的 actorType / action 是给前端翻译的枚举；这里核对只出买家可见的记录、没有重复（5-#770）
    tl = (c.get(f"/api/buyer/v1/aftersales/{no}") or {}).get("timeline") or []
    visible = int(b.scalar(f"SELECT COUNT(*) FROM aftersale_log WHERE aftersale_no = '{b.q(no)}' AND visible_to_buyer = 1"))
    keys = [(x.get("action"), x.get("at")) for x in tl]
    b.ok("买家时间线只含买家可见记录、无重复", len(tl) == visible and len(set(keys)) == len(keys), f"{len(tl)} 条 / 可见 {visible}")


def ensure_l11_delivered(b: Baseline):
    parent, order = b.ctx.get("l11") or (None, None)
    pkg = b.ctx.get("l11_pkg")
    if order and pkg and b.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{b.q(order)}'") != "1":
        b.wait_delivered(order, pkg["packageNo"])


@sc("BL-R03", "多商品部分退货（满减 + 券分摊）")
def r03(b: Baseline):
    ensure_l11_delivered(b)
    parent, order = b.ctx.get("l11") or (None, None)
    if not order or b.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{b.q(order)}'") != "1":
        raise Skip("缺已签收的多商品订单（L11）")
    c = b.use("cpn")
    item = b.item_of(order, b.a)
    line = b.line_detail(order, b.a)
    expected = (sum(line.values(), Decimal("0")) / 2).quantize(Decimal("0.01"), rounding=ROUND_DOWN)
    print(f"  A 行（2 件）明细 {line}，退 1 件期望 {expected}")
    r = c.post("/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                           "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"})
    no = r["aftersaleNo"]
    b.ctx["r03_no"] = no
    b.wait(lambda: b.as_full(no)["status"] == "REFUNDED" or "INSPECT" in json.dumps(b.aftersale(no).get("actions")),
           20 * 60, "首扫即退或待验收", interval=15)
    if b.as_full(no)["status"] != "REFUNDED":
        b.admin.post(f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "remark": "baseline", "restockItemIds": [item]})
        b.wait(lambda: b.as_full(no)["status"] == "REFUNDED", 180, "退款", interval=3)
    a = b.as_full(no)
    b.ok("退款 = A 行实付 × 1/2（向下取整）", abs(a["refundTotal"] - expected) <= Decimal("0.01"), f"{a['refundTotal']} vs {expected}")
    refunded = {comp: d(v) for comp, v in b.sql(f"SELECT component, SUM(amount) FROM order_refund_detail WHERE order_no = '{b.q(order)}' "
                                                 f"AND item_id = {int(item)} GROUP BY component")}
    for comp in ("ORDER_PROMO", "COUPON"):
        half = (line.get(comp, Decimal("0")) / 2).quantize(Decimal("0.01"), rounding=ROUND_DOWN)
        got = refunded.get(comp, Decimal("0"))
        b.ok(f"{comp} 按比例冲回（尾差 ≤ 0.01）", line.get(comp, 0) == 0 or abs(got - half) <= Decimal("0.01"), f"{got} vs {half}")
    t = b.trade_row(order)
    b.ok("订单部分退款", t["refundStatus"] == "PARTIAL", t["refundStatus"])
    b.balanced(order, "REFUND", "退款")


@sc("BL-R04", "不合规申请被拒")
def r04(b: Baseline):
    parent, order = b.ctx.get("l11") or (None, None)
    if not order:
        raise Skip("缺 L11 订单")
    c = b.use("cpn")
    item_b = b.item_of(order, b.b)
    st, body = c.request("POST", "/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item_b, "quantity": "5"}],
                                                             "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
    b.ok("超量申请被拒", st >= 400, f"{st} {(body or {}).get('code')}")
    item_a = b.item_of(order, b.a)
    if b.ctx.get("r03_no"):
        st, body = c.request("POST", "/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item_a, "quantity": "2"}],
                                                                 "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
        b.ok("已退 1 件后再申请 2 件被拒", st >= 400, f"{st} {(body or {}).get('code')}")
    o = b.use("or")
    st, _ = o.request("POST", "/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item_b, "quantity": "1"}],
                                                          "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
    b.ok("别人的订单申请售后被拒", st >= 400, st)


@sc("BL-R02", "自寄退货（填运单 → 仓库验收 → 退款）")
def r02(b: Baseline):
    """EasyPost 测试运单号（EZ1000000001–EZ7000000007）在一个环境里只能挂一张售后单（同一运单号不能重复登记，系统正确行为），
    所以每轮用唯一运单号登记、仓库在待收货状态直接验收；tracker 推进到签收只在首次验证（T1，见 scenarios.md）。"""
    ensure_l11_delivered(b)
    parent, order = b.ctx.get("l11") or (None, None)
    if not order or b.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{b.q(order)}'") != "1":
        raise Skip("缺已签收的多商品订单（L11）")
    c = b.use("cpn")
    item = b.item_of(order, b.b)
    r = c.post("/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                           "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "BUYER_SELF"})
    no = r["aftersaleNo"]
    b.ok("自寄退货自动批准、待买家寄回", r.get("status") == "WAIT_BUYER_RETURN", r.get("status"))
    used = b.scalar("SELECT tracking_no FROM return_shipment WHERE carrier_code = 'USPS' AND tracking_no LIKE 'EZ%' LIMIT 1")
    if used:
        st, body = c.request("POST", f"/api/buyer/v1/aftersales/{no}/return-shipment",
                             {"requestId": f"bl-dup-{b.tag}", "carrierCode": "USPS", "trackingNo": used}, check=False)
        b.ok("已被别的售后单占用的运单号被拒", st == 400 and (body or {}).get("code") == "AFTERSALE_TRACKING_INVALID",
             f"{st} {(body or {}).get('code')}")
    tracking = "9400" + str(int(time.time() * 1000))[-13:] + f"{random.randrange(10**5):05d}"
    st, body = c.request("POST", f"/api/buyer/v1/aftersales/{no}/return-shipment",
                         {"requestId": f"bl-{b.tag}", "carrierCode": "USPS", "trackingNo": tracking}, check=False)
    b.ok("自寄运单登记 → 待卖家收货", st < 300 and (body or {}).get("status") == "WAIT_SELLER_RECEIVE",
         f"{st} {(body or {}).get('status') or (body or {}).get('code')}")
    st2, again = c.request("POST", f"/api/buyer/v1/aftersales/{no}/return-shipment",
                           {"requestId": f"bl-{b.tag}-2", "carrierCode": "USPS", "trackingNo": tracking}, check=False)
    b.ok("同一运单号重复提交幂等", st2 < 300, st2)
    before = b.stock(b.b)
    r2 = b.admin.post(f"/api/admin/v1/aftersales/{no}/inspect", {"result": "RESELLABLE", "remark": "baseline", "restockItemIds": [item]})
    b.ok("仓库收货验收（可二次销售）", r2.get("status") in ("REFUNDING", "REFUNDED"), r2.get("status"))
    b.wait(lambda: b.as_full(no)["status"] == "REFUNDED", 180, "退款", interval=3)
    a = b.as_full(no)
    rs, _ = b.refund_order(a["refundNo"])
    b.ok("退款单 SUCCEEDED（自寄运费不退）", rs == "SUCCEEDED", rs)
    b.wait(lambda: b.stock(b.b)["available"] - before["available"] == 1, 60, "回补")
    b.ok("库存回补 +1", True, 1)


# ====================================================================== L09：超卖

@sc("BL-L09", "超卖防护（Z 库存 3，4 人并发）")
def l09(b: Baseline):
    keys = [k for k in ("main", "or", "cpn", "pp") if k in b.buyers][:4]
    if len(keys) < 4:
        raise Skip("买家不足 4 个")
    avail = int(b.stock(b.z)["available"])
    pages = {k: b.checkout({b.z: 1}, b.buyers[k]["client"]) for k in keys}
    results = {}

    def go(k):
        try:
            results[k] = b.submit_card(pages[k], "pm_card_visa", b.buyers[k]["client"])
        except Exception as e:  # noqa: BLE001
            results[k] = (0, {"error": str(e)})
    ts = [threading.Thread(target=go, args=(k,)) for k in keys]
    [t.start() for t in ts]
    [t.join() for t in ts]
    parents = [r[1].get("parentOrderNo") for r in results.values() if r[0] < 300 and r[1].get("parentOrderNo")]
    print(f"  可售 {avail}，提交结果：{[(k, r[0], (r[1] or {}).get('code')) for k, r in results.items()]}")
    for p in parents:
        try:
            b.wait(lambda p=p: (b.pay_row(p) or {}).get("status") in ("PAID", "CLOSED"), 120, "付款", interval=2)
        except DemoError:
            pass
    paid = [p for p in parents if (b.pay_row(p) or {}).get("status") == "PAID"]
    b.ok(f"成功付款数 ≤ 可售（{avail}）", len(paid) <= avail, len(paid))
    s = b.stock(b.z)
    b.ok("可售不为负、locked + committed 合理", s["available"] >= 0, s)
    for p in paid:
        b.orders.extend(b.orders_of(p))


# ====================================================================== C：客服

@sc("BL-C01", "工单闭环")
def c01(b: Baseline):
    parent, order = b.ctx.get("p01") or (None, None)
    c = b.use("main")
    body = {"requestId": f"bl-{b.tag}-case", "subType": "ORDER_STATUS", "orderNo": order, "subject": "Where is my order?", "content": "Baseline test question."}
    st, r = c.request("POST", "/api/buyer/v1/cs/cases", body, check=False)
    if st >= 400:
        body["subType"] = "OTHER"
        st, r = c.request("POST", "/api/buyer/v1/cs/cases", body, check=False)
    b.ok("买家提交工单", st < 300, f"{st} {json.dumps(r)[:120]}")
    case_no = (r or {}).get("caseNo")
    unread0 = json.dumps(c.get("/api/buyer/v1/inbox/unread-count"))
    me = b.admin.get("/api/admin/v1/session")
    b.admin.request("POST", f"/api/admin/v1/cs/cases/{case_no}/assign", {"assigneeId": str(me.get("accountId") or me.get("id") or "")}, check=False)
    b.admin.post(f"/api/admin/v1/cs/cases/{case_no}/notes", {"content": "INTERNAL-NOTE-BL", "visibleTo": "INTERNAL"})
    b.admin.post(f"/api/admin/v1/cs/cases/{case_no}/notes", {"content": "Your order is on the way.", "visibleTo": "REQUESTER"})
    mine = c.get(f"/api/buyer/v1/cs/cases/{case_no}")
    b.ok("买家看不到内部备注", "INTERNAL-NOTE-BL" not in json.dumps(mine), "看不到")
    b.ok("买家看到客服回复", "on the way" in json.dumps(mine), "看到")
    unread1 = json.dumps(c.get("/api/buyer/v1/inbox/unread-count"))
    b.ok("回复后未读数变化", unread1 != unread0, f"{unread0} → {unread1}")
    st, _ = b.admin.request("POST", f"/api/admin/v1/cs/cases/{case_no}/resolve", {"resolutionCode": "ANSWERED", "summary": "baseline"}, check=False)
    b.ok("结案", st < 300, st)
    st, _ = b.admin.request("POST", f"/api/admin/v1/cs/cases/{case_no}/reopen", {"reason": "baseline reopen"}, check=False)
    b.ok("结案后可重开", st < 300, st)
    b.admin.request("POST", f"/api/admin/v1/cs/cases/{case_no}/resolve", {"resolutionCode": "ANSWERED", "summary": "baseline"}, check=False)


# ====================================================================== S：权限

ROLE_PROBES = {   # 角色 id（dev 预置）→ (名称, 该角色无权调用的接口)
    3: ("warehouse", "GET", "/api/admin/v1/payment/orders"),
    4: ("cs", "GET", "/api/admin/v1/privacy/requests"),
    5: ("finance", "GET", "/api/admin/v1/cs/cases"),
    2: ("self_ops", "GET", "/api/admin/v1/system/accounts"),
    8: ("ops", "GET", "/api/admin/v1/orders"),
}


def staff_session(b: Baseline, role_id: int, label: str) -> Client:
    email = f"bl-{label}-{b.tag.lower()}@example.test"
    created = b.admin.post("/api/admin/v1/system/accounts", {"loginEmail": email, "name": f"BL {label} {b.tag}", "roleIds": [str(role_id)]})
    acct = created["accountId"]
    b.restore.append((f"disable {label}", lambda acct=acct: b.admin.request("POST", f"/api/admin/v1/system/accounts/{acct}/disable", {}, check=False)))
    s = Client(b.admin.base, "/api/admin/v1/session")
    st, first = s.request("POST", "/api/admin/v1/auth/login", {"email": email, "password": created["initialPassword"]}, check=False)
    if (first or {}).get("status") == "MFA_ENROLL_REQUIRED":
        s.post("/api/admin/v1/auth/mfa/enroll", {"enrollToken": first["enrollToken"], "totp": demo3.totp(first["totpSecret"])})
    sess = s.get("/api/admin/v1/session")
    if sess.get("mustChangePassword"):
        s.request("POST", "/api/admin/v1/auth/password", {"currentPassword": created["initialPassword"],
                                                          "newPassword": "Bl-" + uuid.uuid4().hex + "!aA1"}, check=False)
    return s


@sc("BL-S01", "预置角色越权 403")
def s01(b: Baseline):
    staff = b.ctx.setdefault("staff", {})
    for rid, (label, method, path) in ROLE_PROBES.items():
        s = staff_session(b, rid, label)
        staff[label] = s
        st, body = s.request(method, path, check=False)
        b.ok(f"{label} 调 {path} → 403", st == 403, f"{st} {(body or {}).get('code')}", 403)


@sc("BL-S02", "买家越权")
def s02(b: Baseline):
    parent, order = b.ctx.get("p01") or (None, None)
    if not order:
        raise Skip("缺 P01 订单")
    o = b.use("or")
    for path in (f"/api/buyer/v1/orders/{order}", f"/api/buyer/v1/orders/parents/{parent}/receipt"):
        st, _ = o.request("GET", path, check=False)
        b.ok(f"他人 {path.split('/v1/')[1][:30]} → 404", st in (403, 404), st, 404)
    addr = b.buyers["main"].get("addressId")
    if addr:
        st, _ = o.request("DELETE", f"/api/buyer/v1/addresses/{addr}", check=False)
        b.ok("删他人地址被拒", st in (403, 404), st)
    st, _ = b.buyer_probe().request("POST", "/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": []}, check=False)
    b.ok("未登录建结算会话 401", st in (401, 403), st)


@sc("BL-S05", "日志不含明文个人信息")
def s05(b: Baseline):
    since = b.ctx.get("started_iso", "30m")
    leaks = []
    for c in ("shop-web-1", "shop-worker-1"):
        out = subprocess.run(["docker", "logs", "--since", since, c], capture_output=True, text=True, check=False)
        text = out.stdout + out.stderr
        for k, info in b.buyers.items():
            if info["email"] in text:
                leaks.append(f"{c}:{k}:email")
            line1 = (info.get("address") or {}).get("line1")
            if line1 and line1 in text:
                leaks.append(f"{c}:{k}:address")
    b.ok("web / worker 日志无本轮买家邮箱、地址明文", not leaks, leaks or "无", "无")


@sc("BL-N01", "交易邮件汇总")
def n01(b: Baseline):
    all_subj = []
    for k, info in b.buyers.items():
        all_subj += b.mail_subjects(info["email"])
    low = [s.lower() for s in all_subj]
    for kw in ("order", "ship", "refund"):
        b.ok(f"有含 “{kw}” 的交易邮件", any(kw in s for s in low), sum(1 for s in low if kw in s))
    # 签收不发邮件，发站内信 ORDER_DELIVERED（notification InboxListener）
    delivered = [o for o in sorted(set(b.orders))
                 if b.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{b.q(o)}'") == "1"]
    if delivered:
        missing = [o for o in delivered if b.scalar(
            f"SELECT COUNT(*) FROM inbox_message WHERE link = '/orders/{b.q(o)}' AND title LIKE '%delivered%'") == "0"]
        b.ok("已签收订单都有签收站内信", not missing, f"{len(delivered) - len(missing)}/{len(delivered)}")
    b.ok("邮件主题无模板 key 泄露", not any("{" in s or "mail." in s for s in all_subj), "无")


@sc("BL-F02", "渠道手续费入账")
def f02(b: Baseline):
    parent, order = b.ctx.get("p01") or (None, None)
    if not parent:
        raise Skip("缺 P01 订单")
    pi = b.stripe("GET", f"/v1/payment_intents/{b.pi_of(parent)}", {"expand[]": "latest_charge.balance_transaction"})
    fee = Decimal(((pi.get("latest_charge") or {}).get("balance_transaction") or {}).get("fee", 0)) / 100
    # 收款后查渠道手续费写 FEE 流水，凭证 bizType = FEE（PostingRules / PostPaymentService）
    b.wait(lambda: b.total(b.journals(parent, "FEE"), "D", "CHANNEL_FEE") > 0, 120, "手续费凭证", interval=5)
    booked = b.total(b.journals(parent, "FEE"), "D", "CHANNEL_FEE")
    b.ok("Stripe 手续费 = 账本 CHANNEL_FEE", fee > 0 and booked == fee, f"Stripe {fee} / 账本 {booked}")


@sc("BL-F03", "Stripe 渠道对账（上一个业务日）")
def f03(b: Baseline):
    """对账只能对已结束的业务日（PAY_RECONCILE_INVALID），所以对上一个洛杉矶业务日；本轮当天的单由次日对账覆盖（T1 BL-F07）。"""
    from datetime import datetime, timedelta
    from zoneinfo import ZoneInfo
    day = (datetime.now(ZoneInfo("America/Los_Angeles")) - timedelta(days=1)).strftime("%Y-%m-%d")
    st, r = b.admin.request("POST", "/api/admin/v1/payment/reconcile/runs", {"provider": "stripe", "day": day}, check=False)
    print(f"  对账 {day}：{st} {json.dumps(r)[:300]}")
    b.ok("对账批次完成", st < 300 and (r or {}).get("status") == "RECONCILED", f"{st} {(r or {}).get('status') or (r or {}).get('code')}")
    if not (r or {}).get("lineCount"):
        raise Skip(f"上一个业务日 {day} 渠道没有流水（lineCount 0），本轮无从核对；有沙箱交易的次日再跑")
    diffs = b.admin.get(f"/api/admin/v1/payment/reconcile/diffs?provider=stripe&day={day}&size=200") or {}
    items = diffs.get("items") or []
    kinds: dict[str, int] = {}
    for x in items:
        k = f"{x.get('diffType') or x.get('type')}/{x.get('status')}"
        kinds[k] = kinds.get(k, 0) + 1
    print(f"  渠道明细 {r.get('lineCount')} 条，差异 {len(items)} 条：{kinds}")
    # 差异状态：PENDING_NEXT_DAY / OPEN / AUTO_FIXED / RESOLVING / RESOLVED / IGNORED（ReconcileAdminApi）；OPEN、RESOLVING 是待人工
    open_ = [x for x in items if x.get("status") in ("OPEN", "RESOLVING")]
    b.ok("没有待人工处理的对账差异（OPEN / RESOLVING）", not open_, len(open_), 0)
    st2, _ = b.admin.request("POST", "/api/admin/v1/payment/reconcile/runs", {"provider": "stripe", "day": day}, check=False)
    b.ok("重跑幂等", st2 < 300, st2)


@sc("BL-F01", "逐单钱货账汇总")
def f01(b: Baseline):
    bad = []
    for order in sorted(set(b.orders)):
        parent = b.parent_of(order)
        j = b.journals(parent, "PAY")
        if j and b.total(j, "D") != b.total(j, "C"):
            bad.append(f"{parent} PAY")
        for rno, status, amt in b.refunds_of(parent):
            if status == "SUCCEEDED":
                rj = b.journals(rno, "REFUND") or b.journals(order, "REFUND")
                if not rj or b.total(rj, "D") != b.total(rj, "C"):
                    bad.append(f"{rno} REFUND")
        t = b.trade_row(order)
        pr = b.pay_row(parent)
        if pr and pr["status"] == "PAID" and t["status"] in ("WAIT_PAY",):
            bad.append(f"{order} 已收款但订单待付款")
    b.ok(f"本轮 {len(set(b.orders))} 张订单凭证平衡、状态一致", not bad, bad or "全部一致", "全部一致")
    n = b.scalar("SELECT COUNT(*) FROM consistency_diff WHERE order_no IN (" + ",".join(f"'{b.q(o)}'" for o in set(b.orders)) + ")") if b.orders else "0"
    b.ok("钱货互锁巡检无差异记录（当日巡检次日才覆盖，见 BL-F07）", n == "0", n, 0)


@sc("BL-D04", "买家站页面渲染（Playwright）")
def d04(b: Baseline):
    parent, order = b.ctx.get("p01") or (None, None)
    script = demo3.REPO / "scripts" / "baseline" / "pages.mjs"
    env = {**__import__("os").environ, "BL_BASE": b.buyer_url, "BL_FAMILY": str(b.families.get(b.a, "")), "BL_QUERY": f"Baseline {b.tag}"}
    out = subprocess.run(["node", str(script)], capture_output=True, text=True, timeout=300, check=False, env=env)
    print("  " + "\n  ".join((out.stdout + out.stderr).strip().splitlines()[-15:]))
    b.ok("页面全部渲染（pages.mjs 退出码 0）", out.returncode == 0, out.returncode, 0)
    logs = subprocess.run(["docker", "logs", "--since", "15m", "shop-buyer-web-1"], capture_output=True, text=True).stderr
    errs = [l for l in logs.splitlines() if "Error" in l and "digest" not in l][:3]
    b.ok("buyer-web 无服务端渲染报错", not errs, errs or "无", "无")


# ====================================================================== 编排

T0_ORDER = [
    "BL-S03", "BL-G01", "BL-G02", "BL-A01", "BL-A03", "BL-D01", "BL-D02", "BL-D03",
    "BL-K01", "BL-K02", "BL-K03", "BL-K04", "BL-K05", "BL-K06",
    "BL-P01", "BL-P02", "BL-P09", "BL-O01", "BL-O02", "BL-R05", "BL-S01", "BL-F04", "BL-P06", "BL-R10",
    "@pay-timeout", "BL-P03", "@cooling", "BL-L01", "BL-L02", "BL-O03", "BL-L11", "BL-O04", "BL-L05", "BL-L04",
    "BL-P08", "BL-L03", "BL-R01", "BL-R03", "BL-R04", "BL-R02",
    "BL-L09", "BL-C01", "BL-S02", "BL-F02", "BL-F03", "BL-D04", "BL-F01", "BL-S05", "BL-N01",
]


def hook(b: Baseline, name: str):
    """编排里的准备步骤（不是场景）：调参数、造后续场景要用的订单。"""
    if name == "@pay-timeout":
        b.config_set("trade.pay-timeout", "PT3M", "baseline P08")
    elif name == "@cooling":
        b.set_cooling(1)
        b.ctx["p01l"] = b.paid_order({b.c: 1}, "pm_card_visa", b.use("main"))          # L01–L03、R01
        b.use("cpn")
        b.ctx["l11"] = b.paid_order({b.a: 2, b.b: 1}, "pm_card_visa", b.buyers["cpn"]["client"])   # L11、R02–R04（含满减与券）
        b.ctx["o04"] = b.paid_order({b.b: 1}, "pm_card_visa", b.use("or"))             # O04、L05
        bad = b.new_buyer("bad", address=False)
        bad.post("/api/buyer/v1/addresses", {"address": {"receiverName": "Baseline Bad", "phone": "+14155550100", "country": "US",
                 "region": "CA", "city": "San Francisco", "line1": "99999 Nowhere Imaginary Blvd", "postalCode": "94105"},
                 "verified": False, "isDefault": True})
        b.ctx["l04"] = b.paid_order({b.b: 1}, "pm_card_visa", bad)                      # L04


def need_for(sid: str) -> list[str]:
    """--only 时自动补的前置（编排步骤与场景）。"""
    base = ["BL-G01", "BL-A03"]
    m = {
        "BL-K02": [], "BL-K03": [], "BL-K04": [], "BL-O01": ["BL-K03", "BL-P01"], "BL-O02": ["BL-K04"],
        "BL-P09": ["BL-P02"], "BL-P08": ["@pay-timeout", "BL-P03"], "BL-R10": ["BL-P06"],
        "BL-F04": ["BL-K03", "BL-S01"], "BL-L01": ["BL-K03", "BL-K04", "@cooling"], "BL-L02": ["BL-K03", "BL-K04", "@cooling", "BL-L01"],
        "BL-L03": ["BL-K03", "BL-K04", "@cooling", "BL-L01", "BL-L02"], "BL-R01": ["BL-K03", "BL-K04", "@cooling", "BL-L01", "BL-L02", "BL-L03"],
        "BL-L11": ["BL-K03", "BL-K04", "@cooling"], "BL-O04": ["BL-K03", "BL-K04", "@cooling"], "BL-L05": ["BL-K03", "BL-K04", "@cooling", "BL-O04"],
        "BL-L04": ["BL-K03", "BL-K04", "@cooling"], "BL-R03": ["BL-K03", "BL-K04", "@cooling", "BL-L11"],
        "BL-R02": ["BL-K03", "BL-K04", "@cooling", "BL-L11"], "BL-R04": ["BL-K03", "BL-K04", "@cooling", "BL-L11"],
        "BL-L09": ["BL-K03", "BL-K04", "BL-P06"], "BL-C01": ["BL-P01"], "BL-S02": ["BL-K03", "BL-P01"], "BL-F02": ["BL-P01"],
        "BL-O03": ["BL-K03", "BL-K04", "@cooling", "BL-L01", "BL-L02"],
    }
    return base + m.get(sid, [])
