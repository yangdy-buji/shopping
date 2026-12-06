"""发布基线 T1 里原先“人工”的场景，改为脚本（编号与 docs/uat/baseline/scenarios.md 一致）。

每个场景自己造买家与订单（不依赖 T0 的执行顺序），只要求先跑 BL-G01 准备商品。
未发货的测试订单记进 b.orders，收尾时统一取消。
"""

from __future__ import annotations

import json
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime
from decimal import Decimal
from zoneinfo import ZoneInfo

from bl_core import Baseline, Client, DemoError, Skip, d, demo3
from bl_scenarios import money, sc


def raw(c: Client, method: str, path: str, headers: dict | None = None, body=None) -> tuple[int, str, dict]:
    """带自定义请求头、返回原文（CSV、语言协商用）；Client.request 不支持这两样。"""
    h = {"Content-Type": "application/json", "User-Agent": demo3.UA, **(headers or {})}
    if method != "GET":
        h["X-XSRF-TOKEN"] = c.xsrf()
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(c.base + path, data=data, method=method, headers=h)
    try:
        with c.opener.open(req, timeout=30) as r:
            return r.status, r.read().decode(), dict(r.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(), dict(e.headers)


def code_of(body) -> str:
    return (body or {}).get("code", "") if isinstance(body, dict) else ""


def mails(b: Baseline, email: str) -> list[dict]:
    q = urllib.parse.quote(f'to:"{email}"')
    with urllib.request.urlopen(f"{b.mailpit}/api/v1/search?query={q}&limit=50", timeout=10) as r:
        return json.loads(r.read().decode()).get("messages") or []


def mail_text(b: Baseline, msg_id: str) -> str:
    with urllib.request.urlopen(f"{b.mailpit}/api/v1/message/{msg_id}", timeout=10) as r:
        m = json.loads(r.read().decode())
    return (m.get("Text") or "") + "\n" + (m.get("HTML") or "")


def newest_code(b: Baseline, email: str, after_ids: set[str]) -> str | None:
    """取 after_ids 之后到达的第一封带 6 位验证码的邮件（Mailpit 按时间倒序）。"""
    for m in mails(b, email):
        if m["ID"] in after_ids:
            continue
        hit = re.search(r"\b(\d{6})\b", m.get("Subject", "")) or re.search(r"\b(\d{6})\b", mail_text(b, m["ID"]))
        if hit:
            return hit.group(1)
    return None


def ids(b: Baseline, email: str) -> set[str]:
    return {m["ID"] for m in mails(b, email)}


def card_submit(b: Baseline, page: dict, method: dict, c: Client) -> tuple[int, dict]:
    s = page["components"]["summary"]["data"]
    st, body = c.request("POST", f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit", {
        "expectVersion": page["version"], "submitToken": page["components"]["submitBar"]["data"]["submitToken"],
        "expectedPayAmount": s["payAmount"], "paymentMethod": method}, check=False)
    return st, body or {}


def wait_paid(b: Baseline, parent: str) -> str:
    b.wait(lambda: (b.pay_row(parent) or {}).get("status") == "PAID", 120, f"{parent} 已支付（webhook）", interval=2)
    order = b.orders_of(parent)[0]
    b.wait(lambda: b.trade_row(order)["status"] == "WAIT_SHIP", 60, "待发货")
    b.orders.append(order)
    return order


def hold_shipping(b: Baseline):
    """场景要在“待发货、未打单”时操作：冷静期调长，收尾恢复。"""
    b.set_cooling(120)


# ====================================================================== A：账号

