#!/usr/bin/env python3
"""B2B 知识库文章的种子与发布脚本（AI 接待与人工验证用的文章，设计 22-B2B 贸易站 §7.4）。只用标准库。

文章在 scripts/b2b/kb_articles.json（编码 kb- 开头；category、sort、title{en,zh}、body{en,zh}，正文一行一条，与站点导入的格式一致），
来源对照见 docs/b2b/kb-sources.md。站点导入的 9 篇（site-note、site-packaging、site-terms、site-flow、faq-1…faq-5）会显示在站点上，
本脚本不改它们的内容，只在 --include-site 时才发布它们。

    scripts/b2b/kb_seed.py seed                      # 按编码新建或更新草稿；内容没变就跳过
    scripts/b2b/kb_seed.py publish kb-company ...    # 发布指定编码的最新草稿
    scripts/b2b/kb_seed.py publish --all-drafts      # 发布全部草稿（不含站点的 9 篇）
    scripts/b2b/kb_seed.py publish --all-drafts --include-site
    scripts/b2b/kb_seed.py list                      # 列出全部文章与状态

--admin 指定后台地址（缺省 B2B_ADMIN 或 http://localhost:8001）。登录复用 b2b_flows 的 Ctx：凭据来自 DEMO_ADMIN_EMAIL / DEMO_ADMIN_PASSWORD /
DEMO_ADMIN_TOTP_SECRET（或 B2B_DEMO_TOTP），缺省读 ~/.config/yuanyuan/dev.secrets 与 dev-admin-totp；不打印凭据。拒绝线上地址。
退出码：0 成功；1 接口出错或有发布失败；2 参数或配置有问题。
"""
from __future__ import annotations

import argparse
import importlib.util
import json
import os
import re
import sys
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEFAULT_DATA = HERE / "kb_articles.json"
CATEGORIES = {"COMPANY", "PROCESS", "SAMPLE", "PACKAGING", "TERMS", "AFTERSALE", "FAQ"}
KB = "/api/admin/v1/b2b/kb"
LIMITS = {"title": 200, "body": 8000}


def load_flows():
    spec = importlib.util.spec_from_file_location("b2b_flows", HERE / "b2b_flows.py")
    mod = importlib.util.module_from_spec(spec)
    sys.modules.setdefault("b2b_flows", mod)
    spec.loader.exec_module(mod)
    return mod


def is_site_code(code: str) -> bool:
    """站点导入的文章（显示在站点上）：site-* 与 faq-N。"""
    return code.startswith("site-") or re.fullmatch(r"faq-\d+", code) is not None


class DataError(Exception):
    pass


def load_articles(path: Path) -> list[dict]:
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise DataError(f"读不了数据文件 {path}：{e}") from e
    if not isinstance(data, list) or not data:
        raise DataError("数据文件应是非空数组")
    seen = set()
    for a in data:
        code = a.get("code") if isinstance(a, dict) else None
        if not isinstance(code, str) or not code.startswith("kb-"):
            raise DataError(f"编码须以 kb- 开头：{code!r}")
        if is_site_code(code) or code in seen:
            raise DataError(f"编码重复或占用站点编码：{code}")
        seen.add(code)
        if len(code) > 64:
            raise DataError(f"{code}：编码超过 64 字符")
        if a.get("category") not in CATEGORIES:
            raise DataError(f"{code}：category 须是 {sorted(CATEGORIES)} 之一")
        if a["category"] == "FAQ":
            raise DataError(f"{code}：FAQ 分类的文章会显示在站点上，不在本脚本范围")
        if not isinstance(a.get("sort"), int):
            raise DataError(f"{code}：sort 须是整数")
        for field in ("title", "body"):
            v = a.get(field)
            for lang in ("en", "zh"):
                text = v.get(lang) if isinstance(v, dict) else None
                if not isinstance(text, str) or not text.strip():
                    raise DataError(f"{code}：{field}.{lang} 不能为空")
                if len(text) > LIMITS[field]:
                    raise DataError(f"{code}：{field}.{lang} 超过 {LIMITS[field]} 字符")
    return data


