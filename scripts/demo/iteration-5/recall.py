#!/usr/bin/env python3
"""迭代 5 切片 5C 演示：召回最小版（只用于 dev，经网关的真实接口）。

演示内容（docs/plans/iteration-5.md 切片 5C；设计“商品 / 召回（一期最小版）”，变更 iteration-5 #64–#72）：
  1. 买家 R1 买水壶 → 自动打单 → 出库 → 签收（已发货）；买家 R2 买水壶，付款后未发货
  2. 运营在管理后台按产品发起召回（补救方式 REFUND）→ 产品封禁、商品下架（BANNED）
  3. 交易按 product_id 查已付款订单行，逐单发 OrderRecallRefundRequired → 进度看板“触达数”= 2
  4. 售后：R2 未发货的行系统退款并拦截（发货单 INTERCEPTED、stripe-mock 原路退款、子单关闭）；R1 已发货的行开放召回售后
  5. 通知：两位买家都收到 PRODUCT_RECALL 邮件（Mailpit）与站内信（事务类：营销退订不影响）
  6. R1 在买家端召回公告页看到自己的商品，领取“退款（免退货）”→ 仅退款（已发货）自动同意、无退货面单 → stripe-mock 退款
  7. 看板：申请数 1、完成数 2（R1 领取的退款 + R2 未发货自动退款）；运营结束召回，公告标注已结束

外部渠道全部是本地模拟：付款用 stripe-mock + 自签 webhook，面单与轨迹用 easypost-mock（与迭代 3 演示相同，复用
scripts/demo/iteration-3.py 的客户端、登录、建品、下单、发货与核对工具，守卫也相同：只操作 compose 项目 shop，不碰 staging）。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-5/recall.py --fast-label    # R2 下单后、R1 下单前把自动打单冷静期临时调为 1 分钟，结束后恢复（推荐）
    scripts/demo/iteration-5/recall.py                 # 真实等待自动打单冷静期（默认 30 分钟）

凭据（不写入仓库、不打印）：同 iteration-3.py（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、STRIPE_WEBHOOK_SECRET、DB_PASSWORD）。
数据库只读：召回行、发送日志、售后单状态经 `docker exec shop-mysql-1 mysql` 只读 SELECT 核对；写操作全部经业务接口。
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

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
_spec = importlib.util.spec_from_file_location("demo_iteration3", HERE.parent / "iteration-3.py")
demo3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo3)

DemoError = demo3.DemoError
Client = demo3.Client


class RecallDemo(demo3.Demo):
    """在迭代 3 演示的基础上跑召回场景（同一套守卫：只允许 compose 项目 shop / 本地预演）。"""

    def preflight(self):
        super().preflight()
        status, _ = self.admin.request("GET", "/api/admin/v1/recalls", check=False)
        if status == 404:
            raise DemoError("dev 尚未部署召回（/api/admin/v1/recalls 404）：先部署包含切片 5C 的 main")

    def mails(self, email: str, subject_part: str) -> int:
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            msgs = json.loads(r.read().decode()).get("messages") or []
        return sum(1 for m in msgs if subject_part in (m.get("Subject") or ""))

    def recall_line(self, recall_no: str, order: str) -> dict:
        rows = self.sql(
            "SELECT status, IFNULL(aftersale_no, '') FROM aftersale_recall_line "
            f"WHERE recall_no = '{self.q(recall_no)}' AND order_no = '{self.q(order)}'"
        )
        return {"status": rows[0][0], "aftersaleNo": rows[0][1]} if rows else {}

    def scenario_recall(self):
        self.scenario = "召回"
        # 先下 R2（默认冷静期，召回前不会被自动打单），再调短冷静期跑 R1（同 iteration-3 场景 B 的顺序）
        self.step("R2：买水壶，付款后未发货（待发货，默认自动打单冷静期内）")
        self.new_buyer("R2")
        r2, r2_email = self.buyer, f"demo3.r2.{self.tag.lower()}@example.test"
        unshipped = self.place_and_pay({self.kettle: 1}, "R2")
        r2_paid = self.trade_row(unshipped)["pay"]

        if self.args.fast_label:
            self.step("自动打单冷静期临时调短（--fast-label）")
            self.set_cooling(1)
        self.step("R1：买水壶 → 自动打单 → 出库 → 签收（已发货）")
        self.new_buyer("R1")
        r1, r1_email = self.buyer, f"demo3.r1.{self.tag.lower()}@example.test"
        shipped = self.place_and_pay({self.kettle: 1}, "R1")
        self.ship_and_deliver(shipped, {self.kettle: 1})

        self.step("运营发起召回：按产品（水壶），补救方式 REFUND")
        product = self.scalar(f"SELECT product_id FROM offer WHERE id = {int(self.kettle)}")
        opened = self.admin.post(
            "/api/admin/v1/recalls",
            {
                "requestId": f"demo5c-{self.tag}",
                "productIds": [product],
                "title": f"Demo Kettle {self.tag} recall",
                "hazard": "The kettle base can overheat, posing a burn and fire hazard.",
                "remedy": "REFUND",
                "cpscRef": f"DEMO-{self.tag}",
                "noticeUrl": "https://www.cpsc.gov/Recalls",
                "noticeText": "Stop using the kettle and unplug it. You do not need to return it; request your refund below.",
            },
        )
        recall_no = opened["recallNo"]
        print(f"  召回单 {recall_no}（产品 {product}）")
        self.check("召回后商品状态", "BANNED", self.admin.get(f"/api/admin/v1/offers/{self.kettle}")["status"])
        self.check("召回后产品状态", "BLOCKED", self.scalar(f"SELECT status FROM product WHERE id = {int(product)}"))

        self.step("交易触达：按 product_id 查已付款订单行，逐单发 OrderRecallRefundRequired")
        detail = self.wait(
            lambda: (lambda x: x if x["progress"]["notifiedOrders"] >= 2 else None)(self.admin.get(f"/api/admin/v1/recalls/{recall_no}")),
            90, "召回触达（交易监听即时推进，补批由 worker 每分钟推进）", interval=2,
        )
        p = detail["progress"]
        self.check("看板：触达数（买家）", 2, p["reachedBuyers"])
        self.check("看板：已通知子单 / 涉及子单", "2 / 2", f"{p['notifiedOrders']} / {p['affectedOrders']}")

        self.step("售后：R2 未发货的行系统退款并拦截；R1 已发货的行开放召回售后")
        line2 = self.wait(lambda: (lambda l: l if l.get("aftersaleNo") else None)(self.recall_line(recall_no, unshipped)), 60, "R2 系统退款单")
        self.check("R2 召回行", "AUTO_REFUND", line2["status"])
        self.wait(lambda: self.trade_row(unshipped)["status"] == "CLOSED", 90, "R2 子单关闭")
        t2 = self.trade_row(unshipped)
        self.check("R2 子单退款（stripe-mock 原路退款）", f"CLOSED / FULL / {r2_paid}", f"{t2['status']} / {t2['refundStatus']} / {t2['refunded']}")
        deliveries = self.sql(f"SELECT status FROM delivery_order WHERE order_no = '{self.q(unshipped)}'")
        self.check("R2 发货单被拦截", "INTERCEPTED", ", ".join(r[0] for r in deliveries))
        self.check("R1 召回行", "ELIGIBLE", self.wait(lambda: self.recall_line(recall_no, shipped).get("status"), 60, "R1 召回行"))

        self.step("通知：PRODUCT_RECALL 邮件（Mailpit）与站内信")
        for label, email, client in (("R1", r1_email, r1), ("R2", r2_email, r2)):
            n = self.wait(lambda e=email: self.mails(e, "Important safety recall"), 60, f"{label} 召回邮件")
            self.check(f"{label} 收到召回邮件", 1, n)
            inbox = client.get("/api/buyer/v1/inbox?page=1&size=20")
            hit = [m for m in inbox.get("items") or [] if (m.get("link") or "").endswith(f"/recalls/{recall_no}")]
            self.check(f"{label} 站内信链接到召回公告", 1, len(hit))

        self.step("R1：买家端召回公告与领取补救（退款，免退货）")
        status, notice = Client(self.buyer_url, "/api/buyer/v1/auth/providers").request("GET", f"/api/buyer/v1/recalls/{recall_no}")
        self.check("公开公告（未登录）", "200 OPEN", f"{status} {notice['status']}")
        mine = r1.get(f"/api/buyer/v1/account/recalls?recallNo={recall_no}")
        self.check("R1 我的召回商品：可领取", "ELIGIBLE True", f"{mine[0]['status']} {mine[0]['claimable']}")
        claimed = r1.post(
            "/api/buyer/v1/account/recalls/claims",
            {"requestId": str(uuid.uuid4()), "recallNo": recall_no, "itemId": mine[0]["itemId"], "choice": "REFUND"},
        )
        no = claimed["aftersaleNo"]
        self.check("领取后行状态", "CLAIMED", claimed["status"])
        row = self.sql(f"SELECT type, system_trigger, initiator FROM aftersale_order WHERE aftersale_no = '{self.q(no)}'")[0]
        self.check("售后单：仅退款（已发货）、来源召回、买家发起", "REFUND_ONLY_SHIPPED PRODUCT_RECALL BUYER", " ".join(row))
        labels = self.scalar(f"SELECT COUNT(*) FROM return_shipment WHERE aftersale_no = '{self.q(no)}'")
        self.check("免退货：没有退货面单", 0, labels, labels == "0")
        self.wait(lambda: self.as_row(no)["status"] == "REFUNDED", 90, "R1 召回退款")
        a = self.as_row(no)
        rs, ramt = self.refund_order(a["refundNo"])
        self.check("R1 退款（stripe-mock）", f"SUCCEEDED {a['refundTotal']}", f"{rs} {ramt}")

        self.step("看板与结束召回")
        detail = self.admin.get(f"/api/admin/v1/recalls/{recall_no}")
        p = detail["progress"]
        self.check("看板：申请数", 1, p["claimedLines"])
        self.check("看板：完成数（领取退款 + 未发货自动退款）", 2, p["completedLines"])
        closed = self.admin.post(f"/api/admin/v1/recalls/{recall_no}/close", {"version": detail["recall"]["version"]})
        self.check("结束召回", "CLOSED", closed["status"])
        self.orders += [shipped, unshipped]


def main():
    p = argparse.ArgumentParser(description="迭代 5 切片 5C 召回演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help="下单前把发货设置冷静期临时调为 1 分钟（结束后恢复）")
    p.add_argument("--keep-risk-counters", action="store_true", help="不清理 Redis 付款风控计数键")
    args = p.parse_args()
    # 与 iteration-3.py 相同的守卫：不接受预演参数，只操作 dev（compose 项目 shop）
    args.rehearsal_project = args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = None
    demo = RecallDemo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        demo.scenario_recall()
        demo.consistency()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    finally:
        try:
            demo.restore_cooling()
        except DemoError as e:
            print(f"  恢复发货设置失败，请在管理后台手工恢复冷静期：{e}", file=sys.stderr)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
