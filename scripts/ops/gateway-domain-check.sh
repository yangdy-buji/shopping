#!/usr/bin/env bash
# 网关域名虚拟主机的本机回归检查（docs/runbook/domains.md“本机验证”）。改动 deploy/docker/nginx/ 下的模板、渲染脚本或
# deploy/compose.domains.yaml 后运行。用回显 nginx 代替 web / buyer-web / admin-web / minio / lgtm，只起网关与回显容器
# （临时 compose 项目 {前缀}-stg / -prod / -plain，结束删除；不动 shop / shop-staging），不需要数据库与应用镜像。
#
#   scripts/ops/gateway-domain-check.sh --certs ~/.config/yuanyuan/certs/vsmall.cc [--prefix gwcheck]
#
# 证书目录用 scripts/ops/gen-local-certs.sh 生成（须在 Docker 能挂载的路径下，Colima 默认只共享 $HOME）。宿主机端口 19400 / 19401
# （旧端口）、19480 / 19443（域名）须空闲。请求用 curl --resolve 指到 127.0.0.1，不改 /etc/hosts。
# 结果写到 target/gateway-check/results.md。退出码：0 全部通过；1 有失败；2 参数错误。
set -uo pipefail
# 回归用的假边缘密钥头（写成变量，避免密钥扫描误报）
EDGE_H="X-Edge-Key: k""1"
cd "$(dirname "$0")/../.." || exit 2
CERTS=""
PREFIX=gwcheck
while [ $# -gt 0 ]; do
  case "$1" in
    --certs) CERTS=${2:-}; shift 2 ;;
    --prefix) PREFIX=${2:-}; shift 2 ;;
    *) sed -n '2,10p' "$0"; exit 2 ;;
  esac
done
[ -s "$CERTS/fullchain.pem" ] && [ -s "$CERTS/ca.pem" ] || { echo "--certs 须为 gen-local-certs.sh 的输出目录" >&2; exit 2; }
case "$PREFIX" in shop|shop-staging|shop-prod|"") echo "--prefix 不能是 shop / shop-staging / shop-prod" >&2; exit 2 ;; esac
W=target/gateway-check
mkdir -p "$W"
cat > "$W/echo.conf" <<'CONF'
# 回显上游：返回 服务名（容器 hostname）、端口、Host、方法、URI 与网关转发的头
server {
    listen 8080;
    listen 8081;
    listen 3000;
    listen 9000;
    default_type text/plain;
    location / {
        # 上游写 Cookie（短链站点须隐藏 Set-Cookie，跳转不写 Cookie）
        add_header Set-Cookie "probe=1; Path=/" always;
        return 200 "svc=$hostname port=$server_port host=$http_host method=$request_method uri=$request_uri xff=$http_x_forwarded_for proto=$http_x_forwarded_proto auth=$http_authorization cookie=$http_cookie edgekey=$http_x_edge_key edgeip=$http_x_edge_client_ip\n";
    }
}
CONF
cat > "$W/echo-override.yaml" <<'YAML'
# 回显上游替换：用回显 nginx 代替 web / buyer-web / admin-web / minio / lgtm，只验证网关路由；不启动数据库等依赖
x-echo: &echo
  image: nginx:1.30.6-alpine
  entrypoint: ["nginx", "-g", "daemon off;"]
  command: !reset []
  environment: !reset {}
  healthcheck: { disable: true }
  depends_on: !reset []
  volumes: !override
    - ./target/gateway-check/echo.conf:/etc/nginx/conf.d/default.conf:ro
  ports: !reset []
  mem_limit: 64m
  restart: "no"
services:
  web: { <<: *echo, hostname: web }
  buyer-web: { <<: *echo, hostname: buyer-web }
  admin-web: { <<: *echo, hostname: admin-web }
  minio: { <<: *echo, hostname: minio }
  lgtm: { <<: *echo, hostname: lgtm }
  gateway:
    depends_on: !reset []
    restart: "no"
YAML
head -c 13000000 /dev/zero > $W/big.bin
OUT=$W/results.md
: > "$OUT"
: > "$OUT.log"
PASS=0
FAIL=0

check() { # check 名称 期望状态 期望正文/Location 正则 curl 参数…
  local name=$1 want=$2 re=$3; shift 3
  local res code body
  res=$(curl -s -m 5 -o $W/body -D $W/hdr -w '%{http_code}' "$@" 2>/dev/null) || true
  code=${res:-000}
  body=$( { grep -i '^location:' $W/hdr; cat $W/body; } 2>/dev/null | tr -d '\r' | head -c 300 | tr '\n' ' ')
  if [[ $code =~ ^($want)$ ]] && [[ -z $re || $body =~ $re ]]; then
    PASS=$((PASS + 1)); printf '| %s | %s | 通过 |\n' "$name" "$code" >> "$OUT"
  else
    FAIL=$((FAIL + 1)); printf '| %s | %s（期望 %s）%s | **失败** |\n' "$name" "$code" "$want" "${body:0:160}" >> "$OUT"
  fi
}

hcheck() { # hcheck 名称 期望状态 响应头正则 present|absent curl 参数…：断言响应头（大小写不敏感）出现或不出现
  local name=$1 want=$2 re=$3 mode=$4; shift 4
  local res code hit=0
  res=$(curl -s -m 5 -o /dev/null -D $W/hdr -w '%{http_code}' "$@" 2>/dev/null) || true
  code=${res:-000}
  tr -d '\r' < $W/hdr | grep -Eiq "$re" && hit=1
  if [[ $code =~ ^($want)$ ]] && { { [ "$mode" = present ] && [ $hit = 1 ]; } || { [ "$mode" = absent ] && [ $hit = 0 ]; }; }; then
    PASS=$((PASS + 1)); printf '| %s | %s | 通过 |\n' "$name" "$code" >> "$OUT"
  else
    FAIL=$((FAIL + 1)); printf '| %s | %s（期望 %s，响应头 %s 应 %s）| **失败** |\n' "$name" "$code" "$want" "$re" "$mode" >> "$OUT"
  fi
}

