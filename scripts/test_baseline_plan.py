"""发布基线执行器的编排：T0 / T1 计划与 --only 补前置。"""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "baseline"))

import run  # noqa: E402
from bl_scenarios import REGISTRY, SCENARIOS  # noqa: E402


class BaselinePlanTest(unittest.TestCase):
    def test_tier1_runs_catalog_first_then_scripted_scenarios(self):
        steps = run.plan(None, "1")
        self.assertEqual(steps[0], "BL-G01")
        self.assertEqual(steps, run.T1_SCRIPTED_ORDER)
        self.assertEqual(steps[-1], "BL-F05")  # 半自动（等人工开争议）放最后
        for sid in steps:
            if not sid.startswith("@"):  # 编排步骤（如 @t1-delivered）不是场景
                self.assertIn(sid, REGISTRY)

    def test_scripted_t1_scenarios_are_registered_as_t1(self):
        tiers = {sid: (tier, mode) for sid, _, tier, mode in SCENARIOS}
        for sid in run.T1_SCRIPTED_ORDER[1:]:
            if sid.startswith("@"):
                continue
            expected = ("T1", "半") if sid == "BL-F05" else ("T1", "自")
            self.assertEqual(tiers[sid], expected, sid)

    def test_t1b_dependencies_come_first(self):
        self.assertEqual(run.plan(["BL-L07"], "1"), ["BL-G01", "BL-A03", "@t1-delivered", "BL-L07"])
        self.assertEqual(run.plan(["BL-N02"], "1"), ["BL-G01", "BL-A03", "BL-C03", "BL-N02"])

    def test_only_a_t1_scenario_adds_t0_prerequisites(self):
        self.assertEqual(run.plan(["BL-O05"], "0"), ["BL-G01", "BL-A03", "BL-O05"])

    def test_tier0_plan_is_unchanged(self):
        self.assertEqual(run.plan(None, "0"), list(run.T0_ORDER))


if __name__ == "__main__":
    unittest.main()
