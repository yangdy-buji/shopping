"""预构建镜像部署（中国站境内部署推阿里云 ACR、部署机只拉不构建，docs/runbook/cn-image-registry.md）与境内源构建参数的测试：
- scripts/lib/deploy-common.sh derive_prebuilt_images：不设 SHOP_IMAGE_REGISTRY 时什么也不做（美国站与现有环境不变）；设了时镜像名指向仓库、标签固定 12 位；
- 各 Dockerfile 的境内源构建参数（BASE_IMAGE_PREFIX、NPM_REGISTRY、APT_MIRROR、MAVEN_MIRROR_URL、ALPINE_MIRROR）缺省为空，compose.yaml 都传了；
- deploy/compose.prebuilt.yaml 的基础镜像与 compose.yaml 同版本，且都在 scripts/cn/push-images-acr.sh 的推送清单里。
运行：python3 -m unittest scripts/test_deploy_prebuilt.py
"""

import os
import re
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LIB = ROOT / "scripts" / "lib" / "deploy-common.sh"
OUTPUTS = ["PREBUILT", "TAG", "SHOP_IMAGE_TAG", "SHOP_IMAGE", "BUYER_WEB_IMAGE", "ADMIN_WEB_IMAGE"]
REG = "registry.cn-hangzhou.aliyuncs.com/voyageseek"


def derive(**env):
    base_env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": os.environ.get("HOME", "/tmp")}
    base_env.update({k: v for k, v in env.items() if v is not None})
    script = (f'cd "{ROOT}"; . "{LIB}"; SHOP_IMAGE=shop-app:$TAG; derive_prebuilt_images; rc=$?; '
              + "".join(f'printf "%s=%s\\n" {k} "${{{k}-<unset>}}"; ' for k in OUTPUTS) + "exit $rc")
    p = subprocess.run(["bash", "-c", script], env=base_env, capture_output=True, text=True, check=False)
    return p.returncode, dict(line.split("=", 1) for line in p.stdout.splitlines() if "=" in line)