up() { # up 项目名：用当前环境变量起网关与回显上游
  docker compose -p "$1" -f compose.yaml -f deploy/compose.domains.yaml -f $W/echo-override.yaml \
    --profile app --profile obs up -d --no-build --force-recreate --remove-orphans web buyer-web admin-web minio lgtm gateway >/dev/null 2>&1
  sleep 2
  docker logs "$1-gateway-1" 2>&1 | grep -E '40-shop-gateway|emerg' | sed 's/^/    /' >> "$OUT.log"
}
down() { docker compose -p "$1" -f compose.yaml -f deploy/compose.domains.yaml -f $W/echo-override.yaml --profile app --profile obs down -v --remove-orphans >/dev/null 2>&1; }

base_env() {
  unset SHOP_HOST_WWW SHOP_HOST_APEX SHOP_HOST_ADMIN SHOP_HOST_SELLER SHOP_HOST_OPEN SHOP_HOST_HOOKS SHOP_HOST_STATIC SHOP_HOST_MEDIA SHOP_HOST_OPS SHOP_HOST_GO SHOP_HOST_B2B_API \
    PUBLIC_BUYER_URL PUBLIC_ADMIN_URL PUBLIC_SELLER_URL PUBLIC_OPEN_URL PUBLIC_HOOKS_URL PUBLIC_GO_URL S3_PUBLIC_BASE_URL S3_PUBLIC_ENDPOINT GRAFANA_ROOT_URL \
    MAIL_FROM CSP_IMG_SRC CSP_CONNECT_SRC GATEWAY_TLS_DIR GATEWAY_OPS_ALLOW GATEWAY_OPEN_RATE GATEWAY_OPEN_BURST GATEWAY_GO_RATE GATEWAY_GO_BURST \
    GATEWAY_BROWSE_RATE GATEWAY_BROWSE_BURST GATEWAY_TRADE_RATE GATEWAY_TRADE_BURST GATEWAY_BUSY_RETRY_AFTER
  export COMPOSE_FILE=compose.yaml BUYER_PORT=19400 ADMIN_PORT=19401 SELLER_PORT=19403 GATEWAY_DOMAIN_BIND=127.0.0.1 GATEWAY_HTTP_PORT=19480 GATEWAY_HTTPS_PORT=19443
}

# shellcheck source=../lib/deploy-common.sh
. scripts/lib/deploy-common.sh

# ---------------------------------------------------------------- A：staging 形态（环境子域 + 自签 TLS + 旧端口保留）
P=$PREFIX-stg
base_env
export SHOP_DOMAIN_MODE=1 SHOP_ENV_SUBDOMAIN=staging SHOP_PUBLIC_PORT=19443 GATEWAY_TLS_DIR=$CERTS GATEWAY_LEGACY_PORTS=1
derive_domains
{ echo "## A. staging 形态：SHOP_ENV_SUBDOMAIN=staging，自签 TLS，旧端口保留"; echo; print_domains | sed 's/^/    /'; echo; } >> "$OUT"
docker compose -p $P -f compose.yaml -f deploy/compose.domains.yaml -f $W/echo-override.yaml --profile app --profile obs config \
  | grep -E 'SHOP_HOST_|GATEWAY_|BUYER_BASE_URL|ADMIN_BASE_URL|OPEN_PUBLIC_BASE_URL|S3_PUBLIC|SITE_URL|GF_SERVER_ROOT_URL|MAIL_FROM|CSP_|published|target: /etc/nginx/tls' \
  | sed 's/^ */    /' | sort -u > $W/config-A.txt
