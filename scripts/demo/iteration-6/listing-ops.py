#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""波次 3 切片 U4 发品运营演示（只用于 dev，经网关的真实接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端、管理员登录与守卫：只操作 compose 项目 shop（dev）、数据库只读（SELECT）、密钥不打印。

场景：
  A. 技能包发布：暂存当前代码版本 → 发布人复核自己被拒（LISTING_SKILL_REVIEW_REQUIRED）→ 校验和不符被拒 → 第二名员工复核通过 →
     v1 与固定版本目录由快照下发、固定目录长缓存、校验和与发现文件一致、未发布版本 404、已发布版本不能重新暂存。
     注意：发布后 dev 的技能包一直由这个快照下发，直到发布新版本；再次运行时该版本已发布，只核对下发。
  B. 发品审核超时：超时队列与工作台可查；任务 product.listing-review-deadline 每 15 分钟扫描。脚本的数据库访问只读，无法把截止时间拨到过去，
     “只告警一次、一批一封邮件”由 app 的 ListingCatalogIntegrationTest 覆盖，这里只列出 dev 现状。
  C. API Key 未使用提醒：新 Key 不标记长期未使用；提醒任务 user.open-api-key-housekeeping 每日运行，“每个闲置期一次”由同一集成测试覆盖。
  D. serviceOptions：校验器打回不属于本商家的服务 offer（与开放接口同一校验器）。落库由同一集成测试覆盖。

第二名员工由脚本建立（预置角色“自营运营”，id 2），演示结束停用；初始密码不打印。

用法（只用标准库）：

    scripts/demo/iteration-6/listing-ops.py
    scripts/demo/iteration-6/listing-ops.py --only A

凭据同迭代 3 演示（DEMO_ADMIN_PASSWORD / secrets 文件、管理员 TOTP、DB_PASSWORD），不写入仓库、不打印。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import secrets
import sys
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

DemoError = it3.DemoError
REPO = it3.REPO
RELEASES = "/api/admin/v1/listing/skill-releases"
KEYS = "/api/admin/v1/system/open-api-keys"
PRESET_OPS_ROLE = "2"


