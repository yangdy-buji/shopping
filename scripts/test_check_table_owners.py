#!/usr/bin/env python3
"""check-table-owners.py 的自测：在临时仓库中构造正例与反例，重点覆盖报表模块跨模块只读例外（用户决定 #4）。

用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import pathlib
import subprocess
import sys
import tempfile
import textwrap
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "check-table-owners.py"

OWNERS = """\
infra:
  - event_publication
trade:
  - trade_order
report:
  - consistency_diff
"""

EXCEPTIONS = """\
report:
  - trade_order        # trade：子单
  - event_publication  # infra
"""


def module(root: pathlib.Path, name: str, package: str) -> pathlib.Path:
    src = root / "modules" / name / "src" / "main" / "java" / "com" / "yuanyuan" / package
    src.mkdir(parents=True, exist_ok=True)
    (src / "package-info.java").write_text(
        f'@org.springframework.modulith.ApplicationModule(id = "{name}")\npackage com.yuanyuan.{package};\n',
        encoding="utf-8",
    )
    return src


def java(path: pathlib.Path, body: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(textwrap.dedent(body), encoding="utf-8")


class CheckTableOwnersTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)
        (self.root / "db" / "migration").mkdir(parents=True)
        (self.root / "db" / "table-owners.yml").write_text(OWNERS, encoding="utf-8")
        (self.root / "db" / "readonly-exceptions.yml").write_text(EXCEPTIONS, encoding="utf-8")
        self.trade = module(self.root, "trade", "trade")
        self.report = module(self.root, "report", "report")
        self.readonly = self.report / "infrastructure" / "readonly"

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def run_check(self) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [sys.executable, str(SCRIPT), str(self.root)], capture_output=True, text=True, check=False
        )

    def test_report_readonly_package_may_select_whitelisted_tables(self) -> None:
        java(
            self.readonly / "Queries.java",
            '''
            class Queries {
                String a = "SELECT o.order_no FROM trade_order o WHERE o.updated_at > ?";
                String b = "SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL";
            }
            ''',
        )
        java(self.report / "infrastructure" / "Own.java", 'class Own { String s = "INSERT INTO consistency_diff (id) VALUES (1)"; }')
        result = self.run_check()
        self.assertEqual(result.returncode, 0, result.stdout)
        self.assertIn("2 read-only exceptions for report", result.stdout)

    def test_write_statement_in_readonly_package_fails(self) -> None:
        java(self.readonly / "Bad.java", 'class Bad { String s = "UPDATE trade_order SET status = 1"; }')
        result = self.run_check()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("must not contain write statement 'UPDATE'", result.stdout)

    def test_report_outside_readonly_package_is_still_forbidden(self) -> None:
        java(self.report / "application" / "Leak.java", 'class Leak { String s = "SELECT * FROM trade_order"; }')
        result = self.run_check()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("module 'report' accesses table 'trade_order' owned by 'trade'", result.stdout)

    def test_unlisted_table_in_readonly_package_fails(self) -> None:
        (self.root / "db" / "table-owners.yml").write_text(OWNERS + "payment:\n  - pay_order\n", encoding="utf-8")
        java(self.readonly / "Pay.java", 'class Pay { String s = "SELECT * FROM pay_order"; }')
        result = self.run_check()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("not in db/readonly-exceptions.yml", result.stdout)

    def test_other_modules_get_no_exception(self) -> None:
        (self.root / "db" / "readonly-exceptions.yml").write_text(
            EXCEPTIONS + "trade:\n  - consistency_diff\n", encoding="utf-8"
        )
        java(self.trade / "infrastructure" / "readonly" / "Peek.java", 'class Peek { String s = "SELECT * FROM consistency_diff"; }')
        result = self.run_check()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("only module 'report' may have read-only exceptions", result.stdout)
        self.assertIn("module 'trade' accesses table 'consistency_diff' owned by 'report'", result.stdout)

    def test_exception_entries_must_be_foreign_registered_tables(self) -> None:
        (self.root / "db" / "readonly-exceptions.yml").write_text(
            "report:\n  - consistency_diff\n  - ghost_table\n", encoding="utf-8"
        )
        result = self.run_check()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("'consistency_diff' already belongs to 'report'", result.stdout)
        self.assertIn("'ghost_table' is not registered", result.stdout)


if __name__ == "__main__":
    unittest.main()
