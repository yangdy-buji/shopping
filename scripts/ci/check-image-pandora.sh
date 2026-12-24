#!/usr/bin/env bash
# 门禁 images 一道（变更 b2b-#40）：构建上下文里暂存了 SAR（scripts/stage-pandora-sar.sh → deploy/pandora/mw.sar）时，后端镜像的
# /opt/pandora/mw.sar 是同样的解压目录（lib/、shared/、plugins/plugin-light-rpc/ 与 version.properties 一致）；镜像里不得有 .credentials
# （Nacos 凭证只在部署时挂进容器）。用法：scripts/ci/check-image-pandora.sh <镜像>
set -euo pipefail
cd "$(dirname "$0")/../.."
IMAGE=${1:?usage: check-image-pandora.sh <image>}
status=0
creds=$(docker run --rm --entrypoint sh "$IMAGE" -c 'ls -a /app/.credentials /opt/pandora/mw.sar/.credentials 2>/dev/null; true')
if [ -n "$creds" ]; then
  echo "check-image-pandora: 镜像里不得有 .credentials：${creds}" >&2
  status=1
fi
if [ -d deploy/pandora/mw.sar/lib ]; then
  layout=$(docker run --rm --entrypoint sh "$IMAGE" -c \
    'cd /opt/pandora/mw.sar && [ -d lib ] && [ -d shared ] && [ -f plugins/plugin-light-rpc/plugin.properties ] && cat version.properties')
  if [ "$layout" != "$(cat deploy/pandora/mw.sar/version.properties)" ]; then
    echo "check-image-pandora: /opt/pandora/mw.sar 不是暂存的 SAR（缺 lib/、shared/、plugins/plugin-light-rpc/ 或 version.properties 不同）" >&2
    status=1
  else
    # SAR 自带的 httpclient5 5.6.1 有 CVE-2026-71290，镜像里须已换成应用的版本（scripts/patch-pandora-sar.sh，platform-spi #947）
    client=$(docker run --rm --entrypoint sh "$IMAGE" -c 'cd /opt/pandora/mw.sar/shared && ls httpclient5-[0-9]*.jar 2>/dev/null; true')
    if [ -z "$client" ] || [ "$client" = httpclient5-5.6.1.jar ] || [ "$(echo "$client" | wc -l)" -ne 1 ]; then
      echo "check-image-pandora: SAR 的 httpclient5 应恰好一个且不是 5.6.1，实际：${client:-无}" >&2
      status=1
    fi
    echo "check-image-pandora: /opt/pandora/mw.sar 与暂存的 SAR 一致（$(echo "$layout" | sed -n 's/^build.time=//p')）"
  fi
else
  echo "check-image-pandora: 构建上下文没有暂存 SAR，跳过目录核对（经 xs 的 B2B 邮件在这个镜像里不可用）"
fi
exit $status