@sc("BL-A04", "改资料、改邮箱", "T1")
def a04(b: Baseline):
    c = b.new_buyer("a04", address=False)
    old = b.buyers["a04"]["email"]
    st, body = c.request("PUT", "/api/buyer/v1/account/profile", {"nickname": "  Baseline   Renamed  "}, check=False)
    b.ok("改昵称成功（多余空格合并）", st == 200 and (body or {}).get("nickname") == "Baseline Renamed", f"{st} {(body or {}).get('nickname')}")
    b.ok("再读资料是新昵称（页头取同一接口）", c.get("/api/buyer/v1/account/profile").get("nickname") == "Baseline Renamed")
    st, body = c.request("PUT", "/api/buyer/v1/account/profile", {"nickname": "x" * 51}, check=False)
    b.ok("超长昵称被拒 USER_PROFILE_INVALID", st == 400 and code_of(body) == "USER_PROFILE_INVALID", f"{st} {code_of(body)}")

    new = f"bl.a04new.{b.tag.lower()}@example.test"
    seen_old = ids(b, old)
    start = c.post("/api/buyer/v1/auth/email-change/start")
    code1 = b.wait(lambda: newest_code(b, old, seen_old), 60, "旧邮箱验证码")
    st, body = c.request("POST", "/api/buyer/v1/auth/email-change/confirm-current",
                         {"changeNo": start["changeNo"], "challengeId": start["challengeId"], "code": "000000" if code1 != "000000" else "111111",
                          "newEmail": new}, check=False)
    b.ok("旧邮箱验证码错误被拒", st == 422 and code_of(body).startswith("AUTH_OTP"), f"{st} {code_of(body)}")
    cur = c.post("/api/buyer/v1/auth/email-change/confirm-current",
                 {"changeNo": start["changeNo"], "challengeId": start["challengeId"], "code": code1, "newEmail": new})
    code2 = b.wait(lambda: newest_code(b, new, set()), 60, "新邮箱验证码")
    seen_old = ids(b, old)
    c.post("/api/buyer/v1/auth/email-change/confirm-new", {"changeNo": cur["changeNo"], "challengeId": cur["challengeId"], "code": code2})
    b.mail_to.append(new)
    b.ok("改邮箱后资料显示新邮箱", c.get("/api/buyer/v1/account/profile").get("email") == new)
    notice = b.wait(lambda: next((m for m in mails(b, old) if m["ID"] not in seen_old and "changed" in m.get("Subject", "").lower()), None),
                    60, "旧邮箱收到变更通知")
    token = re.search(r"undo\?token=([A-Za-z0-9_\-%.]+)", mail_text(b, notice["ID"]))
    b.ok("通知里有撤销链接", bool(token))
    probe = b.buyer_probe()
    st, r1 = probe.request("POST", "/api/buyer/v1/auth/email-change/undo", {"token": urllib.parse.unquote(token.group(1))}, check=False)
    b.ok("撤销链接第一次有效（reverted）", st == 200 and (r1 or {}).get("reverted") is True, f"{st} {r1}")
    st, r2 = probe.request("POST", "/api/buyer/v1/auth/email-change/undo", {"token": urllib.parse.unquote(token.group(1))}, check=False)
    b.ok("撤销链接只能用一次（第二次 reverted=false）", st == 200 and (r2 or {}).get("reverted") is False, f"{st} {r2}")
    st, _ = c.request("GET", "/api/buyer/v1/account/profile", check=False)
    b.ok("撤销后原会话被登出", st == 401, st, 401)
    # 15 分钟重新登录：start / confirm 都要求 15 分钟内登录过（AUTH_REAUTH_REQUIRED），由单测 EmailChangeService 覆盖，
    # 基线不等 15 分钟


