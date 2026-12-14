#!/usr/bin/env python3
"""scripts/ops/synthetic-traffic.py 的离线自测：只允许 shop-staging、SQL 只读守卫、TOTP 与 secrets 解析（不访问任何服务）。"""
from __future__ import annotations

import contextlib
import importlib.util
import io
import pathlib
import tempfile
import unittest
from unittest import mock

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


class DemoImageTest(unittest.TestCase):
    """合成商品主图取 staging 已有的演示商品图，取不到退回占位图；复用时改主图（staging 走查“合成商品破图”）。"""

    def synthetic(self, tmp):
        args = type("A", (), {"project": "shop-staging", "secrets_file": str(pathlib.Path(tmp) / "none"),
                              "state_file": str(pathlib.Path(tmp) / "state.json")})()
        return st.Synthetic(args)

    def test_pick_skips_placeholder_synthetic_and_non_http(self) -> None:
        search = {"items": [
            {"title": "Synthetic Kettle AB12CD", "mainImage": "https://static-staging.vsmall.cc/product/syn.png"},
            {"title": "Old", "mainImage": st.PLACEHOLDER_IMAGE},
            {"title": "Relative", "mainImage": "/product/a.png"},
            {"title": "Empty", "mainImage": None},
            {"title": "Ceramic Mug", "mainImage": "https://static-staging.vsmall.cc/product/mug.jpg"},
        ]}
        self.assertEqual(st.pick_demo_image(search), "https://static-staging.vsmall.cc/product/mug.jpg")
        # 搜索里没有可用图时看首页楼层（嵌套结构）
        home = {"floors": [{"type": "PRODUCTS", "products": [{"name": "Linen Shirt", "mainImage": "http://localhost:9100/shop/product/s.jpg"}]}]}
        self.assertEqual(st.pick_demo_image({"items": []}, home), "http://localhost:9100/shop/product/s.jpg")
        self.assertIsNone(st.pick_demo_image({"items": [{"title": "x", "mainImage": "ftp://a/b.png"}]}, None))

    def test_product_update_body_keeps_fields_and_swaps_image(self) -> None:
        detail = {"productId": "9", "familyId": "1", "type": "GOODS", "brandId": "2", "modelNumber": "SYN-1", "title": "Synthetic Kettle",
                  "variantAttrs": [], "attrs": [], "mainImage": st.PLACEHOLDER_IMAGE, "weightLb": 3, "taxCode": None, "version": 4,
                  "media": [{"mediaId": "5", "mediaType": "IMAGE", "url": "https://x/a.png", "altText": "a", "sort": 1}], "status": "ACTIVE"}
        body = st.product_update_body(detail, "https://static/p.jpg")
        self.assertEqual(body["mainImage"], "https://static/p.jpg")
        self.assertEqual(body["version"], 4)
        self.assertEqual(body["title"], "Synthetic Kettle")
        self.assertEqual(body["media"], [{"mediaType": "IMAGE", "url": "https://x/a.png", "altText": "a"}])
        self.assertNotIn("status", body)
        self.assertNotIn("productId", body)

    def test_demo_image_falls_back_to_placeholder_when_buyer_api_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            s = self.synthetic(tmp)
            def boom(self, method, path, body=None, check=True):
                raise st.urllib.error.URLError("unreachable")
            with mock.patch.object(st.Client, "request", boom), contextlib.redirect_stdout(io.StringIO()), \
                    contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(s.demo_image(), st.PLACEHOLDER_IMAGE)

    def test_demo_image_uses_search_result_once(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            s = self.synthetic(tmp)
            seen = []
            def fake(self, method, path, body=None, check=True):
                seen.append(path)
                return 200, {"items": [{"title": "Ceramic Mug", "mainImage": "https://static/mug.jpg"}]}
            with mock.patch.object(st.Client, "request", fake), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(s.demo_image(), "https://static/mug.jpg")
                self.assertEqual(s.demo_image(), "https://static/mug.jpg")
            self.assertEqual(seen, ["/api/buyer/v1/catalog/search?size=48", "/api/buyer/v1/catalog/home"])

    def test_reused_offer_gets_demo_image_only_when_different(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            s = self.synthetic(tmp)
            s._image = "https://static/mug.jpg"
            product = {"productId": "9", "familyId": "1", "type": "GOODS", "title": "Synthetic Filter", "mainImage": st.PLACEHOLDER_IMAGE,
                       "media": [], "version": 2}
            puts = []
            admin = mock.Mock()
            admin.get.side_effect = lambda path: {"productId": "9", "status": "ON_SHELF"} if path.startswith("/api/admin/v1/offers/") else dict(product)
            admin.put.side_effect = lambda path, body: puts.append((path, body)) or {"productId": "9", "version": 3}
            admin.request.return_value = (200, {"status": "ON_SHELF"})
            s.admin = admin
            with contextlib.redirect_stdout(io.StringIO()):
                s.ensure_image("2001")
            self.assertEqual(len(puts), 1)
            self.assertEqual(puts[0][0], "/api/admin/v1/product-library/products/9")
            self.assertEqual(puts[0][1]["mainImage"], "https://static/mug.jpg")
            self.assertEqual(puts[0][1]["version"], 2)
            # 已是演示商品图：不再编辑
            product["mainImage"] = "https://static/mug.jpg"
            with contextlib.redirect_stdout(io.StringIO()):
                s.ensure_image("2001")
            self.assertEqual(len(puts), 1)
            # 只有占位图可用时不动已有商品
            s._image = st.PLACEHOLDER_IMAGE
            product["mainImage"] = "https://other/x.jpg"
            s.ensure_image("2001")
            self.assertEqual(len(puts), 1)


class ChannelModeTest(unittest.TestCase):
    """staging 接 Stripe 沙盒与 EasyPost 测试模式后按 secrets 判定渠道；只接受测试 key（2026-12-14，合成流量 12-06 起失败）。"""

    def synthetic(self, tmp, text):
        secrets = pathlib.Path(tmp) / "staging.secrets"
        secrets.write_text(text)
        args = type("A", (), {"project": "shop-staging", "secrets_file": str(secrets),
                              "state_file": str(pathlib.Path(tmp) / "state.json")})()
        with contextlib.redirect_stdout(io.StringIO()):
            return st.Synthetic(args)

    def test_mock_mode_when_base_urls_absent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            s = self.synthetic(tmp, "STRIPE_BASE_URL=http://stripe-mock:12111\n")
            self.assertFalse(s.real_stripe)
            self.assertFalse(s.real_easypost)
            self.assertTrue(s.confirmation_ref().startswith("ctoken_syn_"))

    def test_real_mode_with_test_keys(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            s = self.synthetic(tmp, "STRIPE_BASE_URL=https://api.stripe.com/\nSTRIPE_API_KEY=sk_test_x\n"
                                    "EASYPOST_BASE_URL=https://api.easypost.com\nEASYPOST_API_KEY=EZTKx\n")
            self.assertTrue(s.real_stripe)
            self.assertTrue(s.real_easypost)

    def test_live_keys_are_refused(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(st.SyntheticError):
                self.synthetic(tmp, "STRIPE_BASE_URL=https://api.stripe.com\nSTRIPE_API_KEY=sk_live_x\n")
            with self.assertRaises(st.SyntheticError):
                self.synthetic(tmp, "EASYPOST_BASE_URL=https://api.easypost.com\nEASYPOST_API_KEY=EZAKx\n")


if __name__ == "__main__":
    unittest.main()
