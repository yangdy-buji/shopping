#!/usr/bin/env python3
"""从买家接口契约快照生成接口参考文档（给前端与小程序对接用）。

用法：python3 scripts/docs/gen-buyer-api-reference.py
输入：frontend/api-client/openapi/buyer.json（由 AppIntegrationTest -Dopenapi.write=true 生成）
输出：docs/api/buyer-api-reference.md（生成文件，不要手改；接口变更后重新运行并提交）
"""
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
SPEC = ROOT / "frontend/api-client/openapi/buyer.json"
OUT = ROOT / "docs/api/buyer-api-reference.md"
PREFIX = "/api/buyer/v1"
MAX_DEPTH = 5

# 分组顺序与中文名；没列出的分组按字母序排在后面
GROUPS = [
    ("buyer-site", "站点设置"),
    ("buyer-auth", "登录与会话"),
    ("买家认证", "登录与会话（手机号、微信）"),
    ("buyer-account", "账户资料"),
    ("buyer-address", "收货地址"),
    ("buyer-geo", "行政区划"),
    ("buyer-catalog", "首页、类目与搜索"),
    ("buyer-product", "商品详情"),
    ("buyer-offer-services", "商品附加服务"),
    ("buyer-cart", "购物车"),
    ("buyer-checkout", "结算与提交订单"),
    ("buyer-payment-method", "支付方式"),
    ("buyer-order", "订单"),
    ("buyer-tracking", "物流"),
    ("buyer-carriers", "承运商"),
    ("buyer-invoice", "发票"),
    ("buyer-aftersale", "售后"),
    ("buyer-coupon", "优惠券与活动"),
    ("buyer-review", "评价与问答"),
    ("buyer-inbox", "站内信"),
    ("buyer-notification-preferences", "通知偏好"),
    ("buyer-assets", "收藏、足迹与买家资产"),
    ("buyer-cs", "客服"),
    ("buyer-help", "帮助中心"),
    ("buyer-vouchers", "服务券与凭证"),
    ("buyer-service-orders", "服务单（送装）"),
    ("buyer-recall", "召回"),
    ("buyer-privacy", "隐私权利"),
    ("buyer-analytics", "埋点"),
    ("buyer-growth-bio", "推广落地页"),
    ("csp-report-controller", "浏览器安全上报"),
]


