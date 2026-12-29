#!/usr/bin/env python3
"""「相关」模式的测试选择（用户 2026-11-30 批准分层门禁；设计变更 platform-spi #930）。

用法（在仓库根目录执行）：
  select_app_tests.py <基线分支> --out-dir <目录>          按 `git diff <基线>...HEAD` 的改动选择
  select_app_tests.py --units modules/payment[,…] [--out-dir <目录>]   直接给可相关单元（演练用）
退出 0 并写出：
  <目录>/test-filter.txt     一行，surefire `-Dtest=` 的值（各模块与 app 选中测试类，路径形式 com/yuanyuan/X.java，逗号分隔）
  <目录>/selected-tests.txt  人读的选择结果（改动单元、跑单测的模块、app 选中的类及选中原因）
改动不全是可相关单元（change_scope.related_unit 为 None）时退出 3；其他错误退出 2。调用方（local-ci）一律退回整套 verify。

选择规则：
1. 单测：改动模块及（按各 pom 的依赖，含 test scope）传递依赖它们的模块的 src/test/java 下全部测试类（文件名同 surefire 缺省
   includes：Test*、*Test、*Tests、*TestCase；接入包的 *TckTest 由 plugin-tck 执行照跑，不进列表）。shop-app 除外，见 2。
2. app 集成测试（app/src/test/java）：
   a. 固定核心集 CORE（模块边界、架构规则、菜单权限、启动与 OpenAPI 一致性、下单支付主链路）；
   b. 不起 Spring 上下文也不起容器的轻测试全选（扫描整个 classpath 的守护：文案 key、定时任务、扩展点目录……，按包选不到它们）；
   c. 引用改动模块的：源码含改动模块的包（`com.yuanyuan.<包>`，含 api 包与同包声明）、该模块事件包 `com.yuanyuan.events.<包>`，
      或 HTTP 路径——web/** 里引用该模块包的 controller 的映射路径（类级映射只是版本根如 /api/admin/v1 时改取方法级映射），
      接口模块本身则是其路径根（/api/buyer/v1/ 等）；
   d. 按简单类名在 app 测试源码间建引用图取传递闭包：经共享夹具（TradeTestDoubles、*TestAccess、*Support、EasyPostStub…）
      间接引用改动模块的测试类也选中；继承自起容器的基类的测试算“重”测试；
   e. 本次改动的 app 测试类本身（及引用它的测试类）。
   f. 提示文案资源（可相关单元 `i18n`，#931）：各模块与 app 里读文案资源的测试（I18N_READERS：ShopMessages、MessageSource、
      messages*.properties……），以及源码含改动 key（`"KEY"`）或改动前旧文案（去掉占位符后最长一段，至少 I18N_MIN_TEXT 个字符）的测试；
      文案改动不跑 common-core 的下游单测。
3. 选中的“重”测试（起 Spring 上下文或容器）超过全部重测试的 APP_ALL_RATIO 时，app 测试全跑（与跑整套差别不大，避免误差）。
"""
from __future__ import annotations

import argparse
import importlib.util
import os
import re
import subprocess
import sys
from pathlib import Path, PurePosixPath

_here = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("change_scope", _here / "change_scope.py")
change_scope = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(change_scope)

APP_TEST_ROOT = "app/src/test/java"
# 固定核心集（app 测试类，相对 APP_TEST_ROOT 的路径）。下单支付主链路选 TradeChainIntegrationTest（不用替身，真实 HTTP：
# 购物车 → 结算 → stripe-mock 支付 → 履约 → 退款）与 PaymentFlowIntegrationTest（支付与账本、webhook、退款）。
CORE = (
    "com/yuanyuan/ModularityTest.java",
    "com/yuanyuan/ArchitectureRulesTest.java",
    "com/yuanyuan/app/ops/MenuPermissionAlignmentTest.java",
    "com/yuanyuan/AppIntegrationTest.java",
    "com/yuanyuan/TradeChainIntegrationTest.java",
    "com/yuanyuan/PaymentFlowIntegrationTest.java",
)
APP_ALL_RATIO = 0.6
# 提示文案资源（#931）：读文案资源的测试；旧文案片段最短长度
I18N_READERS = re.compile(r"ShopMessages|MessageSource|messages(_\w+)?\.properties|i18n/messages|LocaleContextHolder")
I18N_MIN_TEXT = 8
# 接口模块的路径根
WEB_ROOTS = {
    "web/web-buyer": "/api/buyer/v1/",
    "web/web-admin": "/api/admin/v1/",
    "web/web-seller": "/api/seller/v1/",
    "web/web-b2b": "/api/b2b/v1/",
    "web/web-open": "/open/",
    "web/web-hook": "/webhooks/",
}
# 起 Spring 上下文或容器的标记（“重”测试）
HEAVY_MARKERS = re.compile(
    r"@SpringBootTest|SharedMySql|SharedContainers|MySQLContainer|GenericContainer|@Testcontainers|@Container\b"
)
# pom 用正则读（只取本模块 artifactId 与 <dependencies> 里的内部依赖；不用 xml 库解析，免 XXE 告警，pom 结构简单固定）
_POM_DROP = re.compile(r"<!--.*?-->|<(parent|dependencyManagement|build|profiles|exclusions)>.*?</\1>", re.S)
_DEP = re.compile(r"<dependency>(.*?)</dependency>", re.S)
_TAG = {t: re.compile(rf"<{t}>\s*([^<\s]+)\s*</{t}>") for t in ("groupId", "artifactId")}
SKIP_DIRS = {"target", "node_modules", ".git", "third_party", "enforcer-fixtures", ".worktrees", ".claude"}


