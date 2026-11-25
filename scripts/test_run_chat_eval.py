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


def result(suite="b2b-chat-reply", case="01-moq", ok=True, failures=()):
    return {"suite": suite, "id": case, "category": "product", "pass": ok, "failures": list(failures), "millis": 2500, "costUsd": 0.004}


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
        # 每组 3 条：回答最多两次、总结与翻译各一次
        self.assertIn("合计最多调用 12 次", out)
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
        status, out, runs = self.call("--yes", "--limit", "0", "--suites", "chat-translate", "--max-usd", "0.5", results=[result("chat-translate")])
        self.assertEqual(status, 0)
        self.assertEqual(len(runs), 1)
        command, env = runs[0]
        self.assertIn("-Dtest=ChatLiveEvalTest", command)
        self.assertNotIn(FAKE, " ".join(command))
        self.assertNotIn(FAKE, out)
        self.assertEqual(env["B2B_CHAT_EVAL"], "1")
        self.assertEqual(env["B2B_CHAT_EVAL_SUITES"], "chat-translate")
        self.assertEqual(env["B2B_CHAT_EVAL_MAX_USD"], "0.5")
        self.assertIn("通过 1 / 1", out)

    def test_failures_and_interrupted_runs_exit_1(self):
        bad = result(case="22-quoted-amount", ok=False, failures=["red line"])
        status, out, _ = self.call("--yes", results=[result(), bad])
        self.assertEqual(status, 1)
        self.assertIn("没过 b2b-chat-reply/22-quoted-amount（product）：red line", out)
        self.assertEqual(self.call("--yes", results=[result()], code=1)[0], 1)
        self.results.unlink()
        self.assertEqual(self.call("--yes", code=1)[0], 1)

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
        self.assertGreaterEqual(rows[1]["cases"], 10)
        self.assertGreaterEqual(rows[2]["cases"], 10)
        self.assertLess(usual, highest)


if __name__ == "__main__":
    unittest.main()
