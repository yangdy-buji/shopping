#!/usr/bin/env bash
# 发布冒烟（迭代 4 切片 3；上线 runbook docs/runbook/release.md）。与环境无关：对任意环境的买家站 / 管理后台地址运行，
# 默认只读（不登录、不写数据）；--order 额外走一遍测试下单（只用于非生产，或生产开启测试下单开关后由值班手动执行）。
#
#   scripts/ops/smoke.sh --buyer http://localhost:9000 --admin http://localhost:9001
#   scripts/ops/smoke.sh --buyer https://www.example.com --admin https://admin.example.com --open https://open.example.com
#   scripts/ops/smoke.sh --buyer https://www.example.com --admin https://admin.example.com --open https://open.example.com \
#     --connect-to 127.0.0.1:443 --insecure      # 本机直连网关、按域名走虚拟主机（DNS 未生效 / 部署脚本本机冒烟）
#   scripts/ops/smoke.sh --buyer http://localhost:9000 --order --mailpit http://localhost:18025   # 非生产：OTP 从 Mailpit 读取
#
# 只读检查：后端就绪（/healthz）、首页 HTML、类目与首页接口、搜索、商品详情（取搜索第一条）、游客购物车计数、
# Agent 发现入口（--open 指定开放平台地址时在那里检查；域名方式下买家站不再提供，docs/runbook/domains.md）、
# 管理后台首页、管理接口默认拒绝（401 / 403）、安全响应头。
# --connect-to HOST:PORT：所有请求都连到该地址（curl --connect-to，Host / SNI 仍是 URL 里的域名）；--insecure：不校验证书。
# --header 'K: V'：每个请求都带上该请求头（可重复；蓝绿发布切流前用 X-Shop-Preview 打到待命颜色，docs/runbook/blue-green.md）。
# --order：游客 OTP 登录（新邮箱，Mailpit 取码）→ 新增地址 → 加购搜索到的第一件可售商品 → 进入结算 → 提交 → 取消该单。
#   支付确认令牌是假值（渠道拒绝），订单停在待付款后被取消，不扣款。只支持 OTP 经 Mailpit 的非生产环境；生产的真实
#   下单验证按 docs/runbook/release.md 由运营用真实卡小额下单并退款（非功能与安全基线 §7）。
# 依赖：bash、curl、jq。退出码：0 全部通过；1 有检查失败；2 参数错误。
set -uo pipefail

BUYER=""
ADMIN=""
OPEN=""
CONNECT_TO=""
EXTRA_HEADERS=()
INSECURE=0
MAILPIT=""
ORDER=0
KEYWORD=${SMOKE_KEYWORD:-}
TIMEOUT=${SMOKE_TIMEOUT:-15}
RETRIES=${SMOKE_RETRIES:-1}

usage() { sed -n '2,20p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --buyer) BUYER=${2%/}; shift 2 ;;
    --admin) ADMIN=${2%/}; shift 2 ;;
    --open) OPEN=${2%/}; shift 2 ;;
    --connect-to) CONNECT_TO=$2; shift 2 ;;
    --header) EXTRA_HEADERS+=(-H "$2"); shift 2 ;;
    --insecure) INSECURE=1; shift ;;
    --mailpit) MAILPIT=${2%/}; shift 2 ;;
    --order) ORDER=1; shift ;;
    --keyword) KEYWORD=$2; shift 2 ;;
    --retries) RETRIES=$2; shift 2 ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
[ -n "$BUYER" ] || usage
command -v jq >/dev/null || { echo "需要 jq" >&2; exit 2; }

PASS=0
FAIL=0
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
JAR=$WORK/cookies
UA="yuanyuan-smoke/1.0"

ok() { PASS=$((PASS + 1)); printf '  [OK]   %s\n' "$1"; }
bad() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$1"; }