# ---------------------------------------------------------------------------------------------------------------- pom 图
def read_poms(root: Path) -> tuple[dict[str, str], dict[str, set[str]]]:
    """返回 (artifactId → 模块目录, artifactId → 直接依赖的内部 artifactId 集合，含各 scope)。"""
    dirs: dict[str, str] = {}
    deps: dict[str, set[str]] = {}
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        if "pom.xml" not in filenames:
            continue
        text = _POM_DROP.sub("", (Path(dirpath) / "pom.xml").read_text(encoding="utf-8", errors="ignore"))
        aid = _TAG["artifactId"].search(text)
        if aid is None:
            continue
        rel = Path(dirpath).relative_to(root).as_posix()
        dirs[aid.group(1)] = "." if rel == "." else rel
        ds = set()
        for d in _DEP.findall(text):
            g, a = _TAG["groupId"].search(d), _TAG["artifactId"].search(d)
            if g and a and g.group(1) in ("com.yuanyuan", "${project.groupId}"):
                ds.add(a.group(1))
        deps[aid.group(1)] = ds
    return dirs, deps


def downstream(changed: set[str], deps: dict[str, set[str]]) -> set[str]:
    """changed 及传递依赖它们的模块（artifactId）。"""
    rev: dict[str, set[str]] = {}
    for a, ds in deps.items():
        for d in ds:
            rev.setdefault(d, set()).add(a)
    out, todo = set(changed), list(changed)
    while todo:
        for b in rev.get(todo.pop(), ()):
            if b not in out:
                out.add(b)
                todo.append(b)
    return out


def module_tests(root: Path, module_dir: str) -> list[str]:
    """模块 src/test/java 下 surefire 缺省 includes 匹配的测试类（路径形式），不含 *TckTest。"""
    base = root / module_dir / "src" / "test" / "java"
    out = []
    if not base.is_dir():
        return out
    for f in sorted(base.rglob("*.java")):
        if change_scope.is_test_class_file(f.name) and not f.name.endswith("TckTest.java"):
            out.append(f.relative_to(base).as_posix())
    return out


# ------------------------------------------------------------------------------------------------------------- 关键字
def module_package(root: Path, module_dir: str) -> str | None:
    """模块 src/main/java 下所有 package 的最长公共前缀（如 platform-config → com.yuanyuan.config）。"""
    pkgs = set()
    for f in (root / module_dir / "src" / "main" / "java").rglob("*.java"):
        m = re.search(r"^package\s+([\w.]+)\s*;", f.read_text(encoding="utf-8", errors="ignore"), re.M)
        if m:
            pkgs.add(m.group(1))
    if not pkgs:
        return None
    split = [p.split(".") for p in pkgs]
    common = []
    for parts in zip(*split):
        if len(set(parts)) != 1:
            break
        common.append(parts[0])
    return ".".join(common) if len(common) >= 3 else None


MAPPING = re.compile(r"@(Request|Get|Post|Put|Delete|Patch)Mapping\b(\(([^)]*)\))?")
STRING = re.compile(r'"([^"]*)"')


