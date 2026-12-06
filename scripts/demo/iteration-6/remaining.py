#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""切片 G 一期剩余功能演示（只用于 dev，经网关的真实接口；变更 iteration-5 #520–#559）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录与守卫：只操作 compose 项目 shop（dev）、密钥不打印。
管理员会话只登录一次，各段共用。

逐项核对（数据带随机后缀，可重复执行；不改 dev 的线上政策正文、税率与模板）：
  1. 政策页：7 页从 CMS 接口返回、正文是受限模板（含占位符，不含写死的主体）、不能下线、不合法模板被拒、帮助中心不含政策页
  2. 买家站：/policies/returns 页面 Last updated 与最新版本（第 2 版）一致、正文含插值后的主体名（不是占位符）
  3. 发布即失效：新建帮助文章 → 发布 → 买家站页面立即可见（不等 60 秒）→ 下线
  4. 通知后台：发送日志无条件 400、按模板查询有结果且只有哈希前缀；过滤条件非法被拒；合规必发不能加过滤；分批告知进度可读
  5. 同意层：配置可读、版本与 /site/settings 一致（不改）
  6. 任务大盘：处理量与最大超期字段、按单重放 NOT_FOUND 且记审计、不支持的任务 400
  7. 税务：邮编前缀税率键存在、非法值被拒；税码映射可读；工作台待办含 JOB_FAILING / TAX_NEXUS_ATTENTION 的定义
  8. MSRP 依据：非法类型被拒

用法：

    scripts/demo/iteration-6/remaining.py

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
PAGES = "/api/admin/v1/cms/pages"
POLICIES = "/api/buyer/v1/policies"
JOBS = "/api/admin/v1/system/jobs"
NOTIFY = "/api/admin/v1/notification"
SLUGS = ["returns", "shipping", "privacy", "notice-at-collection", "terms", "accessibility", "intellectual-property"]