up $P
echo '| 检查 | 结果 | 结论 |' >> "$OUT"; echo '| --- | --- | --- |' >> "$OUT"
S=www.staging.vsmall.cc
R=(--cacert "$CERTS/ca.pem")
rs() { echo "--resolve $1:19443:127.0.0.1 --resolve $1:19480:127.0.0.1"; }
# shellcheck disable=SC2046
{
check "www 首页 → buyer-web（自签证书校验通过）" 200 'svc=buyer-web .*host=www.staging.vsmall.cc:19443 .*proto=https' "${R[@]}" $(rs $S) "https://$S:19443/"
check "www /api/buyer → web" 200 'svc=web port=8080 .*uri=/api/buyer/v1/catalog/home' "${R[@]}" $(rs $S) "https://$S:19443/api/buyer/v1/catalog/home"
check "www /healthz → web 管理端口 readiness" 200 'svc=web port=8081 .*uri=/actuator/health/readiness' "${R[@]}" $(rs $S) "https://$S:19443/healthz"
check "www /webhooks/stripe 404" 404 '' "${R[@]}" $(rs $S) -X POST "https://$S:19443/webhooks/stripe"
check "www /open/listing/v1/spec 404" 404 '' "${R[@]}" $(rs $S) "https://$S:19443/open/listing/v1/spec"
check "www /.well-known/agent-skills.json 404" 404 '' "${R[@]}" $(rs $S) "https://$S:19443/.well-known/agent-skills.json"
check "www /llms.txt 404" 404 '' "${R[@]}" $(rs $S) "https://$S:19443/llms.txt"
check "www /api/admin 404" 404 '' "${R[@]}" $(rs $S) "https://$S:19443/api/admin/v1/orders"
check "www /p/… 商品页 → buyer-web（浏览桶缺省阈值内）" 200 'svc=buyer-web .*uri=/p/acme-mug-1' "${R[@]}" $(rs $S) "https://$S:19443/p/acme-mug-1"
check "www /api/buyer/v1/cart → web（交易桶缺省阈值内）" 200 'svc=web .*uri=/api/buyer/v1/cart' "${R[@]}" $(rs $S) "https://$S:19443/api/buyer/v1/cart"
check "www /checkout → buyer-web（交易桶）" 200 'svc=buyer-web .*uri=/checkout' "${R[@]}" $(rs $S) "https://$S:19443/checkout"
check "www 伪造 X-Forwarded-For 被覆盖" 200 'xff=192\.168\.|xff=172\.|xff=10\.' "${R[@]}" $(rs $S) -H 'X-Forwarded-For: 6.6.6.6' "https://$S:19443/api/buyer/v1/x"
check "裸域 staging.{base} 301 → www（保留路径与查询串）" 301 "[Ll]ocation: https://www.staging.vsmall.cc:19443/p/a\?x=1" "${R[@]}" $(rs staging.vsmall.cc) "https://staging.vsmall.cc:19443/p/a?x=1"
check "http 80 → https 301" 301 "[Ll]ocation: https://www.staging.vsmall.cc:19443/cart" $(rs $S) "http://$S:19480/cart"
check "admin 首页 → admin-web" 200 'svc=admin-web port=8080' "${R[@]}" $(rs admin.staging.vsmall.cc) "https://admin.staging.vsmall.cc:19443/"
check "admin /api/admin → web" 200 'svc=web .*uri=/api/admin/v1/orders' "${R[@]}" $(rs admin.staging.vsmall.cc) "https://admin.staging.vsmall.cc:19443/api/admin/v1/orders"
check "admin /api/buyer 404" 404 '' "${R[@]}" $(rs admin.staging.vsmall.cc) "https://admin.staging.vsmall.cc:19443/api/buyer/v1/cart"
check "admin /webhooks 404" 404 '' "${R[@]}" $(rs admin.staging.vsmall.cc) "https://admin.staging.vsmall.cc:19443/webhooks/stripe"
SE=seller.staging.vsmall.cc
check "seller 首页 → admin-web 容器的 8081" 200 'svc=admin-web port=8081' "${R[@]}" $(rs $SE) "https://$SE:19443/"
check "seller /api/seller → web" 200 'svc=web .*uri=/api/seller/v1/home' "${R[@]}" $(rs $SE) "https://$SE:19443/api/seller/v1/home"
check "seller /api/admin 404" 404 '' "${R[@]}" $(rs $SE) "https://$SE:19443/api/admin/v1/orders"
check "seller 路径护栏 404" 404 '' "${R[@]}" $(rs $SE) --path-as-is "https://$SE:19443/api/seller/..;/admin/v1/orders"
check "admin 不放 /api/seller" 404 '' "${R[@]}" $(rs admin.staging.vsmall.cc) "https://admin.staging.vsmall.cc:19443/api/seller/v1/home"
O=open.staging.vsmall.cc
check "open /open/listing/v1/spec → web" 200 'svc=web .*uri=/open/listing/v1/spec' "${R[@]}" $(rs $O) "https://$O:19443/open/listing/v1/spec"
check "open /skills/listing/v1/… → web" 200 'svc=web .*uri=/skills/listing/v1/SKILL.md' "${R[@]}" $(rs $O) "https://$O:19443/skills/listing/v1/SKILL.md"
check "open /.well-known/agent-skills.json → web" 200 'svc=web' "${R[@]}" $(rs $O) "https://$O:19443/.well-known/agent-skills.json"
check "open /llms.txt → web" 200 'svc=web' "${R[@]}" $(rs $O) "https://$O:19443/llms.txt"
check "open /mcp → web" 200 'svc=web .*uri=/mcp' "${R[@]}" $(rs $O) "https://$O:19443/mcp"
check "www /mcp 不转后端（→ buyer-web）" 200 'svc=buyer-web' "${R[@]}" $(rs $S) "https://$S:19443/mcp"
check "open /v3/api-docs/open → web" 200 'svc=web' "${R[@]}" $(rs $O) "https://$O:19443/v3/api-docs/open"
check "open /v3/api-docs（汇总）404" 404 '' "${R[@]}" $(rs $O) "https://$O:19443/v3/api-docs"
check "open /api/buyer 404" 404 '' "${R[@]}" $(rs $O) "https://$O:19443/api/buyer/v1/cart"
check "open / 404" 404 '' "${R[@]}" $(rs $O) "https://$O:19443/"
H=hooks.staging.vsmall.cc
check "hooks /webhooks/stripe → web" 200 'svc=web .*method=POST uri=/webhooks/stripe' "${R[@]}" $(rs $H) -X POST "https://$H:19443/webhooks/stripe"
check "hooks /webhooks/logistics/easypost → web" 200 'svc=web' "${R[@]}" $(rs $H) -X POST "https://$H:19443/webhooks/logistics/easypost"
check "hooks /api/buyer 404" 404 '' "${R[@]}" $(rs $H) "https://$H:19443/api/buyer/v1/catalog/home"
check "hooks / 404" 404 '' "${R[@]}" $(rs $H) "https://$H:19443/"
ST=static.staging.vsmall.cc
check "static /product/… → minio /shop-media/product/…（不转发 Cookie / Authorization）" 200 'svc=minio port=9000 host=minio:9000 method=GET uri=/shop-media/product/a/b.jpg .*auth= cookie= ' "${R[@]}" $(rs $ST) -H 'Authorization: AWS4 x' -H 'Cookie: SHOP_SID=1' "https://$ST:19443/product/a/b.jpg"
check "static /aftersale/…（私有前缀）404" 404 '' "${R[@]}" $(rs $ST) "https://$ST:19443/aftersale/x.jpg"
check "static /shop-media/aftersale/… 404" 404 '' "${R[@]}" $(rs $ST) "https://$ST:19443/shop-media/aftersale/x.jpg?X-Amz-Signature=abc"
check "static PUT /product/… 403" 403 '' "${R[@]}" $(rs $ST) -X PUT --data x "https://$ST:19443/product/a.jpg"
M=media.staging.vsmall.cc
check "media 带签名 PUT → minio（Host 与 URI 原样）" 200 "svc=minio .*host=$M:19443 method=PUT uri=/shop-media/aftersale/k.jpg\?X-Amz-Signature=abc" "${R[@]}" $(rs $M) -X PUT --data x "https://$M:19443/shop-media/aftersale/k.jpg?X-Amz-Signature=abc"
check "media 无签名 GET 403" 403 '' "${R[@]}" $(rs $M) "https://$M:19443/shop-media/aftersale/k.jpg"
check "media CORS 预检 OPTIONS → minio" 200 'svc=minio .*method=OPTIONS' "${R[@]}" $(rs $M) -X OPTIONS -H 'Origin: https://admin.staging.vsmall.cc' "https://$M:19443/shop-media/product/k.jpg"
check "media 桶外路径 404" 404 '' "${R[@]}" $(rs $M) "https://$M:19443/other/k?X-Amz-Signature=abc"
G=go.staging.vsmall.cc
check "go /9QxT 转发到后端 /go/9QxT（不转发 Cookie）" 200 'svc=web port=8080 .*method=GET uri=/go/9QxT .*cookie= ' "${R[@]}" $(rs $G) -H 'Cookie: SHOP_SID=1' "https://$G:19443/9QxT"
check "go 10 位短码带查询串 → web" 200 'svc=web .*uri=/go/AbC123xyZ0\?s=ig ' "${R[@]}" $(rs $G) "https://$G:19443/AbC123xyZ0?s=ig"
hcheck "对照：www /api/buyer 透传后端的 Set-Cookie" 200 '^set-cookie: probe=1' present "${R[@]}" $(rs $S) "https://$S:19443/api/buyer/v1/x"
hcheck "go 短码响应不带后端的 Set-Cookie" 200 '^set-cookie:' absent "${R[@]}" $(rs $G) "https://$G:19443/9QxT"
check "go /api/buyer/ 404" 404 '' "${R[@]}" $(rs $G) "https://$G:19443/api/buyer/v1/catalog/home"
check "go / 404" 404 '' "${R[@]}" $(rs $G) "https://$G:19443/"
check "go 3 位 /abc 404" 404 '' "${R[@]}" $(rs $G) "https://$G:19443/abc"
check "go 11 位短码 404" 404 '' "${R[@]}" $(rs $G) "https://$G:19443/AbC123xyZ01"
check "go /9QxT/x 404" 404 '' "${R[@]}" $(rs $G) "https://$G:19443/9QxT/x"
check "go /go/9QxT（后端路径不直接暴露）404" 404 '' "${R[@]}" $(rs $G) "https://$G:19443/go/9QxT"
check "go /webhooks/stripe 404" 404 '' "${R[@]}" $(rs $G) -X POST "https://$G:19443/webhooks/stripe"
check "go POST /9QxT 403" 403 '' "${R[@]}" $(rs $G) -X POST "https://$G:19443/9QxT"
check "go /bio → buyer-web" 200 'svc=buyer-web port=3000 .*uri=/bio ' "${R[@]}" $(rs $G) "https://$G:19443/bio"
check "go /_next/static/… → buyer-web" 200 'svc=buyer-web .*uri=/_next/static/chunks/a.js' "${R[@]}" $(rs $G) "https://$G:19443/_next/static/chunks/a.js"
check "www /go/9QxT 不转后端（→ buyer-web）" 200 'svc=buyer-web' "${R[@]}" $(rs $S) "https://$S:19443/go/9QxT"
check "旧端口 8000 /go/9QxT → web（不转发 Cookie）" 200 'svc=web .*uri=/go/9QxT .*cookie= ' -H 'Cookie: SHOP_SID=1' http://127.0.0.1:19400/go/9QxT
B=b2b-api.staging.vsmall.cc
check "b2b-api /api/b2b/… → web（透传边缘密钥与边缘客户端 IP）" 200 'svc=web port=8080 .*uri=/api/b2b/v1/inquiries .*edgekey=k1 edgeip=203\.0\.113\.9' "${R[@]}" $(rs $B) -X POST -H "$EDGE_H" -H 'X-Edge-Client-IP: 203.0.113.9' "https://$B:19443/api/b2b/v1/inquiries"
check "b2b-api /healthz → web 管理端口 readiness" 200 'svc=web port=8081 .*uri=/actuator/health/readiness' "${R[@]}" $(rs $B) "https://$B:19443/healthz"
check "b2b-api 聊天事件流 → web（正则 location，仍透传边缘头）" 200 'svc=web .*uri=/api/b2b/v1/chat/sessions/abc/events .*edgekey=k1' "${R[@]}" $(rs $B) -H "$EDGE_H" "https://$B:19443/api/b2b/v1/chat/sessions/abc/events"
check "b2b-api / 404" 404 '' "${R[@]}" $(rs $B) "https://$B:19443/"
check "b2b-api /api/buyer 404" 404 '' "${R[@]}" $(rs $B) "https://$B:19443/api/buyer/v1/cart"
check "b2b-api /api/admin 404" 404 '' "${R[@]}" $(rs $B) "https://$B:19443/api/admin/v1/orders"
check "b2b-api /webhooks 404" 404 '' "${R[@]}" $(rs $B) -X POST "https://$B:19443/webhooks/stripe"
check "b2b-api 10m 以上请求体 413（上限 12m）" 413 '' "${R[@]}" $(rs $B) -X POST -H 'Content-Type: application/octet-stream' --data-binary @$W/big.bin "https://$B:19443/api/b2b/v1/inquiries"
check "www 不放 /api/b2b/ 且剥掉伪造的边缘头" 404 '' "${R[@]}" $(rs $S) -H "$EDGE_H" "https://$S:19443/api/b2b/v1/inquiries"
check "admin 不放 /api/b2b/" 404 '' "${R[@]}" $(rs admin.staging.vsmall.cc) -H "$EDGE_H" "https://admin.staging.vsmall.cc:19443/api/b2b/v1/inquiries"
check "admin /api/admin 请求不转发客户端伪造的边缘头" 200 'svc=web .*uri=/api/admin/v1/orders .*edgekey= edgeip= ' "${R[@]}" $(rs admin.staging.vsmall.cc) -H "$EDGE_H" -H 'X-Edge-Client-IP: 6.6.6.6' "https://admin.staging.vsmall.cc:19443/api/admin/v1/orders"
check "admin 聊天事件流 → web" 200 'svc=web .*uri=/api/admin/v1/chat/sessions/abc/events ' "${R[@]}" $(rs admin.staging.vsmall.cc) "https://admin.staging.vsmall.cc:19443/api/admin/v1/chat/sessions/abc/events"
check "www /api/buyer 剥掉伪造的边缘头" 200 'svc=web .*edgekey= edgeip= ' "${R[@]}" $(rs $S) -H "$EDGE_H" -H 'X-Edge-Client-IP: 6.6.6.6' "https://$S:19443/api/buyer/v1/x"
check "旧端口 8000 /api/b2b/ 404" 404 '' -H "$EDGE_H" http://127.0.0.1:19400/api/b2b/v1/inquiries
check "旧端口 8001 /api/b2b/ 404" 404 '' -H "$EDGE_H" http://127.0.0.1:19401/api/b2b/v1/inquiries
check "旧端口 8000 /api/buyer 不转发伪造的边缘头" 200 'svc=web .*edgekey= edgeip= ' -H "$EDGE_H" http://127.0.0.1:19400/api/buyer/v1/x
check "http 80 → https 301（b2b-api）" 301 "[Ll]ocation: https://b2b-api.staging.vsmall.cc:19443/api/b2b/v1/x" $(rs $B) "http://$B:19480/api/b2b/v1/x"
for bad in '/api/b2b/..;/admin/v1/orders' '/api/b2b/v1/x;jsessionid=1' '/api/b2b/%2e%2e/admin' '/api/b2b/%2E%2e/admin' '/api/b2b/v1%3Bx' '/api/b2b//v1/x' '/api/b2b/v1\x' '/api/b2b/v1%5cx' '/api/b2b/v1%5Cx'; do
  check "b2b-api 路径护栏 404：$bad" 404 '' "${R[@]}" $(rs $B) --path-as-is -H "$EDGE_H" "https://$B:19443$bad"
done
check "b2b-api 查询串里的 ; .. // 不受限" 200 'svc=web .*uri=/api/b2b/v1/config\?next=a//b;c\.\.d ' "${R[@]}" $(rs $B) --path-as-is -H "$EDGE_H" "https://$B:19443/api/b2b/v1/config?next=a//b;c..d"
check "open 路径护栏 404" 404 '' "${R[@]}" $(rs $O) --path-as-is "https://$O:19443/open/..;/x"
check "open 路径护栏 404（//）" 404 '' "${R[@]}" $(rs $O) --path-as-is "https://$O:19443/open//listing/v1/spec"
check "hooks 路径护栏 404" 404 '' "${R[@]}" $(rs $H) --path-as-is -X POST "https://$H:19443/webhooks/%2e%2e/api/admin"
check "hooks 合法 webhook 不受影响（带查询串）" 200 'svc=web .*uri=/webhooks/stripe\?a=b' "${R[@]}" $(rs $H) -X POST "https://$H:19443/webhooks/stripe?a=b"
check "static 清空伪造的边缘头" 200 'svc=minio .*edgekey= edgeip= ' "${R[@]}" $(rs $ST) -H "$EDGE_H" -H 'X-Edge-Client-IP: 6.6.6.6' "https://$ST:19443/product/a/b.jpg"
check "media 清空伪造的边缘头" 200 'svc=minio .*edgekey= edgeip= ' "${R[@]}" $(rs $M) -X PUT --data x -H "$EDGE_H" "https://$M:19443/shop-media/aftersale/k.jpg?X-Amz-Signature=abc"
check "www /healthz 清空伪造的边缘头" 200 'svc=web port=8081 .*edgekey= edgeip= ' "${R[@]}" $(rs $S) -H "$EDGE_H" "https://$S:19443/healthz"
check "ops 清空伪造的边缘头" 200 'svc=lgtm .*edgekey= edgeip= ' "${R[@]}" $(rs ops.staging.vsmall.cc) -H "$EDGE_H" "https://ops.staging.vsmall.cc:19443/"
check "ops → lgtm（本机来源在白名单）" 200 'svc=lgtm port=3000 host=ops.staging.vsmall.cc:19443' "${R[@]}" $(rs ops.staging.vsmall.cc) "https://ops.staging.vsmall.cc:19443/"
check "未知 Host（TLS 握手拒绝）" 000 '' -k --resolve unknown.example.com:19443:127.0.0.1 "https://unknown.example.com:19443/"
check "直接用 IP 访问 https（握手拒绝）" 000 '' -k "https://127.0.0.1:19443/"
check "未知 Host 访问 80（444 无响应）" 000 '' --resolve unknown.example.com:19480:127.0.0.1 "http://unknown.example.com:19480/"
check "prod 主机名不在 staging 网关上（握手拒绝）" 000 '' -k --resolve www.vsmall.cc:19443:127.0.0.1 "https://www.vsmall.cc:19443/"
check "旧端口 8000 /webhooks → web（兼容）" 200 'svc=web .*uri=/webhooks/stripe' -X POST http://127.0.0.1:19400/webhooks/stripe
check "旧端口 8000 /.well-known → web（兼容）" 200 'svc=web' http://127.0.0.1:19400/.well-known/agent-skills.json
check "旧端口 8001 /api/admin → web（兼容）" 200 'svc=web .*uri=/api/admin/v1/x' http://127.0.0.1:19401/api/admin/v1/x
check "TLS 1.1 被拒绝" 000 '' "${R[@]}" $(rs $S) --tlsv1.1 --tls-max 1.1 "https://$S:19443/"
}
echo >> "$OUT"
down $P

