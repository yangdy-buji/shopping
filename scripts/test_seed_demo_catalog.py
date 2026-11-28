#!/usr/bin/env python3
"""scripts/ops/seed-demo-catalog.py 与 init-data.py 营销活动部分的离线自测：环境与主机守卫、参数、规格展开、幂等步骤判定、
商品数据与官网口径、包邮活动请求体与差异（不访问任何服务）。"""
from __future__ import annotations

import contextlib
import importlib.util
import io
import json
import pathlib
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent


def load(name: str, file: str):
    spec = importlib.util.spec_from_file_location(name, ROOT / "ops" / file)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


sd = load("seed_demo_catalog", "seed-demo-catalog.py")
initdata = load("init_data", "init-data.py")


class GuardTest(unittest.TestCase):
    def test_prod_and_unknown_envs_are_refused(self) -> None:
        for env in ("prod", "production", "PROD", ""):
            with self.assertRaises(sd.Refused):
                sd.guard_target(env, "http://localhost:8001")

    def test_only_loopback_or_dev_staging_hosts(self) -> None:
        self.assertEqual(sd.guard_target("dev", "http://localhost:8001"), "localhost")
        self.assertEqual(sd.guard_target("dev", "http://127.0.0.1:8001"), "127.0.0.1")
        self.assertEqual(sd.guard_target("staging", "http://[::1]:9001"), "::1")
        self.assertEqual(sd.guard_target("dev", "https://admin.dev.vsmall.cc:8443"), "admin.dev.vsmall.cc")
        self.assertEqual(sd.guard_target("staging", "https://admin.staging.vsmall.cc"), "admin.staging.vsmall.cc")
        # 一级子域写法（staging 经 Tunnel，2026-11-27）
        self.assertEqual(sd.guard_target("staging", "https://admin-staging.vsmall.cc"), "admin-staging.vsmall.cc")
        for url in ("https://admin.vsmall.cc", "https://admin.example.com", "http://10.0.0.5:8001",
                    "http://shop-admin.internal", "ftp://localhost", "localhost:8001", "https://dev.com"):
            with self.subTest(url=url), self.assertRaises(sd.Refused):
                sd.guard_target("dev", url)

    def test_dev_env_must_not_point_at_staging_host(self) -> None:
        with self.assertRaises(sd.Refused):
            sd.guard_target("dev", "https://admin.staging.vsmall.cc")
        with self.assertRaises(sd.Refused):
            sd.guard_target("dev", "https://admin-staging.vsmall.cc")
        for url in ("https://admin-prod.vsmall.cc", "https://stagingx.vsmall.cc", "https://admin-stage.vsmall.cc"):
            with self.subTest(url=url), self.assertRaises(sd.Refused):
                sd.guard_target("staging", url)

    def test_main_refuses_prod_before_any_request(self) -> None:
        err = io.StringIO()
        with contextlib.redirect_stderr(err), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(sd.main(["--env", "prod", "--admin", "https://admin.vsmall.cc"]), 2)
            self.assertEqual(sd.main(["--env", "dev", "--admin", "https://admin.vsmall.cc"]), 2)
        self.assertIn("拒绝", err.getvalue())