@sc("BL-A05", "隐私请求与注销", "T1")
def a05(b: Baseline):
    hold_shipping(b)
    c = b.new_buyer("a05")
    email = b.buyers["a05"]["email"]
    seen = ids(b, email)
    got = {}
    for t in ("ACCESS", "CORRECT"):
        st, r = c.request("POST", "/api/buyer/v1/privacy/requests", {"requestId": f"bl-{b.tag}-{t}", "type": t}, check=False)
        got[t] = r or {}
        b.ok(f"{t} 请求受理（登录买家免人机验证）", st < 300 and str((r or {}).get("requestNo", "")).startswith("PR-"),
             f"{st} {(r or {}).get('requestNo') or code_of(r)} {(r or {}).get('status', '')}")
    st, again = c.request("POST", "/api/buyer/v1/privacy/requests", {"requestId": f"bl-{b.tag}-ACCESS", "type": "ACCESS"}, check=False)
    b.ok("同一 requestId 重放返回同一请求", (again or {}).get("requestNo") == got["ACCESS"].get("requestNo"), f"{st} {(again or {}).get('requestNo')}")
    mine = {x["requestNo"]: x for x in c.get("/api/buyer/v1/privacy/requests")}
    b.ok("我的请求列表含两条、状态处理中", all(got[t].get("requestNo") in mine for t in got),
         [f"{x['type']}:{x['status']}" for x in mine.values()])
    b.wait(lambda: len(ids(b, email) - seen) >= 2, 90, "受理回执邮件", interval=3)
    b.ok("收到受理回执邮件（两封）", len(ids(b, email) - seen) >= 2, len(ids(b, email) - seen))

    b.paid_order({b.b: 1}, "pm_card_visa", c)
    chk = c.get("/api/buyer/v1/account/closure-check")
    b.ok("注销检查：有进行中订单不能注销", chk.get("canClose") is False and "OPEN_ORDERS" in (chk.get("blockers") or []), chk)
    st, r = c.request("POST", "/api/buyer/v1/account/close", {"requestId": f"bl-{b.tag}-close", "confirm": True}, check=False)
    b.ok("提交注销被拒 USER_CLOSURE_BLOCKED", st == 422 and code_of(r) == "USER_CLOSURE_BLOCKED", f"{st} {code_of(r)} {(r or {}).get('details')}")
    st, _ = c.request("GET", "/api/buyer/v1/account/profile", check=False)
    b.ok("被拒后账号仍可用", st == 200, st, 200)


# ====================================================================== D：多语言

@sc("BL-D06", "语言（美国站单语言）", "T1")
def d06(b: Baseline):
    """美国站构建期语言 en-US（SHOP_SITE_LOCALE），不在运行时切换；买家接口只支持 en-US，后台接口支持中英文；买家邮件一律英文。"""
    probe = b.buyer_probe()
    st, text, _ = raw(probe, "GET", "/api/buyer/v1/orders", {"Accept-Language": "zh-CN"})
    msg = (json.loads(text or "{}") or {}).get("message", "")
    b.ok("买家接口带 zh-CN 仍返回英文提示（站点只支持 en-US）", st == 401 and msg and not re.search(r"[一-鿿]", msg), f"{st} {msg[:60]}")
    st, text, _ = raw(b.admin, "GET", "/api/admin/v1/orders/S000000000000000000", {"Accept-Language": "zh-CN"})
    msg = (json.loads(text or "{}") or {}).get("message", "")
    b.ok("后台接口按 zh-CN 返回中文提示", st == 404 and re.search(r"[一-鿿]", msg), f"{st} {msg[:60]}")
    st, text, _ = raw(b.admin, "GET", "/api/admin/v1/orders/S000000000000000000", {"Accept-Language": "en-US"})
    msg = (json.loads(text or "{}") or {}).get("message", "")
    b.ok("后台接口按 en-US 返回英文提示", st == 404 and msg and not re.search(r"[一-鿿]", msg), f"{st} {msg[:60]}")
    with urllib.request.urlopen(urllib.request.Request(b.buyer_url + "/", headers={"Accept-Language": "zh-CN", "User-Agent": demo3.UA}),
                                timeout=30) as r:
        html = r.read().decode()
    lang = re.search(r'<html[^>]*\blang="([^"]+)"', html)
    b.ok("买家站首页 lang 为英文（不随 Accept-Language 切换）", bool(lang) and lang.group(1).lower().startswith("en"), lang.group(1) if lang else "无")
    b.ok("首页无未翻译的文案 key（如 home.title / {count}）",
         not re.search(r">\s*(?:[A-Z][a-zA-Z]+|[a-z]+)\.[a-z][A-Za-z]+(?:\.[a-z][A-Za-z]+)*\s*<", html) and "{count}" not in html, "无")
    subjects = [s for info in b.buyers.values() for s in b.mail_subjects(info["email"])]
    b.ok(f"本轮买家邮件（{len(subjects)} 封）都是英文、无模板 key",
         bool(subjects) and not any(re.search(r"[一-鿿]", s) or "{" in s or "mail." in s for s in subjects), len(subjects))


