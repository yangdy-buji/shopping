#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""scripts/ops/cleanup-e2e-leftovers.py 的离线自测（UAT E15）：只匹配测试脚本命名、真实活动不动、分页取全、预演不写、执行按批下架（不访问任何服务）。"""
from __future__ import annotations

import contextlib
import importlib.util
import io
import json
import pathlib
import tempfile
import unittest
from datetime import datetime, timedelta, timezone

ROOT = pathlib.Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("cleanup_e2e_leftovers", ROOT / "ops" / "cleanup-e2e-leftovers.py")
cl = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(cl)  # type: ignore[union-attr]


class FakeAdmin:
    """按路径与 status 参数返回列表；记录写请求。"""

    def __init__(self, promos, templates, offers, session_status=200, providers=None, open_orders=None):
        self.data = {"promotions": promos, "templates": templates, "offers": offers}
        self.providers = providers or []
        self.open_orders = open_orders or {}  # providerId → {status: 张数}
        self.writes: list[tuple[str, str, dict]] = []
        self.session_status = session_status
        self.jar = []

    def get(self, path: str):
        base, _, q = path.partition("?")
        params = dict(p.split("=", 1) for p in q.split("&") if p)
        if base.endswith("/service/providers"):
            return self.providers  # 列表接口不分页，返回数组
        if base.endswith("/service/work-orders"):
            return {"items": [], "total": self.open_orders.get(params["providerId"], {}).get(params["status"], 0)}
        kind = base.rsplit("/", 1)[-1]
        rows = [r for r in self.data[kind] if r.get("status") == params.get("status")]
        page, size = int(params["page"]), int(params["size"])
        return {"items": rows[(page - 1) * size: page * size], "total": len(rows)}

    def request(self, method: str, path: str, body=None, check: bool = True):
        if method == "GET":
            return self.session_status, {}
        self.writes.append((method, path, body))
        return 200, None


def promo(i, name, status="ACTIVE", start=None):
    return {"id": str(i), "name": name, "status": status, "startAt": start}


class MatchTest(unittest.TestCase):
    def test_only_test_names_match(self) -> None:
        for name in ("Walk spend 1A2B3C4D", "E2E coupon $5 over $50 A1B2C3", "Demo3 spend 100 save 10 ABC123"):
            self.assertTrue(cl.matches(cl.PROMOTION_NAMES, name), name)
        for name in ("Free shipping over $75", "Walk spend", "Walk spend 1a2b3c4d", "Synthetic spend 100 save 10 ABC123",
                     "E2E sale", "My Walk spend 1A2B3C4D", None, ""):
            self.assertFalse(cl.matches(cl.PROMOTION_NAMES, name), name)
        self.assertTrue(cl.matches(cl.TEMPLATE_NAMES, "Walk $5 off 1A2B3C4D"))
        self.assertTrue(cl.matches(cl.TEMPLATE_NAMES, "Demo3 $5 off ABC123"))
        self.assertFalse(cl.matches(cl.TEMPLATE_NAMES, "Welcome $5 off"))
        self.assertTrue(cl.matches(cl.OFFER_SKUS, "WALK-1A2B3C4D-MAIN"))
        self.assertTrue(cl.matches(cl.OFFER_SKUS, "DEMO3-ABC123-PA"))
        self.assertFalse(cl.matches(cl.OFFER_SKUS, "KTL-1001"))
        self.assertFalse(cl.matches(cl.OFFER_SKUS, "SYN-ABC123-A"))

    def test_recent_ones_are_skipped(self) -> None:
        now = datetime(2026, 11, 12, 12, tzinfo=timezone.utc)
        self.assertFalse(cl.old_enough("2026-11-12T11:30:00Z", timedelta(hours=2), now))
        self.assertTrue(cl.old_enough("2026-11-12T09:00:00Z", timedelta(hours=2), now))
        self.assertTrue(cl.old_enough(None, timedelta(hours=2), now))
        self.assertTrue(cl.old_enough("2026-11-12T11:30:00Z", timedelta(0), now))


class RunTest(unittest.TestCase):
    def setUp(self) -> None:
        promos = [promo(i, f"Walk spend {i:08X}") for i in range(130)]  # 超过一页
        promos += [promo(900, "Free shipping over $75"), promo(901, "E2E spend 100 save 10 ABC123", "PAUSED"),
                   promo(902, "E2E old A1B2C3", "ENDED"),
                   promo(903, "E2E running AAAAAA", start=(datetime.now(timezone.utc) - timedelta(minutes=5)).isoformat())]
        templates = [{"id": "t1", "name": "Walk $5 off 1A2B3C4D", "status": "ACTIVE"},
                     {"id": "t2", "name": "Welcome $5 off", "status": "ACTIVE"}]
        offers = [{"offerId": str(i), "sellerSku": f"DEMO3-{i:06X}-PA", "title": "E2E", "status": "ON_SHELF"} for i in range(60)]
        offers.append({"offerId": "real", "sellerSku": "KTL-1001", "title": "Kettle", "status": "ON_SHELF"})
        self.admin = FakeAdmin(promos, templates, offers)

    def test_preview_writes_nothing(self) -> None:
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, cl.run(self.admin, False, timedelta(hours=2)))
        self.assertEqual([], self.admin.writes)
        text = out.getvalue()
        self.assertIn("测试活动（将置 ENDED）：131", text)
        self.assertIn("Free shipping over $75", text)  # 只列出供核对
        self.assertIn("测试商品（在售，将下架）：60", text)

    def test_apply_ends_matches_and_offshelves_in_batches(self) -> None:
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, cl.run(self.admin, True, timedelta(hours=2)))
        ended = {p for _, p, b in self.admin.writes if b == {"status": "ENDED"}}
        self.assertIn("/api/admin/v1/promotion/promotions/901/status", ended)
        self.assertIn("/api/admin/v1/promotion/templates/t1/status", ended)
        self.assertNotIn("/api/admin/v1/promotion/promotions/900/status", ended)
        self.assertNotIn("/api/admin/v1/promotion/promotions/903/status", ended)
        self.assertNotIn("/api/admin/v1/promotion/templates/t2/status", ended)
        batches = [b["offerIds"] for _, p, b in self.admin.writes if p == "/api/admin/v1/offers/off-shelf"]
        self.assertEqual([50, 10], [len(b) for b in batches])
        self.assertNotIn("real", sum(batches, []))


