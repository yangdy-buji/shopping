#!/usr/bin/env bash
# 安装 / 卸载 Colima 登录后自启（launchd 用户服务 com.yuanyuan.colima；docs/runbook/local-gate.md）。
#
#   deploy/launchd/install-colima-autostart.sh            # 安装（并立即加载：Colima 已在运行则无影响）
#   deploy/launchd/install-colima-autostart.sh --remove   # 卸载（不停止正在运行的 Colima）
#   deploy/launchd/install-colima-autostart.sh --status   # 看服务状态与 colima status
#
# colima / limactl 按当前 PATH 查找（开发机在 ~/opt/bin、~/opt/lima/bin；Homebrew 装的在 /opt/homebrew/bin）。
# 用 `brew services start colima` 也可以，但开发机的 Colima 不是 Homebrew 装的。
set -euo pipefail
LABEL=com.yuanyuan.colima
SRC="$(cd "$(dirname "$0")" && pwd)/$LABEL.plist"
DST="$HOME/Library/LaunchAgents/$LABEL.plist"
DOMAIN="gui/$(id -u)"
case "${1:-install}" in
  --remove)
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    rm -f "$DST"; echo "已卸载 $LABEL（Colima 本身未停止）" ;;
  --status)
    launchctl print "$DOMAIN/$LABEL" 2>/dev/null | grep -E '^\s*(state|last exit code|runs)' || echo "$LABEL 未加载"
    colima status 2>&1 | head -n 1 ;;
  install|"")
    COLIMA=$(command -v colima) || { echo "找不到 colima（先把它加进 PATH）" >&2; exit 1; }
    LIMA=$(command -v limactl) || { echo "找不到 limactl（先把它加进 PATH）" >&2; exit 1; }
    mkdir -p "$HOME/Library/LaunchAgents" "$HOME/Library/Logs"
    sed -e "s|__HOME__|$HOME|g" -e "s|__COLIMA_DIR__|$(dirname "$COLIMA")|g" -e "s|__LIMA_DIR__|$(dirname "$LIMA")|g" "$SRC" > "$DST.tmp" && mv "$DST.tmp" "$DST"
    plutil -lint "$DST" >/dev/null
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    launchctl bootstrap "$DOMAIN" "$DST"
    echo "已安装 ${LABEL}：登录后自动 colima start（$COLIMA）；日志 ~/Library/Logs/colima-autostart.log" ;;
  *) echo "用法：$0 [--remove|--status]" >&2; exit 2 ;;
esac