# ====================================================================== P：保存卡

@sc("BL-P05", "保存卡与已保存卡付款", "T1")
def p05(b: Baseline):
    hold_shipping(b)
    c = b.new_buyer("p05")
    page = b.checkout({b.b: 1}, c)
    st, body = card_submit(b, page, {"methodType": "CARD", "confirmationRef": b.ctoken("pm_card_visa", "on_session"), "savePaymentMethod": True}, c)
    b.ok("勾选保存卡付款提交成功", st < 300 and body.get("parentOrderNo"), f"{st} {code_of(body) or body.get('parentOrderNo')}")
    wait_paid(b, body["parentOrderNo"])
    cards = b.wait(lambda: c.get("/api/buyer/v1/payment-methods") or None, 60, "已保存的卡", interval=2)
    card = cards[0]
    b.ok("已保存卡显示品牌与尾号", card.get("brand", "").lower() == "visa" and card.get("last4") == "4242", f"{card.get('brand')} {card.get('last4')}")
    cols = b.sql("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'saved_payment_method' "
                 "AND column_name REGEXP 'pan|card_number|cvc|cvv'")[0][0]
    b.ok("库里只存品牌、尾号与渠道引用（无卡号 / CVC 列）", str(cols) == "0", cols, 0)
    page2 = b.checkout({b.b: 1}, c)
    st, body2 = card_submit(b, page2, {"methodType": "CARD", "savedMethodId": card["id"]}, c)
    b.ok("第二单用已保存卡、不再输入卡号即成功", st < 300 and body2.get("parentOrderNo"), f"{st} {code_of(body2) or body2.get('parentOrderNo')}")
    if body2.get("parentOrderNo"):
        wait_paid(b, body2["parentOrderNo"])
        used = b.scalar("SELECT t.saved_method_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
                        f"WHERE o.parent_order_no = '{b.q(body2['parentOrderNo'])}' AND t.status = 'SUCCEEDED' LIMIT 1")
        b.ok("第二单的支付流水引用已保存卡", str(used) == str(card["id"]), used)
    other = b.buyers.get("a05") or b.buyers.get("main")
    if other:
        page3 = b.checkout({b.b: 1}, other["client"])
        st, body3 = card_submit(b, page3, {"methodType": "CARD", "savedMethodId": card["id"]}, other["client"])
        # 下单成功、付款被拒（订单留在待付款，可换卡重付）：提交结果 failReason = PAY_METHOD_NOT_FOUND，且没有扣款流水
        p3 = body3.get("parentOrderNo", "")
        charged = b.txn_count(p3) if p3 else 0
        b.ok("别人用这张卡付款被拒（PAY_METHOD_NOT_FOUND、未扣款）",
             body3.get("failReason") == "PAY_METHOD_NOT_FOUND" and charged == 0,
             f"{st} {body3.get('paymentStatus')} {body3.get('failReason') or code_of(body3)} 成功流水 {charged}")


# ====================================================================== O：客服代改地址、代取消

