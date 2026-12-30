#!/bin/bash
# 安装面单打印助手（cn-#165）：在连着面单机的 Mac 上运行一次；再次运行即更新。卸载：install.sh --uninstall
# 用法：install.sh <站点地址> <打印机名> [纸张]    打印机名用 lpstat -p 查
set -euo pipefail

LABEL=com.yuanyuan.label-print-agent
PLIST=$HOME/Library/LaunchAgents/$LABEL.plist
APP="$HOME/Library/Application Support/yuanyuan-print-agent"
CONFIG=$HOME/.config/yuanyuan/print-agent.env
LOG=$HOME/Library/Logs/yuanyuan-print-agent.log

if [ "${1:-}" = --uninstall ]; then
  launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
  security delete-generic-password -s "$LABEL" >/dev/null 2>&1 || true
  rm -rf "$PLIST" "$CONFIG" "$APP"
  echo "已卸载。请在后台吊销这把 API Key。"
  exit 0
fi

[ $# -ge 2 ] || { sed -n '2,3p' "$0"; exit 2; }
URL=${1%/}
PRINTER=$2
MEDIA=${3:-Custom.76x130mm}
case $URL in https://* | http://*.ts.net* | http://localhost*) ;; *) echo "站点地址要用 https" >&2; exit 2 ;; esac
lpstat -p "$PRINTER" >/dev/null || { echo "没有这台打印机，可用的："; lpstat -p; exit 2; } >&2

mkdir -p "$APP" "$(dirname "$CONFIG")" "$(dirname "$PLIST")" "$(dirname "$LOG")"
install -m 700 "$(dirname "$0")/label-print-agent.sh" "$APP/label-print-agent.sh"
(umask 077; printf 'PRINT_BASE_URL=%q\nPRINT_PRINTER=%q\nPRINT_MEDIA=%q\n' "$URL" "$PRINTER" "$MEDIA" >"$CONFIG")

if ! security find-generic-password -s "$LABEL" >/dev/null 2>&1; then
  echo "在后台“发品协议 API Key”签发一把只勾 label:print 的 Key，粘贴到下面（不显示）。"
  security add-generic-password -a "$USER" -s "$LABEL" -T /usr/bin/security -w
fi

cat >"$PLIST" <<P
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$LABEL</string>
  <key>ProgramArguments</key><array><string>/bin/bash</string><string>$APP/label-print-agent.sh</string></array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>StandardOutPath</key><string>$LOG</string>
  <key>StandardErrorPath</key><string>$LOG</string>
</dict></plist>
P
launchctl bootout "gui/$(id -u)/$LABEL" 2>/dev/null || true
launchctl bootstrap "gui/$(id -u)" "$PLIST"
echo "已启动，登录后自动运行。日志：$LOG"
