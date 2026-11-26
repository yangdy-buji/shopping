#!/usr/bin/env python3
"""经 xs 发一封真实的 B2B 邮件（变更 b2b-#40 的「至少一次真实 RPC 调用」）：复用官网的「登录链接」流程，不新开接口。只用标准库。

前提（docs/runbook/b2b-api.md「发信」）：
  - 目标环境 B2B_MAIL_CONNECTION=xs-b2b、secrets 里有 XS_NACOS_*，部署后 web 日志有「RPC auto-configuration initialized, provider: false, consumer: true」；
  - --email 是已登记的 B2B 联系人（提交过询盘的邮箱）。未登记的邮箱接口照样回 202（不泄露是否登记），但不会发信；
  - 站点（wrangler pages dev，scripts/b2b/run_local_site.sh）在跑，或用 --direct 经转发容器直连后端（带边缘密钥，密钥只在进程内，不打印）。

用法：
  python3 -u scripts/b2b/xs_mail_probe.py --email <联系人邮箱> [--language zh] [--direct] [--site http://localhost:8788]

结果判定：接口 202 只说明受理；看收件箱有没有「sign-in link」邮件，再看后台「通知 → 发送日志」里这条 B2B_LOGIN_LINK 的 provider 是 xs-email、
状态 SENT（登录链接是同步发送，xs 不可用时直接记 FAILED / CHANNEL_EMAIL_UNAVAILABLE，不重投）。60 秒内同一邮箱只发一次。
"""

from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from b2b_flows import DEFAULT_SITE, TURNSTILE_TEST_TOKEN, Buyer  # noqa: E402


def edge_key(env_name: str) -> str:
    """边缘密钥（B2B_EDGE_KEYS 第一把）：只在进程内用，不打印。"""
    secrets = Path(os.environ.get("SHOP_SECRETS_DIR") or Path.home() / ".config" / "yuanyuan") / f"{env_name}.secrets"
    for line in secrets.read_text().splitlines():
        k, _, v = line.partition("=")
        if k.strip() == "B2B_EDGE_KEYS":
            return v.strip().strip("'\"").split(",")[0].strip()
    raise SystemExit(f"{secrets} 里没有 B2B_EDGE_KEYS")


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--email", required=True, help="已登记的 B2B 联系人邮箱（收件人）")
    p.add_argument("--language", default="en", choices=["en", "zh"])
    p.add_argument("--site", default=os.environ.get("B2B_SITE") or DEFAULT_SITE, help="官网地址（wrangler pages dev）")
    p.add_argument("--direct", action="store_true", help="不经站点，经转发容器直连后端（带边缘密钥）")
    p.add_argument("--fwd-url", default=f"http://127.0.0.1:{os.environ.get('FWD_PORT') or 18181}")
    p.add_argument("--env", default=os.environ.get("DEPLOY_ENV") or "dev", help="取边缘密钥的 secrets 文件（--direct）")
    a = p.parse_args()

    direct = (a.fwd_url, edge_key(a.env)) if a.direct else None
    b = Buyer(a.site, "zh-CN" if a.language == "zh" else "en-US", ip="203.0.113.240", direct=direct)
    cfg = b.request("GET", "/api/b2b/v1/config")
    if cfg.status != 200:
        print(f"GET /api/b2b/v1/config → {cfg.status}：站点或转发不通（b2b.account 开了吗？）", file=sys.stderr)
        return 1
    body = {"email": a.email, "language": a.language}
    if (cfg.json or {}).get("turnstileSiteKey"):
        body["turnstileToken"] = os.environ.get("B2B_DEMO_TURNSTILE_TOKEN") or TURNSTILE_TEST_TOKEN
    r = b.request("POST", "/api/b2b/v1/auth/link", body)
    if r.status != 202:
        print(f"POST /api/b2b/v1/auth/link → {r.status} {r.code or ''}", file=sys.stderr)
        return 1
    print("登录链接请求已受理（202）。下一步：")
    print("  1. 收件箱里找主题含「sign-in link」的邮件（发件人 VoyageSeek <noreply@voyageseekllc.com>）；")
    print("  2. 后台「通知 → 发送日志」查这条 B2B_LOGIN_LINK：provider = xs-email、状态 SENT（provider_message_id 是 Resend 的 id）；")
    print("  3. 没收到：看 web 日志里 xs-email 的临时失败原因（no xs provider / RPC timed out / errorCode=…），runbook b2b-api.md「发信」排查。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