# ---------------------------------------------------------------- B：prod 形态（无环境子域、旧端口关闭、ops 白名单拒绝）
P=$PREFIX-prod
base_env
export SHOP_DOMAIN_MODE=1 SHOP_ENV_SUBDOMAIN='' SHOP_PUBLIC_PORT=19443 GATEWAY_TLS_DIR=$CERTS GATEWAY_LEGACY_PORTS=0 GATEWAY_OPS_ALLOW=10.255.255.255/32
derive_domains
{ echo "## B. prod 形态：无环境子域，旧端口关闭，ops 白名单不含本机来源"; echo; print_domains | sed 's/^/    /'; echo; } >> "$OUT"
up $P
echo '| 检查 | 结果 | 结论 |' >> "$OUT"; echo '| --- | --- | --- |' >> "$OUT"
S=www.vsmall.cc
# shellcheck disable=SC2046
{
check "www 首页 → buyer-web" 200 'svc=buyer-web .*host=www.vsmall.cc:19443' "${R[@]}" $(rs $S) "https://$S:19443/"
check "裸域 301 → www" 301 '[Ll]ocation: https://www.vsmall.cc:19443/' "${R[@]}" $(rs vsmall.cc) "https://vsmall.cc:19443/"
check "裸域 http 80 → https 裸域（再 301 到 www）" 301 '[Ll]ocation: https://vsmall.cc:19443/' $(rs vsmall.cc) "http://vsmall.cc:19480/"
check "hooks /api/buyer 404" 404 '' "${R[@]}" $(rs hooks.vsmall.cc) "https://hooks.vsmall.cc:19443/api/buyer/v1/catalog/home"
check "go.vsmall.cc /9QxT 转发到后端" 200 'svc=web .*uri=/go/9QxT' "${R[@]}" $(rs go.vsmall.cc) "https://go.vsmall.cc:19443/9QxT"
check "go.vsmall.cc http 80 → https 301" 301 '[Ll]ocation: https://go.vsmall.cc:19443/9QxT' $(rs go.vsmall.cc) "http://go.vsmall.cc:19480/9QxT"
check "ops 来源不在白名单 403" 403 '' "${R[@]}" $(rs ops.vsmall.cc) "https://ops.vsmall.cc:19443/"
BP=b2b-api.vsmall.cc
check "b2b-api（prod 形态）/api/b2b/… → web" 200 'svc=web .*uri=/api/b2b/v1/inquiries .*edgekey=k1' "${R[@]}" $(rs $BP) -H "$EDGE_H" "https://$BP:19443/api/b2b/v1/inquiries"
check "b2b-api.vsmall.cc / 404" 404 '' "${R[@]}" $(rs b2b-api.vsmall.cc) "https://b2b-api.vsmall.cc:19443/"
check "b2b-api.vsmall.cc /healthz（部署脚本 B2B 档的就绪探针）" 200 'svc=web port=8081' -k --connect-to ::127.0.0.1:19443 "https://b2b-api.vsmall.cc/healthz"
check "旧端口已关闭（8000 无监听）" 000 '' http://127.0.0.1:19400/healthz
check "smoke.sh 用的 --connect-to 方式（healthz）" 200 'svc=web port=8081' -k --connect-to ::127.0.0.1:19443 "https://$S/healthz"
}
echo >> "$OUT"
down $P