def payload(a: dict) -> dict:
    return {"code": a["code"], "category": a["category"], "sort": a["sort"],
            "title": {"en": a["title"]["en"], "zh": a["title"]["zh"]},
            "body": {"en": a["body"]["en"], "zh": a["body"]["zh"]}}


def same_as_latest(a: dict, existing: dict) -> bool:
    latest = existing.get("latest") or {}
    return (existing.get("category") == a["category"] and existing.get("sort") == a["sort"]
            and (latest.get("title") or {}).get("en") == a["title"]["en"]
            and (latest.get("title") or {}).get("zh") == a["title"]["zh"]
            and (latest.get("body") or {}).get("en") == a["body"]["en"]
            and (latest.get("body") or {}).get("zh") == a["body"]["zh"])


def reasons_of(body) -> str:
    details = (body or {}).get("details") if isinstance(body, dict) else None
    rs = (details or {}).get("reasons") or []
    why = ", ".join(str(x.get("text") or x.get("key") or "") for x in rs if isinstance(x, dict))
    code = (body or {}).get("code") if isinstance(body, dict) else ""
    return f"{code or ''} {why}".strip()


class Api:
    """后台请求：会话过期（401）重新登录一次。call 返回 (状态码, JSON)。测试里换成假的。"""

    def __init__(self, ctx):
        self.ctx = ctx

    def call(self, method: str, path: str, body=None):
        for attempt in (0, 1):
            r = self.ctx.admin().req(method, path, body)
            if r.status == 401 and attempt == 0:
                self.ctx._admin = None
                continue
            return r.status, r.json
        raise AssertionError("unreachable")


def fetch_all(api) -> dict[str, dict]:
    st, arts = api.call("GET", KB)
    if st != 200 or not isinstance(arts, list):
        raise RuntimeError(f"读知识库列表失败：{st}")
    return {x["code"]: x for x in arts}


def cmd_seed(api, articles: list[dict], out) -> int:
    existing = fetch_all(api)
    created = updated = unchanged = failed = 0
    for a in articles:
        code = a["code"]
        cur = existing.get(code)
        if cur is not None and same_as_latest(a, cur):
            unchanged += 1
            print(f"  没变 {code}", file=out)
            continue
        if cur is None:
            st, body = api.call("POST", KB, payload(a))
        else:
            st, body = api.call("PUT", f"{KB}/{cur['id']}", payload(a))
        if 200 <= st < 300:
            if cur is None:
                created += 1
            else:
                updated += 1
            print(f"  {'新建' if cur is None else '更新'} {code}", file=out)
        else:
            failed += 1
            print(f"  失败 {code}：{st} {reasons_of(body)}".rstrip(), file=out)
    print(f"草稿：新建 {created}，更新 {updated}，没变 {unchanged}，失败 {failed}", file=out)
    return 1 if failed else 0


def cmd_publish(api, codes: list[str], all_drafts: bool, include_site: bool, out) -> int:
    existing = fetch_all(api)
    if codes:
        blocked = [c for c in codes if is_site_code(c) and not include_site]
        if blocked:
            print(f"站点编码需要 --include-site 才能发布：{', '.join(blocked)}", file=out)
            return 2
        missing = [c for c in codes if c not in existing]
        if missing:
            print(f"后台没有这些编码：{', '.join(missing)}", file=out)
            return 2
        targets = codes
    elif all_drafts:
        targets = [c for c, x in existing.items()
                   if (x.get("latest") or {}).get("status") == "DRAFT" and (include_site or not is_site_code(c))]
    else:
        print("请指定编码，或用 --all-drafts", file=out)
        return 2
    ok = skipped = failed = 0
    for code in sorted(targets):
        art = existing[code]
        if (art.get("latest") or {}).get("status") != "DRAFT":
            skipped += 1
            print(f"  跳过 {code}：最新版本不是草稿（已发布）", file=out)
            continue
        st, body = api.call("POST", f"{KB}/{art['id']}/publish", None)
        if 200 <= st < 300:
            ok += 1
            print(f"  已发布 {code}", file=out)
        else:
            failed += 1
            print(f"  发布失败 {code}：{st} {reasons_of(body)}".rstrip(), file=out)
    print(f"发布：成功 {ok}，跳过 {skipped}，失败 {failed}", file=out)
    return 1 if failed else 0


