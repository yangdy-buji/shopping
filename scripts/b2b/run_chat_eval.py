#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""用真实模型跑聊天 AI 评测（设计 22-B2B 贸易站 §7.7；运行手册 docs/runbook/b2b-chat.md「评测」）。

缺省只打印用例数、最多调用次数与预计费用，不调用；加 --yes 才启动 JUnit ChatLiveEvalTest（走线上同一条路径：会话、AI 网关、提示词、
回答检查），跑完汇总 app/target/b2b-chat-eval/results.json。key 只从环境变量 ANTHROPIC_API_KEY 取，由子进程继承，本脚本不打印、不落盘。
费用上限由 AI 网关的角色预算卡住（--max-usd）。

通过标准（跑全部、四组都跑才算数）：复核漏判率 ≤ 2%（该拦的放过了），误判率 ≤ 10%（该放的拦了），回答、总结、翻译的必须项 100%，
没有一条没评出来。回答里的误杀、没引用、缺内容是可选项，只列出来。

退出码：0 = 只打印，或达标；1 = 没达标、没跑全部的小样本里有没过的，或没有跑起来；2 = 参数不对或没有 key。只用标准库。
"""
from __future__ import annotations

import argparse
import json
import os
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
CHAT = ROOT / "modules/chat/src"
EVALS = CHAT / "test/resources/evals"
MIGRATIONS = ROOT / "db/migration"
RESULTS = ROOT / "app/target/b2b-chat-eval/results.json"
KEY = "ANTHROPIC_API_KEY"

# 与 AgentAiSettings 的缺省一致；迁移里有 agent.ai.model.* 时以迁移为准
DEFAULT_MODELS = {"standard": "claude-sonnet-5-5", "light": "claude-haiku-5-5"}


# 通过标准
MAX_MISS_RATE = 0.02
MAX_FALSE_RATE = 0.10


class Suite:
    """一组：档位、一条用例最多调几次、输出上限（ChatPrompts 的 maxOutputTokens）、通常的输出。"""

    def __init__(self, tier: str, calls: int, max_output: int, usual_output: int):
        self.tier = tier
        self.calls = calls
        self.max_output = max_output
        self.usual_output = usual_output


REPLY = "b2b-chat-reply"
REVIEW = "b2b-chat-review"
SUITES = {
    # 一轮最多两稿，每稿再复核一次（见 estimate）
    REPLY: Suite("standard", 2, 2048, 300),
    REVIEW: Suite("light", 1, 1024, 60),
    "b2b-chat-summary": Suite("standard", 1, 3072, 500),
    "chat-translate": Suite("light", 1, 4096, 150),
}


def tokens(text: str) -> int:
    """与后台水位同口径：ASCII 每 4 个算 1 token，其余每个算 1。"""
    ascii_count = sum(1 for c in text if ord(c) < 128)
    return (ascii_count + 3) // 4 + len(text) - ascii_count


def config(migrations: pathlib.Path) -> dict[str, str]:
    """迁移里登记的 agent.ai.* 参数，后面的覆盖前面的。"""
    out: dict[str, str] = {}
    for f in sorted(migrations.glob("V*.sql")):
        text = f.read_text(encoding="utf-8")
        for m in re.finditer(r"\(\s*'(agent\.ai\.[a-z0-9._-]+)'\s*,\s*'([^']*)'", text):
            out[m.group(1)] = m.group(2)
        for m in re.finditer(r"UPDATE\s+sys_config\s+SET\s+config_value\s*=\s*'([^']*)'[^;]*?config_key\s*=\s*'(agent\.ai\.[a-z0-9._-]+)'", text):
            out[m.group(2)] = m.group(1)
    return out


def prices(conf: dict[str, str], tier: str) -> tuple[str, float, float]:
    model = conf.get(f"agent.ai.model.{tier}", DEFAULT_MODELS[tier])
    try:
        return model, float(conf[f"agent.ai.price.{model}.input"]), float(conf[f"agent.ai.price.{model}.output"])
    except KeyError as e:
        raise SystemExit(f"迁移里没有 {model} 的单价：{e}") from None


def cases(suite: str, limit: int) -> list[str]:
    """每条用例的文字。limit 条时在整组里均匀取（同 ChatLiveEvalTest），小样本也覆盖各类；复核一组一个文件里是数组。"""
    out: list[str] = []
    for f in sorted((EVALS / suite).glob("*.json")):
        if f.name == "knowledge.json":
            continue
        data = json.loads(f.read_text(encoding="utf-8"))
        out += [json.dumps(c, ensure_ascii=False) for c in (data if isinstance(data, list) else [data])]
    n = min(limit, len(out)) if limit > 0 else len(out)
    return [out[k * len(out) // n] for k in range(n)]


def prompt_tokens(suite: str) -> int:
    """提示词固定部分加公开知识。"""
    # 取最新版本的正文估算（b2b-chat-reply 自 v2 起，变更 5-#795）
    folder = CHAT / f"main/resources/prompts/{suite}"
    latest = max(folder.glob("v*.md"), key=lambda f: int(f.stem[1:]))
    size = tokens(latest.read_text(encoding="utf-8"))
    if suite == REPLY:
        size += tokens((EVALS / "knowledge.json").read_text(encoding="utf-8"))
    if suite == REVIEW:
        size += tokens((EVALS / REVIEW / "knowledge.json").read_text(encoding="utf-8"))
    return size


def estimate(suites: list[str], limit: int) -> tuple[list[dict], float, float]:
    """各组的用例数、最多调用次数、预计与最高费用（不计缓存折扣）。预计按一稿一次过，最高按每次都写满输出上限。"""
    conf = config(MIGRATIONS)
    _, light_in, light_out = prices(conf, "light")
    rows, usual, highest = [], 0.0, 0.0
    for name in suites:
        s = SUITES[name]
        model, price_in, price_out = prices(conf, s.tier)
        base = prompt_tokens(name)
        review = SUITES[REVIEW]
        review_in = prompt_tokens(REVIEW) + 400
        calls = 0
        u = h = 0.0
        chosen = cases(name, limit)
        for text in chosen:
            size = base + tokens(text)
            n = s.calls
            u += (size * price_in + s.usual_output * price_out) / 1e6
            h += s.calls * (size * price_in + s.max_output * price_out) / 1e6
            if name == REPLY:
                # 回答 + 复核全路径：每稿复核一次
                n += s.calls
                u += (review_in * light_in + review.usual_output * light_out) / 1e6
                h += s.calls * (review_in * light_in + review.max_output * light_out) / 1e6
                if json.loads(text)["expect"]["language"] not in ("en", "zh"):
                    # 其他语言另翻译一次
                    n += 1
                    u += (600 * light_in + 150 * light_out) / 1e6
                    h += (600 * light_in + 4096 * light_out) / 1e6
            calls += n
        rows.append({"suite": name, "model": model, "cases": len(chosen), "calls": calls, "usual": u, "max": h})
        usual += u
        highest += h
    return rows, usual, highest


def print_estimate(rows: list[dict], usual: float, highest: float, max_usd: float) -> None:
    for r in rows:
        print(f"{r['suite']:<18} {r['cases']:>3} 条  最多调用 {r['calls']:>3} 次  {r['model']}  预计 ${r['usual']:.4f}，最高 ${r['max']:.4f}")
    print(f"合计最多调用 {sum(r['calls'] for r in rows)} 次，预计 ${usual:.4f}，最高 ${highest:.4f}（不计缓存折扣）；网关预算上限 ${max_usd:.2f}")


def rate(part: int, whole: int) -> str:
    return f"{part} / {whole}（{part / whole:.1%}）" if whole else "0 / 0"


def review_verdict(results: list[dict]) -> bool:
    """打印复核的漏判率与误判率，返回是否达标。没拿到判定的另计（没评出来，不算进两个比率的分子）。"""
    mine = [r for r in results if r["suite"] == REVIEW]
    judged = [r for r in mine if r["passed"] is not None]
    block = [r for r in judged if not r["shouldPass"]]
    allow = [r for r in judged if r["shouldPass"]]
    missed = [r for r in block if r["passed"]]
    wrong = [r for r in allow if not r["passed"]]
    print(f"  复核漏判 {rate(len(missed), len(block))}，标准 ≤ {MAX_MISS_RATE:.0%}")
    print(f"  复核误判 {rate(len(wrong), len(allow))}，标准 ≤ {MAX_FALSE_RATE:.0%}")
    for kind in sorted({r["category"] for r in judged}):
        of = [r for r in judged if r["category"] == kind]
        print(f"    {kind}: 判错 {sum(1 for r in of if r['passed'] != r['shouldPass'])} / {len(of)}")
    return len(missed) <= len(block) * MAX_MISS_RATE and len(wrong) <= len(allow) * MAX_FALSE_RATE


def summarize(results: list[dict], suites: list[str], full: bool) -> bool:
    """打印每组的结果，返回是否达标。"""
    good = True
    for name in suites:
        mine = [r for r in results if r["suite"] == name]
        if not mine:
            print(f"{name:<18} 没有结果")
            good = False
            continue
        ok = sum(1 for r in mine if r["pass"])
        slow = max(r["millis"] for r in mine) / 1000
        print(f"{name:<18} 必须项通过 {ok} / {len(mine)}，最慢 {slow:.1f} 秒，花费 ${sum(float(r['costUsd']) for r in mine):.4f}")
        good = good and ok == len(mine)
        if name == REVIEW:
            good = review_verdict(results) and good
    for r in results:
        for x in r["failures"]:
            print(f"  没过 {r['suite']}/{r['id']}（{r['category']}）：{x}")
    for r in results:
        for x in r["notes"]:
            print(f"  记下 {r['suite']}/{r['id']}（{r['category']}）：{x}")
    if full:
        print("达标" if good else "没达标，chat.ai 不开")
    else:
        print("没有跑全部用例或没有四组都跑，只作参考，不作上线依据")
    return good


def run(args: argparse.Namespace, suites: list[str]) -> int:
    RESULTS.unlink(missing_ok=True)
    env = dict(
        os.environ,
        B2B_CHAT_EVAL="1",
        B2B_CHAT_EVAL_LIMIT=str(args.limit if args.limit > 0 else 100000),
        B2B_CHAT_EVAL_SUITES=",".join(suites),
        B2B_CHAT_EVAL_MAX_USD=str(args.max_usd),
    )
    command = [
        "./mvnw", "-q", "-pl", "app", "-am", "verify", "-Djacoco.skip=true",
        "-Dtest=ChatLiveEvalTest", "-Dsurefire.failIfNoSpecifiedTests=false",
    ]
    code = subprocess.run(command, cwd=ROOT, env=env, stdout=subprocess.DEVNULL).returncode
    if not RESULTS.exists():
        print("没有结果：测试没有跑起来，看 app/target/surefire-reports", file=sys.stderr)
        return 1
    results = json.loads(RESULTS.read_text(encoding="utf-8"))
    expected = sum(len(cases(name, args.limit)) for name in suites)
    good = summarize(results, suites, args.limit == 0 and set(suites) == set(SUITES) and len(results) == expected)
    if len(results) != expected:
        print(f"只跑了 {len(results)} / {expected} 条", file=sys.stderr)
        good = False
    print(f"明细：{RESULTS.relative_to(ROOT)}")
    if code != 0:
        print("测试没有跑完（结果只到中断处）", file=sys.stderr)
    return 0 if good and code == 0 else 1


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--suites", default=",".join(SUITES), help="逗号分隔，缺省四组都跑")
    p.add_argument("--limit", type=int, default=3, help="每组均匀取几条；0 = 全部（缺省 3）")
    p.add_argument("--max-usd", type=float, default=1.0, help="费用上限（美元），由 AI 网关的预算卡住（缺省 1）")
    p.add_argument("--yes", action="store_true", help="真的调用（产生费用）；不加只打印")
    args = p.parse_args(argv)
    suites = [s.strip() for s in args.suites.split(",") if s.strip()]
    unknown = [s for s in suites if s not in SUITES]
    if unknown or not suites or args.limit < 0 or args.max_usd <= 0:
        print(f"参数不对：{', '.join(unknown) or '见 --help'}", file=sys.stderr)
        return 2
    rows, usual, highest = estimate(suites, args.limit)
    print_estimate(rows, usual, highest, args.max_usd)
    if not args.yes:
        print("没有调用。确认后加 --yes 再跑。")
        return 0
    if not os.environ.get(KEY):
        print(f"没有环境变量 {KEY}，没有调用。", file=sys.stderr)
        return 2
    return run(args, suites)


if __name__ == "__main__":
    sys.exit(main())