def controller_paths(src: str) -> list[str]:
    """controller 源码里的映射路径：类级前缀 × 方法级路径。类级前缀已具体（多于版本根）时只取类级前缀。"""
    decl = re.search(r"^[ \t]*(?:public\s+|final\s+|abstract\s+)*class\s+\w+", src, re.M)
    cls = decl.start() if decl else 0
    prefixes, methods = [""], []
    for m in MAPPING.finditer(src):
        vals = [v for v in STRING.findall(m.group(3) or "") if v.startswith("/") or v == ""]
        if m.start() < cls and m.group(1) == "Request":
            prefixes = vals or [""]
        elif m.start() > cls:
            methods += vals or [""]
    out = []
    for p in prefixes:
        if is_specific(p):
            out.append(p)
        else:
            out += [p + x for x in methods]
    return out


def is_specific(path: str) -> bool:
    """路径（截到第一个 {）是否比接口模块的版本根更具体：/api/x/v1 后至少一段，/open、/webhooks 后至少一段。"""
    segs = [s for s in path.split("{", 1)[0].split("/") if s]
    if segs[:1] == ["api"]:
        return len(segs) >= 4
    return len(segs) >= 2


def path_key(path: str) -> str | None:
    key = path.split("{", 1)[0].rstrip("/")
    return key if is_specific(key) else None


def http_keys(root: Path, pkg: str) -> set[str]:
    """web/** 里引用 pkg 的 controller 的路径键。"""
    ref = re.compile(re.escape(pkg) + r"\b")
    keys: set[str] = set()
    for f in (root / "web").glob("*/src/main/java/**/*.java"):
        src = f.read_text(encoding="utf-8", errors="ignore")
        if "Mapping" not in src or not ref.search(src):
            continue
        for p in controller_paths(src):
            k = path_key(p)
            if k:
                keys.add(k)
    return keys


def unit_patterns(root: Path, unit: str) -> tuple[list[re.Pattern], list[str]]:
    """可相关单元 → (匹配 app 测试源码的正则, 说明)。"""
    pats: list[re.Pattern] = []
    notes: list[str] = []
    pkg = module_package(root, unit)
    if pkg:
        pats.append(re.compile(re.escape(pkg) + r"\b"))
        notes.append(pkg)
        if unit.startswith("modules/"):
            ev = "com.yuanyuan.events." + pkg.rsplit(".", 1)[-1]
            pats.append(re.compile(re.escape(ev) + r"\b"))
            notes.append(ev)
            keys = sorted(http_keys(root, pkg))
            pats += [re.compile(re.escape(k) + r"(?![\w-])") for k in keys]
            if keys:
                notes.append(f"HTTP 路径 {len(keys)} 个：" + ", ".join(keys[:8]) + (" …" if len(keys) > 8 else ""))
    if unit in WEB_ROOTS:
        pats.append(re.compile(re.escape(WEB_ROOTS[unit])))
        notes.append(WEB_ROOTS[unit])
    if unit.startswith("plugins/"):
        name = PurePosixPath(unit).name
        pats.append(re.compile(re.escape(name) + r"\b"))
        notes.append(name)
    return pats, notes


# ---------------------------------------------------------------------------------------------------------------- 选择
class AppSources:
    def __init__(self, root: Path):
        base = root / APP_TEST_ROOT
        self.src: dict[str, str] = {}
        for f in sorted(base.rglob("*.java")):
            self.src[f.relative_to(base).as_posix()] = f.read_text(encoding="utf-8", errors="ignore")
        self.simple = {PurePosixPath(p).stem: p for p in self.src}
        word = re.compile(r"\b[A-Z]\w*\b")
        comments = re.compile(r"/\*.*?\*/|^\s*//[^\n]*", re.S | re.M)
        self.refs: dict[str, set[str]] = {}
        for p, s in self.src.items():
            names = set(word.findall(comments.sub("", s)))
            self.refs[p] = {self.simple[n] for n in names if n in self.simple and self.simple[n] != p}
        self.tests = [
            p for p, s in self.src.items()
            if change_scope.is_test_class_file(PurePosixPath(p).name)
            and not p.startswith("fixture/")
            and not re.search(r"\babstract\s+class\s+" + PurePosixPath(p).stem + r"\b", s)
        ]
        self.heavy = {p for p in self.src if self._heavy(p, set())}

    def _heavy(self, p: str, seen: set[str]) -> bool:
        s = self.src[p]
        if HEAVY_MARKERS.search(s):
            return True
        m = re.search(r"\bclass\s+\w+(?:<[^>]*>)?\s+extends\s+(\w+)", s)
        if m and m.group(1) in self.simple and m.group(1) not in seen:
            seen.add(m.group(1))
            return self._heavy(self.simple[m.group(1)], seen)
        return False

    def closure_hits(self, seeds: set[str], changed_tests: frozenset[str] = frozenset()) -> dict[str, str]:
        """引用（直接或经共享夹具间接）seeds 中任一文件的测试类 → 经由的 seed。只经非测试类（夹具、替身、基类）传递：
        测试类 A 借用测试类 B 的静态方法时，A 不因 B 测的模块而被选中（B 是本次改动的测试类时除外）。"""
        hit: dict[str, str] = {}
        tests = set(self.tests)
        for t in self.tests:
            seen, todo = {t}, [t]
            while todo:
                cur = todo.pop()
                if cur in seeds:
                    hit[t] = cur
                    break
                for r in self.refs.get(cur, ()):
                    if r not in seen and (r not in tests or r in changed_tests):
                        seen.add(r)
                        todo.append(r)
        return hit