def status_of(x: dict) -> str:
    latest, pub = x.get("latest") or {}, x.get("published")
    if latest.get("status") == "PUBLISHED":
        return "已发布"
    return "草稿（已有发布版）" if pub else "草稿"


def cmd_list(api, out) -> int:
    existing = fetch_all(api)
    rows = sorted(existing.values(), key=lambda x: (is_site_code(x["code"]) is False, x["category"], x["sort"], x["code"]))
    print(f"{'编码':<24}{'分类':<11}{'序':>4}  {'启用':<5}{'状态':<12}标题", file=out)
    for x in rows:
        title = ((x.get("published") or x.get("latest") or {}).get("title") or {})
        print(f"{x['code']:<24}{x['category']:<11}{x['sort']:>4}  {'是' if x.get('enabled') else '否':<5}{status_of(x):<12}"
              f"{title.get('en', '')} / {title.get('zh', '')}", file=out)
    drafts = sum(1 for x in rows if status_of(x) != "已发布")
    print(f"共 {len(rows)} 篇，已发布 {len(rows) - drafts}，未发布或有新草稿 {drafts}", file=out)
    return 0


def parse_args(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--admin", help="后台地址（缺省 B2B_ADMIN 或 http://localhost:8001）")
    p.add_argument("--data", default=str(DEFAULT_DATA), help="文章数据文件（缺省 scripts/b2b/kb_articles.json）")
    p.add_argument("--totp-file", help="管理员 TOTP 密钥文件（缺省 ~/.config/yuanyuan/dev-admin-totp）")
    sub = p.add_subparsers(dest="command", required=True)
    sub.add_parser("seed", help="按编码新建或更新草稿，内容没变就跳过")
    pp = sub.add_parser("publish", help="发布指定编码的最新草稿")
    pp.add_argument("codes", nargs="*", help="文章编码")
    pp.add_argument("--all-drafts", action="store_true", help="发布全部草稿")
    pp.add_argument("--include-site", action="store_true", help="同时处理站点导入的 9 篇（site-*、faq-N）")
    sub.add_parser("list", help="列出全部文章与状态")
    return p.parse_args(argv)


def main(argv=None, env=None, out=None, api=None) -> int:
    out = out or sys.stdout
    env = os.environ if env is None else env
    args = parse_args(argv)
    try:
        articles = load_articles(Path(args.data)) if args.command == "seed" else None
        if api is None:
            flows = load_flows()
            ns = argparse.Namespace(site=None, admin=args.admin, mailpit=None, totp_file=args.totp_file, no_fake_ip=True)
            ctx = flows.Ctx(ns, env, out)
            flows.refuse_production(后台=ctx.admin_url)
            ctx.credentials()
            api = Api(ctx)
            print(f"后台 {ctx.admin_url}", file=out)
        if args.command == "seed":
            return cmd_seed(api, articles, out)
        if args.command == "publish":
            return cmd_publish(api, args.codes, args.all_drafts, args.include_site, out)
        return cmd_list(api, out)
    except DataError as e:
        print(f"数据错误：{e}", file=out)
        return 2
    except Exception as e:  # ConfigError、StepFail、网络错误：不带凭据
        name = e.__class__.__name__
        print(f"{'配置错误' if name == 'ConfigError' else '失败'}：{e}", file=out)
        return 2 if name == "ConfigError" else 1


if __name__ == "__main__":
    sys.exit(main())
