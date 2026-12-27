"""采集配置检查：日志与指标都要覆盖蓝绿发布的颜色项目（设计变更 iteration-5 #1062）。"""
import re
import unittest
from pathlib import Path

CONFIG = (Path(__file__).resolve().parent.parent / "deploy/docker/alloy/config.alloy").read_text(encoding="utf-8")


class ProjectScopeTest(unittest.TestCase):
    def test_project_regex_covers_colors_only(self):
        suffix = re.search(r'sys\.env\("SHOP_COMPOSE_PROJECT"\), "shop"\) \+ "([^"]+)"', CONFIG).group(1)
        pattern = re.compile("shop-prod" + suffix)
        for project in ("shop-prod", "shop-prod-blue", "shop-prod-green"):
            self.assertTrue(pattern.fullmatch(project), project)
        for project in ("shop", "shop-staging", "shop-prod-b2b", "shop-prod-blue-x"):
            self.assertFalse(pattern.fullmatch(project), project)

    def test_only_project_relabel_reads_raw_discovery(self):
        # 其余组件都从 discovery.relabel.project 取目标，否则会采到同机其他项目的容器
        self.assertEqual(1, CONFIG.count("discovery.docker.containers.targets"))
        self.assertEqual(2, CONFIG.count("discovery.relabel.project.output"))


if __name__ == "__main__":
    unittest.main()
