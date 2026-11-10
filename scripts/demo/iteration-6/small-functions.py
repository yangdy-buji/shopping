#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""小功能收尾 F2 演示（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录与守卫：只操作 compose 项目 shop（dev）、密钥不打印。逐项 check，结尾输出项数，0 项算失败。

流程（商品与类目都是本次新建，数据带随机后缀，可重复执行，不碰 dev 现有商品；只用标准库）：
  1. 搜索按标签筛选：给在售产品打 plat.final_sale → 买家按标签搜到、分面出现；内部标签传了等于没传；后台商品列表按标签筛；撤标后搜不到
  2. WELCOME：新买家注册后收到一封欢迎邮件，没有促销内容
  3. 通知补齐：COUPON_NOTICE 邮件模板归 MARKETING、REFUND_FAILED 与 SUBMISSION_REVIEWED 模板存在。真实发送靠事件，dev 上不能安全触发，
     由集成测试 NotificationMailpitIntegrationTest 走真实 SMTP 覆盖
  4. 工单：心跳与在线状态切换、队列成员显示在线与技能、高峰档与分派参数在
  5. 规则打标增量：建规则后编辑产品，不跑定时任务标签就到；停用规则后再编辑标签撤掉
  6. 结算 changes：定义废弃后，结算第一次计算提示 EXT_ATTR_DROPPED（走真实购物车与结算）
  7. 扩展点：plat.final_sale 标的售后政策与加购判定行为不变，由现有集成测试保证，这里不重复

用法：

    scripts/demo/iteration-6/small-functions.py

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、DB_PASSWORD），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
TAGS = "/api/admin/v1/tags"
OFFERS = "/api/admin/v1/offers"
SEARCH = "/api/buyer/v1/catalog/search"
CS = "/api/admin/v1/cs"
CONFIGS = "/api/admin/v1/system/configs"
WAIT = 30


