#!/usr/bin/env bash
# OWASP ZAP 基线扫描（非功能与安全基线 §10“外部测试：OWASP ZAP 自动扫描 + 人工复核”；迭代 4 切片 2）。
# 基线扫描只做爬取与被动规则（不发攻击载荷），用于本地临时启动的环境或 dev 的只读页面。
#
#   scripts/security/zap-baseline.sh http://host.docker.internal:8000        # dev 买家站（只读页面）
#   scripts/security/zap-baseline.sh http://host.docker.internal:18080 api   # 本地临时后端：按 OpenAPI 扫 buyer 分组
#
# 禁止对 staging 主动扫描：目标含 staging 或端口 9000 / 9001（staging 网关）时拒绝执行。
# 结果写到 target/security/zap/<名称>.{html,json,md}；告警整理到 docs/security/iteration-4-selfcheck.md。
# 镜像：owasp/zap2docker-* 已停止维护，使用官方的 ghcr.io/zaproxy/zaproxy:stable（可用 ZAP_IMAGE 覆盖为固定摘要）。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

TARGET=${1:?usage: zap-baseline.sh <url> [api]}
MODE=${2:-web}
ZAP_IMAGE=${ZAP_IMAGE:-ghcr.io/zaproxy/zaproxy:stable}
MINUTES=${ZAP_SPIDER_MINUTES:-2}

case "$TARGET" in
  *staging* | *:9000* | *:9001*)
    echo "refusing to scan staging target: $TARGET" >&2
    exit 2
    ;;
esac

OUT=target/security/zap
mkdir -p "$OUT"
chmod 777 "$OUT" # 容器内以 zap 用户写报告
name=$(echo "$TARGET" | sed -E 's#^https?://##; s#[^A-Za-z0-9]+#_#g')-$MODE

# -I：告警（WARN）不使返回码非 0，由人工复核；FAIL 级别（规则配置为 FAIL 的）仍返回非 0
if [ "$MODE" = "api" ]; then
  docker run --rm --add-host host.docker.internal:host-gateway -v "$(pwd)/$OUT":/zap/wrk:rw "$ZAP_IMAGE" \
    zap-api-scan.py -t "$TARGET/v3/api-docs/buyer" -f openapi -S \
    -r "$name.html" -J "$name.json" -w "$name.md" -I
else
  docker run --rm --add-host host.docker.internal:host-gateway -v "$(pwd)/$OUT":/zap/wrk:rw "$ZAP_IMAGE" \
    zap-baseline.py -t "$TARGET" -m "$MINUTES" \
    -r "$name.html" -J "$name.json" -w "$name.md" -I
fi
echo "report: $OUT/$name.html"
