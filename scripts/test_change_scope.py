#!/usr/bin/env python3
"""scripts/ci/change_scope.py（仅前端 / 仅后端 / 相关判定、images 按需）、merge-check.sh 的各模式与 local-ci.sh 分段的自测
（platform-spi #80、#81、#930）。

用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import importlib.util
import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
CI = ROOT / "scripts" / "ci"
SCRIPT = CI / "change_scope.py"
MERGE_CHECK = CI / "merge-check.sh"
LOCAL_CI = CI / "local-ci.sh"

_spec = importlib.util.spec_from_file_location("change_scope", SCRIPT)
change_scope = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(change_scope)

ALL = [
    "commitlint", "spotless", "table-owners", "migrations", "script-tests", "mocks", "gitleaks", "trivy-fs", "semgrep",
    "backend-verify", "images", "diff-coverage-backend", "frontend", "diff-coverage-frontend",
]
SKIPS = {
    "frontend": ("跳过（仅前端）", ["backend-verify", "diff-coverage-backend"]),
    "backend": ("跳过（仅后端）", ["frontend", "diff-coverage-frontend"]),
    "related": ("跳过（相关）", ["frontend", "diff-coverage-frontend"]),
    "related-frontend": ("", []),
}
MODE_LINES = {
    "frontend": "模式：仅前端（…）", "backend": "模式：仅后端（…）", "related": "模式：相关（…）",
    "related-frontend": "模式：相关含前端（…）",
}
IMAGES_SKIP = "跳过（未改镜像相关）"


class ClassifyPathTest(unittest.TestCase):
    def test_kinds(self):
        cases = {
            "docs/handoff.md": "doc",
            "modules/trade/CLAUDE.md": "doc",
            "frontend/buyer-web/src/app/page.tsx": "frontend",
            "frontend/README.md": "frontend",  # frontend/ 下的 .md 不算文档
            "frontend/package-lock.json": "frontend",
            "frontend/buyer-web/Dockerfile": "frontend",
            "modules/trade/src/main/java/A.java": "backend",
            "pom.xml": "backend",
            "db/migration/V1__trade__x.sql": "backend",
            "scripts/check-table-owners.py": "backend",
            "deploy/docker/paypal-mock/server.mjs": "backend",
            ".github/workflows/ci.yml": "backend",
            # 两端：对方测试读取的文件、门禁自身
            "frontend/api-client/openapi/buyer.json": "both",
            "frontend/admin-web/src/menu.tsx": "both",
            "db/migration/V202612225801__search__policy_pages.sql": "both",
            "db/migration/V9__search__vsmall_policy_rename.sql": "both",
            "scripts/ci/local-ci.sh": "both",
            "scripts/ci/change_scope.py": "both",
            "scripts/diff-coverage.sh": "both",
        }
        for path, kind in cases.items():
            with self.subTest(path):
                self.assertEqual(change_scope.classify_path(path), kind)


class ScopeTest(unittest.TestCase):
    def mode(self, *entries):
        return change_scope.scope(list(entries))[0]

    def test_frontend_only(self):
        self.assertEqual(self.mode(("M", ["frontend/buyer-web/src/a.tsx"]), ("A", ["docs/a.md"])), "frontend")
        self.assertEqual(self.mode(("D", ["frontend/admin-web/src/b.ts"])), "frontend")

    def test_backend_only(self):
        self.assertEqual(self.mode(("M", ["app/src/main/java/A.java"]), ("M", ["docs/a.md"])), "backend")
        self.assertEqual(self.mode(("A", ["db/migration/V2__trade__x.sql"])), "backend")
        # 可相关单元与全局路径混在一起：退回仅后端
        self.assertEqual(self.mode(("M", ["modules/payment/src/main/java/A.java"]), ("M", ["common/src/main/java/B.java"])), "backend")

    def test_related(self):
        self.assertEqual(self.mode(("M", ["modules/payment/src/main/java/A.java"]), ("M", ["docs/a.md"])), "related")
        self.assertEqual(
            self.mode(("M", ["modules/b2b/src/main/java/A.java"]), ("A", ["web/web-b2b/src/test/java/BTest.java"])), "related"
        )
        self.assertEqual(self.mode(("M", ["app/src/test/java/com/yuanyuan/TradeFlowIntegrationTest.java"])), "related")
        self.assertEqual(self.mode(("R100", ["modules/cs/src/main/java/A.java", "modules/cs/src/main/java/B.java"])), "related")

    def test_related_frontend(self):
        """#931：可相关的后端改动 + 前端 / OpenAPI 快照为相关含前端（改接口的 PR 不再强制全量）。"""
        api = ("M", ["frontend/api-client/openapi/buyer.json"])
        web = ("M", ["web/web-buyer/src/main/java/C.java"])
        self.assertEqual(self.mode(("M", ["modules/payment/src/main/java/A.java"]), ("M", ["frontend/a.ts"])), "related-frontend")
        self.assertEqual(self.mode(web, api), "related-frontend")
        self.assertEqual(self.mode(web, api, ("M", ["frontend/api-client/src/gen.ts"]), ("M", ["docs/a.md"])), "related-frontend")
        self.assertEqual(self.mode(web, api, ("M", ["pom.xml"])), "full")  # 后端有全局影响
        self.assertEqual(self.mode(api), "full")  # 只改快照、没有可相关的后端
        self.assertEqual(self.mode(api, ("M", ["frontend/a.ts"])), "full")
        self.assertEqual(self.mode(web, api, ("M", ["frontend/admin-web/src/menu.tsx"])), "full")  # 其他两端文件仍全量

    def test_i18n_resources_are_related(self):
        """#931：common-core 的提示文案资源是可相关单元 i18n，common-core 其他文件仍是全局。"""
        zh = ("M", ["common-core/src/main/resources/i18n/messages_zh_CN.properties"])
        self.assertEqual(self.mode(zh), "related")
        self.assertEqual(self.mode(zh, ("M", ["common-core/src/main/resources/i18n/messages.properties"]), ("M", ["modules/cs/src/main/java/A.java"])), "related")
        self.assertEqual(self.mode(zh, ("M", ["frontend/a.ts"])), "related-frontend")
        self.assertEqual(self.mode(zh, ("M", ["common-core/src/main/java/X.java"])), "backend")
        self.assertEqual(self.mode(("M", ["common/src/test/resources/i18n/messages_fr.properties"])), "backend")

    def test_mixed_and_shared_files_are_full(self):
        self.assertEqual(self.mode(("M", ["frontend/a.ts"]), ("M", ["pom.xml"])), "full")
        self.assertEqual(self.mode(("M", ["app/src/main/java/C.java"]), ("M", ["frontend/api-client/openapi/buyer.json"])), "full")
        self.assertEqual(self.mode(("M", ["frontend/admin-web/src/menu.tsx"])), "full")
        self.assertEqual(self.mode(("A", ["db/migration/V3__search__policy_returns_v2.sql"])), "full")
        self.assertEqual(self.mode(("M", ["scripts/ci/merge-check.sh"])), "full")

    def test_rename_counts_both_sides(self):
        self.assertEqual(self.mode(("R100", ["frontend/a.ts", "frontend/b.ts"])), "frontend")
        self.assertEqual(self.mode(("R100", ["frontend/a.json", "app/src/test/resources/a.json"])), "full")
        self.assertEqual(self.mode(("C090", ["frontend/a.json", "app/src/test/resources/a.json"])), "backend")

    def test_empty_docs_and_unknown_status_are_full(self):
        self.assertEqual(self.mode(), "full")
        self.assertEqual(self.mode(("M", ["docs/a.md"])), "full")
        self.assertEqual(self.mode(("T", ["frontend/a.ts"])), "full")


