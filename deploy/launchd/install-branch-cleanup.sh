#!/usr/bin/env bash
# 安装 / 卸载每晚分支清理（launchd 用户服务 com.yuanyuan.branch-cleanup；docs/runbook/branch-cleanup.md）。
#
#   deploy/launchd/install-branch-cleanup.sh            # 安装或更新（复制本检出里的脚本，每天 00:00 本机时间运行）
#   deploy/launchd/install-branch-cleanup.sh --remove   # 停止并卸载
#   deploy/launchd/install-branch-cleanup.sh --status   # 看服务状态与最近一次结果
#   deploy/launchd/install-branch-cleanup.sh --run-now  # 让 launchd 立即跑一次
#
# 前提：gh 已登录（查不到 open PR 时整次不删）；主仓库缺省为本脚本所在仓库的主 worktree（SHOP_CLEANUP_REPO 可改）。
set -euo pipefail
LABEL=com.yuanyuan.branch-cleanup
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/$LABEL.plist"
SCRIPT="$HERE/../../scripts/ops/cleanup-merged-branches.sh"
DST="$HOME/Library/LaunchAgents/$LABEL.plist"
CACHE="$HOME/.cache/shop-branch-cleanup"
LOG="$HOME/Library/Logs/shop-branch-cleanup.log"
DOMAIN="gui/$(id -u)"
REPO=${SHOP_CLEANUP_REPO:-$(git -C "$HERE" worktree list --porcelain | sed -n '1s/^worktree //p')}
case "${1:-install}" in
  --remove)
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    rm -f "$DST"; echo "已卸载 $LABEL（日志 $LOG 保留）" ;;
  --status)
    launchctl print "$DOMAIN/$LABEL" 2>/dev/null | grep -E '^\s*(state|last exit code|runs)' || echo "$LABEL 未加载"
    grep -E '完成|跳过|失败|不删' "$LOG" 2>/dev/null | tail -n 20 ;;
  --run-now)
    launchctl kickstart "$DOMAIN/$LABEL" && echo "已触发 ${LABEL}（日志 $LOG）" ;;
  install|"")
    gh auth status >/dev/null 2>&1 || echo "警告：gh 未登录，清理会因查不到 open PR 而整次跳过" >&2
    mkdir -p "$HOME/Library/LaunchAgents" "$HOME/Library/Logs" "$CACHE"
    cp "$SCRIPT" "$CACHE/cleanup-merged-branches.sh"
    sed -e "s|__HOME__|$HOME|g" -e "s|__REPO__|$REPO|g" "$SRC" > "$DST.tmp" && mv "$DST.tmp" "$DST"
    plutil -lint "$DST" >/dev/null
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    launchctl bootstrap "$DOMAIN" "$DST"
    echo "已安装 ${LABEL}：每天 00:00（本机时区 $(readlink /etc/localtime | sed 's|.*/zoneinfo/||')）清理 $REPO 已合并的分支，日志 $LOG" ;;
  *) echo "用法：$0 [--remove|--status|--run-now]" >&2; exit 2 ;;
esac