# ---------------------------------------------------------------- C：不终止 TLS（上游代理 / 负载均衡终止），透传 X-Forwarded-Proto
P=$PREFIX-plain
base_env
export SHOP_DOMAIN_MODE=1 SHOP_ENV_SUBDOMAIN=staging SHOP_PUBLIC_SCHEME=https SHOP_PUBLIC_PORT='' GATEWAY_LEGACY_PORTS=0
derive_domains
{ echo "## C. 网关不终止 TLS（GATEWAY_TLS_DIR 为空，上游代理终止）"; echo; print_domains | sed 's/^/    /'; echo; } >> "$OUT"
up $P
echo '| 检查 | 结果 | 结论 |' >> "$OUT"; echo '| --- | --- | --- |' >> "$OUT"
S=www.staging.vsmall.cc
# shellcheck disable=SC2046
{
check "www 经 80 → buyer-web" 200 'svc=buyer-web .*host=www.staging.vsmall.cc:19480' $(rs $S) "http://$S:19480/"
check "裸域 301 用上游给的协议（X-Forwarded-Proto: https）" 301 '[Ll]ocation: https://www.staging.vsmall.cc/x' $(rs staging.vsmall.cc) -H 'X-Forwarded-Proto: https' "http://staging.vsmall.cc:19480/x"
check "443 未监听" 000 '' -k $(rs $S) "https://$S:19443/"
check "未知 Host 444" 000 '' --resolve unknown.example.com:19480:127.0.0.1 "http://unknown.example.com:19480/"
}
echo >> "$OUT"
down $P
unset SHOP_PUBLIC_SCHEME