def i18n_terms(base: str) -> list[str]:
    """`git diff <基线>...HEAD` 里文案资源改动的 key 与旧文案片段（供 i18n 单元按字面匹配测试源码）。"""
    raw = subprocess.run(
        ["git", "diff", "-U0", "--no-color", f"{base}...HEAD", "--", *change_scope.I18N_FILES], check=True, capture_output=True
    ).stdout.decode("utf-8", "replace")
    terms: set[str] = set()
    for line in raw.splitlines():
        if line[:1] not in "+-" or line.startswith(("+++", "---")):
            continue
        body = line[1:].strip()
        if not body or body.startswith(("#", "!")) or "=" not in body:
            continue
        key, _, value = body.partition("=")
        terms.add(f'"{key.strip()}"')
        if line[0] == "-":
            parts = [x.strip() for x in re.split(r"\{\d+\}|''", value.replace("\\:", ":"))]
            longest = max(parts, key=len, default="")
            if len(longest) >= I18N_MIN_TEXT:
                terms.add(longest)
    return sorted(terms)


def select(root: Path, units: set[str], terms: list[str] | None = None) -> dict:
    dirs, deps = read_poms(root)
    by_dir = {d: a for a, d in dirs.items()}
    app = AppSources(root)
    reasons: dict[str, str] = {}

    # 1. 单测模块
    i18n = change_scope.I18N_UNIT in units
    mod_units = sorted(u for u in units if not u.startswith("app-test:") and u != change_scope.I18N_UNIT)
    unknown = [u for u in mod_units if u not in by_dir]
    if unknown:
        raise LookupError(f"不是反应堆里的模块：{', '.join(unknown)}")
    changed = {by_dir[u] for u in mod_units}
    unit_artifacts = sorted(a for a in downstream(changed, deps) if a != "shop-app" and a in dirs)
    unit_tests = []
    for a in unit_artifacts:
        unit_tests += module_tests(root, dirs[a])
    i18n_pats = [I18N_READERS] + [re.compile(re.escape(t)) for t in (terms or [])]
    i18n_modules: list[str] = []
    if i18n:
        for a in sorted(dirs):
            if a == "shop-app" or a in unit_artifacts:
                continue
            base = root / dirs[a] / "src" / "test" / "java"
            hits = [
                t for t in module_tests(root, dirs[a])
                if any(x.search((base / t).read_text(encoding="utf-8", errors="ignore")) for x in i18n_pats)
            ]
            if hits:
                i18n_modules.append(dirs[a])
                unit_tests += hits

    # 2. app 测试
    for c in CORE:
        if c in app.src:
            reasons[c] = "核心集"
    for t in app.tests:
        if t not in app.heavy:
            reasons.setdefault(t, "轻测试（不起上下文与容器）全选")
    notes: dict[str, list[str]] = {}
    seeds: dict[str, str] = {}
    for u in mod_units:
        pats, notes[u] = unit_patterns(root, u)
        for p, s in app.src.items():
            if any(x.search(s) for x in pats):
                seeds.setdefault(p, u)
    if i18n:
        notes[change_scope.I18N_UNIT] = [f"读文案资源的测试；改动 key 与旧文案 {len(terms or [])} 条"]
        for p, src in app.src.items():
            if any(x.search(src) for x in i18n_pats):
                seeds.setdefault(p, "提示文案")
    changed_tests = set()
    for u in sorted(units):
        if u.startswith("app-test:"):
            p = u[len("app-test:"):][len(APP_TEST_ROOT) + 1:]
            if p in app.src:
                changed_tests.add(p)
                seeds.setdefault(p, "本次改动的测试类")
                reasons.setdefault(p, "本次改动的测试类")
    for t, via in app.closure_hits(set(seeds), frozenset(changed_tests)).items():
        if t not in reasons:
            reasons[t] = f"引用 {seeds[via]}" + ("" if via == t else f"（经 {PurePosixPath(via).stem}）")
    heavy_tests = [t for t in app.tests if t in app.heavy]
    heavy_selected = [t for t in heavy_tests if t in reasons]
    app_all = bool(heavy_tests) and len(heavy_selected) > APP_ALL_RATIO * len(heavy_tests)
    if app_all:
        for t in app.tests:
            reasons.setdefault(t, f"选中的重测试超过 {int(APP_ALL_RATIO * 100)}%，app 测试全跑")
    app_selected = sorted(t for t in reasons if t in app.tests or t in CORE)
    return {
        "units": sorted(units),
        "notes": notes,
        "unit_modules": [dirs[a] for a in unit_artifacts] + [f"{d}（仅文案相关测试）" for d in i18n_modules],
        "unit_tests": unit_tests,
        "app_selected": app_selected,
        "app_reasons": reasons,
        "app_total": len(app.tests),
        "heavy_total": len(heavy_tests),
        "heavy_selected": len([t for t in app_selected if t in app.heavy]),
        "app_all": app_all,
    }