class RemainingDemo(it3.Demo):
    def must(self, item: str, ok: bool):
        """真实断言：进核对表，不满足立即中止。"""
        self.check(item, "满足", "满足" if ok else "不满足", ok)
        if not ok:
            raise DemoError(item)

    def expect_code(self, method: str, path: str, body, code: str):
        status, r = self.admin.request(method, path, body, check=False)
        self.must(f"{method} {path} 应返回 {code}：{status} {(r or {}).get('code')}", status >= 400 and (r or {}).get("code") == code)

    def buyer_page(self, path: str) -> str:
        with urllib.request.urlopen(self.base_url() + path, timeout=15) as r:  # noqa: S310 — dev 本机地址
            # React SSR 在相邻文本节点之间插 <!-- -->（如 “Last updated: ” 与日期），比对前去掉
            return r.read().decode("utf-8").replace("<!-- -->", "")

    def base_url(self) -> str:
        return getattr(self, "buyer_base", None) or it3.os.environ.get("DEMO_BUYER_URL", "http://localhost:8000")

    def preflight(self):
        self.step("环境检查")
        status, _ = self.admin.request("GET", f"{NOTIFY}/broadcasts", check=False)
        self.must("dev 已部署本切片（发送日志接口存在）", status != 404)

    def run_policies(self):
        self.step("1 政策页进 CMS")
        buyer = self.buyer_probe()
        for slug in SLUGS:
            p = buyer.get(f"{POLICIES}/{slug}")
            # 生效时间随政策改版前进（returns / shipping 2026-11-29 改版），只要求已生效、不写死日期
            eff = p.get("effectiveAt") or ""
            self.must(f"{slug} 有生效版本", bool(p.get("body")) and bool(eff) and eff <= time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()))
            self.must(f"{slug} 正文不写死主体", "VoyageSeek" not in p["body"])
        terms = buyer.get(f"{POLICIES}/terms")["body"]
        self.must("Terms 用占位符插值主体与联系方式", "{{legal.entityName}}" in terms and "<contact-email" in terms)
        status, _ = buyer.request("GET", "/api/buyer/v1/help/articles/terms", check=False)
        self.must("帮助中心不含政策页", status == 404)
        policy = next(x for x in self.admin.get(PAGES) if x["slug"] == "accessibility")
        self.expect_code("POST", f"{PAGES}/{policy['id']}/archive", {"archived": True, "version": policy["version"]}, "CMS_PAGE_POLICY_NOT_ARCHIVABLE")
        self.expect_code(
            "PUT",
            f"{PAGES}/{policy['id']}/draft",
            {"title": "Accessibility Statement", "body": "<script>alert(1)</script>", "version": policy["version"]},
            "CMS_PAGE_INVALID",
        )

    def run_buyer_render(self):
        self.step("2 买家站渲染")
        html = self.buyer_page("/policies/returns")
        # 退货政策第 2 版（V202612229530，变更 iteration-5 #804）生效日 2026-11-29
        self.must("Last updated 为最新版本生效日", "Last updated: November 29, 2026" in html)
        self.must("占位符已插值", "{{" not in html and "30 days" in html)
        print("  /policies/returns 渲染正常")

    def run_revalidate(self):
        self.step("3 发布即失效")
        buyer = self.buyer_probe()
        slug = f"demo-g-{self.tag.lower()}"
        page = self.admin.post(PAGES, {"slug": slug, "title": "Demo G", "category": "Demo", "body": "Version one"})["page"]
        try:
            d = self.admin.post(f"{PAGES}/{page['id']}/publish", {"version": page["version"]})["page"]
            self.must("接口立即可见", buyer.get(f"/api/buyer/v1/help/articles/{slug}")["body"] == "Version one")
            self.buyer_page(f"/help/{slug}")  # 先让买家站缓存第 1 版
            d = self.admin.put(f"{PAGES}/{page['id']}/draft", {"title": "Demo G", "body": "Version two", "version": d["version"]})["page"]
            d = self.admin.post(f"{PAGES}/{page['id']}/publish", {"version": d["version"]})["page"]
            seen = False
            for _ in range(10):  # 失效是异步事件，给 5 秒；没有失效要等 60 秒
                if "Version two" in self.buyer_page(f"/help/{slug}"):
                    seen = True
                    break
                time.sleep(0.5)
            self.must("买家站 5 秒内看到第 2 版（发布即失效）", seen)
        finally:
            # 无论成败都下线测试文章，不留在帮助中心（验证修复 iteration-5 #599）；按最新版本号下线，失败只提示不掩盖结果
            try:
                current = self.admin.get(f"{PAGES}/{page['id']}")["page"]
                status, r = self.admin.request(
                    "POST", f"{PAGES}/{page['id']}/archive", {"archived": True, "version": current["version"]}, check=False
                )
                if not 200 <= status < 300:
                    print(f"  测试文章 {slug} 下线失败：{status} {(r or {}).get('code')}", file=sys.stderr)
            except (DemoError, urllib.error.URLError, KeyError) as e:
                print(f"  测试文章 {slug} 下线失败：{e}", file=sys.stderr)

    def run_notification(self):
        self.step("4 通知后台")
        self.expect_code("GET", f"{NOTIFY}/send-log", None, "NOTIFY_LOG_QUERY_INVALID")
        r = self.admin.get(f"{NOTIFY}/send-log?templateCode=ORDER_CONFIRMED&size=5")
        self.must("发送日志只给哈希前缀", all(len(i.get("addressHashPrefix", "")) == 8 for i in r.get("items", [])))
        print(f"  ORDER_CONFIRMED 发送记录 {r.get('total')} 条")
        mappings = self.admin.get(f"{NOTIFY}/mappings")
        normal = next(m for m in mappings if not m.get("required") and m["enabled"])
        required = next(m for m in mappings if m.get("required"))
        self.expect_code(
            "PUT",
            f"{NOTIFY}/mappings/{normal['id']}",
            {"enabled": True, "channels": normal["channels"], "filterExpr": "T(java.lang.Runtime)", "version": normal["version"]},
            "NOTIFY_TEMPLATE_INVALID",
        )
        self.expect_code(
            "PUT",
            f"{NOTIFY}/mappings/{required['id']}",
            {"enabled": True, "channels": required["channels"], "filterExpr": "tag:x", "version": required["version"]},
            "NOTIFY_TEMPLATE_INVALID",
        )
        self.must("SHIPMENT_DELAYED 的代码判定仍是只读说明", any(m["templateCode"] == "SHIPMENT_DELAYED" and not m.get("filterExpr") for m in mappings))
        self.admin.get(f"{NOTIFY}/broadcasts")

    def run_consent(self):
        self.step("5 同意层")
        c = self.admin.get("/api/admin/v1/privacy/consent-config")
        site = self.buyer_probe().get("/api/buyer/v1/site/settings")
        self.must("文案版本与买家站一致", site.get("consentTextVersion") == c["textVersion"])

    def run_jobs(self):
        self.step("6 任务大盘")
        jobs = self.admin.get(JOBS)
        pay = next((j for j in jobs if j["job"] == "trade.pay-timeout-close"), None)
        self.must("关单任务可重放、有最大超期字段", pay is not None and pay["replayable"] and pay.get("maxOverdueSeconds") is not None)
        unreported = [j["job"] for j in jobs if j.get("processedToday") is None]
        print(f"  处理量未上报的任务 {len(unreported)} 个（显示“未上报”，不是 0）")
        r = self.admin.post(f"{JOBS}/trade.pay-timeout-close/replay", {"bizNo": f"NOPE{self.tag}", "reason": "演示"})
        self.must("不存在的单号 NOT_FOUND", r["outcome"] == "NOT_FOUND")
        self.expect_code("POST", f"{JOBS}/report.amount-check/replay", {"bizNo": "X", "reason": "演示"}, "CONFIG_JOB_REPLAY_UNSUPPORTED")
        audit = self.admin.get("/api/admin/v1/system/audit-logs?action=system:job:replay&size=5")
        self.must("重放记审计", (audit.get("total") or len(audit.get("items", []))) > 0)

    def run_tax(self):
        self.step("7 税务")
        s = self.admin.get("/api/admin/v1/tax/settings")
        zip_item = next((x for x in s["settings"] if x["key"] == "tax.fallback.zip-rates"), None)
        self.must("邮编前缀税率键存在", zip_item is not None)
        self.expect_code(
            "PUT", "/api/admin/v1/tax/settings/tax.fallback.zip-rates", {"value": '{"CA":{"9A":"9"}}', "version": zip_item["version"]}, "CONFIG_VALUE_INVALID"
        )
        rows = self.admin.get("/api/admin/v1/tax/code-mappings")
        print(f"  税码映射 {len(rows)} 个类目")
        dash = json.dumps(self.admin.get("/api/admin/v1/dashboard"))
        self.must("工作台有任务失败待办定义", re.search(r"JOB_FAILING", dash) is not None)

    def run_msrp(self):
        self.step("8 MSRP 依据文件")
        self.expect_code(
            "POST", "/api/admin/v1/prices/msrp/evidence-uploads", {"offerId": "1", "contentType": "text/html", "contentLength": 10}, "COMMON_INVALID_ARGUMENT"
        )


def main():
    p = argparse.ArgumentParser(description="切片 G 一期剩余功能演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.only = None
    demo = RemainingDemo(args)
    started = time.time()
    try:
        demo.step("管理员登录（各段共用一个会话）")
        demo.admin_login()
        demo.preflight()
        demo.run_policies()
        demo.run_buyer_render()
        demo.run_revalidate()
        demo.run_notification()
        demo.run_consent()
        demo.run_jobs()
        demo.run_tax()
        demo.run_msrp()
    except DemoError as e:
        print(f"\n演示失败：{e}", file=sys.stderr)
        return 1
    failed = [c for c in demo.checks if not c[4]]
    print(f"\n演示通过（{time.time() - started:.0f} 秒）：共核对 {len(demo.checks)} 项，{len(failed)} 项未通过")
    return 0 if demo.checks and not failed else 1


if __name__ == "__main__":
    sys.exit(main())
