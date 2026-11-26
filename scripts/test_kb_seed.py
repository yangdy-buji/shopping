#!/usr/bin/env python3
"""scripts/b2b/kb_seed.py 的离线自测：数据文件校验、种子的新建 / 更新 / 跳过、发布的筛选与站点编码保护、列表。不连任何环境。"""
from __future__ import annotations

import copy
import importlib.util
import io
import json
import pathlib
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("kb_seed", ROOT / "b2b" / "kb_seed.py")
ks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ks)

SITE = ["site-note", "site-packaging", "site-terms", "site-flow", "faq-1", "faq-2"]


def art(code="kb-x", **kw):
    a = {"code": code, "category": "COMPANY", "sort": 1,
         "title": {"en": "T", "zh": "标题"}, "body": {"en": "a\nb", "zh": "甲\n乙"}}
    a.update(kw)
    return a


class FakeApi:
    def __init__(self, existing=None, fail_publish=()):
        self.items = {}
        self.calls = []
        self.fail_publish = set(fail_publish)
        self.seq = 100
        for a in existing or []:
            self._put(a, "DRAFT")

    def _put(self, a, status, published=False):
        self.seq += 1
        cur = self.items.get(a["code"])
        self.items[a["code"]] = {
            "id": cur["id"] if cur else str(self.seq), "code": a["code"], "category": a["category"],
            "sort": a["sort"], "enabled": True, "version": 0,
            "published": (cur or {}).get("published") if not published else {"title": a["title"]},
            "latest": {"status": status, "title": a["title"], "body": a["body"]}}

    def call(self, method, path, body=None):
        self.calls.append((method, path))
        if method == "GET":
            return 200, list(self.items.values())
        if method == "POST" and path.endswith("/publish"):
            aid = path.split("/")[-2]
            it = next(i for i in self.items.values() if i["id"] == aid)
            if it["code"] in self.fail_publish:
                return 422, {"code": "B2B_KB_NOT_PUBLISHABLE", "details": {"reasons": [{"text": "含违禁词"}]}}
            it["latest"]["status"] = "PUBLISHED"
            it["published"] = {"title": it["latest"]["title"]}
            return 200, it
        if method == "POST":
            self._put(body, "DRAFT")
            return 201, self.items[body["code"]]
        aid = path.split("/")[-1]
        code = next(i["code"] for i in self.items.values() if i["id"] == aid)
        self._put(body, "DRAFT")
        return 200, self.items[code]


def run(fn, *a):
    out = io.StringIO()
    return fn(*a, out), out.getvalue()


class Data(unittest.TestCase):
    def load(self, data):
        with tempfile.TemporaryDirectory() as d:
            p = pathlib.Path(d) / "a.json"
            p.write_text(json.dumps(data, ensure_ascii=False))
            return ks.load_articles(p)

    def test_shipped_file_is_valid(self):
        arts = ks.load_articles(ks.DEFAULT_DATA)
        self.assertGreaterEqual(len(arts), 6)
        self.assertLessEqual(len(arts), 10)
        for a in arts:
            for lang in ("en", "zh"):
                self.assertGreater(len(a["body"][lang]), 100, a["code"])
                self.assertLessEqual(len(a["body"][lang]), 2000, a["code"])

    def test_no_sourcing_or_unwritten_promises(self):
        import re
        bad = re.compile(r"supplier|factory|manufactur|alibaba|1688|sourc|certif|\bfree\b|in stock|guarantee|discount|供应商|工厂|货源|认证|免费|库存|保证|折扣", re.I)
        for a in ks.load_articles(ks.DEFAULT_DATA):
            for field in ("title", "body"):
                for lang in ("en", "zh"):
                    m = bad.search(a[field][lang])
                    self.assertIsNone(m, f"{a['code']}.{field}.{lang}: {m and m.group(0)}")

    def test_rejects_bad_data(self):
        for bad in (art("site-terms"), art("faq-1"), art("other"), art(category="NOPE"), art(category="FAQ"),
                    art(sort="1"), art(title={"en": "T", "zh": " "}), art(body={"en": "x" * 8001, "zh": "y"})):
            with self.assertRaises(ks.DataError, msg=bad["code"]):
                self.load([bad])
        with self.assertRaises(ks.DataError):
            self.load([art(), art()])
        with self.assertRaises(ks.DataError):
            self.load([])

    def test_site_codes(self):
        self.assertTrue(all(ks.is_site_code(c) for c in SITE + ["faq-5"]))
        self.assertFalse(any(ks.is_site_code(c) for c in ("kb-company", "faq-x", "faqs-1")))


