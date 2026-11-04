#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""切片 U3 内容与后台配置演示（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录与守卫：只操作 compose 项目 shop（dev）、密钥不打印。

流程（数据带随机后缀，可重复执行；只用标准库）：
  1. 帮助中心：种子文章公开可读 → 新建草稿（买家 404）→ 发布（买家可见）→ 改版草稿不影响买家 → 发布第 2 版 → 下线 404（结束时下线演示文章）
  2. 定时任务：大盘列出 worker 登记的任务 → 留存清理不可手动 → 手动执行 promotion.coupon-expiry → worker 认领并成功 → 运行记录与审计
  3. 通知模板：非法变量被拒 → 营销页脚不能去掉退订链接 → 预览 → 事件映射列表（只读，不改 dev 的线上模板）
  4. 交易流程查看：5 种流程、付款时限当前值
  5. 税务配置：结构校验拒绝非法值、经济关联监控可读（不改任何税务参数）
  6. 价格治理与商品巡检：MSRP 核验队列、发品指标可读

用法：

    scripts/demo/iteration-6/admin-pages.py

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
PAGES = "/api/admin/v1/cms/pages"
HELP = "/api/buyer/v1/help/articles"
JOBS = "/api/admin/v1/system/jobs"
NOTIFY = "/api/admin/v1/notification"
MANUAL_JOB = "promotion.coupon-expiry"