# ---------------------------------------------------------------- E：开放接口限流（每 IP，旧端口与域名方式共用一个区）
P=$PREFIX-rate
base_env
export SHOP_DOMAIN_MODE=1 SHOP_ENV_SUBDOMAIN=staging SHOP_PUBLIC_SCHEME=http SHOP_PUBLIC_PORT='' GATEWAY_LEGACY_PORTS=1 \
  GATEWAY_OPEN_RATE=1r/m GATEWAY_OPEN_BURST=1 GATEWAY_GO_RATE=1r/m GATEWAY_GO_BURST=1
derive_domains
{ echo "## E. 开放接口与短链限流：GATEWAY_OPEN_RATE / GATEWAY_GO_RATE=1r/m、BURST=1（第 3 个请求起 429）"; echo; } >> "$OUT"
up $P
echo '| 检查 | 结果 | 结论 |' >> "$OUT"; echo '| --- | --- | --- |' >> "$OUT"
O=open.staging.vsmall.cc
# shellcheck disable=SC2046
{
check "open /llms.txt 第 1 次 → web" 200 'svc=web' $(rs $O) "http://$O:19480/llms.txt"
check "open /open/… 第 2 次（突发）→ web" 200 'svc=web' $(rs $O) "http://$O:19480/open/listing/v1/spec"
check "open /skills/… 第 3 次 429" 429 '' $(rs $O) "http://$O:19480/skills/listing/v1/SKILL.md"
check "open /.well-known/agent-skills.json 429" 429 '' $(rs $O) "http://$O:19480/.well-known/agent-skills.json"
check "旧端口 8000 /llms.txt 同一 IP 也 429" 429 '' http://127.0.0.1:19400/llms.txt
check "旧端口 8000 /open/… 429" 429 '' http://127.0.0.1:19400/open/listing/v1/spec
check "www /api/buyer 不限流" 200 'svc=web' $(rs www.staging.vsmall.cc) "http://www.staging.vsmall.cc:19480/api/buyer/v1/catalog/home"
check "hooks /webhooks 不限流" 200 'svc=web' $(rs hooks.staging.vsmall.cc) -X POST "http://hooks.staging.vsmall.cc:19480/webhooks/stripe"
G=go.staging.vsmall.cc
check "go /9QxT 第 1 次 → web" 200 'svc=web .*uri=/go/9QxT' $(rs $G) "http://$G:19480/9QxT"
check "go /Ab12 第 2 次（突发）→ web" 200 'svc=web .*uri=/go/Ab12' $(rs $G) "http://$G:19480/Ab12"
check "go 超限 429" 429 '' $(rs $G) "http://$G:19480/9QxT"
check "旧端口 8000 /go/ 同一 IP 也 429" 429 '' http://127.0.0.1:19400/go/9QxT
check "go 超限不影响 /bio" 200 'svc=buyer-web' $(rs $G) "http://$G:19480/bio"
}
echo >> "$OUT"
down $P
unset SHOP_PUBLIC_SCHEME GATEWAY_OPEN_RATE GATEWAY_OPEN_BURST GATEWAY_GO_RATE GATEWAY_GO_BURST

