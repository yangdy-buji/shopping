#!/usr/bin/env python3
"""对账误报修复后的一次性操作（UAT E17 / E20，变更 iteration-5 #721、#726）。经管理后台接口执行，写操作都记审计（操作人 = 登录的员工）。

    scripts/ops/recon-fixups.py --admin http://localhost:8001 recheck              # 预演：只说明将要做什么
    scripts/ops/recon-fixups.py --admin http://localhost:8001 recheck --apply      # 组合 4 的 OPEN 巡检差异按现行规则复核
    scripts/ops/recon-fixups.py --admin http://localhost:8001 opening              # 期初库存估值试算（只读）
    scripts/ops/recon-fixups.py --admin http://localhost:8001 opening --apply      # applicable = true 时补记（全库只记一次）

权限：recheck 需要 payment:reconcile，opening 需要 inventory:opening-balance（预置“财务”与管理员都有）。
凭据与 init-data.py 相同（不写入仓库、不打印）：--admin-email、INIT_ADMIN_PASSWORD、INIT_ADMIN_TOTP 或 INIT_ADMIN_TOTP_SECRET。
退出码：0 成功；1 接口错误或不满足补记条件；2 参数错误。
"""

from __future__ import annotations

import argparse
import getpass
import importlib.util
import json
import os
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("init_data", HERE / "init-data.py")
init_data = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(init_data)

REASON_RECHECK = "UAT E17：组合 4 规则修订（iteration-5 #720），按现行规则复核存量差异"
REASON_OPENING = "UAT E20：补记 D2 上线前无凭证的期初库存估值（iteration-5 #726）"


def login(args) -> "init_data.Admin":
    admin = init_data.Admin(args.admin)
    password = os.environ.get("INIT_ADMIN_PASSWORD") or getpass.getpass("管理员密码：")
    secret = os.environ.get("INIT_ADMIN_TOTP_SECRET")
    code = init_data.totp(secret) if secret else (os.environ.get("INIT_ADMIN_TOTP") or input("TOTP 验证码："))
    status, r = admin.request("POST", "/api/admin/v1/auth/login",
                              {"email": args.admin_email, "password": password, "totp": code}, check=False)
    if not 200 <= status < 300 or (r or {}).get("status") == "MFA_ENROLL_REQUIRED":
        raise init_data.InitError(f"管理员登录失败：{status} {(r or {}).get('code') or (r or {}).get('status')}")
    return admin


def recheck(admin, apply: bool) -> int:
    if not apply:
        print("预演：将对组合 4 的 OPEN 巡检差异按现行规则复核（不再命中的置 RESOLVED、逐条审计）。确认后加 --apply")
        return 0
    r = admin.post("/api/admin/v1/reports/consistency-diffs/checks/4/recheck", {"reason": REASON_RECHECK})
    print(json.dumps(r, ensure_ascii=False, indent=2))
    return 0


def opening(admin, apply: bool) -> int:
    v = admin.get("/api/admin/v1/settlement/opening-valuation")
    print(json.dumps(v, ensure_ascii=False, indent=2))
    if not apply:
        print("预演（只读）。applicable = true 时加 --apply 补记")
        return 0
    if not v.get("applicable"):
        print("不满足补记条件（remaining 为 0，或与当前账实差额不一致）：未写入。若是结算异步记账在途，稍后重试", file=sys.stderr)
        return 1
    r = admin.post("/api/admin/v1/settlement/opening-valuation", {"reason": REASON_OPENING})
    print(json.dumps({k: r.get(k) for k in ("outcome", "journalNo", "amount")}, ensure_ascii=False, indent=2))
    return 0


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("step", choices=["recheck", "opening"])
    p.add_argument("--admin", required=True, help="管理后台接口地址（如 dev http://localhost:8001）")
    p.add_argument("--admin-email", default=os.environ.get("INIT_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--apply", action="store_true", help="执行写操作（缺省只预演）")
    args = p.parse_args()
    try:
        admin = login(args)
        return recheck(admin, args.apply) if args.step == "recheck" else opening(admin, args.apply)
    except init_data.InitError as e:
        print(f"失败：{e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