def head12():
    return subprocess.run(["git", "-C", str(ROOT), "rev-parse", "--short=12", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()


class DerivePrebuiltImagesTest(unittest.TestCase):
    def test_noop_without_registry(self):
        rc, v = derive(TAG="abc1234")
        self.assertEqual(rc, 0)
        self.assertEqual(v["PREBUILT"], "0")
        self.assertEqual(v["SHOP_IMAGE"], "shop-app:abc1234")
        self.assertEqual(v["BUYER_WEB_IMAGE"], "<unset>")

    def test_points_app_images_at_registry_with_12_char_tag(self):
        rc, v = derive(TAG="abc1234", SHOP_IMAGE_REGISTRY=REG, BUYER_WEB_SUFFIX="zh-cn")
        self.assertEqual(rc, 0)
        tag = head12()
        self.assertEqual(len(tag), 12)
        self.assertEqual(v["PREBUILT"], "1")
        self.assertEqual(v["SHOP_IMAGE_TAG"], tag)
        self.assertEqual(v["SHOP_IMAGE"], f"{REG}/shop-app:{tag}")
        self.assertEqual(v["BUYER_WEB_IMAGE"], f"{REG}/shop-buyer-web-zh-cn:{tag}")
        self.assertEqual(v["ADMIN_WEB_IMAGE"], f"{REG}/shop-admin-web:{tag}")

    def test_buyer_web_without_locale(self):
        _, v = derive(TAG="abc1234", SHOP_IMAGE_REGISTRY=REG)
        self.assertEqual(v["BUYER_WEB_IMAGE"], f"{REG}/shop-buyer-web:{head12()}")

    def test_refuses_dirty_worktree(self):
        rc, v = derive(TAG="abc1234-dirty", SHOP_IMAGE_REGISTRY=REG)
        self.assertEqual(rc, 2)
        self.assertEqual(v["SHOP_IMAGE"], "shop-app:abc1234-dirty")


DOCKERFILES = [ROOT / "app/Dockerfile", ROOT / "frontend/buyer-web/Dockerfile", ROOT / "frontend/admin-web/Dockerfile",
               *sorted((ROOT / "deploy/docker").glob("*-mock/Dockerfile"))]


class MirrorBuildArgsTest(unittest.TestCase):
    def test_base_images_take_optional_prefix(self):
        for f in DOCKERFILES:
            text = f.read_text(encoding="utf-8")
            froms = re.findall(r"^FROM (\S+)", text, re.M)
            self.assertTrue(froms, f)
            for image in froms:
                self.assertTrue(image.startswith("${BASE_IMAGE_PREFIX}"), f"{f}: {image}")
            self.assertRegex(text, r"(?m)^ARG BASE_IMAGE_PREFIX=$", f)
            # 要在 FROM 之前声明（全局 ARG），FROM 里才能用
            self.assertLess(text.index("ARG BASE_IMAGE_PREFIX="), re.search(r"(?m)^FROM ", text).start(), f)

    def test_mirror_args_default_empty(self):
        expect = {
            "app/Dockerfile": ["MAVEN_MIRROR_URL", "APT_MIRROR"],
            "frontend/buyer-web/Dockerfile": ["NPM_REGISTRY", "ALPINE_MIRROR"],
            "frontend/admin-web/Dockerfile": ["NPM_REGISTRY", "ALPINE_MIRROR"],
        }
        for rel, args in expect.items():
            text = (ROOT / rel).read_text(encoding="utf-8")
            for a in args:
                self.assertRegex(text, rf"(?m)^ARG {a}=$", f"{rel}: {a}")

    def test_npm_registry_only_when_set(self):
        for rel in ["frontend/buyer-web/Dockerfile", "frontend/admin-web/Dockerfile"]:
            text = (ROOT / rel).read_text(encoding="utf-8")
            self.assertIn('if [ -n "$NPM_REGISTRY" ]; then npm config set registry "$NPM_REGISTRY"; fi', text)

    def test_otel_agent_follows_maven_mirror(self):
        text = (ROOT / "app/Dockerfile").read_text(encoding="utf-8")
        self.assertIn('"${MAVEN_MIRROR_URL:-https://repo1.maven.org/maven2}"/io/opentelemetry', text)

    def test_compose_passes_build_args(self):
        text = (ROOT / "compose.yaml").read_text(encoding="utf-8")
        for a in ["MAVEN_MIRROR_URL", "APT_MIRROR", "NPM_REGISTRY", "ALPINE_MIRROR"]:
            self.assertIn(f"{a}: ${{{a}:-}}", text)
        # 每个自建镜像（应用 3 个 + 本仓库的模拟服务）都传 BASE_IMAGE_PREFIX
        built = len(re.findall(r"^\s+context: (?:\.|frontend|deploy/docker/\S+-mock)$", text, re.M))
        self.assertEqual(text.count("BASE_IMAGE_PREFIX: ${BASE_IMAGE_PREFIX:-}"), built)


class PrebuiltOverlayTest(unittest.TestCase):
    def overlay_images(self):
        return dict(re.findall(r"^  (\S+):\n    image: \$\{SHOP_IMAGE_REGISTRY:\?\}/(\S+)$",
                               (ROOT / "deploy/compose.prebuilt.yaml").read_text(encoding="utf-8"), re.M))

    def compose_images(self):
        return dict(re.findall(r"^  (\S+):\n(?:    (?!image:).*\n)*?    image: (\S+)$", (ROOT / "compose.yaml").read_text(encoding="utf-8"), re.M))

    def push_base_images(self):
        m = re.search(r"BASE_IMAGES=\(([^)]*)\)", (ROOT / "scripts/cn/push-images-acr.sh").read_text(encoding="utf-8"))
        return m.group(1).split()

    def test_base_images_match_compose_versions(self):
        self.assertEqual(len(self.overlay_images()), 11)
        compose = self.compose_images()
        for svc, image in self.overlay_images().items():
            if image.startswith("shop-"):
                continue
            self.assertIn(svc, compose)
            self.assertEqual(compose[svc].split("/")[-1], image, svc)

    def test_base_images_are_pushed(self):
        pushed = {i.split("/")[-1] for i in self.push_base_images()}
        for image in self.overlay_images().values():
            if not image.startswith("shop-"):
                self.assertIn(image, pushed)
        # 构建期基础镜像（各 Dockerfile 的 FROM）也在清单里
        for f in DOCKERFILES:
            for image in re.findall(r"^FROM \$\{BASE_IMAGE_PREFIX\}(\S+)", f.read_text(encoding="utf-8"), re.M):
                self.assertIn(image, pushed, f)

    def test_cn_mocks_use_commit_tag(self):
        for svc, image in self.overlay_images().items():
            if image.startswith("shop-"):
                self.assertEqual(image, f"shop-{svc}:${{SHOP_IMAGE_TAG:-unset}}")


if __name__ == "__main__":
    unittest.main()
