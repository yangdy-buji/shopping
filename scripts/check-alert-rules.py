#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""告警规则静态校验（变更 iteration-5 #456）：之前只校验 YAML 语法，规则引用了不存在的指标时 noDataState: OK，永远不会触发也不会报错。

检查四件事：
1. 结构：uid 不重复；condition、threshold 的 expression 指向存在的 refId；severity 是 P1 / P2 / P3；for 能解析；
2. runbook_url 指向的文件与小节存在（基线 §6：每条 P1 / P2 都要有 runbook）；
3. 每条 PromQL 过 promtool 解析（docker 跑 prom/prometheus 里的 promtool，见 PROMTOOL_IMAGE；--no-promtool 跳过）；
4. 规则与看板引用的指标确实由代码注册（扫 Java 的 Micrometer 注册，按 Prometheus 命名规则推导名字），框架指标走 FRAMEWORK_METRICS 白名单。
5. 少数规则基于日志（datasourceUid: loki，LogQL；变更 iteration-5 #768）：不过 promtool、不查指标注册，但必须带 {service="…"} 选择器、
   行过滤（|= / |~）与聚合（sum / count_over_time 等），防止写成匹配全部日志或永不匹配的查询。

只用标准库：本机与 CI 的 script-tests 步骤都没有装 PyYAML。解析器只认本仓库规则文件的写法，认不出的写法（如块标量）直接报错，不静默跳过：
提取到的 PromQL / LogQL 表达式数必须分别等于 datasourceUid: prometheus / loki 的行数。

6. 规则里不用 ${…}，阈值是数字或启动时替换的占位符（PLACEHOLDERS，compose.yaml 的 lgtm 命令替换）：Grafana 不展开规则模型里的环境变量，
   写成 params: [${X}] 会让整个文件解析失败、Grafana 反复重启（2026-12-27 正式机彩排）。