@sc("BL-O05", "客服代改地址、代取消", "T1")
def o05(b: Baseline):
    hold_shipping(b)
    c = b.new_buyer("o05")
    parent, order = b.paid_order({b.a: 1}, "pm_card_visa", c)
    bad = {"name": "Baseline Buyer", "phone": "+14155550100", "line1": "99999 Nowhere Imaginary Blvd", "city": "San Francisco",
           "state": "CA", "zip": "94105"}
    pv_bad = b.admin.request("POST", f"/api/admin/v1/orders/parents/{parent}/address-change/preview", {"receiver": bad}, check=False)
    a = b.next_address()
    good = {"name": "Baseline Buyer", "phone": "+14155550100", "line1": a["line1"], "line2": a["line2"], "city": a["city"],
            "state": "CA", "zip": a["postalCode"]}
    pv = b.admin.post(f"/api/admin/v1/orders/parents/{parent}/address-change/preview", {"receiver": good})
    b.ok("试算：可修改、给出运费 / 税差与地址版本", pv.get("modifiable") is True and pv.get("addressVersion") is not None,
         f"modifiable={pv.get('modifiable')} refund={(pv.get('refundAmount') or {}).get('amount')} v={pv.get('addressVersion')}")
    st, r = b.admin.request("POST", f"/api/admin/v1/orders/parents/{parent}/address-change",
                            {"receiver": bad, "expectedVersion": pv["addressVersion"], "reason": "baseline O05 bad address"}, check=False)
    bad_ok = (pv_bad[0] < 300 and pv_bad[1].get("modifiable") is False) or st >= 400
    b.ok("虚构地址经校验不能改（试算不可改或提交被拒）", bad_ok,
         f"preview {pv_bad[0]} {pv_bad[1].get('modifiable') if isinstance(pv_bad[1], dict) else ''}/{pv_bad[1].get('reasonCode', '') if isinstance(pv_bad[1], dict) else ''}；提交 {st} {code_of(r)}")
    if st < 300:
        raise DemoError("虚构地址被改成功，后续代改地址核对无意义")
    st, r = b.admin.request("POST", f"/api/admin/v1/orders/parents/{parent}/address-change",
                            {"receiver": good, "expectedVersion": pv["addressVersion"], "reason": ""}, check=False)
    b.ok("不填原因被拒", st == 422 and code_of(r) == "TRADE_ACTION_NOT_ALLOWED", f"{st} {code_of(r)}")
    r = b.admin.post(f"/api/admin/v1/orders/parents/{parent}/address-change",
                     {"receiver": good, "expectedVersion": pv["addressVersion"], "reason": "baseline O05 buyer asked by phone"})
    b.ok("代改地址成功", bool(r.get("changeNo")), r.get("changeNo"))
    det = b.admin.get(f"/api/admin/v1/orders/{order}")
    b.ok("订单收货地址已更新", good["line1"] in json.dumps(det.get("receiver") or {}), (det.get("receiver") or {}).get("line1", "")[:30])
    st, r = b.admin.request("POST", f"/api/admin/v1/orders/parents/{parent}/address-change",
                            {"receiver": good, "expectedVersion": pv["addressVersion"], "reason": "stale"}, check=False)
    b.ok("旧版本再改 409 冲突", st == 409, f"{st} {code_of(r)}", 409)
    paid = b.pay_row(parent)["paid"]
    adj = sum((x[2] for x in b.refunds_of(parent) if x[1] == "SUCCEEDED"), Decimal("0"))
    st, _ = b.admin.request("POST", f"/api/admin/v1/orders/{order}/cancel", {"reason": "baseline O05 buyer asked to cancel"}, check=False)
    b.ok("代取消受理", st == 204, st, 204)
    b.wait(lambda: b.trade_row(order)["status"] == "CLOSED", 180, "订单关闭", interval=3)
    b.wait(lambda: sum((x[2] for x in b.refunds_of(parent) if x[1] == "SUCCEEDED"), Decimal("0")) == paid, 180, "退款到账", interval=3)
    total = sum((x[2] for x in b.refunds_of(parent) if x[1] == "SUCCEEDED"), Decimal("0"))
    b.ok(f"取消后全额退款（实收 {paid}，含改地址差额 {adj}）", total == paid, total, paid)
    b.ok("退款凭证借贷平衡", all(b.total(b.journals(rno, "REFUND"), "D") == b.total(b.journals(rno, "REFUND"), "C")
                            for rno, s_, _ in b.refunds_of(parent) if s_ == "SUCCEEDED"))


