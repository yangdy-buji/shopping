#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""check-alert-rules.py 的自测与仓库门禁：规则结构、指标存在、PromQL 能解析。

用法：python3 -m unittest discover -s scripts -p 'test_*.py'
"""
from __future__ import annotations

import importlib.util
import os
import pathlib
import sys
import tempfile
import textwrap
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "check-alert-rules.py"
_spec = importlib.util.spec_from_file_location("check_alert_rules", SCRIPT)
car = importlib.util.module_from_spec(_spec)
sys.modules["check_alert_rules"] = car
_spec.loader.exec_module(car)


def rule_yaml(uid="r1", expr="sum(shop_x_total)", condition="B", expression="A", severity="P2", runbook="rb.md#one"):
    return textwrap.dedent(
        f"""\
        groups:
          - name: g
            rules:
              - uid: {uid}
                condition: {condition}
                data:
                  - refId: A
                    datasourceUid: prometheus
                    model:
                      refId: A
                      expr: '{expr}'
                  - refId: B
                    datasourceUid: __expr__
                    model:
                      refId: B
                      type: threshold
                      expression: {expression}
                for: 2m
                labels:
                  severity: {severity}
                annotations:
                  runbook_url: {runbook}
        """
    )


class ParseTest(unittest.TestCase):
    def test_extracts_fields_and_unescapes_quotes(self):
        rules = car.parse_rules(rule_yaml(expr="label_replace(a, ''x'', ''y'', '''', '''')"))
        self.assertEqual(rules[0].uid, "r1")
        self.assertEqual(rules[0].ref_ids, ["A", "B"])
        self.assertEqual(rules[0].threshold_refs, ["A"])
        self.assertEqual(rules[0].severity, "P2")
        self.assertEqual(rules[0].exprs[0][1], "label_replace(a, 'x', 'y', '', '')")

    def test_block_scalar_is_an_error_not_silently_skipped(self):
        text = rule_yaml().replace("expr: 'sum(shop_x_total)'", "expr: |")
        with self.assertRaises(ValueError):
            car.parse_rules(text)

    def test_unrecognised_expression_form_fails_the_count_check(self):
        text = rule_yaml().replace("expr: 'sum(shop_x_total)'", "query: 'sum(shop_x_total)'")
        with self.assertRaises(ValueError):
            car.parse_rules(text)


def loki_yaml(expr):
    return rule_yaml().replace("datasourceUid: prometheus", "datasourceUid: loki").replace(
        "expr: 'sum(shop_x_total)'", "expr: '" + expr.replace("'", "''") + "'"
    )


class LogqlTest(unittest.TestCase):
    """日志告警（变更 iteration-5 #768）：LogQL 单独计数，不进 PromQL / 指标检查，但要有服务选择器、行过滤与时间窗聚合。"""

    GOOD = 'sum(count_over_time({service="buyer-web"} |= "policy page fallback" [10m]))'

    def test_loki_expressions_are_parsed_separately_from_promql(self):
        rule = car.parse_rules(loki_yaml(self.GOOD))[0]
        self.assertEqual([], rule.exprs)
        self.assertEqual(self.GOOD, rule.logql[0][1])
        self.assertEqual([], car._check_logql(rule))
        self.assertEqual([], car.check_metrics([rule], set(), []))

    def test_unrecognised_loki_expression_form_fails_the_count_check(self):
        text = loki_yaml(self.GOOD).replace("expr: ", "query: ")
        with self.assertRaises(ValueError):
            car.parse_rules(text)

    def test_logql_without_selector_filter_or_aggregation_is_rejected(self):
        for expr, needle in (
            ('sum(count_over_time({job="x"} |= "boom" [10m]))', "选择器"),
            ('sum(count_over_time({service="buyer-web"} [10m]))', "行过滤"),
            ('{service="buyer-web"} |= "boom"', "聚合"),
        ):
            errors = car._check_logql(car.parse_rules(loki_yaml(expr))[0])
            self.assertTrue(any(needle in e for e in errors), (expr, errors))

    def test_repository_rules_include_the_policy_fallback_log_rule(self):
        rules = car.parse_rules(car.RULES.read_text(encoding="utf-8"))
        rule = next(r for r in rules if r.uid == "shop-policy-static-fallback")
        self.assertEqual([], car._check_logql(rule))
        self.assertIn('"policy page fallback"', rule.logql[0][1])


class StructureTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.dir.name)
        (self.root / "rb.md").write_text("# 标题\n\n## One\n\n## 全站不可用 / web 或 worker 全部不可用\n", encoding="utf-8")

    def tearDown(self):
        self.dir.cleanup()

    def errors(self, **kw):
        return car.check_structure(car.parse_rules(rule_yaml(**kw)), self.root)

    def test_valid_rule_passes(self):
        self.assertEqual(self.errors(), [])

    def test_slash_heading_anchor_matches_github_slug(self):
        self.assertEqual(self.errors(runbook="rb.md#全站不可用--web-或-worker-全部不可用"), [])

    def test_bad_condition_expression_severity_and_runbook(self):
        self.assertTrue(any("condition" in e for e in self.errors(condition="Z")))
        self.assertTrue(any("expression" in e for e in self.errors(expression="Z")))
        self.assertTrue(any("severity" in e for e in self.errors(severity="P9")))
        self.assertTrue(any("小节不存在" in e for e in self.errors(runbook="rb.md#nope")))
        self.assertTrue(any("文件不存在" in e for e in self.errors(runbook="missing.md#one")))

    def test_annotation_dollar_variables_are_rejected(self):
        text = rule_yaml().replace("runbook_url:", "summary: '任务 {{ $$labels.job }} 失败'\n                  runbook_url:")
        rules = car.parse_rules(text)
        self.assertEqual(1, len(rules[0].annotations))
        errors = car._check_annotations(rules[0])
        self.assertTrue(any("含 $" in e for e in errors), errors)

    def test_annotation_dot_variables_pass(self):
        text = rule_yaml().replace("runbook_url:", "summary: '任务 {{ .Labels.job }} 有 {{ .Values.A.Value }} 条'\n                  runbook_url:")
        self.assertEqual([], car._check_annotations(car.parse_rules(text)[0]))

    def test_duplicate_uid(self):
        text = rule_yaml() + "\n".join(rule_yaml().splitlines()[3:]) + "\n"
        errors = car.check_structure(car.parse_rules(text), self.root)
        self.assertTrue(any("重复" in e for e in errors))


class ThresholdTest(unittest.TestCase):
    COMPOSE = 'sed "s/__MAIL_DAILY_VOLUME_WARN__/$$warn/g"'

    def errors(self, params, compose=COMPOSE):
        return car.check_thresholds(f"conditions: [{{ evaluator: {{ type: gt, params: {params} }} }}]", compose)

    def test_numbers_and_registered_placeholder_pass(self):
        for params in ("[0]", "[0.2]", "[1, 5]", "[-3]", "[__MAIL_DAILY_VOLUME_WARN__]"):
            self.assertEqual([], self.errors(params), params)

    def test_env_variables_are_rejected_quoted_or_not(self):
        for params in ("[${MAIL_DAILY_VOLUME_WARN}]", "['${MAIL_DAILY_VOLUME_WARN}']"):
            self.assertTrue(any("${…}" in e for e in self.errors(params)), params)

    def test_strings_and_unknown_placeholders_are_rejected(self):
        self.assertTrue(any("不是数字" in e for e in self.errors("['80']")))
        self.assertTrue(any("没有登记" in e for e in self.errors("[__OTHER__]")))

    def test_placeholder_must_be_replaced_in_compose(self):
        self.assertTrue(any("没有替换" in e for e in self.errors("[__MAIL_DAILY_VOLUME_WARN__]", compose="")))