class ListingOpsDemo(it3.Demo):
    def __init__(self, args):
        super().__init__(args)
        self.second_account: str | None = None

    # ------------------------------------------------ 工具

    def public(self, path: str):
        """匿名读公开路径，返回（状态码、响应头、正文）。"""
        try:
            with urllib.request.urlopen(self.buyer_url + path, timeout=30) as r:
                return r.status, r.headers, r.read().decode(errors="replace")
        except urllib.error.HTTPError as e:
            return e.code, e.headers, e.read().decode(errors="replace")

    def second_admin(self):
        """第二名员工：建号、绑定 TOTP、改初始密码。"""
        email = f"demo-u4-{self.tag.lower()}@example.test"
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
        session = client.get("/api/admin/v1/session")
        if session.get("mustChangePassword"):
            client.post(
                "/api/admin/v1/auth/password",
                {"currentPassword": created["initialPassword"], "newPassword": "Demo-" + secrets.token_urlsafe(18)},
            )
        return client

    def cleanup(self):
        if self.second_account:
            self.admin.request("POST", f"/api/admin/v1/system/accounts/{self.second_account}/disable", check=False)

    # ------------------------------------------------ A

    def run_release(self):
        self.scenario = "A"
        self.step("A. 技能包发布：暂存 → 双人复核 → 由快照下发")
        overview = self.admin.get(f"{RELEASES}/overview")
        version = overview["buildVersion"]
        print(f"  代码版本 {version}，线上 {overview['servedVersion']}")
        body = {} if overview.get("configuredBaseUrl") else {"baseUrl": self.buyer_url}
        status, staged = self.admin.request("POST", RELEASES, body, check=False)
        if status == 409 and (staged or {}).get("code") == "LISTING_SKILL_VERSION_PUBLISHED":
            print(f"  {version} 已发布过（再次运行）：跳过复核，只核对下发")
            self.check("已发布版本不能重新暂存", "409 LISTING_SKILL_VERSION_PUBLISHED", f"{status} {staged.get('code')}")
            sha = next(r for r in self.admin.get(RELEASES) if r["version"] == version)["archiveSha256"]
        else:
            if not 200 <= status < 300:
                raise DemoError(f"暂存失败：{status} {staged}")
            sha = staged["archiveSha256"]
            self.check("暂存后待复核", "STAGED", staged["status"])
            files = self.admin.get(f"{RELEASES}/{version}/files")
            self.check("快照含 SKILL.md", True, any(f["path"] == "SKILL.md" for f in files))
            if overview["servedVersion"] != version:
                pre, _, _ = self.public(f"/skills/listing/{version}/SKILL.md")
                print(f"  复核前固定版本目录：{pre}（首版发布前为运行时内容或 404）")

            s, r = self.admin.request("POST", f"{RELEASES}/{version}/approve", {"archiveSha256": sha}, check=False)
            self.check("发布人不能复核自己", "422 LISTING_SKILL_REVIEW_REQUIRED", f"{s} {(r or {}).get('code')}")

            reviewer = self.second_admin()
            s, r = reviewer.request("POST", f"{RELEASES}/{version}/approve", {"archiveSha256": "0" * 64}, check=False)
            self.check("校验和不符被拒", "409 LISTING_SKILL_SHA_MISMATCH", f"{s} {(r or {}).get('code')}")
            done = reviewer.post(f"{RELEASES}/{version}/approve", {"archiveSha256": sha})
            self.check("第二名员工复核通过", "PUBLISHED", done["status"])
            self.check("复核人不同于发布人", True, done["approvedBy"] != done["publishedBy"])

        status, headers, _ = self.public("/skills/listing/v1/SKILL.md")
        self.check("v1 入口可读", 200, status)
        cache = headers.get("Cache-Control", "")
        self.check("别名短缓存", "无 immutable", "无 immutable" if "immutable" not in cache else cache)
        status, headers, text = self.public(f"/skills/listing/{version}/listing-skill.zip.sha256")
        self.check("固定版本校验和与发布记录一致", sha, text.split()[0] if text else "")
        self.check("固定版本目录长缓存", True, "immutable" in headers.get("Cache-Control", ""))
        _, _, discovery = self.public("/.well-known/agent-skills.json")
        skill = json.loads(discovery)["skills"][0]
        self.check("发现文件校验和一致", sha, skill["sha256"])
        self.check("发现文件版本", version, skill["version"])
        status, _, _ = self.public("/skills/listing/9.9.9/SKILL.md")
        self.check("未发布版本不存在", 404, status)
        rows = self.admin.get(RELEASES)
        print("  下载量：" + ", ".join(f"{r['version']}={r['downloadCount']}" for r in rows))
        rates = self.admin.get(f"{RELEASES}/overview")["passRates"]
        print("  首次提交通过率：" + (", ".join(f"{r['clientType']} {r['passed']}/{r['firstSubmissions']}" for r in rates) or "近 30 天无提交"))

    # ------------------------------------------------ B

    def run_overdue(self):
        self.scenario = "B"
        self.step("B. 发品审核超时：超时队列与工作台")
        queue = self.admin.get("/api/admin/v1/listing/submissions?overdue=true&page=1&size=5")
        print(f"  当前超时提交：{queue['total']}")
        self.check("超时筛选可用", True, isinstance(queue["total"], int))
        rows = self.sql(
            "SELECT COUNT(*) FROM listing_submission WHERE status = 'IN_REVIEW' AND review_deadline_at <= UTC_TIMESTAMP(3)"
        )
        self.check("队列与数据库口径一致", rows[0][0], str(queue["total"]))
        dash = json.dumps(self.admin.get("/api/admin/v1/dashboard"), ensure_ascii=False)
        self.check("工作台有“发品审核已超时”卡片", True, "LISTING_REVIEW_OVERDUE" in dash)
        sent = self.sql("SELECT COUNT(*) FROM notification_send_log WHERE template_code = 'LISTING_REVIEW_OVERDUE'")
        print(f"  已发超时告警邮件：{sent[0][0]}（只告警一次、一批一封由 ListingCatalogIntegrationTest 覆盖）")

    # ------------------------------------------------ C

    def run_keys(self):
        self.scenario = "C"
        self.step("C. API Key 未使用提醒")
        created = self.admin.post(KEYS, {"name": f"Demo U4 {self.tag}", "scopes": ["listing:read"]})
        item = next(k for k in self.admin.get(KEYS) if k["keyId"] == created["keyId"])
        self.check("新 Key 不标记长期未使用", False, item["idle"])
        self.admin.request("POST", f"{KEYS}/{created['keyId']}/revoke")
        idle = sum(1 for k in self.admin.get(KEYS) if k.get("idle"))
        sent = self.sql("SELECT COUNT(*) FROM notification_send_log WHERE template_code = 'OPEN_API_KEY_UNUSED'")
        print(f"  长期未使用的 Key：{idle}；已发提醒：{sent[0][0]}（每日任务；“每个闲置期一次”由集成测试覆盖）")

    # ------------------------------------------------ D

    def run_service_options(self):
        self.scenario = "D"
        self.step("D. serviceOptions：校验器打回不可用的服务 offer")
        status, _, text = self.public("/open/listing/v1/categories?query=a&limit=1")
        categories = json.loads(text) if status == 200 else []
        items = categories if isinstance(categories, list) else categories.get("items", [])
        if not items:
            print("  dev 没有可用类目，跳过（ListingValidatorTest 已覆盖）")
            return
        category = items[0].get("categoryId") or items[0].get("id")
        _, _, spec_text = self.public(f"/open/listing/v1/spec?categoryId={category}")
        example = json.loads(spec_text)["exampleMarkdown"]
        head, sep, rest = example.partition("\n---\n")
        doc = head + '\nserviceOptions:\n  - { serviceOfferId: "1", mode: OPTIONAL }' + sep + rest
        result = self.admin.post("/api/admin/v1/listing/validate", {"markdown": doc})
        hit = [i for i in result["issues"] if (i.get("location") or {}).get("path") == "serviceOptions[0].serviceOfferId"]
        self.check("不属于本商家的服务 offer 被打回", "ENUM_NOT_ALLOWED", hit[0]["code"] if hit else "无")


