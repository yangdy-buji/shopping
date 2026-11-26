#!/usr/bin/env bash
# 把本机解压好的 Pandora SAR 放进镜像构建上下文 deploy/pandora/mw.sar/（git 忽略），app/Dockerfile 再拷到镜像的 /opt/pandora/mw.sar（变更 b2b-#40）。
# 为什么不在 Dockerfile 里从 Maven 取：repo.yangdy.com 上没有 mw-pandora-sar 的 zip（404），本机 ~/.m2 里的 zip 是 2026-09 的旧构建
# （netty 4.2、jar 校验和全不同，没有验证过）；构建容器也拿不到本机 ~/.m2。本机（与 vs）的 ~/.pandora/mw.sar 是与 xs 同一次构建、已实测 RPC 的版本。
#
#   scripts/stage-pandora-sar.sh            # 来源缺省 ~/.pandora/mw.sar，可用 PANDORA_SAR_SOURCE 指定
#
# 来源不是解压后的 SAR（缺 lib/、shared/ 或 plugins/plugin-light-rpc/）时清空暂存目录并告警、退出 0：镜像里的 /opt/pandora/mw.sar 为空，
# 应用照常启动（PANDORA_ENABLED=true 时启动守卫关掉 Pandora），B2B 经 xs 的邮件记临时失败。PANDORA_SAR_REQUIRED=1 时改为失败退出。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
SRC=${PANDORA_SAR_SOURCE:-$HOME/.pandora/mw.sar}
DEST=deploy/pandora/mw.sar
rm -rf "$DEST"
mkdir -p "$DEST"
if [ ! -d "$SRC/lib" ] || [ ! -d "$SRC/shared" ] || [ ! -d "$SRC/plugins/plugin-light-rpc" ]; then
  echo "stage-pandora-sar: ${SRC} 不是解压后的 SAR 目录（lib/、shared/、plugins/plugin-light-rpc/），镜像里不带 SAR，经 xs 的 B2B 邮件不可用" >&2
  [ "${PANDORA_SAR_REQUIRED:-0}" = 1 ] && exit 1
  exit 0
fi
# 只拷 SAR 的内容，不跟随符号链接到目录外
cp -R "$SRC"/. "$DEST"/
echo "stage-pandora-sar: ${SRC} → ${DEST}（$(sed -n 's/^build.time=//p' "$DEST/version.properties" 2>/dev/null || echo 无 build.time)）"