def snowflake(at: datetime) -> str:
    return str((int(at.timestamp() * 1000) - cl.SNOWFLAKE_EPOCH_MS) << 22)


def provider(at: datetime, name: str, code: str, status: str = "ACTIVE") -> dict:
    return {"id": snowflake(at), "name": name, "providerCode": code, "status": status}


class ProviderTest(unittest.TestCase):
    """测试服务方（变更 iteration-5 #769）：名称与编码同时匹配、只停用 ACTIVE、跳过最近建的与名下有未完成工单的。"""

    def test_name_and_code_must_both_match(self) -> None:
        for name, code in (("Walk Install Team 1A2B3C4D", "WALK-1A2B3C4D"), ("Walk Install Team WABC123", "WALK-WABC123"),
                           ("Write Provider 1A2B3C4D", "W1A2B3C4D"), ("Demo Install Team ABC123", "DEMO-ABC123")):
            self.assertTrue(cl.test_provider({"name": name, "providerCode": code}), name)
        for name, code in (("Walk Install Team 1A2B3C4D", "ACME-1"), ("Acme Installers", "WALK-1A2B3C4D"),
                           ("Demo Install Team abc123", "DEMO-abc123"), ("P430 Team B ABC123", "P430B-ABC123"), ("", "")):
            self.assertFalse(cl.test_provider({"name": name, "providerCode": code}), name)

    def test_snowflake_time_round_trips(self) -> None:
        at = datetime(2026, 11, 14, 1, 16, 29, tzinfo=timezone.utc)
        self.assertEqual(at, cl.snowflake_time(snowflake(at)))
        self.assertEqual(datetime(2026, 11, 14, 1, 16, 29, 832000, tzinfo=timezone.utc), cl.snowflake_time("2121411917986029569"))
        self.assertIsNone(cl.snowflake_time("not-an-id"))

    def test_apply_suspends_only_old_idle_active_test_providers(self) -> None:
        old = datetime.now(timezone.utc) - timedelta(days=2)
        fresh = datetime.now(timezone.utc) - timedelta(minutes=10)
        idle = provider(old, "Walk Install Team 1A2B3C4D", "WALK-1A2B3C4D")
        busy = provider(old - timedelta(seconds=1), "Demo Install Team ABC123", "DEMO-ABC123")
        rows = [idle, busy,
                provider(fresh, "Walk Install Team 0F0F0F0F", "WALK-0F0F0F0F"),  # 可能正在跑的 E2E
                provider(old, "Write Provider 1A2B3C4D", "W1A2B3C4D", status="PENDING_REVIEW"),
                provider(old, "Acme Installers", "ACME-1")]
        admin = FakeAdmin([], [], [], providers=rows, open_orders={busy["id"]: {"DISPATCHED": 2}})
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, cl.run(admin, False, timedelta(hours=2)))
        self.assertEqual([], admin.writes)
        self.assertIn("测试服务方（启用中，将停用）：1", out.getvalue())
        self.assertIn("未完成工单 2", out.getvalue())
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, cl.run(admin, True, timedelta(hours=2)))
        suspended = [p for _, p, _ in admin.writes if p.endswith("/suspend")]
        self.assertEqual([f"/api/admin/v1/service/providers/{idle['id']}/suspend"], suspended)


class SessionTest(unittest.TestCase):
    def test_session_reused_only_when_valid(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d) / "s.json"
            f.write_text(json.dumps([{"name": "SID", "value": "x", "domain": "localhost.local", "path": "/", "secure": False}]))
            ok = FakeAdmin([], [], [])
            ok.jar = cl.http.cookiejar.CookieJar()
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertTrue(cl.reuse_session(ok, f, "http://localhost:8001"))
            expired = FakeAdmin([], [], [], session_status=401)
            expired.jar = cl.http.cookiejar.CookieJar()
            self.assertFalse(cl.reuse_session(expired, f, "http://localhost:8001"))
            self.assertEqual(0, len(list(expired.jar)))
            other = FakeAdmin([], [], [])
            other.jar = cl.http.cookiejar.CookieJar()
            with contextlib.redirect_stdout(io.StringIO()):
                cl.reuse_session(other, f, "http://admin.example.test")
            self.assertEqual(0, len(list(other.jar)))  # 其他主机不带 dev 的 Cookie
            self.assertFalse(cl.reuse_session(ok, pathlib.Path(d) / "missing.json", "http://localhost:8001"))


if __name__ == "__main__":
    unittest.main()
