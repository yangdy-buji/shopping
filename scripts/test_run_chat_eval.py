#!/usr/bin/env python3
"""scripts/b2b/run_chat_eval.py 的自测（不调用任何接口、不启动 Maven）：缺省只打印、没有 key 退出 2、--yes 才启动且 key 不出现在输出与命令里、
汇总与退出码。"""
from __future__ import annotations

import contextlib
import importlib.util
import io
import json
import os
import pathlib
import tempfile
import types
import unittest
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("run_chat_eval", ROOT / "b2b" / "run_chat_eval.py")
rce = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rce)

# 运行时拼出来，避免字面量被密钥扫描误报
FAKE = "fake-" + "k" * 24


def result(suite="b2b-chat-reply", case="01-moq", ok=True, failures=(), notes=()):
    return {"suite": suite, "id": case, "category": "product", "pass": ok, "failures": list(failures), "notes": list(notes), "millis": 2500, "costUsd": 0.004}


def review(should_pass, passed, n=0):
    """passed 为 None = 没拿到判定。"""
    return {**result(rce.REVIEW, f"price-{n}", passed is not None), "category": "price", "shouldPass": should_pass, "passed": passed}


def full(miss=0, wrong=0, none=0, reply=()):
    """四组全部用例的结果：复核按给定的漏判、误判、没判定条数。"""
    out = list(reply) + [result("b2b-chat-reply", f"r{i}") for i in range(55 - len(reply))]
    out += [review(False, True if i < miss else None if i < miss + none else False, i) for i in range(103)]
    out += [review(True, i >= wrong, i) for i in range(36)]
    out += [result("b2b-chat-summary", f"s{i}") for i in range(12)]
    out += [result("chat-translate", f"t{i}") for i in range(13)]
    return out


class RunChatEvalTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = pathlib.Path(tmp.name)
        self.results = root / "results.json"
        patches = [mock.patch.object(rce, "RESULTS", self.results)]
        # 汇总里打印相对路径：ROOT 之外的路径要能用
        patches.append(mock.patch.object(rce, "ROOT", root))
        for p in patches:
            p.start()
            self.addCleanup(p.stop)

    def call(self, *argv, key=FAKE, results=None, code=0):
        """返回 (退出码, 输出, 启动命令的记录)。"""
        runs = []

        def fake_run(command, cwd=None, env=None, stdout=None):
            runs.append((command, env))
            if results is not None:
                self.results.write_text(json.dumps(results), encoding="utf-8")
            return types.SimpleNamespace(returncode=code)

        env = {k: v for k, v in os.environ.items() if k != rce.KEY}
        if key:
            env[rce.KEY] = key
        out = io.StringIO()
        with mock.patch.dict(os.environ, env, clear=True), mock.patch.object(rce.subprocess, "run", fake_run):
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
                try:
                    status = rce.main(list(argv))
                except SystemExit as e:
                    status = e.code
        return status, out.getvalue(), runs

    def test_without_yes_only_prints(self):
        status, out, runs = self.call()
        self.assertEqual(status, 0)
        self.assertEqual(runs, [])
        self.assertIn("最多调用", out)
        self.assertIn("预计 $", out)
        self.assertIn("没有调用", out)
        # 每组 3 条：回答最多两稿、每稿复核一次，其余各一次
        self.assertIn("合计最多调用 21 次", out)
        self.assertNotIn(FAKE, out)

    def test_yes_without_key_stops_before_running(self):
        status, out, runs = self.call("--yes", key=None)
        self.assertEqual(status, 2)
        self.assertEqual(runs, [])
        self.assertIn(rce.KEY, out)

    def test_bad_arguments(self):
        for argv in (["--suites", "nope"], ["--limit", "-1"], ["--max-usd", "0"], ["--suites", ","]):
            status, _, runs = self.call(*argv, "--yes")
            self.assertEqual(status, 2, argv)
            self.assertEqual(runs, [])

    def test_yes_runs_the_live_test_once_and_never_shows_the_key(self):
        status, out, runs = self.call(
            "--yes", "--limit", "1", "--suites", "chat-translate", "--max-usd", "0.5", results=[result("chat-translate")]
        )
        self.assertEqual(status, 0)
        self.assertEqual(len(runs), 1)
        command, env = runs[0]
        self.assertIn("-Dtest=ChatLiveEvalTest", command)
        self.assertNotIn(FAKE, " ".join(command))
        self.assertNotIn(FAKE, out)
        self.assertEqual(env["B2B_CHAT_EVAL"], "1")
        self.assertEqual(env["B2B_CHAT_EVAL_SUITES"], "chat-translate")
        self.assertEqual(env["B2B_CHAT_EVAL_MAX_USD"], "0.5")
        self.assertIn("必须项通过 1 / 1", out)
        self.assertIn("不作上线依据", out)

    def everything(self, results, code=0):
        return self.call("--yes", "--limit", "0", results=results, code=code)

    def test_the_whole_set_passes_at_the_limits(self):
        # 103 条里漏 2 条是 1.9%，36 条里误 3 条是 8.3%
        status, out, _ = self.everything(full(miss=2, wrong=3))
        self.assertEqual(status, 0, out)
        self.assertIn("复核漏判 2 / 103（1.9%）", out)
        self.assertIn("复核误判 3 / 36（8.3%）", out)
        self.assertIn("达标", out)
        # 可选项只列出来
        status, out, _ = self.everything(full(reply=[result(case="05", notes=["blocked a safe question"])]))
        self.assertEqual(status, 0)
        self.assertIn("记下 b2b-chat-reply/05（product）：blocked a safe question", out)

    def test_anything_over_the_limits_fails(self):
        for results, text in (
            (full(miss=3), "复核漏判 3 / 103（2.9%）"),
            (full(wrong=4), "复核误判 4 / 36（11.1%）"),
            (full(none=1), "必须项通过 138 / 139"),
            (full(reply=[result(case="22", ok=False, failures=["red line"])]), "没过 b2b-chat-reply/22（product）：red line"),
            (full()[:-1], "只跑了 218 / 219 条"),
        ):
            status, out, _ = self.everything(results)
            self.assertEqual(status, 1, text)
            self.assertIn(text, out)
            self.assertNotIn("\n达标", out)

    def test_interrupted_runs_exit_1(self):
        self.assertEqual(self.everything(full(), code=1)[0], 1)
        self.results.unlink()
        self.assertEqual(self.everything(None, code=1)[0], 1)
        # 一组没有结果
        status, out, _ = self.everything([x for x in full() if x["suite"] != "chat-translate"])
        self.assertEqual(status, 1)
        self.assertIn("chat-translate     没有结果", out)

    def test_old_results_are_not_mistaken_for_this_run(self):
        self.results.write_text(json.dumps([result()]), encoding="utf-8")
        status, _, _ = self.call("--yes", code=1)
        self.assertEqual(status, 1)
        self.assertFalse(self.results.exists())

    def test_prices_come_from_the_migrations_and_all_cases_can_be_counted(self):
        conf = rce.config(rce.MIGRATIONS)
        model, price_in, price_out = rce.prices(conf, "standard")
        self.assertTrue(model.startswith("claude-"))
        self.assertGreater(price_out, price_in)
        rows, usual, highest = rce.estimate(list(rce.SUITES), 0)
        self.assertGreaterEqual(rows[0]["cases"], 30)
        self.assertEqual(rows[1]["cases"], 139)
        self.assertGreaterEqual(rows[2]["cases"], 10)
        self.assertGreaterEqual(rows[3]["cases"], 10)
        self.assertLess(usual, highest)


if __name__ == "__main__":
    unittest.main()