# ====================================================================== L：发货设置

@sc("BL-L14", "发货设置", "T1")
def l14(b: Baseline):
    s = b.admin.get("/api/admin/v1/fulfillment/settings")
    if b.original_setting is None:
        b.original_setting = s
    body = {k: s[k] for k in ("autoLabelEnabled", "coolingMinutes", "labelMode", "shipTrigger", "showTrackingBeforePickup", "version")}
    st, r = b.admin.request("PUT", "/api/admin/v1/fulfillment/settings", {**body, "coolingMinutes": 2000}, check=False)
    b.ok("冷静期 2000 分钟被拒（范围 0–1440）", st == 400, f"{st} {code_of(r)}", 400)
    st, r = b.admin.request("PUT", "/api/admin/v1/fulfillment/settings", {**body, "labelMode": "WHENEVER"}, check=False)
    b.ok("打单模式非法值被拒", st == 400, f"{st} {code_of(r)}", 400)
    # 两个窗口拿到同一版本同时保存：一个成功，另一个 409
    results = []

    def save(minutes):
        results.append(b.admin.request("PUT", "/api/admin/v1/fulfillment/settings", {**body, "coolingMinutes": minutes}, check=False))
    ts = [threading.Thread(target=save, args=(m,)) for m in (s["coolingMinutes"] + 1, s["coolingMinutes"] + 2)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    codes = sorted(x[0] for x in results)
    b.ok("同版本两个窗口同时保存：一个成功、后保存的 409 FUL_SETTING_CONFLICT",
         codes[0] < 300 and codes[1] == 409 and any(code_of(x[1]) == "FUL_SETTING_CONFLICT" for x in results), [f"{x[0]} {code_of(x[1])}" for x in results])
    after = b.admin.get("/api/admin/v1/fulfillment/settings")
    b.ok("保存后版本号前进", after["version"] != s["version"], f"{s['version']} → {after['version']}")
    b.restore_cooling()


# ====================================================================== F：财务报表

@sc("BL-F06", "财务报表与 CSV", "T1")
def f06(b: Baseline):
    today = datetime.now(ZoneInfo("America/Los_Angeles"))
    frm, to = (today.replace(day=1)).strftime("%Y-%m-%d"), today.strftime("%Y-%m-%d")
    q = f"?from={frm}&to={to}"
    for typ, path in (("sales-tax", f"sales-tax{q}&granularity=DAY"), ("daily-revenue", f"daily-revenue{q}"), ("ledger-balances", f"ledger-balances{q}")):
        page = b.admin.get(f"/api/admin/v1/reports/finance/{path}")
        rows = page.get("rows") or []
        st, csv, headers = raw(b.admin, "GET", f"/api/admin/v1/reports/finance/{typ}.csv{q}" + ("&granularity=DAY" if typ == "sales-tax" else ""))
        lines = [x for x in csv.split("\r\n") if x]
        data = [x for x in lines[1:] if not x.startswith("TOTAL")]
        b.ok(f"{typ}：CSV 下载成功、带摘要头", st == 200 and "X-Content-SHA256" in {k.title() if k.lower() != "x-content-sha256" else "X-Content-SHA256" for k in headers},
             f"{st} {len(lines)} 行")
        b.ok(f"{typ}：CSV 行数与页面一致（{len(rows)}）", len(data) == len(rows), f"CSV {len(data)} / 页面 {len(rows)}")
        checks = page.get("checks") or []
        if checks:
            bad = [x["item"] for x in checks if not x.get("matched")]
            b.ok(f"{typ}：页面交叉核对全部一致（{len(checks)} 项）", not bad, bad or "一致", "一致")
        if typ == "ledger-balances":
            b.ok("科目余额借贷平衡", page.get("balanced") is True and d(page["totalDebit"]["amount"]) == d(page["totalCredit"]["amount"]),
                 f"借 {page['totalDebit']['amount']} 贷 {page['totalCredit']['amount']}")
            total = next((x for x in lines if x.startswith("TOTAL")), "")
            b.ok("CSV 合计行与页面借方合计一致", page["totalDebit"]["amount"] in total, total[:80])
    st, _, _ = raw(b.admin, "GET", f"/api/admin/v1/reports/finance/sales-tax{'?from=' + to + '&to=' + frm if frm != to else '?from=2026-13-01&to=2026-13-02'}")
    b.ok("区间颠倒或日期非法被拒 400", st == 400, st, 400)


# ====================================================================== C：代客创建售后

@sc("BL-C07", "代客创建售后", "T1")
def c07(b: Baseline):
    hold_shipping(b)
    c = b.new_buyer("c07")
    parent, order = b.paid_order({b.a: 1, b.b: 2}, "pm_card_visa", c)
    det = b.admin.get(f"/api/admin/v1/orders/{order}")
    lines = {x["offerId"]: x for x in det["lines"]}
    line_b = lines[str(b.b)]
    b.ok("订单详情给出商品行（itemId、件数），不用手填", bool(line_b.get("itemId")) and line_b.get("quantity") in ("2", "2.0"), f"{line_b.get('itemId')} × {line_b.get('quantity')}")
    st, r = b.admin.request("POST", "/api/admin/v1/aftersales/on-behalf", {
        "orderNo": order, "type": "REFUND_ONLY_UNSHIPPED", "items": [{"itemId": line_b["itemId"], "quantity": "1"}],
        "reasonCode": "DEFECTIVE", "description": "baseline wrong reason"}, check=False)
    b.ok("原因与类型不匹配被拒 AFTERSALE_REASON_INVALID", st == 400 and code_of(r) == "AFTERSALE_REASON_INVALID", f"{st} {code_of(r)}")
    st, r = b.admin.request("POST", "/api/admin/v1/aftersales/on-behalf", {
        "orderNo": order, "type": "RETURN_REFUND", "items": [{"itemId": line_b["itemId"], "quantity": "1"}],
        "reasonCode": "NO_LONGER_NEEDED"}, check=False)
    b.ok("未发货不能建退货退款（AFTERSALE_NOT_ELIGIBLE）", st == 422 and code_of(r) == "AFTERSALE_NOT_ELIGIBLE", f"{st} {code_of(r)}")
    r = b.admin.post("/api/admin/v1/aftersales/on-behalf", {
        "orderNo": order, "type": "REFUND_ONLY_UNSHIPPED", "items": [{"itemId": line_b["itemId"], "quantity": "1"}],
        "reasonCode": "OUT_OF_STOCK", "description": "baseline C07 on behalf of buyer"})
    no = r.get("aftersaleNo")
    b.ok("代客创建仅退款（2 件退 1 件）", bool(no), f"{no} {r.get('status')}")
    b.wait(lambda: b.as_full(no)["refundStatus"] == "SUCCEEDED" or b.as_full(no)["status"] in ("REFUNDED", "SUCCESS", "COMPLETED"),
           300, "售后退款完成", interval=5)
    a = b.as_full(no)
    unit = d(line_b["payAmount"]["amount"]) / 2
    b.ok(f"按政策退 1 件的金额（行实付 {line_b['payAmount']['amount']} 的一半，含税）", a["refundTotal"] >= unit.quantize(Decimal("0.01")),
         f"{a['status']} {a['refundTotal']}")
    mine = c.get("/api/buyer/v1/aftersales")
    b.ok("买家在售后列表看到这张单", no in json.dumps(mine))


T1_SCRIPTED_ORDER = ["BL-G01", "BL-L14", "BL-A04", "BL-A05", "BL-P05", "BL-O05", "BL-C07", "BL-F06", "BL-D06"]