用法：python3 scripts/check-alert-rules.py [--no-promtool]
"""
from __future__ import annotations

import argparse
import json
import pathlib
import re
import shutil
import subprocess
import sys
from dataclasses import dataclass, field

ROOT = pathlib.Path(__file__).resolve().parent.parent
RULES = ROOT / "deploy/docker/grafana/provisioning/alerting/shop-alert-rules.yaml"
DASHBOARDS = ROOT / "deploy/docker/grafana/dashboards"
COMPOSE = ROOT / "compose.yaml"
PROMTOOL_IMAGE = "prom/prometheus:v2.55.1"
# lgtm 启动命令会换成数字的占位符
PLACEHOLDERS = {"__MAIL_DAILY_VOLUME_WARN__"}

# 框架自带指标（不在本仓库代码里注册）：用到才列，逐个写全名，防止把写错的名字放过去。来源写在右边。
FRAMEWORK_METRICS = {
    "up",  # Prometheus 抓取
    "http_server_requests_seconds_bucket",  # Spring MVC 观测
    "http_server_requests_seconds_count",
    "http_server_requests_seconds_sum",
    "http_server_requests_seconds_max",
    "jvm_memory_used_bytes",  # Micrometer JVM
    "jvm_memory_max_bytes",
    "jvm_gc_pause_seconds_sum",
    "jvm_gc_pause_seconds_count",
    "jvm_threads_live_threads",
    "jvm_threads_states_threads",
    "process_cpu_usage",
    "system_cpu_usage",
    "process_start_time_seconds",
    "hikaricp_connections_pending",  # Hikari
    "hikaricp_connections_active",
    "hikaricp_connections_idle",
    "hikaricp_connections_max",
    "hikaricp_connections",
    "hikaricp_connections_timeout_total",
    "hikaricp_connections_acquire_seconds_sum",
    "hikaricp_connections_acquire_seconds_count",
    "hikaricp_connections_acquire_seconds_max",
    "node_filesystem_avail_bytes",  # alloy prometheus.exporter.unix（job="host"，稳定性评估 2026-12-19）
    "node_filesystem_size_bytes",
    "node_memory_MemAvailable_bytes",
    "node_memory_MemTotal_bytes",
    "redis_memory_used_bytes",  # alloy prometheus.exporter.redis（job="redis"）
    "redis_memory_max_bytes",
    "shop_backup_last_success_timestamp_seconds",  # scripts/ops/mysql-backup.sh 写的 textfile
}

PROMQL_WORDS = {
    # 聚合与关键字
    "sum", "min", "max", "avg", "count", "stddev", "stdvar", "topk", "bottomk", "quantile", "count_values", "group",
    "by", "without", "on", "ignoring", "group_left", "group_right", "and", "or", "unless", "offset", "bool",
    # 函数
    "abs", "absent", "absent_over_time", "ceil", "changes", "clamp", "clamp_max", "clamp_min", "day_of_month",
    "day_of_week", "days_in_month", "delta", "deriv", "exp", "floor", "histogram_quantile", "holt_winters", "hour",
    "idelta", "increase", "irate", "label_join", "label_replace", "ln", "log10", "log2", "minute", "month",
    "predict_linear", "rate", "resets", "round", "scalar", "sgn", "sort", "sort_desc", "sqrt", "time", "timestamp",
    "vector", "year", "avg_over_time", "min_over_time", "max_over_time", "sum_over_time", "count_over_time",
    "quantile_over_time", "stddev_over_time", "stdvar_over_time", "last_over_time", "present_over_time",
    # 数字字面量
    "inf", "nan", "Inf", "NaN", "e",
}


@dataclass
class Rule:
    uid: str
    line: int
    condition: str = ""
    severity: str = ""
    for_: str = ""
    runbook: str = ""
    ref_ids: list[str] = field(default_factory=list)
    threshold_refs: list[str] = field(default_factory=list)
    exprs: list[tuple[int, str]] = field(default_factory=list)
    logql: list[tuple[int, str]] = field(default_factory=list)
    annotations: list[tuple[int, str]] = field(default_factory=list)


def _unquote(raw: str, lineno: int) -> str:
    raw = raw.strip()
    if raw[:1] in "|>":
        raise ValueError(f"第 {lineno} 行：不支持块标量写法，改成单引号字符串")
    if raw.startswith("'") and raw.endswith("'") and len(raw) >= 2:
        return raw[1:-1].replace("''", "'")
    if raw.startswith('"') and raw.endswith('"') and len(raw) >= 2:
        return json.loads(raw)
    return raw


def parse_rules(text: str) -> list[Rule]:
    rules: list[Rule] = []
    current: Rule | None = None
    prometheus_lines = 0
    loki_lines = 0
    datasource = ""
    for no, line in enumerate(text.splitlines(), 1):
        stripped = line.strip()
        if stripped.startswith("#") or not stripped:
            continue
        if stripped.startswith("- uid:"):
            current = Rule(uid=_unquote(stripped[len("- uid:"):], no), line=no)
            rules.append(current)
            continue
        if stripped.startswith("datasourceUid:"):
            datasource = _unquote(stripped[len("datasourceUid:"):], no)
            if datasource == "prometheus":
                prometheus_lines += 1
            elif datasource == "loki":
                loki_lines += 1
        if current is None:
            continue
        if stripped.startswith("condition:"):
            current.condition = _unquote(stripped[len("condition:"):], no)
        elif stripped.startswith("- refId:"):
            current.ref_ids.append(_unquote(stripped[len("- refId:"):], no))
        elif stripped.startswith("expression:"):
            current.threshold_refs.append(_unquote(stripped[len("expression:"):], no))
        elif stripped.startswith("expr:"):
            target = current.logql if datasource == "loki" else current.exprs
            target.append((no, _unquote(stripped[len("expr:"):], no)))
        elif stripped.startswith("severity:"):
            current.severity = _unquote(stripped[len("severity:"):], no)
        elif stripped.startswith("for:"):
            current.for_ = _unquote(stripped[len("for:"):], no)
        elif stripped.startswith("runbook_url:"):
            current.runbook = _unquote(stripped[len("runbook_url:"):], no)
        elif stripped.startswith(("summary:", "description:")):
            key = stripped.split(":", 1)[0]
            current.annotations.append((no, _unquote(stripped[len(key) + 1:], no)))
    extracted = sum(len(r.exprs) for r in rules)
    if extracted != prometheus_lines:
        raise ValueError(
            f"提取到 {extracted} 条表达式，但有 {prometheus_lines} 处 datasourceUid: prometheus：解析器漏了写法，不能静默跳过"
        )
    logs = sum(len(r.logql) for r in rules)
    if logs != loki_lines:
        raise ValueError(f"提取到 {logs} 条 LogQL，但有 {loki_lines} 处 datasourceUid: loki：解析器漏了写法，不能静默跳过")
    return rules


_PARAMS = re.compile(r"\bparams:\s*(.*)$")
_NUMBER = re.compile(r"-?\d+(\.\d+)?([eE][+-]?\d+)?")


def check_thresholds(text: str, compose: str) -> list[str]:
    """阈值必须是数字或已登记的占位符；规则文件不用 ${…}；用到的占位符要在 compose.yaml 里替换。"""
    errors: list[str] = []
    for no, line in enumerate(text.splitlines(), 1):
        if line.strip().startswith("#"):
            continue
        if "${" in line:
            errors.append(f"第 {no} 行含 ${{…}}：Grafana 不展开规则里的环境变量，改用占位符（PLACEHOLDERS）")
        for name in sorted(set(re.findall(r"__[A-Z][A-Z0-9_]*__", line))):
            if name not in PLACEHOLDERS:
                errors.append(f"第 {no} 行：占位符 {name} 没有登记")
            elif f"s/{name}/" not in compose:
                errors.append(f"第 {no} 行：compose.yaml 的 lgtm 命令没有替换占位符 {name}")
        m = _PARAMS.search(line)
        if not m:
            continue
        values = re.match(r"\[([^\[\]]*)\]", m.group(1))
        items = [v.strip() for v in values.group(1).split(",")] if values else [m.group(1)]
        for v in items:
            if v not in PLACEHOLDERS and not _NUMBER.fullmatch(v):
                errors.append(f"第 {no} 行：阈值 {v!r} 不是数字")
    return errors


def slug(heading: str) -> str:
    """GitHub 小节锚点：小写，去标点（保留连字符、下划线与中文），空格变连字符。"""
    s = heading.strip().lower()
    s = re.sub(r"[^\w\- ]", "", s, flags=re.UNICODE)
    return s.replace(" ", "-")


def check_structure(rules: list[Rule], root: pathlib.Path) -> list[str]:
    errors: list[str] = []
    seen: dict[str, int] = {}
    for r in rules:
        if r.uid in seen:
            errors.append(f"{r.uid}: uid 重复（第 {seen[r.uid]} 行与第 {r.line} 行）")
        seen[r.uid] = r.line
        if r.condition not in r.ref_ids:
            errors.append(f"{r.uid}: condition {r.condition!r} 不在 refId {r.ref_ids} 中")
        for ref in r.threshold_refs:
            if ref not in r.ref_ids:
                errors.append(f"{r.uid}: expression {ref!r} 不在 refId {r.ref_ids} 中")
        if r.severity not in {"P1", "P2", "P3"}:
            errors.append(f"{r.uid}: severity {r.severity!r} 不是 P1 / P2 / P3")
        if not re.fullmatch(r"\d+[smhd]", r.for_ or ""):
            errors.append(f"{r.uid}: for {r.for_!r} 不是合法时长")
        if not r.exprs and not r.logql:
            errors.append(f"{r.uid}: 没有 PromQL / LogQL 表达式")
        errors.extend(_check_logql(r))
        errors.extend(_check_runbook(r, root))
        errors.extend(_check_annotations(r))
    return errors


_LOGQL_SELECTOR = re.compile(r'\{[^{}]*\bservice="[a-z0-9-]+"[^{}]*\}')
_LOGQL_FILTER = re.compile(r'\|[=~]\s*"(?:\\.|[^"\\])+"')
_LOGQL_AGG = re.compile(r"^\s*(sum|count|max|min|avg)?\s*\(?\s*(count_over_time|rate|bytes_over_time|bytes_rate)\s*\(")


def _check_logql(r: Rule) -> list[str]:
    """LogQL 不过 promtool：至少要有服务选择器、非空行过滤与按时间窗的聚合（否则阈值比较的是日志行本身）。"""
    errors: list[str] = []
    for no, expr in r.logql:
        if not _LOGQL_SELECTOR.search(expr):
            errors.append(f'{r.uid}: 第 {no} 行 LogQL 缺 {{service="…"}} 选择器')
        if not _LOGQL_FILTER.search(expr):
            errors.append(f"{r.uid}: 第 {no} 行 LogQL 缺行过滤（|= \"…\" 或 |~ \"…\"）")
        if not _LOGQL_AGG.match(expr):
            errors.append(f"{r.uid}: 第 {no} 行 LogQL 不是按时间窗聚合（sum(count_over_time(…[10m])) 一类）")
    return errors


def _check_annotations(r: Rule) -> list[str]:
    """注解模板：不用 $ 变量（Grafana 13 provisioning 不还原 $$，$$labels 会展开失败），花括号成对。"""
    errors: list[str] = []
    for no, text in r.annotations:
        if "$" in text:
            errors.append(f"{r.uid}: 第 {no} 行注解含 $（写 .Labels.x / .Values.A.Value，不要写 $labels / $$labels）")
        if text.count("{{") != text.count("}}"):
            errors.append(f"{r.uid}: 第 {no} 行注解的 {{{{ 与 }}}} 不成对")
    return errors


def _check_runbook(r: Rule, root: pathlib.Path) -> list[str]:
    if not r.runbook:
        return [f"{r.uid}: 缺 runbook_url"]
    path, _, anchor = r.runbook.partition("#")
    target = root / path
    if not target.is_file():
        return [f"{r.uid}: runbook 文件不存在 {path}"]
    if anchor:
        headings = {
            slug(m.group(1))
            for m in re.finditer(r"^#{1,6}\s+(.+)$", target.read_text(encoding="utf-8"), flags=re.MULTILINE)
        }
        if anchor.lower() not in headings:
            return [f"{r.uid}: runbook 小节不存在 {r.runbook}"]
    return []


def metric_names(expr: str) -> set[str]:
    """从 PromQL 取指标名：去掉字符串、标签匹配、时间范围、by / on 的标签列表，剩下不是关键字与函数的标识符。"""
    e = re.sub(r"\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'", '""', expr)
    e = re.sub(r"\{[^{}]*\}", "", e)
    e = re.sub(r"\[[^\]]*\]", "", e)
    e = re.sub(r"\b(?:by|without|on|ignoring|group_left|group_right)\s*\([^)]*\)", " ", e)
    names = set()
    for m in re.finditer(r"(?<![\w.])[a-zA-Z_:][a-zA-Z0-9_:]*", e):
        word = m.group(0)
        if word not in PROMQL_WORDS:
            names.add(word)
    return names


_BUILDER = re.compile(
    r"\b(Counter|Gauge|Timer|DistributionSummary|FunctionCounter|FunctionTimer|LongTaskTimer|TimeGauge)"
    r"\s*\.\s*builder\s*\(\s*(\"[^\"]+\"|[A-Z_][A-Z0-9_]*)"
)
_REGISTRY = re.compile(r"\.\s*(counter|gauge|timer|summary)\s*\(\s*(\"[^\"]+\"|[A-Z_][A-Z0-9_]*)\s*[,)]")
_CONSTANT = re.compile(r"\bString\s+([A-Z_][A-Z0-9_]*)\s*=\s*\"([^\"]+)\"\s*;")
_KIND = {
    "Counter": "counter",
    "counter": "counter",
    "FunctionCounter": "counter",
    "Gauge": "gauge",
    "gauge": "gauge",
    "TimeGauge": "gauge",
    "Timer": "timer",
    "timer": "timer",
    "FunctionTimer": "timer",
    "LongTaskTimer": "timer",
    "DistributionSummary": "summary",
    "summary": "summary",
}


def prometheus_names(name: str, kind: str) -> set[str]:
    """Micrometer 名字 → Prometheus 暴露名（PrometheusNamingConvention）。"""
    base = re.sub(r"[^a-zA-Z0-9_:]", "_", name)
    if kind == "counter":
        return {base if base.endswith("_total") else base + "_total"}
    if kind == "gauge":
        return {base}
    if kind == "timer":
        base = base if base.endswith("_seconds") else base + "_seconds"
        return {base + s for s in ("_count", "_sum", "_max", "_bucket", "_active_count", "_duration_sum")}
    return {base + s for s in ("_count", "_sum", "_max", "_bucket")}


def registered_metrics(root: pathlib.Path) -> set[str]:
    """扫所有 src/main/java 的 Micrometer 注册。名字是字面量或同文件的 String 常量。"""
    found: set[str] = set()
    for path in root.rglob("src/main/java/**/*.java"):
        if "target" in path.parts or "node_modules" in path.parts:
            continue
        text = path.read_text(encoding="utf-8")
        constants = dict(_CONSTANT.findall(text))
        for pattern in (_BUILDER, _REGISTRY):
            for kind, raw in pattern.findall(text):
                name = raw.strip('"') if raw.startswith('"') else constants.get(raw)
                if name:
                    found |= prometheus_names(name, _KIND[kind])
    return found


def dashboard_exprs(directory: pathlib.Path) -> list[tuple[str, str]]:
    out: list[tuple[str, str]] = []

    def walk(node, source: str) -> None:
        if isinstance(node, dict):
            for k, v in node.items():
                if k == "expr" and isinstance(v, str):
                    out.append((source, v))
                else:
                    walk(v, source)
        elif isinstance(node, list):
            for v in node:
                walk(v, source)

    if directory.is_dir():
        for path in sorted(directory.glob("*.json")):
            walk(json.loads(path.read_text(encoding="utf-8")), path.name)
    return out


# 看板模板变量（$__rate_interval、$job）替换成合法的 PromQL 片段再解析
def _strip_dashboard_vars(expr: str) -> str:
    return re.sub(r"\$\{?[A-Za-z_]+\}?", "5m", expr)


def check_metrics(rules: list[Rule], registered: set[str], dashboards: list[tuple[str, str]]) -> list[str]:
    known = registered | FRAMEWORK_METRICS
    errors: list[str] = []
    for r in rules:
        for _, expr in r.exprs:
            for name in sorted(metric_names(expr) - known):
                errors.append(f"规则 {r.uid}: 指标 {name} 没有在代码中注册")
    for source, expr in dashboards:
        for name in sorted(metric_names(_strip_dashboard_vars(expr)) - known):
            errors.append(f"看板 {source}: 指标 {name} 没有在代码中注册")
    return errors


def promtool_available() -> bool:
    if not shutil.which("docker"):
        return False
    return subprocess.run(["docker", "info"], capture_output=True, check=False).returncode == 0


def check_promql(rules: list[Rule]) -> list[str]:
    """promtool check rules 从标准输入读：JSON 是合法 YAML；不挂目录（Colima 下临时目录不一定可见）。"""
    payload = {
        "groups": [
            {
                "name": "shop",
                "rules": [
                    {"alert": f"{r.uid}-{i}", "expr": expr.replace("$$", "$")}
                    for r in rules
                    for i, (_, expr) in enumerate(r.exprs)
                ],
            }
        ]
    }
    run = subprocess.run(
        ["docker", "run", "--rm", "-i", "--entrypoint", "promtool", PROMTOOL_IMAGE, "check", "rules", "--lint=none"],
        input=json.dumps(payload),
        capture_output=True,
        text=True,
        check=False,
    )
    if run.returncode != 0:
        return [f"promtool: {(run.stdout + run.stderr).strip()[:2000]}"]
    return []


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-promtool", action="store_true", help="跳过 PromQL 解析（没有 docker 时）")
    args = ap.parse_args(argv)
    text = RULES.read_text(encoding="utf-8")
    rules = parse_rules(text)
    errors = check_structure(rules, ROOT)
    errors += check_thresholds(text, COMPOSE.read_text(encoding="utf-8"))
    errors += check_metrics(rules, registered_metrics(ROOT), dashboard_exprs(DASHBOARDS))
    if not args.no_promtool:
        errors += check_promql(rules)
    for e in errors:
        print(e)
    print(f"{len(rules)} 条规则，{len(errors)} 个问题")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
