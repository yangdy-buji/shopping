"""发布基线执行器的编排：T0 / T1 计划与 --only 补前置。"""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "baseline"))

import run  # noqa: E402
from bl_scenarios import REGISTRY, SCENARIOS  # noqa: E402
from bl_scenarios_t1 import T1_SCRIPTED_ORDER  # noqa: E402


class BaselinePlanTest(unittest.TestCase):
    def test_tier1_runs_catalog_first_then_scripted_scenarios(self):
        steps = run.plan(None, "1")
        self.assertEqual(steps[0], "BL-G01")
        self.assertEqual(steps, T1_SCRIPTED_ORDER)
        for sid in steps:
            self.assertIn(sid, REGISTRY)

    def test_scripted_t1_scenarios_are_registered_as_t1_auto(self):
        tiers = {sid: (tier, mode) for sid, _, tier, mode in SCENARIOS}
        for sid in T1_SCRIPTED_ORDER[1:]:
            self.assertEqual(tiers[sid], ("T1", "自"), sid)

    def test_only_a_t1_scenario_adds_t0_prerequisites(self):
        self.assertEqual(run.plan(["BL-O05"], "0"), ["BL-G01", "BL-A03", "BL-O05"])

    def test_tier0_plan_is_unchanged(self):
        self.assertEqual(run.plan(None, "0"), list(run.T0_ORDER))


if __name__ == "__main__":
    unittest.main()
