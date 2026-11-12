#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一次性清理 dev 上 E2E / 演示遗留的测试活动与测试商品（UAT E15，变更 iteration-5 #755）。经管理后台接口执行，写操作记审计（操作人 = 登录的员工）。

    scripts/ops/cleanup-e2e-leftovers.py --admin http://localhost:8001            # 预演：只列出将结束的活动 / 券模板、将下架的商品（只发 GET）
    scripts/ops/cleanup-e2e-leftovers.py --admin http://localhost:8001 --apply    # 执行：活动与券模板置 ENDED，商品下架

只处理名称 / SKU 严格匹配测试脚本命名（含随机后缀）的数据，不按关键字模糊匹配：
  活动    “Walk spend <8 位>”（buyer-web e2e seed.ts）、“E2E … <6 位>”（scripts/demo/e2e）、“Demo3 spend 100 save 10 <6 位>”（iteration-3 演示）
  券模板  “Walk $5 off <8 位>”、“E2E … <6 位>”、“Demo3 $5 off <6 位>”
  商品    sellerSku “WALK-<8 位>-…”（seed.ts）、“DEMO3-<6 位>-…”（iteration-3 演示与 scripts/demo/e2e 共用的建商品）
其他进行中的活动只列出、不处理（例如 init-data 建的满 $75 包邮、合成流量 Synthetic …），供人工核对。
--min-age-hours（默认 2）：跳过最近创建的活动，避免打断正在跑的 E2E；商品按 SKU 后缀匹配，不看时间（下架只停售，不影响已有订单）。

登录：
  1. 复用演示客户端的管理员会话（缺省 ~/.config/yuanyuan/admin-session.json，scripts/demo/e2e/payment_flows.py 的 admin_login() 写入；
     dev 的密码登录已失效时用这个）。会话须对 --admin 有效（GET /api/admin/v1/session = 200），否则退回第 2 种。
  2. 与 recon-fixups.py / init-data.py 相同的凭据（不写入仓库、不打印）：--admin-email、INIT_ADMIN_PASSWORD、INIT_ADMIN_TOTP 或 INIT_ADMIN_TOTP_SECRET。
