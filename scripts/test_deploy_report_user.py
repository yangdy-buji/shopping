# -*- coding: utf-8 -*-
"""staging 报表只读账号（一期收尾切片 O，变更 iteration-4 #389）：只做静态与 shell 解析检查，不执行任何部署。

- staging.env 按 shell 读取后 REPORT_DB_URL 完整（含 & 的 JDBC 参数，必须加引号）、REPORT_DB_USERNAME = shop_report；dev.env 不设（复用主数据源）
- ensure_report_user 只在 deploy-common.sh 定义一次，prod 与 dev/staging 部署脚本都按容器名调用；dev/staging 只在设置了 REPORT_DB_USERNAME 时生成密码与建账号
- 建账号的 SQL 只授 SELECT，密码经 stdin 传入（不出现在 docker exec 参数里）
- compose.yaml 后端把 REPORT_DB_* 传进容器
"""
import os
import re
import subprocess
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read(rel):
    with open(os.path.join(ROOT, rel), encoding="utf-8") as f:
        return f.read()


def sourced(rel):
    """用 bash 读取 env 文件后的变量（与部署脚本 set -a; . file 相同）。"""
    out = subprocess.run(
        ["bash", "-c", 'set -a; . "$1"; printf "%s\\n%s" "${REPORT_DB_URL:-}" "${REPORT_DB_USERNAME:-}"', "_", os.path.join(ROOT, rel)],
        check=True,
        capture_output=True,
        text=True,
    )
    url, user = (out.stdout.split("\n") + ["", ""])[:2]
    return url, user


class ReportUserTest(unittest.TestCase):
    def test_staging_env_sets_the_read_only_account(self):
        url, user = sourced("deploy/env/staging.env")
        self.assertEqual(user, "shop_report")
        self.assertTrue(url.startswith("jdbc:mysql://mysql:3306/shop?"), url)
        self.assertIn("connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true", url)
        self.assertTrue(url.endswith("allowPublicKeyRetrieval=true"), url)

    def test_dev_env_reuses_the_main_datasource(self):
        url, user = sourced("deploy/env/dev.env")
        self.assertEqual(url, "")
        self.assertEqual(user, "")

    def test_one_shared_function_called_by_both_deploy_scripts(self):
        common = read("scripts/lib/deploy-common.sh")
        self.assertEqual(len(re.findall(r"^ensure_report_user\(\)", common, re.M)), 1)
        self.assertIn("GRANT SELECT ON shop.* TO 'shop_report'@'%';", common)
        self.assertNotRegex(common, r"GRANT (ALL|INSERT|UPDATE|DELETE)")
        # 密码只在 here-doc（stdin）里，不在 docker exec 的参数里
        exec_line = next(l for l in common.splitlines() if "docker exec" in l and "mysql" in l)
        self.assertNotIn("REPORT_DB_PASSWORD", exec_line)
        prod = read("scripts/deploy-prod.sh")
        self.assertNotRegex(prod, r"^ensure_report_user\(\)", "prod 不再自带一份")
        self.assertIn('ensure_report_user "${PROJECT}-mysql-1"', prod)
        dev = read("scripts/deploy-dev-local.sh")
        self.assertIn('ensure_report_user "${COMPOSE_PROJECT_NAME}-mysql-1"', dev)
        self.assertIn('ensure_secret REPORT_DB_PASSWORD', dev)
        # 只在设置了只读账号的环境执行，且在迁移之后（库已就绪）
        self.assertLess(dev.index("run --rm migrate"), dev.index('ensure_report_user "${COMPOSE_PROJECT_NAME}'))

    def test_compose_passes_report_settings_to_the_backend(self):
        compose = read("compose.yaml")
        for key in ("REPORT_DB_URL", "REPORT_DB_USERNAME", "REPORT_DB_PASSWORD"):
            self.assertIn("%s: ${%s:-}" % (key, key), compose)


if __name__ == "__main__":
    unittest.main()
