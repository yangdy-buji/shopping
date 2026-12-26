#!/usr/bin/env python3
"""判定一段改动是否属于“大的变更”、上线前必须跑发布基线 T0（规则见 docs/uat/baseline/README.md 第 5 节）。

用法（仓库根目录）：
  python3 scripts/baseline/needs_baseline.py <基线>..<提交>     # 例：last-baseline..HEAD；省略 ..<提交> 时为 HEAD
  python3 scripts/baseline/needs_baseline.py <基线>             # 同 <基线>..HEAD

第一行输出 `required`（必须跑 T0）或 `optional`（不强制），其后几行是命中的规则与文件；退出 0。
git 出错等无法判定时退出 2，调用方按 required 处理。

路径分类复用门禁的 scripts/ci/docs_only.py（文档判定、name-status 解析），比对用三点 diff（与 change_scope.py 一致）。
“依赖大版本升级”无法只凭路径判断：根 pom.xml、前端 package.json / 锁文件、Dockerfile、compose、deploy/ 一律算命中，
由发布人确认是否真是大版本升级（只调小版本可在记录里注明后跳过）。
"""
from __future__ import annotations

import importlib.util
import re
import subprocess
import sys
from pathlib import Path

_ci = Path(__file__).resolve().parent.parent / "ci" / "docs_only.py"
_spec = importlib.util.spec_from_file_location("docs_only", _ci)
docs_only = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(docs_only)

TRADE_MODULES = ("trade", "payment", "fulfillment", "aftersale", "inventory", "promotion", "settlement", "user")
CHANNELS = ("channel-payment", "channel-logistics", "channel-tax")
PLUGIN_PREFIXES = ("shop-plugin-payment-", "shop-plugin-logistics-", "shop-plugin-tax-")
# 中国站专属接入包：不在美国零售站基线范围内（README 第 2 节）
CN_ONLY_PLUGINS = ("shop-plugin-payment-wechatpay", "shop-plugin-payment-alipay", "shop-plugin-logistics-kdniao",
                    "shop-plugin-logistics-sf")
BUYER_PAGES = ("checkout", "pay", "orders", "returns", "cart", "account/addresses", "account/payment-methods")

RULES = [
    ("1 交易主链路模块", lambda p: any(p.startswith(f"modules/{m}/") for m in TRADE_MODULES)
        or p.startswith(("pricing-core/", "web/web-buyer/", "web/web-hook/"))
        or any(p.startswith(f"channel/{c}/") for c in CHANNELS)
        or (p.startswith("plugins/") and any(p.split("/")[1].startswith(x) for x in PLUGIN_PREFIXES)
            and p.split("/")[1] not in CN_ONLY_PLUGINS)
        # 接入包公共库（#843）随包打进 stripe、paypal 等美国站支付包
        or p.startswith("plugins/shop-plugin-kit/")),
    ("2 迁移 / 契约 / common", lambda p: p.startswith(("db/migration/", "spi/", "events/", "common/", "common-core/"))),
    ("3 买家站结算 / 支付 / 订单 / 售后页面", lambda p: any(p.startswith(f"frontend/buyer-web/src/app/{x}/") for x in BUYER_PAGES)
        or p in ("frontend/api-client/openapi/buyer.json", "frontend/api-client/src/generated/buyer.ts")),
    ("4 依赖与部署（请确认是否大版本升级）", lambda p: p in ("pom.xml", "frontend/package.json", "frontend/package-lock.json", "compose.yaml")
        or re.match(r"^frontend/[^/]+/package\.json$", p) is not None
        or p.endswith("Dockerfile") or p.startswith(("deploy/", "app/docker/"))),
]


def paths(entries: list[tuple[str, list[str]]]) -> list[str]:
    out: list[str] = []
    for _status, names in entries:
        for n in names:
            if n not in out:
                out.append(n)
    return out


def judge(files: list[str]) -> tuple[bool, list[str]]:
    why: list[str] = []
    hit = False
    for name, rule in RULES:
        matched = [f for f in files if not docs_only.is_doc_path(f) and rule(f)]
        if matched:
            hit = True
            why.append(f"规则 {name}：{len(matched)} 个文件，如 " + "、".join(matched[:5]))
    if not hit:
        why.append(f"{len(files)} 个文件都不命中第 5 节规则（文档、B2B / 中国站专属、管理后台展示等），不强制")
    return hit, why


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print("用法：needs_baseline.py <基线>[..<提交>]", file=sys.stderr)
        return 2
    base, _, head = argv[1].partition("..")
    head = head or "HEAD"
    try:
        raw = subprocess.run(["git", "diff", "--name-status", "-z", "-M", f"{base}...{head}"],
                             check=True, capture_output=True).stdout
        entries = docs_only.parse_name_status(raw)
    except (subprocess.CalledProcessError, ValueError) as e:
        print(f"无法判定，按必须跑处理：{e}", file=sys.stderr)
        return 2
    hit, why = judge(paths(entries))
    print("required" if hit else "optional")
    for line in why:
        print("  " + line)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
