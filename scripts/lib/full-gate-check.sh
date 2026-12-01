#!/usr/bin/env bash
# staging 部署前的全量门禁核对（分层门禁，用户 2026-11-30 批准；设计变更 platform-spi #930；docs/runbook/local-gate.md）。
# PR 合并前只跑相关测试，所以部署 staging 前要求要部署的提交已全量通过：等于 last-green 或是它的祖先，或记在 green.log 里。
#
#   bash scripts/lib/full-gate-check.sh <提交>        # 通过退出 0；不通过打印原因并退出 1
#
# 由 scripts/deploy-dev-local.sh（DEPLOY_ENV=staging，在转到 deploy-remote.sh 之前）与 scripts/deploy-remote.sh（staging deploy）调用；
# vs 上那一侧（SHOP_REMOTE_DEPLOY=1）不调用：结果文件只在开发机。dev 部署不核对。
# SHOP_SKIP_FULL_GATE_CHECK=1 显式跳过（记日志 ~/.cache/shop-gate/nightly/skip.log）。结果目录可用 SHOP_NIGHTLY_DIR 改。
set -uo pipefail
SHA_IN=${1:?用法：full-gate-check.sh <提交>}
DIR=${SHOP_NIGHTLY_DIR:-$HOME/.cache/shop-gate/nightly}
SHA=$(git rev-parse --verify -q "$SHA_IN^{commit}") || { echo "全量门禁核对：找不到提交 $SHA_IN" >&2; exit 1; }
SHORT=$(git rev-parse --short "$SHA")
if [ "${SHOP_SKIP_FULL_GATE_CHECK:-}" = 1 ]; then
  mkdir -p "$DIR"
  echo "$(date -u +%FT%TZ) $SHA user=$(id -un) cwd=$PWD" >> "$DIR/skip.log"
  echo "==> 全量门禁核对：SHOP_SKIP_FULL_GATE_CHECK=1，跳过（已记 $DIR/skip.log）" >&2
  exit 0
fi
LAST=$(cat "$DIR/last-green" 2>/dev/null)
if grep -q "^$SHA " "$DIR/green.log" 2>/dev/null; then
  echo "==> 全量门禁核对：$SHORT 已全量通过（green.log）" >&2; exit 0
fi
if [ -n "$LAST" ] && git cat-file -e "$LAST^{commit}" 2>/dev/null && git merge-base --is-ancestor "$SHA" "$LAST"; then
  echo "==> 全量门禁核对：$SHORT 是最近一次全量通过的 $(git rev-parse --short "$LAST") 或其祖先" >&2; exit 0
fi
{
  echo "全量门禁核对未通过：$SHORT 还没有跑过全量门禁（last-green：${LAST:-无}${LAST:+，$(git log -1 --format='%h %s' "$LAST" 2>/dev/null)}）。"
  echo "先跑全量：scripts/ci/nightly-full.sh --now$( [ "$SHA" = "$(git rev-parse -q --verify github/main 2>/dev/null)" ] || echo " --ref $SHORT" )"
  echo "（确需跳过时显式设置 SHOP_SKIP_FULL_GATE_CHECK=1，会记日志）"
} >&2
exit 1
