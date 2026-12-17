"""scripts/ship-images.sh（生产镜像经 SSH 直传，docs/runbook/prod-images.md）的测试。
用假的 docker / zstd / ssh（PATH 前置；镜像文件的内容充当它的各层哈希）：两端的“镜像库”各是一个目录，docker save/load 按镜像名读写文件，ssh 在本机执行远端命令
并把 FAKE_SIDE 切到 remote。检查：只传主机缺的或不同的镜像、传完核对、缺镜像 / 连不上 / 参数错误的退出码、彩排镜像名。
运行：python3 -m unittest scripts/test_ship_images.py
"""

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "ship-images.sh"

# 假 docker：镜像库目录 $FAKE_ROOT/$FAKE_SIDE/，每个镜像一个文件（文件名把 / : 换成 _），内容即镜像 id
FAKE_DOCKER = r"""#!/usr/bin/env bash
set -euo pipefail
store="$FAKE_ROOT/${FAKE_SIDE:-local}"; mkdir -p "$store"
fname() { echo "$1" | tr '/:' '__'; }
case "$1" in
  version) exit 0 ;;
  image)
    # docker image ls -q：列出镜像库里的镜像名；docker image inspect -f … IMG…：每个镜像一行，内容即它的各层哈希
    if [ "$2" = ls ]; then ls "$store"; exit 0; fi
    img=${@: -1}; f="$store/$(fname "$img")"
    [ -f "$f" ] && cat "$f" && exit 0; exit 1 ;;
  save)
    shift; for img in "$@"; do echo "$img $(cat "$store/$(fname "$img")")"; done ;;
  load)
    echo "$(date +%s) load" >> "$FAKE_ROOT/loads"
    while read -r img id; do echo "$id" > "$store/$(fname "$img")"; echo "$img" >> "$FAKE_ROOT/loaded"; done ;;
  pussh)
    # docker pussh IMG TARGET：直接写进远端镜像库
    [ "${2:-}" = "--help" ] && { [ "${FAKE_NO_PUSSH:-0}" = 1 ] && exit 1; exit 0; }
    echo "$2" >> "$FAKE_ROOT/pusshed"; mkdir -p "$FAKE_ROOT/remote"; cp "$store/$(fname "$2")" "$FAKE_ROOT/remote/$(fname "$2")" ;;
  *) echo "fake docker: $*" >&2; exit 9 ;;
esac
"""
FAKE_ZSTD = "#!/usr/bin/env bash\ncat\n"
# 假 ssh：跳过选项与目标，记录目标，在本机以 remote 身份执行命令
FAKE_SSH = r"""#!/usr/bin/env bash
args=()
while [ $# -gt 0 ]; do
  case "$1" in
    -o|-p) shift 2 ;;
    -*) shift ;;
    *) args+=("$1"); shift ;;
  esac
done
[ "${FAKE_SSH_FAIL:-0}" = 1 ] && exit 255
echo "${args[0]}" >> "$FAKE_ROOT/targets"
FAKE_SIDE=remote exec bash -c "${args[1]}"
"""


class ShipImagesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="ship-images-"))
        bindir = self.tmp / "bin"
        bindir.mkdir()
        for name, body in (("docker", FAKE_DOCKER), ("zstd", FAKE_ZSTD), ("ssh", FAKE_SSH)):
            f = bindir / name
            f.write_text(body)
            f.chmod(0o755)
        self.bindir = bindir
        self.sha = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
        self.tag = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "--short=12", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def put(self, side, img, image_id):
        d = self.tmp / side
        d.mkdir(exist_ok=True)
        (d / img.replace("/", "_").replace(":", "_")).write_text(image_id + "\n")

    def run_ship(self, *args, env_extra=None):
        env = {"PATH": f"{self.bindir}:{os.environ.get('PATH', '/usr/bin:/bin')}", "HOME": str(self.tmp),
               "FAKE_ROOT": str(self.tmp), "SHIP_MODE": "save", **(env_extra or {})}
        return subprocess.run([str(SCRIPT), *args], cwd=ROOT, env=env, capture_output=True, text=True, check=False)

    def prod_images(self):
        return [f"shop-app:{self.tag}", f"shop-buyer-web-prod:{self.tag}", f"shop-admin-web:{self.tag}"]

    def loaded(self):
        f = self.tmp / "loaded"
        return f.read_text().split() if f.exists() else []

    def test_ships_all_three_and_verifies(self):
        for i, img in enumerate(self.prod_images()):
            self.put("local", img, f"sha256:{i}")
        p = self.run_ship("--sha", self.sha, "ubuntu@shop-prod")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(sorted(self.loaded()), sorted(self.prod_images()))
        self.assertEqual(p.stdout.count("[OK]"), 3)
        self.assertIn("NO_BUILD=1 scripts/deploy-prod.sh --sha " + self.sha, p.stdout)
        self.assertEqual(set((self.tmp / "targets").read_text().split()), {"ubuntu@shop-prod"})
        # 三个镜像一次 save / load
        self.assertEqual(len((self.tmp / "loads").read_text().splitlines()), 1)

    def test_skips_images_already_on_host(self):
        imgs = self.prod_images()
        for i, img in enumerate(imgs):
            self.put("local", img, f"sha256:{i}")
        self.put("remote", imgs[0], "sha256:0")      # 相同，跳过
        self.put("remote", imgs[1], "sha256:old")    # 不同，要传
        p = self.run_ship("--sha", self.sha, "ubuntu@shop-prod")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(sorted(self.loaded()), sorted(imgs[1:]))
        self.assertIn("[SKIP]", p.stdout)

    def test_nothing_to_send_makes_no_load(self):
        for i, img in enumerate(self.prod_images()):
            self.put("local", img, f"sha256:{i}")
            self.put("remote", img, f"sha256:{i}")
        p = self.run_ship("--sha", self.sha, "h")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertFalse((self.tmp / "loads").exists())

    def test_rehearsal_image_names(self):
        imgs = [f"shop-app:{self.tag}", f"shop-buyer-web-rehearsal:{self.tag}", f"shop-admin-web-rehearsal:{self.tag}"]
        for i, img in enumerate(imgs):
            self.put("local", img, f"sha256:{i}")
        p = self.run_ship("--sha", self.sha, "h", env_extra={"PROD_REHEARSAL": "1"})
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(sorted(self.loaded()), sorted(imgs))
        self.assertIn("PROD_REHEARSAL=1 NO_BUILD=1", p.stdout)

    def test_pussh_mode_pushes_only_missing_images(self):
        imgs = self.prod_images()
        for i, img in enumerate(imgs):
            self.put("local", img, f"sha256:{i}")
        self.put("remote", imgs[0], "sha256:0")
        p = self.run_ship("--sha", self.sha, "h", env_extra={"SHIP_MODE": "pussh"})
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(sorted((self.tmp / "pusshed").read_text().split()), sorted(imgs[1:]))
        self.assertFalse((self.tmp / "loads").exists())
        self.assertEqual(p.stdout.count("[OK]"), 3)

    def test_save_mode_reports_bytes_sent(self):
        for i, img in enumerate(self.prod_images()):
            self.put("local", img, f"sha256:{i}")
        p = self.run_ship("--sha", self.sha, "h")
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertRegex(p.stdout, r"已传 \d+ MB（zstd 压缩后 [1-9]\d* 字节）")
        self.assertIn("耗时", p.stdout)

    def test_pussh_reports_missing_layers(self):
        imgs = self.prod_images()
        for i, img in enumerate(imgs):
            self.put("local", img, f"sha256:{i}")
        # 主机上没有这三个镜像，但旧版本镜像里已有 sha256:1 这一层
        self.put("remote", "shop-buyer-web-prod:old", "sha256:1")
        p = self.run_ship("--sha", self.sha, "h", env_extra={"SHIP_MODE": "pussh"})
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn("主机缺 2/3 层", p.stdout)

    def test_auto_mode_prefers_pussh(self):
        for i, img in enumerate(self.prod_images()):
            self.put("local", img, f"sha256:{i}")
        p = self.run_ship("--sha", self.sha, "h", env_extra={"SHIP_MODE": ""})
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(sorted((self.tmp / "pusshed").read_text().split()), sorted(self.prod_images()))
        self.assertFalse((self.tmp / "loads").exists())

    def test_auto_mode_falls_back_to_save_without_pussh(self):
        for i, img in enumerate(self.prod_images()):
            self.put("local", img, f"sha256:{i}")
        p = self.run_ship("--sha", self.sha, "h", env_extra={"SHIP_MODE": "", "FAKE_NO_PUSSH": "1"})
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertEqual(sorted(self.loaded()), sorted(self.prod_images()))
        self.assertIn("退回 save", p.stderr)

    def test_unknown_ship_mode(self):
        self.put("local", self.prod_images()[0], "sha256:0")
        self.assertEqual(self.run_ship("--sha", self.sha, "h", env_extra={"SHIP_MODE": "rsync"}).returncode, 2)

    def test_missing_local_image(self):
        self.put("local", self.prod_images()[0], "sha256:0")
        p = self.run_ship("--sha", self.sha, "h")
        self.assertEqual(p.returncode, 3, p.stdout + p.stderr)
        self.assertIn("build-prod-images.sh", p.stderr)

    def test_unreachable_host(self):
        for i, img in enumerate(self.prod_images()):
            self.put("local", img, f"sha256:{i}")
        p = self.run_ship("--sha", self.sha, "h", env_extra={"FAKE_SSH_FAIL": "1"})
        self.assertEqual(p.returncode, 1, p.stdout + p.stderr)
        self.assertIn("Tailscale", p.stderr)

    def test_argument_errors(self):
        self.assertEqual(self.run_ship("--sha", self.sha).returncode, 2)            # 缺目标
        self.assertEqual(self.run_ship("--sha", self.tag, "h").returncode, 2)       # 不是 40 位
        self.assertEqual(self.run_ship("--sha", "0" * 40, "h").returncode, 2)       # 仓库里没有
        self.assertEqual(self.run_ship("--sha", self.sha, "a", "b").returncode, 2)  # 两个目标


if __name__ == "__main__":
    unittest.main()