class ArgsTest(unittest.TestCase):
    def test_defaults_follow_env(self) -> None:
        a = sd.parse_args([])
        self.assertEqual((a.env, a.admin, a.dry_run, a.stock), ("dev", "http://localhost:8001", False, 50))
        self.assertTrue(a.secrets_file.endswith("dev.secrets"))
        self.assertTrue(a.totp_file.endswith("dev-admin-totp"))
        b = sd.parse_args(["--env", "staging", "--dry-run"])
        self.assertEqual((b.admin, b.dry_run), ("http://localhost:9001", True))
        self.assertTrue(b.totp_file.endswith("staging-admin-totp"))

    def test_stock_must_be_positive(self) -> None:
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            sd.parse_args(["--stock", "0"])

    def test_missing_images_are_reported_before_login(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(len(sd.check_images(pathlib.Path(tmp))), 12)
            for p in sd.PRODUCTS:
                (pathlib.Path(tmp) / f"{p['slug']}-1200.webp").write_bytes(b"RIFF")
            self.assertEqual(sd.check_images(pathlib.Path(tmp)), [])
            err = io.StringIO()
            with tempfile.TemporaryDirectory() as empty, contextlib.redirect_stderr(err), \
                    contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(sd.main(["--images", empty]), 2)
            self.assertIn("缺少商品图", err.getvalue())

    def test_secrets_and_totp(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            f = pathlib.Path(tmp) / "dev.secrets"
            f.write_text("# c\nBOOTSTRAP_ADMIN_PASSWORD = a=b\n")
            self.assertEqual(sd.read_kv(f), {"BOOTSTRAP_ADMIN_PASSWORD": "a=b"})
            self.assertEqual(sd.read_kv(pathlib.Path(tmp) / "none"), {})
        # RFC 6238 附录 B：T = 59 秒 → 94287082 的后 6 位
        self.assertEqual(sd.totp("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", 59), "287082")


class CatalogDataTest(unittest.TestCase):
    def test_twelve_site_products_with_unique_skus(self) -> None:
        self.assertEqual(len(sd.PRODUCTS), 12)
        skus = [v["sku"] for p in sd.PRODUCTS for v in sd.expand_variants(p)]
        self.assertEqual(len(skus), len(set(skus)))
        self.assertEqual(sorted(p["sku"] for p in sd.PRODUCTS),
                         [f"VS-AP-00{i}" for i in range(1, 9)] + [f"VS-HO-00{i}" for i in range(1, 5)])
        for p in sd.PRODUCTS:
            root, leaf = p["category"].split("/")
            self.assertIn(leaf, sd.CATEGORIES[root])
            self.assertGreater(float(p["weightLb"]), 0)
            self.assertRegex(p["price"], r"^\d+\.\d{2}$")

    def test_floor_split_is_eight_apparel_and_four_home(self) -> None:
        roots = [p["category"].split("/")[0] for p in sd.PRODUCTS]
        self.assertEqual((roots.count("Apparel"), roots.count("Home & Living")), (8, 4))

    def test_prices_match_site_list_when_available(self) -> None:
        site = pathlib.Path.home() / ".cache/shop-verify/vsmall-redesign/site-products.txt"
        if not site.exists():
            self.skipTest("本机没有官网商品清单")
        rows = {c[0]: c for c in (line.split("|") for line in site.read_text().splitlines()) if len(c) >= 5 and c[3] == "img"}
        for p in sd.PRODUCTS:
            row = rows[p["slug"]]
            self.assertEqual((row[1], row[2].lstrip("$")), (p["sku"], p["price"]))
            self.assertEqual(row[4], p["description"])

    def test_only_two_apparel_items_have_variants(self) -> None:
        multi = [p["slug"] for p in sd.PRODUCTS if p.get("variants")]
        self.assertEqual(multi, ["cotton-crew-tee", "pointelle-knit-cardigan"])
        for p in sd.PRODUCTS:
            for code, values in (p.get("variants") or {}).items():
                self.assertEqual(sd.missing_values(sd.ATTRIBUTES[code]["values"], values), [])


class VariantTest(unittest.TestCase):
    def test_single_variant_keeps_site_sku(self) -> None:
        mug = next(p for p in sd.PRODUCTS if p["slug"] == "ceramic-mug")
        self.assertEqual(sd.expand_variants(mug), [{"sku": "VS-HO-001", "combo": {}, "title": "Ceramic Mug"}])

    def test_color_by_size_cartesian_product(self) -> None:
        cardigan = next(p for p in sd.PRODUCTS if p["slug"] == "pointelle-knit-cardigan")
        vs = sd.expand_variants(cardigan)
        self.assertEqual(len(vs), 6)
        self.assertEqual(vs[0], {"sku": "VS-AP-004-GRE-S", "combo": {"color": "Green", "size": "Small"},
                                 "title": "Pointelle Knit Cardigan - Green, Small"})
        self.assertEqual([v["sku"] for v in vs][-1], "VS-AP-004-OAT-L")

    def test_size_only(self) -> None:
        tee = next(p for p in sd.PRODUCTS if p["slug"] == "cotton-crew-tee")
        self.assertEqual([v["sku"] for v in sd.expand_variants(tee)],
                         ["VS-AP-002-S", "VS-AP-002-M", "VS-AP-002-L", "VS-AP-002-XL"])

    def test_missing_values_only_appends(self) -> None:
        self.assertEqual(sd.missing_values(["Black", "Green"], ["Green", "Oatmeal"]), ["Oatmeal"])
        self.assertEqual(sd.missing_values(["Green", "Oatmeal"], ["Green", "Oatmeal"]), [])


class IdempotencyTest(unittest.TestCase):
    def test_new_offer_runs_every_step(self) -> None:
        self.assertEqual(sd.offer_steps(None, None, False), ["create", "review", "price", "inbound", "shelf"])

    def test_on_shelf_offer_is_left_alone(self) -> None:
        o = {"status": "ON_SHELF", "contentReviewStatus": "APPROVED"}
        self.assertEqual(sd.offer_steps(o, 12, True), [])

    def test_interrupted_offer_resumes_missing_steps(self) -> None:
        o = {"status": "DRAFT", "contentReviewStatus": "PENDING"}
        self.assertEqual(sd.offer_steps(o, 0, False), ["review", "price", "inbound", "shelf"])
        o = {"status": "DRAFT", "contentReviewStatus": "APPROVED"}
        self.assertEqual(sd.offer_steps(o, 50, True), ["shelf"])

    def test_sold_out_on_shelf_offer_replays_inbound_request_only(self) -> None:
        # 入库单 requestId 固定，服务端返回首次的单号、确认幂等：不会重复入库
        o = {"status": "ON_SHELF", "contentReviewStatus": "APPROVED"}
        self.assertEqual(sd.offer_steps(o, 0, True), ["inbound"])

    def test_banned_or_manually_unshelved_offers_are_not_republished(self) -> None:
        self.assertEqual(sd.offer_steps({"status": "BANNED", "contentReviewStatus": "APPROVED"}, 0, False), [])
        self.assertNotIn("shelf", sd.offer_steps({"status": "OFF_SHELF", "contentReviewStatus": "APPROVED"}, 5, True))

    def test_unit_cost_is_forty_percent(self) -> None:
        self.assertEqual(sd.unit_cost("62.00"), "24.80")
        self.assertEqual(sd.unit_cost("22.00"), "8.80")


class FreeShippingInitTest(unittest.TestCase):
    def setUp(self) -> None:
        data = json.loads((ROOT.parent / "deploy/init/promotion.json").read_text())
        self.spec = data["promotions"][0]

    def test_spec_is_official_75_standard_only(self) -> None:
        body = initdata.promotion_body(self.spec)
        self.assertEqual(body["type"], "FREE_SHIPPING")
        self.assertEqual(body["freeShippingThreshold"], {"amount": "75.00", "currency": "USD"})
        self.assertEqual(body["shippingMethods"], ["STANDARD"])
        self.assertIsNone(body["scope"])
        self.assertIsNone(body["endAt"])
        self.assertIsNone(body["budget"])
        self.assertEqual(body["bearer"], "SELLER")  # PLATFORM 带资必须设预算
        self.assertTrue(body["requestId"])

    def test_diff(self) -> None:
        have = {"freeShippingThreshold": {"amount": "75.00"}, "shippingMethods": ["STANDARD"], "includeSalePrice": True,
                "endAt": None, "bearer": "SELLER", "status": "ACTIVE"}
        self.assertEqual(initdata.promotion_diff(have, self.spec), [])
        changed = {**have, "freeShippingThreshold": {"amount": "49"}, "shippingMethods": [], "status": "ENDED"}
        self.assertEqual(len(initdata.promotion_diff(changed, self.spec)), 3)


class InitOnlyTest(unittest.TestCase):
    def test_only_sections(self) -> None:
        self.assertEqual(initdata.parse_only("promotions"), {"promotions"})
        self.assertEqual(initdata.parse_only(" freight , promotions "), {"freight", "promotions"})
        for bad in ("", "promotion", "catalog,nope"):
            with self.subTest(bad=bad), self.assertRaises(initdata.argparse.ArgumentTypeError):
                initdata.parse_only(bad)


class FreightInitTest(unittest.TestCase):
    def test_fulfillment_init_matches_official_rates(self) -> None:
        data = json.loads((ROOT.parent / "deploy/init/fulfillment.json").read_text())
        rules = {(r["serviceLevel"], r["regionType"]): r for r in data["freightTemplates"][0]["rules"] if not r["undeliverable"]}
        self.assertEqual((rules[("STANDARD", "ALL")]["firstFee"], rules[("STANDARD", "ALL")]["additionalFee"]), ("5.95", "0.00"))
        self.assertEqual((rules[("EXPEDITED", "ALL")]["firstFee"], rules[("EXPEDITED", "ALL")]["additionalFee"]), ("14.95", "0.00"))
        self.assertEqual(data["freightTemplates"][0]["chargeMode"], "BY_WEIGHT")  # AK / HI / PR 续重保留


if __name__ == "__main__":
    unittest.main()
