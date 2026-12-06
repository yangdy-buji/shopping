#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""迭代 6 切片 6A 演示：送装与安装（只用于 dev，经网关的真实接口）。

场景：
  A. 送装一体：未选时段阻断 → 选时段（占用）→ 提交（续期到付款时限）→ 付款转预订、自动派单 → 代录到仓提货（出库）→ 开工、完工
     → 发货单签收、解除 SERVICE_PENDING
  B. 签收后安装：快递送达（easypost-mock）→ 买家预约与改约 → 代录两次爽约 → 工单 FAILED → 系统退服务费，商品不动
  C. 主商品退款联动：冷静期取消 → 工单取消、联动售后单退服务费 → 子单关闭、运费全退
  D. 质量问题：完工后买家报问题 → 后台安排免费返工（redoService）→ 返工完工 → 再报问题同意退款

复用 scripts/demo/iteration-3.py 的 Client、管理员登录（TOTP）、建品、买家 OTP 登录、自签 Stripe webhook 与守卫（同一套凭据约定，不打印密钥）。
外部渠道全部是本地模拟。只操作 dev（compose 项目 shop），不碰 staging。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-6/install.py
    scripts/demo/iteration-6/install.py --only A
"""

from __future__ import annotations

import argparse
import datetime as dt
import importlib.util
import os
import sys
import urllib.error
import urllib.request
import uuid
from decimal import Decimal
from pathlib import Path
from zoneinfo import ZoneInfo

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

# 改约截止 24 小时（WorkOrderRules.RESCHEDULE_CUTOFF）+ 留给前置步骤的余量
MIN_LEAD = dt.timedelta(hours=26)


class InstallDemo(I3.Demo):
    """在迭代 3 演示的基础上（同一套环境检查、建品、下单与守卫）演示上门服务。"""

    def preflight(self):
        self.step("环境检查")
        status, _ = self.admin.request("GET", "/api/admin/v1/service/providers", check=False)
        if status == 404:
            raise DemoError("dev 尚未部署切片 6A（/api/admin/v1/service/providers 404）：先部署包含送装与安装的 main")
        if self.args.keep_risk_counters:
            print("  保留付款风控计数（--keep-risk-counters）")
        else:
            self.clear_risk_counters()

    # ------------------------------------------------ 准备

    def setup_catalog(self):
        super().setup_catalog()
        a = self.admin
        self.step("服务方（资质审核后启用）、服务区域、产能、到仓提货能力、服务商品与搭配")
        self.provider = a.post(
            "/api/admin/v1/service/providers",
            {
                "providerCode": f"DEMO-{self.tag}",
                "providerType": "SELF",
                # 同一天同一窗口有多家服务方时，买家时段按优先级（小者先）只取一家（ServiceSlots 合并）；
                # dev 上历次演示留下的服务方都是缺省 10，本次用 1 才不会被它们遮住（验证修复 iteration-5 #600）
                "priority": 1,
                "name": f"Demo Install Team {self.tag}",
                "contactPhone": "+12015550100",
                "contactEmail": "team@example.test",
                "integrationMode": "MANUAL",
            },
        )["id"]
        today = dt.date.today()
        for t in ("GENERAL_LIABILITY", "WORKERS_COMP"):
            lid = a.post(
                f"/api/admin/v1/service/providers/{self.provider}/licenses",
                {
                    "licenseType": t,
                    "licenseNo": f"{t}-{self.tag}",
                    "validFrom": str(today - dt.timedelta(days=1)),
                    "validTo": str(today + dt.timedelta(days=365)),
                },
            )["id"]
            a.post(f"/api/admin/v1/service/licenses/{lid}/review", {"approved": True})
        a.post(f"/api/admin/v1/service/providers/{self.provider}/resume", {})
        zip3 = "802"  # 买家地址在科罗拉多（new_buyer：80202）
        a.put(
            f"/api/admin/v1/service/providers/{self.provider}/areas",
            [
                {"zipPrefix": zip3, "serviceType": k, "timeZone": "America/Denver", "leadDays": 0}
                for k in ("DELIVERY_INSTALL", "INSTALL")
            ],
        )
        a.put(
            f"/api/admin/v1/service/providers/{self.provider}/capacity",
            {
                "from": str(today + dt.timedelta(days=3)),
                "to": str(today + dt.timedelta(days=10)),
                "windows": [
                    {"windowCode": "AM", "start": "08:00", "end": "12:00", "capacity": 5},
                    {"windowCode": "PM", "start": "16:00", "end": "20:00", "capacity": 5},
                ],
            },
        )
        a.put(
            f"/api/admin/v1/inventory/warehouses/{self.wh}/service-capabilities",
            {
                "capabilities": [
                    {"serviceType": "DELIVERY_INSTALL", "providerId": self.provider, "zipPrefixes": [zip3], "enabled": True}
                ]
            },
        )
        root = a.post("/api/admin/v1/catalog/categories", {"name": f"Demo Service {self.tag}"})["id"]
        leaf = a.post(
            "/api/admin/v1/catalog/categories",
            {"parentId": root, "name": f"Demo Install {self.tag}", "taxCode": "txcd_20030000"},
        )["id"]
        brand = a.post("/api/admin/v1/catalog/brands", {"name": f"Demoservice {self.tag}"})["id"]
        self.delivery_install = self.service(leaf, brand, "DI", "DELIVERY_INSTALL", "120.00")
        self.install = self.service(leaf, brand, "IN", "INSTALL", "80.00")
        a.put(
            f"/api/admin/v1/offers/{self.kettle}/services",
            [
                {"serviceOfferId": self.delivery_install, "mode": "OPTIONAL", "exclusiveGroup": "INSTALL", "requiresOnSite": False, "sortOrder": 1},
                {"serviceOfferId": self.install, "mode": "OPTIONAL", "exclusiveGroup": "INSTALL", "requiresOnSite": False, "sortOrder": 2},
            ],
        )

    def service(self, leaf, brand, sku, kind, price):
        a = self.admin
        title = f"Demo {kind} {self.tag}"
        family = a.post(
            "/api/admin/v1/product-library/families",
            {"categoryId": leaf, "brandId": brand, "name": title, "variantAttrIds": []},
        )["id"]
        product = a.post(
            "/api/admin/v1/product-library/products",
            {
                "requestId": f"demo6-{self.tag}-{sku}",
                "familyId": family,
                "type": "SERVICE",
                "modelNumber": f"DEMO6-{self.tag}-{sku}",
                "title": title,
                "variantAttrs": [],
                "attrs": [],
                "mainImage": "https://example.test/service.jpg",
                "serviceSpec": {
                    "kind": kind,
                    "requiresAppointment": True,
                    "sameVisitAsDelivery": kind == "DELIVERY_INSTALL",
                    "includes": ["Mounting"],
                    "excludes": ["Electrical work"],
                },
            },
        )["productId"]
        offer = a.post(
            "/api/admin/v1/offers",
            {
                "sellerSku": f"DEMO6-{self.tag}-{sku}",
                "productId": product,
                "fulfillmentType": "SERVICE_APPOINTMENT",
                "returnPolicy": {"returnable": False, "returnDays": 0, "buyerPaysReturnShipping": False, "policyVersion": "v1"},
                "publishIntent": True,
            },
        )["offerId"]
        a.post(f"/api/admin/v1/product-reviews/offers/{offer}/content-review", {"approve": True})
        a.post(
            "/api/admin/v1/prices/changes",
            {
                "requestId": str(uuid.uuid4()),
                "reason": "demo",
                "items": [{"offerId": offer, "type": "REGULAR", "amount": {"amount": price, "currency": "USD"}}],
            },
        )
        self.wait(lambda: a.get(f"/api/admin/v1/offers/{offer}")["status"] == "ON_SHELF", 60, f"服务 {sku} 上架")
        return offer

    # ------------------------------------------------ 工具

    def session(self, service_offer) -> dict:
        return self.buyer.post(
            "/api/buyer/v1/checkout/sessions",
            {
                "source": "BUY_NOW",
                "buyNowLines": [{"offerId": self.kettle, "quantity": "1", "serviceOfferIds": [service_offer]}],
            },
        )

    def submit_pay(self, page) -> str:
        s = page["components"]["summary"]["data"]
        r = self.buyer.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/submit",
            {
                "expectVersion": page["version"],
                "submitToken": page["components"]["submitBar"]["data"]["submitToken"],
                "expectedPayAmount": s["payAmount"],
                "paymentMethod": {"methodType": "CARD", "confirmationRef": f"ctoken_demo6_{uuid.uuid4().hex[:10]}"},
            },
        )
        pi = self.scalar(
            "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no "
            f"WHERE o.parent_order_no = '{self.q(r['parentOrderNo'])}' ORDER BY t.attempt_no DESC LIMIT 1"
        )
        status, body = self.stripe_webhook(pi, Decimal(s["payAmount"]["amount"]))
        self.check("付款 webhook", "200 PUBLISHED", f"{status} {body.get('status')}")
        return r["orderNos"][0]

    def work_order(self, order, status=None) -> str:
        where = f" AND status = '{status}'" if status else ""
        return self.scalar(
            f"SELECT work_order_no FROM service_work_order WHERE order_no = '{self.q(order)}'{where} ORDER BY id DESC LIMIT 1"
        )

    def wait_work_order(self, order, status) -> str:
        self.wait(lambda: self.work_order(order, status), 60, f"工单 {status}")
        return self.work_order(order, status)

    def wo_status(self, no) -> str:
        return self.scalar(f"SELECT status FROM service_work_order WHERE work_order_no = '{self.q(no)}'")

    def upload_proof(self, no) -> str:
        """凭证照片先走预签名上传（iteration-5 #283：登记时只接受本工单签发且已上传的键）。"""
        photo = b"\xff\xd8\xff\xe0demo-proof\xff\xd9"
        ticket = self.admin.post(
            f"/api/admin/v1/service/work-orders/{no}/proof-uploads",
            {"contentType": "image/jpeg", "contentLength": len(photo)},
        )
        req = urllib.request.Request(ticket["putUrl"], data=photo, method="PUT", headers={"Content-Type": "image/jpeg"})
        with urllib.request.urlopen(req, timeout=20) as r:
            if r.status not in (200, 204):
                raise DemoError(f"凭证上传失败：{r.status}")
        return ticket["fileKey"]

    def record(self, no, status, files=None):
        body = {"requestId": str(uuid.uuid4()), "status": status}
        if files:
            body["fileKeys"] = [self.upload_proof(no) for _ in files]
        self.admin.post(f"/api/admin/v1/service/work-orders/{no}/record", body)

    def holds(self, order) -> int:
        return int(
            self.scalar(
                f"SELECT COUNT(*) FROM auto_complete_hold WHERE order_no = '{self.q(order)}' AND reason = 'SERVICE_PENDING'"
            )
        )

    def service_item(self, order) -> str:
        return self.scalar(f"SELECT item_id FROM order_item WHERE order_no = '{self.q(order)}' AND item_type = 'SERVICE'")

    def service_refund_status(self, item) -> str:
        return self.scalar(
            "SELECT a.status FROM aftersale_order a JOIN aftersale_item i ON i.aftersale_no = a.aftersale_no "
            f"WHERE i.item_id = {int(item)} ORDER BY a.id DESC LIMIT 1"
        )

    def retire_provider(self):
        """演示结束后停用本次服务方，免得它（优先级 1）遮住下一次演示的服务方。失败只提示，不影响结论。"""
        if not getattr(self, "provider", None):
            return
        try:
            self.admin.post(f"/api/admin/v1/service/providers/{self.provider}/suspend", {"reason": f"demo {self.tag} 结束"})
            print(f"  已停用本次服务方 {self.provider}")
        except Exception as e:  # noqa: BLE001 —— 收尾动作
            print(f"  停用本次服务方失败（不影响结论）：{e}")

    def own_slots(self, slots: list[dict], n: int, what: str, min_lead: dt.timedelta | None = MIN_LEAD) -> list[str]:
        """从可约时段里挑本次演示自建服务方的、可约的、开始时间距现在超过 min_lead 的前 n 个（验证修复 iteration-5 #594）。

        dev 上历次演示 / E2E 留下的服务方也覆盖同一邮编，时段按日期合并后 slots[0] 可能是别家今天的时段：
        预约能成功，但距开始不足 24 小时，改约会被 FUL_RESCHEDULE_TOO_LATE 拒绝。服务方从响应里看不出，按时段 id 只读查库。
        """
        own = {
            r[0]
            for r in self.sql(f"SELECT id FROM service_capacity_slot WHERE provider_id = {int(self.provider)} AND status = 'OPEN'")
        }
        now = dt.datetime.now(dt.timezone.utc)
        picked = []
        for slot in slots:
            if str(slot["slotId"]) not in own or not slot.get("available", True):
                continue
            if min_lead is not None:
                start = dt.datetime.combine(
                    dt.date.fromisoformat(slot["date"]), dt.time.fromisoformat(slot["start"]), ZoneInfo(slot["timeZone"])
                )
                if start - now <= min_lead:
                    continue
            picked.append(str(slot["slotId"]))
        if len(picked) < n:
            raise DemoError(f"{what}：本次服务方距现在超过 {min_lead} 的可约时段只有 {len(picked)} 个，需要 {n} 个（检查产能设置）")
        return picked[:n]

    def booked_and_done(self, wo):
        slots = self.buyer.get(f"/api/buyer/v1/service-orders/{wo}/slots")
        (slot,) = self.own_slots(slots, 1, "预约")
        self.buyer.post(f"/api/buyer/v1/service-orders/{wo}/schedule", {"slotId": slot})
        self.record(wo, "STARTED")
        self.record(wo, "COMPLETED", [f"service/{wo}/after.jpg"])

    def apply_service(self, order, item, type_, reason) -> str:
        return self.buyer.post(
            "/api/buyer/v1/aftersales",
            {
                "requestId": str(uuid.uuid4()),
                "orderNo": order,
                "type": type_,
                "items": [{"itemId": str(item)}],
                "reasonCode": reason,
                "description": "demo",
                "evidenceKeys": [],
            },
        )["aftersaleNo"]

    def installed_order(self, scenario) -> tuple[str, str]:
        """买家下单（安装）→ 付款 → 快递送达 → 工单可约。"""
        self.new_buyer(scenario)
        order = self.submit_pay(self.session(self.install))
        wo = self.wait_work_order(order, "PENDING_SCHEDULE")
        self.check("签收前不可预约", False, self.buyer.get(f"/api/buyer/v1/service-orders/{wo}")["workOrder"]["bookable"])
        self.ship_and_deliver(order, {self.kettle: 1})
        self.wait(
            lambda: self.buyer.get(f"/api/buyer/v1/service-orders/{wo}")["workOrder"]["bookable"], 60, "签收后开放预约"
        )
        return order, wo

    # ------------------------------------------------ 场景

    def scenario_a(self):
        self.step("A. 送装一体")
        self.new_buyer("A")
        page = self.session(self.delivery_install)
        blocks = [m["code"] for m in page.get("messages", []) if m.get("level") == "BLOCK"]
        self.check("未选时段阻断", True, "SLOT_REQUIRED" in blocks)
        picker = page["components"]["services"]["data"]["slotPickers"][0]
        # 送装一体在结算页选时段：不改约，只要求是本次服务方的（别家时段的 booked 会被其他演示改动）
        (slot,) = self.own_slots(picker["slots"], 1, "结算选时段", min_lead=None)
        page = self.buyer.post(
            f"/api/buyer/v1/checkout/sessions/{page['sid']}/actions",
            {
                "expectVersion": page["version"],
                "requestSeq": 1,
                "actions": [{"type": "HOLD_SLOT", "serviceLineKey": picker["serviceLineKey"], "slotId": slot}],
            },
        )
        self.check("时段占用", "1", self.scalar(f"SELECT held FROM service_capacity_slot WHERE id = {int(slot)}"))
        freight = Decimal(page["components"]["summary"]["data"]["freight"]["amount"])
        self.check("服务方配送不收运费", Decimal("0"), freight, ok=freight == Decimal("0"))
        booked_before = int(self.scalar(f"SELECT booked FROM service_capacity_slot WHERE id = {int(slot)}"))
        order = self.submit_pay(page)
        wo = self.wait_work_order(order, "DISPATCHED")
        # 时段跨演示复用，booked 是累计值，核对增量
        booked_after = int(self.scalar(f"SELECT booked FROM service_capacity_slot WHERE id = {int(slot)}"))
        self.check("付款后转预订（增量）", "1", str(booked_after - booked_before))
        self.wait(lambda: self.holds(order) == 1, 30, "SERVICE_PENDING 暂停")
        delivery = self.scalar(f"SELECT delivery_no FROM delivery_order WHERE order_no = '{self.q(order)}'")
        self.check(
            "发货单待服务方提货",
            "PENDING_PROVIDER_PICKUP",
            self.scalar(f"SELECT status FROM delivery_order WHERE delivery_no = '{self.q(delivery)}'"),
        )
        self.admin.post(f"/api/admin/v1/service/deliveries/{delivery}/pickup", {})
        self.wait(lambda: self.trade_row(order)["status"] == "SHIPPED", 60, "提货后子单已发货")
        self.record(wo, "STARTED")
        self.record(wo, "COMPLETED", [f"service/{wo}/after.jpg"])
        self.wait(lambda: self.holds(order) == 0, 60, "完工解除 SERVICE_PENDING")
        self.check(
            "完工视为签收",
            "DELIVERED",
            self.scalar(f"SELECT status FROM delivery_order WHERE delivery_no = '{self.q(delivery)}'"),
        )

    def scenario_b(self):
        self.step("B. 签收后安装：预约、改约、两次爽约退服务费")
        order, wo = self.installed_order("B")
        # 预约后要立刻改约：两个时段都须是本次服务方的、距现在超过 24 小时（改约截止）
        first, second = self.own_slots(self.buyer.get(f"/api/buyer/v1/service-orders/{wo}/slots"), 2, "预约与改约")
        self.buyer.post(f"/api/buyer/v1/service-orders/{wo}/schedule", {"slotId": first})
        self.check("预约后自动派单", "DISPATCHED", self.wo_status(wo))
        self.buyer.post(f"/api/buyer/v1/service-orders/{wo}/schedule", {"slotId": second})
        self.record(wo, "BUYER_NO_SHOW")
        self.check("第一次爽约回待预约", "PENDING_SCHEDULE", self.wo_status(wo))
        self.buyer.post(f"/api/buyer/v1/service-orders/{wo}/schedule", {"slotId": first})
        self.record(wo, "BUYER_NO_SHOW")
        self.check("第二次爽约失败", "FAILED", self.wo_status(wo))
        item = self.service_item(order)
        self.wait(lambda: self.service_refund_status(item) == "REFUNDED", 90, "系统退服务费")

    def scenario_c(self):
        self.step("C. 主商品退款联动")
        self.new_buyer("C")
        order = self.submit_pay(self.session(self.install))
        wo = self.wait_work_order(order, "PENDING_SCHEDULE")
        item = self.service_item(order)
        self.wait(
            lambda: self.scalar(f"SELECT COUNT(*) FROM delivery_order WHERE order_no = '{self.q(order)}'") != "0", 30, "履约单"
        )
        self.buyer.post(f"/api/buyer/v1/orders/{order}/cancel", {})
        self.wait(lambda: self.wo_status(wo) == "CANCELLED", 90, "工单取消")
        self.wait(lambda: self.service_refund_status(item) == "REFUNDED", 90, "联动退服务费")
        self.wait(lambda: self.trade_row(order)["status"] == "CLOSED", 90, "子单关闭")

    def scenario_d(self):
        self.step("D. 质量问题：免费返工，再申请退款")
        order, wo = self.installed_order("D")
        self.booked_and_done(wo)
        item = self.service_item(order)
        no = self.apply_service(order, item, "REFUND_ONLY_SHIPPED", "INSTALL_QUALITY")
        self.admin.post(f"/api/admin/v1/aftersales/{no}/redo-service", {"reason": "Fix leak"})
        redo = self.scalar(f"SELECT work_order_no FROM service_work_order WHERE redo_of = '{self.q(wo)}'")
        self.check("返工单待预约", "PENDING_SCHEDULE", self.wo_status(redo))
        self.check("原工单保持完工", "COMPLETED", self.wo_status(wo))
        self.booked_and_done(redo)
        again = self.apply_service(order, item, "REFUND_ONLY_SHIPPED", "INSTALL_QUALITY")
        self.admin.post(f"/api/admin/v1/aftersales/{again}/approve", {})
        self.wait(lambda: self.service_refund_status(item) == "REFUNDED", 90, "服务费退款")


def main():
    p = argparse.ArgumentParser(description="迭代 6 切片 6A 送装与安装演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--keep-risk-counters", action="store_true", help="不清理 Redis 付款风控计数键")
    p.add_argument("--only", action="append", choices=["A", "B", "C", "D"], help="只跑指定场景（可重复）")
    args = p.parse_args()
    # 父类构造读取这些参数；本脚本不支持本地预演，只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.fast_label = False
    only = set(args.only or ["A", "B", "C", "D"])
    demo = InstallDemo(args)
    demo._guard()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        # A、C 不走快递；B、D 经 easypost-mock 签收，须把发货冷静期调成 1 分钟才会自动打单（结束时恢复）。
        # C 依赖未打单的状态取消，所以排在调冷静期之前
        for key, fn in (("A", demo.scenario_a), ("C", demo.scenario_c)):
            if key in only:
                fn()
        if only & {"B", "D"}:
            demo.set_cooling(1)
            try:
                for key, fn in (("B", demo.scenario_b), ("D", demo.scenario_d)):
                    if key in only:
                        fn()
            finally:
                demo.restore_cooling()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        # 中止时也停用本次服务方：留下的优先级 1 服务方会在结算合并时段时遮住下一次演示的服务方
        demo.retire_provider()
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
