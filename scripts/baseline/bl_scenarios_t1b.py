"""发布基线 T1 其余“自”场景的脚本（第二部分，编号与 docs/uat/baseline/scenarios.md 一致）。

与 bl_scenarios_t1 相同：每个场景自己造买家与订单，只要求先跑 BL-G01；未发货的测试订单记进 b.orders，收尾统一取消。
要“已签收订单”的场景（O06、R06、L07）共用编排步骤 @t1-delivered 先打单出库的两张单，场景里再等 EasyPost 测试轨迹推进到签收，
等签收的十来分钟里其他场景照常跑。
"""

from __future__ import annotations

import json
from decimal import Decimal

from bl_core import Baseline, DemoError, Skip, d
from bl_scenarios import sc
from bl_scenarios_t1 import card_submit, code_of, hold_shipping, wait_paid


# ====================================================================== 编排：已出库订单

def ship_fixture(b: Baseline):
    """@t1-delivered：买家 dlv 下三单（O06 / R06 用 A×1，L07 用 B×1，R09 用 A×1 + B×1），冷静期 1 分钟自动打单、扫码出库；之后恢复长冷静期。"""
    b.set_cooling(1)
    # L07：自动完成截止在签收时算定（签收 + after-delivered），须在签收前调短
    b.config_set("trade.auto-complete.after-delivered", "PT1M", "baseline L07")
    c = b.new_buyer("dlv")
    fx = {}
    for key, offers in (("r06", {b.a: 1}), ("l07", {b.b: 1}), ("r09", {b.a: 1, b.b: 1})):
        parent, order = b.paid_order(offers, "pm_card_visa", c)
        fx[key] = (parent, order)
    for key, (parent, order) in fx.items():
        pkg = b.ship(order)
        fx[key] = (parent, order, pkg["packageNo"])
        print(f"  {key}: {order} 已出库，包裹 {pkg['packageNo']}")
    b.ctx["dlv"] = fx
    b.set_cooling(120)


def delivered(b: Baseline, key: str) -> tuple[str, str]:
    fx = (b.ctx.get("dlv") or {}).get(key)
    if not fx:
        raise Skip("缺 @t1-delivered 的已出库订单")
    parent, order, pkg = fx
    if b.scalar(f"SELECT delivered_at IS NOT NULL FROM trade_order WHERE order_no = '{b.q(order)}'") != "1":
        b.wait_delivered(order, pkg)
    return parent, order


# ====================================================================== P：拒付文案

