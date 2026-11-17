#!/bin/sh
# 网关配置拼装（nginx 官方镜像启动时执行 /docker-entrypoint.d/*.sh；compose.yaml 把本文件挂成 40-shop-gateway.sh）。
# envsubst 不能分支与循环：可选 TLS、旧端口兼容开关、多个 realip 网段、ops 来源白名单在这里按环境变量生成，
# 再把 /etc/nginx/shop-templates 下的模板拼成 /etc/nginx/conf.d/default.conf（docs/runbook/domains.md）。
#
# 环境变量（compose.yaml gateway.environment；主机名与开关由 scripts/lib/deploy-common.sh derive_domains 推导）：
#   GATEWAY_LEGACY_PORTS  1（缺省）= 渲染旧端口方式 8000 / 8001；prod 为 0
#   GATEWAY_DOMAINS       1 = 渲染域名虚拟主机（需要全部 SHOP_HOST_*）
#   GATEWAY_TLS           1 = 域名虚拟主机监听 443 ssl、80 跳转（需要 /etc/nginx/tls/fullchain.pem 与 privkey.pem）
#   GATEWAY_REALIP_FROM   可信上游网段，逗号或空格分隔
#   GATEWAY_OPS_ALLOW     ops 主机允许的来源网段，逗号或空格分隔
#   GATEWAY_S3_BUCKET     对象存储桶（缺省 shop-media）
#   GATEWAY_OPEN_RATE     开放接口（/open/、/mcp、/skills/、/.well-known/agent-skills.json、/llms.txt）每 IP 速率，如 10r/s、600r/m（缺省 10r/s）
#   GATEWAY_OPEN_BURST    开放接口每 IP 突发（缺省 20，超出返回 429）
#   GATEWAY_GO_RATE / GATEWAY_GO_BURST   短链站点 go.{base} 的短码跳转每 IP 速率与突发（缺省 10r/s、20，超出 429；平台 SPI C1）
#   BUYER_WEB_PORT / ADMIN_WEB_PORT、SHOP_PUBLIC_PORT_SUFFIX
# 配置不合法时退出非 0（容器启动失败，部署冒烟会暴露），不生成半套配置。
set -eu

T=${GATEWAY_TEMPLATE_DIR:-/etc/nginx/shop-templates}
OUT=${GATEWAY_OUTPUT:-/etc/nginx/conf.d/default.conf}
ME=40-shop-gateway

fail() { echo "$ME: $*" >&2; exit 1; }

LEGACY=${GATEWAY_LEGACY_PORTS:-1}
DOMAINS=${GATEWAY_DOMAINS:-0}
TLS=${GATEWAY_TLS:-0}
export BUYER_WEB_PORT=${BUYER_WEB_PORT:-3000}
export ADMIN_WEB_PORT=${ADMIN_WEB_PORT:-8080}
export GATEWAY_S3_BUCKET=${GATEWAY_S3_BUCKET:-shop-media}
export SHOP_PUBLIC_PORT_SUFFIX=${SHOP_PUBLIC_PORT_SUFFIX:-}
GW_OPEN_RATE=${GATEWAY_OPEN_RATE:-10r/s}
GW_OPEN_BURST=${GATEWAY_OPEN_BURST:-20}
GW_GO_RATE=${GATEWAY_GO_RATE:-10r/s}
GW_GO_BURST=${GATEWAY_GO_BURST:-20}

