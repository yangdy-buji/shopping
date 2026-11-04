#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""迭代 5 切片 5D 投诉与举报演示（只用于 dev，经网关的真实接口）。

场景（docs/plans/iteration-5.md 5D；客服 §3.2、§3.3）：
  A. 投诉：买家下单付款 → 订单内发起投诉（仿冒，商品）→ 同一订单同一原因再次提交返回已有工单 → 后台判定支持投诉方（下架 + 假一赔二赔付）
     → 商品 BANNED、工单结案 COMPENSATED、赔付单来源 COMPLAINT_RULING 第 3 级待双人复核（同一管理员不能审批）→ 买家服务单看到裁决与理由、结案邮件
  B. 版权通知（DMCA）：游客公开表单缺要素 400 → 补齐后受理（IP_NOTICE、法律保留、回执邮件）→ 法务判定 → 下架 → 登记反通知（等待期默认 12 个工作日）
     → 未到期恢复被拒 CS_RESTORE_NOT_DUE → 权利人告知起诉 → 恢复被拒 CS_RESTORE_BLOCKED → 维持下架、结案 TAKEN_DOWN → 解除法律保留
  C. 违禁举报：游客举报 → 判定不属实驳回 → 结案 REJECTED、商品不受影响、举报人收到结案邮件

复用 scripts/demo/iteration-3.py 的 Client、管理员登录（TOTP）、后台建仓建品、买家 OTP 登录、下单与自签 Stripe webhook（同一套守卫：
只操作 dev 的 compose 项目 shop，SQL 只读单条 SELECT；不碰 staging）。外部渠道全部是本地模拟（stripe-mock、Mailpit）。
限频（每邮箱每小时 5 次）不在 dev 演示，避免影响其他演示；由 app 的 ComplaintReportIntegrationTest 覆盖。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-5/complaints.py              # A、B、C
    scripts/demo/iteration-5/complaints.py --only B     # 只跑某个场景（可写多个）

凭据（不写入仓库、不打印）：同 iteration-3.py（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、STRIPE_WEBHOOK_SECRET、DB_PASSWORD）。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]


def _load_iteration3():
    path = REPO / "scripts" / "demo" / "iteration-3.py"
    spec = importlib.util.spec_from_file_location("demo_iteration3", path)
    if spec is None or spec.loader is None:
        raise SystemExit(f"cannot load {path}")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


I3 = _load_iteration3()
DemoError = I3.DemoError