class RelatedUnitTest(unittest.TestCase):
    def test_units(self):
        cases = {
            "modules/payment/src/main/java/com/yuanyuan/payment/A.java": "modules/payment",
            "modules/payment/src/test/java/com/yuanyuan/payment/ATest.java": "modules/payment",
            "modules/trade/src/main/resources/mapper/X.xml": "modules/trade",
            "web/web-buyer/src/main/java/C.java": "web/web-buyer",
            "plugins/_template/src/main/java/T.java": "plugins/_template",
            "app/src/test/java/com/yuanyuan/TradeFlowIntegrationTest.java": "app-test:app/src/test/java/com/yuanyuan/TradeFlowIntegrationTest.java",
            "app/src/test/java/com/yuanyuan/app/ops/MenuPermissionAlignmentTest.java": "app-test:app/src/test/java/com/yuanyuan/app/ops/MenuPermissionAlignmentTest.java",
        }
        for path, unit in cases.items():
            with self.subTest(path):
                self.assertEqual(change_scope.related_unit(path), unit)

    def test_global_paths(self):
        for path in [
            "pom.xml",
            "modules/payment/pom.xml",
            "modules/platform-config/src/main/java/A.java",
            "common/src/main/java/A.java",
            "common-core/src/main/java/A.java",
            "events/src/main/java/A.java",
            "pricing-core/src/main/java/A.java",
            "spi/shop-spi-base/src/main/java/A.java",
            "spi/test-plugins/plugin-alpha/src/main/java/A.java",
            "channel/channel-payment/src/main/java/A.java",
            "scenes/shop-scene-gift/src/main/java/A.java",
            "plugins/shop-plugin-payment-stripe/src/main/java/A.java",
            "plugins/shop-plugin-kit/src/main/java/com/yuanyuan/pluginkit/PluginSettings.java",
            "app/src/main/java/A.java",
            "app/src/main/resources/application.yml",
            "app/src/test/resources/application-test.yml",
            "app/src/test/java/com/yuanyuan/SharedMySql.java",
            "app/src/test/java/com/yuanyuan/TradeTestDoubles.java",
            "app/src/test/java/com/yuanyuan/spi/payment/PaymentPluginSupport.java",
            "app/src/test/java/fixture/arch/trade/api/SomeTest.java",
            "db/migration/V1__trade__x.sql",
            "scripts/ops/x.py",
            "deploy/docker/paypal-mock/server.mjs",
            "compose.yaml",
        ]:
            with self.subTest(path):
                self.assertIsNone(change_scope.related_unit(path))

    def test_default_loaded_plugins_match_app_pom(self):
        """守护：集成测试缺省包目录里的接入包（app/pom.xml unpack-payment-plugins）与 DEFAULT_LOADED_PLUGINS 一致。"""
        pom = (ROOT / "app" / "pom.xml").read_text(encoding="utf-8")
        m = re.search(r"<id>unpack-payment-plugins</id>.*?<includeArtifactIds>([^<]*)</includeArtifactIds>", pom, re.S)
        self.assertIsNotNone(m)
        plugin_dirs = {p.name for p in (ROOT / "plugins").iterdir() if (p / "pom.xml").is_file()}
        loaded = {a.strip() for a in m.group(1).split(",")} & plugin_dirs
        self.assertEqual(loaded, set(change_scope.DEFAULT_LOADED_PLUGINS))

    def test_every_reactor_module_is_classified(self):
        """守护：根 pom 的每个模块要么是可相关单元（且选择器能推出包前缀），要么落在全局清单里（related_unit 为 None）。"""
        sel = _load("select_app_tests")
        def expand(prefix: str) -> list[str]:  # 聚合模块（plugins、scenes、spi/test-plugins）展开到子模块
            text = (ROOT / prefix / "pom.xml").read_text(encoding="utf-8")
            subs = re.findall(r"<module>([^<]+)</module>", re.sub(r"<profiles>.*</profiles>", "", text, flags=re.S))
            out = []
            for m in subs:
                path = m if prefix == "." else f"{prefix}/{m}"
                out += expand(path) if re.search(r"<module>", (ROOT / path / "pom.xml").read_text(encoding="utf-8")) else [path]
            return out

        mods = expand(".")
        self.assertGreater(len(mods), 60)
        for mod in mods:
            unit = change_scope.related_unit(f"{mod}/src/main/java/X.java")
            with self.subTest(mod):
                if unit is not None:
                    self.assertEqual(unit, mod)
                    self.assertIsNotNone(sel.module_package(ROOT, mod), f"{mod} 推不出包前缀")


