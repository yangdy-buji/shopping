#!/usr/bin/env bash
# 触发 GitHub 的 deploy-staging 工作流，部署最近一次全量通过的提交（last-green）。开发机 launchd 每天 05:00（美东）运行
# （deploy/launchd/com.yuanyuan.staging-deploy.plist，platform-spi #946）。
# 为什么不用工作流自己的 schedule：GitHub 的定时常晚触发 5–12 小时，官网 B2B 约 3 分钟的中断就落在美国白天。
#
#   scripts/ci/trigger-staging-deploy.sh           # 触发；失败每 2 分钟重试，共 5 次，仍失败开 issue（标签 staging-deploy）
#   scripts/ci/trigger-staging-deploy.sh --check   # 只核对 gh 凭证能否触发，不部署
#
# 环境变量（测试用）：GH_REPO、STAGING_TRIGGER_GH（gh 命令）、STAGING_TRIGGER_WAIT（重试间隔秒数）。
set -euo pipefail
REPO=${GH_REPO:-yangdy-buji/shopping}
GH=${STAGING_TRIGGER_GH:-gh}
WAIT=${STAGING_TRIGGER_WAIT:-120}
WORKFLOW=repos/$REPO/actions/workflows/deploy-staging.yml
log() { echo "$(date -u +%FT%TZ) $*"; }

if [ "${1:-}" = --check ]; then
  # 用不存在的分支触发：有权限返回 422（分支不存在，不会产生运行），没权限返回 401 / 403 / 404
  out=$("$GH" api -X POST "$WORKFLOW/dispatches" -f ref=trigger-check-no-such-branch 2>&1) && { log "意外：核对请求被接受，请到 Actions 页面查看"; exit 1; }
  case "$out" in
    *"HTTP 422"*) log "gh 可以触发 deploy-staging（核对请求按预期被拒，没有部署）" ;;
    *) log "gh 不能触发 deploy-staging：$out"; exit 1 ;;
  esac
  exit 0
fi

start=$(date -u +%FT%TZ)
# 请求超时但 GitHub 已收到时不要再触发一次：重试前先看有没有本次开始后的手动运行
already_started() {
  local n
  n=$("$GH" api "$WORKFLOW/runs?event=workflow_dispatch&created=%3E%3D$start&per_page=1" --jq .total_count 2>/dev/null) && [ "${n:-0}" -gt 0 ]
}
for i in 1 2 3 4 5; do
  if [ "$i" -gt 1 ]; then
    sleep "$WAIT"
    if already_started; then log "上一次请求已生效，不再重复触发"; exit 0; fi
  fi
  if out=$("$GH" api -X POST "$WORKFLOW/dispatches" -f ref=main 2>&1); then
    log "已触发 deploy-staging（部署 last-green）：https://github.com/$REPO/actions/workflows/deploy-staging.yml"
    exit 0
  fi
  log "第 $i 次触发失败：$out"
done
"$GH" api -X POST "repos/$REPO/issues" -f title="staging 每日部署没有触发（$(date +%F)）" -f 'labels[]=staging-deploy' \
  -f body="开发机 05:00 触发 deploy-staging 失败 5 次，日志在开发机 ~/Library/Logs/shop-staging-deploy.log。补跑：scripts/ci/trigger-staging-deploy.sh" >/dev/null 2>&1 || log "issue 也没开成"
exit 1
