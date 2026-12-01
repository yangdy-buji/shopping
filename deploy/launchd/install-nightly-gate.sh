#!/usr/bin/env bash
# 安装 / 卸载每晚全量门禁（launchd 用户服务 com.yuanyuan.nightly-gate；platform-spi #930，docs/runbook/local-gate.md）。
#
#   deploy/launchd/install-nightly-gate.sh            # 安装（每天 02:30 本机时间运行 scripts/ci/nightly-full.sh；主仓库缺省为本脚本所在仓库的主 worktree）
#   deploy/launchd/install-nightly-gate.sh --remove   # 停止并卸载
#   deploy/launchd/install-nightly-gate.sh --status   # 看服务状态、最近结果与 last-green
#   deploy/launchd/install-nightly-gate.sh --run-now  # 让 launchd 立即跑一次（等价于定时触发；手动补跑更常用 scripts/ci/nightly-full.sh --now）
#
# 前提：gh 已登录（gh auth status）、Colima 开机自启、本机时区 America/New_York（否则改 plist 的 Hour）。
set -euo pipefail
LABEL=com.yuanyuan.nightly-gate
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
    d=$HOME/.cache/shop-gate/nightly
    echo "last-green: $(cat "$d/last-green" 2>/dev/null || echo 无)"
    ls -t "$d"/*.md 2>/dev/null | head -n 5 ;;
  --run-now)
    launchctl kickstart "$DOMAIN/$LABEL" && echo "已触发 ${LABEL}（日志 ~/Library/Logs/shop-nightly-gate.log）" ;;
  install|"")
    [ -x "$REPO/scripts/ci/nightly-full.sh" ] || [ -f "$REPO/scripts/ci/nightly-full.sh" ] || { echo "$REPO 没有 scripts/ci/nightly-full.sh（先合并到 main 并在主仓库拉取）" >&2; exit 1; }
    gh auth status >/dev/null 2>&1 || echo "警告：gh 未登录，失败时开不了 issue" >&2
    mkdir -p "$HOME/Library/LaunchAgents" "$HOME/Library/Logs" "$HOME/.cache/shop-gate/nightly"
    sed -e "s|__HOME__|$HOME|g" -e "s|__REPO__|$REPO|g" "$SRC" > "$DST.tmp" && mv "$DST.tmp" "$DST"
    plutil -lint "$DST" >/dev/null
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    launchctl bootstrap "$DOMAIN" "$DST"
    echo "已安装 ${LABEL}：每天 02:30（本机时区 $(readlink /etc/localtime | sed 's|.*/zoneinfo/||')）在 $REPO 运行 scripts/ci/nightly-full.sh" ;;
  *) echo "用法：$0 [--remove|--status|--run-now]" >&2; exit 2 ;;
esac