class ImagesTest(unittest.TestCase):
    def need(self, *paths):
        return change_scope.needs_images([("M", [p]) for p in paths])[0]

    def test_image_relevant(self):
        for p in [
            "app/Dockerfile", "frontend/buyer-web/Dockerfile", "pom.xml", "modules/trade/pom.xml",
            "frontend/package-lock.json", "frontend/admin-web/package.json", "plugins/shop-plugin-payment-stripe/src/main/java/A.java",
            "scenes/shop-scene-gift/x.json", "deploy/pandora/README.txt", "third_party/maven-repo/x.pom", "app/docker/pandora-logback.xml",
            "mvnw", ".mvn/wrapper/maven-wrapper.properties", ".dockerignore", "scripts/collect-plugins.sh", "scripts/stage-pandora-sar.sh",
            "scripts/patch-pandora-sar.sh",
            "scripts/ci/check-image-plugins.sh", "frontend/admin-web/nginx.conf", "frontend/seller-web/nginx.conf", "frontend/admin-web/security-headers.conf.template",
            "frontend/buyer-web/next.config.ts",
        ]:
            with self.subTest(p):
                self.assertTrue(self.need(p))

    def test_not_image_relevant(self):
        self.assertFalse(self.need("modules/payment/src/main/java/A.java", "frontend/buyer-web/src/a.tsx", "docs/a.md"))
        self.assertFalse(self.need("db/migration/V1__trade__x.sql", "app/src/main/java/A.java"))

    def test_empty_and_unknown_status_need_images(self):
        self.assertTrue(change_scope.needs_images([])[0])
        self.assertTrue(change_scope.needs_images([("T", ["modules/a/A.java"])])[0])
        self.assertTrue(change_scope.needs_images([("R100", ["plugins/x/A.java", "modules/a/A.java"])])[0])