class MetricNamesTest(unittest.TestCase):
    def test_ignores_functions_labels_strings_and_ranges(self):
        expr = (
            'max by (check, job) (label_replace(report_a_open, "check", "amount-check", "", "") or '
            'rate(shop_b_total{outcome="x",uri=~"/a/{id}"}[5m])) and on() (sum(up) > 1.5e3)'
        )
        self.assertEqual(car.metric_names(expr), {"report_a_open", "shop_b_total", "up"})

    def test_micrometer_naming(self):
        self.assertEqual(car.prometheus_names("shop.orders.created", "counter"), {"shop_orders_created_total"})
        self.assertEqual(car.prometheus_names("shop_tax_fallback", "counter"), {"shop_tax_fallback_total"})
        self.assertEqual(car.prometheus_names("a.total", "counter"), {"a_total"})
        self.assertEqual(car.prometheus_names("report.amount-check.open", "gauge"), {"report_amount_check_open"})
        self.assertIn("shop_x_seconds_bucket", car.prometheus_names("shop.x", "timer"))
        self.assertIn("shop_y_count", car.prometheus_names("shop.y", "summary"))

    def test_scans_builders_registry_calls_and_constants(self):
        with tempfile.TemporaryDirectory() as d:
            src = pathlib.Path(d) / "m/src/main/java/a"
            src.mkdir(parents=True)
            (src / "A.java").write_text(
                textwrap.dedent(
                    """\
                    class A {
                      static final String NAME = "shop.const.metric";
                      void m() {
                        Counter.builder("shop.built")
                            .register(r);
                        Gauge.builder(NAME, this, A::v).register(r);
                        meters.counter("shop_called", "k", "v").increment();
                        registry.gauge("shop.g", 1);
                        Timer.builder("shop.t").register(r);
                      }
                    }
                    """
                ),
                encoding="utf-8",
            )
            found = car.registered_metrics(pathlib.Path(d))
        for name in (
            "shop_built_total",
            "shop_const_metric",
            "shop_called_total",
            "shop_g",
            "shop_t_seconds_count",
        ):
            self.assertIn(name, found)

    def test_reports_rules_and_dashboards_that_reference_unknown_metrics(self):
        rules = car.parse_rules(rule_yaml(expr="sum(shop_gone_total) + sum(shop_ok_total) + up"))
        errors = car.check_metrics(rules, {"shop_ok_total"}, [("d.json", "rate(shop_dash[$__rate_interval])")])
        self.assertEqual(
            errors,
            ["规则 r1: 指标 shop_gone_total 没有在代码中注册", "看板 d.json: 指标 shop_dash 没有在代码中注册"],
        )


class RepositoryGateTest(unittest.TestCase):
    """门禁：仓库里的规则与看板必须通过。"""

    @classmethod
    def setUpClass(cls):
        cls.rules = car.parse_rules(car.RULES.read_text(encoding="utf-8"))

    def test_structure(self):
        self.assertEqual(car.check_structure(self.rules, car.ROOT), [])

    def test_thresholds_are_numbers(self):
        text = car.RULES.read_text(encoding="utf-8")
        self.assertIn("params:", text)
        self.assertEqual(car.check_thresholds(text, car.COMPOSE.read_text(encoding="utf-8")), [])

    def test_every_referenced_metric_is_registered(self):
        errors = car.check_metrics(self.rules, car.registered_metrics(car.ROOT), car.dashboard_exprs(car.DASHBOARDS))
        self.assertEqual(errors, [])

    def test_promql_parses_with_promtool(self):
        if not car.promtool_available():
            if os.environ.get("CI"):
                self.fail("CI 上必须有 docker 才能跑 promtool")
            self.skipTest("没有 docker，跳过 promtool")
        self.assertEqual(car.check_promql(self.rules), [])

    def test_promtool_rejects_broken_promql(self):
        """防止校验形同虚设：promtool 真的读到了规则。"""
        if not car.promtool_available():
            self.skipTest("没有 docker，跳过 promtool")
        broken = car.parse_rules(rule_yaml(expr="sum(rate(shop_x_total[5m])"))
        errors = car.check_promql(broken)
        self.assertEqual(len(errors), 1)
        self.assertIn("promtool", errors[0])


if __name__ == "__main__":
    unittest.main()