# ---------------------------------------------------------------- F：防洪两个桶（平台 SPI C2）：浏览打满后 429，交易仍 200
P=$PREFIX-flood
base_env
export SHOP_DOMAIN_MODE=1 SHOP_ENV_SUBDOMAIN=staging SHOP_PUBLIC_SCHEME=http SHOP_PUBLIC_PORT='' GATEWAY_LEGACY_PORTS=1 \
  GATEWAY_BROWSE_RATE=1r/m GATEWAY_BROWSE_BURST=1 GATEWAY_TRADE_RATE=1r/m GATEWAY_TRADE_BURST=8 GATEWAY_BUSY_RETRY_AFTER=7
derive_domains
{ echo "## F. 防洪两个桶：浏览桶 1r/m、BURST=1（第 3 个浏览请求起 429），交易桶 1r/m、BURST=8（前 9 个交易请求放行），Retry-After 7"; echo; } >> "$OUT"
up $P
echo '| 检查 | 结果 | 结论 |' >> "$OUT"; echo '| --- | --- | --- |' >> "$OUT"
S=www.staging.vsmall.cc
U="http://$S:19480"
# shellcheck disable=SC2046
{
check "浏览 1：/api/buyer/v1/catalog/search → web" 200 'svc=web .*uri=/api/buyer/v1/catalog/search' $(rs $S) "$U/api/buyer/v1/catalog/search?q=mug"
check "浏览 2（突发）：/p/… → buyer-web" 200 'svc=buyer-web .*uri=/p/acme-mug-1' $(rs $S) "$U/p/acme-mug-1"
check "浏览打满：/api/buyer/v1/product-families/… 429 JSON（COMMON_RATE_LIMITED）" 429 '"code":"COMMON_RATE_LIMITED".*"retryAfterSeconds":7' $(rs $S) "$U/api/buyer/v1/product-families/1"
hcheck "浏览打满：接口 429 为 application/json" 429 '^content-type: application/json' present $(rs $S) "$U/api/buyer/v1/offers/1/price-estimate"
hcheck "浏览打满：接口 429 带 Retry-After: 7" 429 '^retry-after: 7$' present $(rs $S) "$U/api/buyer/v1/site/settings"
check "浏览打满：/p/… 返回稍后重试页" 429 'data-shop-busy.*http-equiv="refresh" content="7"' $(rs $S) "$U/p/acme-mug-1"
hcheck "浏览打满：稍后重试页为 text/html 并带 Retry-After" 429 '^retry-after: 7$' present $(rs $S) "$U/c/kitchen"
# 本节网关不终止 TLS：带上游代理的 X-Forwarded-Proto: https 时稍后重试页带 HSTS，http 直连不带（staging 走查 SEC7-1）
hcheck "浏览打满：稍后重试页带 HSTS（上游 https，安全头未丢）" 429 '^strict-transport-security: max-age=31536000$' present $(rs $S) -H 'X-Forwarded-Proto: https' "$U/search?q=mug"
hcheck "浏览打满：http 直连的稍后重试页不带 HSTS" 429 '^strict-transport-security:' absent $(rs $S) "$U/search?q=mug"
check "浏览打满：首页 / 稍后重试页" 429 'data-shop-busy' $(rs $S) "$U/"
check "浏览打满：旧端口 8000 /c/… 同一个全站桶也 429" 429 'data-shop-busy' http://127.0.0.1:19400/c/kitchen
check "浏览打满：交易 /api/buyer/v1/cart 仍 200 → web" 200 'svc=web .*uri=/api/buyer/v1/cart ' $(rs $S) "$U/api/buyer/v1/cart"
check "浏览打满：交易 POST /api/buyer/v1/cart/items 仍 200" 200 'svc=web .*method=POST uri=/api/buyer/v1/cart/items' $(rs $S) -X POST "$U/api/buyer/v1/cart/items"
check "浏览打满：交易 POST /api/buyer/v1/checkout/sessions 仍 200" 200 'svc=web .*method=POST uri=/api/buyer/v1/checkout/sessions' $(rs $S) -X POST "$U/api/buyer/v1/checkout/sessions"
check "浏览打满：交易 POST /api/buyer/v1/orders/parents/…/pay 仍 200" 200 'svc=web .*uri=/api/buyer/v1/orders/parents/P1/pay' $(rs $S) -X POST "$U/api/buyer/v1/orders/parents/P1/pay"
check "浏览打满：交易 /api/buyer/v1/payment-methods 仍 200" 200 'svc=web .*uri=/api/buyer/v1/payment-methods' $(rs $S) "$U/api/buyer/v1/payment-methods"
check "浏览打满：交易页 /cart 仍 200 → buyer-web" 200 'svc=buyer-web .*uri=/cart' $(rs $S) "$U/cart"
check "浏览打满：交易页 /checkout 仍 200" 200 'svc=buyer-web .*uri=/checkout' $(rs $S) "$U/checkout"
check "浏览打满：旧端口 8000 交易 /api/buyer/v1/cart 仍 200" 200 'svc=web .*uri=/api/buyer/v1/cart' http://127.0.0.1:19400/api/buyer/v1/cart
check "浏览打满：交易页 /pay 仍 200（第 9 个交易请求）" 200 'svc=buyer-web .*uri=/pay' $(rs $S) "$U/pay"
check "不进桶：登录 /api/buyer/v1/auth/session 200" 200 'svc=web .*uri=/api/buyer/v1/auth/session' $(rs $S) "$U/api/buyer/v1/auth/session"
check "不进桶：静态资源 /_next/static/… 200" 200 'svc=buyer-web' $(rs $S) "$U/_next/static/chunks/a.js"
check "不进桶：账户页 /account 200" 200 'svc=buyer-web .*uri=/account' $(rs $S) "$U/account"
check "交易桶也会打满：第 10 个交易请求 /api/buyer/v1/orders 429 JSON" 429 '"code":"COMMON_RATE_LIMITED"' $(rs $S) "$U/api/buyer/v1/orders"
check "交易桶打满：/orders 页面稍后重试页" 429 'data-shop-busy' $(rs $S) "$U/orders"
check "admin 不受两个桶影响" 200 'svc=admin-web' $(rs admin.staging.vsmall.cc) "http://admin.staging.vsmall.cc:19480/"
}
echo >> "$OUT"
down $P
unset SHOP_PUBLIC_SCHEME GATEWAY_BROWSE_RATE GATEWAY_BROWSE_BURST GATEWAY_TRADE_RATE GATEWAY_TRADE_BURST GATEWAY_BUSY_RETRY_AFTER

