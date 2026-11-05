#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""功能收尾 C 演示：标签与扩展属性、合规规则库与巡检、工单时限（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录与守卫：只操作 compose 项目 shop（dev）、密钥不打印。

流程（数据带随机后缀，可重复执行；只用标准库）：
  1. 定义：预置标签都在；带能力影响的定义，本人不能启用，第二名员工可以；能力变更双人复核；结束时废弃演示定义
  2. 打标：非法 code、不适用实体被拒；给在售 offer 打不可搜索 → 能力位物化、#338 勾选同口径；撤标恢复；批量打标汇总
  3. 规则库：内置规则是第 1 版；非法正则被拒；发布人不能复核；第二名员工发布（内容与上一版相同，不改变校验结果）
  4. 巡检：立即巡检、案件列表可读（不处置真实商品）
  5. 工单时限：队列与策略可读、CHAT P3 服务时间计时、节假日参数在、“已升级”筛选可用、待办卡片在（超时升级本身靠时间，由集成测试覆盖）

用法：

    scripts/demo/iteration-6/tags-rules-sla.py

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import secrets
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
TAGS = "/api/admin/v1/tags"
RULES = "/api/admin/v1/listing/rule-sets"
CASES = "/api/admin/v1/listing/inspection-cases"
CS = "/api/admin/v1/cs/settings"
PRESET_OPS_ROLE = "2"