def main():
    spec = json.loads(SPEC.read_text(encoding="utf-8"))
    schemas = spec.get("components", {}).get("schemas", {})

    def resolve(s):
        seen = None
        while s and "$ref" in s:
            seen = s["$ref"].rsplit("/", 1)[-1]
            s = schemas.get(seen, {})
        return s or {}, seen

    def render(s, depth, stack):
        """把 schema 渲染成接近 TypeScript 的写法。"""
        s, name = resolve(s)
        if name:
            if name in stack:
                return name + "（同上，递归）"
            stack = stack + [name]
        if "enum" in s:
            return " | ".join(json.dumps(v, ensure_ascii=False) for v in s["enum"])
        for key in ("oneOf", "anyOf"):
            if key in s:
                return " | ".join(render(x, depth, stack) for x in s[key])
        if "allOf" in s:
            merged = {"type": "object", "properties": {}}
            for part in s["allOf"]:
                part, _ = resolve(part)
                merged["properties"].update(part.get("properties", {}))
            s = merged
        t = s.get("type")
        if t == "array":
            return render(s.get("items", {}), depth, stack) + "[]"
        if t == "object" or "properties" in s:
            props = s.get("properties")
            if not props:
                extra = s.get("additionalProperties")
                if isinstance(extra, dict):
                    return "{ [key: string]: " + render(extra, depth, stack) + " }"
                return "object"
            if depth >= MAX_DEPTH:
                return name or "object"
            pad = "  " * (depth + 1)
            required = set(s.get("required", []))
            lines = ["{"]
            for key, sub in props.items():
                sub_resolved, _ = resolve(sub)
                note = (sub.get("description") or sub_resolved.get("description") or "").strip()
                note = " ".join(note.split())
                opt = "" if key in required else "?"
                line = f"{pad}{key}{opt}: {render(sub, depth + 1, stack)}"
                if note:
                    line += f"  // {note}"
                lines.append(line)
            lines.append("  " * depth + "}")
            return "\n".join(lines)
        if t == "string":
            fmt = s.get("format")
            return "string（ISO-8601 时间）" if fmt == "date-time" else "string（日期）" if fmt == "date" else "string"
        if t in ("integer", "number"):
            return "number"
        if t == "boolean":
            return "boolean"
        return "any"

    def body_schema(content):
        if not content:
            return None, None
        for media in ("application/json", "*/*"):
            if media in content:
                return media, content[media].get("schema")
        media = next(iter(content))
        return media, content[media].get("schema")

    by_tag = {}
    for path, methods in spec["paths"].items():
        for method, op in methods.items():
            if method not in ("get", "post", "put", "patch", "delete"):
                continue
            tag = (op.get("tags") or ["其他"])[0]
            by_tag.setdefault(tag, []).append((path, method.upper(), op))

    order = [t for t, _ in GROUPS if t in by_tag] + sorted(t for t in by_tag if t not in dict(GROUPS))
    names = dict(GROUPS)
    total = sum(len(v) for v in by_tag.values())

    def short(path):
        return path[len(PREFIX):] if path.startswith(PREFIX) else path

    out = []
    out.append("# 买家接口参考（生成文件）")
    out.append("")
    out.append(
        f"由 `scripts/docs/gen-buyer-api-reference.py` 从契约快照 `frontend/api-client/openapi/buyer.json` 生成，"
        f"共 {len(spec['paths'])} 个路径、{total} 个接口。**不要手改**；接口变更后重新生成并提交。"
    )
    out.append("")
    out.append(
        f"- 路径省略前缀 `{PREFIX}`（不以它开头的路径写全）。请求头、登录、错误格式、金额与 id 的写法见 [对接指南](README.md)。"
    )
    out.append("- 结构用接近 TypeScript 的写法：`?` 表示可能不返回或可不传；`//` 后是字段说明。id 一律是字符串。")
    out.append("- 响应只列 200 的结构；失败统一是 `{ code, message, details, traceId }`。")
    out.append("")
    out.append("## 目录")
    out.append("")
    for tag in order:
        out.append(f"- [{names.get(tag, tag)}](#{anchor(names.get(tag, tag))})（{len(by_tag[tag])}）")
    out.append("")

    for tag in order:
        title = names.get(tag, tag)
        ops = sorted(by_tag[tag], key=lambda x: (x[0], x[1]))
        out.append(f"## {title}")
        out.append("")
        out.append("| 方法 | 路径 | 说明 |")
        out.append("| --- | --- | --- |")
        for path, method, op in ops:
            out.append(f"| {method} | `{short(path)}` | {cell(op.get('summary') or '')} |")
        out.append("")
        for path, method, op in ops:
            out.append(f"### {method} {short(path)}")
            out.append("")
            if op.get("summary"):
                out.append(op["summary"])
                out.append("")
            if op.get("description"):
                out.append(op["description"].strip())
                out.append("")
            params = [p for p in op.get("parameters", []) if p.get("in") in ("path", "query", "header")]
            if params:
                out.append("| 参数 | 位置 | 类型 | 必填 | 说明 |")
                out.append("| --- | --- | --- | --- | --- |")
                where = {"path": "路径", "query": "查询", "header": "请求头"}
                for p in params:
                    ps = p.get("schema", {})
                    typ = render(ps, MAX_DEPTH, []).replace("\n", " ")
                    if "default" in ps:
                        typ += f"，缺省 {json.dumps(ps['default'], ensure_ascii=False)}"
                    out.append(
                        f"| `{p['name']}` | {where[p['in']]} | {cell(typ)} | {'是' if p.get('required') else '否'} |"
                        f" {cell(p.get('description') or '')} |"
                    )
                out.append("")
            media, req = body_schema((op.get("requestBody") or {}).get("content"))
            if req is not None:
                label = "请求体" if media in ("application/json", "*/*") else f"请求体（{media}）"
                out.append(f"{label}：")
                out.append("")
                out.append("```ts")
                out.append(render(req, 0, []))
                out.append("```")
                out.append("")
            responses = op.get("responses", {})
            ok = responses.get("200") or responses.get("201")
            _, resp = body_schema((ok or {}).get("content"))
            if resp is not None:
                out.append("响应：")
                out.append("")
                out.append("```ts")
                out.append(render(resp, 0, []))
                out.append("```")
                out.append("")
            elif "204" in responses or ok is not None:
                out.append("响应：无内容。")
                out.append("")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(out).rstrip("\n") + "\n", encoding="utf-8")
    print(f"{OUT.relative_to(ROOT)}: {total} 个接口")


def cell(text):
    return " ".join(str(text).split()).replace("|", "\\|")


def anchor(title):
    keep = []
    for ch in title.lower():
        if ch.isalnum() or ch in "-_":
            keep.append(ch)
        elif ch == " ":
            keep.append("-")
    return "".join(keep)


if __name__ == "__main__":
    sys.exit(main())
