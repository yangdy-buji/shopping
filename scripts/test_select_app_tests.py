#!/usr/bin/env python3
"""scripts/ci/select_app_tests.py（「相关」模式的测试选择）的自测（platform-spi #930）。

用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import importlib.util
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "ci" / "select_app_tests.py"

_spec = importlib.util.spec_from_file_location("select_app_tests", SCRIPT)
sel = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(sel)


def pom(artifact: str, *deps: str) -> str:
    ds = "".join(
        f"<dependency><groupId>com.yuanyuan</groupId><artifactId>{d}</artifactId></dependency>" for d in deps
    )
    return (
        '<project xmlns="http://maven.apache.org/POM/4.0.0"><artifactId>'
        + artifact
        + f"</artifactId><dependencies>{ds}</dependencies></project>\n"
    )


class FakeRepo(unittest.TestCase):
    """迷你仓库：payment ← trade ← web-buyer ← app；b2b 独立；app 测试含核心集、轻测试、夹具与各类引用方式。"""

    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        r = self.root = self.tmp / "repo"
        files = {
            "pom.xml": pom("yuanyuan-parent"),
            "modules/payment/pom.xml": pom("payment"),
            "modules/payment/src/main/java/com/yuanyuan/payment/api/PayApi.java": "package com.yuanyuan.payment.api;\n",
            "modules/payment/src/main/java/com/yuanyuan/payment/domain/Pay.java": "package com.yuanyuan.payment.domain;\n",
            "modules/payment/src/test/java/com/yuanyuan/payment/PayTest.java": "class PayTest {}\n",
            "modules/payment/src/test/java/com/yuanyuan/payment/PayHelper.java": "class PayHelper {}\n",
            "modules/trade/pom.xml": pom("trade", "payment"),
            "modules/trade/src/main/java/com/yuanyuan/trade/T.java": "package com.yuanyuan.trade;\n",
            "modules/trade/src/test/java/com/yuanyuan/trade/TradeTests.java": "class TradeTests {}\n",
            "modules/b2b/pom.xml": pom("b2b"),
            "modules/b2b/src/main/java/com/yuanyuan/b2b/B.java": "package com.yuanyuan.b2b;\n",
            "modules/b2b/src/test/java/com/yuanyuan/b2b/BTest.java": "class BTest {}\n",
            "plugins/shop-plugin-x/pom.xml": pom("shop-plugin-x"),
            "plugins/shop-plugin-x/src/test/java/com/yuanyuan/plugin/x/XTckTest.java": "class XTckTest {}\n",
            "web/web-buyer/pom.xml": pom("web-buyer", "trade", "payment"),
            "web/web-buyer/src/main/java/com/yuanyuan/web/buyer/PayController.java": (
                "package com.yuanyuan.web.buyer;\nimport com.yuanyuan.payment.api.PayApi;\n"
                '/** the class comment */\n@RequestMapping("/api/buyer/v1")\npublic class PayController {\n'
                '  @PostMapping("/payment-methods/{id}/default")\n  void a() {}\n  @GetMapping(value = "/payment-methods", produces = "application/json")\n  void b() {}\n}\n'
            ),
            "web/web-buyer/src/main/java/com/yuanyuan/web/buyer/CartController.java": (
                "package com.yuanyuan.web.buyer;\nimport com.yuanyuan.trade.T;\n"
                '@RequestMapping("/api/buyer/v1/cart")\nclass CartController {\n  @PostMapping\n  void a() {}\n}\n'
            ),
            "app/pom.xml": pom("shop-app", "web-buyer", "trade", "payment", "b2b", "shop-plugin-x"),
            "app/src/test/java/com/yuanyuan/ModularityTest.java": "class ModularityTest {}\n",
            "app/src/test/java/com/yuanyuan/AppIntegrationTest.java": "@SpringBootTest class AppIntegrationTest {}\n",
            "app/src/test/java/com/yuanyuan/GuardTest.java": "class GuardTest { /* 扫 classpath */ }\n",
            "app/src/test/java/com/yuanyuan/PayImportIntegrationTest.java": (
                "import com.yuanyuan.payment.api.PayApi;\n@SpringBootTest class PayImportIntegrationTest {}\n"
            ),
            "app/src/test/java/com/yuanyuan/PayHttpIntegrationTest.java": (
                '@SpringBootTest class PayHttpIntegrationTest { String u = "/api/buyer/v1/payment-methods/" + id; }\n'
            ),
            "app/src/test/java/com/yuanyuan/PayMethodsXIntegrationTest.java": (
                '@SpringBootTest class PayMethodsXIntegrationTest { String u = "/api/buyer/v1/payment-methods-x"; }\n'
            ),
            "app/src/test/java/com/yuanyuan/EventIntegrationTest.java": (
                "@SpringBootTest class EventIntegrationTest { com.yuanyuan.events.payment.Paid p; }\n"
            ),
            "app/src/test/java/com/yuanyuan/PayDoubles.java": "import com.yuanyuan.payment.api.PayApi;\nclass PayDoubles {}\n",
            "app/src/test/java/com/yuanyuan/ViaHelperIntegrationTest.java": "@SpringBootTest class ViaHelperIntegrationTest { PayDoubles d; }\n",
            "app/src/test/java/com/yuanyuan/ContainerBase.java": "abstract class ContainerBase { static SharedMySql db; }\n",
            "app/src/test/java/com/yuanyuan/SubclassIntegrationTest.java": "class SubclassIntegrationTest extends ContainerBase {}\n",
            "app/src/test/java/com/yuanyuan/BorrowsTestIntegrationTest.java": (
                "@SpringBootTest class BorrowsTestIntegrationTest { Object o = PayImportIntegrationTest.class; }\n"
            ),
            "app/src/test/java/com/yuanyuan/CommentOnlyIntegrationTest.java": (
                "/** 与 PayDoubles 无关 */\n@SpringBootTest class CommentOnlyIntegrationTest {}\n"
            ),
            "app/src/test/java/com/yuanyuan/B2bIntegrationTest.java": "import com.yuanyuan.b2b.B;\n@SpringBootTest class B2bIntegrationTest {}\n",
            "app/src/test/java/com/yuanyuan/CartIntegrationTest.java": '@SpringBootTest class CartIntegrationTest { String u = "/api/buyer/v1/cart"; }\n',
            # 提示文案（#931）
            "common-core/pom.xml": pom("shop-common-core"),
            "common-core/src/main/resources/i18n/messages.properties": "# c\nPAY_DECLINED=Your card was declined by the bank.\nCART_EMPTY=Cart is empty\n",
            "common-core/src/main/resources/i18n/messages_zh_CN.properties": "PAY_DECLINED=银行拒绝了你的卡。\n",
            "modules/b2b/src/test/java/com/yuanyuan/b2b/B2bTextsTest.java": "class B2bTextsTest { ShopMessages m; }\n",
            "app/src/test/java/com/yuanyuan/DeclineIntegrationTest.java": (
                '@SpringBootTest class DeclineIntegrationTest { String m = "Your card was declined by the bank."; }\n'
            ),
            "app/src/test/java/com/yuanyuan/KeyIntegrationTest.java": '@SpringBootTest class KeyIntegrationTest { String k = "CART_EMPTY"; }\n',
        }
        for p, text in files.items():
            f = r / p
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text(text, encoding="utf-8")
        self.saved = sel.CORE, sel.APP_ALL_RATIO
        sel.CORE = ("com/yuanyuan/ModularityTest.java", "com/yuanyuan/AppIntegrationTest.java")
        sel.APP_ALL_RATIO = 0.95

    def tearDown(self):
        sel.CORE, sel.APP_ALL_RATIO = self.saved
        shutil.rmtree(self.tmp)

    def app(self, result) -> set[str]:
        return {pathlib.PurePosixPath(p).stem for p in result["app_selected"]}


class SelectTest(FakeRepo):
    def test_payment(self):
        r = sel.select(self.root, {"modules/payment"})
        self.assertEqual(r["unit_modules"], ["modules/payment", "modules/trade", "web/web-buyer"])  # 下游，不含 app
        self.assertIn("com/yuanyuan/payment/PayTest.java", r["unit_tests"])
        self.assertIn("com/yuanyuan/trade/TradeTests.java", r["unit_tests"])
        self.assertNotIn("com/yuanyuan/payment/PayHelper.java", r["unit_tests"])  # 不是测试类名
        self.assertEqual(
            self.app(r),
            {
                "ModularityTest", "AppIntegrationTest",  # 核心集
                "GuardTest",  # 轻测试全选
                "PayImportIntegrationTest", "PayHttpIntegrationTest", "EventIntegrationTest", "ViaHelperIntegrationTest",
            },
        )
        # 不选：相近路径、只借用别的测试类、只在注释里提到夹具、经基类起容器但不相关、别的模块
        self.assertEqual(r["heavy_total"], 13)

    def test_controller_paths(self):
        src = (self.root / "web/web-buyer/src/main/java/com/yuanyuan/web/buyer/PayController.java").read_text()
        self.assertEqual(
            sorted(sel.controller_paths(src)), ["/api/buyer/v1/payment-methods", "/api/buyer/v1/payment-methods/{id}/default"]
        )
        self.assertEqual(sel.path_key("/api/buyer/v1/payment-methods/{id}/default"), "/api/buyer/v1/payment-methods")
        self.assertIsNone(sel.path_key("/api/admin/v1"))
        self.assertEqual(sel.path_key("/webhooks/stripe"), "/webhooks/stripe")

    def test_trade_via_http_and_b2b_isolated(self):
        r = sel.select(self.root, {"modules/trade"})
        self.assertIn("CartIntegrationTest", self.app(r))
        self.assertNotIn("PayImportIntegrationTest", self.app(r))
        b = sel.select(self.root, {"modules/b2b"})
        self.assertEqual(b["unit_modules"], ["modules/b2b"])
        self.assertEqual(self.app(b), {"ModularityTest", "AppIntegrationTest", "GuardTest", "B2bIntegrationTest"})

    def test_changed_app_test_and_tck_excluded(self):
        r = sel.select(self.root, {"app-test:app/src/test/java/com/yuanyuan/PayImportIntegrationTest.java"})
        self.assertIn("PayImportIntegrationTest", self.app(r))
        self.assertIn("BorrowsTestIntegrationTest", self.app(r))  # 引用了改动的测试类
        self.assertEqual(r["unit_tests"], [])
        p = sel.select(self.root, {"plugins/shop-plugin-x"})
        self.assertEqual(p["unit_tests"], [])  # *TckTest 由 plugin-tck 执行照跑

    def test_heavy_detection_follows_inheritance(self):
        app = sel.AppSources(self.root)
        self.assertIn("com/yuanyuan/SubclassIntegrationTest.java", app.heavy)
        self.assertNotIn("com/yuanyuan/GuardTest.java", app.heavy)

    def test_app_all_threshold(self):
        sel.APP_ALL_RATIO = 0.3
        r = sel.select(self.root, {"modules/payment"})
        self.assertTrue(r["app_all"])
        self.assertEqual(len(r["app_selected"]), r["app_total"])

    def test_unknown_module(self):
        with self.assertRaises(LookupError):
            sel.select(self.root, {"modules/nope"})

    def test_outputs(self):
        out = self.tmp / "out"
        sel.write_outputs(sel.select(self.root, {"modules/b2b"}), out)
        flt = (out / "test-filter.txt").read_text().strip().split(",")
        self.assertIn("com/yuanyuan/b2b/BTest.java", flt)
        self.assertIn("com/yuanyuan/B2bIntegrationTest.java", flt)
        self.assertIn("modules/b2b", (out / "selected-tests.txt").read_text())


class I18nSelectTest(FakeRepo):
    def test_readers_and_terms(self):
        r = sel.select(self.root, {"i18n"}, ['"CART_EMPTY"'])
        self.assertEqual(r["unit_tests"], ["com/yuanyuan/b2b/B2bTextsTest.java"])  # 只选读文案资源的单测，不跑下游
        self.assertEqual(r["unit_modules"], ["modules/b2b（仅文案相关测试）"])
        self.assertTrue({"KeyIntegrationTest", "GuardTest", "ModularityTest"} <= self.app(r))
        self.assertNotIn("DeclineIntegrationTest", self.app(r))
        self.assertNotIn("PayImportIntegrationTest", self.app(r))


class CliTest(FakeRepo):
    def git(self, *args):
        subprocess.run(
            ["git", "-c", "user.name=t", "-c", "user.email=t@example.test", *args], cwd=self.root, check=True, capture_output=True
        )

    def test_from_diff_and_rejects_global(self):
        ci = self.root / "scripts" / "ci"
        ci.mkdir(parents=True)
        for n in ("change_scope.py", "docs_only.py", "select_app_tests.py"):
            shutil.copy(ROOT / "scripts" / "ci" / n, ci / n)
        self.git("init", "-q", "-b", "main")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "init")
        self.git("checkout", "-q", "-b", "f")
        (self.root / "modules/b2b/src/main/java/com/yuanyuan/b2b/B.java").write_text("package com.yuanyuan.b2b; class B {}\n")
        self.git("commit", "-qam", "feat: b")
        run = lambda: subprocess.run(  # noqa: E731
            ["python3", str(ci / "select_app_tests.py"), "main", "--out-dir", "out"], cwd=self.root, capture_output=True, text=True
        )
        r = run()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("B2bIntegrationTest", (self.root / "out" / "test-filter.txt").read_text())
        (self.root / "app/src/test/java/com/yuanyuan/PayDoubles.java").write_text("class PayDoubles { int x; }\n")
        self.git("commit", "-qam", "test: shared fixture")
        self.assertEqual(run().returncode, 3)

    def test_i18n_terms_from_diff(self):
        ci = self.root / "scripts" / "ci"
        ci.mkdir(parents=True)
        for n in ("change_scope.py", "docs_only.py", "select_app_tests.py"):
            shutil.copy(ROOT / "scripts" / "ci" / n, ci / n)
        self.git("init", "-q", "-b", "main")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "init")
        self.git("checkout", "-q", "-b", "f")
        en = self.root / "common-core/src/main/resources/i18n/messages.properties"
        en.write_text("# c\nPAY_DECLINED=Your card was declined.\nCART_EMPTY=Cart is empty\n")
        self.git("commit", "-qam", "fix(i18n): wording")
        cwd = pathlib.Path.cwd()
        import os
        os.chdir(self.root)
        try:
            terms = sel.i18n_terms("main")
        finally:
            os.chdir(cwd)
        self.assertEqual(terms, ['"PAY_DECLINED"', "Your card was declined by the bank."])
        r = subprocess.run(
            ["python3", str(ci / "select_app_tests.py"), "main", "--out-dir", "out"], cwd=self.root, capture_output=True, text=True
        )
        self.assertEqual(r.returncode, 0, r.stderr)
        sel_txt = (self.root / "out" / "test-filter.txt").read_text()
        self.assertIn("DeclineIntegrationTest", sel_txt)  # 断言了旧文案
        self.assertNotIn("KeyIntegrationTest", sel_txt)


class RealRepoSmokeTest(unittest.TestCase):
    """真实仓库上能跑通：核心集的类都在、业务模块都推得出包前缀与 controller 路径。"""

    def test_core_exists(self):
        for c in sel.CORE:
            self.assertTrue((ROOT / sel.APP_TEST_ROOT / c).is_file(), c)

    def test_payment_selection(self):
        r = sel.select(ROOT, {"modules/payment"})
        self.assertIn("modules/trade", r["unit_modules"])
        self.assertNotIn("app", r["unit_modules"])
        self.assertFalse(r["app_all"])
        self.assertLess(r["heavy_selected"], r["heavy_total"])
        self.assertTrue(any("/api/admin/v1/payment" in n for n in r["notes"]["modules/payment"]))


if __name__ == "__main__":
    unittest.main()
