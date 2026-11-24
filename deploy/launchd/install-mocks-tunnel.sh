#!/usr/bin/env bash
# 安装 / 卸载 dev 模拟服务端口转发（launchd 用户服务 com.yuanyuan.shop-mocks-tunnel；platform-spi #920，docs/runbook/vs-server.md）。
#
#   deploy/launchd/install-mocks-tunnel.sh            # 安装并启动（ssh 别名缺省 vs-ts，可用 MOCKS_TUNNEL_SSH_HOST 改）
#   deploy/launchd/install-mocks-tunnel.sh --remove   # 停止并卸载（vs 宕机、改回本机模拟服务 MOCKS_HOST=local 前）
#   deploy/launchd/install-mocks-tunnel.sh --status   # 看服务状态与 12111–12119 的监听进程
#
# 本机若还有在跑的 shop-*-mock-1 容器（占着 127.0.0.1:121xx），转发会因 ExitOnForwardFailure 退出：先 docker stop 它们。
set -euo pipefail
LABEL=com.yuanyuan.shop-mocks-tunnel
SRC="$(cd "$(dirname "$0")" && pwd)/$LABEL.plist"
DST="$HOME/Library/LaunchAgents/$LABEL.plist"
DOMAIN="gui/$(id -u)"
case "${1:-install}" in
  --remove)
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    rm -f "$DST"
    echo "已卸载 $LABEL"
    ;;
  --status)
    launchctl print "$DOMAIN/$LABEL" 2>/dev/null | grep -E '^\s*(state|pid|last exit code)' || echo "$LABEL 未加载"
    lsof -nP -iTCP:12111-12119 -sTCP:LISTEN 2>/dev/null || true
    ;;
  install|"")
    host=${MOCKS_TUNNEL_SSH_HOST:-vs-ts}
    ssh -o BatchMode=yes -o ConnectTimeout=10 "$host" true || { echo "ssh $host 不可用（BatchMode）：先配好 ~/.ssh/config 与密钥" >&2; exit 1; }
    mkdir -p "$HOME/Library/LaunchAgents" "$HOME/Library/Logs"
    sed -e "s|__HOME__|$HOME|g" -e "s|__SSH_HOST__|$host|g" "$SRC" > "$DST.tmp" && mv "$DST.tmp" "$DST"
    launchctl bootout "$DOMAIN/$LABEL" 2>/dev/null || true
    launchctl bootstrap "$DOMAIN" "$DST"
    sleep 3
    if lsof -nP -iTCP:12113 -sTCP:LISTEN 2>/dev/null | grep -q '^ssh'; then
      echo "已安装并启动 ${LABEL}（127.0.0.1:12111–12119 → ${host}）"
    else
      echo "已安装 ${LABEL}，但 12113 的监听进程不是 ssh：看 ~/Library/Logs/shop-mocks-tunnel.log（本机 mock 容器是否还占着端口）" >&2
      exit 1
    fi
    ;;
  *) echo "用法：$0 [--remove|--status]" >&2; exit 2 ;;
esac