class SmallFunctionsDemo(it3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.undo = []
        self.demo_attr = f"plat.f2_{self.tag.lower()}"

    def must(self, item: str, ok: bool):
        """真实断言：进核对表（结尾统计项数），不满足立即中止（变更 iteration-5 #342）。"""
        self.check(item, "满足", "满足" if ok else "不满足", ok)
        if not ok:
            raise DemoError(item)

    def until(self, item: str, fn):
        deadline = time.time() + WAIT
        while time.time() < deadline:
            if fn():
                self.must(item, True)
                return
            time.sleep(1)
        self.must(item, False)

    def cleanup(self):
        for fn in reversed(self.undo):
            try:
                fn()
            except Exception as e:  # 清理失败不掩盖演示结果
                print(f"清理失败：{e}", file=sys.stderr)

    def search(self, query: str) -> dict:
        probe = self.buyer_probe()
        return probe.get(f"{SEARCH}?{query}")

    # ------------------------------------------------ 1

    def run_search_tags(self):
        self.step("1 搜索按标签筛选")
        o = self.admin.get(f"{OFFERS}/{self.kettle}")
        product = o["productId"]
        code = "plat.final_sale"
        words = urllib.parse.quote(f"Demo Kettle {self.tag}")
        path = f"{TAGS}/entities/PRODUCT/{product}"
        self.admin.post(path, {"code": code})
        self.undo.append(lambda: self.admin.request("DELETE", f"{path}/{code}", check=False))

        def hit():
            r = self.search(f"q={words}&tag={code}&size=48")
            return any(i["productId"] == product for i in r.get("items") or [])

        self.until("打标后买家按标签搜到（EntityTagChanged 增量）", hit)
        r = self.search(f"q={words}&size=48")
        self.must("标签分面出现", any(f.get("key") == "tag" for f in r.get("facets") or []))
        internal = self.search(f"q={words}&tag=plat.oversize&size=48")
        self.must("内部标签传了等于没传", internal.get("total") == r.get("total"))
        listed = self.admin.get(f"{OFFERS}?tag={code}&size=50").get("items") or []
        self.must("后台商品列表按标签筛到", any(x["offerId"] == self.kettle for x in listed))
        self.admin.request("DELETE", f"{path}/{code}")
        self.until("撤标后按标签搜不到", lambda: not hit())

    # ------------------------------------------------ 2

    def mail(self, to: str, subject: str):
        q = urllib.parse.quote(f'to:"{to}"')
        with urllib.request.urlopen(f"{self.mailpit}/api/v1/search?query={q}", timeout=10) as r:
            for m in json.load(r).get("messages") or []:
                if subject in m.get("Subject", ""):
                    with urllib.request.urlopen(f"{self.mailpit}/api/v1/message/{m['ID']}", timeout=10) as d:
                        return json.load(d)
        return None

    def run_welcome(self):
        self.step("2 WELCOME")
        self.new_buyer("f2-welcome")
        email = f"demo3.f2-welcome.{self.tag.lower()}@example.test"
        self.until("注册后收到欢迎邮件", lambda: self.mail(email, "Your account is ready") is not None)
        text = self.mail(email, "Your account is ready").get("Text", "").lower()
        self.must("欢迎邮件没有促销内容", not any(w in text for w in ("% off", "coupon", "unsubscribe")))

    # ------------------------------------------------ 3

    def run_templates(self):
        self.step("3 通知补齐（模板与映射）")
        rows = self.sql(
            "SELECT template_code, category FROM notification_template WHERE channel = 'EMAIL' AND template_code IN "
            "('COUPON_NOTICE', 'REFUND_FAILED', 'SUBMISSION_REVIEWED')"
        )
        got = {r[0]: r[1] for r in rows}
        self.must("COUPON_NOTICE 邮件归 MARKETING", got.get("COUPON_NOTICE") == "MARKETING")
        self.must("REFUND_FAILED 邮件模板在", "REFUND_FAILED" in got)
        self.must("SUBMISSION_REVIEWED 邮件模板在", "SUBMISSION_REVIEWED" in got)

    # ------------------------------------------------ 4

    def run_cs(self):
        self.step("4 工单在线状态、技能与高峰档")
        status = self.admin.post(f"{CS}/presence/heartbeat").get("status")
        self.must("心跳返回当前状态", status in ("ONLINE", "AWAY", "OFFLINE"))
        self.undo.append(lambda: self.admin.put(f"{CS}/presence", {"status": status}))
        self.admin.put(f"{CS}/presence", {"status": "AWAY"})
        self.must("心跳不改回手动状态", self.admin.post(f"{CS}/presence/heartbeat").get("status") == "AWAY")
        code, r = self.admin.request("PUT", f"{CS}/presence", {"status": "SLEEPING"}, check=False)
        self.must("非法状态被拒", code == 400)
        self.admin.put(f"{CS}/presence", {"status": "ONLINE"})
        overview = self.admin.get(f"{CS}/settings")
        staff = (overview.get("staff") or [{}])[0].get("staffId")
        queue = (overview.get("queues") or [{}])[0].get("code")
        self.must("有可选坐席与队列", bool(staff and queue))
        before = self.admin.get(f"{CS}/settings/queues/{queue}/members")
        ids = [m["staffId"] for m in before]
        self.undo.append(lambda: self.admin.put(f"{CS}/settings/queues/{queue}/members", {"staffIds": ids}))
        self.admin.put(f"{CS}/settings/queues/{queue}/members", {"staffIds": list({*ids, staff})})
        self.admin.put(f"{CS}/settings/queues/{queue}/members/{staff}/skills", {"skills": ["INQUIRY"]})
        self.undo.append(
            lambda: self.admin.put(f"{CS}/settings/queues/{queue}/members/{staff}/skills", {"skills": []})
        )
        me = next(m for m in self.admin.get(f"{CS}/settings/queues/{queue}/members") if m["staffId"] == staff)
        self.must("成员显示技能", me.get("skills") == ["INQUIRY"])
        self.must("成员显示在线状态字段", "online" in me)
        for key in ("cs.sla.peak", "cs.assign.require-online", "cs.assign.online-window-minutes"):
            self.must(f"参数 {key} 在", bool(self.sql(f"SELECT 1 FROM sys_config WHERE config_key = '{key}'")))

    # ------------------------------------------------ 5

    def run_incremental_rules(self):
        self.step("5 规则打标增量")
        # 自建商品的类目：只影响本次演示建的两个商品
        o = self.admin.get(f"{OFFERS}/{self.kettle}")
        product = o["productId"]
        p = self.admin.get(f"/api/admin/v1/product-library/products/{product}")
        category = p.get("categoryId")
        code = "plat.lithium_battery"
        before = {r.get("ruleId") for r in self.admin.get(f"{TAGS}/rules")}
        rules = self.admin.post(
            f"{TAGS}/rules",
            {"code": code, "condition": {"categoryIds": [category], "brandIds": [], "compliance": []}, "enabled": True},
        )
        rule_id = next(r["ruleId"] for r in rules if r.get("ruleId") not in before)

        def has_tag():
            return any(t.get("code") == code for t in self.admin.get(f"{TAGS}/entities/PRODUCT/{product}"))

        def disable():
            current = next(r for r in self.admin.get(f"{TAGS}/rules") if r.get("ruleId") == rule_id)
            self.admin.post(
                f"{TAGS}/rules",
                {
                    "ruleId": rule_id,
                    "code": code,
                    "condition": current.get("condition"),
                    "enabled": False,
                    "expectedVersion": current.get("version"),
                },
            )
            self.admin.post(f"{TAGS}/rules/apply")

        self.undo.append(disable)
        self.admin.put(f"/api/admin/v1/product-library/products/{product}", self.product_edit(p))
        self.until("编辑产品后不跑定时任务标签就到", has_tag)
        disable()
        self.undo.pop()
        p = self.admin.get(f"/api/admin/v1/product-library/products/{product}")
        self.admin.put(f"/api/admin/v1/product-library/products/{product}", self.product_edit(p))
        self.until("停用规则后再编辑，标签撤掉", lambda: not has_tag())

    @staticmethod
    def product_edit(p: dict) -> dict:
        """原样保存：只为触发 ProductChanged(EDITED)，内容不变。"""
        keep = (
            "version", "familyId", "type", "gtin", "brandId", "modelNumber", "title", "variantAttrs", "attrs",
            "mainImage", "detailHtml", "taxCode", "weightLb", "compliance", "shipRestriction",
            "bulletPoints", "inTheBox", "netContent",
        )
        return {k: p[k] for k in keep if k in p}

    # ------------------------------------------------ 6

    def run_checkout_changes(self):
        self.step("6 定义废弃后结算 changes 提示")
        offer = self.filter
        d = self.admin.post(
            f"{TAGS}/definitions",
            {
                "code": self.demo_attr,
                "kind": "ATTRIBUTE",
                "valueType": "ENUM",
                "enumValues": [{"value": "X", "label": "X"}],
                "targets": ["OFFER", "CART_ITEM", "ORDER_ITEM"],
                "writableBy": ["OPS", "BUYER"],
                "buyerVisible": True,
                "propagate": ["OFFER", "CART_ITEM", "ORDER_ITEM"],
            },
        )
        d = self.admin.post(f"{TAGS}/definitions/{self.demo_attr}/activate", {"expectedVersion": d["version"]})

        def deprecate_if_active():
            """中途中止时不留下 ACTIVE 的演示属性定义（验证修复 iteration-5 #598）。"""
            current = next(
                (x for x in self.admin.get(f"{TAGS}/definitions") if x.get("code") == self.demo_attr), None
            )
            if current and current.get("status") == "ACTIVE":
                self.admin.post(
                    f"{TAGS}/definitions/{self.demo_attr}/deprecate", {"expectedVersion": current["version"]}
                )

        self.undo.append(deprecate_if_active)
        self.admin.put(f"{TAGS}/offers/{offer}/attr-options", {"options": [{"code": self.demo_attr, "values": ["X"]}]})
        self.new_buyer("f2-attr")
        client = self.buyer
        addresses = client.get("/api/buyer/v1/addresses")
        address = (addresses[0].get("addressId") or addresses[0].get("id")) if addresses else None
        client.post("/api/buyer/v1/cart/items", {"offerId": offer, "quantity": "1", "extAttrs": {self.demo_attr: "X"}})
        cart = client.get("/api/buyer/v1/cart")
        # components 是按组件名为键的对象（同 iteration-3 / mail-templates）：按 values 迭代，结算用 cartItemId
        line = next(
            c["data"]["cartItemId"]
            for c in cart["components"].values()
            if c.get("type") == "line" and c["data"].get("offerId") == offer
        )
        self.admin.post(f"{TAGS}/definitions/{self.demo_attr}/deprecate", {"expectedVersion": d["version"]})
        body = {"source": "FROM_CART", "cartItemIds": [line]}
        if address:
            body["addressId"] = address
        session = client.post("/api/buyer/v1/checkout/sessions", body)
        text = json.dumps(session)
        self.must("结算第一次计算提示 EXT_ATTR_DROPPED", "EXT_ATTR_DROPPED" in text)
        self.must("提示用买家能看懂的文案", "no longer available" in text)


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.only = None
    demo = SmallFunctionsDemo(args)
    started = time.time()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.setup_catalog()
        demo.run_search_tags()
        demo.run_welcome()
        demo.run_templates()
        demo.run_cs()
        demo.run_incremental_rules()
        demo.run_checkout_changes()
    except DemoError as e:
        print(f"\n演示失败：{e}", file=sys.stderr)
        return 1
    finally:
        demo.cleanup()
    failed = [c for c in demo.checks if not c[4]]
    print(f"\n演示通过（{time.time() - started:.0f} 秒）：共核对 {len(demo.checks)} 项，{len(failed)} 项未通过")
    return 0 if demo.checks and not failed else 1


if __name__ == "__main__":
    sys.exit(main())