@sc("BL-P04", "余额不足、过期卡", "T1")
def p04(b: Baseline):
    """拒付原因由提交结果 / 支付结果的 failReason 带回（标准化原因）；买家可读文案按设计只给通用提示“换一张卡”
    （08-支付 §7、PaymentMappings.buyerMessage：防盗卡测试，不区分余额不足与过期），买家站支付结果页显示
    “Payment didn't go through / Your order is saved. Try another card…”。"""
    hold_shipping(b)
    c = b.new_buyer("p04")
    page = b.checkout({b.b: 1}, c)
    st, body = b.submit_card(page, "pm_card_chargeDeclinedInsufficientFunds", c)
    parent = body.get("parentOrderNo")
    b.ok("余额不足：仍生成待付款订单", st < 300 and bool(parent), f"{st} {parent or code_of(body)}")
    if not parent:
        return
    b.ok("提交结果 failReason = INSUFFICIENT_FUNDS", body.get("failReason") == "INSUFFICIENT_FUNDS", f"{body.get('paymentStatus')} {body.get('failReason')}")
    res = c.get(f"/api/buyer/v1/orders/parents/{parent}/payment-result")
    b.ok("支付结果页 FAILED + INSUFFICIENT_FUNDS（买家站提示换卡重付）",
         res.get("status") == "FAILED" and res.get("failReason") == "INSUFFICIENT_FUNDS", f"{res.get('status')} {res.get('failReason')}")
    st, rb = c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
                       {"paymentMethod": {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_chargeDeclinedExpiredCard")}}, check=False)
    b.ok("换过期卡补付：被拒、failReason = EXPIRED_CARD", (rb or {}).get("failReason") == "EXPIRED_CARD", f"{st} {(rb or {}).get('failReason') or code_of(rb)}")
    res = c.get(f"/api/buyer/v1/orders/parents/{parent}/payment-result")
    b.ok("支付结果页 FAILED + EXPIRED_CARD",
         res.get("status") == "FAILED" and res.get("failReason") == "EXPIRED_CARD", f"{res.get('status')} {res.get('failReason')}")
    orders = b.orders_of(parent)
    mine = [o for o in c.get("/api/buyer/v1/orders").get("items") or [] if o.get("parentOrderNo") == parent]
    b.ok("两次被拒仍只有一张订单（不建重复订单）", len(orders) == 1 and len(mine) <= 1, f"子单 {len(orders)}，列表 {len(mine)}")
    b.ok("没有成功扣款", b.txn_count(parent) == 0, b.txn_count(parent), 0)
    c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
              {"paymentMethod": {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa")}}, check=False)
    wait_paid(b, parent)
    b.ok("换正常卡补付成功、只有一笔成功交易", b.txn_count(parent) == 1, b.txn_count(parent), 1)


# ====================================================================== O：确认收货（美国站没有）

@sc("BL-O06", "买家确认收货不适用（美国站）", "T1")
def o06(b: Baseline):
    fx = (b.ctx.get("dlv") or {}).get("r06")
    if not fx:
        raise Skip("缺 @t1-delivered 的已出库订单")
    parent, order, _ = fx
    c = b.buyers["dlv"]["client"]
    det = c.get(f"/api/buyer/v1/orders/{order}")
    acts = [a.get("code") for a in det.get("actions") or []]
    b.ok("已发货订单详情没有 CONFIRM_RECEIPT 动作", "CONFIRM_RECEIPT" not in acts, acts)
    st, r = c.request("POST", f"/api/buyer/v1/orders/{order}/confirm-receipt", {}, check=False)
    b.ok("直接调确认收货被拒（只在中国站）", 400 <= st < 500, f"{st} {code_of(r)}")
    b.ok("订单状态未变（仍为已发货）", b.trade_row(order)["status"] == "SHIPPED", b.trade_row(order)["status"], "SHIPPED")


# ====================================================================== R：风险买家转人工后拒绝

@sc("BL-R06", "风险买家转人工后拒绝", "T1")
def r06(b: Baseline):
    """退款滥用名单（refund-abuse LISTED）上的买家：政策内无理由退货也不自动批准，转人工；客服拒绝后不退款、买家看到已拒绝。"""
    parent, order = delivered(b, "r06")
    c = b.buyers["dlv"]["client"]
    buyer_id = b.scalar(f"SELECT user_id FROM trade_order WHERE order_no = '{b.q(order)}'")
    item = b.item_of(order, b.a)
    b.admin.post(f"/api/admin/v1/aftersales/buyers/{buyer_id}/refund-abuse", {"status": "LISTED", "reason": "baseline R06 high refund rate"})
    b.restore.append(("refund-abuse clear", lambda: b.admin.request("POST", f"/api/admin/v1/aftersales/buyers/{buyer_id}/refund-abuse",
                                                                    {"status": "CLEARED", "reason": "baseline R06 done"}, check=False)))
    st, r = c.request("POST", "/api/buyer/v1/aftersales", {"orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": item, "quantity": "1"}],
                                                           "reasonCode": "NO_LONGER_NEEDED", "returnMethod": "PREPAID_LABEL"}, check=False)
    no = (r or {}).get("aftersaleNo")
    b.ok("风险买家申请受理", st < 300 and bool(no), f"{st} {no or code_of(r)}")
    if not no:
        return
    a = b.as_full(no)
    b.ok("不自动批准、转人工审核", a["status"] not in ("WAIT_BUYER_RETURN", "REFUNDED", "COMPLETED"), f"{a['status']}/{a['subNode']}")
    st, rr = b.admin.request("POST", f"/api/admin/v1/aftersales/{no}/reject", {"reason": "Return reviewed and declined"}, check=False)
    b.ok("客服拒绝", st < 300, f"{st} {code_of(rr)}")
    b.ok("售后单 REJECTED", b.as_full(no)["status"] == "REJECTED", b.as_full(no)["status"], "REJECTED")
    b.ok("拒绝后不退款", b.pay_row(parent)["refunded"] == Decimal("0") and not b.refunds_of(parent), b.pay_row(parent)["refunded"], "0")
    mine = c.get(f"/api/buyer/v1/aftersales/{no}")
    status = (mine.get("summary") or {}).get("status") or mine.get("status")
    b.ok("买家看到已拒绝", status == "REJECTED", status, "REJECTED")


# ====================================================================== 公共

import os  # noqa: E402
import re  # noqa: E402
import subprocess  # noqa: E402
import time  # noqa: E402
import urllib.error  # noqa: E402
import urllib.request  # noqa: E402
import uuid  # noqa: E402

from bl_core import Client, demo3  # noqa: E402
from bl_scenarios import iso, money, staff_session  # noqa: E402
from bl_scenarios_t1 import mail_text, mails, raw  # noqa: E402


def db_write(b: Baseline, statement: str):
    """只允许把本轮验证码挑战置为过期（A02）；其余一律拒绝。"""
    if not re.fullmatch(r"UPDATE otp_challenge SET expires_at = UTC_TIMESTAMP\(3\) - INTERVAL 1 MINUTE WHERE id = \d+", statement):
        raise DemoError(f"refused write: {statement[:80]}")
    env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
    out = subprocess.run(["docker", "exec", "-e", "MYSQL_PWD", f"{b.project}-mysql-1", "mysql", "-ushop", "shop", "-e", statement],
                         capture_output=True, text=True, check=False, env=env)
    if out.returncode != 0:
        raise DemoError(f"写入失败：{out.stderr.strip()[:200]}")


def user_id(c: Client) -> str:
    return str(c.get("/api/buyer/v1/auth/session").get("userId"))


def staff(b: Baseline, role: int, label: str) -> Client:
    """同一轮里同名员工只建一次。"""
    cache = b.ctx.setdefault("t1b_staff", {})
    if label not in cache:
        cache[label] = staff_session(b, role, label)
    return cache[label]


def zh(c: Client, method: str, path: str, body=None) -> tuple[int, dict]:
    st, text, _ = raw(c, method, path, {"Accept-Language": "zh-CN"}, body)
    try:
        return st, json.loads(text or "{}")
    except ValueError:
        return st, {"raw": text[:200]}


def coupon_template(b: Baseline, name: str, face: str | None, offers: list[str], per_user: int = 1, distribution: str = "CLAIM",
                    ctype: str = "AMOUNT_OFF") -> str:
    """face 为 None 且 ctype = SHIPPING_OFF 时运费全免。"""
    body = {"name": f"{name} {b.tag}", "type": ctype, "scope": {"offerIds": offers},
            "validityType": "RELATIVE", "validDays": 7, "distribution": distribution, "perUserLimit": per_user, "budget": money("1000.00")}
    if face is not None:
        body["faceValue"] = money(face)
    tpl = b.admin.post("/api/admin/v1/promotion/templates", body)["id"]
    b.admin.post(f"/api/admin/v1/promotion/templates/{tpl}/status", {"status": "ACTIVE"})
    b.restore.append((f"template {tpl}", lambda: b.admin.request("POST", f"/api/admin/v1/promotion/templates/{tpl}/status", {"status": "ENDED"}, check=False)))
    return tpl


def claim(b: Baseline, c: Client, tpl: str, n: int = 1) -> list[str]:
    return [c.post("/api/buyer/v1/coupons/claim", {"templateId": tpl, "requestId": f"bl-{b.tag}-{tpl}-{i}"})["couponId"] for i in range(n)]


# ====================================================================== A：验证码

@sc("BL-A02", "验证码错误、过期、锁定", "T1")
def a02(b: Baseline):
    """OtpService：一个挑战最多试 5 次（第 5 次错 AUTH_OTP_TOO_MANY_ATTEMPTS，之后对码也不行）；10 分钟过期 AUTH_OTP_EXPIRED；
    60 秒冷却 AUTH_OTP_COOLDOWN；发码频率超限 429 RISK_CHALLENGE_REQUIRED，details.retryAfterSeconds = 窗口剩余秒数。"""
    c = b.buyer_probe()
    email = f"bl.a02.{b.tag.lower()}@example.test"
    b.mail_to.append(email)
    sent = c.post("/api/buyer/v1/auth/otp/send", {"email": email})
    code = b.wait(lambda: b.otp_code(email), 60, "验证码邮件")
    wrong = "000000" if code != "000000" else "111111"
    codes = []
    for _ in range(5):
        st, r = c.request("POST", "/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": wrong}, check=False)
        codes.append(f"{st} {code_of(r)}")
    b.ok("错码第 1–4 次 AUTH_OTP_INVALID", all(x == "422 AUTH_OTP_INVALID" for x in codes[:4]), codes[:4])
    b.ok("第 5 次锁定 AUTH_OTP_TOO_MANY_ATTEMPTS", codes[4] == "422 AUTH_OTP_TOO_MANY_ATTEMPTS", codes[4])
    st, r = c.request("POST", "/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code}, check=False)
    b.ok("锁定后正确验证码也不行", st == 422 and code_of(r) == "AUTH_OTP_TOO_MANY_ATTEMPTS", f"{st} {code_of(r)}")
    st, r = c.request("POST", "/api/buyer/v1/auth/otp/send", {"email": email}, check=False)
    b.ok("60 秒内重发被拒 AUTH_OTP_COOLDOWN（带剩余秒数）", st == 429 and code_of(r) == "AUTH_OTP_COOLDOWN" and (r.get("details") or {}).get("cooldownSeconds"),
         f"{st} {code_of(r)} {(r or {}).get('details')}")
    time.sleep(62)
    seen = b.otp_code(email)
    sent2 = c.post("/api/buyer/v1/auth/otp/send", {"email": email})
    code2 = b.wait(lambda: (lambda x: x if x and x != seen else None)(b.otp_code(email)), 60, "新验证码邮件")
    db_write(b, f"UPDATE otp_challenge SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE id = {int(sent2['challengeId'])}")
    st, r = c.request("POST", "/api/buyer/v1/auth/otp/verify", {"challengeId": sent2["challengeId"], "email": email, "code": code2}, check=False)
    b.ok("过期验证码被拒 AUTH_OTP_EXPIRED", st == 422 and code_of(r) == "AUTH_OTP_EXPIRED", f"{st} {code_of(r)}")

    # 发码频率：临时给 SEND_OTP 加一条“同一邮箱 1 小时 2 次”的规则（只影响本轮这个邮箱），收尾恢复
    cfg = next((x for x in b.admin.get("/api/admin/v1/risk/configs") if x.get("key") == "velocity.SEND_OTP"), None)
    if not cfg:
        raise DemoError("risk config velocity.SEND_OTP not found")
    cur = cfg.get("value") or cfg.get("defaultValue")
    rules = list((cur or {}).get("rules") or [])
    b.admin.put("/api/admin/v1/risk/configs/velocity.SEND_OTP", {"value": {"rules": rules + [{"dim": "ACCOUNT", "window": "1h", "challengeAt": 2}]}})
    b.restore.append(("risk velocity.SEND_OTP", lambda: b.admin.put("/api/admin/v1/risk/configs/velocity.SEND_OTP", {"value": {"rules": rules}})))
    time.sleep(31)  # 风控阈值热生效最长 30 秒
    got = None
    for _ in range(4):
        time.sleep(61)
        st, r = c.request("POST", "/api/buyer/v1/auth/otp/send", {"email": email}, check=False)
        if code_of(r) == "RISK_CHALLENGE_REQUIRED":
            got = (st, r)
            break
    det = (got[1].get("details") or {}) if got else {}
    secs = det.get("retryAfterSeconds")
    b.ok("超过发码频率 429 RISK_CHALLENGE_REQUIRED，带 retryAfterSeconds", bool(got) and got[0] == 429 and isinstance(secs, int) and 0 < secs <= 3600,
         f"{got[0] if got else '-'} {code_of(got[1]) if got else '未触发'} retryAfter={secs}")
    msg = (got[1].get("message") or "") if got else ""
    b.ok("限频提示按窗口剩余时间（in N minutes / a minute）", bool(re.search(r"in (a minute|\d+ minutes|\d+ hours?)", msg)), msg[:80])
    b.ctx["a02_rate"] = (got[0], secs) if got else None
    b.admin.put("/api/admin/v1/risk/configs/velocity.SEND_OTP", {"value": {"rules": rules}})


# ====================================================================== K：零元单、小额单、限购

@sc("BL-K07", "零元单", "T1")
def k07(b: Baseline):
    """应付为 0 不走支付渠道，内部记“无需支付”直接待发货；每账号每日零元单上限 trade.zero-pay.daily-limit（临时调为 1）。"""
    hold_shipping(b)
    b.config_set("trade.zero-pay.daily-limit", "1", "baseline K07")
    tpl = coupon_template(b, "BL zero pay", "100.00", [b.c], per_user=2)
    ship = coupon_template(b, "BL zero pay ship", None, [b.c], per_user=2, ctype="SHIPPING_OFF")  # 一单一张商品券 + 一张运费券
    c = b.new_buyer("k07")
    claim(b, c, tpl, 2)
    claim(b, c, ship, 2)
    time.sleep(31)  # 运行参数缓存最长 30 秒
    page = b.checkout({b.c: 1}, c)
    s = b.summary(page)
    b.ok("用券后应付 $0.00", s["payAmount"] == 0, f"商品 {s['itemAmount']} 券 {s['coupon']} 运费 {s['freight'] - s['shippingDiscount']} 税 {s['tax']} → {s['payAmount']}", "0.00")
    st, body = card_submit(b, page, None, c)
    parent = body.get("parentOrderNo")
    b.ok("提交成功、支付状态 SUCCEEDED（无需支付）", st < 300 and body.get("paymentStatus") == "SUCCEEDED", f"{st} {body.get('paymentStatus')} {code_of(body)}")
    if not parent:
        return
    order = wait_paid(b, parent)
    provs = [r[0] for r in b.sql("SELECT IFNULL(t.provider,'') FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
                                 f"WHERE o.parent_order_no = '{b.q(parent)}'")]
    b.ok("没有走支付渠道（无 stripe / paypal 交易）", not any(p in ("stripe", "paypal") for p in provs), provs or "无交易")
    b.ok("订单直接待发货", b.trade_row(order)["status"] == "WAIT_SHIP", b.trade_row(order)["status"])
    n0 = len(b.sql(f"SELECT order_no FROM trade_order WHERE user_id = {int(user_id(c))}"))
    page2 = b.checkout({b.c: 1}, c)
    st, r = card_submit(b, page2, None, c)
    n1 = len(b.sql(f"SELECT order_no FROM trade_order WHERE user_id = {int(user_id(c))}"))
    b.ok("同一天第二张零元单被拦 TRADE_ZERO_PAY_DAILY_LIMIT", st == 422 and code_of(r) == "TRADE_ZERO_PAY_DAILY_LIMIT", f"{st} {code_of(r)}")
    b.ok("被拦时不建单", n1 == n0, f"{n0} → {n1}")
    b.clear_cart(c)


@sc("BL-K08", "小额单只走 PayPal", "T1")
def k08(b: Baseline):
    """应付 $0.01–$0.49：收银台不给卡（options 只剩 PAYPAL，site settings minAmountHints.CARD = 0.50，前端提示 cardMinimum）；
    硬用卡提交：建单、付款失败 PAY_AMOUNT_BELOW_CARD_MINIMUM、不扣款。"""
    hold_shipping(b)
    tpl = coupon_template(b, "BL small pay", "89.70", [b.c])
    ship = coupon_template(b, "BL small pay ship", None, [b.c], ctype="SHIPPING_OFF")
    c = b.new_buyer("k08")
    claim(b, c, tpl)
    claim(b, c, ship)
    page = b.checkout({b.c: 1}, c)
    pay = b.summary(page)["payAmount"]
    b.ok("应付在 $0.01–$0.49 之间", Decimal("0.01") <= pay <= Decimal("0.49"), pay)
    opts = c.get(f"/api/buyer/v1/payment-methods/options?amount={pay}")
    methods = sorted({o.get("method") for o in opts or []})
    b.ok("收银台只给 PayPal（没有卡 / Apple Pay / Google Pay）", methods == ["PAYPAL"], methods)
    big = sorted({o.get("method") for o in c.get("/api/buyer/v1/payment-methods/options?amount=30.00") or []})
    b.ok("$30 时卡可用（对照）", "CARD" in big, big)
    hints = (c.get("/api/buyer/v1/site/settings") or {}).get("minAmountHints") or {}
    b.ok("站点设置给出卡最低金额提示 0.50（前端提示“Card payments need … at least $0.50”）", str(hints.get("CARD")) in ("0.50", "0.5"), hints)
    st, body = b.submit_card(page, "pm_card_visa", c)
    parent = body.get("parentOrderNo")
    b.ok("硬用卡提交：付款失败 PAY_AMOUNT_BELOW_CARD_MINIMUM", body.get("failReason") == "PAY_AMOUNT_BELOW_CARD_MINIMUM",
         f"{st} {body.get('paymentStatus')} {body.get('failReason') or code_of(body)}")
    if parent:
        b.ok("未扣款", b.txn_count(parent) == 0, b.txn_count(parent), 0)
        for o in b.orders_of(parent):
            c.request("POST", f"/api/buyer/v1/orders/{o}/cancel", {"reason": "CHANGED_MIND"}, check=False)


@sc("BL-K09", "限购与订单备注", "T1")
def k09(b: Baseline):
    """运营给 Z 设限购（每单 2、每人每天 2）：详情页接口给出限购；加购 5 件截到 2 件并提示；买满后再下单提交被拦 LIMIT_EXCEEDED。
    订单备注：结算页 SET_FIELD groupAttrs.{组}.plat.delivery_note，订单详情带出。"""
    hold_shipping(b)
    lim = b.admin.post("/api/admin/v1/purchase-limits", {
        "scope": "OFFER", "scopeId": str(b.z), "perOrderMax": "2", "perBuyerMax": "2", "window": "DAY", "dimensions": ["ACCOUNT"],
        "refundReturns": False, "hot": False, "startAt": iso(-60), "endAt": iso(3 * 3600), "priority": 1})
    b.ok("运营建限购规则", bool((lim or {}).get("id")), (lim or {}).get("id"))
    c = b.buyers.get("k07", {}).get("client") or b.new_buyer("k09")
    shown = c.get(f"/api/buyer/v1/purchase-limits?offerIds={b.z}")
    row = next((x for x in shown or [] if str(x.get("offerId")) == str(b.z)), {})
    b.ok("详情页接口显示限购（每单 2、每人 2）", str(row.get("perOrderMax")) == "2" and str(row.get("perBuyerMax")) == "2", row)
    b.clear_cart(c)
    st, r = c.request("POST", "/api/buyer/v1/cart/items", {"offerId": b.z, "quantity": "5"}, check=False)
    cart = c.get("/api/buyer/v1/cart")
    qty = [x["data"].get("quantity") for x in cart["components"].values() if x.get("type") == "line"]
    b.ok("加购 5 件被截到 2 件并提示（QTY_CAPPED_LIMIT）", st < 300 and [str(q).split(".")[0] for q in qty] == ["2"]
         and "QTY_CAPPED_LIMIT" in json.dumps(r) + json.dumps(cart), f"{st} 数量 {qty}")
    ids_ = [x["data"]["cartItemId"] for x in cart["components"].values() if x.get("type") == "line"]
    page = c.post("/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids_})
    gk = next((x["data"].get("groupKey") for x in page["components"].values() if x.get("type") == "shopGroup"), None)
    note = "Leave at the front desk (BL)"
    page = c.post(f"/api/buyer/v1/checkout/sessions/{page['sid']}/actions", {
        "expectVersion": page["version"], "actions": [{"type": "SET_FIELD", "path": f"groupAttrs.{gk}.plat.delivery_note", "value": note}]})
    st, body = card_submit(b, page, {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa")}, c)
    b.ok("买 2 件（带配送备注）下单成功", st < 300 and body.get("parentOrderNo"), f"{st} {body.get('parentOrderNo') or code_of(body)}")
    if not body.get("parentOrderNo"):
        return
    order = wait_paid(b, body["parentOrderNo"])
    det = c.get(f"/api/buyer/v1/orders/{order}")
    # 设计（履约 §作业指引、模型扩展与打标）：配送备注冻结进子单参数，带到发货单的面单备注（拣货单与面单），订单详情不要求展示
    b.ok("配送备注冻结进子单参数", note in (b.scalar(f"SELECT IFNULL(ext_attrs,'') FROM trade_order WHERE order_no = '{b.q(order)}'") or ""), "plat.delivery_note")
    rm = b.wait(lambda: b.scalar(f"SELECT IFNULL(MAX(ship_remark),'') FROM delivery_order WHERE order_no = '{b.q(order)}'") or None, 60, "发货单生成", interval=2)
    b.ok("发货单带上面单备注（ship_remark）", rm == note, rm)
    left = c.get(f"/api/buyer/v1/purchase-limits?offerIds={b.z}")
    b.ok("剩余可买 0", str(next((x for x in left or []), {}).get("remaining")) in ("0", "0.0"), left)
    st, r = c.request("POST", "/api/buyer/v1/cart/items", {"offerId": b.z, "quantity": "1"}, check=False)
    blocked = st >= 400 or "LIMIT_EXCEEDED" in json.dumps(c.get("/api/buyer/v1/cart"))
    if not blocked:
        cart = c.get("/api/buyer/v1/cart")
        ids_ = [x["data"]["cartItemId"] for x in cart["components"].values() if x.get("type") == "line"]
        st2, page2 = c.request("POST", "/api/buyer/v1/checkout/sessions", {"source": "FROM_CART", "cartItemIds": ids_}, check=False)
        if st2 < 300:
            st, r = card_submit(b, page2, {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa")}, c)
            blocked = st == 422 and "LIMIT_EXCEEDED" in json.dumps(r)
        else:
            blocked, r = "LIMIT_EXCEEDED" in json.dumps(page2), page2
    b.ok("买满后再买被拦（LIMIT_EXCEEDED）", blocked, f"{st} {code_of(r)} {json.dumps((r or {}).get('details') or '')[:100]}")
    b.clear_cart(c)


# ====================================================================== P：支付风控

@sc("BL-P11", "支付风控挑战", "T1")
def p11(b: Baseline):
    """同一买家 1 小时内付款失败计数（Redis pay:fail:*，5 次要求人机验证、10 次封 24 小时）：达到 10 次后连正常卡也不放行
    （failReason PAY_CAPTCHA_REQUIRED、不扣款）。计数按会话 / 用户 / IP 记，本机所有买家共用 IP，场景结束即清计数键。"""
    hold_shipping(b)
    c = b.new_buyer("p11")
    b.restore.append(("clear pay risk counters", b.clear_risk_counters))
    b.clear_risk_counters()
    page = b.checkout({b.b: 1}, c)
    st, body = b.submit_card(page, "pm_card_chargeDeclined", c)
    parent = body.get("parentOrderNo")
    if not parent:
        raise DemoError(f"首单未建 {st} {code_of(body)}")
    reasons = [body.get("failReason")]
    for _ in range(9):
        st, r = c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
                          {"paymentMethod": {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_chargeDeclined")}}, check=False)
        reasons.append((r or {}).get("failReason") or code_of(r))
    print(f"  前 10 次失败原因：{reasons}")
    b.ok("前几次按渠道原因失败（CARD_DECLINED）", reasons[0] == "CARD_DECLINED" and reasons.count("CARD_DECLINED") >= 5, reasons)
    st, r = c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
                      {"paymentMethod": {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa")}}, check=False)
    fr = (r or {}).get("failReason") or code_of(r)
    # 场景：达到阈值后要求人机验证或暂停。dev 无 Turnstile，实测第 6 次起账号风控直接拒（PAY_RISK_REJECTED，对买家只给通用提示）
    b.ok("达到阈值后正常卡也被拦（人机验证或风控拒绝）", fr in ("PAY_CAPTCHA_REQUIRED", "PAY_RISK_REJECTED"), f"{st} {fr}")
    b.ok("被拦时不给渠道拒付原因（防试卡）", "declin" not in json.dumps(r or {}).lower(), (r or {}).get("message", "")[:80])
    b.ok("被暂停时不扣款", b.txn_count(parent) == 0, b.txn_count(parent), 0)
    b.clear_risk_counters()
    st, r = c.request("POST", f"/api/buyer/v1/orders/parents/{parent}/pay",
                      {"paymentMethod": {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa")}}, check=False)
    wait_paid(b, parent)
    b.ok("清除计数（模拟 24 小时后 / 客服解除）后可正常付款", b.txn_count(parent) == 1, b.txn_count(parent), 1)


# ====================================================================== L：交接、自动完成、多仓

@sc("BL-L06", "交接批次与 ScanForm", "T1")
def l06(b: Baseline):
    fx = b.ctx.get("dlv") or {}
    if not fx:
        raise Skip("缺 @t1-delivered 的已出库包裹")
    pkgs = [v[2] for v in fx.values()]
    carrier = b.pkg_row(pkgs[0])["carrier"]
    wh_staff = staff(b, 3, "wh")
    r = wh_staff.post("/api/admin/v1/fulfillment/handovers", {"warehouseId": str(b.wh), "carrierCode": carrier})
    batch = r.get("batchNo")
    inside = b.scalar(f"SELECT COUNT(*) FROM package WHERE handover_batch_no = '{b.q(batch)}' AND package_no IN ({','.join(repr(b.q(p)) for p in pkgs)})") if batch else "0"
    b.ok(f"仓库按承运商 {carrier} + 仓库生成交接批次", bool(batch) and int(r.get("packageCount") or 0) >= len(pkgs), f"{batch} 包裹 {r.get('packageCount')}")
    b.ok("本轮出库的包裹都在批次里", inside == str(len(pkgs)), inside, len(pkgs))
    if carrier.upper() == "USPS":
        b.ok("生成 USPS ScanForm（EasyPost form_url）", bool(r.get("documentUrl")) and "easypost" in (r.get("documentUrl") or ""), (r.get("documentUrl") or "无")[:60])
        sf = b.scalar(f"SELECT IFNULL(provider_handover_id,'') FROM handover_batch WHERE batch_no = '{b.q(batch)}'")
        b.ok("批次记下 ScanForm id（sf_）", sf.startswith("sf_"), sf[:12])
    r2 = wh_staff.post("/api/admin/v1/fulfillment/handovers", {"warehouseId": str(b.wh), "carrierCode": carrier})
    b.ok("同仓同承运商同日再生成：同一批次（幂等）", r2.get("batchNo") == batch, r2.get("batchNo"))
    st, e = wh_staff.request("POST", "/api/admin/v1/fulfillment/handovers", {"warehouseId": str(b.wh), "carrierCode": "FEDEX"}, check=False)
    b.ok("没有待交接包裹的承运商：422 FUL_HANDOVER_EMPTY", st == 422 and code_of(e) == "FUL_HANDOVER_EMPTY", f"{st} {code_of(e)}")
    lst = wh_staff.get(f"/api/admin/v1/fulfillment/handovers?warehouseId={b.wh}")
    b.ok("交接单列表能查到", batch in json.dumps(lst), "")


@sc("BL-L07", "签收后自动完成", "T1")
def l07(b: Baseline):
    """trade.auto-complete.after-delivered 在 @t1-delivered 出库前临时调为 PT1M（截止时间在签收时算定）；签收后手动跑 trade.auto-complete。"""
    parent, order = delivered(b, "l07")
    c = b.buyers["dlv"]["client"]
    item = b.item_of(order, b.b)
    due = b.scalar(f"SELECT IFNULL(auto_complete_at,'') FROM trade_order WHERE order_no = '{b.q(order)}'")
    b.ok("签收后定下自动完成时间（签收 + 1 分钟）", bool(due), due)
    st, r = c.request("POST", "/api/buyer/v1/reviews", {"itemId": item, "rating": 5, "content": "Too early to review.", "imageKeys": []}, check=False)
    early = (st, code_of(r))
    time.sleep(65)

    def done():
        if b.trade_row(order)["status"] == "COMPLETED":
            return True
        b.admin.request("POST", "/api/admin/v1/system/jobs/trade.auto-complete/run", {"reason": "baseline L07"}, check=False)
        return None
    b.wait(done, 240, "自动完成", interval=30)
    b.ok("订单自动完成（COMPLETED）", b.trade_row(order)["status"] == "COMPLETED", b.trade_row(order)["status"])
    log = b.scalar(f"SELECT IFNULL(complete_type,'') FROM trade_order WHERE order_no = '{b.q(order)}'")
    b.ok("完成方式为自动（非买家确认）", log != "BUYER_CONFIRMED", log)
    print(f"  完成前评价：{early}")
    pend = c.get("/api/buyer/v1/reviews/pending")
    items = pend.get("items") if isinstance(pend, dict) else pend
    b.ok("待评价里有这件商品", any(str(x.get("itemId")) == str(item) for x in items or []), len(items or []))
    st, r = c.request("POST", "/api/buyer/v1/reviews", {"itemId": item, "rating": 5,
                                                        "content": "Solid cup, arrived on time and well packed. Baseline review.", "imageKeys": []}, check=False)
    b.ok("可以评价", st < 300 and bool((r or {}).get("reviewId")), f"{st} {(r or {}).get('status') or code_of(r)}")


L10_WH = {"line1": "700 SW 5th Ave", "city": "Portland", "state": "OR", "postalCode": "97204"}


@sc("BL-L10", "多仓选仓与运费", "T1")
def l10(b: Baseline):
    """第二个仓在波特兰，只放 A：旧金山收货 → 旧金山仓（最近）；波特兰收货买 A → 波特兰仓；波特兰收货买 A + B → 整单优先（只有旧金山仓两样都有）。"""
    hold_shipping(b)
    a = b.admin
    wh2 = a.post("/api/admin/v1/inventory/warehouses", {
        "code": f"BLOR{b.tag}", "name": f"Baseline Portland {b.tag}", "type": "SELF_OPERATED", "operatorType": "PLATFORM",
        **L10_WH, "timezone": "America/Los_Angeles", "cutoffTime": "14:00", "handlingDays": 1, "capabilities": [], "priority": 2})["warehouseId"]
    b.restore.append(("warehouse wh2 suspend", lambda: a.request("POST", f"/api/admin/v1/inventory/warehouses/{wh2}/status", {"status": "SUSPENDED"}, check=False)))
    no = a.post("/api/admin/v1/inventory/adjustments", {"requestId": str(uuid.uuid4()), "warehouseId": wh2, "type": "INBOUND", "supplierName": "Baseline",
                                                         "lines": [{"offerId": b.a, "quantity": "5", "unitCost": "50.00"}]})["adjustmentNo"]
    a.post(f"/api/admin/v1/inventory/adjustments/{no}/confirm")

    def sim(zip_, lines):
        r = a.post("/api/admin/v1/inventory/sourcing/simulate", {"shipToZip": zip_, "lines": [{"offerId": o, "quantity": "1"} for o in lines]})
        return {str(x.get("offerId")): str(x.get("warehouseId")) for x in r.get("allocations") or []}
    s_sf, s_or, s_both = sim("94105", [b.a]), sim("97204", [b.a]), sim("97204", [b.a, b.b])
    b.ok("模拟：旧金山收货 A → 旧金山仓", s_sf.get(str(b.a)) == str(b.wh), s_sf)
    b.ok("模拟：波特兰收货 A → 波特兰仓（最近）", s_or.get(str(b.a)) == str(wh2), s_or)
    b.ok("模拟：波特兰收货 A + B → 都从旧金山仓（整单优先、不拆单）", set(s_both.values()) == {str(b.wh)}, s_both)
    c = b.new_buyer("l10", state="OR")
    page = b.checkout({b.a: 1}, c)
    groups = [x["data"] for x in page["components"].values() if x.get("type") == "shopGroup"]
    ships = [x["data"] for x in page["components"].values() if x.get("type") == "shipping"]
    b.ok("结算页一个发货组，显示从俄勒冈发货（只露州，不露仓库城市）", len(groups) == 1 and [g.get("warehouseDisplayName") for g in groups] == ["Ships from OR"],
         [g.get("warehouseDisplayName") for g in groups])
    fr = [(s.get("freight") or {}).get("amount") for s in ships]
    b.ok("发货组给出运费（按发货仓算）", bool(fr) and all(f is not None for f in fr), fr)
    st, body = b.submit_card(page, "pm_card_visa", c)
    order = wait_paid(b, body["parentOrderNo"])
    alloc = b.scalar(f"SELECT IFNULL(MAX(warehouse_id),'') FROM delivery_order WHERE order_no = '{b.q(order)}'")
    b.ok("实际下单分配到波特兰仓", alloc == str(wh2), alloc, wh2)
    logs = a.get(f"/api/admin/v1/inventory/sourcing/logs?bizNo={body['parentOrderNo']}")
    b.ok("选仓日志可查（规则轨迹）", bool(logs) and "NEAREST" in json.dumps(logs), json.dumps(logs)[:80])
    page2 = b.checkout({b.a: 1, b.b: 1}, c)
    g2 = [x["data"] for x in page2["components"].values() if x.get("type") == "shopGroup"]
    b.ok("A + B 一个发货组、从旧金山仓发", len(g2) == 1 and "Portland" not in json.dumps(g2), [g.get("warehouseDisplayName") for g in g2])
    b.clear_cart(c)


# ====================================================================== F：赔付

@sc("BL-F08", "赔付审批与打款登记", "T1")
def f08(b: Baseline):
    """客服提 $30 人工打款赔付（GOODWILL / PLATFORM，≤ $200 为二级，一人审批）→ 客服自己不能审 → 财务审批 → 财务登记凭证号 → PAID；工单时间线有三条。"""
    c = b.buyers.get("dlv", {}).get("client") or b.new_buyer("f08")
    uid = user_id(c)
    case = c.post("/api/buyer/v1/cs/cases", {"requestId": f"bl-{b.tag}-f08", "subType": "OTHER", "subject": "Item arrived late",
                                             "content": "Baseline F08: my package arrived late."})["caseNo"]
    cs = staff(b, 4, "cs")
    fin = staff(b, 5, "fin")
    no = cs.post("/api/admin/v1/cs/compensations", {"requestId": f"bl-{b.tag}-f08", "caseNo": case, "userId": uid, "type": "GOODWILL",
                                                    "bearer": "PLATFORM", "amount": money("30.00"), "payoutMethod": "MANUAL_PAYOUT",
                                                    "reason": "Baseline F08 late delivery"})["no"]
    det = b.admin.get(f"/api/admin/v1/cs/compensations/{no}")
    b.ok("客服发起 $30 赔付：待审批（二级）", det.get("status") == "PENDING_APPROVAL" and str(det.get("approvalLevel")) == "2",
         f"{det.get('status')} L{det.get('approvalLevel')}")
    st, r = cs.request("POST", f"/api/admin/v1/cs/compensations/{no}/approve", {"approved": True, "comment": "self"}, check=False)
    b.ok("客服不能审批（403）", st == 403, f"{st} {code_of(r)}", 403)
    st, r = fin.request("POST", f"/api/admin/v1/cs/compensations/{no}/payout", {"payoutRef": "VCH-EARLY"}, check=False)
    b.ok("未审批不能登记打款（409 CS_COMPENSATION_STATE）", st == 409, f"{st} {code_of(r)}", 409)
    fin.post(f"/api/admin/v1/cs/compensations/{no}/approve", {"approved": True, "comment": "baseline approve"})
    b.ok("财务审批后 APPROVED", b.admin.get(f"/api/admin/v1/cs/compensations/{no}").get("status") == "APPROVED", "")
    ref = f"VCH-BL-{b.tag}"
    fin.post(f"/api/admin/v1/cs/compensations/{no}/payout", {"payoutRef": ref})
    det = b.admin.get(f"/api/admin/v1/cs/compensations/{no}")
    b.ok("登记凭证号后 PAID", det.get("status") == "PAID" and det.get("payoutRef") == ref and det.get("paidAt"), f"{det.get('status')} {det.get('payoutRef')}")
    tl = [x for x in cs.get(f"/api/admin/v1/cs/cases/{case}").get("timeline") or [] if x.get("eventType") == "COMPENSATION"]
    b.ok("工单时间线有发起、审批、打款三条", len(tl) >= 3, [str(x.get("content"))[:30] for x in tl])
    # 买家端设计 #24“我的服务单 → 我的赔付”：买家能看到自己的赔付；内部审批意见不外露
    bv = json.dumps(c.get(f"/api/buyer/v1/cs/cases/{case}"))
    b.ok("买家在服务单里看到这笔赔付", no in bv, "有" if no in bv else "无")
    b.ok("财务审批意见不对买家展示", "baseline approve" not in bv, "")


# ====================================================================== C：强制退款

@sc("BL-C05", "强制退款与双人复核", "T1")
def c05(b: Baseline):
    """aftersale.force-refund-review-threshold（缺省 500）临时调为 40：本单强制退款累计不超过阈值直接退，超过进复核；
    复核人须有 aftersale:force_refund 且不是发起人；普通客服不能强制退款。"""
    hold_shipping(b)
    b.config_set("aftersale.force-refund-review-threshold", "40.00", "baseline C05")
    time.sleep(31)
    c = b.new_buyer("c05")
    parent, order = b.paid_order({b.a: 1, b.b: 1}, "pm_card_visa", c)
    det = b.admin.get(f"/api/admin/v1/orders/{order}")
    lines = {x["offerId"]: x for x in det["lines"]}
    sup1, sup2, cs = staff(b, 7, "sup1"), staff(b, 7, "sup2"), staff(b, 4, "cs")

    def force(s, offer, key):
        return s.request("POST", "/api/admin/v1/aftersales/on-behalf", {
            "orderNo": order, "type": "REFUND_ONLY_UNSHIPPED", "items": [{"itemId": lines[str(offer)]["itemId"], "quantity": "1"}],
            "reasonCode": "OUT_OF_STOCK", "description": f"baseline C05 {key}", "force": True}, check=False)
    st, r = force(cs, b.b, "cs")
    b.ok("普通客服强制退款被拒（403）", st == 403, f"{st} {code_of(r)}", 403)
    st, r = force(sup1, b.b, "small")
    b.ok(f"阈值以下（B 行实付 {lines[str(b.b)]['payAmount']['amount']}）直接退（AUTO_APPROVED）", st < 300 and r.get("reviewStatus") == "AUTO_APPROVED" and r.get("aftersaleNo"),
         f"{st} {r.get('reviewStatus')} {r.get('aftersaleNo')}")
    st, r = force(sup1, b.a, "big")
    rno = (r or {}).get("reviewNo")
    b.ok("累计超过阈值进复核（PENDING、未退款）", st < 300 and r.get("reviewStatus") == "PENDING" and not r.get("aftersaleNo"), f"{st} {r.get('reviewStatus')} {rno}")
    if not rno:
        return
    st, e = sup1.request("POST", f"/api/admin/v1/aftersales/force-refund-reviews/{rno}/review", {"approved": True, "remark": "self"}, check=False)
    b.ok("发起人不能自己复核（403 AFTERSALE_SELF_REVIEW）", st == 403 and code_of(e) == "AFTERSALE_SELF_REVIEW", f"{st} {code_of(e)}")
    q = sup2.get("/api/admin/v1/aftersales/force-refund-reviews?status=PENDING")
    items = q.get("items") if isinstance(q, dict) else q
    b.ok("另一位主管在复核队列里看到（reviewable）", any(x.get("reviewNo") == rno and x.get("reviewable") for x in items or []), "")
    st, r = sup2.request("POST", f"/api/admin/v1/aftersales/force-refund-reviews/{rno}/review", {"approved": True, "remark": "baseline approve"}, check=False)
    b.ok("另一人复核通过", st < 300, f"{st} {code_of(r)}")
    b.wait(lambda: sum((x[2] for x in b.refunds_of(parent) if x[1] == "SUCCEEDED"), Decimal("0")) == b.pay_row(parent)["paid"], 240, "两笔退款到账", interval=5)
    b.ok("两行都已退款（合计 = 实收）", sum((x[2] for x in b.refunds_of(parent) if x[1] == "SUCCEEDED"), Decimal("0")) == b.pay_row(parent)["paid"],
         [(x[1], str(x[2])) for x in b.refunds_of(parent)])


# ====================================================================== G：运营（上下架、改价护栏、发品审核、营销）

def g_offer(b: Baseline) -> str:
    """G03–G05 共用：无库存的测试商品 G（$15）。"""
    if "g_offer" not in b.ctx:
        b.ctx["g_offer"] = b.offer(b.leaf, b.brand, "G", f"Baseline Ops G {b.tag}", 1, "15.00")
        b.offers.append(b.ctx["g_offer"])
    return b.ctx["g_offer"]


@sc("BL-G03", "上下架与批量", "T1")
def g03(b: Baseline):
    ops = staff(b, 2, "ops1")
    g = g_offer(b)
    st, r = zh(ops, "POST", "/api/admin/v1/offers/off-shelf", {"offerIds": [str(b.z)], "reason": "baseline G03"})
    b.ok("单个下架成功", st == 200 and str(b.z) in [str(x) for x in r.get("succeeded") or []], f"{st} {r}")
    b.wait(lambda: b.admin.get(f"/api/admin/v1/offers/{b.z}")["status"] != "ON_SHELF", 60, "Z 已下架")
    st, r = zh(ops, "POST", "/api/admin/v1/offers/on-shelf", {"offerIds": [str(b.z), str(g)]})
    failed = r.get("failed") or {}
    b.ok("批量上架：Z 成功、无库存的 G 失败", str(b.z) in [str(x) for x in r.get("succeeded") or []] and str(g) in failed, f"{st} {r}")
    b.ok("失败原因为中文（无可售库存）", bool(re.search(r"[一-鿿]", str(failed.get(str(g), "")))), failed.get(str(g)))
    b.wait(lambda: b.admin.get(f"/api/admin/v1/offers/{b.z}")["status"] == "ON_SHELF", 90, "Z 重新上架")
    st, r = zh(ops, "POST", "/api/admin/v1/offers/off-shelf", {"offerIds": [str(b.z), str(g)], "reason": "baseline G03 batch"})
    failed = r.get("failed") or {}
    b.ok("批量下架：逐条结果（Z 成功、未上架的 G 失败）", str(b.z) in [str(x) for x in r.get("succeeded") or []] and str(g) in failed, f"{st} {r}")
    b.ok("下架失败原因为中文（当前状态不允许）", bool(re.search(r"[一-鿿]", str(failed.get(str(g), "")))), failed.get(str(g)))
    zh(ops, "POST", "/api/admin/v1/offers/on-shelf", {"offerIds": [str(b.z)]})
    b.wait(lambda: b.admin.get(f"/api/admin/v1/offers/{b.z}")["status"] == "ON_SHELF", 90, "Z 恢复上架")


@sc("BL-G04", "改价护栏", "T1")
def g04(b: Baseline):
    """全局护栏缺省 requireApproval = false（上线前配置，5-#776），本场景临时打开：G 设成本 $12，再从 $15 改到 $9（降 40%、低于成本）→ 待审批。"""
    a = b.admin
    g = g_offer(b)
    rails = a.get("/api/admin/v1/prices/guardrails")
    glob = next((x for x in (rails.get("items") if isinstance(rails, dict) else rails) or [] if x.get("scope") == "GLOBAL"), None)
    if not glob:
        raise DemoError(f"no GLOBAL guardrail: {json.dumps(rails)[:200]}")
    keep = {k: glob.get(k) for k in ("scope", "scopeId", "minPrice", "maxPrice", "maxDropPct", "maxRisePct", "minMarginPct", "requireApproval")}
    keep["scopeId"] = str(keep.get("scopeId") or "0")
    a.put("/api/admin/v1/prices/guardrails", {**keep, "requireApproval": True})
    b.restore.append(("guardrail", lambda: a.put("/api/admin/v1/prices/guardrails", keep)))
    ops1, ops2 = staff(b, 2, "ops1"), staff(b, 2, "ops2")
    ops1.post("/api/admin/v1/prices/changes", {"requestId": str(uuid.uuid4()), "reason": "baseline cost",
                                               "items": [{"offerId": g, "type": "COST", "amount": money("12.00")}]})
    r = ops1.post("/api/admin/v1/prices/changes", {"requestId": str(uuid.uuid4()), "reason": "baseline G04 drop",
                                                   "items": [{"offerId": g, "type": "REGULAR", "amount": money("9.00")}]})
    it = (r.get("items") or [{}])[0]
    hits = [h if isinstance(h, str) else h.get("code") for h in it.get("hits") or []]
    b.ok("降价 > 30% 且低于成本：待审批", it.get("status") == "PENDING_APPROVAL", f"{it.get('status')} {hits}")
    b.ok("命中 DROP_OVER_LIMIT 与 BELOW_COST", "DROP_OVER_LIMIT" in hits and "BELOW_COST" in hits, hits)
    cid = it.get("changeRequestId")
    price = lambda: json.dumps(a.get(f"/api/admin/v1/prices/offers/{g}"))
    b.ok("审批前售价不变（仍 $15）", '"9.00"' not in price(), "")
    st, e = zh(ops1, "POST", f"/api/admin/v1/prices/approvals/{cid}", {"approve": True, "reason": "self"})
    b.ok("本人不能审批（403 PRICE_SELF_APPROVAL）", st == 403 and code_of(e) == "PRICE_SELF_APPROVAL", f"{st} {code_of(e)} {e.get('message', '')[:30]}")
    st, e = ops2.request("POST", f"/api/admin/v1/prices/approvals/{cid}", {"approve": True, "reason": "baseline approve"}, check=False)
    b.ok("另一人审批通过", st < 300, f"{st} {code_of(e)}")
    b.wait(lambda: '"9.00"' in price(), 30, "新价生效")
    b.ok("审批后新价 $9 生效", '"9.00"' in price(), "")


@sc("BL-G05", "发品审核须另一人", "T1")
def g05(b: Baseline):
    b.config_set("product.review.require-different-reviewer", "true", "baseline G05")
    time.sleep(31)
    g = g_offer(b)
    pid = b.admin.get(f"/api/admin/v1/offers/{g}").get("productId")
    ops1, ops2 = staff(b, 2, "ops1"), staff(b, 2, "ops2")
    sid = ops1.post("/api/admin/v1/product-library/edit-suggestions", {"requestId": str(uuid.uuid4()), "productId": str(pid),
                                                                        "fields": {"title": f"Baseline Ops G {b.tag} v2"}})["id"]
    q = ops2.get("/api/admin/v1/product-reviews/submissions?status=PENDING")
    b.ok("提交进入待审核", str(sid) in json.dumps(q), sid)
    st, e = zh(ops1, "POST", f"/api/admin/v1/product-reviews/submissions/{sid}/review", {"approve": True, "note": "self"})
    b.ok("开关打开后本人审核被拒（403 PRODUCT_SELF_REVIEW，中文提示）", st == 403 and code_of(e) == "PRODUCT_SELF_REVIEW" and re.search(r"[一-鿿]", e.get("message", "")),
         f"{st} {code_of(e)} {e.get('message', '')[:30]}")
    r = ops2.post(f"/api/admin/v1/product-reviews/submissions/{sid}/review", {"approve": True, "note": "baseline approve"})
    b.ok("另一人审核通过", r.get("status") in ("APPROVED", "MERGED", "APPLIED"), r.get("status"))


def upload_csv(b: Baseline, c: Client, text: str) -> str:
    data = text.encode()
    up = c.post("/api/admin/v1/promotion/issues/uploads", {"contentLength": len(data)})
    req = urllib.request.Request(up["uploadUrl"], data=data, method="PUT", headers=up.get("headers") or {"Content-Type": "text/csv"})
    with urllib.request.urlopen(req, timeout=30) as r:
        if r.status >= 300:
            raise DemoError(f"上传 CSV 失败 {r.status}")
    return up["fileKey"]


@sc("BL-G06", "营销活动与券", "T1")
def g06(b: Baseline):
    """满减活动；券模板（ISSUE）；CSV 批量发券：重复行去重后发；坏行（非数字买家 ID）提示行号、整批不建。"""
    ops = staff(b, 2, "ops1")
    promo = ops.post("/api/admin/v1/promotion/promotions", {
        "type": "ORDER_THRESHOLD", "name": f"BL G06 spend 60 save 6 {b.tag}", "scope": {"offerIds": [b.c]},
        "tiers": [{"threshold": money("60.00"), "discount": money("6.00")}], "startAt": iso(-60), "budget": money("300.00")})["id"]
    ops.post(f"/api/admin/v1/promotion/promotions/{promo}/status", {"status": "ACTIVE"})
    b.restore.append((f"promotion {promo}", lambda: b.admin.request("POST", f"/api/admin/v1/promotion/promotions/{promo}/status", {"status": "ENDED"}, check=False)))
    tpl = coupon_template(b, "BL G06 $4", "4.00", [b.c], distribution="ISSUE")
    targets = [k for k in ("dlv", "k07", "k08", "c05", "p04") if k in b.buyers][:2]
    if len(targets) < 2:
        targets += [k for k in b.buyers if k not in targets][: 2 - len(targets)]
    if len(targets) < 2:
        raise Skip("本轮买家不足 2 个")
    uids = [user_id(b.buyers[k]["client"]) for k in targets]
    s = b.summary(b.checkout({b.c: 1}, b.buyers[targets[0]]["client"]))
    b.ok("满 $60 减 $6 生效（C $90）", s["orderPromo"] == Decimal("6.00"), s["orderPromo"], "6.00")
    b.clear_cart(b.buyers[targets[0]]["client"])
    bad_batch = f"BLB{b.tag}"
    key = upload_csv(b, ops, f"buyer_id\n{uids[0]}\nnot-a-buyer\n{uids[1]}\n")
    st, e = zh(ops, "POST", "/api/admin/v1/promotion/issues", {"batchNo": bad_batch, "templateId": tpl, "fileKey": key})
    b.ok("坏行：400 PROMO_RULE_INVALID，提示第 3 行", st == 400 and code_of(e) == "PROMO_RULE_INVALID" and "3" in e.get("message", ""),
         f"{st} {code_of(e)} {e.get('message', '')[:40]}")
    st, _ = ops.request("GET", f"/api/admin/v1/promotion/issues/{bad_batch}", check=False)
    b.ok("坏行时整批不建（查不到批次）", st == 404, st, 404)
    batch = f"BLG{b.tag}"
    key = upload_csv(b, ops, f"buyer_id\n{uids[0]}\n{uids[1]}\n{uids[0]}\n\n{uids[1]}\n")
    r = ops.post("/api/admin/v1/promotion/issues", {"batchNo": batch, "templateId": tpl, "fileKey": key})
    b.ok("重复行去重：计划 2 人", str(r.get("planned")) == "2", r)
    done = b.wait(lambda: (lambda x: x if x.get("status") in ("DONE", "COMPLETED", "FINISHED", "PARTIAL") else None)(ops.get(f"/api/admin/v1/promotion/issues/{batch}")),
                  120, "发券完成", interval=3)
    b.ok("发出 2 张", str(done.get("issued")) == "2", done)
    for k in targets:
        w = b.buyers[k]["client"].get("/api/buyer/v1/coupons?tab=AVAILABLE")
        n = sum(1 for x in (w.get("items") if isinstance(w, dict) else w) or [] if str(x.get("templateId")) == str(tpl))
        b.ok(f"买家 {k} 券包里有 1 张（不因重复行多发）", n == 1, n, 1)


# ====================================================================== C：联系表单、安抚券、封禁

@sc("BL-C02", "游客联系表单", "T1")
def c02(b: Baseline):
    p = b.buyer_probe()
    email = f"bl.c02.{b.tag.lower()}@example.test"
    b.mail_to.append(email)
    secret = f"BL-SECRET-{b.tag}"
    res = []
    for i in range(4):
        res.append(p.request("POST", "/api/buyer/v1/cs/contact", {"requestId": f"bl-{b.tag}-c02-{i}", "email": email, "name": "Baseline Guest",
                                                                   "topic": "CONTACT", "subject": f"Question {i}", "content": f"{secret} body {i}"}, check=False))
    ok3 = [x for x in res[:3] if x[0] < 300 and x[1].get("caseNo")]
    b.ok("前 3 次受理（游客、免登录）", len(ok3) == 3, [f"{x[0]} {code_of(x[1]) or x[1].get('caseNo')}" for x in res[:3]])
    st, r = res[3]
    b.ok("第 4 次限频 429 COMMON_RATE_LIMITED，带 retryAfterSeconds", st == 429 and code_of(r) == "COMMON_RATE_LIMITED"
         and (r.get("details") or {}).get("retryAfterSeconds"), f"{st} {code_of(r)} {(r or {}).get('details')}")
    case = ok3[0][1]["caseNo"] if ok3 else None
    if not case:
        return
    got = b.wait(lambda: mails(b, email) or None, 90, "回执邮件", interval=3)
    texts = [mail_text(b, m["ID"]) for m in got]
    b.ok("收到回执（含工单号）", any(case in t or case in m.get("Subject", "") for t, m in zip(texts, got)), [m.get("Subject") for m in got][:2])
    b.ok("回执不含留言正文", not any(secret in t for t in texts), "不含")
    cs = staff(b, 4, "cs")
    st, e = cs.request("POST", f"/api/admin/v1/cs/cases/{case}/contact/reveal", {"reason": ""}, check=False)
    b.ok("查看联系方式不填理由被拒（400）", st == 400, f"{st} {code_of(e)}", 400)
    det = cs.get(f"/api/admin/v1/cs/cases/{case}")
    b.ok("工单详情里邮箱是掩码", email not in json.dumps(det), "掩码")
    r = cs.post(f"/api/admin/v1/cs/cases/{case}/contact/reveal", {"reason": "Baseline C02 need to reply by email"})
    b.ok("填理由后看到联系方式", r.get("email") == email, "看到")
    au = b.admin.get(f"/api/admin/v1/system/audit-logs?action=cs:contact:view&targetId={case}")
    items = au.get("items") if isinstance(au, dict) else au
    b.ok("记审计 cs:contact:view", any(x.get("targetId") == case for x in items or []), len(items or []))


@sc("BL-C03", "安抚券", "T1")
def c03(b: Baseline):
    key = next((k for k in ("dlv", "k08", "c05") if k in b.buyers), None)
    c = b.buyers[key]["client"] if key else b.new_buyer("c03")
    uid = user_id(c)
    b.ctx["n02_unread0"] = c.get("/api/buyer/v1/inbox/unread-count").get("unread")
    cs = staff(b, 4, "cs")
    no = cs.post("/api/admin/v1/cs/compensations", {"requestId": f"bl-{b.tag}-c03", "userId": uid, "type": "GOODWILL", "bearer": "PLATFORM",
                                                    "amount": money("5.00"), "payoutMethod": "COUPON", "reason": "Baseline C03 goodwill"})["no"]
    det = b.wait(lambda: (lambda x: x if x.get("couponId") else None)(b.admin.get(f"/api/admin/v1/cs/compensations/{no}")), 60, "券已发", interval=2)
    b.ok("$5 安抚券自动通过（一级）并发券", det.get("status") in ("APPROVED", "ISSUED", "COMPLETED", "PAID") and det.get("couponId"), f"{det.get('status')} {det.get('couponId')}")
    w = c.get("/api/buyer/v1/coupons?tab=AVAILABLE")
    mine = [x for x in (w.get("items") if isinstance(w, dict) else w) or [] if str(x.get("couponId")) == str(det.get("couponId"))]
    b.ok("券进入买家券包（$5、COMPENSATION）", bool(mine) and d(mine[0]["faceValue"]["amount"]) == Decimal("5.00") and mine[0].get("purpose") == "COMPENSATION",
         mine[0] if mine else "无")
    b.ctx["n02_buyer"] = key or "c03"


@sc("BL-C04", "买家封禁与解封", "T1")
def c04(b: Baseline):
    sup = staff(b, 7, "sup1")
    key = next((k for k in ("p04", "k08", "c05") if k in b.buyers), None)
    c = b.buyers[key]["client"] if key else b.new_buyer("c04")
    email = b.buyers[key or "c04"]["email"]
    uid = user_id(c)
    st, e = sup.request("POST", f"/api/admin/v1/buyers/{uid}/ban", {"reason": ""}, check=False)
    b.ok("不填原因被拒（400 USER_BAN_REASON_REQUIRED）", st == 400 and code_of(e) == "USER_BAN_REASON_REQUIRED", f"{st} {code_of(e)}")
    r = sup.post(f"/api/admin/v1/buyers/{uid}/ban", {"reason": "Baseline C04 suspected abuse", "requestId": f"bl-{b.tag}-ban"})
    b.restore.append(("unban", lambda: sup.request("POST", f"/api/admin/v1/buyers/{uid}/unban", {"reason": "baseline restore", "requestId": f"bl-{b.tag}-unban2"}, check=False)))
    b.ok("封禁成功（BANNED）", r.get("status") == "BANNED", r.get("status"))
    st, _ = c.request("GET", "/api/buyer/v1/auth/session", check=False)
    b.ok("买家会话立即 401", st == 401, st, 401)
    p = b.buyer_probe()
    st, e = p.request("POST", "/api/buyer/v1/auth/otp/send", {"email": email}, check=False)
    if st < 300:
        code = b.wait(lambda: b.otp_code(email), 60, "验证码")
        st, e = p.request("POST", "/api/buyer/v1/auth/otp/verify", {"challengeId": e["challengeId"], "email": email, "code": code}, check=False)
    b.ok("封禁期间不能登录（403 AUTH_ACCOUNT_UNAVAILABLE）", st == 403 and code_of(e) == "AUTH_ACCOUNT_UNAVAILABLE", f"{st} {code_of(e)}")
    r = sup.post(f"/api/admin/v1/buyers/{uid}/unban", {"reason": "Baseline C04 cleared", "requestId": f"bl-{b.tag}-unban"})
    b.ok("解封（NORMAL）", r.get("status") == "NORMAL", r.get("status"))
    hist = json.dumps(b.admin.get(f"/api/admin/v1/buyers/{uid}"))
    b.ok("操作记录有封禁与原因", "user:buyer:ban" in hist and "suspected abuse" in hist, "")
    time.sleep(61)
    c2 = b.buyer_probe()
    sent = c2.post("/api/buyer/v1/auth/otp/send", {"email": email})
    old = b.otp_code(email)
    code = b.wait(lambda: b.otp_code(email), 60, "验证码")
    st, r = c2.request("POST", "/api/buyer/v1/auth/otp/verify", {"challengeId": sent["challengeId"], "email": email, "code": code}, check=False)
    b.ok("解封后能登录", st < 300 and r.get("userId"), f"{st} {code_of(r)}")
    if st < 300:
        b.buyers[key or "c04"]["client"] = c2


# ====================================================================== S / N：安全基线、站内信

@sc("BL-S04", "CSRF、限频、安全头", "T1")
def s04(b: Baseline):
    p = b.buyer_probe()
    p.get("/api/buyer/v1/cart")  # 拿到 XSRF-TOKEN Cookie
    req = urllib.request.Request(p.base + "/api/buyer/v1/cart/items", data=json.dumps({"offerId": str(b.a), "quantity": "1"}).encode(), method="POST",
                                 headers={"Content-Type": "application/json", "User-Agent": demo3.UA})
    try:
        with p.opener.open(req, timeout=30) as r:
            st, body = r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        st, body = e.code, json.loads(e.read() or b"{}")
    b.ok("不带 X-XSRF-TOKEN 的写请求 403 COMMON_FORBIDDEN", st == 403 and code_of(body) == "COMMON_FORBIDDEN", f"{st} {code_of(body)}")
    st, r = p.request("POST", "/api/buyer/v1/cart/items", {"offerId": str(b.a), "quantity": "1"}, check=False)
    b.ok("带 X-XSRF-TOKEN 的同一请求通过", st < 300, st)
    rate = b.ctx.get("a02_rate")
    b.ok("发码限频 429 带 retryAfterSeconds（见 BL-A02）", bool(rate) and rate[0] == 429 and rate[1], rate or "A02 未跑")
    st, _, h = raw(p, "GET", "/api/buyer/v1/site/settings")
    hl = {k.lower(): v for k, v in h.items()}
    want = {"x-content-type-options": "nosniff", "x-frame-options": "DENY", "content-security-policy": "frame-ancestors", "referrer-policy": "no-referrer"}
    miss = [k for k, v in want.items() if v.lower() not in str(hl.get(k, "")).lower()]
    b.ok("接口安全头（nosniff、DENY、CSP frame-ancestors、no-referrer）", not miss, miss or "齐全", "齐全")
    with urllib.request.urlopen(urllib.request.Request(b.buyer_url + "/", headers={"User-Agent": demo3.UA}), timeout=30) as r:
        ph = {k.lower(): v for k, v in r.headers.items()}
    b.ok("买家站页面带 CSP", "content-security-policy" in ph, (ph.get("content-security-policy") or "无")[:60])
    if b.buyer_url.startswith("https://"):
        b.ok("域名方式（https）带 HSTS", "strict-transport-security" in ph, ph.get("strict-transport-security", "无"))
    else:
        print(f"  HSTS 只由网关在域名方式（https）下发；本轮地址 {b.buyer_url} 为 http，不核对")


@sc("BL-N02", "站内信", "T1")
def n02(b: Baseline):
    key = b.ctx.get("n02_buyer") or next((k for k in ("dlv", "k08", "c05") if k in b.buyers), None)
    if not key:
        raise Skip("缺有消息的买家（先跑 BL-C03）")
    c = b.buyers[key]["client"]
    n = b.wait(lambda: (lambda x: x if x and int(x) > 0 else None)(c.get("/api/buyer/v1/inbox/unread-count").get("unread")), 60, "未读站内信", interval=3)
    lst = c.get("/api/buyer/v1/inbox?unreadOnly=true&size=50")
    unread = [x for x in lst.get("items") or [] if not x.get("read")]
    b.ok("角标未读数 = 未读列表条数", int(n) == lst.get("total", len(unread)) or int(n) == len(unread), f"角标 {n} / 列表 {lst.get('total')}")
    b.ok("有订单或赔付消息", any(x.get("category") for x in unread), sorted({x.get("category") for x in unread}))
    one = unread[0]["id"]
    c.post("/api/buyer/v1/inbox/read", {"ids": [one]})
    b.ok("单条已读后未读数减 1", int(c.get("/api/buyer/v1/inbox/unread-count").get("unread")) == int(n) - 1, "")
    r = c.post("/api/buyer/v1/inbox/read-all")
    b.ok("全部已读", int(c.get("/api/buyer/v1/inbox/unread-count").get("unread")) == 0, r)
    b.ok("列表里都标为已读", not [x for x in c.get("/api/buyer/v1/inbox?size=50").get("items") or [] if not x.get("read")], "")


# ====================================================================== G10：开放平台发品

def _png(size: int = 1000) -> bytes:
    """纯白方图（发品图片下限按 1000 px 准备），不依赖第三方库。"""
    import struct
    import zlib
    row = b"\x00" + b"\xff\xff\xff" * size
    raw_ = zlib.compress(row * size, 9)

    def chunk(t, data):
        return struct.pack(">I", len(data)) + t + data + struct.pack(">I", zlib.crc32(t + data) & 0xFFFFFFFF)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)) + chunk(b"IDAT", raw_) + chunk(b"IEND", b"")


def _gtin12(seed: str) -> str:
    body = ("08" + str(abs(hash(seed)))[:9]).ljust(11, "7")[:11]
    total = sum(int(ch) * (3 if i % 2 == 0 else 1) for i, ch in enumerate(body))
    return body + str((10 - total % 10) % 10)


def _open(b: Baseline, key: str, method: str, path: str, body=None, ctype="application/json") -> tuple[int, dict]:
    data = None if body is None else (body.encode() if isinstance(body, str) else json.dumps(body).encode())
    req = urllib.request.Request(b.buyer_url + path, data=data, method=method,
                                 headers={"Authorization": f"Bearer {key}", "Content-Type": ctype, "User-Agent": demo3.UA})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


@sc("BL-G10", "开放平台发品", "T1")
def g10(b: Baseline):
    """开发者 Agent 用 API Key 走发品协议：查类目与规范 → 上传图片 → 校验 → 提交（IN_REVIEW）→ 运营审核产品提交 → 设价入库后按 publish 自动上架 → PUBLISHED。"""
    a = b.admin
    k = a.post("/api/admin/v1/system/open-api-keys", {"name": f"BL agent {b.tag}", "scopes": ["listing:read", "listing:write", "listing:publish"]})  # publish: true 需 listing:publish 才自动上架
    key = k["plaintextKey"]
    b.restore.append(("revoke open key", lambda: a.request("POST", f"/api/admin/v1/system/open-api-keys/{k['keyId']}/revoke", None, check=False)))
    st, _ = _open(b, "bad-key", "POST", "/open/listing/v1/validate", {"markdown": "x"})
    b.ok("错误 Key 401", st == 401, st, 401)
    p = b.buyer_probe()
    cats = p.get("/open/listing/v1/categories?query=keyboard&limit=3")
    if not cats:
        raise Skip("dev 没有 Keyboards 类目（发品类目种子）")
    leaf = cats[0]["categoryId"]
    spec = p.get(f"/open/listing/v1/spec?categoryId={leaf}")
    png = _png()
    st, up = _open(b, key, "POST", "/open/listing/v1/uploads", {"contentType": "image/png", "contentLength": len(png)})
    b.ok("签发图片上传", st == 201 and up.get("uploadId"), st)
    req = urllib.request.Request(up["uploadUrl"], data=png, method="PUT", headers=up.get("headers") or {})
    with urllib.request.urlopen(req, timeout=60) as r:
        b.ok("图片 PUT 到对象存储", r.status < 300, r.status)
    ref, sku = f"BL-KB-{b.tag}", f"BL-KB-{b.tag}-BLK"
    doc = lambda rev, title: f"""---
specVersion: listing-md/v1
categorySpecEtag: "{spec['etag']}"
externalRef: {ref}
revision: {rev}
categoryId: "{leaf}"
brand: Baseline{b.tag}
modelNumber: BLKB{b.tag}
variants:
  - sellerSku: {sku}
    gtin: "{_gtin12(b.tag)}"
    variantAttrs: {{ color: Black }}
    weightLb: 2.1
    packageDimsIn: [18.0, 7.0, 2.5]
attributes:
  keyboard_layout: Tenkeyless
  connectivity: Wired
  switch_type: Mechanical
images:
  - uploadId: {up['uploadId']}
    role: MAIN
    altText: Keyboard front view
    source: OWN_PHOTO
compliance:
  batteries: {{ type: NONE }}
offer:
  itemCondition: NEW
  fulfillmentType: PHYSICAL
  deliveryModes: [PLATFORM]
publish: true
---
## Title
{title}

## Key Features
- Tenkeyless layout saves desk space
- Wired USB-C connection with detachable cable
- Mechanical switches rated for 50 million keystrokes

## Description
A compact wired mechanical keyboard used for release baseline testing.

## Specifications
| Name | Value |
| --- | --- |
| Layout | Tenkeyless |
| Connection | Wired USB-C |

## In the Box
- Keyboard
- USB-C cable

## Sources
- {up['uploadId']} (images)
"""
    bad = doc(1, "Baseline keyboard").replace("  connectivity: Wired\n", "")  # 去掉类目必填属性
    st, v = _open(b, key, "POST", "/open/listing/v1/validate", {"markdown": bad})
    print(f"  缺必填属性的校验：{st} {json.dumps(v)[:300]}")
    b.ok("校验打回并按字段定位问题", st < 300 and (v.get("issues") or []) and not v.get("passed", False),
         [(i.get("code"), (i.get("location") or {}).get("section") or (i.get("location") or {}).get("path")) for i in (v.get("issues") or [])][:3])
    good = doc(1, f"Baseline{b.tag} BLKB{b.tag} Tenkeyless Wired Mechanical Keyboard, Black")
    st, v = _open(b, key, "POST", "/open/listing/v1/validate", {"markdown": good})
    errs = [i for i in v.get("issues") or [] if i.get("severity") in ("ERROR", None)]
    b.ok("修正后校验通过", st < 300 and not errs, [(i.get("code"), i.get("message", "")[:60]) for i in errs][:3])
    st, sub = _open(b, key, "POST", "/open/listing/v1/submissions", {"markdown": good})
    no = sub.get("submissionNo")
    b.ok("提交 → IN_REVIEW（待审核）", st == 201 and sub.get("status") == "IN_REVIEW", f"{st} {sub.get('status')} {[i.get('code') for i in sub.get('issues') or []][:3]}")
    if not no:
        return
    offer = str((sub.get("offers") or [{}])[0].get("offerId"))
    b.offers.append(offer)
    psid = b.scalar(f"SELECT IFNULL(product_submission_id,'') FROM listing_submission WHERE submission_no = '{b.q(no)}'")
    b.ok("生成产品提交（进入运营审核队列）", bool(psid), psid)
    r = a.post(f"/api/admin/v1/product-reviews/submissions/{psid}/review", {"approve": True, "note": "baseline G10"})
    b.ok("运营审核通过产品提交", r.get("status") in ("APPROVED", "MERGED"), r.get("status"))
    b.wait(lambda: _open(b, key, "GET", f"/open/listing/v1/submissions/{no}")[1].get("status") in ("APPROVED", "PUBLISHED"), 60, "提交 APPROVED", interval=3)
    det = a.get(f"/api/admin/v1/offers/{offer}")
    if det.get("contentReviewStatus") not in (None, "APPROVED", "PASSED"):
        a.request("POST", f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True}, check=False)
    a.post("/api/admin/v1/prices/changes", {"requestId": str(uuid.uuid4()), "reason": "baseline G10",
                                            "items": [{"offerId": offer, "type": "REGULAR", "amount": money("49.00")}]})
    no_ = a.post("/api/admin/v1/inventory/adjustments", {"requestId": str(uuid.uuid4()), "warehouseId": b.wh, "type": "INBOUND", "supplierName": "Baseline",
                                                          "lines": [{"offerId": offer, "quantity": "3", "unitCost": "20.00"}]})["adjustmentNo"]
    a.post(f"/api/admin/v1/inventory/adjustments/{no_}/confirm")
    b.wait(lambda: a.get(f"/api/admin/v1/offers/{offer}")["status"] == "ON_SHELF", 120, "自动上架", interval=3)
    b.ok("设价入库后按 publish 自动上架", a.get(f"/api/admin/v1/offers/{offer}")["status"] == "ON_SHELF", "ON_SHELF")
    b.wait(lambda: _open(b, key, "GET", f"/open/listing/v1/submissions/{no}")[1].get("status") == "PUBLISHED", 60, "提交 PUBLISHED", interval=3)
    b.ok("Agent 查到提交状态 PUBLISHED", True)


# ====================================================================== R：补发（换同款）

def _evidence(b: Baseline, c: Client) -> list[str]:
    """申请凭证：取预签名 PUT 上传一张 PNG，返回 fileKey；对象存储不可用时返回空（申请仍可提交，按政策外转人工）。"""
    img = _png(400)
    st, up = c.request("POST", "/api/buyer/v1/aftersales/evidence-uploads", {"contentType": "image/png", "contentLength": len(img)}, check=False)
    if st >= 300 or not (up or {}).get("uploadUrl") and not (up or {}).get("url"):
        print(f"  凭证上传不可用：{st} {code_of(up)}")
        return []
    url = up.get("uploadUrl") or up.get("url")
    req = urllib.request.Request(url, data=img, method="PUT", headers={"Content-Type": "image/png"})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            ok = r.status < 300
    except (urllib.error.URLError, OSError) as e:
        print(f"  凭证 PUT 失败：{e}")
        ok = False
    return [up.get("fileKey")] if ok and up.get("fileKey") else []


def _reship_ship(b: Baseline, no: str) -> str:
    """补发发货单自动打单 → 扫码出库；返回补发包裹号。"""
    dl = b.wait(lambda: b.scalar(f"SELECT IFNULL(reship_delivery_no,'') FROM aftersale_order WHERE aftersale_no = '{b.q(no)}'") or None,
                120, "建补发发货单", interval=3)
    row = b.wait(lambda: (b.sql(f"SELECT package_no, IFNULL(tracking_no,'') FROM package WHERE biz_no = '{b.q(dl)}' AND direction = 'OUTBOUND' "
                                "AND tracking_no IS NOT NULL LIMIT 1") or [None])[0], 5 * 60, "补发包裹自动打单", interval=10)
    b.admin.post("/api/admin/v1/fulfillment/outbound/scan", {"trackingNo": row[1]})
    return row[0]


@sc("BL-R09", "换货 / 补发", "T1")
def r09(b: Baseline):
    """已签收订单两行：A 行质量问题（DEFECTIVE）申请补发 → 政策外转客服审核 → 同意（无需寄回）→ 补发中 → 补发包裹出库 → 已补发；
    B 行少件（MISSING_ITEM）申请补发 → 政策内自动同意进补发中。补发金额 0、不退款；库存按售后单号扣减（RESHIP_DEDUCT）；
    补发申请金额为 0；买家售后详情、订单详情与售后列表的站内链接都能打开（无死链，scripts/baseline/links.mjs），补发单不显示退款金额。
    设计 07-售后 §补发、“换货：一期换同款用补发”。"""
    parent, order = delivered(b, "r09")
    c = b.buyers["dlv"]["client"]
    ia, ib = b.item_of(order, b.a), b.item_of(order, b.b)
    el = c.get(f"/api/buyer/v1/aftersales/eligibility?orderNo={order}&itemId={ia}")
    b.ok("可申请类型含补发 RESHIP", "RESHIP" in (el.get("allowedTypes") or []), el.get("allowedTypes"))
    reasons = {r.get("code"): r for r in el.get("reasons") or []}
    b.ok("原因含质量问题 DEFECTIVE（须凭证）", "DEFECTIVE" in reasons, list(reasons)[:12])
    keys = _evidence(b, c)
    b.ok("凭证照片上传成功", bool(keys), keys or "对象存储不可用")
    st, r = c.request("POST", "/api/buyer/v1/aftersales", {"requestId": str(uuid.uuid4()), "orderNo": order, "type": "RESHIP",
                                                           "items": [{"itemId": ia, "quantity": "1"}], "reasonCode": "DEFECTIVE",
                                                           "description": "baseline R09: stopped working, need a replacement",
                                                           "evidenceFileKeys": keys}, check=False)
    no = (r or {}).get("aftersaleNo")
    b.ok("质量问题补发申请受理", st < 300 and bool(no), f"{st} {no or code_of(r)}")
    if not no:
        return
    b.ok("质量问题补发转客服审核（WAIT_SELLER_AUDIT）", b.as_full(no)["status"] == "WAIT_SELLER_AUDIT", b.as_full(no)["status"], "WAIT_SELLER_AUDIT")
    st, ap = b.admin.request("POST", f"/api/admin/v1/aftersales/{no}/approve", {"reshipWithReturn": False}, check=False)
    b.ok("客服同意补发（无需寄回）", st < 300, f"{st} {code_of(ap)}")
    b.ok("进入补发中 RESHIPPING", b.as_full(no)["status"] in ("RESHIPPING", "RESHIPPED"), b.as_full(no)["status"], "RESHIPPING")
    pkg = _reship_ship(b, no)
    b.wait(lambda: b.as_full(no)["status"] == "RESHIPPED", 120, "已补发", interval=3)
    b.ok("补发包裹出库后售后单 RESHIPPED", b.as_full(no)["status"] == "RESHIPPED", b.as_full(no)["status"], "RESHIPPED")
    ded = b.scalar("SELECT COUNT(*) FROM stock_log WHERE biz_no = '" + b.q(no) + "' AND biz_type = 'RESHIP_DEDUCT'")
    b.ok("库存按售后单号扣减（RESHIP_DEDUCT）", ded not in (None, "0"), ded)
    b.ok("补发不退款", b.as_full(no)["refundTotal"] == Decimal("0") and not b.refunds_of(parent), b.as_full(no)["refundTotal"], "0")
    mine = c.get(f"/api/buyer/v1/aftersales/{no}")
    status = (mine.get("summary") or {}).get("status") or mine.get("status")
    b.ok("买家看到已补发", status == "RESHIPPED", status, "RESHIPPED")
    b.ctx["r09"] = {"order": order, "aftersale": no, "package": pkg}

    st, r = c.request("POST", "/api/buyer/v1/aftersales", {"requestId": str(uuid.uuid4()), "orderNo": order, "type": "RESHIP",
                                                           "items": [{"itemId": ib, "quantity": "1"}], "reasonCode": "MISSING_ITEM",
                                                           "description": "baseline R09: item missing from the box", "evidenceFileKeys": _evidence(b, c)},
                      check=False)
    no2 = (r or {}).get("aftersaleNo")
    b.ok("少件补发申请受理", st < 300 and bool(no2), f"{st} {no2 or code_of(r)}")
    if no2:
        s2 = b.as_full(no2)["status"]
        b.ok("少件补发政策内自动同意（RESHIPPING）", s2 in ("RESHIPPING", "RESHIPPED"), f"{s2}/{b.as_full(no2)['subNode']}", "RESHIPPING")
        b.ctx["r09"]["aftersale2"] = no2
        if s2 == "RESHIPPING":
            _reship_ship(b, no2)
            b.wait(lambda: b.as_full(no2)["status"] == "RESHIPPED", 120, "少件已补发", interval=3)
            b.ok("少件补发出库后 RESHIPPED", b.as_full(no2)["status"] == "RESHIPPED", b.as_full(no2)["status"], "RESHIPPED")
    amt = b.scalar(f"SELECT apply_amount FROM aftersale_order WHERE aftersale_no = '{b.q(no)}'")
    b.ok("补发申请金额为 0（07-售后：补发金额为 0）", d(amt) == Decimal("0"), amt, "0")

    # 买家站页面：售后详情、订单详情、售后列表上的站内链接逐个打开；补发单不显示退款金额与退款去向（iteration-5 #870）
    pages = [f"/returns/{x}" for x in (no, no2) if x] + [f"/orders/{order}", "/returns"]
    env = {**os.environ, "BL_BASE": b.buyer_url, "BL_MAILPIT": b.mailpit, "BL_EMAIL": b.buyers["dlv"]["email"],
           "BL_PAGES": ",".join(pages), "BL_DUMP": "1"}
    out = subprocess.run(["node", str(demo3.REPO / "scripts" / "baseline" / "links.mjs")], capture_output=True, text=True,
                         timeout=600, check=False, env=env)
    lines = (out.stdout + out.stderr).strip().splitlines()
    print("  " + "\n  ".join(l for l in lines if not l.startswith("  ok"))[-3000:])
    b.ok("售后详情、订单详情与售后列表的站内链接都能打开（无死链）", out.returncode == 0, lines[-1] if lines else out.returncode, "死链 0")
    detail = next((l for l in lines if "Replacement" in l and "History" in l), "")
    b.ok("补发详情不显示退款金额与退款去向", bool(detail) and "Refund to" not in detail and " Refund |" not in detail, detail[:160] or "未取到正文")


# ====================================================================== 编排

T1B_ORDER = [
    "@t1-delivered", "BL-O06", "BL-L06", "BL-P04", "BL-K07", "BL-K08", "BL-K09", "BL-C05", "BL-F08", "BL-C03", "BL-N02",
    "BL-G03", "BL-G04", "BL-G05", "BL-G06", "BL-G10", "BL-C02", "BL-L10", "BL-A02", "BL-S04", "BL-C04", "BL-R06", "BL-R09", "BL-L07", "BL-P11",
]

# --only 时补的前置（除 need_for 的 G01、A03 外）
T1B_NEEDS = {
    "BL-O06": ["@t1-delivered"], "BL-L06": ["@t1-delivered"], "BL-R06": ["@t1-delivered"], "BL-R09": ["@t1-delivered"], "BL-L07": ["@t1-delivered"],
    "BL-N02": ["BL-C03"], "BL-S04": ["BL-A02"],
}
