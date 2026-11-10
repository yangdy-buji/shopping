#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""迭代 6 切片 6B 通知偏好、退订与弃购邮件演示（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录、Mailpit 与守卫：只操作 compose 项目 shop（dev）、数据库只读（SELECT）、密钥不打印。

流程（数据带随机后缀，可重复执行；只用标准库）：
  1. 买家注册时勾选“Email me deals”→ 偏好中心显示营销邮件已同意（ConsentChanged → 只读副本）；另一买家未勾选 → 未同意
  2. 偏好中心：关闭、打开立即生效（证据与抑制名单由集成测试核对）；短信项打开 400
  3. 弃购邮件：临时把开关打开、min-age 调为 PT1S（结束恢复），买家加购后等 worker 的 notification.abandoned-cart（每小时第 13 分，默认跳过，--with-job）→ Mailpit 收到一封：
     商品标题、UTM、无价格；页脚实体地址、退订与偏好链接；List-Unsubscribe 与 List-Unsubscribe-Post 头
  4. 一键退订（RFC 8058）：GET 不改变状态；无 Cookie、无 CSRF 的表单 POST 退订（重复无害）；篡改令牌 400；偏好中心显示已退订
  5. 邀评退出并入统一偏好：关闭“Review requests”后 /reviews/invitations 显示已退出

用法：

    scripts/demo/iteration-6/preferences.py              # 不等定时任务：1、2、5，以及无邮件时跳过的 3、4
    scripts/demo/iteration-6/preferences.py --with-job   # 等 worker 发弃购邮件（最长约 1 小时）并演示 3、4

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、DB_PASSWORD），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
PREFS = "/api/buyer/v1/account/notification-preferences"
CONFIGS = "/api/admin/v1/system/configs"