class TagsRulesSlaDemo(it3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.second_account: str | None = None
        self.reviewer = None
        self.demo_code = f"plat.demo_{self.tag.lower()}"

    def must(self, item: str, ok: bool):
        """真实断言：进核对表（结尾统计项数），不满足立即中止（变更 iteration-5 #342）。"""
        self.check(item, "满足", "满足" if ok else "不满足", ok)
        if not ok:
            raise DemoError(item)

    def expect_code(self, client, method: str, path: str, body, code: str):
        status, r = client.request(method, path, body, check=False)
        self.must(f"{method} {path} 应返回 {code}：{status} {(r or {}).get('code')}", status >= 400 and (r or {}).get("code") == code)

    def preflight(self):
        self.step("环境检查")
        status, _ = self.admin.request("GET", f"{TAGS}/definitions", check=False)
        self.must("dev 已部署本切片（标签接口存在）", status != 404)

    def second_admin(self):
        """第二名员工：建号、绑定 TOTP、改初始密码（双人复核要两个人）。"""
        if self.reviewer:
            return self.reviewer
        email = f"demo-c-{self.tag.lower()}@example.test"
        created = self.admin.post(
            "/api/admin/v1/system/accounts",
            {"loginEmail": email, "name": f"Demo reviewer {self.tag}", "roleIds": [PRESET_OPS_ROLE]},
        )
        self.second_account = created["accountId"]
        client = it3.Client(it3.DEV["admin"], "/api/admin/v1/session")
        first = client.post("/api/admin/v1/auth/login", {"email": email, "password": created["initialPassword"]})
        client.post(
            "/api/admin/v1/auth/mfa/enroll",
            {"enrollToken": first["enrollToken"], "totp": it3.totp(first["totpSecret"])},
        )
        if client.get("/api/admin/v1/session").get("mustChangePassword"):
            client.post(
                "/api/admin/v1/auth/password",
                {"currentPassword": created["initialPassword"], "newPassword": "Demo-" + secrets.token_urlsafe(18)},
            )
        self.reviewer = client
        return client

    def cleanup(self):
        if self.second_account:
            self.admin.request("POST", f"/api/admin/v1/system/accounts/{self.second_account}/disable", check=False)

    # ------------------------------------------------ 1

    def definition(self, code: str):
        return next(d for d in self.admin.get(f"{TAGS}/definitions") if d["code"] == code)

    def run_definitions(self):
        self.step("1 定义与双人复核")
        codes = {d["code"]: d for d in self.admin.get(f"{TAGS}/definitions")}
        for code in ("plat.no_search", "plat.no_cart", "plat.not_sellable", "plat.hide_price", "plat.oversize", "plat.packing_slip", "plat.final_sale"):
            self.must(f"预置定义 {code}", code in codes and codes[code]["status"] == "ACTIVE")
        self.expect_code(
            self.admin,
            "POST",
            f"{TAGS}/definitions",
            {"code": "seller.1.x", "kind": "TAG", "valueType": "BOOL", "targets": ["OFFER"], "writableBy": ["OPS"]},
            "CONFIG_EXT_INVALID",
        )
        d = self.admin.post(
            f"{TAGS}/definitions",
            {
                "code": self.demo_code,
                "kind": "TAG",
                "valueType": "BOOL",
                "targets": ["OFFER"],
                "writableBy": ["OPS"],
                "capabilities": {"SHOW_PRICE": False},
            },
        )
        self.must("新建定义是草稿", d["status"] == "DRAFT")
        path = f"{TAGS}/definitions/{self.demo_code}"
        self.expect_code(self.admin, "POST", f"{path}/activate", {"expectedVersion": d["version"]}, "CONFIG_EXT_SAME_REVIEWER")
        reviewer = self.second_admin()
        d = reviewer.post(f"{path}/activate", {"expectedVersion": d["version"]})
        self.must("第二名员工启用", d["status"] == "ACTIVE")
        d = self.admin.post(f"{path}/capabilities", {"capabilities": {"CARTABLE": False}, "expectedVersion": d["version"]})
        self.must("能力变更待复核", bool(d.get("pendingCapabilities")))
        self.expect_code(self.admin, "POST", f"{path}/capabilities/approve", {"expectedVersion": d["version"]}, "CONFIG_EXT_SAME_REVIEWER")
        d = reviewer.post(f"{path}/capabilities/reject", {"expectedVersion": d["version"]})
        self.must("驳回后没有待复核", not d.get("pendingCapabilities"))
        d = self.admin.post(f"{path}/deprecate", {"expectedVersion": d["version"]})
        self.must("演示定义已废弃", d["status"] == "DEPRECATED")
        d = self.admin.post(f"{path}/retire", {"expectedVersion": d["version"]})
        self.must("没有存量的演示定义可退役", d["status"] == "RETIRED")

    # ------------------------------------------------ 2

    def run_tags(self):
        self.step("2 打标与物化")
        page = self.admin.get("/api/admin/v1/offers?status=ON_SHELF&size=1")
        items = page.get("items") or []
        if not items:
            print("  dev 没有在售 offer，跳过打标")
            return
        offer = items[0]["offerId"]
        path = f"{TAGS}/entities/OFFER/{offer}"
        before = self.admin.get(f"/api/admin/v1/offers/{offer}")
        self.expect_code(self.admin, "POST", path, {"code": "plat.free_text"}, "PRODUCT_TAG_NOT_ALLOWED")
        self.expect_code(self.admin, "POST", path, {"code": "plat.delivery_note"}, "PRODUCT_TAG_NOT_ALLOWED")
        already = before.get("notSearchable")
        if already:
            print("  这个 offer 已不可搜索，不改它")
            return
        try:
            tags = self.admin.post(path, {"code": "plat.no_search"})
            self.must("打上不可搜索", any(t["code"] == "plat.no_search" for t in tags))
            self.must("能力位物化（编辑页同口径）", self.admin.get(f"/api/admin/v1/offers/{offer}")["notSearchable"] is True)
        finally:
            tags = self.admin.request("DELETE", f"{path}/plat.no_search", check=False)[1]
        self.must("撤标恢复", self.admin.get(f"/api/admin/v1/offers/{offer}")["notSearchable"] is False)
        self.must("撤标后列表为空或无此标", not any(t["code"] == "plat.no_search" for t in (tags or [])))
        batch = self.admin.post(
            f"{TAGS}/batch",
            {"batchNo": f"demo-{self.tag}", "entityType": "OFFER", "entityIds": ["1"], "code": "plat.oversize"},
        )
        self.must("批量打标单个失败不影响整体（offer 1 不存在）", batch["failed"] == 1 and batch["succeeded"] == 0)

    # ------------------------------------------------ 3

    def run_rules(self):
        self.step("3 规则库版本化发布")
        sets = self.admin.get(RULES)
        published = [s for s in sets if s["status"] == "PUBLISHED"]
        self.must("恰有一个已发布版本", len(published) == 1)
        self.must("规则里有内置词表", any(r["code"] == "builtin.prohibited" for r in published[0]["content"]["rules"]))
        self.expect_code(
            self.admin,
            "POST",
            RULES,
            {"content": {"rules": [{"code": "x", "kind": "PROHIBITED", "matchType": "REGEX", "pattern": "("}]}},
            "PRODUCT_RULESET_INVALID",
        )
        draft = self.admin.post(RULES, {"note": f"demo {self.tag}"})
        self.must("新草稿复制当前版本", draft["status"] == "DRAFT" and draft["content"] == published[0]["content"])
        r = self.admin.post(f"{RULES}/{draft['id']}/submit", {"expectedVersion": draft["version"]})
        self.must("提交后待复核", r["status"] == "PENDING_REVIEW")
        self.expect_code(self.admin, "POST", f"{RULES}/{r['id']}/approve", {"expectedVersion": r["version"]}, "PRODUCT_RULESET_SAME_REVIEWER")
        done = self.second_admin().post(f"{RULES}/{r['id']}/approve", {"expectedVersion": r["version"]})
        self.must("第二名员工发布", done["status"] == "PUBLISHED" and done["reviewedBy"] != done["submittedBy"])
        now = self.admin.get(RULES)
        self.must("旧版本被替代、仍恰有一个已发布", sum(1 for s in now if s["status"] == "PUBLISHED") == 1)

    # ------------------------------------------------ 4

    def run_inspection(self):
        self.step("4 已上架商品巡检")
        scan = self.admin.post(f"{CASES}/scan", {})
        self.must("立即巡检返回新开案件数", isinstance(scan.get("opened"), int))
        page = self.admin.get(f"{CASES}?status=OPEN")
        self.must("案件列表可读", "items" in page)
        print(f"  新开 {scan['opened']} 个，待处理 {page['total']} 个（演示不处置真实商品）")
        self.expect_code(self.admin, "POST", f"{CASES}/1/delist", {"expectedVersion": 0, "note": "x"}, "PRODUCT_INSPECTION_NOT_FOUND")

    # ------------------------------------------------ 5

    def run_sla(self):
        self.step("5 工单时限与分派")
        o = self.admin.get(CS)
        self.must("队列可读", any(q["code"] == "GENERAL" for q in o["queues"]))
        chat = [p for p in o["policies"] if p["queueCode"] == "GENERAL" and p["channel"] == "CHAT"]
        self.must("在线聊天 P3 按服务时间计时", bool(chat) and chat[0]["businessHoursOnly"] is True)
        configs = {c["key"]: c for c in self.admin.get("/api/admin/v1/system/configs")}
        self.must("节假日表在参数里", "2026-12-25" in configs["cs.sla.holidays"]["value"])
        self.must("再升级间隔在参数里", configs["cs.sla.re-escalate-minutes"]["value"].isdigit())
        self.must("已升级筛选可用", "items" in self.admin.get("/api/admin/v1/cs/cases?sla=ESCALATED"))
        dash = self.admin.get("/api/admin/v1/dashboard")
        self.must("工作台有升级工单与巡检待办卡片", {"CASE_ESCALATED", "INSPECTION_CASE_OPEN"} <= {t["type"] for t in dash["todos"]})


def main():
    p = argparse.ArgumentParser(description="功能收尾 C 演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.only = None
    demo = TagsRulesSlaDemo(args)
    started = time.time()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.run_definitions()
        demo.run_tags()
        demo.run_rules()
        demo.run_inspection()
        demo.run_sla()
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
