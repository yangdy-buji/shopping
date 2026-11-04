#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""迭代 6 切片 6C 演示：FTC 邮购规则二次延迟（只用于 dev，经网关的真实接口）。

演示内容（docs/plans/iteration-5.md 切片 6C；设计“履约与物流 / 发货时效承诺与延迟”，变更 iteration-5 #170–#175）：
  1. 买家下两单 W、S，发货期限临近 → 首次延迟通知（视为同意型）；买家在订单详情（登录态）同意等待
  2. 期限再次临近 → 二次延迟通知：须明确同意、回复截止 = 上一次的发货期限；邮件（Mailpit）带免登录链接
  3. W：不登录打开邮件链接（只读，状态不变）→ 同意等待（来源 EMAIL_LINK）→ 改主意取消 → 售后系统单拦截 + stripe-mock 全额退款
  4. S：不回复 → 过截止后链接拒绝回复（读时判定）→ ShipDelayConsentJob 自动取消 → 全额退款 + 取消邮件
  5. 后台订单详情接口看到每一次通知的状态与来源；伪造令牌 404、上一次通知的令牌不能回复

时间快进：发货期限是天级，演示无法真实等待。本脚本是 dev 上唯一会直接写库的步骤：`fast_forward` 只改本次演示这两单的
delivery_order.current_ship_by 与 delivery_delay_notice.sent_at / consent_deadline_at（语句带订单号，受与
iteration-3.py 相同的 compose 项目守卫）。其余写操作全部经业务接口。

等待：延迟通知任务每 10 分钟（整 10 分）、截止任务每小时第 5 分；脚本会等，全程最长约 90 分钟。

用法（数据带随机后缀，可重复执行；只用标准库）：

    scripts/demo/iteration-6/ftc-delay.py

