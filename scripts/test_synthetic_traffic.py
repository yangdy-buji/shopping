#!/usr/bin/env python3
"""scripts/ops/synthetic-traffic.py 的离线自测：只允许 shop-staging、SQL 只读守卫、TOTP 与 secrets 解析（不访问任何服务）。"""
from __future__ import annotations

import contextlib
import importlib.util
import io
import pathlib
import tempfile
import unittest

PATH = pathlib.Path(__file__).resolve().parent / "ops" / "synthetic-traffic.py"
spec = importlib.util.spec_from_file_location("synthetic_traffic", PATH)
st = importlib.util.module_from_spec(spec)
spec.loader.exec_module(st)


class SyntheticTrafficTest(unittest.TestCase):
    def test_only_staging_project_is_allowed(self) -> None:
        self.assertEqual(st.guard_project("shop-staging"), "shop-staging")
        with self.assertRaises(st.SyntheticError):
            st.guard_project("shop")
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            st.main(["--project", "shop"])

    def test_totp_matches_rfc6238_vector(self) -> None:
        # RFC 6238 附录 B：密钥 "12345678901234567890"，T = 59 秒 → 94287082 的后 6 位
        self.assertEqual(st.totp("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", 59), "287082")

    def test_secrets_and_sql_guard(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            secrets = pathlib.Path(tmp) / "staging.secrets"
            secrets.write_text("# comment\nBOOTSTRAP_ADMIN_EMAIL=a@example.test\nDB_PASSWORD = x=y\n")
            self.assertEqual(st.read_kv(secrets), {"BOOTSTRAP_ADMIN_EMAIL": "a@example.test", "DB_PASSWORD": "x=y"})
            self.assertEqual(st.read_kv(pathlib.Path(tmp) / "missing"), {})
            args = type(
                "A",
                (),
                {"project": "shop-staging", "secrets_file": str(secrets), "state_file": str(pathlib.Path(tmp) / "state.json")},
            )()
            s = st.Synthetic(args)
            for bad in ("DELETE FROM trade_order", "SELECT 1; DROP TABLE x"):
                with self.assertRaises(st.SyntheticError):
                    s.sql(bad)
            with self.assertRaises(st.SyntheticError):
                s.q("S1' OR '1'='1")
            self.assertEqual(s.q("S1-ABC_9"), "S1-ABC_9")


if __name__ == "__main__":
    unittest.main()