case "$BUYER_WEB_PORT$ADMIN_WEB_PORT" in *[!0-9]*) fail "前端上游端口须为数字" ;; esac
case "$GATEWAY_S3_BUCKET" in *[!a-z0-9.-]*|"") fail "GATEWAY_S3_BUCKET 不合法：$GATEWAY_S3_BUCKET" ;; esac
case "$SHOP_PUBLIC_PORT_SUFFIX" in ""|:[0-9]*) ;; *) fail "SHOP_PUBLIC_PORT_SUFFIX 须为空或 :端口" ;; esac
case "$SHOP_PUBLIC_PORT_SUFFIX" in :*[!0-9]*) fail "SHOP_PUBLIC_PORT_SUFFIX 须为空或 :端口" ;; esac
# 开放接口限流参数（只允许 数字r/s 或 数字r/m 与非负整数，防止配置注入）
echo "$GW_OPEN_RATE" | grep -Eq '^[1-9][0-9]{0,5}r/[sm]$' || fail "GATEWAY_OPEN_RATE 须形如 10r/s 或 600r/m：$GW_OPEN_RATE"
case "$GW_OPEN_BURST" in ""|*[!0-9]*) fail "GATEWAY_OPEN_BURST 须为非负整数：$GW_OPEN_BURST" ;; esac
[ ${#GW_OPEN_BURST} -le 6 ] || fail "GATEWAY_OPEN_BURST 过大：$GW_OPEN_BURST"
export GW_OPEN_RATE GW_OPEN_LIMIT="limit_req zone=shop_open burst=$GW_OPEN_BURST nodelay;"
echo "$GW_GO_RATE" | grep -Eq '^[1-9][0-9]{0,5}r/[sm]$' || fail "GATEWAY_GO_RATE 须形如 10r/s 或 600r/m：$GW_GO_RATE"
case "$GW_GO_BURST" in ""|*[!0-9]*) fail "GATEWAY_GO_BURST 须为非负整数：$GW_GO_BURST" ;; esac
[ ${#GW_GO_BURST} -le 6 ] || fail "GATEWAY_GO_BURST 过大：$GW_GO_BURST"
export GW_GO_RATE GW_GO_LIMIT="limit_req zone=shop_go burst=$GW_GO_BURST nodelay;"
[ "$LEGACY" = 1 ] || [ "$DOMAINS" = 1 ] || fail "GATEWAY_LEGACY_PORTS 与 GATEWAY_DOMAINS 至少开启一个"

# 网段列表 → 每个一行指令（只允许 IPv4 / IPv6 地址与前缀长度字符，防止配置注入）
cidr_lines() { # cidr_lines 指令 列表
  directive=$1
  for c in $(echo "$2" | tr ',' ' '); do
    case "$c" in *[!0-9a-fA-F.:/]*) fail "网段不合法：$c" ;; esac
    printf '%s %s;\n' "$directive" "$c"
  done
}
GW_REALIP_LINES=$(cidr_lines set_real_ip_from "${GATEWAY_REALIP_FROM:-127.0.0.1}")
[ -n "$GW_REALIP_LINES" ] || GW_REALIP_LINES="set_real_ip_from 127.0.0.1;"
export GW_REALIP_LINES

render() { # render 模板文件：只替换列出的变量
  envsubst '${GW_REALIP_LINES} ${GW_OPEN_RATE} ${GW_OPEN_LIMIT} ${GW_GO_RATE} ${GW_GO_LIMIT} ${BUYER_WEB_PORT} ${ADMIN_WEB_PORT} ${GW_LISTEN} ${GW_DEFAULT_BODY} ${GW_OPS_ALLOW_LINES}
    ${GW_ALL_HOSTS} ${GATEWAY_S3_BUCKET} ${SHOP_PUBLIC_PORT_SUFFIX} ${SHOP_HOST_WWW} ${SHOP_HOST_APEX} ${SHOP_HOST_ADMIN}
    ${SHOP_HOST_OPEN} ${SHOP_HOST_HOOKS} ${SHOP_HOST_STATIC} ${SHOP_HOST_MEDIA} ${SHOP_HOST_OPS} ${SHOP_HOST_GO}' < "$T/$1"
}

if [ "$DOMAINS" = 1 ]; then
  hosts=""
  for v in SHOP_HOST_WWW SHOP_HOST_APEX SHOP_HOST_ADMIN SHOP_HOST_OPEN SHOP_HOST_HOOKS SHOP_HOST_STATIC SHOP_HOST_MEDIA SHOP_HOST_OPS SHOP_HOST_GO; do
    eval "h=\${$v:-}"
    [ -n "$h" ] || fail "域名方式缺少 $v（由 scripts/lib/deploy-common.sh derive_domains 推导）"
    case "$h" in *[!a-z0-9.-]*) fail "$v 不是合法的小写主机名：$h" ;; esac
    hosts="$hosts $h"
  done
  export GW_ALL_HOSTS="${hosts# }"
  # 各主机名必须互不相同（同名 server_name 只会命中第一个，路径隔离失效）
  dup=$(echo "$GW_ALL_HOSTS" | tr ' ' '\n' | sort | uniq -d)
  [ -z "$dup" ] || fail "主机名重复：$dup"
  ops_allow=$(cidr_lines allow "${GATEWAY_OPS_ALLOW:-127.0.0.1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16}")
  GW_OPS_ALLOW_LINES=$(printf '%s\n    deny all;' "$ops_allow" | sed '2,$s/^allow/    allow/')
  export GW_OPS_ALLOW_LINES
  if [ "$TLS" = 1 ]; then
    [ -s /etc/nginx/tls/fullchain.pem ] && [ -s /etc/nginx/tls/privkey.pem ] \
      || fail "GATEWAY_TLS=1 但证书目录（GATEWAY_TLS_DIR → /etc/nginx/tls）缺少 fullchain.pem / privkey.pem"
    export GW_LISTEN="443 ssl" GW_DEFAULT_BODY="ssl_reject_handshake on;"
  else
    export GW_LISTEN="80" GW_DEFAULT_BODY="return 444;"
  fi
fi

tmp=$(mktemp)
{
  render gateway.conf.template
  if [ "$LEGACY" = 1 ]; then render legacy.conf.template; fi
  if [ "$DOMAINS" = 1 ]; then
    render domains.conf.template
    if [ "$TLS" = 1 ]; then render domains-tls.conf.template; fi
  fi
} > "$tmp"
mv "$tmp" "$OUT"
chmod 644 "$OUT"
echo "$ME: 已生成 $OUT（旧端口方式 $LEGACY，域名方式 $DOMAINS，TLS $TLS，开放接口限流 $GW_OPEN_RATE burst $GW_OPEN_BURST，短链限流 $GW_GO_RATE burst $GW_GO_BURST）"
