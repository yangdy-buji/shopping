#!/usr/bin/env bash
# 在本机起 B2B 站点（步 2 演示用）：构建站点（fixtures 快照）→ wrangler pages dev，经转发容器连 dev 后端。
#
#   run_local_site.sh start       起转发容器 + 构建 + wrangler（后台），等站点可访问（缺省）
#   run_local_site.sh stop        停 wrangler、删临时目录、停转发容器
#   run_local_site.sh fwd-start   只起转发容器（b2b_flows.py 断后端一步恢复时用）
#   run_local_site.sh fwd-stop    只停转发容器
#   run_local_site.sh status
#
# 环境变量：
#   SITE_DIR       站点仓库，缺省 ~/works/voyageseek-wt/step2
#   SITE_PORT      缺省 8788（后端的 B2B_ALLOWED_ORIGINS 要含 http://localhost:8788）
#   FWD_PORT       转发端口，缺省 18080（只绑 127.0.0.1）
#   SHOP_WEB       dev 后端容器，缺省 shop-web-1（只读 docker inspect，不动它）
#   SECRETS_FILE   缺省 ~/.config/yuanyuan/dev.secrets（读 B2B_EDGE_KEYS，取第一把；不打印）
#   STATE_DIR      缺省 ~/.cache/shop-b2b/local-site（pid、日志、临时项目目录）
set -euo pipefail

SITE_DIR="${SITE_DIR:-$HOME/works/voyageseek-wt/step2}"
SITE_PORT="${SITE_PORT:-8788}"
FWD_PORT="${FWD_PORT:-18080}"
SHOP_WEB="${SHOP_WEB:-shop-web-1}"
SECRETS_FILE="${SECRETS_FILE:-$HOME/.config/yuanyuan/dev.secrets}"
STATE_DIR="${STATE_DIR:-$HOME/.cache/shop-b2b/local-site}"
FWD_NAME="b2b-fwd"
HEAVY="$HOME/.cache/shop-b2b/heavy.sh"

fwd_running() { docker ps --format '{{.Names}}' | grep -qx "$FWD_NAME"; }

fwd_start() {
  if fwd_running; then echo "转发容器 $FWD_NAME 已在运行"; return 0; fi
  local net svc
  net="$(docker inspect "$SHOP_WEB" --format '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' | awk '{print $1}')"
  [ -n "$net" ] || { echo "查不到 $SHOP_WEB 的 compose 网络（dev 在跑吗？）" >&2; exit 1; }
  svc="$(docker inspect "$SHOP_WEB" --format '{{index .Config.Labels "com.docker.compose.service"}}')"
  svc="${svc:-web}"
  docker run -d --rm --name "$FWD_NAME" --network "$net" -p "127.0.0.1:${FWD_PORT}:18080" \
    alpine/socat "tcp-listen:18080,fork,reuseaddr" "tcp-connect:${svc}:8080" >/dev/null
  echo "转发容器 $FWD_NAME：127.0.0.1:${FWD_PORT} → ${svc}:8080（网络 $net）"
}

fwd_kill_tree() {
  local pid="$1" child
  for child in $(pgrep -P "$pid" 2>/dev/null || true); do kill_tree "$child"; done
  kill "$pid" 2>/dev/null || true
}

stop() {
  local pid p
  if [ -f "$STATE_DIR/wrangler.pid" ]; then
    pid="$(cat "$STATE_DIR/wrangler.pid")"
    if kill -0 "$pid" 2>/dev/null; then kill_tree "$pid"; fi
    rm -f "$STATE_DIR/wrangler.pid"
  fi
  # 只收自己启动的进程树；端口上还有别的进程就只提示，不杀（同机可能有别的会话）
  p="$(lsof -ti "tcp:${SITE_PORT}" -sTCP:LISTEN 2>/dev/null || true)"
  if [ -n "$p" ]; then echo "提示：端口 ${SITE_PORT} 上仍有进程 $p（不是本脚本记录的进程树，未处理）" >&2; fi
  rm -rf "$STATE_DIR/project"
  fwd_stop
  echo "已停止（.dev.vars 已删）"
}

status() {
  if fwd_running; then echo "转发容器：运行中"; else echo "转发容器：未运行"; fi
  if [ -f "$STATE_DIR/wrangler.pid" ] && kill -0 "$(cat "$STATE_DIR/wrangler.pid")" 2>/dev/null; then
    echo "wrangler：运行中（pid $(cat "$STATE_DIR/wrangler.pid")）"
  else
    echo "wrangler：未运行"
  fi
  if curl -fsS -o /dev/null "http://127.0.0.1:${SITE_PORT}/"; then echo "站点：http://localhost:${SITE_PORT} 可访问"; else echo "站点：不可访问"; fi
}

case "${1:-start}" in
  start) start ;;
  stop) stop ;;
  fwd-start) fwd_start ;;
  fwd-stop) fwd_stop ;;
  status) status ;;
  *) echo "用法：$0 [start|stop|fwd-start|fwd-stop|status]" >&2; exit 2 ;;
esac
