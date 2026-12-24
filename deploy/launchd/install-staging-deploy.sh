#!/usr/bin/env bash
# 安装 / 卸载 staging 每日部署的触发（launchd 用户服务 com.yuanyuan.staging-deploy；platform-spi #946，docs/runbook/deployment-overview.md 4.2）。
#
#   deploy/launchd/install-staging-deploy.sh            # 安装（每天 05:00 本机时间运行 scripts/ci/trigger-staging-deploy.sh）
#   deploy/launchd/install-staging-deploy.sh --remove   # 停止并卸载（要恢复 GitHub 定时，把 schedule 加回 deploy-staging.yml）
#   deploy/launchd/install-staging-deploy.sh --status   # 看服务状态与最近日志
#
# 前提：gh 已登录、本机时区 America/New_York（否则改 plist 的 Hour）。
set -euo pipefail
LABEL=com.yuanyuan.staging-deploy
SRC="$(cd "$(dirname "$0")" && pwd)/$LABEL.plist"
DST="$HOME/Library/LaunchAgents/$LABEL.plist"
DOMAIN="gui/$(id -u)"
REPO=${SHOP_NIGHTLY_REPO:-$(git -C "$(dirname "$0")" worktree list --porcelain | sed -n '1s/^worktree //p')}
case "${1:-install}" in
  --remove)
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    rm -f "$DST"; echo "已卸载 $LABEL" ;;
  --status)
    launchctl print "$DOMAIN/$LABEL" 2>/dev/null | grep -E '^\s*(state|last exit code|runs)' || echo "$LABEL 未加载"
    tail -n 5 "$HOME/Library/Logs/shop-staging-deploy.log" 2>/dev/null || echo "还没有日志" ;;
  install|"")
    mkdir -p "$HOME/Library/LaunchAgents" "$HOME/Library/Logs"
    sed -e "s|__HOME__|$HOME|g" -e "s|__REPO__|$REPO|g" "$SRC" > "$DST.tmp" && mv "$DST.tmp" "$DST"
    plutil -lint "$DST" >/dev/null
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    launchctl bootstrap "$DOMAIN" "$DST"
    echo "已安装 ${LABEL}：每天 05:00（本机时区 $(readlink /etc/localtime | sed 's|.*/zoneinfo/||')）触发 deploy-staging" ;;
  *) echo "用法：$0 [--remove|--status]" >&2; exit 2 ;;
esac
