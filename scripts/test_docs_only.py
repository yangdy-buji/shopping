#!/usr/bin/env python3
"""scripts/ci/docs_only.py（纯文档判定）与 scripts/ci/merge-check.sh（两种模式的汇总核对）的自测（platform-spi #95、#96）。

用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import importlib.util
import pathlib
import shutil
import subprocess
import tempfile
import unittest

CI = pathlib.Path(__file__).resolve().parent / "ci"
SCRIPT = CI / "docs_only.py"
MERGE_CHECK = CI / "merge-check.sh"

_spec = importlib.util.spec_from_file_location("docs_only", SCRIPT)
docs_only = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(docs_only)

RUN = ["commitlint", "table-owners", "migrations", "gitleaks", "semgrep"]
SKIP = [
    "spotless", "script-tests", "mocks", "trivy-fs", "backend-verify", "images",
    "diff-coverage-backend", "frontend", "diff-coverage-frontend",
]


class IsDocPathTest(unittest.TestCase):
    def test_allowed(self):
        for p in [
            "docs/handoff.md",
            "docs/design/01-总纲/00-总纲.md",
            "docs/design/images/order-state.png",
            "docs/design/images/order-state.jsx",
            "docs/design/images/README.md",
            "CLAUDE.md",
            "README.md",
            "modules/trade/CLAUDE.md",
            "spi/shop-spi-base/CLAUDE.md",
            "plugins/shop-plugin-payment-stripe/CLAUDE.md",
            "infra/README.md",
        ]:
            with self.subTest(p):
                self.assertTrue(docs_only.is_doc_path(p))

    def test_denied(self):
        for p in [
            "docs/design/images/sub/x.png",  # 只允许 images 目录本层
            "docs/plans/diagram.png",  # png / jsx 只在 docs/design/images
            "docs/design/flow.jsx",
            "docs/openapi.json",
            "docs/design/images/data.json",
            "docs/ui/vsmall-redesign/Main.dc.html",
            "docs/runbook/x.yml",
            "docs/x.sql",
            "docs",
            "pom.xml",
            "app/src/main/java/com/yuanyuan/App.java",
            "modules/product/src/main/resources/listing/skill/SKILL.md",  # 发品技能包，会被打包
            "app/src/test/resources/listing/golden-keyboard.md",  # 测试读取的金样
            "frontend/README.md",
            "frontend/buyer-web/content/help.md",
            "scripts/README.md",
            ".github/PULL_REQUEST_TEMPLATE.md",
            ".semgrep/README.md",
            "db/seed/dev/README.md",
            "deploy/docker/easypost-mock/README.md",
            "app/target/x.md",
            "README.MD",
            "notes.txt",
            "../docs/x.md",
        ]:
            with self.subTest(p):
                self.assertFalse(docs_only.is_doc_path(p))


class ViolationsTest(unittest.TestCase):
    def test_empty_diff_is_not_docs_only(self):
        self.assertTrue(docs_only.violations([]))

    def test_docs_changes(self):
        self.assertEqual(
            docs_only.violations([("M", ["docs/a.md"]), ("A", ["modules/trade/CLAUDE.md"]), ("D", ["docs/old.md"])]), []
        )

    def test_deleting_code_is_not_docs_only(self):
        self.assertTrue(docs_only.violations([("M", ["docs/a.md"]), ("D", ["scripts/ci/local-ci.sh"])]))

    def test_rename_needs_both_sides_whitelisted(self):
        self.assertEqual(docs_only.violations([("R100", ["docs/a.md", "docs/plans/a.md"])]), [])
        self.assertEqual(docs_only.violations([("R090", ["app/Foo.md", "docs/a.md"])]), [])  # 模块根的 .md 也在白名单
        self.assertTrue(docs_only.violations([("R100", ["scripts/x.py", "docs/x.md"])]))  # 代码改名进 docs = 删了代码
        self.assertTrue(docs_only.violations([("R100", ["docs/x.md", "app/src/main/resources/x.md"])]))

    def test_copy_checks_destination(self):
        self.assertEqual(docs_only.violations([("C075", ["app/src/main/resources/a.md", "docs/a.md"])]), [])
        self.assertTrue(docs_only.violations([("C100", ["docs/a.md", "frontend/a.md"])]))

    def test_type_change_and_unknown_status(self):
        self.assertTrue(docs_only.violations([("T", ["docs/a.md"])]))
        self.assertTrue(docs_only.violations([("U", ["docs/a.md"])]))

    def test_parse_name_status(self):
        raw = "M\0docs/a.md\0R100\0docs/b.md\0docs/c.md\0D\0pom.xml\0".encode()
        self.assertEqual(
            docs_only.parse_name_status(raw),
            [("M", ["docs/a.md"]), ("R100", ["docs/b.md", "docs/c.md"]), ("D", ["pom.xml"])],
        )
        with self.assertRaises(ValueError):
            docs_only.parse_name_status(b"R100\0docs/b.md\0")


def git(repo: pathlib.Path, *args: str) -> str:
    return subprocess.run(
        ["git", "-c", "user.name=t", "-c", "user.email=t@example.test", *args],
        cwd=repo, check=True, capture_output=True, text=True,
    ).stdout


class RepoTestCase(unittest.TestCase):
    """临时仓库：main 上有 docs_only.py 与若干文件，从 main 拉出 feature 分支做改动。"""

    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.repo = self.tmp / "repo"
        self.repo.mkdir()
        git(self.repo, "init", "-q", "-b", "main")
        self.write("scripts/ci/docs_only.py", SCRIPT.read_text(encoding="utf-8"))
        self.write("docs/handoff.md", "# 交接\n")
        self.write("docs/design/images/a.png", "png")
        self.write("app/src/main/java/A.java", "class A {}\n")
        self.write("modules/trade/CLAUDE.md", "# trade\n")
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

    def classify(self) -> int:
        return subprocess.run(
            ["python3", str(SCRIPT), "main"], cwd=self.repo, capture_output=True, text=True
        ).returncode


class DocsOnlyRepoTest(RepoTestCase):
    def test_empty_diff_is_full(self):
        self.assertEqual(self.classify(), 1)

    def test_docs_and_images_and_chinese_paths(self):
        self.write("docs/design/01-总纲/新页.md", "x\n")
        self.write("docs/design/images/a.png", "png2")
        self.write("docs/design/images/a.jsx", "export default 1\n")
        self.write("modules/trade/CLAUDE.md", "# trade 2\n")
        self.commit("docs: x")
        self.assertEqual(self.classify(), 0)

    def test_png_outside_design_images_is_full(self):
        self.write("docs/plans/a.png", "png")
        self.commit("docs: x")
        self.assertEqual(self.classify(), 1)

    def test_rename_doc_within_docs(self):
        (self.repo / "docs" / "archive").mkdir()
        git(self.repo, "mv", "docs/handoff.md", "docs/archive/handoff.md")
        self.commit("docs: move")
        self.assertEqual(self.classify(), 0)

    def test_rename_code_into_docs_is_full(self):
        git(self.repo, "mv", "app/src/main/java/A.java", "docs/A.md")  # 内容不变，git 识别为 R100
        self.commit("docs: move")
        self.assertEqual(self.classify(), 1)

    def test_delete_code_is_full(self):
        git(self.repo, "rm", "-q", "app/src/main/java/A.java")
        self.write("docs/handoff.md", "# 交接 2\n")
        self.commit("docs: x")
        self.assertEqual(self.classify(), 1)

    def test_unknown_base_cannot_classify(self):
        r = subprocess.run(["python3", str(SCRIPT), "no-such-ref"], cwd=self.repo, capture_output=True, text=True)
        self.assertEqual(r.returncode, 2)


def summary(mode: str, rows: dict[str, str]) -> str:
    lines = [mode, "| 门禁 | 结果 |", "| --- | --- |"]
    lines += [f"| {k} | {v} |" for k, v in rows.items()]
    lines += ["", "本地 CI 于 2026-11-18T00:00:00Z 在 abc1234 上运行（基线 main）"]
    return "\n".join(lines) + "\n"


def docs_rows(**override: str) -> dict[str, str]:
    rows = {g: "通过" for g in RUN} | {g: "跳过（纯文档）" for g in SKIP}
    rows.update({k.replace("_", "-"): v for k, v in override.items()})
    return rows


class MergeCheckTest(RepoTestCase):
    def setUp(self):
        super().setUp()
        self.write("docs/handoff.md", "# 交接 2\n")
        self.commit("docs: x")

    def check(self, text: str) -> int:
        out = self.repo / "target" / "local-ci"
        out.mkdir(parents=True, exist_ok=True)
        (out / "summary.md").write_text(text, encoding="utf-8")
        return subprocess.run(
            ["bash", str(MERGE_CHECK), str(self.repo), "main"], capture_output=True, text=True
        ).returncode

    def test_full_mode_requires_14_passes(self):
        ok = {g: "通过" for g in RUN + SKIP}
        self.assertEqual(self.check(summary("模式：全量", ok)), 0)
        self.assertNotEqual(self.check(summary("模式：全量", ok | {"frontend": "**失败**（x.log）"})), 0)
        self.assertNotEqual(self.check(summary("模式：全量", docs_rows())), 0)

    def test_legacy_summary_without_mode_line(self):
        ok = {g: "通过" for g in RUN + SKIP}
        self.assertEqual(self.check(summary("", ok).lstrip("\n")), 0)

    def test_docs_mode_passes(self):
        self.assertEqual(self.check(summary("模式：纯文档（…）", docs_rows())), 0)

    def test_docs_mode_rejects_failure_or_wrong_skip_set(self):
        self.assertNotEqual(self.check(summary("模式：纯文档", docs_rows(semgrep="**失败**（x.log）"))), 0)
        self.assertNotEqual(self.check(summary("模式：纯文档", docs_rows(gitleaks="跳过（纯文档）"))), 0)
        rows = docs_rows(backend_verify="通过")
        self.assertNotEqual(self.check(summary("模式：纯文档", rows)), 0)

    def test_docs_mode_rechecks_actual_diff(self):
        self.write("app/src/main/java/B.java", "class B {}\n")
        self.commit("feat: sneak code in after the docs-only gate")
        self.assertNotEqual(self.check(summary("模式：纯文档", docs_rows())), 0)


if __name__ == "__main__":
    unittest.main()
