import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "ci"))
import shard_app_tests as s  # noqa: E402


class ShardAppTestsTest(unittest.TestCase):
    def test_every_class_in_exactly_one_shard(self):
        classes = s.test_classes()
        self.assertGreater(len(classes), 50)
        parts = s.shard(classes, s.load_timings(), 5)
        flat = [c for p in parts for c, _ in p]
        self.assertEqual(sorted(flat), classes)

    def test_cn_site_and_helpers_excluded(self):
        classes = s.test_classes()
        self.assertFalse([c for c in classes if c.startswith("com.yuanyuan.cnsite.")])
        self.assertTrue(all(c.rsplit(".", 1)[1].endswith(("Test", "Tests", "TestCase")) or c.rsplit(".", 1)[1].startswith("Test") for c in classes))

    def test_balanced_and_deterministic(self):
        timings = {"a.A": 100.0, "a.B": 60.0, "a.C": 50.0, "a.D": 10.0}
        parts = s.shard(sorted(timings), timings, 2)
        self.assertEqual(parts, s.shard(sorted(timings), timings, 2))
        totals = sorted(sum(t for _, t in p) for p in parts)
        self.assertEqual(totals, [110.0, 110.0])

    def test_unknown_class_uses_median(self):
        parts = s.shard(["x.New"], {"a.A": 4.0, "a.B": 6.0, "a.C": 8.0}, 1)
        self.assertEqual(parts, [[("x.New", 6.0)]])

    def test_discovery_by_surefire_names(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "com", "x"))
            for f in ("FooTest.java", "BarTests.java", "TestBaz.java", "Helper.java", "FooTestSupport.java"):
                open(os.path.join(d, "com", "x", f), "w").close()
            self.assertEqual(s.test_classes(d), ["com.x.BarTests", "com.x.FooTest", "com.x.TestBaz"])


if __name__ == "__main__":
    unittest.main()