class PreferenceDemo(it3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.original: dict[str, str] = {}

    # ------------------------------------------------ 工具

    def preflight(self):
        self.step("环境检查")
        status, _ = self.buyer_probe().request("GET", PREFS, check=False)
        if status == 404:
            raise DemoError("dev 尚未部署通知偏好（404）：先合并并部署切片 6B")

    def register(self, label: str, marketing: bool):
        client = self.buyer_probe()
        email = f"demo6b.{label}.{self.tag.lower()}@example.test"
        sent = client.post("/api/buyer/v1/auth/otp/send", {"email": email})
        code = self.wait(lambda: self.otp_code(email), 30, "验证码邮件")
        client.post(
            "/api/buyer/v1/auth/otp/verify",
            {"challengeId": sent["challengeId"], "email": email, "code": code, "marketingEmailOptIn": marketing},
        )
        return client, email

    @staticmethod
    def item(prefs: dict, key: str) -> dict:
        return next(i for i in prefs["items"] if i["key"] == key)

    def set_config(self, key: str, value: str):
        c = next(c for c in self.admin.get(CONFIGS) if c["key"] == key)
        self.original.setdefault(key, c["value"])
        self.admin.put(f"{CONFIGS}/{key}", {"value": value, "version": c["version"], "reason": "iteration-6 preferences demo"})

    def restore_config(self):
        for key, value in self.original.items():
            c = next(c for c in self.admin.get(CONFIGS) if c["key"] == key)
            self.admin.put(f"{CONFIGS}/{key}", {"value": value, "version": c["version"], "reason": "iteration-6 preferences demo restore"})

    def mail_with_subject(self, email: str, subject_part: str):
        q = urllib.parse.quote(f'to:"{email}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            for m in json.loads(r.read().decode()).get("messages") or []:
                if subject_part in m["Subject"]:
                    return m["ID"]
        return None

    def mail_detail(self, message_id: str):
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/message/{message_id}", timeout=10) as r:
            body = json.loads(r.read().decode())
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/message/{message_id}/headers", timeout=10) as r:
            return body, json.loads(r.read().decode())

    # ------------------------------------------------ 场景

    def run_consent(self):
        self.step("1 注册同意 → 只读副本")
        self.buyer_in, self.email_in = self.register("in", True)
        self.buyer_out, _ = self.register("out", False)
        self.wait(lambda: self.item(self.buyer_in.get(PREFS), "MARKETING_EMAIL")["optedIn"] or None, 30, "同意副本")
        if self.item(self.buyer_out.get(PREFS), "MARKETING_EMAIL")["optedIn"]:
            raise DemoError("未勾选的买家不应是已同意")
        print("  勾选者：已同意；未勾选者：未同意")

    def run_center(self):
        self.step("2 偏好中心开关")
        prefs = self.buyer_in.put(f"{PREFS}/MARKETING_EMAIL", {"optedIn": False})
        if self.item(prefs, "MARKETING_EMAIL")["optedIn"]:
            raise DemoError("关闭后应立即生效")
        print("  关闭：立即生效")
        prefs = self.buyer_in.put(f"{PREFS}/MARKETING_EMAIL", {"optedIn": True})
        if not self.item(prefs, "MARKETING_EMAIL")["optedIn"]:
            raise DemoError("重新打开应生效")
        print("  打开：立即生效")
        status, body = self.buyer_in.request("PUT", f"{PREFS}/MARKETING_SMS", {"optedIn": True}, check=False)
        if status != 400:
            raise DemoError(f"短信项应不能打开：{status} {body}")
        print("  短信项打开 400 NOTIFY_PREFERENCE_NOT_AVAILABLE（Twilio 待外部）")

    def run_reviews(self):
        self.step("5 邀评退出并入统一偏好")
        self.buyer_in.put(f"{PREFS}/REVIEW_INVITATION_EMAIL", {"optedIn": False})
        if not self.buyer_in.get("/api/buyer/v1/reviews/invitations")["optedOut"]:
            raise DemoError("/reviews/invitations 应显示已退出")
        print("  偏好中心关闭后，评价页同样显示已退出")

    def pick_offer(self) -> str:
        """没给 --offer 时取 dev 上第一个在售的实物 offer；没有就明确报错（依赖已有在售商品）。"""
        items = self.admin.get("/api/admin/v1/offers?status=ON_SHELF&page=1&size=20")["items"]
        for o in items:
            if o.get("fulfillmentType") in (None, "PHYSICAL"):
                return o["offerId"]
        raise DemoError("dev 上没有在售的实物 offer：先跑其他演示建商品，或用 --offer 指定")

    def run_abandoned(self):
        self.step("3 弃购邮件（手动触发 worker 任务 notification.abandoned-cart）")
        self.set_config("notification.abandoned-cart.enabled", "true")
        self.set_config("notification.abandoned-cart.min-age", "PT1S")
        offer = self.args.offer or self.pick_offer()
        self.buyer_in.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": "1"})
        time.sleep(35)  # sys_config 在 worker 侧最多缓存 30 秒：等新的开关与 min-age 传播到 worker 再触发任务
        self.admin.post("/api/admin/v1/system/jobs/notification.abandoned-cart/run", {"reason": f"demo {self.tag}"})
        mail_id = self.wait(lambda: self.mail_with_subject(self.email_in, "left items in your cart"), 300, "弃购邮件")
        detail, headers = self.mail_detail(mail_id)
        text = detail.get("Text", "")
        for needle in ("utm_campaign=abandoned_cart", "/unsubscribe?token=", "/account/notifications", "Sheridan"):
            if needle not in text:
                raise DemoError(f"邮件缺少 {needle}")
        if "$" in text:
            raise DemoError("弃购邮件不应写价格")
        if headers.get("List-Unsubscribe-Post") != ["List-Unsubscribe=One-Click"]:
            raise DemoError(f"缺少 List-Unsubscribe-Post：{headers.get('List-Unsubscribe-Post')}")
        print("  邮件正文、页脚与退订头齐全")
        self.run_one_click(headers["List-Unsubscribe"][0])

    def run_one_click(self, header: str):
        self.step("4 一键退订（RFC 8058）")
        url = re.search(r"<([^>]+)>", header).group(1)
        with urllib.request.urlopen(url, timeout=10) as r:
            if json.loads(r.read().decode())["topic"] != "MARKETING_EMAIL":
                raise DemoError("落地信息不符")
        if not self.item(self.buyer_in.get(PREFS), "MARKETING_EMAIL")["optedIn"]:
            raise DemoError("GET 不应改变状态")
        print("  GET 不改变状态")
        for _ in range(2):
            req = urllib.request.Request(
                url, data=b"List-Unsubscribe=One-Click", headers={"Content-Type": "application/x-www-form-urlencoded"}, method="POST"
            )
            with urllib.request.urlopen(req, timeout=10) as r:
                if r.status != 200:
                    raise DemoError(f"一键退订 {r.status}")
        if self.item(self.buyer_in.get(PREFS), "MARKETING_EMAIL")["optedIn"]:
            raise DemoError("一键退订后应为未同意")
        print("  无 Cookie、无 CSRF 的 POST 两次：退订生效且幂等")
        bad = url.split("?")[0] + "?token=1.m.forged"
        try:
            urllib.request.urlopen(urllib.request.Request(bad, data=b"", method="POST"), timeout=10)
            raise DemoError("篡改令牌应被拒绝")
        except urllib.error.HTTPError as e:
            if e.code != 400:
                raise DemoError(f"篡改令牌应 400：{e.code}") from e
        print("  篡改令牌 400")


def main():
    p = argparse.ArgumentParser(description="迭代 6 切片 6B 通知偏好与退订演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--with-job", action="store_true", help="临时打开弃购开关，手动触发 worker 任务发邮件（结束恢复）")
    p.add_argument("--offer", help="--with-job 用：dev 上在售的 offer id（缺省取第一个在售实物）")
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.only = None
    demo = PreferenceDemo(args)
    started = time.time()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.run_consent()
        demo.run_center()
        if args.with_job:
            demo.run_abandoned()
        else:
            print("\n跳过 3、4（等定时任务）：加 --with-job；集成测试 NotificationPreferenceIntegrationTest 已覆盖")
        demo.run_reviews()
    except DemoError as e:
        print(f"\n演示失败：{e}", file=sys.stderr)
        return 1
    finally:
        demo.restore_config()
    print(f"\n演示通过（{time.time() - started:.0f} 秒）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