权限：promotion 管理与商品上下架（预置管理员都有）。
退出码：0 成功；1 接口错误或部分失败；2 参数错误。
"""

from __future__ import annotations

import argparse
import getpass
import http.cookiejar
import importlib.util
import json
import os
import re
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import quote, urlparse

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("init_data", HERE / "init-data.py")
init_data = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(init_data)  # type: ignore[union-attr]

PROMOTION_NAMES = [
    re.compile(r"^Walk spend [0-9A-F]{8}$"),
    re.compile(r"^E2E .+ [0-9A-F]{6}$"),
    re.compile(r"^Demo3 spend 100 save 10 [0-9A-F]{6}$"),
]
TEMPLATE_NAMES = [
    re.compile(r"^Walk \$5 off [0-9A-F]{8}$"),
    re.compile(r"^E2E .+ [0-9A-F]{6}$"),
    re.compile(r"^Demo3 \$5 off [0-9A-F]{6}$"),
]
OFFER_SKUS = [
    re.compile(r"^WALK-[0-9A-F]{8}-[A-Z0-9]+$"),
    re.compile(r"^DEMO3-[0-9A-F]{6}-[A-Z0-9]+$"),
]
# 仍在生效、需要结束的状态
LIVE_PROMOTION = ("ACTIVE", "SCHEDULED", "PAUSED", "DRAFT")
LIVE_TEMPLATE = ("ACTIVE", "PAUSED", "DRAFT")
PAGE = 100
DEFAULT_SESSION = Path.home() / ".config" / "yuanyuan" / "admin-session.json"


def matches(patterns: list[re.Pattern], value: str | None) -> bool:
    return bool(value) and any(p.fullmatch(value) for p in patterns)


def old_enough(created_at: str | None, min_age: timedelta, now: datetime) -> bool:
    """没有创建时间的按“够旧”处理（列表接口不一定返回）；有则须早于 now - min_age。"""
    if not created_at or min_age <= timedelta(0):
        return True
    try:
        t = datetime.fromisoformat(created_at.replace("Z", "+00:00"))
    except ValueError:
        return True
    return t <= now - min_age


def reuse_session(admin, session_file: Path, base: str) -> bool:
    """把演示客户端保存的 Cookie 装进 init_data.Admin 的 jar；只用于同一主机，且须 GET /session = 200。Cookie 内容不打印。"""
    if not session_file.exists():
        return False
    host = urlparse(base).hostname or ""
    try:
        saved = json.loads(session_file.read_text())
        for c in saved:
            domain = c["domain"].lstrip(".")
            if domain != host and not (domain == "localhost.local" and host == "localhost"):
                continue
            admin.jar.set_cookie(http.cookiejar.Cookie(
                0, c["name"], c["value"], None, False, c["domain"], True, False, c["path"], True, c["secure"],
                None, True, None, None, {},
            ))
    except (ValueError, KeyError, TypeError):
        return False
    status, _ = admin.request("GET", "/api/admin/v1/session", check=False)
    if status == 200:
        print(f"复用管理员会话（{session_file}）")
        return True
    admin.jar.clear()
    return False


def login(args):
    admin = init_data.Admin(args.admin)
    if not args.no_session and reuse_session(admin, Path(args.session_file), args.admin):
        return admin
    password = os.environ.get("INIT_ADMIN_PASSWORD") or getpass.getpass("管理员密码：")
    secret = os.environ.get("INIT_ADMIN_TOTP_SECRET")
    code = init_data.totp(secret) if secret else (os.environ.get("INIT_ADMIN_TOTP") or input("TOTP 验证码："))
    status, r = admin.request("POST", "/api/admin/v1/auth/login",
                              {"email": args.admin_email, "password": password, "totp": code}, check=False)
    if not 200 <= status < 300 or (r or {}).get("status") == "MFA_ENROLL_REQUIRED":
        raise init_data.InitError(f"管理员登录失败：{status} {(r or {}).get('code') or (r or {}).get('status')}")
    return admin


def pages(admin, path: str, params: dict) -> list[dict]:
    """逐页取完（size 100）。"""
    out: list[dict] = []
    page = 1
    while True:
        q = "&".join(f"{k}={quote(str(v))}" for k, v in {**params, "page": page, "size": PAGE}.items() if v is not None)
        r = admin.get(f"{path}?{q}")
        items = r.get("items") or []
        out.extend(items)
        if len(items) < PAGE or len(out) >= int(r.get("total") or 0):
            return out
        page += 1


def collect(admin, min_age: timedelta):
    now = datetime.now(timezone.utc)
    promos, templates, offers, others = [], [], [], []
    for status in LIVE_PROMOTION:
        for p in pages(admin, "/api/admin/v1/promotion/promotions", {"status": status}):
            if matches(PROMOTION_NAMES, p.get("name")) and old_enough(p.get("createdAt") or p.get("startAt"), min_age, now):
                promos.append(p)
            elif status in ("ACTIVE", "SCHEDULED"):
                others.append(p)
    for status in LIVE_TEMPLATE:
        for t in pages(admin, "/api/admin/v1/promotion/templates", {"status": status}):
            if matches(TEMPLATE_NAMES, t.get("name")) and old_enough(t.get("createdAt"), min_age, now):
                templates.append(t)
    for status in ("ON_SHELF",):
        for o in pages(admin, "/api/admin/v1/offers", {"status": status}):
            if matches(OFFER_SKUS, o.get("sellerSku")):
                offers.append(o)
    return promos, templates, offers, others


def run(admin, apply: bool, min_age: timedelta) -> int:
    promos, templates, offers, others = collect(admin, min_age)
    print(f"\n测试活动（将置 ENDED）：{len(promos)}")
    for p in promos:
        print(f"  {p.get('id')}  {p.get('status'):<9} {p.get('name')}")
    print(f"测试券模板（将置 ENDED）：{len(templates)}")
    for t in templates:
        print(f"  {t.get('id')}  {t.get('status'):<9} {t.get('name')}")
    print(f"测试商品（在售，将下架）：{len(offers)}")
    for o in offers:
        print(f"  {o.get('offerId')}  {o.get('sellerSku')}  {o.get('title')}")
    print(f"其他进行中 / 待开始的活动（不处理，请人工核对）：{len(others)}")
    for p in others:
        print(f"  {p.get('id')}  {p.get('status'):<9} {p.get('name')}")
    if not apply:
        print("\n预演（只读）。确认后加 --apply")
        return 0

    failed = 0
    for p in promos:
        st, body = admin.request("POST", f"/api/admin/v1/promotion/promotions/{p['id']}/status", {"status": "ENDED"}, check=False)
        if not 200 <= st < 300:
            failed += 1
            print(f"  活动 {p['id']} 结束失败：{st} {(body or {}).get('code')}", file=sys.stderr)
    for t in templates:
        st, body = admin.request("POST", f"/api/admin/v1/promotion/templates/{t['id']}/status", {"status": "ENDED"}, check=False)
        if not 200 <= st < 300:
            failed += 1
            print(f"  券模板 {t['id']} 结束失败：{st} {(body or {}).get('code')}", file=sys.stderr)
    ids = [o["offerId"] for o in offers]
    for i in range(0, len(ids), 50):
        st, body = admin.request("POST", "/api/admin/v1/offers/off-shelf", {"offerIds": ids[i:i + 50]}, check=False)
        if not 200 <= st < 300:
            failed += 1
            print(f"  商品下架失败（第 {i // 50 + 1} 批）：{st} {(body or {}).get('code')}", file=sys.stderr)
    print(f"\n已处理：活动 {len(promos)}、券模板 {len(templates)}、商品 {len(ids)}；失败 {failed} 项")
    return 1 if failed else 0


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--admin", required=True, help="管理后台接口地址（如 dev http://localhost:8001）")
    p.add_argument("--admin-email", default=os.environ.get("INIT_ADMIN_EMAIL", "admin@example.test"))
    p.add_argument("--session-file", default=str(DEFAULT_SESSION), help="演示客户端保存的管理员会话（Cookie JSON）")
    p.add_argument("--no-session", action="store_true", help="不复用会话，直接用密码 + TOTP 登录")
    p.add_argument("--min-age-hours", type=float, default=2.0, help="只结束创建早于这么多小时的活动（默认 2，0 = 不限）")
    p.add_argument("--apply", action="store_true", help="执行写操作（缺省只预演）")
    args = p.parse_args()
    if args.min_age_hours < 0:
        p.error("--min-age-hours 不能为负数")
    try:
        admin = login(args)
        return run(admin, args.apply, timedelta(hours=args.min_age_hours))
    except init_data.InitError as e:
        print(f"失败：{e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
