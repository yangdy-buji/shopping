#!/usr/bin/env python3
"""发布基线执行器（dev，沙箱通道）。规格：docs/uat/baseline/README.md、scenarios.md。

用法：
  python3 -u scripts/baseline/run.py --tier 0 --totp-file ~/.config/yuanyuan/dev-admin-totp
  python3 -u scripts/baseline/run.py --only BL-P01 --only BL-O02     # 自动补前置（商品、买家、编排步骤）
  python3 -u scripts/baseline/run.py --tier 1                        # T1 里已脚本化的原人工场景
  python3 -u scripts/baseline/run.py --list

结果：~/.cache/shop-baseline/<日期>-<sha>/result.json 与 docs/uat/baseline/runs/<日期>-<sha>.md（--no-record 不写入库记录）。
退出码：0 全部通过（跳过、待账号不算失败，但门禁要求 T0 无待账号，见 README 第 5 节）；1 有不通过；2 中止（环境问题、跑前跑后 sha 不一致）。
"""

from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from bl_core import CACHE, REPO, Baseline, DemoError, run_scenario  # noqa: E402
from bl_scenarios import REGISTRY, SCENARIOS, T0_ORDER, hook, need_for  # noqa: E402
from bl_scenarios_t1 import T1_SCRIPTED_ORDER as _T1A  # noqa: E402
from bl_scenarios_t1b import T1B_ORDER, T1B_NEEDS, ship_fixture  # noqa: E402

# T1：G01 准备商品 → 原人工场景第一部分（bl_scenarios_t1）→ 第二部分（bl_scenarios_t1b；F05 要人在 PayPal 沙箱开争议，放最后）
T1_SCRIPTED_ORDER = [s for s in _T1A if s != "BL-F05"] + T1B_ORDER + ["BL-F05"]


def plan(only: list[str] | None, tier: str = "0") -> list[str]:
    order = T1_SCRIPTED_ORDER if tier == "1" else T0_ORDER
    if not only:
        return list(order)
    if any(s in T1_SCRIPTED_ORDER and s not in T0_ORDER for s in only):
        order = T0_ORDER + [s for s in T1_SCRIPTED_ORDER if s not in T0_ORDER]
    want: list[str] = []
    for sid in only:
        for x in need_for(sid) + T1B_NEEDS.get(sid, []) + [sid]:
            if x not in want:
                want.append(x)
    return [x for x in order if x in want]


def write_record(b: Baseline, steps: list[str], sha0: str, sha1: str, started: str, aborted: str | None):
    day = time.strftime("%Y-%m-%d")
    runs = REPO / "docs" / "uat" / "baseline" / "runs"
    # 同一天同一 sha 跑多次（如补跑）时加序号，不覆盖前一份记录
    name, i = f"{day}-{sha0}", 2
    while (CACHE / name).exists() or (runs / f"{name}.md").exists():
        name, i = f"{day}-{sha0}-{i}", i + 1
    out = CACHE / name
    out.mkdir(parents=True)
    rows = [b.results[s] for s in steps if s in b.results]
    data = {"sha": sha0, "shaAfter": sha1, "started": started, "finished": time.strftime("%Y-%m-%dT%H:%M:%S"), "aborted": aborted,
            "results": rows, "checks": [list(c) for c in b.checks]}
    (out / "result.json").write_text(json.dumps(data, ensure_ascii=False, indent=1))
    titles = {s[0]: s for s in SCENARIOS}
    n = {k: sum(1 for r in rows if r["status"] == k) for k in ("通过", "不通过", "跳过", "待账号")}
    lines = [f"# 发布基线记录 {day}（dev `{sha0}`）", "",
             f"- 开始 {started}，结束 {data['finished']}；跑后 sha `{sha1}`{'（与跑前不一致，本轮作废）' if sha1 != sha0 else ''}",
             f"- 结果：通过 {n['通过']}、不通过 {n['不通过']}、跳过 {n['跳过']}、待账号 {n['待账号']}（共 {len(rows)} 个场景，{len(b.checks)} 个核对项）",
             f"- 中止：{aborted}" if aborted else "- 未中止", "",
             "| 编号 | 场景 | 层 | 方式 | 结果 | 核对项 | 用时 | 说明 |", "|---|---|---|---|---|---|---|---|"]
    for r in rows:
        t = titles.get(r["id"], (r["id"], "", "", ""))
        lines.append(f"| {r['id']} | {t[1]} | {t[2]} | {t[3]} | {r['status']} | {r['checks'] - r['failed']}/{r['checks']} | {r['seconds']}s | {r['note'].replace('|', '/')} |")
    lines += ["", "## 核对项明细", "", "| 场景 | 核对项 | 期望 | 实际 | 结果 |", "|---|---|---|---|---|"]
    for sc_, item, exp, act, ok in b.checks:
        lines.append(f"| {sc_} | {item.replace('|', '/')} | {exp.replace('|', '/')[:80]} | {act.replace('|', '/')[:100]} | {'✅' if ok else '❌'} |")
    text = "\n".join(lines) + "\n"
    (out / "record.md").write_text(text)
    if not b.args.no_record:
        p = runs / f"{name}.md"
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)
        print(f"\n记录：{p}")
    print(f"结果：{out / 'result.json'}")
    return n


