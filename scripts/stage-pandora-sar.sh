#!/usr/bin/env bash
# 把本机解压好的 Pandora SAR 放进镜像构建上下文 deploy/pandora/mw.sar/（git 忽略），app/Dockerfile 再拷到镜像的 /opt/pandora/mw.sar（变更 b2b-#40）。
# 为什么不在 Dockerfile 里从 Maven 取：repo.yangdy.com 上没有 mw-pandora-sar 的 zip（404），本机 ~/.m2 里的 zip 是 2026-09 的旧构建
# （netty 4.2、jar 校验和全不同，没有验证过）；构建容器也拿不到本机 ~/.m2。本机（与 vs）的 ~/.pandora/mw.sar 由 atlas-mw 构建
# （2026-11-26 起是分支 fix/sar-dependency-cves 8294439：netty 4.1.137、jackson 2.21.7、guava 33.7.2、httpcore5 5.4.3，已实测 RPC）。
#
#   scripts/stage-pandora-sar.sh            # 来源缺省 ~/.pandora/mw.sar，可用 PANDORA_SAR_SOURCE 指定
#
# 校验（评审 M6）：来源目录的文件清单与 sha256 必须与入库的 deploy/pandora/manifest.sha256 完全一致（多一个、少一个、内容不同都失败）。
# 换 SAR 版本时重新生成清单并在评审里说明：
#   (cd ~/.pandora/mw.sar && find . -type f | LC_ALL=C sort | while read -r f; do shasum -a 256 "$f"; done) > deploy/pandora/manifest.sha256
#
# 来源不是解压后的 SAR（缺 lib/、shared/ 或 plugins/plugin-light-rpc/）时：缺省清空暂存目录、告警并退出 0（镜像里 /opt/pandora/mw.sar 为空，
# 应用照常启动）；PANDORA_SAR_REQUIRED=1（选了 B2B_MAIL_CONNECTION=xs-b2b 时部署脚本设置）时失败退出。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
SRC=${PANDORA_SAR_SOURCE:-$HOME/.pandora/mw.sar}
# PANDORA_SAR_DEST / PANDORA_SAR_MANIFEST 只给测试用
DEST=${PANDORA_SAR_DEST:-deploy/pandora/mw.sar}
MANIFEST=${PANDORA_SAR_MANIFEST:-deploy/pandora/manifest.sha256}

sha256() {
  if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$@"; else sha256sum "$@"; fi
}

rm -rf "$DEST"
mkdir -p "$DEST"
if [ ! -d "$SRC/lib" ] || [ ! -d "$SRC/shared" ] || [ ! -d "$SRC/plugins/plugin-light-rpc" ]; then
  echo "stage-pandora-sar: ${SRC} 不是解压后的 SAR 目录（lib/、shared/、plugins/plugin-light-rpc/），镜像里不带 SAR，经 xs 的 B2B 邮件不可用" >&2
  [ "${PANDORA_SAR_REQUIRED:-0}" = 1 ] && exit 1
  exit 0
fi
actual=$(cd "$SRC" && find . -type f | LC_ALL=C sort | while read -r f; do sha256 "$f"; done)
if [ "$actual" != "$(cat "$MANIFEST")" ]; then
  echo "stage-pandora-sar: ${SRC} 与 ${MANIFEST} 不一致（文件或校验和不同）：" >&2
  diff <(echo "$actual") "$MANIFEST" | head -20 >&2 || true
  exit 1
fi
# 只拷 SAR 的内容，不跟随符号链接到目录外
cp -R "$SRC"/. "$DEST"/
echo "stage-pandora-sar: ${SRC} → ${DEST}（与清单一致，$(sed -n 's/^build.time=//p' "$DEST/version.properties" 2>/dev/null || echo 无 build.time)）"
