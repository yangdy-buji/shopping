#!/usr/bin/env bash
# 安装 / 卸载 dev 的 Stripe 沙盒事件转发（launchd 用户服务 com.yuanyuan.stripe-listen；docs/runbook/stripe-test-mode.md §1）。
#
#   deploy/launchd/install-stripe-listen.sh            # 安装并启动（需已 brew install stripe-cli，dev.secrets 已配沙盒 key）
#   deploy/launchd/install-stripe-listen.sh --remove   # 停止并卸载（切回 stripe-mock 时）
#   deploy/launchd/install-stripe-listen.sh --status   # 服务状态与最近日志
set -euo pipefail
LABEL=com.yuanyuan.stripe-listen
DIR="$(cd "$(dirname "$0")" && pwd)"
DST="$HOME/Library/LaunchAgents/$LABEL.plist"
BIN="$HOME/.local/share/yuanyuan/stripe-listen.sh"
LOG="$HOME/Library/Logs/stripe-listen.log"
DOMAIN="gui/$(id -u)"
case "${1:-install}" in
  --remove)
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    rm -f "$DST" "$BIN"
    echo "已卸载 $LABEL"
    ;;
  --status)
    launchctl print "$DOMAIN/$LABEL" 2>/dev/null | grep -E '^\s*(state|pid|last exit code)' || echo "$LABEL 未加载"
    tail -n 5 "$LOG" 2>/dev/null || true
    ;;
  install|"")
    command -v stripe >/dev/null || { echo "缺少 Stripe CLI：brew install stripe-cli" >&2; exit 1; }
    mkdir -p "$HOME/Library/LaunchAgents" "$HOME/Library/Logs" "$(dirname "$BIN")"
    install -m 700 "$DIR/stripe-listen.sh" "$BIN"
    # stripe listen 启动时会把 webhook 签名密钥打印到日志：日志只给本人读
    touch "$LOG" && chmod 600 "$LOG"
    sed -e "s|__HOME__|$HOME|g" "$DIR/$LABEL.plist" > "$DST.tmp" && mv "$DST.tmp" "$DST"
    # bootout 是异步的：重装时等旧实例退出再 bootstrap，否则报 “Bootstrap failed: 5”
    if launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null; then sleep 2; fi
    launchctl bootstrap "$DOMAIN" "$DST" || { sleep 3; launchctl bootstrap "$DOMAIN" "$DST"; }
    sleep 5
    if pgrep -f "stripe listen" >/dev/null; then
      echo "已安装并启动 ${LABEL}（日志 $LOG）"
    else
      echo "已安装 ${LABEL}，但 stripe listen 没有在运行：看 $LOG（dev.secrets 是否已配沙盒 key）" >&2
      tail -n 5 "$LOG" 2>/dev/null || true
      exit 1
    fi
    ;;
  *) echo "用法：$0 [--remove|--status]" >&2; exit 2 ;;
esac
