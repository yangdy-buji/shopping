"""网关只在配置有变化时重建（cn-#100）：scripts/lib/deploy-common.sh gateway_config_hash 与 deploy-dev-local.sh 的用法。

运行：python3 -m unittest scripts/test_deploy_gateway_hash.py
"""

import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"
NGINX = ROOT / "deploy" / "docker" / "nginx"


def config_hash(directory):
    p = subprocess.run(
        ["bash", "-c", f'. "{LIB}"; gateway_config_hash "{directory}"'], cwd=ROOT, capture_output=True, text=True, check=True
    )
    return p.stdout.strip()


class GatewayConfigHashTest(unittest.TestCase):
    def test_same_content_same_hash_and_any_mounted_file_changes_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp) / "nginx"
            shutil.copytree(NGINX, copy)
            before = config_hash(NGINX)
            self.assertRegex(before, r"^[0-9a-f]{40}$")
            self.assertEqual(config_hash(copy), before)
            for name in ["proxy.inc", "render-gateway.sh", "templates/legacy.conf.template"]:
                f = copy / name
                original = f.read_bytes()
                f.write_bytes(original + b"\n# changed\n")
                self.assertNotEqual(config_hash(copy), before, name)
                f.write_bytes(original)
            self.assertEqual(config_hash(copy), before)

    def test_deploy_script_lets_compose_decide_whether_to_recreate(self):
        script = (ROOT / "scripts" / "deploy-dev-local.sh").read_text()
        self.assertIn("GATEWAY_CONFIG_HASH=$(gateway_config_hash)", script)
        self.assertNotIn("--force-recreate gateway", script)
        self.assertIn("GATEWAY_CONFIG_HASH: ${GATEWAY_CONFIG_HASH:-}", (ROOT / "compose.yaml").read_text())


if __name__ == "__main__":
    unittest.main()
