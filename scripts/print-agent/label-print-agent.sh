#!/bin/bash
# 面单打印助手（cn-#165）：在连着面单机的 Mac 上常驻，每隔几秒领取一张新面单，交给系统打印队列，再回报结果。
# 配置在 ~/.config/yuanyuan/print-agent.env（install.sh 生成），API Key 在钥匙串，不写进文件、参数或日志。
# macOS 自带 bash 3.2，不用新语法。
set -u
umask 077

CONFIG=${PRINT_AGENT_CONFIG:-$HOME/.config/yuanyuan/print-agent.env}
[ -f "$CONFIG" ] && . "$CONFIG"
: "${PRINT_BASE_URL:?缺少 PRINT_BASE_URL}" "${PRINT_PRINTER:?缺少 PRINT_PRINTER}"
PRINT_MEDIA=${PRINT_MEDIA:-Custom.76x130mm}
PRINT_INTERVAL=${PRINT_INTERVAL:-10}
PRINT_WAIT=${PRINT_WAIT:-90}
KEYCHAIN_SERVICE=com.yuanyuan.label-print-agent
STATE=${PRINT_AGENT_STATE:-$HOME/Library/Application Support/yuanyuan-print-agent}
mkdir -p "$STATE/unreported"
TMP=$(mktemp -d "${TMPDIR:-/tmp}/label-print.XXXXXX")
trap 'rm -rf "$TMP"' EXIT
trap 'exit 0' INT TERM

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*"; }

notify() {
  log "$1"
  command -v osascript >/dev/null && osascript -e "display notification \"$1\" with title \"面单打印\" sound name \"Basso\"" >/dev/null 2>&1
}

api_key() {
  if [ -n "${PRINT_API_KEY:-}" ]; then printf '%s' "$PRINT_API_KEY"; else security find-generic-password -s "$KEYCHAIN_SERVICE" -w 2>/dev/null; fi
}

# call 方法 路径 输出文件 → 打印 HTTP 状态码（连不上为 000）。Key 从标准输入给 curl，不出现在进程参数里。
call() {
  printf 'header = "Authorization: Bearer %s"\n' "$KEY" |
    curl -K - -sS -o "$3" -w '%{http_code}' --connect-timeout 5 --max-time 60 -X "$1" "$PRINT_BASE_URL/open/print/v1$2" 2>/dev/null || true
}

# 已经打出来但没回报成功的先补报：不补报的话 5 分钟后会再打一张
report_pending() {
  local f no code
  for f in "$STATE/unreported"/*; do
    [ -e "$f" ] || continue
    no=$(basename "$f")
    code=$(call POST "/labels/$no/printed" /dev/null)
    case $code in 204 | 404) rm -f "$f" ;; *) return 1 ;; esac
  done
}

# 等打印队列把这个任务打完；超时（缺纸、关机、脱机）就撤掉任务，免得恢复后和重打的重复
wait_printed() {
  local job=$1 waited=0
  while lpstat -W not-completed -o "$PRINT_PRINTER" 2>/dev/null | awk '{print $1}' | grep -qx "$job"; do
    if [ "$waited" -ge "$PRINT_WAIT" ]; then
      cancel "$job" 2>/dev/null
      return 1
    fi
    sleep 2
    waited=$((waited + 2))
  done
}

print_one() {
  local code no pdf out job
  code=$(call POST /claim "$TMP/job.json")
  case $code in
    204) return 1 ;;
    200) ;;
    401 | 403) [ "$LAST" = "$code" ] || notify "打印助手的 API Key 无效或没有 label:print 权限"; LAST=$code; return 1 ;;
    *) [ "$LAST" = "$code" ] || log "领取失败：HTTP $code"; LAST=$code; return 1 ;;
  esac
  LAST=$code
  no=$(sed -n 's/.*"packageNo" *: *"\([A-Za-z0-9_-]*\)".*/\1/p' "$TMP/job.json")
  if [ -z "$no" ]; then log "领取结果看不懂"; return 1; fi
  pdf="$TMP/label.pdf"
  code=$(call GET "/labels/$no" "$pdf")
  if [ "$code" != 200 ] || [ "$(head -c 4 "$pdf")" != "%PDF" ]; then
    rm -f "$pdf"
    call POST "/labels/$no/failed" /dev/null >/dev/null
    log "取面单失败：$no HTTP $code"
    return 1
  fi
  out=$(LC_ALL=C lp -d "$PRINT_PRINTER" -o media="$PRINT_MEDIA" -t "$no" "$pdf" 2>&1)
  job=$(printf '%s' "$out" | sed -n 's/^request id is \([^ ]*\) .*/\1/p')
  rm -f "$pdf"
  if [ -z "$job" ] || ! wait_printed "$job"; then
    call POST "/labels/$no/failed" /dev/null >/dev/null
    notify "面单 $no 没打出来，请检查打印机（纸、电源、连接）"
    return 1
  fi
  : >"$STATE/unreported/$no"
  log "已打印：$no"
  report_pending
}

LAST=
log "启动：$PRINT_BASE_URL → $PRINT_PRINTER（$PRINT_MEDIA）"
while :; do
  KEY=$(api_key)
  if [ -z "$KEY" ]; then
    [ "$LAST" = nokey ] || notify "钥匙串里没有打印助手的 API Key，请重新安装"
    LAST=nokey
  elif report_pending; then
    # 有就接着打下一张；没有或失败就歇一会儿
    while print_one; do :; done
  fi
  [ -n "${PRINT_ONCE:-}" ] && exit 0
  sleep "$PRINT_INTERVAL"
done