def _load(name: str):
    spec = importlib.util.spec_from_file_location(name, CI / f"{name}.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class CrossReadGuardTest(unittest.TestCase):
    """守护：前端代码读 frontend/ 之外的文件、后端代码读 frontend/ 下的文件，都须在 change_scope.py 的清单里，
    否则仅前端 / 仅后端模式会漏跑对方的测试。新增这类读取时：登记到 change_scope.py，再把文件加到下面的已知清单。"""

    # 前端代码里会解析到 frontend/ 之外的相对路径：文件 → 读的内容；均由 backend_read_by_frontend 覆盖
    KNOWN_FRONTEND_EXTERNAL = {
        "frontend/buyer-web/src/components/legal/policy-cms.test.tsx": "db/migration 下 *__search__policy_*.sql 与 *__search__vsmall_policy_rename.sql",
        "frontend/buyer-web/src/components/legal/policy-seed.generate.test.tsx": "db/migration/V202612225801__search__policy_pages.sql",
    }

    def test_frontend_reads_outside_frontend_are_registered(self):
        fe = ROOT / "frontend"
        literal = re.compile(r"""["'`]((?:\.\./)+[^"'`]*|\.\.)["'`]""")
        found = set()
        for dirpath, dirnames, filenames in os.walk(fe):
            dirnames[:] = [d for d in dirnames if d not in ("node_modules", ".next", "dist", "coverage")]
            for name in filenames:
                if not name.endswith((".ts", ".tsx", ".js", ".mjs", ".cjs")):
                    continue
                f = pathlib.Path(dirpath) / name
                for m in literal.finditer(f.read_text(encoding="utf-8", errors="ignore")):
                    target = (f.parent / m.group(1)).resolve()
                    if not target.is_relative_to(fe):
                        found.add(f.relative_to(ROOT).as_posix())
        self.assertEqual(found, set(self.KNOWN_FRONTEND_EXTERNAL))
        for sql in ["db/migration/V202612225801__search__policy_pages.sql", "db/migration/V1__search__vsmall_policy_rename.sql"]:
            self.assertEqual(change_scope.classify_path(sql), "both")

    def test_backend_reads_of_frontend_are_registered(self):
        call = re.compile(r"""Paths?\.(?:of|get)\(\s*((?:"[^"]*"\s*,\s*)*"[^"]*")\s*\)""")
        found = {}
        for f in ROOT.rglob("*.java"):
            rel = f.relative_to(ROOT).as_posix()
            if "/target/" in rel or "node_modules" in rel:
                continue
            for m in call.finditer(f.read_text(encoding="utf-8", errors="ignore")):
                parts = re.findall(r'"([^"]*)"', m.group(1))
                path = "/".join(p for p in parts if p not in ("..", "."))
                if parts and parts[0] == ".." and path.startswith("frontend/"):
                    found[rel] = path
        self.assertTrue(found, "应至少找到 AppIntegrationTest 与 MenuPermissionAlignmentTest")
        for rel, path in found.items():
            with self.subTest(rel):
                probe = path if "." in path.rsplit("/", 1)[-1] else path + "/x.json"
                self.assertEqual(change_scope.classify_path(probe), "both", f"{rel} 读 {path}，须登记到 FRONTEND_READ_BY_BACKEND")


def git(repo: pathlib.Path, *args: str) -> str:
    return subprocess.run(
        ["git", "-c", "user.name=t", "-c", "user.email=t@example.test", *args],
        cwd=repo, check=True, capture_output=True, text=True,
    ).stdout


class RepoTestCase(unittest.TestCase):
    """临时仓库：main 上有两个判定脚本与前后端各一个文件，从 main 拉出 feature 分支做改动。"""

    with_change_scope = True

    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.repo = self.tmp / "repo"
        self.repo.mkdir()
        git(self.repo, "init", "-q", "-b", "main")
        self.write("scripts/ci/docs_only.py", (CI / "docs_only.py").read_text(encoding="utf-8"))
        if self.with_change_scope:
            self.write("scripts/ci/change_scope.py", SCRIPT.read_text(encoding="utf-8"))
        self.write("docs/handoff.md", "# 交接\n")
        self.write("app/src/main/java/A.java", "class A {}\n")
        self.write("frontend/buyer-web/src/a.ts", "export const a = 1;\n")
        self.commit("chore: init")
        git(self.repo, "checkout", "-q", "-b", "feature")

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def write(self, path: str, text: str):
        f = self.repo / path
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(text, encoding="utf-8")

    def commit(self, msg: str):
        git(self.repo, "add", "-A")
        git(self.repo, "commit", "-q", "-m", msg)

    def classify(self, base: str = "main") -> tuple[int, str]:
        r = subprocess.run(["python3", str(SCRIPT), base], cwd=self.repo, capture_output=True, text=True)
        return r.returncode, (r.stdout.splitlines() or [""])[0]


class ChangeScopeRepoTest(RepoTestCase):
    def test_frontend_with_docs(self):
        self.write("frontend/buyer-web/src/a.ts", "export const a = 2;\n")
        self.write("docs/handoff.md", "# 交接 2\n")
        self.commit("feat: x")
        self.assertEqual(self.classify(), (0, "frontend"))

    def test_backend(self):
        self.write("app/src/main/java/A.java", "class A { int x; }\n")
        self.commit("feat: x")
        self.assertEqual(self.classify(), (0, "backend"))

    def test_both_sides_and_openapi_snapshot(self):
        self.write("app/src/main/java/A.java", "class A { int x; }\n")
        self.write("frontend/api-client/openapi/buyer.json", "{}\n")
        self.commit("feat: x")
        self.assertEqual(self.classify(), (0, "full"))

    def test_related_frontend_cli(self):
        self.write("web/web-buyer/src/main/java/C.java", "class C { int y; }\n")
        self.write("frontend/api-client/openapi/buyer.json", "{\"x\": 1}\n")
        self.commit("feat: api")
        self.assertEqual(self.classify(), (0, "related-frontend"))

    def test_rename_backend_into_frontend(self):
        git(self.repo, "mv", "app/src/main/java/A.java", "frontend/buyer-web/src/A.java")
        self.commit("refactor: move")
        self.assertEqual(self.classify(), (0, "full"))

    def test_empty_diff_and_unknown_base(self):
        self.assertEqual(self.classify(), (0, "full"))
        self.assertEqual(self.classify("no-such-ref")[0], 2)

    def test_related_and_images_cli(self):
        self.write("modules/payment/src/main/java/P.java", "class P {}\n")
        self.commit("feat: p")
        self.assertEqual(self.classify(), (0, "related"))
        r = subprocess.run(["python3", str(SCRIPT), "--images", "main"], cwd=self.repo, capture_output=True, text=True)
        self.assertEqual((r.returncode, r.stdout.splitlines()[0]), (0, "skip"))
        self.write("modules/payment/pom.xml", "<project/>\n")
        self.commit("build: dep")
        self.assertEqual(self.classify(), (0, "backend"))
        r = subprocess.run(["python3", str(SCRIPT), "--images", "main"], cwd=self.repo, capture_output=True, text=True)
        self.assertEqual(r.stdout.splitlines()[0], "images")


def summary(mode_line: str, rows: dict[str, str], sha: str = "abc1234") -> str:
    lines = [mode_line, "| 门禁 | 结果 |", "| --- | --- |"]
    lines += [f"| {k} | {v} |" for k, v in rows.items()]
    lines += ["", f"本地 CI 于 2026-11-19T00:00:00Z 在 {sha} 上运行（基线 main）"]
    return "\n".join(lines) + "\n"


def scoped_rows(mode: str, **override: str) -> dict[str, str]:
    label, skip = SKIPS[mode]
    rows = {g: (label if g in skip else "通过") for g in ALL}
    rows.update({k.replace("_", "-"): v for k, v in override.items()})
    return rows


class MergeCheckScopedTest(RepoTestCase):
    def check(self, text: str) -> subprocess.CompletedProcess:
        out = self.repo / "target" / "local-ci"
        out.mkdir(parents=True, exist_ok=True)
        (out / "summary.md").write_text(text, encoding="utf-8")
        return subprocess.run(["bash", str(MERGE_CHECK), str(self.repo), "main"], capture_output=True, text=True)

    def frontend_change(self):
        self.write("frontend/buyer-web/src/a.ts", "export const a = 2;\n")
        self.commit("feat: x")

    def backend_change(self):
        self.write("app/src/main/java/A.java", "class A { int x; }\n")
        self.commit("feat: y")

    def test_frontend_mode_passes(self):
        self.frontend_change()
        r = self.check(summary(MODE_LINES["frontend"], scoped_rows("frontend")))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_backend_mode_passes(self):
        self.backend_change()
        r = self.check(summary(MODE_LINES["backend"], scoped_rows("backend")))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_scoped_modes_reject_failures_and_wrong_skip_sets(self):
        self.frontend_change()
        bad = [
            scoped_rows("frontend", images="**失败**（x.log）"),
            scoped_rows("frontend", frontend="跳过（仅前端）"),  # 多跳一道
            scoped_rows("frontend", backend_verify="通过"),  # 少跳一道
            scoped_rows("frontend", backend_verify="跳过（仅后端）"),  # 标签与模式不符
            scoped_rows("backend"),  # 跳过集合属另一模式
        ]
        for rows in bad:
            with self.subTest(rows=rows):
                self.assertNotEqual(self.check(summary(MODE_LINES["frontend"], rows)).returncode, 0)

    def test_full_mode_rejects_scoped_skips(self):
        self.frontend_change()
        self.assertNotEqual(self.check(summary("模式：全量", scoped_rows("frontend"))).returncode, 0)

    def test_rechecks_actual_diff(self):
        self.frontend_change()
        self.backend_change()  # 仅前端门禁跑完后又提交了后端代码
        r = self.check(summary(MODE_LINES["frontend"], scoped_rows("frontend")))
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("「full」", r.stdout)

    def test_later_docs_commit_keeps_mode(self):
        self.backend_change()
        self.write("docs/handoff.md", "# 交接 3\n")
        self.commit("docs: z")
        self.assertEqual(self.check(summary(MODE_LINES["backend"], scoped_rows("backend"))).returncode, 0)


class MergeCheckRelatedAndImagesTest(MergeCheckScopedTest):
    def related_change(self):
        self.write("modules/payment/src/main/java/P.java", "class P { int x; }\n")
        self.commit("feat: p")

    def head(self) -> str:
        return git(self.repo, "rev-parse", "--short", "HEAD").strip()

    def test_related_mode_passes_with_images_skipped(self):
        self.related_change()
        rows = scoped_rows("related", images=IMAGES_SKIP)
        r = self.check(summary(MODE_LINES["related"], rows, self.head()))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(self.check(summary(MODE_LINES["related"], scoped_rows("related"), self.head())).returncode, 0)

    def test_related_rejects_other_head_and_wrong_skips(self):
        self.related_change()
        self.assertNotEqual(self.check(summary(MODE_LINES["related"], scoped_rows("related"), "abc1234")).returncode, 0)
        self.assertNotEqual(
            self.check(summary(MODE_LINES["related"], scoped_rows("backend"), self.head())).returncode, 0
        )  # 标签属另一模式
        self.assertNotEqual(
            self.check(summary(MODE_LINES["related"], scoped_rows("related", backend_verify="**失败**（x.log）"), self.head())).returncode, 0
        )

    def test_related_allows_later_docs_but_not_code(self):
        self.related_change()
        ran = self.head()
        self.write("docs/handoff.md", "# 交接 9\n")
        self.commit("docs: z")
        self.assertEqual(self.check(summary(MODE_LINES["related"], scoped_rows("related"), ran)).returncode, 0)
        self.write("modules/b2b/src/main/java/B.java", "class B {}\n")
        self.commit("feat: b")
        self.assertNotEqual(self.check(summary(MODE_LINES["related"], scoped_rows("related"), ran)).returncode, 0)

    def test_related_summary_but_actual_backend_is_rejected(self):
        self.related_change()
        self.backend_change()  # app/src/main：全局影响
        r = self.check(summary(MODE_LINES["related"], scoped_rows("related"), self.head()))
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("「backend」", r.stdout)

    def test_related_frontend_mode(self):
        self.write("web/web-buyer/src/main/java/C.java", "class C { int y; }\n")
        self.write("frontend/api-client/openapi/buyer.json", "{\"x\": 1}\n")
        self.commit("feat: api")
        line = MODE_LINES["related-frontend"]
        r = self.check(summary(line, scoped_rows("related-frontend", images=IMAGES_SKIP), self.head()))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotEqual(self.check(summary(line, scoped_rows("related-frontend"), "abc1234")).returncode, 0)  # 须当前 HEAD
        self.assertNotEqual(self.check(summary(line, scoped_rows("related"), self.head())).returncode, 0)  # 不能跳过前端
        self.assertNotEqual(self.check(summary(MODE_LINES["related"], scoped_rows("related"), self.head())).returncode, 0)
        self.assertEqual(self.check(summary("模式：全量", scoped_rows("related-frontend"))).returncode, 0)

    def test_related_frontend_summary_accepted_when_actual_is_related(self):
        self.related_change()
        r = self.check(summary(MODE_LINES["related-frontend"], scoped_rows("related-frontend"), self.head()))
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_backend_summary_accepted_when_actual_is_related(self):
        self.related_change()
        self.assertEqual(self.check(summary(MODE_LINES["backend"], scoped_rows("backend"))).returncode, 0)

    def test_images_skip_rechecked(self):
        self.write("modules/payment/pom.xml", "<project/>\n")
        self.commit("build: dep")
        rows = scoped_rows("backend", images=IMAGES_SKIP)
        r = self.check(summary(MODE_LINES["backend"], rows))
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("images 不能跳过", r.stdout)

    def test_full_mode_with_images_skipped(self):
        self.backend_change()
        self.frontend_change()
        ok = {g: "通过" for g in ALL}
        self.assertEqual(self.check(summary("模式：全量", ok | {"images": IMAGES_SKIP})).returncode, 0)
        self.assertNotEqual(self.check(summary("模式：全量", ok | {"images": "跳过（仅后端）"})).returncode, 0)


class MergeCheckWithoutBaselineScriptTest(RepoTestCase):
    with_change_scope = False

    def test_scoped_summary_needs_baseline_script(self):
        self.write("frontend/buyer-web/src/a.ts", "export const a = 2;\n")
        self.commit("feat: x")
        out = self.repo / "target" / "local-ci"
        out.mkdir(parents=True)
        (out / "summary.md").write_text(summary(MODE_LINES["frontend"], scoped_rows("frontend")), encoding="utf-8")
        r = subprocess.run(["bash", str(MERGE_CHECK), str(self.repo), "main"], capture_output=True, text=True)
        self.assertNotEqual(r.returncode, 0)


class LocalCiStageTest(RepoTestCase):
    """--stage heavy 须接在同一 HEAD 的轻量段之后：没有轻量段（或 HEAD 变了）就记失败并立即退出，不跑重的各道。"""

    def run_heavy(self) -> subprocess.CompletedProcess:
        cl = self.tmp / "commitlint"
        (cl / "node_modules" / ".bin").mkdir(parents=True)
        stub = cl / "node_modules" / ".bin" / "commitlint"
        stub.write_text("#!/bin/sh\nexit 0\n")
        stub.chmod(0o755)
        env = dict(os.environ, COMMITLINT_DIR=str(cl))
        return subprocess.run(
            ["bash", str(LOCAL_CI), str(self.repo), "main", "--stage", "heavy"],
            capture_output=True, text=True, env=env, timeout=60,
        )

    def summary_text(self) -> str:
        return (self.repo / "target" / "local-ci" / "summary.md").read_text(encoding="utf-8")

    def test_heavy_without_light_fails_fast(self):
        self.write("app/src/main/java/A.java", "class A { int x; }\n")
        self.commit("feat: y")
        r = self.run_heavy()
        self.assertEqual(r.returncode, 1)
        text = self.summary_text()
        self.assertIn("| light-stage | **失败**", text)
        self.assertNotIn("backend-verify", text)

    def test_heavy_after_light_on_other_head_fails(self):
        out = self.repo / "target" / "local-ci"
        out.mkdir(parents=True)
        (out / "summary.md").write_text("模式：仅后端（…）\n", encoding="utf-8")
        (out / "stage.state").write_text("mode=backend\nhead=0000000000000000000000000000000000000000\n", encoding="utf-8")
        r = self.run_heavy()
        self.assertEqual(r.returncode, 1)
        self.assertIn("light-stage", self.summary_text())

    def test_bad_stage_argument(self):
        r = subprocess.run(["bash", str(LOCAL_CI), str(self.repo), "main", "--stage", "medium"], capture_output=True, text=True)
        self.assertEqual(r.returncode, 2)


if __name__ == "__main__":
    unittest.main()
