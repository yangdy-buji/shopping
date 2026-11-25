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
#   FWD_PORT       转发端口，缺省 18181（只绑 127.0.0.1）；起之前若宿主机该端口已有进程监听就报错退出（别的应用占了端口时，请求会打到它）
#   SHOP_WEB       dev 后端容器，缺省 shop-web-1（只读 docker inspect，不动它）
#   SECRETS_FILE   缺省 ~/.config/yuanyuan/dev.secrets（读 B2B_EDGE_KEYS，取第一把；不打印）
#   STATE_DIR      缺省 ~/.cache/shop-b2b/local-site（pid、日志、临时项目目录）
set -euo pipefail

SITE_DIR="${SITE_DIR:-$HOME/works/voyageseek-wt/step2}"
SITE_PORT="${SITE_PORT:-8788}"
FWD_PORT="${FWD_PORT:-18181}"
SHOP_WEB="${SHOP_WEB:-shop-web-1}"
SECRETS_FILE="${SECRETS_FILE:-$HOME/.config/yuanyuan/dev.secrets}"
STATE_DIR="${STATE_DIR:-$HOME/.cache/shop-b2b/local-site}"
FWD_NAME="b2b-fwd"
HEAVY="$HOME/.cache/shop-b2b/heavy.sh"

fwd_running() { docker ps --format '{{.Names}}' | grep -qx "$FWD_NAME"; }

fwd_start() {
  if fwd_running; then echo "转发容器 $FWD_NAME 已在运行"; return 0; fi
  local net svc holder
  holder="$(lsof -nP -iTCP:"${FWD_PORT}" -sTCP:LISTEN -t 2>/dev/null | head -n1 || true)"
  if [ -n "$holder" ]; then
    echo "宿主机端口 ${FWD_PORT} 已有进程 ${holder} 在监听（不是本脚本的转发容器）：换一个 FWD_PORT 再试" >&2; exit 1
  fi
  net="$(docker inspect "$SHOP_WEB" --format '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' | awk '{print $1}')"
  [ -n "$net" ] || { echo "查不到 $SHOP_WEB 的 compose 网络（dev 在跑吗？）" >&2; exit 1; }
  svc="$(docker inspect "$SHOP_WEB" --format '{{index .Config.Labels "com.docker.compose.service"}}')"
  svc="${svc:-web}"
  docker run -d --rm --name "$FWD_NAME" --network "$net" -p "127.0.0.1:${FWD_PORT}:18080" \
    alpine/socat "tcp-listen:18080,fork,reuseaddr" "tcp-connect:${svc}:8080" >/dev/null
  echo "转发容器 ${FWD_NAME}：127.0.0.1:${FWD_PORT} → ${svc}:8080（网络 ${net}）"
}

fwd_stop() { if docker stop "$FWD_NAME" >/dev/null 2>&1; then echo "转发容器已停"; else echo "没有转发容器"; fi; }

wrangler_version() {
  sed -n 's/.*wrangler@\([0-9][0-9.]*\).*/\1/p' "$SITE_DIR/package.json" | head -n1
}

edge_key() {
  [ -f "$SECRETS_FILE" ] || { echo "缺少 $SECRETS_FILE" >&2; exit 1; }
  # 取 B2B_EDGE_KEYS（逗号分隔，至多两把）的第一把；不 echo 到终端
  sed -n 's/^B2B_EDGE_KEYS=//p' "$SECRETS_FILE" | head -n1 | tr -d "'\"" | cut -d, -f1 | tr -d '[:space:]'
}

start() {
  [ -d "$SITE_DIR" ] || { echo "站点仓库不存在：${SITE_DIR}（SITE_DIR 可改）" >&2; exit 1; }
  local ver key proj
  ver="$(wrangler_version)"
  [ -n "$ver" ] || { echo "package.json 里找不到固定的 wrangler 版本" >&2; exit 1; }
  key="$(edge_key)"
  [ "${#key}" -ge 32 ] || { echo "B2B_EDGE_KEYS 缺失或不足 32 字符" >&2; exit 1; }
  mkdir -p "$STATE_DIR"
  chmod 700 "$STATE_DIR"
  if [ -f "$STATE_DIR/wrangler.pid" ] && kill -0 "$(cat "$STATE_DIR/wrangler.pid")" 2>/dev/null; then
    echo "wrangler 已在运行（pid $(cat "$STATE_DIR/wrangler.pid")），先 stop" >&2; exit 1
  fi

  fwd_start

  echo "构建站点（fixtures 快照）：$SITE_DIR"
  if ! ( cd "$SITE_DIR"
         if [ -x "$HEAVY" ]; then "$HEAVY" npm run build; else npm run build; fi ) > "$STATE_DIR/build.log" 2>&1; then
    tail -n 30 "$STATE_DIR/build.log" >&2
    echo "构建失败，日志 $STATE_DIR/build.log" >&2
    exit 1
  fi
  [ -f "$SITE_DIR/dist/build-info.json" ] || { echo "dist 没有 build-info.json" >&2; exit 1; }

  # 临时项目目录：.dev.vars 只在这里（权限 600，不进仓库）；functions 与 dist 指回站点仓库
  proj="$STATE_DIR/project"
  rm -rf "$proj"; mkdir -p "$proj"
  ln -s "$SITE_DIR/functions" "$proj/functions"
  ln -s "$SITE_DIR/dist" "$proj/dist"
  ( umask 077
    printf 'API_ORIGIN=%s\nEDGE_KEY=%s\n' "http://127.0.0.1:${FWD_PORT}" "$key" > "$proj/.dev.vars" )
  key=""

  echo "wrangler@$ver pages dev dist --port $SITE_PORT"
  ( cd "$proj"
    nohup npx --yes "wrangler@$ver" pages dev dist --port "$SITE_PORT" --ip 127.0.0.1 \
      --compatibility-date=2026-11-01 > "$STATE_DIR/wrangler.log" 2>&1 &
    echo $! > "$STATE_DIR/wrangler.pid" )

  for _ in $(seq 1 90); do
    if curl -fsS -o /dev/null "http://127.0.0.1:${SITE_PORT}/"; then
      echo "站点就绪：http://localhost:${SITE_PORT}（日志 $STATE_DIR/wrangler.log）"
      return 0
    fi
    sleep 1
  done
  tail -n 30 "$STATE_DIR/wrangler.log" >&2
  echo "90 秒内站点没起来" >&2
  exit 1
}

kill_tree() {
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
  if [ -n "$p" ]; then echo "提示：端口 ${SITE_PORT} 上仍有进程 ${p}（不是本脚本记录的进程树，未处理）" >&2; fi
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