class AdminPagesDemo(it3.Demo):
    def must(self, item: str, ok: bool):
        """真实断言：进核对表（结尾统计项数），不满足立即中止（变更 iteration-5 #342）。"""
        self.check(item, "满足", "满足" if ok else "不满足", ok)
        if not ok:
            raise DemoError(item)

    def expect_code(self, method: str, path: str, body, code: str):
        status, r = self.admin.request(method, path, body, check=False)
        self.must(f"{method} {path} 应返回 {code}：{status} {r}", not (status < 400 or (r or {}).get("code") != code))

    def preflight(self):
        self.step("环境检查")
        status, _ = self.admin.request("GET", PAGES, check=False)
        self.must("dev 尚未部署本切片（404）：先合并并部署切片 U3", not (status == 404))

    def run_help(self):
        self.step("1 帮助中心版本化发布")
        buyer = self.buyer_probe()
        slugs = [a["slug"] for a in buyer.get(HELP)]
        self.must(f"种子文章缺失：{slugs}", not ("return-an-item" not in slugs))
        print(f"  公开目录 {len(slugs)} 篇")
        slug = f"demo-{self.tag.lower()}"
        page = self.admin.post(PAGES, {"slug": slug, "title": "Demo article", "category": "Demo", "body": "Version one"})["page"]
        status, _ = buyer.request("GET", f"{HELP}/{slug}", check=False)
        self.must(f"草稿不应公开：{status}", not (status != 404))
        print("  草稿：买家 404")
        d = self.admin.post(f"{PAGES}/{page['id']}/publish", {"version": page["version"]})["page"]
        self.must("发布后买家应看到第 1 版", not (buyer.get(f"{HELP}/{slug}")["body"] != "Version one"))
        print("  发布：买家看到第 1 版")
        d = self.admin.put(f"{PAGES}/{page['id']}/draft", {"title": "Demo article", "body": "Version two", "version": d["version"]})["page"]
        self.must("草稿不应影响买家", not (buyer.get(f"{HELP}/{slug}")["body"] != "Version one"))
        d = self.admin.post(f"{PAGES}/{page['id']}/publish", {"version": d["version"]})["page"]
        live = buyer.get(f"{HELP}/{slug}")
        self.must(f"应为第 2 版：{live}", not (live["body"] != "Version two" or live["versionNo"] != 2))
        print("  改版：草稿不影响买家，发布后为第 2 版；第 1 版保留在历史")
        self.admin.post(f"{PAGES}/{page['id']}/archive", {"archived": True, "version": d["version"]})
        status, _ = buyer.request("GET", f"{HELP}/{slug}", check=False)
        self.must(f"下线后应 404：{status}", not (status != 404))
        print("  下线：买家 404")

    def run_jobs(self):
        self.step("2 定时任务大盘与手动执行")
        jobs = self.admin.get(JOBS)
        self.must("大盘为空：worker 启动后应登记任务", not (not jobs))
        print(f"  大盘 {len(jobs)} 个任务，超期 {sum(1 for j in jobs if j['overdue'])} 个")
        retention = next((j for j in jobs if j["job"] == "user.privacy-retention"), None)
        self.must("留存清理不应允许手动执行", not (retention and retention["manualAllowed"]))
        self.expect_code("POST", f"{JOBS}/user.privacy-retention/run", {"reason": "demo"}, "CONFIG_JOB_MANUAL_FORBIDDEN")
        print("  留存清理不可手动")
        run_id = self.admin.post(f"{JOBS}/{MANUAL_JOB}/run", {"reason": f"iteration-6 demo {self.tag}"})["runId"]

        def finished():
            items = self.admin.get(f"{JOBS}/runs?job={MANUAL_JOB}")["items"]
            r = next((i for i in items if i["id"] == run_id), None)
            return r if r and r["status"] not in ("PENDING", "RUNNING") else None

        run = self.wait(finished, 60, "worker 认领并执行")
        # 调度正好在跑时记 SKIPPED，属于预期结果
        self.must(f"手动执行结果：{run}", not (run["status"] not in ("SUCCEEDED", "SKIPPED")))
        print(f"  手动执行 {MANUAL_JOB}：{run['status']}，耗时 {run.get('durationMs')} ms")
        logs = self.admin.get("/api/admin/v1/system/audit-logs?action=system:job:run&page=1&size=20")
        self.must("审计日志缺少手动执行", not (not any(i["targetId"] == MANUAL_JOB for i in logs["items"])))
        print("  审计已记录")

    def run_templates(self):
        self.step("3 通知模板与映射（只校验，不改 dev 的线上模板）")
        templates = self.admin.get(f"{NOTIFY}/templates")
        print(f"  模板 {len(templates)} 个，事件映射 {len(self.admin.get(f'{NOTIFY}/mappings'))} 条")
        self.expect_code(
            "PUT",
            f"{NOTIFY}/templates/ORDER_SHIPPED/EMAIL/draft",
            {"subject": "x", "body": "{{notAVariable}}"},
            "NOTIFY_TEMPLATE_INVALID",
        )
        print("  未知变量被拒")
        self.expect_code(
            "PUT",
            f"{NOTIFY}/templates/MARKETING_EMAIL_FOOTER/EMAIL/draft",
            {"body": "Bye {{companyName}}"},
            "NOTIFY_TEMPLATE_INVALID",
        )
        print("  营销页脚去掉退订链接被拒")
        preview = self.admin.post(f"{NOTIFY}/templates/ORDER_SHIPPED/EMAIL/preview", {"subject": "S", "body": "Order {{orderNo}}"})
        self.must(f"预览：{preview}", not ("[orderNo]" not in preview["body"]))
        print("  预览按示例变量渲染")

    def run_flows(self):
        self.step("4 交易流程查看")
        flows = self.admin.get("/api/admin/v1/system/flows")
        types = [f["orderFlowType"] for f in flows]
        self.must(f"应有 5 种流程：{types}", not (len(types) != 5))
        wait_pay = next(s for s in flows[0]["stages"] if s["code"] == "WAIT_PAY")
        timeout = next(t for t in wait_pay["timeouts"] if t["configKey"] == "trade.pay-timeout")
        print(f"  {', '.join(types)}；付款时限当前值 {timeout['currentValue']}")

    def run_tax(self):
        self.step("5 税务配置（只校验，不改税务参数）")
        settings = self.admin.get("/api/admin/v1/tax/settings")
        reg = next(s for s in settings["settings"] if s["key"] == "tax.registered-states")
        self.expect_code(
            "PUT",
            "/api/admin/v1/tax/settings/tax.registered-states",
            {"value": '[{"state":"new jersey"}]', "version": reg["version"]},
            "CONFIG_VALUE_INVALID",
        )
        print(f"  结构校验生效；Stripe Tax {'开' if settings['stripeEnabled'] else '关'}")
        nexus = self.admin.get("/api/admin/v1/tax/nexus")
        print(f"  经济关联监控 {nexus['from']} 至 {nexus['to']}，{len(nexus['rows'])} 个州")

    def run_price_and_inspection(self):
        self.step("6 价格治理与商品巡检（只读）")
        print(f"  待核验 MSRP {self.admin.get('/api/admin/v1/prices/msrp/pending')['total']} 条")
        m = self.admin.get("/api/admin/v1/listing/metrics?days=30")
        print(f"  发品渠道 {len(m['channels'])} 个，规则命中 {len(m['topIssues'])} 种")


def main():
    p = argparse.ArgumentParser(description="切片 U3 内容与后台配置演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.only = None
    demo = AdminPagesDemo(args)
    started = time.time()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.preflight()
        demo.run_help()
        demo.run_jobs()
        demo.run_templates()
        demo.run_flows()
        demo.run_tax()
        demo.run_price_and_inspection()
    except DemoError as e:
        print(f"\n演示失败：{e}", file=sys.stderr)
        return 1
    failed = [c for c in demo.checks if not c[4]]
    print(f"\n演示通过（{time.time() - started:.0f} 秒）：共核对 {len(demo.checks)} 项，{len(failed)} 项未通过")
    return 0 if demo.checks and not failed else 1


if __name__ == "__main__":
    sys.exit(main())