class ComplaintDemo(I3.Demo):
    """在迭代 3 演示的基础上（同一套环境检查、建品、下单与守卫）演示投诉与举报。"""

    def preflight(self):
        self.step("环境检查")
        status, _ = self.buyer_probe().request("POST", "/api/buyer/v1/cs/reports", {}, check=False)
        if status == 404:
            raise DemoError("dev 尚未部署切片 5D（/api/buyer/v1/cs/reports 404）：先部署包含投诉与举报的 main")
        if self.args.keep_risk_counters:
            print("  保留付款风控计数（--keep-risk-counters）")
        else:
            self.clear_risk_counters()

    # ------------------------------------------------ 工具

    def case(self, case_no: str) -> dict:
        return self.admin.get(f"/api/admin/v1/cs/cases/{urllib.parse.quote(case_no)}")

    def offer_status(self, offer) -> str:
        return self.admin.get(f"/api/admin/v1/offers/{offer}")["status"]

    def mail_subjects(self, email: str) -> list[str]:
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            return [m["Subject"] for m in json.loads(r.read().decode()).get("messages") or []]

    def guest(self):
        return self.buyer_probe()

    def case_row(self, case_no: str, column: str) -> str:
        if column not in ("priority", "requester_type", "legal_hold"):
            raise DemoError(f"unexpected column {column}")
        return self.scalar(f"SELECT {column} FROM cs_case WHERE case_no = '{self.q(case_no)}'")

    def admin_post(self, path: str, body=None):
        return self.admin.request("POST", path, body, check=False)

    # ------------------------------------------------ A. 投诉

    def scenario_a(self):
        self.scenario = "A"
        self.step("A. 买家投诉 → 判定（下架 + 赔付，双人复核）")
        self.new_buyer("A")
        order = self.place_and_pay({self.kettle: 1}, "A")
        body = {"orderNo": order, "target": "OFFER", "offerId": self.kettle, "reasonCode": "COUNTERFEIT",
                "description": "The logo and packaging look fake."}
        c = self.buyer.post("/api/buyer/v1/cs/complaints", {**body, "requestId": f"demo5d-a1-{self.tag}"})
        case_no = c["caseNo"]
        self.check("投诉工单（类型 / 优先级）", "COMPLAINT / P2", f"{c['type']} / {self.case_row(case_no, 'priority')}")
        again = self.buyer.post("/api/buyer/v1/cs/complaints", {**body, "requestId": f"demo5d-a2-{self.tag}"})
        self.check("同一订单同一原因再次投诉返回已有工单", case_no, again["caseNo"])
        status, _ = self.buyer.request(
            "POST", "/api/buyer/v1/cs/complaints",
            {**body, "offerId": self.filter, "requestId": f"demo5d-a3-{self.tag}"}, check=False)
        self.check("投诉不在订单内的商品被拒", 400, status)
        d = self.case(case_no)
        self.check("后台详情可判定（actions 含 RULE）", True, "RULE" in d["actions"])
        status, r = self.admin_post(
            f"/api/admin/v1/cs/cases/{case_no}/ruling",
            {"requestId": f"demo5d-rule-{self.tag}", "ruling": "SUPPORT_COMPLAINANT",
             "reason": "We confirmed the item is not genuine. The listing was removed and you are compensated twice the item price.",
             "takedownOfferIds": [self.kettle],
             "compensation": {"type": "COUNTERFEIT_MULTIPLE", "bearer": "SELLER", "baseAmount": {"amount": "129.00", "currency": "USD"},
                              "multiple": "2", "payoutMethod": "COUPON"}})
        self.check("判定", "2xx", status, 200 <= status < 300)
        d = self.case(case_no)
        self.check("工单结案码", "COMPENSATED", d.get("resolutionCode"))
        self.check("商品被下架（BANNED）", "BANNED", self.offer_status(self.kettle))
        comp = (d.get("compensations") or [{}])[0]
        self.check("赔付单（来源 / 金额 / 级别 / 状态）", "COMPLAINT_RULING / 258.00 / 3 / PENDING_APPROVAL",
                   f"{comp.get('sourceType')} / {(comp.get('amount') or {}).get('amount')} / {comp.get('approvalLevel')} / {comp.get('status')}")
        status, r = self.admin_post(f"/api/admin/v1/cs/compensations/{comp.get('compensationNo')}/approve", {"approved": True})
        self.check("发起人不能审批自己发起的赔付（双人复核）", "403 CS_COMPENSATION_APPROVER_INVALID", f"{status} {(r or {}).get('code')}")
        mine = self.buyer.get(f"/api/buyer/v1/cs/cases/{case_no}")
        self.check("买家服务单看到裁决", "SUPPORT_COMPLAINANT", (mine.get("complaint") or {}).get("ruling"))
        email = f"demo3.a.{self.tag.lower()}@example.test"
        subjects = self.wait(lambda: [s for s in self.mail_subjects(email) if case_no in s and "resolved" in s], 30, "结案邮件")
        self.check("买家收到结案邮件（不含裁决正文）", True, bool(subjects))

    # ------------------------------------------------ B. 版权通知

    def scenario_b(self):
        self.scenario = "B"
        self.step("B. 版权通知（DMCA）→ 下架 → 反通知 → 等待期 → 维持")
        g = self.guest()
        email = f"demo5d.rights.{self.tag.lower()}@example.test"
        notice = {
            "requestId": f"demo5d-b-{self.tag}", "kind": "COPYRIGHT", "offerIds": [str(self.filter)],
            "infringingUrls": [f"{self.buyer_url}/p/demo-filter-{self.filter}"],
            "workDescription": "Product photographs (c) 2025 Demo Studio, registration VA 2-000-000",
            "name": "Demo Rights Holder", "email": email, "phone": "+1 555 0100", "address": "1 Main St, Springfield, IL 62701",
            "goodFaithStatement": True, "signature": "Demo Rights Holder",
        }
        status, r = g.request("POST", "/api/buyer/v1/cs/reports", notice, check=False)
        self.check("缺准确性与授权声明 → 400（字段 accuracyStatement）", "400 accuracyStatement",
                   f"{status} {((r or {}).get('details') or {}).get('field')}")
        r = g.post("/api/buyer/v1/cs/reports", {**notice, "accuracyStatement": True})
        case_no = r["caseNo"]
        self.check("受理为侵权通知", "IP_NOTICE", r["caseType"])
        self.check("自动法律保留", True, self.case(case_no).get("legalHold"))
        self.wait(lambda: [s for s in self.mail_subjects(email) if case_no in s], 30, "受理回执")
        self.check("权利人收到受理回执", True, True)
        for path, body, what in (
            ("notice/review", {"complete": True}, "判定完整"),
            ("notice/takedown", {"offerIds": []}, "下架"),
        ):
            status, _ = self.admin_post(f"/api/admin/v1/cs/cases/{case_no}/{path}", body)
            self.check(what, "2xx", status, 200 <= status < 300)
        n = self.case(case_no)["notice"]
        self.check("阶段 / 本通知下架的商品", f"SELLER_NOTIFIED / {self.filter}", f"{n['stage']} / {','.join(n['takenDownOfferIds'])}")
        self.check("商品 BANNED", "BANNED", self.offer_status(self.filter))
        status, _ = self.admin_post(
            f"/api/admin/v1/cs/cases/{case_no}/notice/counter",
            {"statement": "I have a good faith belief the material was removed by mistake.",
             "materialLocation": notice["infringingUrls"][0], "contactName": "Demo Seller", "contactEmail": "demo.seller@example.test",
             "contactPhone": "+1 555 0101", "contactAddress": "2 Side St, Austin, TX", "consentToJurisdiction": True,
             "signature": "Demo Seller"})
        self.check("登记反通知", "2xx", status, 200 <= status < 300)
        n = self.case(case_no)["notice"]
        self.check("进入等待期（默认 12 个工作日后才能恢复）", "WAITING_PERIOD", n["stage"])
        print(f"  restore_due_at = {n.get('restoreDueAt')}")
        status, r = self.admin_post(f"/api/admin/v1/cs/cases/{case_no}/notice/decision", {"restore": True, "reason": "try"})
        self.check("未到期恢复被拒", "CS_RESTORE_NOT_DUE", (r or {}).get("code"))
        self.admin_post(f"/api/admin/v1/cs/cases/{case_no}/notice/rights-holder-action", {"reason": "Complaint filed"})
        status, r = self.admin_post(f"/api/admin/v1/cs/cases/{case_no}/notice/decision", {"restore": True, "reason": "try"})
        self.check("权利人已起诉后恢复被拒", "CS_RESTORE_BLOCKED", (r or {}).get("code"))
        status, _ = self.admin_post(f"/api/admin/v1/cs/cases/{case_no}/notice/decision", {"restore": False, "reason": "Court action pending."})
        d = self.case(case_no)
        self.check("维持下架并结案", "UPHELD / TAKEN_DOWN", f"{d['notice']['stage']} / {d.get('resolutionCode')}")
        self.check("商品仍 BANNED", "BANNED", self.offer_status(self.filter))
        status, _ = self.admin_post(f"/api/admin/v1/cs/cases/{case_no}/legal-hold/release", {"reason": "No pending claims (demo)"})
        self.check("解除法律保留", False, self.case(case_no).get("legalHold"))
        subjects = self.mail_subjects(email)
        self.check("权利人收到下架、反通知与结案邮件", True,
                   any("Action taken" in s for s in subjects) and any("Counter-notice" in s for s in subjects)
                   and any("closed" in s for s in subjects))

    # ------------------------------------------------ C. 违禁举报

    def scenario_c(self):
        self.scenario = "C"
        self.step("C. 游客举报违禁品 → 判定不属实驳回")
        a = self.admin
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo 5D Home {self.tag}"})["id"]
        leaf = a.post("/api/admin/v1/catalog/categories", {"parentId": root, "name": f"Demo 5D Lighting {self.tag}", "taxCode": "txcd_99999999"})["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demo5d {self.tag}"})["id"]
        offer = self.offer(leaf, brand, "RPT", f"Demo Lamp {self.tag}", 2, "39.00")
        email = f"demo5d.reporter.{self.tag.lower()}@example.test"
        r = self.guest().post("/api/buyer/v1/cs/reports", {
            "requestId": f"demo5d-c-{self.tag}", "kind": "PROHIBITED_ITEM", "offerIds": [str(offer)],
            "description": "This lamp looks like a recalled model.", "email": email})
        case_no = r["caseNo"]
        self.check("受理为举报（GUEST / P2）", "REPORT / GUEST / P2",
                   f"{r['caseType']} / {self.case_row(case_no, 'requester_type')} / {self.case_row(case_no, 'priority')}")
        status, _ = self.admin_post(f"/api/admin/v1/cs/cases/{case_no}/notice/review",
                                    {"complete": False, "reason": "We reviewed the listing and it is not a recalled model."})
        d = self.case(case_no)
        self.check("驳回并结案", "REJECTED / REJECTED", f"{d['notice']['stage']} / {d.get('resolutionCode')}")
        self.check("商品不受影响", True, self.offer_status(offer) != "BANNED")
        self.wait(lambda: [s for s in self.mail_subjects(email) if "closed" in s and case_no in s], 30, "举报结案邮件")
        self.check("举报人收到结案邮件", True, True)

def main():
    p = argparse.ArgumentParser(description="迭代 5 切片 5D 投诉与举报演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--keep-risk-counters", action="store_true", help="不清理 Redis 付款风控计数键")
    p.add_argument("--only", action="append", choices=["A", "B", "C"], help="只跑指定场景（可重复）")
    args = p.parse_args()
    # 父类构造读取这些参数；本脚本不支持本地预演，只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.fast_label = False
    only = set(args.only or ["A", "B", "C"])
    demo = ComplaintDemo(args)
    demo._guard()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        if "A" in only:
            demo.scenario_a()
        if "B" in only:
            demo.scenario_b()
        if "C" in only:
            demo.scenario_c()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