class Seed(unittest.TestCase):
    def test_creates_then_skips_then_updates(self):
        api, arts = FakeApi(), [art("kb-a"), art("kb-b", sort=2)]
        rc, text = run(ks.cmd_seed, api, arts)
        self.assertEqual(rc, 0)
        self.assertIn("新建 2，更新 0，没变 0", text)
        rc, text = run(ks.cmd_seed, api, arts)
        self.assertIn("新建 0，更新 0，没变 2", text)
        self.assertEqual([c for c in api.calls if c[0] != "GET"][2:], [])
        changed = copy.deepcopy(arts)
        changed[0]["body"]["zh"] = "改了"
        rc, text = run(ks.cmd_seed, api, changed)
        self.assertIn("新建 0，更新 1，没变 1", text)
        self.assertEqual(api.items["kb-a"]["latest"]["body"]["zh"], "改了")
        self.assertTrue(any(m == "PUT" for m, _ in api.calls))

    def test_sort_change_updates(self):
        api = FakeApi([art("kb-a")])
        rc, text = run(ks.cmd_seed, api, [art("kb-a", sort=9)])
        self.assertIn("更新 1", text)

    def test_never_touches_site_articles(self):
        api = FakeApi([art(c) for c in SITE])
        run(ks.cmd_seed, api, [art("kb-a")])
        self.assertEqual([c for c in api.calls if c[0] != "GET"], [("POST", ks.KB)])


class Publish(unittest.TestCase):
    def setUp(self):
        self.api = FakeApi([art("kb-a"), art("kb-b"), art("site-terms"), art("faq-1")])

    def test_all_drafts_excludes_site(self):
        rc, text = run(ks.cmd_publish, self.api, [], True, False)
        self.assertEqual(rc, 0)
        self.assertIn("成功 2", text)
        self.assertEqual(self.api.items["site-terms"]["latest"]["status"], "DRAFT")
        self.assertEqual(self.api.items["kb-a"]["latest"]["status"], "PUBLISHED")

    def test_include_site(self):
        rc, text = run(ks.cmd_publish, self.api, [], True, True)
        self.assertIn("成功 4", text)

    def test_named_site_code_needs_flag(self):
        rc, text = run(ks.cmd_publish, self.api, ["site-terms"], False, False)
        self.assertEqual(rc, 2)
        self.assertEqual(self.api.items["site-terms"]["latest"]["status"], "DRAFT")
        rc, _ = run(ks.cmd_publish, self.api, ["site-terms"], False, True)
        self.assertEqual(rc, 0)

    def test_unknown_code_and_no_target(self):
        self.assertEqual(run(ks.cmd_publish, self.api, ["kb-zzz"], False, False)[0], 2)
        self.assertEqual(run(ks.cmd_publish, self.api, [], False, False)[0], 2)

    def test_republish_skips_and_failure_reported(self):
        run(ks.cmd_publish, self.api, ["kb-a"], False, False)
        rc, text = run(ks.cmd_publish, self.api, ["kb-a"], False, False)
        self.assertEqual(rc, 0)
        self.assertIn("跳过 1", text)
        api = FakeApi([art("kb-a")], fail_publish={"kb-a"})
        rc, text = run(ks.cmd_publish, api, [], True, False)
        self.assertEqual(rc, 1)
        self.assertIn("含违禁词", text)


class Listing(unittest.TestCase):
    def test_list(self):
        api = FakeApi([art("kb-a"), art("site-terms")])
        run(ks.cmd_publish, api, ["kb-a"], False, False)
        rc, text = run(ks.cmd_list, api)
        self.assertEqual(rc, 0)
        self.assertIn("共 2 篇，已发布 1，未发布或有新草稿 1", text)


class Main(unittest.TestCase):
    def test_main_with_fake_api_and_bad_data(self):
        out = io.StringIO()
        self.assertEqual(ks.main(["list"], env={}, out=out, api=FakeApi([art("kb-a")])), 0)
        out = io.StringIO()
        self.assertEqual(ks.main(["--data", "/nonexistent.json", "seed"], env={}, out=out, api=FakeApi()), 2)
        self.assertEqual(ks.main(["--admin", "https://admin.voyageseekllc.com", "list"], env={"DEMO_ADMIN_PASSWORD": "x"},
                                 out=io.StringIO()), 2)


if __name__ == "__main__":
    unittest.main()
