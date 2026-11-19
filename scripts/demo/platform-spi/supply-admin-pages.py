#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""供应链管理后台页面走查（平台 SPI 计划 S8，只用于 dev，经网关的真实页面与接口）。

复用迭代 3 演示（scripts/demo/iteration-3.py）的客户端与管理员登录：管理员会话、TOTP 种子只在本机，不打印、不入库。

流程：
  1. 管理员建（或复用）三个一次性员工：自营运营（预置角色 2：supply:read / manage / operate）、财务（5：supply:read）、客服（4：无供应链权限），
     经接口登录、绑定 TOTP、改初始密码；账号与密码存本机 ~/.config/yuanyuan/s8-walk.json（0600），下次复用，避免登录限频。
  2. 用三个会话的 Cookie 开无头 Chromium（frontend/buyer-web 已装的 Playwright），各打开供应链 8 个页面并截图：
     运营——菜单可见、页面正常、维护 / 操作按钮可见；财务——只读页正常、维护按钮隐藏、人工采购单 403 页；客服——菜单不可见、直接访问全部 403 页。
     页面上的供应链接口不得出现 4xx / 5xx（应 403 的页面不调接口）。
  3. 结果写 docs/demos/platform-spi/supply-admin-pages-<dev 版本>.md，截图放同名目录。

用法：

    python3 -u scripts/demo/platform-spi/supply-admin-pages.py
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import secrets
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve()
_spec = importlib.util.spec_from_file_location("iteration3_demo", HERE.parents[1] / "iteration-3.py")
it3 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(it3)  # type: ignore[union-attr]

REPO = it3.REPO
STATE = Path.home() / ".config" / "yuanyuan" / "s8-walk.json"
ROLES = [("ops", "2", "自营运营", "operate"), ("finance", "5", "财务", "read"), ("cs", "4", "客服", "none")]


class Walk(it3.Demo):
    def staff_client(self, key: str, role_id: str) -> it3.Client:
        """登录（或首次建号）一个员工，返回带会话的客户端。"""
        state = json.loads(STATE.read_text()) if STATE.exists() else {}
        acct = state.get(key)
        if acct is None:
            email = f"s8-{key}-{self.tag.lower()}@example.test"
            created = self.admin.post("/api/admin/v1/system/accounts", {"loginEmail": email, "name": f"S8 {key}", "roleIds": [role_id]})
            acct = {"email": email, "password": created["initialPassword"], "totp": None, "changed": False}
        c = it3.Client(self.admin.base, "/api/admin/v1/session")
        body = {"email": acct["email"], "password": acct["password"]}
        if acct["totp"]:
            body["totp"] = it3.totp(acct["totp"])
        status, r = c.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if status == 401 and acct["totp"]:
            import time

            time.sleep(31 - time.time() % 30)
            body["totp"] = it3.totp(acct["totp"])
            status, r = c.request("POST", "/api/admin/v1/auth/login", body, check=False)
        if not 200 <= status < 300:
            raise it3.DemoError(f"{key} 登录失败：{status} {(r or {}).get('code')}")
        if r and r.get("status") == "MFA_ENROLL_REQUIRED":
            acct["totp"] = r["totpSecret"]
            c.post("/api/admin/v1/auth/mfa/enroll", {"enrollToken": r["enrollToken"], "totp": it3.totp(r["totpSecret"])})
        session = c.get("/api/admin/v1/session")
        if session.get("mustChangePassword"):
            new = "S8-" + secrets.token_urlsafe(18)
            c.post("/api/admin/v1/auth/password", {"currentPassword": acct["password"], "newPassword": new})
            acct["password"] = new
            session = c.get("/api/admin/v1/session")
        state[key] = acct
        STATE.parent.mkdir(parents=True, exist_ok=True)
        STATE.write_text(json.dumps(state))
        STATE.chmod(0o600)
        perms = sorted(p for p in session.get("permissions", []) if p.startswith("supply"))
        print(f"  {key}：已登录，供应链权限 {perms or '无'}")
        return c


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--admin-email", default=os.environ.get("DEMO_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--totp-file", default=str(Path.home() / ".config" / "yuanyuan" / "dev-admin-totp"))
    args = p.parse_args()
    for k in ("rehearsal_project", "rehearsal_backend", "rehearsal_mailpit", "rehearsal_easypost"):
        setattr(args, k, None)
    w = Walk(args)
    w.step("管理员登录与三个角色的员工会话")
    w.admin_login()
    clients = {key: w.staff_client(key, role_id) for key, role_id, _, _ in ROLES}

    release = (Path.home() / ".config" / "yuanyuan" / "dev.releases").read_text().split()[-1]
    out = REPO / "docs" / "demos" / "platform-spi" / f"supply-admin-pages-{release}"
    out.mkdir(parents=True, exist_ok=True)
    cfg = {
        "adminUrl": w.admin.base,
        "outDir": str(out),
        "roles": [
            {"key": key, "name": name, "expect": expect, "cookies": [{"name": c.name, "value": c.value} for c in clients[key].jar]}
            for key, _, name, expect in ROLES
        ],
    }
    w.step("浏览器走查（无头 Chromium）")
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as f:
        json.dump(cfg, f)
        cfg_path = f.name
    try:
        env = {**os.environ, "NODE_PATH": str(REPO / "frontend" / "buyer-web" / "node_modules")}
        if not Path(env["NODE_PATH"], "@playwright").exists():
            env["NODE_PATH"] = str(REPO / "frontend" / "node_modules")
        run = subprocess.run(["node", str(HERE.with_name("supply-admin-pages.walk.mjs")), cfg_path], capture_output=True, text=True, env=env)
    finally:
        os.unlink(cfg_path)
    if run.returncode != 0:
        raise it3.DemoError(f"浏览器走查失败：{run.stderr[-800:]}")
    results = json.loads(run.stdout.strip().splitlines()[-1])
    names = {key: name for key, _, name, _ in ROLES}
    lines = [
        f"# 供应链管理后台页面走查（dev `{release}`）",
        "",
        "平台 SPI 计划 S8。脚本 `scripts/demo/platform-spi/supply-admin-pages.py`：三个预置角色的一次性员工各打开供应链 8 个页面（无头 Chromium），截图在同名目录。",
        "",
        "| 角色 | 页面 | 结果 | 说明 |",
        "| --- | --- | --- | --- |",
    ]
    for r in results:
        print(f"  [{'OK' if r['ok'] else 'FAIL'}] {names[r['role']]} {r['page']}：{r['detail']}")
        lines.append(f"| {names[r['role']]} | `{r['page']}` | {'通过' if r['ok'] else '不通过'} | {r['detail']} |")
    passed = sum(1 for r in results if r["ok"])
    lines += ["", f"合计 {passed} / {len(results)} 通过。", ""]
    (out.parent / f"supply-admin-pages-{release}.md").write_text("\n".join(lines))
    print(f"\n合计 {passed} / {len(results)} 通过；记录 {out.parent / f'supply-admin-pages-{release}.md'}")
    sys.exit(0 if passed == len(results) else 1)


if __name__ == "__main__":
    main()
