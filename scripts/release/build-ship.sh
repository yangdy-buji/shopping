#!/usr/bin/env bash
# 在构建机上构建生产镜像并传到生产主机（build → ship 两步合一，docs/runbook/prod-images.md 第 3、7 节；docs/runbook/automation.md）。
# 通常不直接调用：deploy-prod 工作流的 build-ship 作业经 scripts/release/build-ship-remote.sh 在 vs 上执行它。
#
#   REGISTRY=<ECR 地址> scripts/release/build-ship.sh --sha <40 位 sha>     # 推 ECR（正式机缺省）
#   scripts/release/build-ship.sh --sha <40 位 sha> <ssh 目标>              # SSH 直传（如 ubuntu@shop-prod）
#
# 与本机门禁、vs 上的 staging 部署共用门禁锁（scripts/lib/gate-lock-wait.sh）：同时构建会让 Colima VM OOM。
# ECR 或主机上已有同一标签的镜像时 ship-images.sh 自动跳过，构建靠 Docker 层缓存，重复执行只花几十秒。
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

if [ "${SHOP_GATE_LOCK_HELD:-}" != "1" ]; then
  exec bash scripts/lib/gate-lock-wait.sh scripts/release/build-ship.sh "$@"
fi
release_gate_lock() {
  local l=${SHOP_GATE_LOCK:-/tmp/shop-spi-gate.lock}
  [ "$(cat "$l/pid" 2>/dev/null)" = "$$" ] && rm -rf "$l"
  return 0
}
trap release_gate_lock EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

SHA=""
TARGET=""
while [ $# -gt 0 ]; do
  case "$1" in
    --sha) SHA=${2:-}; shift 2 ;;
    -h|--help) sed -n '2,9p' "$0"; exit 2 ;;
    -*) echo "未知参数：$1" >&2; exit 2 ;;
    *) TARGET=$1; shift ;;
  esac
done
[[ $SHA =~ ^[0-9a-f]{40}$ ]] || { echo "--sha 须为完整的 40 位提交 sha" >&2; exit 2; }
[ -n "${REGISTRY:-}" ] || [ -n "$TARGET" ] || { echo "要么设 REGISTRY（推 ECR），要么给 ssh 目标（SSH 直传）" >&2; exit 2; }

started=$SECONDS
scripts/build-prod-images.sh --sha "$SHA"
if [ -n "${REGISTRY:-}" ]; then
  scripts/ship-images.sh --sha "$SHA"
else
  scripts/ship-images.sh --sha "$SHA" "$TARGET"
fi
# vs 的构建缓存会一直长（memory：需定期压到 30 GB）：每次发布后顺手压一次，失败不影响发布
docker builder prune -f --keep-storage "${BUILD_CACHE_KEEP:-30GB}" >/dev/null 2>&1 || true
echo "==> 构建并传输 ${SHA:0:12} 完成（$((SECONDS - started)) 秒）"