def main():
    p = argparse.ArgumentParser(description="发布基线（dev 沙箱通道，不打印任何密钥）")
    p.add_argument("--tier", default="0", choices=["0", "1"], help="0 = T0；1 = T1 中已脚本化的原人工场景（bl_scenarios_t1）")
    p.add_argument("--only", action="append", help="只跑指定场景（自动补前置）")
    p.add_argument("--list", action="store_true")
    p.add_argument("--admin-email", default="admin@example.test")
    p.add_argument("--totp-file", default=str(Path.home() / ".config/yuanyuan/dev-admin-totp"))
    p.add_argument("--fast-label", action="store_true", default=True, help="（缺省开）自动打单冷静期临时调为 1 分钟")
    p.add_argument("--no-record", action="store_true", help="不写 docs/uat/baseline/runs/（调试用）")
    a = p.parse_args()
    if a.list:
        for sid, title, tier, mode in sorted(SCENARIOS):
            print(f"{sid}\t{tier}\t{mode}\t{title}")
        return 0
    a.keep_risk_counters = True
    a.rehearsal_project = a.rehearsal_backend = a.rehearsal_mailpit = a.rehearsal_easypost = None
    b = Baseline(a)
    steps = plan(a.only, a.tier)
    started = time.strftime("%Y-%m-%dT%H:%M:%S")
    b.ctx["started_iso"] = time.strftime("%Y-%m-%dT%H:%M:%S", time.localtime())
    aborted = None
    sha0 = b.sha()
    print(f"基线 dev {sha0}，计划 {len([s for s in steps if not s.startswith('@')])} 个场景：{' '.join(steps)}")
    try:
        b.preflight()
        b.step("管理员登录")
        b.admin_login()
        for s in steps:
            if s.startswith("@"):
                b.step(f"编排步骤 {s}")
                ship_fixture(b) if s == "@t1-delivered" else hook(b, s)
                continue
            b.begin(s, REGISTRY[s].title)
            run_scenario(b, s, lambda s=s: REGISTRY[s](b))
            if s == "BL-G01" and b.results[s]["status"] != "通过":
                raise DemoError("商品准备失败，后续场景无法进行")
    except KeyboardInterrupt:
        aborted = "手动中止"
    except Exception as e:  # noqa: BLE001
        aborted = f"{type(e).__name__}: {e}"[:300]
        print(f"中止：{aborted}", file=sys.stderr)
    finally:
        try:
            b.cleanup()
        except Exception as e:  # noqa: BLE001
            print(f"收尾失败：{e}", file=sys.stderr)
    sha1 = b.sha()
    n = write_record(b, [s for s in steps if not s.startswith("@")], sha0, sha1, started, aborted)
    print(f"\n结论：通过 {n['通过']}、不通过 {n['不通过']}、跳过 {n['跳过']}、待账号 {n['待账号']}")
    if aborted or sha1 != sha0:
        return 2
    return 1 if n["不通过"] else 0


if __name__ == "__main__":
    sys.exit(main())