def main():
    p = argparse.ArgumentParser(description="切片 U4 发品运营演示（只用于 dev，不打印任何密钥）")
    p.add_argument("--admin-email", default=it3.os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(REPO / "frontend" / "buyer-web" / ".e2e-auth" / "admin-totp"))
    p.add_argument("--only", action="append", choices=["A", "B", "C", "D"], help="只跑指定场景（可重复）")
    p.add_argument("--fast-label", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--keep-risk-counters", action="store_true", help=argparse.SUPPRESS)
    args = p.parse_args()
    # 父类的本地预演参数不开放：本脚本只操作 dev
    args.rehearsal_backend = args.rehearsal_mailpit = args.rehearsal_easypost = args.rehearsal_project = None
    only = set(args.only or ["A", "B", "C", "D"])
    demo = ListingOpsDemo(args)
    try:
        demo.step("管理员登录")
        demo.admin_login()
        status, _ = demo.admin.request("GET", f"{RELEASES}/overview", check=False)
        if status == 404:
            raise DemoError("dev 尚未部署技能包发布（404）：先合并并部署切片 U4")
        if "A" in only:
            demo.run_release()
        if "B" in only:
            demo.run_overdue()
        if "C" in only:
            demo.run_keys()
        if "D" in only:
            demo.run_service_options()
    except DemoError as e:
        print(f"\n演示失败：{e}", file=sys.stderr)
        demo.cleanup()
        return demo.report(aborted=True)
    demo.cleanup()
    return demo.report()


if __name__ == "__main__":
    sys.exit(main())
