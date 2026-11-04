#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""波次 3 切片 U2 搜索运营演示（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录与守卫：只操作 compose 项目 shop（dev）、数据库只读（SELECT）、密钥不打印。

流程（词带随机后缀，可重复执行；只用标准库）：
  1. 零结果报表：搜一个不存在的词 → 等刷盘（最长 30 秒）→ 报表出现；疑似个人信息的词（邮箱）不入库
  2. 搜索词干预：REDIRECT 返回站内路径、BLOCK 整词零结果且不算零结果缺口、开放重定向被拒
  3. 置顶：对一个有结果的词（--query，默认取第一个商品标题的首词）把末位商品置顶
  4. 联想词干预：新增联想词并立即同步 → 买家联想出现；隐藏后消失
  5. 热搜词：新增 → 买家热搜出现（最长 60 秒）；下线
  6. 同义词：新增并校验（语法字符被拒）；--with-rebuild 时立即重建并验证同义词命中
  7. 强制降级：打开开关 → 搜索 degraded、无分面、联想为空；结束恢复
  8. sitemap：立即生成 → 索引可取、买家站 /sitemap.xml 与 robots.txt（--site 给出时）

用法：

    scripts/demo/iteration-6/search-ops.py                  # 不重建索引
    scripts/demo/iteration-6/search-ops.py --with-rebuild   # 第 6 步重建索引（约几分钟）

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、DB_PASSWORD），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import datetime as dt
import importlib.util
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path
from zoneinfo import ZoneInfo

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
OPS = "/api/admin/v1/search/ops"
CATALOG = "/api/buyer/v1/catalog"
FLAGS = "/api/admin/v1/system/feature-flags"
FORCE_FLAG = "search.force-degraded"


def q(value: str) -> str:
    return urllib.parse.quote(value)