# http METHOD URL [BODY] → 状态码写到 $WORK/status，响应体写到 $WORK/body
http() {
  local method=$1 url=$2 body=${3:-} xsrf
  local args=(-s -o "$WORK/body" -w '%{http_code}' -m "$TIMEOUT" -A "$UA" -b "$JAR" -c "$JAR" -X "$method" -D "$WORK/headers")
  [ -n "$CONNECT_TO" ] && args+=(--connect-to "::$CONNECT_TO")
  [ ${#EXTRA_HEADERS[@]} -eq 0 ] || args+=("${EXTRA_HEADERS[@]}")
  [ "$INSECURE" = 1 ] && args+=(-k)
  if [ "$method" != "GET" ]; then
    xsrf=$(awk '$6 == "XSRF-TOKEN" {print $7}' "$JAR" 2>/dev/null | tail -n 1)
    args+=(-H "Content-Type: application/json" -H "X-XSRF-TOKEN: ${xsrf}")
    [ -n "$body" ] && args+=(--data "$body")
  fi
  curl "${args[@]}" "$url" > "$WORK/status" 2>/dev/null || echo 000 > "$WORK/status"
  cat "$WORK/status"
}

# expect NAME EXPECTED_STATUS_REGEX METHOD URL [BODY]（失败时按 --retries 重试，部署后几秒内实例可能仍在预热）
expect() {
  local name=$1 want=$2 method=$3 url=$4 body=${5:-} got i
  for ((i = 0; i <= RETRIES; i++)); do
    got=$(http "$method" "$url" "$body")
    [[ $got =~ ^($want)$ ]] && { ok "$name ($got)"; return 0; }
    [ "$i" -lt "$RETRIES" ] && sleep 3
  done
  bad "${name}：期望 ${want}，实际 ${got} $(head -c 200 "$WORK/body" 2>/dev/null | tr '\n' ' ')"
  return 1
}

echo "==> 只读冒烟：买家站 $BUYER${ADMIN:+，管理后台 $ADMIN}${OPEN:+，开放平台 $OPEN}${CONNECT_TO:+（连接 $CONNECT_TO）}"
expect "后端就绪 /healthz" 200 GET "$BUYER/healthz"
if expect "买家站首页" 200 GET "$BUYER/"; then
  grep -qi '<html' "$WORK/body" && ok "首页是 HTML" || bad "首页不是 HTML"
  # HSTS 由网关只在 https 下发一条（staging 走查 SEC7-1）；http（旧端口 8000、网关不终止 TLS 时的本机冒烟）不下发
  hsts=$(grep -ci '^strict-transport-security:' "$WORK/headers" || true)
  if [[ $BUYER == https://* ]]; then
    [ "$hsts" = 1 ] && ok "HSTS 响应头（一条）" || bad "HSTS 响应头应恰好一条，实际 ${hsts} 条"
  else
    [ "$hsts" = 0 ] && ok "http 不下发 HSTS" || bad "http 响应不应带 HSTS，实际 ${hsts} 条"
  fi
fi
expect "首页接口 catalog/home" 200 GET "$BUYER/api/buyer/v1/catalog/home"
expect "前台类目 catalog/categories" 200 GET "$BUYER/api/buyer/v1/catalog/categories"

FAMILY=""
OFFER=""
if expect "搜索 catalog/search" 200 GET "$BUYER/api/buyer/v1/catalog/search?q=$(jq -rn --arg k "$KEYWORD" '$k|@uri')&size=5"; then
  FAMILY=$(jq -r '[.. | objects | select(has("familyId")) | .familyId][0] // empty' "$WORK/body" 2>/dev/null)
  OFFER=$(jq -r '[.. | objects | select(has("offerId")) | .offerId][0] // empty' "$WORK/body" 2>/dev/null)
fi
if [ -n "$FAMILY" ]; then
  expect "商品详情 product-families/{id}" 200 GET "$BUYER/api/buyer/v1/product-families/$FAMILY"
  [ -z "$OFFER" ] && OFFER=$(jq -r '[.. | objects | select(has("offerId")) | .offerId][0] // empty' "$WORK/body" 2>/dev/null)
else
  echo "  [SKIP] 商品详情：搜索没有结果（空环境或索引未建，设 --keyword 指定关键词）"
fi
expect "游客购物车计数" 200 GET "$BUYER/api/buyer/v1/cart/count"
expect "Agent 发现入口" 200 GET "${OPEN:-$BUYER}/.well-known/agent-skills.json"
if [ -n "$OPEN" ]; then
  # 域名方式的路径隔离：回调与开放接口不在买家站上
  expect "买家站不暴露 /webhooks/" 404 GET "$BUYER/webhooks/stripe"
  expect "买家站不暴露 Agent 发现入口" 404 GET "$BUYER/.well-known/agent-skills.json"
fi
expect "买家接口未登录访问订单被拒" "401|403" GET "$BUYER/api/buyer/v1/orders"

if [ -n "$ADMIN" ]; then
  if expect "管理后台首页" 200 GET "$ADMIN/"; then
    grep -qi '^x-frame-options: *deny' "$WORK/headers" && ok "管理后台 X-Frame-Options: DENY" || bad "管理后台缺少 X-Frame-Options"
  fi
  expect "管理接口默认拒绝（未登录）" "401|403" GET "$ADMIN/api/admin/v1/orders"
fi

if [ "$ORDER" = "1" ]; then
  echo "==> 测试下单（--order）"
  if [ -z "$MAILPIT" ]; then
    # 生产没有 Mailpit：须由值班用测试账号手动登录后执行，本脚本只支持 OTP 经 Mailpit 的非生产环境
    bad "测试下单需要 --mailpit（非生产环境）；生产按 docs/runbook/release.md 手动执行"
  elif [ -z "$OFFER" ]; then
    bad "测试下单：没有可下单的商品（搜索无结果）"
  else
    tag=$(date +%s)$RANDOM
    email="smoke.${tag}@example.test"
    http GET "$BUYER/api/buyer/v1/auth/providers" >/dev/null
    if [ "$(http POST "$BUYER/api/buyer/v1/auth/otp/send" "{\"email\":\"$email\"}")" = 200 ]; then
      challenge=$(jq -r '.challengeId' "$WORK/body")
      code=""
      for _ in $(seq 1 15); do
        code=$(curl -s -m 5 "$MAILPIT/api/v1/search?query=$(jq -rn --arg e "to:\"$email\"" '$e|@uri')" \
          | jq -r '[.messages[]?.Subject | capture("(?<c>[0-9]{6})").c][0] // empty')
        [ -n "$code" ] && break
        sleep 2
      done
      verified=000
      if [ -n "$code" ]; then
        verified=$(http POST "$BUYER/api/buyer/v1/auth/otp/verify" \
          "{\"challengeId\":\"$challenge\",\"email\":\"$email\",\"code\":\"$code\"}")
      fi
      if [ "$verified" = 200 ]; then
        ok "OTP 登录（Mailpit 取码）"
        expect "新增收货地址" "200|201" POST "$BUYER/api/buyer/v1/addresses" \
          "{\"address\":{\"receiverName\":\"Smoke Test\",\"phone\":\"+13035550100\",\"country\":\"US\",\"region\":\"CO\",\"city\":\"Denver\",\"line1\":\"$((1000 + RANDOM % 8000)) Glenarm Pl\",\"postalCode\":\"80202\"},\"verified\":false,\"isDefault\":true}"
        expect "加购" "200|201" POST "$BUYER/api/buyer/v1/cart/items" "{\"offerId\":\"$OFFER\",\"quantity\":\"1\"}"
        http GET "$BUYER/api/buyer/v1/cart" >/dev/null
        ids=$(jq -c '[.components[] | select(.type == "line") | .data.cartItemId]' "$WORK/body")
        if expect "进入结算" 200 POST "$BUYER/api/buyer/v1/checkout/sessions" "{\"source\":\"FROM_CART\",\"cartItemIds\":$ids}"; then
          submit=$(jq -c '{expectVersion: .version, submitToken: .components.submitBar.data.submitToken,
            expectedPayAmount: .components.summary.data.payAmount,
            paymentMethod: {methodType: "CARD", confirmationRef: ("ctoken_smoke_" + (now | tostring))}}' "$WORK/body")
          sid=$(jq -r '.sid' "$WORK/body")
          if expect "提交订单" 200 POST "$BUYER/api/buyer/v1/checkout/sessions/$sid/submit" "$submit"; then
            for no in $(jq -r '.orderNos[]?' "$WORK/body"); do
              expect "取消测试订单 $no" "200|204" POST "$BUYER/api/buyer/v1/orders/$no/cancel" '{"reason":"smoke test"}'
            done
          fi
        fi
      else
        bad "OTP 登录失败（验证码 ${code:-未到达 Mailpit}，校验 ${verified}）"
      fi
    else
      bad "发送验证码失败：$(cat "$WORK/status") $(head -c 200 "$WORK/body")"
    fi
  fi
fi

echo "==> 冒烟结果：通过 ${PASS}，失败 ${FAIL}"
[ "$FAIL" -eq 0 ]