def write_outputs(result: dict, out_dir: Path) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    tests = sorted(set(result["unit_tests"]) | set(result["app_selected"]))
    (out_dir / "test-filter.txt").write_text(",".join(tests) + "\n", encoding="utf-8")
    lines = [
        "# 「相关」模式测试选择（scripts/ci/select_app_tests.py；platform-spi #930）",
        "",
        "## 改动单元",
        *[f"- {u}" + (f"：{'；'.join(result['notes'].get(u, []))}" if result["notes"].get(u) else "") for u in result["units"]],
        "",
        f"## 跑单测的模块（改动模块及其下游，{len(result['unit_modules'])} 个，测试类 {len(result['unit_tests'])} 个）",
        *[f"- {d}" for d in result["unit_modules"]],
        "",
        f"## app 测试类（选中 {len(result['app_selected'])} / {result['app_total']}；起上下文或容器的重测试 "
        f"{result['heavy_selected']} / {result['heavy_total']}" + ("；超过阈值，app 全跑" if result["app_all"] else "") + "）",
        *[f"- {t}：{result['app_reasons'][t]}" for t in result["app_selected"]],
    ]
    (out_dir / "selected-tests.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")


def units_from_diff(base: str) -> set[str]:
    entries = change_scope.diff_entries(base)
    units: set[str] = set()
    for status, paths in entries:
        for p in paths:
            kind = change_scope.classify_path(p)
            if kind == change_scope.DOC:
                continue
            u = change_scope.related_unit(p) if kind == change_scope.BACKEND else None
            if u is None:
                raise ValueError(f"{status}\t{p} 不是可相关单元")
            units.add(u)
    if not units:
        raise ValueError("没有可相关的改动")
    return units


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("base", nargs="?")
    ap.add_argument("--units")
    ap.add_argument("--out-dir", default="target/local-ci")
    ap.add_argument("--root", default=".")
    a = ap.parse_args(argv[1:])
    root = Path(a.root).resolve()
    try:
        if a.units:
            units = {u.strip().rstrip("/") for u in a.units.split(",") if u.strip()}
            terms = []
        elif a.base:
            cwd = os.getcwd()
            os.chdir(root)
            try:
                units = units_from_diff(a.base)
                terms = i18n_terms(a.base) if change_scope.I18N_UNIT in units else []
            finally:
                os.chdir(cwd)
        else:
            ap.error("需要 <基线分支> 或 --units")
    except ValueError as e:
        print(f"不能按「相关」选择：{e}", file=sys.stderr)
        return 3
    except subprocess.CalledProcessError as e:
        print(f"git 出错：{e}", file=sys.stderr)
        return 2
    try:
        result = select(root, units, terms)
    except LookupError as e:
        print(f"不能按「相关」选择：{e}", file=sys.stderr)
        return 3
    out = Path(a.out_dir)
    if not out.is_absolute():
        out = root / out
    write_outputs(result, out)
    print(
        f"单测模块 {len(result['unit_modules'])} 个（{len(result['unit_tests'])} 个类）；app 测试 {len(result['app_selected'])} / "
        f"{result['app_total']}（重测试 {result['heavy_selected']} / {result['heavy_total']}）" + ("，app 全跑" if result["app_all"] else "")
    )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