凭据（不写入仓库、不打印）：同 iteration-3.py（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、STRIPE_WEBHOOK_SECRET、DB_PASSWORD）。
"""

from __future__ import annotations

import argparse
import datetime as dt
import importlib.util
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
_spec = importlib.util.spec_from_file_location("demo_iteration3", HERE.parent / "iteration-3.py")
demo3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(demo3)

DemoError = demo3.DemoError
Client = demo3.Client

NOTICE_WAIT = 700  # 延迟通知任务每 10 分钟
CONSENT_WAIT = 3800  # 截止任务每小时
LINK = "/api/buyer/v1/delay-responses"


class FtcDemo(demo3.Demo):
    """在迭代 3 演示的基础上跑 FTC 二次延迟（同一套守卫：只允许 compose 项目 shop / 本地预演）。"""

    def preflight(self):
        super().preflight()
        # 路由不存在也是 404，只有错误码能证明接口已部署（伪造令牌 → FUL_DELAY_LINK_INVALID）
        status, body = self.buyer_probe().request("GET", f"{LINK}?token=demo.preflight", check=False)
        if (body or {}).get("code") != "FUL_DELAY_LINK_INVALID":
            raise DemoError(f"dev 尚未部署 FTC 邮件链接（{LINK} 返回 {status}）：先部署包含切片 6C 的 main")

    def fast_forward(self, statement: str, order_no: str):
        """时间快进（见文件头说明）：只接受带本单订单号的 UPDATE，只动发货期限与通知时间列。"""
        self._guard()
        if not re.fullmatch(
            r"UPDATE (delivery_order|delivery_delay_notice) SET (current_ship_by|sent_at|consent_deadline_at) = .+ WHERE order_no = '[A-Za-z0-9_-]+'( AND seq = \d+)?",
            statement,
        ) or f"'{order_no}'" not in statement:
            raise DemoError("fast_forward 只允许改本次演示订单的发货期限与通知时间")
        env = {**os.environ, "MYSQL_PWD": os.environ.get("DB_PASSWORD", "shop")}
        cmd = ["docker", "exec", "-e", "MYSQL_PWD", f"{self.project}-mysql-1", "mysql", "-ushop", "shop", "-e", statement]
        out = subprocess.run(cmd, capture_output=True, text=True, check=False, env=env)
        if out.returncode != 0:
            raise DemoError(f"时间快进失败：{out.stderr.strip()[:200]}")

    def ship_by_in(self, order: str, hours: int):
        self.fast_forward(
            f"UPDATE delivery_order SET current_ship_by = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL {hours} HOUR) WHERE order_no = '{self.q(order)}'",
            order,
        )

    def notice(self, order: str, seq: int) -> dict:
        rows = self.sql(
            "SELECT consent_required, consent_deadline_at, IFNULL(response, ''), IFNULL(response_source, '') FROM delivery_delay_notice "
            f"WHERE order_no = '{self.q(order)}' AND seq = {int(seq)}"
        )
        if not rows:
            return {}
        return {"consentRequired": rows[0][0], "deadline": rows[0][1], "response": rows[0][2], "source": rows[0][3]}

    def mail_links(self, email: str, subject_part: str) -> list[str]:
        """邮件里的回复链接，按发送时间从新到旧。令牌不打印。"""
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            msgs = json.loads(r.read().decode()).get("messages") or []
        out = []
        for m in msgs:
            if subject_part not in (m.get("Subject") or ""):
                continue
            with urllib.request.urlopen(f"{self.mailpit}/api/v1/message/{m['ID']}", timeout=10) as r:
                text = json.loads(r.read().decode()).get("Text") or ""
            found = re.search(r"/delay-response\?token=([A-Za-z0-9._%+-]+)", text)
            if found:
                out.append(urllib.parse.unquote(found.group(1)))
        return out

    def order_token(self, email: str, subject: str) -> str:
        """邮件里的令牌（主题带子单号：首次 “Your order X is delayed”，二次 “Action needed: your order X is delayed”）。"""
        def find():
            tokens = self.mail_links(email, subject)
            return tokens[0] if tokens else None
        return self.wait(find, 120, f"邮件“{subject}”", interval=3)

    def assert_refunded(self, order: str, paid):
        self.wait(lambda: self.trade_row(order)["status"] == "CLOSED", 120, f"{order} 子单关闭", interval=2)
        t = self.trade_row(order)
        self.check(f"{order} 全额退款（stripe-mock）", f"CLOSED / FULL / {paid}", f"{t['status']} / {t['refundStatus']} / {t['refunded']}")
        self.check(
            f"{order} 售后系统单",
            "SHIPMENT_DELAY",
            self.scalar(f"SELECT system_trigger FROM aftersale_order WHERE order_no = '{self.q(order)}'"),
        )
        self.check(
            f"{order} 发货单被拦截",
            "INTERCEPTED",
            ", ".join(r[0] for r in self.sql(f"SELECT status FROM delivery_order WHERE order_no = '{self.q(order)}'")),
        )

    def scenario_ftc(self):
        self.scenario = "FTC 二次延迟"
        self.step("买家下两单（W 回复、S 不回复），全程不出库（冷静期后可能打单，取消时面单作废）")
        self.new_buyer("FTC")
        buyer, email = self.buyer, f"demo3.ftc.{self.tag.lower()}@example.test"
        w = self.place_and_pay({self.filter: 1}, "W")
        s = self.place_and_pay({self.filter: 1}, "S")
        paid = {o: self.trade_row(o)["pay"] for o in (w, s)}

        self.step("期限临近：首次延迟通知（视为同意型），等通知任务（每 10 分钟）")
        for o in (w, s):
            self.wait(lambda o=o: self.sql(f"SELECT 1 FROM delivery_order WHERE order_no = '{self.q(o)}'"), 60, f"{o} 发货单")
            self.ship_by_in(o, 2)
        for o in (w, s):
            self.wait(lambda o=o: self.notice(o, 1) or None, NOTICE_WAIT, f"{o} 首次通知", interval=10)
            self.check(f"{o} 首次通知不须明确同意", "0", self.notice(o, 1)["consentRequired"])

        self.step("登录态：订单详情同意等待")
        for o in (w, s):
            first = buyer.get(f"/api/buyer/v1/orders/{o}/delay-notices")[0]
            self.check(f"{o} 可回复", True, first["respondable"])
            done = buyer.post(
                f"/api/buyer/v1/orders/{o}/delay-notices/respond",
                {"deliveryNo": first["deliveryNo"], "seq": 1, "response": "CONSENT"},
            )
            self.check(f"{o} 结果", "CONSENTED", done["outcome"])
            self.check(f"{o} 同意后发货前仍可取消", True, done["canCancel"])

        self.step("期限再次临近（快进）：二次延迟通知，须明确同意，截止 = 上一次的发货期限")
        old_deadline = {}
        for o in (w, s):
            self.fast_forward(
                f"UPDATE delivery_delay_notice SET sent_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 10 DAY) WHERE order_no = '{self.q(o)}' AND seq = 1",
                o,
            )
            self.ship_by_in(o, 48)
            old_deadline[o] = self.scalar(f"SELECT current_ship_by FROM delivery_order WHERE order_no = '{self.q(o)}'")
        for o in (w, s):
            self.wait(lambda o=o: self.notice(o, 2) or None, NOTICE_WAIT, f"{o} 二次通知", interval=10)
            n = self.notice(o, 2)
            self.check(f"{o} 二次通知须明确同意", "1", n["consentRequired"])
            self.check(f"{o} 回复截止 = 旧期限", old_deadline[o][:19], n["deadline"][:19])
            self.check(
                f"{o} 上一次的同意不算这一次",
                "NONE",
                self.scalar(f"SELECT delay_consent FROM delivery_order WHERE order_no = '{self.q(o)}'"),
            )

        self.step("W：不登录打开邮件链接（只读），伪造令牌与上一次的令牌不能回复")
        token = self.order_token(email, f"Action needed: your order {w}")
        first_token = self.order_token(email, f"Your order {w} is delayed")
        stranger = self.buyer_probe()
        q = urllib.parse.quote(token)
        view = stranger.get(f"{LINK}?token={q}")
        self.check("链接页：状态", "PENDING", view["outcome"])
        self.check("链接页：可回复", True, view["respondable"])
        self.check("链接页：无邮箱", False, email in json.dumps(view))
        self.check("打开链接不改变状态", "", self.notice(w, 2)["response"])
        status, _ = stranger.request("GET", f"{LINK}?token=forged.token", check=False)
        self.check("伪造令牌", 404, status)
        status, _ = stranger.request("POST", LINK, {"token": first_token, "response": "CANCEL"}, check=False)
        self.check("上一次通知的令牌不能回复", 409, status)

        self.step("W：经链接同意等待，再改主意取消（发货前仍可取消）→ 全额退款")
        self.check("同意", "CONSENTED", stranger.post(LINK, {"token": token, "response": "CONSENT"})["outcome"])
        self.check("来源", "EMAIL_LINK", self.notice(w, 2)["source"])
        self.check("取消", "DECLINED", stranger.post(LINK, {"token": token, "response": "CANCEL"})["outcome"])
        self.assert_refunded(w, paid[w])

        self.step("S：不回复；截止快进到过去，链接拒绝回复（读时判定），等截止任务（每小时第 5 分）自动取消")
        self.fast_forward(
            f"UPDATE delivery_delay_notice SET consent_deadline_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE) WHERE order_no = '{self.q(s)}' AND seq = 2",
            s,
        )
        s_token = self.order_token(email, f"Action needed: your order {s}")
        status, _ = stranger.request("POST", LINK, {"token": s_token, "response": "CONSENT"}, check=False)
        self.check("过截止不能再回复", 409, status)
        self.wait(lambda: self.notice(s, 2)["response"] == "EXPIRED", CONSENT_WAIT, "截止任务结算", interval=20)
        self.assert_refunded(s, paid[s])
        n = self.wait(lambda: self.mails_with(email, "has been canceled"), 120, "自动取消邮件", interval=3)
        self.check("收到自动取消邮件", True, n >= 1)

        self.step("后台：订单详情的 FTC 延迟通知记录")
        for o, expected in ((w, ["CONSENTED", "DECLINED"]), (s, ["CONSENTED", "AUTO_CANCELED"])):
            rows = self.admin.get(f"/api/admin/v1/fulfillment/orders/{o}/delay-notices")
            self.check(f"{o} 每次通知的状态", expected, [r["outcome"] for r in rows])

    def mails_with(self, email: str, subject_part: str) -> int:
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            msgs = json.loads(r.read().decode()).get("messages") or []
        return sum(1 for m in msgs if subject_part in (m.get("Subject") or ""))


def main():
    p = argparse.ArgumentParser(description="迭代 6 切片 6C FTC 二次延迟演示（只用于 dev，不打印任何密钥与令牌）")
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--keep-risk-counters", action="store_true", help="不清理 Redis 付款风控计数键")
    args = p.parse_args()
    args.fast_label = False
    # 与 iteration-3.py 相同的守卫：不接受预演参数，只操作 dev（compose 项目 shop）
    args.rehearsal_project = args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = None
    demo = FtcDemo(args)
    print(f"开始时间（UTC）：{dt.datetime.now(dt.timezone.utc):%Y-%m-%d %H:%M}；全程最长约 90 分钟")
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.setup_catalog()
        demo.scenario_ftc()
        demo.consistency()
    except (DemoError, urllib.error.URLError, KeyError, TypeError, ValueError, IndexError) as e:
        print(f"\n演示中止：{type(e).__name__}: {e}", file=sys.stderr)
        return demo.report(aborted=True)
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