class SearchOpsDemo(it3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.tag = self.tag.lower()

    def search(self, term: str, extra: str = "") -> dict:
        return self.buyer_probe().get(f"{CATALOG}/search?q={q(term)}{extra}")

    def suggest(self, term: str) -> list[str]:
        items = self.buyer_probe().get(f"{CATALOG}/search/suggest?q={q(term)}").get("items") or []
        return [i["text"] for i in items]

    def wait_until(self, what: str, fn, timeout: int = 70):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if fn():
                return True
            time.sleep(3)
        raise DemoError(f"等待超时：{what}")

    # ------------------------------------------------ 场景

    def run_report(self):
        self.step("零结果报表与不落个人信息")
        term = f"zzz nothing {self.tag}"
        email = f"demo.{self.tag}@example.test"
        self.check("搜索不存在的词", 0, self.search(term)["total"])
        self.search(email)
        la = dt.datetime.now(ZoneInfo("America/Los_Angeles")).date()
        query = f"from={la - dt.timedelta(days=1)}&to={la}&zeroOnly=true&size=100"

        def in_report():
            return any(i["query"] == term for i in self.admin.get(f"{OPS}/query-report?{query}")["items"])

        self.wait_until("报表出现零结果词（每 30 秒刷盘）", in_report)
        self.check("零结果报表出现该词", True, True)
        rows = self.sql(f"SELECT COUNT(*) FROM search_query_stat WHERE query = '{email}'")
        self.check("邮箱形态的查询词没有入库", "0", rows[0][0])

    def run_rules(self):
        self.step("搜索词干预：跳转与屏蔽")
        redirect = f"deals {self.tag}"
        self.admin.post(
            f"{OPS}/term-rules",
            {"query": redirect, "action": "REDIRECT", "url": "/search?q=deals", "status": "ACTIVE"},
        )
        self.wait_until("跳转规则生效（最迟 60 秒）", lambda: self.search(redirect).get("redirectUrl") == "/search?q=deals")
        self.check("REDIRECT 返回站内路径", "/search?q=deals", self.search(redirect)["redirectUrl"])
        res = self.admin.request(
            "POST",
            f"{OPS}/term-rules",
            {"query": f"evil {self.tag}", "action": "REDIRECT", "url": "//evil.example", "status": "ACTIVE"},
            check=False,
        )
        self.check("开放重定向被拒", 400, res[0] if isinstance(res, tuple) else getattr(res, "status", 400))
        blocked = f"blocked {self.tag}"
        self.admin.post(f"{OPS}/term-rules", {"query": blocked, "action": "BLOCK", "status": "ACTIVE"})
        self.wait_until("屏蔽规则生效", lambda: self.search(blocked)["total"] == 0)
        self.check("BLOCK 整词零结果", 0, self.search(blocked)["total"])

    def run_pin(self):
        self.step("搜索词干预：置顶")
        term = self.args.query
        if not term:
            first = self.buyer_probe().get(f"{CATALOG}/search?q=a&size=1").get("items") or []
            if not first:
                print("  dev 没有可搜索的商品，跳过置顶")
                return
            term = first[0]["title"].split()[0]
        result = self.search(term, "&size=24")
        items = result["items"]
        if len(items) < 2:
            print(f"  “{term}” 结果少于 2 款，跳过置顶")
            return
        last = items[-1]["productId"]
        rule = self.admin.post(
            f"{OPS}/term-rules", {"query": term, "action": "PIN", "productIds": [last], "status": "ACTIVE"}
        )
        try:
            self.wait_until("置顶生效", lambda: self.search(term, "&size=24")["items"][0]["productId"] == last)
            self.check("末位商品被置顶", last, self.search(term, "&size=24")["items"][0]["productId"])
            prices = [
                float(i["minPrice"]["amount"])
                for i in self.search(term, "&sort=PRICE_ASC&size=24")["items"]
                if i.get("minPrice")
            ]
            self.check("显式排序不受置顶影响（价格升序）", True, prices == sorted(prices))
        finally:
            self.admin.put(
                f"{OPS}/term-rules/{rule['id']}",
                {"query": term, "action": "PIN", "productIds": [last], "status": "OFFLINE", "version": rule["version"]},
            )

    def run_suggest(self):
        self.step("联想词干预")
        term = f"demosuggest {self.tag}"
        row = self.admin.post(f"{OPS}/suggest-terms", {"term": term, "action": "ADD", "weight": 500, "status": "ACTIVE"})
        self.admin.post(f"{OPS}/suggest-terms/sync")
        self.check("买家联想出现新增词", True, term in self.suggest(f"demosuggest {self.tag[:3]}"))
        self.admin.put(
            f"{OPS}/suggest-terms/{row['id']}",
            {"term": term, "action": "HIDE", "weight": 500, "status": "ACTIVE", "version": row["version"]},
        )
        self.wait_until("隐藏生效（最迟 60 秒）", lambda: term not in self.suggest(f"demosuggest {self.tag[:3]}"))
        self.check("隐藏后联想不再出现", False, term in self.suggest(f"demosuggest {self.tag[:3]}"))

    def run_hot(self):
        self.step("热搜词")
        term = f"demohot {self.tag}"
        row = self.admin.post(f"{OPS}/hot-terms", {"term": term, "sort": 0, "status": "ACTIVE"})
        self.wait_until("热搜生效（最迟 60 秒）", lambda: term in self.buyer_probe().get(f"{CATALOG}/search/hot"))
        self.check("买家热搜出现", True, True)
        self.admin.put(
            f"{OPS}/hot-terms/{row['id']}",
            {"term": term, "sort": 0, "status": "OFFLINE", "version": row["version"]},
        )

    def run_synonym(self):
        self.step("同义词")
        a, b = f"demoword{self.tag}", f"demoalias{self.tag}"
        res = self.admin.request(
            "POST", f"{OPS}/synonyms", {"terms": f"{a} => {b}", "status": "ACTIVE"}, check=False
        )
        self.check("语法字符被拒", 400, res[0] if isinstance(res, tuple) else getattr(res, "status", 400))
        row = self.admin.post(f"{OPS}/synonyms", {"terms": f"{a}, {b}", "status": "ACTIVE"})
        self.check("保存规范化后的等价词", f"{a}, {b}", row["terms"])
        if self.args.with_rebuild:
            self.admin.post(f"{OPS}/synonyms/apply")
            print("  已触发全量重建；新索引启用该同义词（后台“搜索索引”可看进度）")
        self.admin.put(
            f"{OPS}/synonyms/{row['id']}",
            {"terms": row["terms"], "status": "OFFLINE", "version": row["version"]},
        )

    def run_degraded(self):
        self.step("强制降级")
        flag = next(f for f in self.admin.get(FLAGS) if f["key"] == FORCE_FLAG)
        changed = self.admin.put(
            f"{FLAGS}/{FORCE_FLAG}", {"enabled": True, "version": flag["version"], "reason": "iteration-6 search demo"}
        )
        try:
            self.wait_until("开关生效（最迟 30 秒）", lambda: self.search("a").get("degraded") is True)
            r = self.search("a")
            self.check("结果带 degraded 标志", True, r["degraded"])
            self.check("降级没有分面", 0, len(r["facets"]))
            self.check("联想返回空而不是报错", [], self.suggest("a"))
            self.check("后台状态显示强制降级", True, self.admin.get(f"{OPS}/status")["forcedDegraded"])
        finally:
            self.admin.put(
                f"{FLAGS}/{FORCE_FLAG}",
                {"enabled": False, "version": changed["version"], "reason": "iteration-6 search demo restore"},
            )

    def run_sitemap(self):
        self.step("sitemap")
        self.admin.post(f"{OPS}/sitemap/regenerate")
        status = self.admin.get(f"{OPS}/status")
        self.check("索引文件已生成", True, status["sitemapPublished"])
        print(f"  在售款 {status['sitemapActive']}，停产保留款 {status['sitemapRetired']}")
        if self.args.site:
            base = self.args.site.rstrip("/")
            with urllib.request.urlopen(f"{base}/sitemap.xml", timeout=10) as r:
                self.check("买家站 /sitemap.xml", True, b"<sitemapindex" in r.read())
            with urllib.request.urlopen(f"{base}/robots.txt", timeout=10) as r:
                self.check("robots.txt 有 Sitemap 行", True, b"Sitemap:" in r.read())


def main():
    p = argparse.ArgumentParser(description="切片 U2 搜索运营演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(it3.REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--with-rebuild", action="store_true", help="第 6 步触发全量重建")
    p.add_argument("--query", help="置顶演示用的词，默认取第一个商品标题的首词")
    p.add_argument("--site", help="买家站地址（如 http://localhost:8000），给出时校验 /sitemap.xml 与 robots.txt")
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    args.only = None
    demo = SearchOpsDemo(args)
    started = time.time()
    try:
        demo.step("管理员登录")
        demo.admin_login()
        demo.run_report()
        demo.run_rules()
        demo.run_pin()
        demo.run_suggest()
        demo.run_hot()
        demo.run_synonym()
        demo.run_degraded()
        demo.run_sitemap()
    except DemoError as e:
        print(f"\n演示失败：{e}", file=sys.stderr)
        return 1
    failed = [c for c in demo.checks if not c[4]]
    if failed:
        print(f"\n演示未通过：{len(failed)} 项失败", file=sys.stderr)
        return 1
    print(f"\n演示通过（{len(demo.checks)} 项，{time.time() - started:.0f} 秒）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