# ---------------------------------------------------------------- D：配置错误时网关拒绝启动
{ echo "## D. 配置错误时网关拒绝启动（不生成半套配置）"; echo; } >> "$OUT"
for case in "GATEWAY_TLS=1 缺证书" "主机名重复" "非法网段" "非法限流速率" "非法短链限流速率" "缺少 SHOP_HOST_GO" "缺少 SHOP_HOST_B2B_API" "非法浏览桶速率" "非法 Retry-After"; do
  args=(-e GATEWAY_LEGACY_PORTS=0 -e GATEWAY_DOMAINS=1 -e SHOP_HOST_WWW=www.a.test -e SHOP_HOST_APEX=a.test -e SHOP_HOST_ADMIN=admin.a.test -e SHOP_HOST_SELLER=seller.a.test
    -e SHOP_HOST_OPEN=open.a.test -e SHOP_HOST_HOOKS=hooks.a.test -e SHOP_HOST_STATIC=static.a.test -e SHOP_HOST_MEDIA=media.a.test -e SHOP_HOST_OPS=ops.a.test
    -e SHOP_HOST_GO=go.a.test -e SHOP_HOST_B2B_API=b2b-api.a.test)
  case "$case" in
    "GATEWAY_TLS=1 缺证书") args+=(-e GATEWAY_TLS=1) ;;
    "主机名重复") args+=(-e SHOP_HOST_OPS=admin.a.test) ;;
    "非法网段") args+=(-e 'GATEWAY_REALIP_FROM=1.2.3.4;include /etc/passwd') ;;
    "非法限流速率") args+=(-e 'GATEWAY_OPEN_RATE=10r/s;include /etc/passwd') ;;
    "非法短链限流速率") args+=(-e 'GATEWAY_GO_RATE=10r/s;include /etc/passwd') ;;
    "缺少 SHOP_HOST_GO") args+=(-e SHOP_HOST_GO=) ;;
    "缺少 SHOP_HOST_B2B_API") args+=(-e SHOP_HOST_B2B_API=) ;;
    "非法浏览桶速率") args+=(-e 'GATEWAY_BROWSE_RATE=100r/s;include /etc/passwd') ;;
    "非法 Retry-After") args+=(-e 'GATEWAY_BUSY_RETRY_AFTER=10;x') ;;
  esac
  msg=$(docker run --rm "${args[@]}" -v "$PWD/deploy/docker/nginx/templates:/etc/nginx/shop-templates:ro" \
    -v "$PWD/deploy/docker/nginx/render-gateway.sh:/docker-entrypoint.d/40-shop-gateway.sh:ro" \
    -v "$PWD/deploy/docker/nginx/proxy.inc:/etc/nginx/conf.d/proxy.inc:ro" \
    -v "$PWD/deploy/docker/nginx/edge-clean.inc:/etc/nginx/conf.d/edge-clean.inc:ro" \
    -v "$PWD/deploy/docker/nginx/path-guard.inc:/etc/nginx/conf.d/path-guard.inc:ro" nginx:1.30.6-alpine nginx -t 2>&1 | grep '40-shop-gateway:' | tail -n 1)
  if [ -n "$msg" ] && ! echo "$msg" | grep -q '已生成'; then PASS=$((PASS + 1)); echo "- ${case}：拒绝启动，\`${msg}\`" >> "$OUT"
  else FAIL=$((FAIL + 1)); echo "- ${case}：**未拒绝** ${msg}" >> "$OUT"; fi
done
echo >> "$OUT"
echo "合计：通过 ${PASS}，失败 ${FAIL}" >> "$OUT"
cat "$OUT"
[ "$FAIL" = 0 ]
