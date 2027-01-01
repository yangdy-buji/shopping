#!/usr/bin/env bash
# 生产部署（AWS 就绪前部署在一台 Docker 主机上；docs/runbook/prod-docker.md）。只手动触发：deploy-prod 工作流
# （workflow_dispatch + GitHub environment production 人工审批，在生产主机的自托管 runner 上执行），或在生产主机上手动执行。
#
#   scripts/deploy-prod.sh --check                    # 预检：配置、密钥、迁移兼容、compose 配置，不改任何东西（可在任意机器上跑）
#   scripts/deploy-prod.sh --sha <完整 git sha>        # 部署：要求当前检出的提交就是该 sha 且工作区干净
#   scripts/deploy-prod.sh --rollback <N−1 标签>       # 回滚应用到已部署过的版本：只换镜像，不执行迁移、不回滚数据库
#   scripts/deploy-prod.sh --finish-drain <颜色> <切换时间>  # 蓝绿：排空期结束后停掉上一个颜色（部署脚本自动在后台安排，一般不手动执行）
#   加 --profile b2b：B2B 部署档（环境文件缺省 deploy/env/prod-b2b.env）：预检不要求 Stripe / EasyPost / 地址校验，改要 B2B 站点发布的
#   R2 与 deploy hook、官网接口 b2b-api 的边缘密钥 / Turnstile / 独立发信 / 来源白名单，并拒绝任何 *-mock 服务或模拟地址；
#   证书主机为 admin / b2b-api / media，就绪与冒烟用 admin 与 b2b-api 主机（不用 www）；其余检查与流程不变（docs/runbook/b2b-site.md“B2B 部署档”）
#   加 --profile cn：中国站（环境文件缺省 deploy/env/cn-prod.env，profile web,cn / worker,cn，买家站镜像 *-zh-cn）：迁移后执行站点初始化
#   （scripts/cn/init-site.sh）。中国站正式凭证的预检尚未定义，目前只支持彩排（PROD_REHEARSAL=1）：中国渠道走模拟服务（profile cn-mocks），
#   预检不要求 Stripe / EasyPost / PayPal / SES（docs/runbook/blue-green.md“中国站”）
#
# 流程（部署）：预检（缺 live 密钥或配置不合规 → 拒绝并列出缺项；Grafana SMTP 未配置 → 醒目警告不阻断）→ 迁移前向兼容检查
# （相对上次生产部署的提交）→ 构建镜像（标签 = git 短 sha）→ 启动依赖、建报表只读账号 → 迁移 → 可观测性 → 应用 → 网关
# → 只读冒烟（scripts/ops/smoke.sh）→ 记录版本；冒烟失败输出回滚命令。
#
# 可选环境变量：
#   PROD_ENV_FILE     环境文件（默认 deploy/env/prod.env；演练用临时文件，项目名须不同于 shop / shop-staging）
#   SHOP_SECRETS_DIR  密钥目录（默认 ~/.config/yuanyuan；secrets 文件名取环境文件的 SHOP_ENV：prod.secrets）
#   NO_BUILD=1        不构建，使用本机已有的同标签镜像（如由 CI 构建后 docker load / 镜像仓库拉取）
#   REGISTRY          设置时镜像名加仓库前缀并在缺失时 docker pull（不构建）
#   DEPLOY_STRATEGY   bluegreen（prod.env 缺省）= 蓝绿：新版本起在待命颜色，就绪并经网关预览冒烟后平滑切流，不停服；
#                     recreate = 原地重建（发版期间买家站中断约 3 分钟）。做法与回滚见 docs/runbook/blue-green.md
#   BLUE_GREEN_DRAIN_SECONDS  蓝绿切流后上一个颜色保留的秒数（缺省 900）：期间回滚只需切回、旧页面的静态资源可回落
#   PROD_REHEARSAL=1  生产彩排（docs/runbook/prod-rehearsal.md）：在正式主机上用测试凭证完整走一遍部署。预检反过来要求 Stripe 测试密钥
#                     （sk_test_/rk_test_、pk_test_）与 EasyPost Test key（EZTK…），拒绝任何 live 支付凭证（不可能真实收款）；PayPal 只能不配
#                     或用沙箱；SES 沙箱只告警；买家站与后台镜像带“非正式环境”横幅（单独的镜像名 *-rehearsal）；成功后写彩排标记，
#                     标记清除前正式部署一律拒绝。可写在环境变量、环境文件或 secrets 文件；只在主机上手动执行，
#                     deploy-prod 工作流设 SHOP_FORBID_REHEARSAL=1，带开关即拒绝
# 退出码：0 成功；1 部署或冒烟失败；2 参数错误；3 预检不通过（缺密钥 / 配置不合规）。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

MODE=""
PROFILE=""
SHA=""
ROLLBACK_TAG=""
DRAIN_COLOR=""
DRAIN_SWITCH=""
usage() { sed -n '2,34p' "$0"; exit 2; }
while [ $# -gt 0 ]; do
  case "$1" in
    --check) MODE=check; shift ;;
    --sha) MODE=deploy; SHA=${2:-}; shift 2 ;;
    --rollback) MODE=rollback; ROLLBACK_TAG=${2:-}; shift 2 ;;
    --finish-drain) MODE=finish-drain; DRAIN_COLOR=${2:-}; DRAIN_SWITCH=${3:-}; shift 3 || shift $# ;;
    --profile)
      PROFILE=${2:-}
      case "$PROFILE" in b2b|cn) ;; *) echo "未知部署档：${PROFILE}（只支持 b2b、cn）" >&2; exit 2 ;; esac
      shift 2 ;;
    -h|--help) usage ;;
    *) echo "未知参数：$1" >&2; usage ;;
  esac
done
[ -n "$MODE" ] || usage
if [ "$MODE" = "deploy" ]; then
  # 在写任何东西之前核对版本：只部署检出的、干净的、指定的提交
  [[ $SHA =~ ^[0-9a-f]{40}$ ]] || { echo "--sha 须为完整的 40 位提交 sha" >&2; exit 2; }
  HEAD_SHA=$(git rev-parse HEAD)
  [ "$HEAD_SHA" = "$SHA" ] || { echo "拒绝：当前检出 ${HEAD_SHA}，不是要部署的 ${SHA}" >&2; exit 2; }
  [ -z "$(git status --porcelain)" ] || { echo "拒绝：工作区有未提交的改动（生产只部署干净的提交）" >&2; exit 2; }
fi
[ "$MODE" != "rollback" ] || [ -n "$ROLLBACK_TAG" ] || usage

if [ "$PROFILE" = "b2b" ]; then ENV_FILE=${PROD_ENV_FILE:-deploy/env/prod-b2b.env}
elif [ "$PROFILE" = "cn" ]; then ENV_FILE=${PROD_ENV_FILE:-deploy/env/cn-prod.env}
else ENV_FILE=${PROD_ENV_FILE:-deploy/env/prod.env}; fi
[ -f "$ENV_FILE" ] || { echo "缺少环境文件 ${ENV_FILE}" >&2; exit 2; }
set -a
# shellcheck source=/dev/null
. "$ENV_FILE"
set +a
PROJECT=${COMPOSE_PROJECT_NAME:?环境文件缺少 COMPOSE_PROJECT_NAME}
# 安全闸：生产脚本不得作用到 dev / staging（compose.yaml 默认项目名是 shop）
case "$PROJECT" in
  shop|shop-staging) echo "拒绝：compose 项目 ${PROJECT} 是 dev / staging，生产脚本只用于 shop-prod 或临时演练项目" >&2; exit 2 ;;
esac
[ -n "${COMPOSE_FILE:-}" ] || { echo "环境文件须设置 COMPOSE_FILE（含 deploy/compose.prod.yaml）" >&2; exit 2; }
export COMPOSE_PROJECT_NAME COMPOSE_FILE

SECRETS_DIR=${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}
SECRETS_FILE=$SECRETS_DIR/${SHOP_ENV:-prod}.secrets
RELEASES_FILE=$SECRETS_DIR/${SHOP_ENV:-prod}.releases
# 彩排标记：彩排部署成功后写入（库里是测试订单与测试支付记录）；存在时正式部署拒绝，清空数据后人工删除（docs/runbook/prod-rehearsal.md）
REHEARSAL_MARKER=$SECRETS_DIR/${SHOP_ENV:-prod}.rehearsal

# 彩排开关 PROD_REHEARSAL：在写任何东西之前判定。来源可以是环境变量、环境文件（已读入）或 secrets 文件（这里先只读这一个键）
SECRETS_REHEARSAL=""
if [ -f "$SECRETS_FILE" ]; then
  SECRETS_REHEARSAL=$(sed -n -E 's/^[[:space:]]*(export[[:space:]]+)?PROD_REHEARSAL=//p' "$SECRETS_FILE" | tail -n 1 | tr -d "\"' ")
fi
REHEARSAL=${SECRETS_REHEARSAL:-${PROD_REHEARSAL:-0}}
case "$REHEARSAL" in
  0|false) REHEARSAL=0 ;;
  1|true) REHEARSAL=1 ;;
  *) echo "PROD_REHEARSAL 只能是 1 或 0（当前 '${REHEARSAL}'）" >&2; exit 2 ;;
esac
if [ "$REHEARSAL" = "1" ]; then
  if [ "${SHOP_FORBID_REHEARSAL:-0}" = "1" ]; then
    echo "拒绝：正式部署（deploy-prod 工作流）不得带彩排开关 PROD_REHEARSAL=1。彩排只在生产主机上手动执行（docs/runbook/prod-rehearsal.md）；" >&2
    echo "      要正式部署，先从环境变量、${ENV_FILE}、${SECRETS_FILE} 去掉 PROD_REHEARSAL" >&2
    exit 2
  fi
  [ "$PROFILE" != "b2b" ] || { echo "拒绝：彩排模式只用于零售部署档（B2B 部署档不收款）" >&2; exit 2; }
  [ "$PROFILE" != "cn" ] || echo "==> 中国站彩排：微信支付、支付宝、快递鸟、诺诺、阿里云短信全部用模拟服务（profile cn-mocks），没有真实付款与对外发送" >&2
  echo "==> 彩排模式（PROD_REHEARSAL=1）：只接受测试凭证，不可能真实收款；买家站与后台显示“非正式环境”。公网须挡住（Cloudflare Access）" >&2
fi
# 中国站部署档：正式凭证（微信支付、支付宝、快递鸟、诺诺、阿里云短信）的预检还没有定义，只允许彩排
if [ "$PROFILE" = "cn" ]; then
  [ "$REHEARSAL" = "1" ] || [ "$MODE" = "check" ] || [ "$MODE" = "finish-drain" ] \
    || { echo "拒绝：中国站部署档目前只支持彩排（PROD_REHEARSAL=1，中国渠道走模拟服务）；正式凭证的预检待中国站生产环境建好后补上" >&2; exit 2; }
  [ "${SHOP_SITE:-}" = "cn" ] || { echo "环境文件 ${ENV_FILE} 须设 SHOP_SITE=cn（中国站部署档）" >&2; exit 2; }
  if [ "$REHEARSAL" = "1" ]; then
    # 彩排：站点配置换成渠道全指向模拟服务的那份；模拟服务核对的模拟商户号 / AppID 等与之一致（都是模拟值）
    export SHOP_SITE_ENV_FILE=${CN_REHEARSAL_SITE_ENV_FILE:-./deploy/env/cn-rehearsal.site.env}
    export KDNIAO_MOCK_EBUSINESS_ID=1999999 WECHATPAY_MOCK_MCHID=1900000001 WECHATPAY_MOCK_MP_APP_ID=wxmock0000000001 \
      WECHATPAY_MOCK_PUBLIC_KEY_ID=PUB_KEY_ID_MOCK0000000001 ALIPAY_MOCK_APP_ID=2021000000000001 ALIPAY_MOCK_SELLER_ID=2088000000000001 \
      NUONUO_MOCK_SELLER_TAX_NO=339902999999789113
    # 生产网关只有域名虚拟主机（没有 8000 端口）：快递鸟轨迹推送直连后端
    export KDNIAO_MOCK_PUSH_URL=http://web:8080/webhooks/logistics/kdniao/kdniao-sf
  fi
elif [ "${SHOP_SITE:-us}" = "cn" ]; then
  echo "环境文件 ${ENV_FILE} 是中国站（SHOP_SITE=cn）：加 --profile cn" >&2; exit 2
fi
# shellcheck source=lib/deploy-common.sh
. scripts/lib/deploy-common.sh
# shellcheck source=lib/prod-images.sh
. scripts/lib/prod-images.sh
CN_MOCKS=(aliyun-sms-mock kdniao-mock wechatpay-mock alipay-mock nuonuo-mock)

# ---------------------------------------------------------------------------------------------------------------------
# 1. 内部随机密钥（只有平台自己使用的密钥才自动生成；第三方密钥一律由人填写，见 docs/runbook/prod-docker.md“密钥清单”）
# ---------------------------------------------------------------------------------------------------------------------
INTERNAL_KEYS=(SHOP_DATA_KEY SHOP_HMAC_KEY DB_PASSWORD DB_ROOT_PASSWORD REPORT_DB_PASSWORD MINIO_ROOT_USER MINIO_ROOT_PASSWORD
  SUPPORT_TOOL_STUB_SECRET BUYER_REVALIDATE_SECRET GROWTH_RENDER_KEY BOOTSTRAP_ADMIN_PASSWORD)
mysql_volume_exists() { docker volume inspect "${PROJECT}_mysql-data" >/dev/null 2>&1; }

generate_internal_secrets() {
  mkdir -p "$SECRETS_DIR" && chmod 700 "$SECRETS_DIR"
  [ -f "$SECRETS_FILE" ] || (umask 077; : > "$SECRETS_FILE")
  chmod 600 "$SECRETS_FILE"
  # 数据库密码只在数据卷首次创建前生成：卷已存在而 secrets 缺密码，说明 secrets 丢失或卷来自别处，生成新值会连不上库
  for k in DB_PASSWORD DB_ROOT_PASSWORD; do
    if ! grep -q "^${k}=" "$SECRETS_FILE" && mysql_volume_exists; then
      echo "拒绝：数据卷 ${PROJECT}_mysql-data 已存在，但 ${SECRETS_FILE} 缺少 ${k}。从 secrets 离线备份恢复后重试" >&2
      exit 3
    fi
  done
  # 本机快照里出现过、现在却缺的内部密钥不能重新生成（误删后重新生成 SHOP_DATA_KEY = 已加密数据解不开）：拒绝并给出恢复命令
  scripts/ops/config-backup.sh guard --env-file "$ENV_FILE" "${INTERNAL_KEYS[@]}" || exit 3
  # 数据加密密钥丢失 = 已加密字段（收货地址等）无法解密：首次生成后立即离线备份 secrets 文件（runbook）
  ensure_secret SHOP_DATA_KEY "$(rand_b64 32)" "数据加密密钥（务必离线备份）"
  ensure_secret SHOP_HMAC_KEY "$(rand_b64 32)" "HMAC 密钥"
  ensure_secret DB_PASSWORD "$(rand_alnum 32)" "MySQL 应用账号密码"
  ensure_secret DB_ROOT_PASSWORD "$(rand_alnum 32)" "MySQL root 密码"
  ensure_secret REPORT_DB_PASSWORD "$(rand_alnum 32)" "报表只读账号 shop_report 密码"
  ensure_secret MINIO_ROOT_USER "shop-prod-$(rand_alnum 6 | tr '[:upper:]' '[:lower:]')" "对象存储（MinIO）用户"
  ensure_secret MINIO_ROOT_PASSWORD "$(rand_alnum 40)" "对象存储（MinIO）密码"
  ensure_secret SUPPORT_TOOL_STUB_SECRET "$(openssl rand -hex 32)" "客服工具桩共享密钥"
  ensure_secret BUYER_REVALIDATE_SECRET "$(openssl rand -hex 32)" "买家站缓存失效共享密钥"
  ensure_secret GROWTH_RENDER_KEY "$(openssl rand -hex 32)" "帖子模板出图签名密钥（后端与买家站共享）"
  ensure_secret BOOTSTRAP_ADMIN_PASSWORD "$(rand_alnum 24)" "初始管理员密码（首次登录后绑定 TOTP 并修改）"
  # 中国站彩排：中国渠道模拟服务的随机模拟凭证（不是任何服务商的凭证）
  if [ "$PROFILE" = "cn" ] && [ "$REHEARSAL" = "1" ]; then ensure_cn_mock_secrets "中国站彩排"; fi
}

if [ "$MODE" = "check" ]; then
  echo "==> [${PROJECT}] 预检（不写 secrets、不启动容器）：环境文件 ${ENV_FILE}，secrets ${SECRETS_FILE}"
else
  generate_internal_secrets
fi
if [ -f "$SECRETS_FILE" ]; then
  set -a
  # shellcheck source=/dev/null
  . "$SECRETS_FILE"
  set +a
fi
[ "$PROFILE" != "cn" ] || [ "$REHEARSAL" != "1" ] || [ "$MODE" = "check" ] || export_cn_mock_env
configure_alerting
# 域名（docs/runbook/domains.md）：主机名、公网地址、static / media、Grafana root_url、发信地址按 SHOP_BASE_DOMAIN 推导，
# secrets / env 中已写的值优先；网关只渲染域名虚拟主机（prod.env GATEWAY_LEGACY_PORTS=0）
derive_domains || exit 3
# 业务包凭证 SHOP_SECRET_*：过滤成 env 文件经 compose env_file 注入后端（docs/runbook/spi-plugins.md）；预检不写文件
[ "$MODE" = "check" ] || export_spi_secrets "${SHOP_ENV:-prod}"
# B2B 发信经 xs（b2b-#40）：Nacos 凭证文件与 Pandora 开关；SAR 暂存进镜像构建上下文。预检不写文件
if [ "$MODE" != "check" ]; then
  export_xs_credentials "${SHOP_ENV:-prod}"
  scripts/stage-pandora-sar.sh
fi

# ---------------------------------------------------------------------------------------------------------------------
# 2. 预检：缺少 live 密钥 / 主机配置或配置不合规时拒绝部署并列出缺项
# ---------------------------------------------------------------------------------------------------------------------
MISSING=()
WARNINGS=()
need() { # need KEY 说明 [正则]：为空或不匹配即记缺项
  local key=$1 desc=$2 re=${3:-.} val=${!1:-}
  if [ -z "$val" ]; then MISSING+=("${key}：${desc}（未配置）")
  elif ! [[ $val =~ $re ]]; then MISSING+=("${key}：${desc}（当前值不符合要求）"); fi
}
must_equal() { # must_equal KEY 期望值 说明
  [ "${!1:-}" = "$2" ] || MISSING+=("${1}：须为 ${2}（${3}），当前为 '${!1:-}'")
}

# 中国站正式凭证（cn-#92）：站点文件（SHOP_SITE_ENV_FILE）里的标识与 secrets 文件里的 SHOP_SECRET_PROD_*。只报键名，不输出取值
site_value() { sed -n "s/^${1}=//p" "$SHOP_SITE_ENV_FILE" | tail -n 1; }
site_need() { # site_need KEY 说明 正则：站点文件里必须有且匹配
  local val; val=$(site_value "$1")
  if [ -z "$val" ]; then MISSING+=("${SHOP_SITE_ENV_FILE} ${1}：${2}（未配置）")
  elif ! [[ $val =~ $3 ]]; then MISSING+=("${SHOP_SITE_ENV_FILE} ${1}：${2}（当前值不符合要求）"); fi
}
site_default() { # site_default KEY 正式值 说明：不写（用缺省的正式值）或等于正式值，防止带着沙箱 / 模拟服务地址上生产
  local val; val=$(site_value "$1")
  if [ -n "$val" ] && [ "$val" != "$2" ]; then MISSING+=("${SHOP_SITE_ENV_FILE} ${1}：${3}，须不写或为 ${2}"); fi
}
secret_need() { need "$@"; } # secret_need SHOP_SECRET_PROD_… 说明 正则：secrets 文件已读入环境，判定同 need
secret_rsa() { # secret_rsa SHOP_SECRET_PROD_… private|public 说明：PEM 或单行 Base64 DER 的 RSA 密钥（私钥 PKCS#8），不少于 2048 位
  local val=${!1:-} body text bits opts=()
  if [ -z "$val" ]; then MISSING+=("${1}：${3}（未配置）"); return 0; fi
  [ "$2" = "private" ] || opts=(-pubin)
  body=$(printf '%s' "$val" | sed -e 's/-----[A-Z0-9 ]*-----//g' -e 's/\\n//g' | tr -d ' \r\n')
  # 接入包只认 PKCS#8 / X.509：结构里都有 rsaEncryption 标识，PKCS#1 没有（openssl pkey 两种都能读，不能靠它区分）
  text=$(printf '%s' "$body" | openssl base64 -d -A 2>/dev/null | openssl asn1parse -inform DER 2>/dev/null) || true
  if [[ $text != *rsaEncryption* ]]; then MISSING+=("${1}：${3}（不是 $([ "$2" = private ] && echo 'PKCS#8 格式的 RSA 私钥' || echo 'X.509 格式的 RSA 公钥')）"); return 0; fi
  text=$(printf '%s' "$body" | openssl base64 -d -A 2>/dev/null | openssl pkey -inform DER "${opts[@]+"${opts[@]}"}" -noout -text 2>/dev/null) || true
  bits=$(sed -n -E 's/.*Key: \(([0-9]+) bit.*/\1/p' <<< "$text" | sed -n 1p)
  if [ "${bits:-0}" -lt 2048 ]; then MISSING+=("${1}：${3}（不是有效的 RSA 密钥，或不足 2048 位）"); fi
}
check_cn_channels() {
  local k hooks="https://${SHOP_HOST_HOOKS:-hooks.vsshop.cn}"
  # 凭证引用用缺省路径（secret:prod/…）；站点文件另指别处时，下面对 secrets 的核对就不算数
  for k in WECHATPAY_MERCHANT_PRIVATE_KEY_REF WECHATPAY_API_V3_KEY_REF WECHATPAY_PUBLIC_KEY_REF ALIPAY_APP_PRIVATE_KEY_REF ALIPAY_PUBLIC_KEY_REF KDNIAO_API_KEY_REF; do
    [ -z "$(site_value "$k")" ] || MISSING+=("${SHOP_SITE_ENV_FILE} ${k}：生产不改凭证引用，密钥放 secrets 文件的 SHOP_SECRET_PROD_*")
  done
  # --- 微信支付（docs/runbook/cn-wechatpay.md）---
  site_need WECHATPAY_ENVIRONMENT "微信支付连接环境，正式为 LIVE" '^LIVE$'
  site_default WECHATPAY_BASE_URL https://api.mch.weixin.qq.com "微信支付接口地址"
  site_default WECHATPAY_MP_BASE_URL https://api.weixin.qq.com "微信小程序接口地址"
  site_default WECHATPAY_NOTIFY_URL "${hooks}/webhooks/payment/wechatpay/wechatpay-main" "付款通知地址"
  site_need WECHATPAY_MCHID "微信支付商户号" '^[0-9]{8,10}$'
  site_need WECHATPAY_APP_ID "与商户号绑定的 AppID" '^wx[0-9a-f]{16}$'
  site_need WECHATPAY_MERCHANT_SERIAL_NO "商户 API 证书序列号" '^[0-9A-Fa-f]{40}$'
  site_need WECHATPAY_PUBLIC_KEY_ID "微信支付公钥 ID" '^PUB_KEY_ID_[0-9]+$'
  secret_rsa SHOP_SECRET_PROD_WECHATPAY_MERCHANT_PRIVATE_KEY private "微信支付商户 API 私钥"
  secret_need SHOP_SECRET_PROD_WECHATPAY_API_V3_KEY "微信支付 APIv3 密钥（32 位）" '^[A-Za-z0-9]{32}$'
  secret_rsa SHOP_SECRET_PROD_WECHATPAY_PUBLIC_KEY public "微信支付公钥"
  # 小程序登录、小程序内付款与发货信息上传（cn-#120）：没配 WECHAT_MP_APP_ID 只提醒（网站不受影响），配了就要配齐
  if [ -z "$(site_value WECHAT_MP_APP_ID)" ]; then
    WARNINGS+=("${SHOP_SITE_ENV_FILE} WECHAT_MP_APP_ID 未配置：小程序不能登录和付款（docs/runbook/cn-wechatpay.md「小程序支付上线」）")
  else
    site_need WECHAT_MP_APP_ID "小程序 AppID" '^wx[0-9a-f]{16}$'
    if [ "$(site_value WECHAT_MP_APP_ID)" != "$(site_value WECHATPAY_APP_ID)" ]; then
      MISSING+=("${SHOP_SITE_ENV_FILE} WECHATPAY_APP_ID：须与 WECHAT_MP_APP_ID 相同，否则小程序付款的 openid 对不上")
    fi
    need WECHAT_MP_APP_SECRET "小程序 AppSecret（secrets 文件）" '^[0-9a-f]{32}$'
    site_default SHOP_WECHAT_APIBASE https://api.weixin.qq.com "小程序登录接口地址"
    [ -z "$(site_value WECHATPAY_MP_APP_SECRET_REF)" ] || MISSING+=("${SHOP_SITE_ENV_FILE} WECHATPAY_MP_APP_SECRET_REF：生产不改凭证引用，缺省与小程序登录同一个")
  fi
  # 电脑网页微信扫码登录（cn-#129）：没配 WECHAT_WEB_APP_ID 时登录页不显示；配了就要有密钥
  if [ -n "$(site_value WECHAT_WEB_APP_ID)" ]; then
    site_need WECHAT_WEB_APP_ID "微信开放平台网站应用 AppID" '^wx[0-9a-f]{16}$'
    secret_need SHOP_SECRET_PROD_WECHAT_WEB_APP_SECRET "微信网站应用 AppSecret" '^[0-9a-f]{32}$'
    [ -z "$(site_value WECHAT_WEB_APP_SECRET_REF)" ] || MISSING+=("${SHOP_SITE_ENV_FILE} WECHAT_WEB_APP_SECRET_REF：生产不改凭证引用，密钥放 secrets 文件的 SHOP_SECRET_PROD_*")
  fi
  # --- 支付宝（docs/runbook/cn-alipay.md）---
  site_need ALIPAY_ENVIRONMENT "支付宝连接环境，正式为 LIVE" '^LIVE$'
  site_default ALIPAY_GATEWAY_URL https://openapi.alipay.com/gateway.do "支付宝网关"
  site_default ALIPAY_NOTIFY_URL "${hooks}/webhooks/payment/alipay/alipay-main" "付款通知地址"
  site_need ALIPAY_APP_ID "支付宝应用 AppID" '^[0-9]{16}$'
  site_need ALIPAY_SELLER_ID "支付宝商家账号 PID（2088 开头）" '^2088[0-9]{12}$'
  secret_rsa SHOP_SECRET_PROD_ALIPAY_APP_PRIVATE_KEY private "支付宝应用私钥"
  secret_rsa SHOP_SECRET_PROD_ALIPAY_PUBLIC_KEY public "支付宝公钥（不是应用公钥）"
  # --- 快递鸟（docs/runbook/cn-kdniao.md）---
  site_need KDNIAO_ENVIRONMENT "快递鸟连接环境，正式为 LIVE" '^LIVE$'
  site_need KDNIAO_EBUSINESS_ID "快递鸟用户 ID（公司账号）" '^[0-9]{5,10}$'
  if [ "$(site_value KDNIAO_EBUSINESS_ID)" = 1999999 ]; then MISSING+=("${SHOP_SITE_ENV_FILE} KDNIAO_EBUSINESS_ID：是模拟服务的用户 ID，换成真实的"); fi
  if [ -n "$(site_value KDNIAO_MONTH_CODE)" ]; then MISSING+=("${SHOP_SITE_ENV_FILE} KDNIAO_MONTH_CODE：站点文件在公开仓库里，月结卡号放 secrets 文件的 SHOP_SECRET_KDNIAO_MONTH_CODE"); fi
  secret_need SHOP_SECRET_KDNIAO_MONTH_CODE "顺丰月结卡号（10 位）" '^[0-9]{10}$'
  if [ -n "$(site_value KDNIAO_BASE_URL)" ]; then MISSING+=("${SHOP_SITE_ENV_FILE} KDNIAO_BASE_URL：快递鸟接口地址，正式环境须不写（填了会把全部接口发到模拟服务或沙箱）"); fi
  if [ -n "$(site_value KDNIAO_INSTANT_BASE_URL)" ]; then MISSING+=("${SHOP_SITE_ENV_FILE} KDNIAO_INSTANT_BASE_URL：快递鸟即时配送接口地址，正式环境须不写"); fi
  site_default KDNIAO_TRACKING_TIER paid "快递鸟轨迹接口（free 是免费测试接口）"
  secret_need SHOP_SECRET_PROD_KDNIAO_API_KEY "快递鸟 ApiKey" '^[0-9A-Za-z-]{16,64}$'
  # --- 阿里云短信、诺诺：待补；全部补齐后去掉脚本开头“只支持彩排”的拒绝 ---
}

must_equal SHOP_DOMAIN_MODE 1 "生产按域名分站点，docs/runbook/domains.md"
must_equal GATEWAY_LEGACY_PORTS 0 "旧端口方式不看 Host、全部路径都暴露，生产不开"
need PUBLIC_BUYER_URL "买家站公网地址（https://…，缺省按 SHOP_BASE_DOMAIN 推导）" '^https://[^/]+'
need PUBLIC_ADMIN_URL "管理后台公网地址（https://…，缺省推导）" '^https://[^/]+'
need PUBLIC_OPEN_URL "开放平台公网地址（https://…，缺省推导）" '^https://[^/]+'
need S3_PUBLIC_ENDPOINT "预签名直传地址（https://media.…，缺省推导）" '^https://[^/]+'
need S3_PUBLIC_BASE_URL "公开商品图地址（https://static.…，缺省推导）" '^https://[^/]+'
# 网关证书：GATEWAY_TLS_DIR（fullchain.pem + privkey.pem，Cloudflare Origin 证书或 Let's Encrypt）；TLS 由网关前的代理 / 负载均衡
# 终止时显式设 GATEWAY_TLS_OFFLOAD=1（此时网关域名端口应只绑 127.0.0.1 或内网）
check_gateway_tls() {
  local dir=${GATEWAY_TLS_DIR:-} cert end
  if [ -z "$dir" ]; then
    if [ "${GATEWAY_TLS_OFFLOAD:-0}" = "1" ]; then
      [ "${GATEWAY_DOMAIN_BIND:-127.0.0.1}" = "0.0.0.0" ] \
        && WARNINGS+=("GATEWAY_TLS_OFFLOAD=1 但 GATEWAY_DOMAIN_BIND=0.0.0.0：网关的明文 80 端口对公网开放，确认前面有安全组只放行代理")
    else
      MISSING+=("GATEWAY_TLS_DIR：网关证书目录（fullchain.pem + privkey.pem；或设 GATEWAY_TLS_OFFLOAD=1 表示 TLS 在网关前终止）")
    fi
    return 0
  fi
  cert=$dir/fullchain.pem
  if [ ! -r "$cert" ] || [ ! -r "$dir/privkey.pem" ]; then
    MISSING+=("GATEWAY_TLS_DIR：${dir} 下缺少可读的 fullchain.pem / privkey.pem")
    return 0
  fi
  local h
  # 帮助全文先取进变量再匹配：openssl … | grep -q 在 pipefail 下有 SIGPIPE 竞态，偶发误判“不支持 -checkhost”而跳过主机名核对
  if grep -q -- '-checkhost' <<< "$(openssl x509 -help 2>&1)"; then
    local hosts=("${SHOP_HOST_WWW:-}" "${SHOP_HOST_APEX:-}" "${SHOP_HOST_ADMIN:-}" "${SHOP_HOST_OPEN:-}" "${SHOP_HOST_HOOKS:-}"
      "${SHOP_HOST_STATIC:-}" "${SHOP_HOST_MEDIA:-}" "${SHOP_HOST_GO:-}" "${SHOP_HOST_B2B_API:-}")
    # B2B 部署档只对外开放 admin / b2b-api / media：证书不必覆盖零售的 www / open / hooks / static / go 等主机名
    [ "$PROFILE" != "b2b" ] || hosts=("${SHOP_HOST_ADMIN:-}" "${SHOP_HOST_B2B_API:-}" "${SHOP_HOST_MEDIA:-}")
    for h in "${hosts[@]}"; do
      [ -n "$h" ] || continue
      grep -q 'does match' <<< "$(openssl x509 -in "$cert" -noout -checkhost "$h" 2>/dev/null)" \
        || MISSING+=("GATEWAY_TLS_DIR：证书不包含主机名 ${h}")
    done
  else
    WARNINGS+=("本机 openssl 不支持 -checkhost（LibreSSL）：未核对证书是否覆盖全部主机名")
  fi
  # 商家后台（#1066）还没有商家入驻前可以先不解析、不签证书：只提醒，不拦部署
  if [ "$PROFILE" != "b2b" ] && [ -n "${SHOP_HOST_SELLER:-}" ] && grep -q -- '-checkhost' <<< "$(openssl x509 -help 2>&1)" \
      && ! grep -q 'does match' <<< "$(openssl x509 -in "$cert" -noout -checkhost "$SHOP_HOST_SELLER" 2>/dev/null)"; then
    WARNINGS+=("网关证书不包含商家后台主机名 ${SHOP_HOST_SELLER}：商家入驻前补上")
  fi
  if ! openssl x509 -in "$cert" -noout -checkend $((30 * 86400)) >/dev/null 2>&1; then
    end=$(openssl x509 -in "$cert" -noout -enddate 2>/dev/null | cut -d= -f2)
    WARNINGS+=("网关证书 30 天内过期（${end}）：尽快续期")
  fi
}
check_gateway_tls
need BOOTSTRAP_ADMIN_EMAIL "初始管理员邮箱（真实可收信的员工邮箱）" '^[^@[:space:]]+@[^@[:space:]]+\.[a-zA-Z]+$'
[[ ${BOOTSTRAP_ADMIN_EMAIL:-} == *@example.* ]] && MISSING+=("BOOTSTRAP_ADMIN_EMAIL：不能是 example 域名")
if [ "$PROFILE" = "" ] && [ "$REHEARSAL" = "1" ]; then  # 彩排：只接受测试凭证，任何 live 支付凭证都拒绝（不可能真实收款）
need STRIPE_API_KEY "彩排须用 Stripe 测试密钥（sk_test_… 或受限密钥 rk_test_…），不得用 live 密钥" '^(sk|rk)_test_[A-Za-z0-9]+'
need STRIPE_PUBLISHABLE_KEY "彩排须用 Stripe 测试可发布密钥（pk_test_…），不得用 live 密钥" '^pk_test_[A-Za-z0-9]+'
need STRIPE_WEBHOOK_SECRET "Stripe 测试模式 webhook 端点的签名密钥（whsec_…）" '^whsec_[A-Za-z0-9]+'
need EASYPOST_API_KEY "彩排须用 EasyPost Test API key（EZTK…），不得用 Production key" '^EZTK'
need EASYPOST_WEBHOOK_SECRET "EasyPost 测试 webhook 的 webhook_secret（创建 webhook 时设置）" '.{16,}'
elif [ "$PROFILE" = "" ]; then  # B2B 部署档不接零售支付 / 物流；中国站不接 Stripe / EasyPost
need STRIPE_API_KEY "Stripe live 密钥（sk_live_… 或受限密钥 rk_live_…）" '^(sk|rk)_live_[A-Za-z0-9]+'
need STRIPE_PUBLISHABLE_KEY "Stripe live 可发布密钥（pk_live_…，构建买家站镜像用）" '^pk_live_[A-Za-z0-9]+'
need STRIPE_WEBHOOK_SECRET "Stripe Dashboard 生产 webhook 端点的签名密钥（whsec_…）" '^whsec_[A-Za-z0-9]+'
need EASYPOST_API_KEY "EasyPost 生产 API key" '.'
case "${EASYPOST_API_KEY:-}" in
  mock_easypost_key) MISSING+=("EASYPOST_API_KEY：仍是模拟阶段的占位值") ;;
  EZTK*) MISSING+=("EASYPOST_API_KEY：是测试 key（EZTK…），生产须用 Production key") ;;
  ""|EZAK*) ;;
  *) WARNINGS+=("EASYPOST_API_KEY 不是 EZAK 开头：请在 EasyPost Dashboard 确认是 Production key") ;;
esac
need EASYPOST_WEBHOOK_SECRET "EasyPost 生产 webhook 的 webhook_secret（创建 webhook 时设置）" '.{16,}'
fi
if [ "$PROFILE" = "cn" ]; then
  :  # 中国站不接 PayPal
elif [ "$REHEARSAL" = "1" ] && { [ -n "${PAYPAL_CLIENT_ID:-}" ] || [ -n "${PAYPAL_CLIENT_SECRET:-}" ]; }; then
  # 彩排：PayPal 只能不配，或配沙箱（后端端点与买家站 JS SDK 都指向 sandbox）
  need PAYPAL_CLIENT_ID "PayPal 沙箱 REST 应用 Client ID" '.'
  need PAYPAL_CLIENT_SECRET "PayPal 沙箱 REST 应用 Secret" '.'
  need PAYPAL_WEBHOOK_ID "PayPal 沙箱 webhook ID" '^[A-Z0-9-]+$'
  must_equal PAYPAL_BASE_URL https://api-m.sandbox.paypal.com "彩排只能用 PayPal 沙箱，不得真实收款"
  must_equal PAYPAL_ENVIRONMENT sandbox "买家站 PayPal JS SDK 须为沙箱"
elif [ "$REHEARSAL" = "1" ]; then
  WARNINGS+=("彩排：PAYPAL_CLIENT_ID 未配置，收银台不展示 PayPal")
# PayPal（迭代 5 切片 5E）：可选渠道。未配置时收银台不展示 PayPal（只告警）；配置了就必须是生产凭证且三项齐全
elif [ -n "${PAYPAL_CLIENT_ID:-}" ] || [ -n "${PAYPAL_CLIENT_SECRET:-}" ]; then
  need PAYPAL_CLIENT_ID "PayPal Live REST 应用 Client ID" '.'
  need PAYPAL_CLIENT_SECRET "PayPal Live REST 应用 Secret" '.'
  need PAYPAL_WEBHOOK_ID "PayPal Live webhook ID（开发者后台创建 /webhooks/paypal 时得到）" '^[A-Z0-9-]+$'
  case "${PAYPAL_CLIENT_ID:-}" in
    mock_*) MISSING+=("PAYPAL_CLIENT_ID：仍是模拟阶段的占位值") ;;
  esac
  case "${PAYPAL_WEBHOOK_ID:-}" in
    WH-MOCK-*) MISSING+=("PAYPAL_WEBHOOK_ID：仍是模拟阶段的占位值") ;;
  esac
else
  WARNINGS+=("PAYPAL_CLIENT_ID 未配置：收银台不展示 PayPal（docs/runbook/paypal-test-mode.md“切到生产”）")
fi
if [ "$PROFILE" = "cn" ]; then
  # 中国站买家只用手机号（验证码走短信）；业务邮件只发运营与告警，彩排可以不配
  [ -n "${MAIL_HOST:-}" ] || WARNINGS+=("MAIL_HOST 未配置：中国站业务邮件（运营通知）发不出去")
else
need MAIL_HOST "业务邮件 SMTP 主机（SES：email-smtp.<region>.amazonaws.com）" '^[A-Za-z0-9.-]+$'
[ "${MAIL_HOST:-}" = "mailpit" ] && MISSING+=("MAIL_HOST：生产不启动 Mailpit，须为 SES SMTP 端点")
need MAIL_USERNAME "SES SMTP 用户名" '.'
need MAIL_PASSWORD "SES SMTP 密码" '.'
need MAIL_FROM "发件人（SES 已验证的域名或地址，如 Shop <no-reply@域名>）" '@'
[[ ${MAIL_FROM:-} == *yuanyuan.local* ]] && MISSING+=("MAIL_FROM：仍是本地默认发件人")
[ "$REHEARSAL" = "1" ] && WARNINGS+=("彩排：SES 可以仍在沙箱，此时只能发给 SES 已验证的地址（买家验证码、订单邮件用已验证的测试邮箱）")
fi
for k in "${INTERNAL_KEYS[@]}"; do
  if [ -z "${!k:-}" ]; then
    if [ "$MODE" = "check" ]; then WARNINGS+=("${k}：内部随机密钥，首次部署时自动生成")
    else MISSING+=("${k}：内部随机密钥缺失"); fi
  fi
done
if [ "$PROFILE" = "cn" ]; then
  :  # 中国站不接 EasyPost
elif [ "$REHEARSAL" = "1" ]; then
  must_equal EASYPOST_ACCEPT_TEST_EVENTS true "彩排用 EasyPost Test key，轨迹事件都是 mode=test，须接受"
else
  must_equal EASYPOST_ACCEPT_TEST_EVENTS false "测试模式事件进入生产一律丢弃"
fi
must_equal SECURE_COOKIES true "公网 https，会话 Cookie 加 Secure"
if [ "$PROFILE" = "cn" ]; then
# 中国站：站点专属配置在 SHOP_SITE_ENV_FILE（cn-prod.site.env）；买家接口只服务 SITE_HOSTS 里的主机（cn-#4），
# 蓝绿时买家站服务端渲染直连 web-blue / web-green（deploy/compose.color.yaml），两个都要在 SITE_HOSTS 里，否则首页 421
must_equal SHOP_PROFILE_SUFFIX ,cn "叠加 application-cn.yml"
need SHOP_SITE_LOCALE "买家站语言（中国站 zh-CN，构建时固定）" '^zh-CN$'
if [ -z "${SHOP_SITE_ENV_FILE:-}" ] || [ ! -f "${SHOP_SITE_ENV_FILE}" ]; then
  MISSING+=("SHOP_SITE_ENV_FILE：中国站站点配置文件（deploy/env/cn-prod.site.env）不存在：'${SHOP_SITE_ENV_FILE:-}'")
else
  site_hosts=$(sed -n 's/^SITE_HOSTS=//p' "$SHOP_SITE_ENV_FILE" | tail -n 1)
  for h in "${SHOP_HOST_WWW:-}" "${SHOP_HOST_APEX:-}"; do
    [ -z "$h" ] || [[ ",${site_hosts}," == *",${h},"* ]] || MISSING+=("${SHOP_SITE_ENV_FILE} SITE_HOSTS：缺买家站主机 ${h}")
  done
  if [ "${DEPLOY_STRATEGY:-recreate}" = "bluegreen" ]; then
    for h in web-blue:8080 web-green:8080; do
      [[ ",${site_hosts}," == *",${h},"* ]] || MISSING+=("${SHOP_SITE_ENV_FILE} SITE_HOSTS：蓝绿发布须包含 ${h}（买家站服务端渲染直连颜色后端）")
    done
  fi
  # 正式凭证（cn-#92）：彩排走模拟服务不查；回滚与收尾排空不因凭证问题挡住
  if [ "$REHEARSAL" != "1" ] && [ "$MODE" != "rollback" ] && [ "$MODE" != "finish-drain" ]; then check_cn_channels; fi
fi
elif [ "$PROFILE" != "b2b" ]; then
must_equal ADDRESS_VERIFIER easypost "生产用 EasyPost 地址校验"
must_equal STRIPE_BASE_URL https://api.stripe.com "真实 Stripe"
must_equal EASYPOST_BASE_URL https://api.easypost.com "真实 EasyPost"
[ "$REHEARSAL" = "1" ] || must_equal PAYPAL_BASE_URL https://api-m.paypal.com "真实 PayPal（不是沙箱或 paypal-mock）"
else
# B2B 部署档：没有 EasyPost key，地址校验只能用 stub（LogisticsSpiConfiguration 在 easypost 且 key 为空时启动失败）；
# 站点发布的 R2 与 deploy hook 必须配齐，且环境前缀须是 prod/（防止与 staging 写到同一前缀）
must_equal ADDRESS_VERIFIER stub "B2B 部署档没有 EasyPost key"
must_equal B2B_SITE_S3_PREFIX prod/ "正式环境的 R2 前缀，防止与 staging 混写"
need B2B_SITE_S3_ENDPOINT "R2 的 S3 端点（https://<账号>.r2.cloudflarestorage.com）" '^https://[^/]+'
need B2B_SITE_S3_ACCESS_KEY "R2 读写令牌的 access key（只限站点桶）" '.'
need B2B_SITE_S3_SECRET_KEY "R2 读写令牌的 secret key（只限站点桶）" '.'
need B2B_SITE_URL "站点地址（https://voyageseekllc.com）" '^https://[^/]+'
need SITE_DEPLOY_HOOK_VOYAGESEEK "Cloudflare Pages 生产分支的 deploy hook 地址" '^https://[^/]+'
# 官网接口 b2b-api（设计 22 §10）：边缘密钥（后端为空时 /api/b2b 一律 503）、人机验证、独立发信连接、浏览器来源白名单
need B2B_EDGE_KEYS "Cloudflare 边缘与后端共享的边缘密钥（逗号分隔最多 2 把，轮换用，每把至少 32 个字符）" '^[^,[:space:]]{32,}(,[^,[:space:]]{32,})?$'
must_equal TURNSTILE_ENABLED true "官网表单与聊天的人机验证，B2B 正式环境必须开启"
need TURNSTILE_SITE_KEY "Turnstile site key" '.'
need TURNSTILE_SECRET_KEY "Turnstile secret key" '.'
if [ "${B2B_MAIL_CONNECTION:-}" = "xs-b2b" ]; then
  # 经 xs 发信（b2b-#40）：不用 B2B_MAIL_*，要 Nacos 凭证（生成 .credentials 挂进容器）
  need XS_NACOS_SERVER_ADDR "xs 所在 Nacos 的地址（host:port）" '.'
  need XS_NACOS_USERNAME "Nacos 用户名" '.'
  need XS_NACOS_PASSWORD "Nacos 密码" '.'
  need XS_NACOS_NAMESPACE "xs 注册所在的 Nacos 命名空间（2026-11-26 为 staging）" '.'
  # SAR 必须进镜像（评审 M3）：构建前从本机解压目录暂存，来源不对就拒绝部署
  if [ ! -d "${PANDORA_SAR_SOURCE:-$HOME/.pandora/mw.sar}/lib" ] || [ ! -d "${PANDORA_SAR_SOURCE:-$HOME/.pandora/mw.sar}/plugins/plugin-light-rpc" ]; then
    MISSING+=("PANDORA_SAR_SOURCE：本机没有解压后的 Pandora SAR（缺省 ~/.pandora/mw.sar，须含 lib/、plugins/plugin-light-rpc/）")
  fi
else
need B2B_MAIL_HOST "官网询盘与聊天邮件的 SMTP 主机（SES：email-smtp.<region>.amazonaws.com）" '^[A-Za-z0-9.-]+$'
need B2B_MAIL_USERNAME "官网邮件 SMTP 用户名" '.'
need B2B_MAIL_PASSWORD "官网邮件 SMTP 密码" '.'
need B2B_MAIL_FROM "官网邮件发件人（SES 已验证的 voyageseekllc.com 地址，如 VoyageSeek <no-reply@voyageseekllc.com>）" '@'
fi
need B2B_ALLOWED_ORIGINS "官网接口允许的浏览器来源（https://…，逗号分隔）" '^https://[^,[:space:]]+(,https://[^,[:space:]]+)*$'
fi
must_equal OPENSEARCH_REPLICAS 0 "单节点 OpenSearch 只能 0 副本"
[ "${SWAGGER_UI_ENABLED:-false}" = "true" ] && MISSING+=("SWAGGER_UI_ENABLED：生产不得开启")
# 线上配置异地备份（docs/runbook/config-backup.md）：正式部署必须配好；彩排与回滚只告警
CB_MISSING=()
[ -n "${CONFIG_BACKUP_UPLOAD_CMD:-}" ] \
  || CB_MISSING+=("CONFIG_BACKUP_UPLOAD_CMD：线上配置异地备份的上传命令（S3 / OSS 桶，开版本控制与防删，docs/runbook/config-backup.md）")
grep -Eq '^age1[0-9a-z]+' "${CONFIG_BACKUP_RECIPIENTS:-deploy/backup/config-recipients.txt}" 2>/dev/null \
  || CB_MISSING+=("${CONFIG_BACKUP_RECIPIENTS:-deploy/backup/config-recipients.txt}：没有 age 公钥（用户本人生成，私钥离线保管）")
[ "$MODE" = "check" ] || command -v age >/dev/null || CB_MISSING+=("age：主机未安装（sudo apt-get install -y age）")
for m in "${CB_MISSING[@]+"${CB_MISSING[@]}"}"; do
  if [ "$REHEARSAL" = "1" ] || [ "$MODE" = "rollback" ] || [ "$MODE" = "finish-drain" ]; then WARNINGS+=("$m"); else MISSING+=("$m"); fi
done

SMTP_MISSING=()
for k in GF_SMTP_HOST GF_SMTP_USER GF_SMTP_PASSWORD GF_SMTP_FROM; do [ -n "${!k:-}" ] || SMTP_MISSING+=("$k"); done
[ -z "${GOOGLE_CLIENT_ID:-}" ] && WARNINGS+=("GOOGLE_CLIENT_ID 未配置：买家端不显示 Google 登录（只有邮箱验证码）")
[ -z "${ALERT_WEBHOOK_URL:-}" ] && WARNINGS+=("ALERT_WEBHOOK_URL 未配置：告警只发邮件 ${ALERT_EMAIL_TO:-}")
# 稳定性评估 2026-12-19 第 5、6 项：数据库异地备份、备份定时任务、外部心跳（只告警，不拒绝部署）
[ -z "${BACKUP_UPLOAD_CMD:-}" ] && WARNINGS+=("BACKUP_UPLOAD_CMD 未配置：数据库备份只在本机磁盘，主机损坏即丢（docs/runbook/prod-docker.md“备份与恢复”）")
# crontab 只在主机上真正部署时看（--check 可能在开发机上跑，和上面“24 小时内的全量备份”同样处理）
if [ "$MODE" != "check" ] && { ! crontab -l 2>/dev/null | grep -q 'mysql-backup.sh full' || ! crontab -l 2>/dev/null | grep -q 'mysql-backup.sh binlog'; }; then
  WARNINGS+=("本机 crontab 没有 mysql-backup.sh full / binlog 两行：数据库没有定时备份（docs/runbook/prod-docker.md“定时任务”）")
fi
[ -z "${ALERT_HEARTBEAT_URL:-}" ] && WARNINGS+=("ALERT_HEARTBEAT_URL 未配置：主机整台挂掉时没有告警（docs/runbook/alerting.md“外部心跳”）")
# 正式部署前须清掉彩排数据（测试订单、测试支付与物流记录不能混进正式库）
if [ "$REHEARSAL" = "0" ] && [ -f "$REHEARSAL_MARKER" ]; then
  if [ "$MODE" = "deploy" ]; then
    MISSING+=("彩排标记 ${REHEARSAL_MARKER}：本机做过彩排。按 docs/runbook/prod-rehearsal.md“切正式”清空彩排数据、删除该文件后再部署")
  else
    WARNINGS+=("彩排标记 ${REHEARSAL_MARKER} 存在：正式部署前须清空彩排数据并删除该文件（docs/runbook/prod-rehearsal.md）")
  fi
fi
if [ "$MODE" != "check" ]; then
  latest_backup=$(find "${BACKUP_DIR:-/nonexistent}" -maxdepth 2 -name '*.sql.gz' -mtime -1 2>/dev/null | head -n 1 || true)
  if mysql_volume_exists && [ -z "$latest_backup" ]; then
    WARNINGS+=("${BACKUP_DIR:-BACKUP_DIR} 下没有 24 小时内的全量备份：确认备份定时任务（scripts/ops/mysql-backup.sh full）在运行")
  fi
fi

for w in "${WARNINGS[@]+"${WARNINGS[@]}"}"; do echo "  [WARN] $w"; done
if [ "${#SMTP_MISSING[@]}" -gt 0 ]; then
  cat >&2 <<EOF

  ************************************************************************************************
  *  警告：Grafana SMTP 未配置（缺 ${SMTP_MISSING[*]}）
  *  生产告警邮件无法投递到 ${ALERT_EMAIL_TO:-ALERT_EMAIL_TO}（生产不启动 Mailpit）。部署继续，但告警可达不成立。
  *  在 ${SECRETS_FILE} 配置 GF_SMTP_HOST=email-smtp.<region>.amazonaws.com:587 等（推荐 AWS SES SMTP，
  *  过渡可用 Gmail 应用专用密码 smtp.gmail.com:587），见 docs/runbook/alerting.md
  ************************************************************************************************

EOF
fi
if [ "${#MISSING[@]}" -gt 0 ]; then
  echo "拒绝部署：以下 ${#MISSING[@]} 项缺失或不合规（密钥写在 ${SECRETS_FILE}，非密钥配置写在 ${ENV_FILE}；清单见 docs/runbook/prod-docker.md）：" >&2
  for m in "${MISSING[@]}"; do echo "  - $m" >&2; done
  exit 3
fi

# 线上配置备份：有变化就拍本机快照，加密上传异地。正式部署上传失败即拒绝（首次部署刚生成的 SHOP_DATA_KEY 必须先有异地副本）
if [ "$MODE" != "check" ] && [ "$MODE" != "finish-drain" ]; then
  echo "==> 线上配置备份（scripts/ops/config-backup.sh）"
  if ! scripts/ops/config-backup.sh push --env-file "$ENV_FILE"; then
    if [ "$MODE" = "deploy" ] && [ "$REHEARSAL" = "0" ]; then
      echo "拒绝部署：线上配置异地备份失败（本机快照已保留）。修好上传后重跑；docs/runbook/config-backup.md" >&2
      exit 3
    fi
    echo "  [WARN] 线上配置异地备份失败：彩排 / 回滚继续，修好后运行 scripts/ops/config-backup.sh push --env-file ${ENV_FILE}" >&2
  fi
fi

docker compose --profile app --profile obs config -q
echo "  [OK]   compose 配置（${COMPOSE_FILE}）"
if [ "$PROFILE" = "b2b" ]; then
  # B2B 部署档不得带任何模拟服务或模拟地址：看渲染后的 compose 配置（含 COMPOSE_PROFILES 等外部因素），不只看环境文件
  b2b_mocks=$(docker compose --profile app --profile obs config --services | grep -E -- '-mock$|^mailpit$' || true)
  b2b_mock_urls=$(docker compose --profile app --profile obs config | grep -E -- '://[^[:space:]"]*-mock([:/"[:space:]]|$)|://localhost:121[0-9][0-9]' | sed 's/^[[:space:]]*//' || true)
  if [ -n "$b2b_mocks" ] || [ -n "$b2b_mock_urls" ]; then
    echo "拒绝部署：B2B 部署档的 compose 配置里有模拟服务或模拟地址（-mock）：" >&2
    [ -z "$b2b_mocks" ] || echo "$b2b_mocks" | sed 's/^/  - 服务 /' >&2
    [ -z "$b2b_mock_urls" ] || echo "$b2b_mock_urls" | sed 's/^/  - 配置 /' >&2
    exit 3
  fi
  echo "  [OK]   B2B 部署档：无模拟服务、无模拟地址"
fi

# ---------------------------------------------------------------------------------------------------------------------
# 3. 迁移前向兼容检查：相对上次生产部署的提交（回滚 N−1 不回滚数据库，docs/runbook/release.md 第 2 节）
# ---------------------------------------------------------------------------------------------------------------------
check_migrations() {
  local base
  base=$(previous_release "")
  base=${base%-dirty}
  if [ -z "$base" ]; then
    echo "  [SKIP] 迁移前向兼容检查：${RELEASES_FILE} 没有生产部署记录（首次部署）"
  elif ! git cat-file -e "${base}^{commit}" 2>/dev/null; then
    echo "迁移前向兼容检查失败：找不到上次生产部署的提交 ${base}（git fetch 完整历史后重试）" >&2
    exit 1
  else
    echo "==> 迁移前向兼容检查（相对上次生产部署 ${base}）"
    python3 scripts/ops/check-migrations.py "$base"
  fi
}

# 镜像名（scripts/lib/prod-images.sh，与构建机一致）：彩排镜像带测试可发布密钥与“非正式环境”横幅，单独的仓库名，正式部署（含 NO_BUILD / 回滚）
# 不会误用；买家站镜像在构建时写入 Stripe 可发布密钥与站点语言（中国站 -zh-cn），与 dev / staging 的同 sha 镜像不同，单独的仓库名
images_for() {
  prod_image_names "$1" "$REHEARSAL" "${REGISTRY:+$REGISTRY/}"
}
# 前端镜像构建参数（compose.yaml buyer-web / admin-web build.args）：彩排时打“非正式环境”横幅
export SHOP_REHEARSAL=$REHEARSAL

# REGISTRY 是 Amazon ECR 时先登录（正式机用实例角色 shop-prod-ec2 只读拉取；令牌 12 小时有效，每次部署重新登录）
ecr_login() {
  [[ ${REGISTRY:-} =~ ^[0-9]{12}\.dkr\.ecr\.([a-z0-9-]+)\.amazonaws\.com$ ]] || return 0
  command -v aws >/dev/null || { echo "REGISTRY 是 ECR，但主机上没有 aws CLI（snap install aws-cli --classic）" >&2; exit 1; }
  aws ecr get-login-password --region "${BASH_REMATCH[1]}" | docker login --username AWS --password-stdin "$REGISTRY" >/dev/null \
    || { echo "登录 ECR 失败：检查实例角色的 ecr-pull 权限" >&2; exit 1; }
}

require_images() {
  local img
  if [ -n "${REGISTRY:-}" ]; then
    for img in "$SHOP_IMAGE" "$BUYER_WEB_IMAGE" "$ADMIN_WEB_IMAGE"; do
      docker image inspect "$img" >/dev/null 2>&1 || { ecr_login; break; }
    done
  fi
  for img in "$SHOP_IMAGE" "$BUYER_WEB_IMAGE" "$ADMIN_WEB_IMAGE"; do
    if ! docker image inspect "$img" >/dev/null 2>&1; then
      if [ -n "${REGISTRY:-}" ]; then docker pull -q "$img" >/dev/null
      else echo "本机没有镜像 ${img}" >&2; exit 1; fi
    fi
  done
}

DC=(docker compose --profile app --profile obs)
# 中国站彩排：中国渠道模拟服务（compose.yaml profile cn-mocks）随主项目运行
if [ "$PROFILE" = "cn" ] && [ "$REHEARSAL" = "1" ]; then DC+=(--profile cn-mocks); fi
# 蓝绿预览：切流前对待命颜色的就绪探针与冒烟带上 X-Shop-Preview: <本次随机令牌>（网关 color.conf 只认这个令牌）
PREVIEW_HDR=()
export OTEL_SDK_DISABLED=false

rollback_hint() {
  local prev
  prev=$(previous_release "${1:-}")
  echo >&2
  if [ -n "$prev" ]; then
    echo "回滚到上一个生产版本（只换镜像，不回滚数据库）：" >&2
    echo "  scripts/deploy-prod.sh --rollback ${prev}" >&2
  else
    echo "没有更早的生产部署记录（${RELEASES_FILE}），无法自动回滚；按 docs/runbook/release.md 第 5 节处理" >&2
  fi
  echo "查看日志：COMPOSE_PROJECT_NAME=${PROJECT} COMPOSE_FILE=${COMPOSE_FILE} docker compose --profile app logs --tail=200 web worker buyer-web gateway" >&2
}

# 本机冒烟直接连网关的域名端口，按真实主机名走虚拟主机（curl --connect-to；证书可能是只被 Cloudflare 信任的 Origin 证书，
# 所以本机冒烟不校验证书，公网冒烟再校验）。网关自己终止 TLS 时走 https / GATEWAY_HTTPS_PORT，否则 http / GATEWAY_HTTP_PORT
local_gateway() {
  local addr=${GATEWAY_DOMAIN_BIND:-127.0.0.1}
  [ "$addr" = "0.0.0.0" ] && addr=127.0.0.1
  if [ "${GATEWAY_TLS:-0}" = "1" ]; then
    LOCAL_SCHEME=https LOCAL_CONNECT=$addr:${GATEWAY_HTTPS_PORT:-443}
  else
    LOCAL_SCHEME=http LOCAL_CONNECT=$addr:${GATEWAY_HTTP_PORT:-80}
  fi
}

wait_healthz() {
  local_gateway
  local HEALTH_HOST=${SHOP_HOST_WWW}
  [ "$PROFILE" != "b2b" ] || HEALTH_HOST=${SHOP_HOST_B2B_API}
  for _ in $(seq 1 60); do
    # B2B 部署档不对外开放 www：就绪探针走 b2b-api 主机（同样转到后端 readiness）
    curl -fsk -m 5 ${PREVIEW_HDR[@]+"${PREVIEW_HDR[@]}"} --connect-to "::${LOCAL_CONNECT}" "${LOCAL_SCHEME}://${HEALTH_HOST}/healthz" >/dev/null && return 0
    sleep 5
  done
  return 1
}

# B2B 部署档的冒烟：不开放 www / open，buyer-web 不是对外站点（smoke.sh 的买家站检查不适用）。只读，不带边缘密钥：
# 管理后台首页 200；b2b-api 的 /healthz 200、根路径 404（虚拟主机只放 /api/b2b/）、无边缘密钥访问 /api/b2b/ 为 404（EdgeKeyFilter 生效；503 = 密钥未生效）
smoke_b2b() {
  local base=${LOCAL_SCHEME}:// fail=0 code
  echo "==> 只读冒烟（B2B 部署档；本机网关 ${LOCAL_CONNECT}，按域名 ${SHOP_HOST_ADMIN} / ${SHOP_HOST_B2B_API}）"
  b2b_probe() { # b2b_probe 名称 期望状态 主机 路径
    code=$(curl -sk -m 15 -o /dev/null -w '%{http_code}' ${PREVIEW_HDR[@]+"${PREVIEW_HDR[@]}"} --connect-to "::${LOCAL_CONNECT}" "${base}$3$4" || true)
    if [ "$code" = "$2" ]; then echo "  [OK]   $1（$code）"; else echo "  [FAIL] $1：期望 $2，实际 ${code:-无响应}"; fail=1; fi
  }
  b2b_probe "管理后台首页" 200 "$SHOP_HOST_ADMIN" /
  b2b_probe "b2b-api 就绪探针" 200 "$SHOP_HOST_B2B_API" /healthz
  b2b_probe "b2b-api 根路径不对外" 404 "$SHOP_HOST_B2B_API" /
  # 无边缘密钥：404（EdgeKeyFilter 生效）；503 = 后端没读到 B2B_EDGE_KEYS（B2B_EDGE_UNAVAILABLE），单独报错
  code=$(curl -sk -m 15 -o /dev/null -w '%{http_code}' ${PREVIEW_HDR[@]+"${PREVIEW_HDR[@]}"} --connect-to "::${LOCAL_CONNECT}" "${base}${SHOP_HOST_B2B_API}/api/b2b/v1/config" || true)
  case "$code" in
    404) echo "  [OK]   b2b-api 无边缘密钥被拒绝（404）" ;;
    503) echo "  [FAIL] B2B_EDGE_KEYS 未生效：后端回 503（B2B_EDGE_UNAVAILABLE），检查 prod.secrets 与容器环境"; fail=1 ;;
    *) echo "  [FAIL] b2b-api 无边缘密钥：期望 404，实际 ${code:-无响应}"; fail=1 ;;
  esac
  # 带正确密钥：200。密钥只取自环境变量（第一把），经进程替换传给 curl，不进命令行参数、不打印
  code=$(curl -sk -m 15 -o /dev/null -w '%{http_code}' ${PREVIEW_HDR[@]+"${PREVIEW_HDR[@]}"} --connect-to "::${LOCAL_CONNECT}" \
    -H @<(printf 'X-Edge-Key: %s\n' "${B2B_EDGE_KEYS%%,*}") "${base}${SHOP_HOST_B2B_API}/api/b2b/v1/config" || true)
  if [ "$code" = 200 ]; then echo "  [OK]   b2b-api 带边缘密钥访问 /api/b2b/v1/config（200）"
  else echo "  [FAIL] b2b-api 带边缘密钥访问 /api/b2b/v1/config：期望 200，实际 ${code:-无响应}"; fail=1; fi
  [ "$fail" = 0 ]
}

smoke() {
  local_gateway
  [ "$PROFILE" != "b2b" ] || { smoke_b2b; return; }
  echo "==> 只读冒烟（本机网关 ${LOCAL_CONNECT}，按域名 ${SHOP_HOST_WWW} / ${SHOP_HOST_ADMIN} / ${SHOP_HOST_OPEN}）"
  local extra=()
  [ ${#PREVIEW_HDR[@]} -eq 0 ] || extra=(--header "${PREVIEW_HDR[1]}")
  scripts/ops/smoke.sh --buyer "${LOCAL_SCHEME}://${SHOP_HOST_WWW}" --admin "${LOCAL_SCHEME}://${SHOP_HOST_ADMIN}" \
    --open "${LOCAL_SCHEME}://${SHOP_HOST_OPEN}" --connect-to "$LOCAL_CONNECT" --insecure --retries 5 ${extra[@]+"${extra[@]}"}
}

restart_app() { # restart_app [--no-deps]
  # 网关上游端口按将要运行的前端镜像推导（admin-web 旧镜像监听 80，新镜像 8080）
  export_gateway_ports
  "${DC[@]}" up -d --no-build "$@" web worker buyer-web admin-web
  # 网关配置是模板 + 单文件挂载：每次强制重建才能加载新版本与新端口（无状态，秒级）
  "${DC[@]}" up -d --no-build --no-deps --force-recreate gateway
  # B2B 发信经 xs（b2b-#40 评审 M4）：挂了 Nacos 凭证时核对容器里读得到
  verify_xs_credentials_mount "${DC[@]}" || exit 1
}


# ---------------------------------------------------------------------------------------------------------------------
# 蓝绿（DEPLOY_STRATEGY=bluegreen；docs/runbook/blue-green.md）
#   主项目（$PROJECT）：MySQL、Redis、OpenSearch、MinIO、migrate、worker、网关、可观测性，只有一份；
#   颜色项目（$PROJECT-blue / $PROJECT-green，deploy/compose.color.yaml）：web、buyer-web、admin-web，经主项目网络访问数据服务。
#   发版：起待命颜色 → 就绪 → 网关预览冒烟（带令牌的请求头才会转到待命颜色）→ 改网关 color.conf 并 nginx -s reload 切流（不重建网关，
#   已有连接由旧 worker 进程处理完）→ 本机冒烟 → 替换 worker → 上一个颜色保留 BLUE_GREEN_DRAIN_SECONDS 秒后停掉。
#   失败时任何一步都不动线上颜色；切流后冒烟失败自动切回。
# ---------------------------------------------------------------------------------------------------------------------
STRATEGY=${DEPLOY_STRATEGY:-recreate}
case "$STRATEGY" in recreate|bluegreen) ;; *) echo "DEPLOY_STRATEGY 只能是 bluegreen 或 recreate（当前 '${STRATEGY}'）" >&2; exit 2 ;; esac
[ "$MODE" != "finish-drain" ] || [ "$STRATEGY" = "bluegreen" ] || { echo "--finish-drain 只用于 DEPLOY_STRATEGY=bluegreen" >&2; exit 2; }
COLOR_STATE=$SECRETS_DIR/${PROJECT}.color
DRAIN_SECONDS=${BLUE_GREEN_DRAIN_SECONDS:-900}
case "$DRAIN_SECONDS" in ""|*[!0-9]*) echo "BLUE_GREEN_DRAIN_SECONDS 须为非负整数" >&2; exit 2 ;; esac
if [ "$STRATEGY" = "bluegreen" ]; then
  # 网关挂载的颜色目录（compose.yaml gateway 的 GATEWAY_COLOR_DIR）：绝对路径，部署脚本是唯一写入者
  GATEWAY_COLOR_DIR=${GATEWAY_COLOR_DIR:-$SECRETS_DIR/${PROJECT}.gateway-color}
  mkdir -p "$GATEWAY_COLOR_DIR"
  GATEWAY_COLOR_DIR=$(cd "$GATEWAY_COLOR_DIR" && pwd -P)
  export GATEWAY_COLOR_DIR
fi

# 发版 / 回滚与排空任务互斥（同一把 flock）：排空任务等发版结束后再按状态文件判断，不会停掉正在启动或刚复用的颜色
BG_LOCK=$SECRETS_DIR/${PROJECT}.bluegreen.lock
bg_lock() {
  exec 9>"$BG_LOCK"
  flock 9
}

bg_current() { # 当前在线颜色（blue | green；没有记录时为空）
  local c=""
  [ -f "$COLOR_STATE" ] && read -r c _ < "$COLOR_STATE"
  case "$c" in blue|green) echo "$c" ;; *) echo "" ;; esac
}
bg_other() { if [ "$1" = blue ]; then echo green; else echo blue; fi; }

# 颜色项目的 compose 命令：bg_dc 颜色 子命令…
bg_dc() {
  local c=$1; shift
  env SHOP_COLOR="$c" SHOP_APP_NETWORK="${PROJECT}_default" COMPOSE_FILE="${COMPOSE_FILE}:deploy/compose.color.yaml" \
    docker compose -p "${PROJECT}-$c" --profile app "$@"
}
bg_web_image() { # 颜色项目里 web 正在运行的镜像（未运行为空）
  local id
  id=$(bg_dc "$1" ps -q --status running web 2>/dev/null || true)
  [ -n "$id" ] && docker inspect -f '{{.Config.Image}}' "$id" 2>/dev/null || true
}
bg_buyer_image() {
  local id
  id=$(bg_dc "$1" ps -q --status running buyer-web 2>/dev/null || true)
  [ -n "$id" ] && docker inspect -f '{{.Config.Image}}' "$id" 2>/dev/null || true
}

# 写网关颜色文件：bg_write_color 当前颜色 上一个颜色 [预览令牌 预览颜色]（颜色可为空 = 不带后缀）。原子替换，随后 bg_reload_gateway
bg_write_color() {
  local cur=$1 prev=${2:-} tok=${3:-} pv=${4:-} f=$GATEWAY_COLOR_DIR/color.conf
  [ -n "$prev" ] || prev=$cur
  {
    echo "# 由 scripts/deploy-prod.sh 写入（$(date -u +%Y-%m-%dT%H:%M:%SZ)），不要手改：docs/runbook/blue-green.md"
    echo "# 当前颜色 ${cur:-无} · 上一个颜色 ${prev:-无}${tok:+ · 预览 $pv}"
    echo 'map $http_x_shop_preview $shop_sfx {'
    echo "    default \"${cur:+-$cur}\";"
    [ -z "$tok" ] || echo "    \"$tok\" \"-$pv\";"
    echo '}'
    echo 'map $http_x_shop_preview $shop_prev_sfx {'
    echo "    default \"${prev:+-$prev}\";"
    [ -z "$tok" ] || echo "    \"$tok\" \"-$pv\";"
    echo '}'
  } > "$f.tmp"
  chmod 644 "$f.tmp"
  mv -f "$f.tmp" "$f"
}
bg_reload_gateway() {
  "${DC[@]}" exec -T gateway nginx -t -q || { echo "网关配置校验失败（color.conf）：未 reload" >&2; return 1; }
  "${DC[@]}" exec -T gateway nginx -s reload
  sleep 2  # 新 worker 进程接管监听
}

# 网关只在首次启用蓝绿或前端端口变化时重建（挂载颜色目录、上游端口随镜像）；其余发版只 reload
bg_ensure_gateway() {
  local id src envs
  id=$("${DC[@]}" ps -q --status running gateway 2>/dev/null || true)
  if [ -n "$id" ]; then
    src=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/etc/nginx/shop-color"}}{{.Source}}{{end}}{{end}}' "$id")
    envs=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$id")
    if [ "$src" = "$GATEWAY_COLOR_DIR" ] && grep -qx "BUYER_WEB_PORT=${BUYER_WEB_PORT}" <<<"$envs" \
       && grep -qx "ADMIN_WEB_PORT=${ADMIN_WEB_PORT}" <<<"$envs"; then
      return 0
    fi
    echo "==> 网关重建（首次启用蓝绿或前端上游端口变化；连接中断几秒）"
  else
    echo "==> 启动网关"
  fi
  "${DC[@]}" up -d --no-build --no-deps --force-recreate gateway
  for _ in $(seq 1 30); do "${DC[@]}" exec -T gateway nginx -t -q >/dev/null 2>&1 && return 0; sleep 1; done
  echo "网关启动失败：docker compose logs gateway" >&2
  return 1
}

# 排空期结束后停掉上一个颜色：后台执行本脚本 --finish-drain（只有当前颜色与切换时间仍与安排时一致才动手，期间又发版或回滚则什么都不做）
bg_schedule_drain() {
  local old=$1 switch=$2 log=$SECRETS_DIR/${PROJECT}.drain.log args=()
  [ -n "$old" ] || return 0
  [ "$PROFILE" = "" ] || args+=(--profile "$PROFILE")
  nohup setsid bash -c 'sleep "$1"; shift; exec "$@"' _ "$DRAIN_SECONDS" scripts/deploy-prod.sh "${args[@]}" --finish-drain "$old" "$switch" \
    >>"$log" 2>&1 < /dev/null 9>&- &
  echo "上一个颜色 ${old} 保留 ${DRAIN_SECONDS} 秒（期间回滚只需切回：scripts/deploy-prod.sh --rollback <N−1>），之后自动停掉；日志 ${log}"
}

# 切流前失败的收尾：网关恢复只指向线上颜色（去掉预览），停掉待命颜色。待命颜色不论是新起的还是复用排空期的上一版都停：
# bg_release 开头已让原排空任务失效，不停就会一直占着内存（两色共存多约 3 GB）。回滚仍可用 --rollback 重新起
bg_abort() {
  local cur=$1 next=$2 why=$3
  echo "${why}：不切流，线上仍是 ${cur:-无}；停掉待命颜色 ${next}" >&2
  PREVIEW_HDR=()
  if [ -f "$GATEWAY_COLOR_DIR/color.conf" ]; then
    bg_write_color "$cur" "$cur"
    bg_reload_gateway >/dev/null 2>&1 || echo "  [WARN] 网关 reload 失败：color.conf 已恢复为 ${cur:-无}，网关下次 reload 或重建时生效" >&2
  fi
  bg_dc "$next" stop >/dev/null 2>&1 || true
}

# 蓝绿发布当前已设置的镜像（images_for）：deploy 与 rollback 共用。成功返回 0；失败时线上颜色不变（或已自动切回）
bg_release() {
  local cur next token switch
  bg_lock
  cur=$(bg_current)
  if [ -n "$cur" ]; then next=$(bg_other "$cur"); else next=blue; fi
  # 让之前安排的排空任务失效：它只在“当前颜色 + 切换时间”与安排时一致才停颜色，这里先把切换时间换掉
  # （否则上一次的排空到期时会把这次正在启动或复用的待命颜色停掉）
  [ -z "$cur" ] || echo "$cur $(date -u +%s)-release" > "$COLOR_STATE"
  export_gateway_ports
  [ -f "$GATEWAY_COLOR_DIR/color.conf" ] || bg_write_color "$cur" "$cur"

  if [ "$(bg_web_image "$next")" = "$SHOP_IMAGE" ] && [ "$(bg_buyer_image "$next")" = "$BUYER_WEB_IMAGE" ]; then
    echo "==> [${PROJECT}-${next}] 待命颜色已在运行同一版本（排空期内的上一版），直接复用"
  else
    echo "==> [${PROJECT}-${next}] 在待命颜色启动新版本（线上 ${cur:-无} 不受影响）"
    if ! bg_dc "$next" up -d --no-build --force-recreate --wait --wait-timeout 600 web buyer-web admin-web; then
      echo "待命颜色 ${next} 启动失败：线上不变。日志：docker compose -p ${PROJECT}-${next} logs --tail=200 web buyer-web" >&2
      bg_dc "$next" stop >/dev/null 2>&1 || true
      return 1
    fi
  fi
  XS_VERIFY_SERVICES=web verify_xs_credentials_mount bg_dc "$next" || { bg_abort "$cur" "$next" "待命颜色凭证挂载核对失败"; return 1; }

  bg_ensure_gateway || { bg_abort "$cur" "$next" "网关启动失败"; return 1; }
  token=$(openssl rand -hex 16)
  bg_write_color "$cur" "$cur" "$token" "$next"
  bg_reload_gateway || { bg_abort "$cur" "$next" "网关加载预览配置失败"; return 1; }
  echo "==> 预览：经网关对待命颜色 ${next} 就绪探针与只读冒烟（线上流量仍在 ${cur:-无}）"
  PREVIEW_HDR=(-H "X-Shop-Preview: $token")
  if ! { wait_healthz && smoke; }; then
    bg_abort "$cur" "$next" "预览冒烟失败"
    return 1
  fi
  PREVIEW_HDR=()

  echo "==> 切流：${cur:-无} → ${next}（nginx -s reload，不断开已有连接）"
  switch=$(date -u +%s)
  bg_write_color "$next" "$cur"
  # reload 失败时网关仍按旧配置把流量给 ${cur}：color.conf 改回去，按切流前失败收尾
  bg_reload_gateway || { bg_abort "$cur" "$next" "网关切流 reload 失败"; return 1; }
  echo "$next $switch" > "$COLOR_STATE"
  if ! { wait_healthz && smoke; }; then
    if [ -n "$cur" ] && [ -n "$(bg_web_image "$cur")" ]; then
      echo "切流后冒烟失败：切回 ${cur}" >&2
      bg_write_color "$cur" "$cur"; bg_reload_gateway || true
      echo "$cur $(date -u +%s)" > "$COLOR_STATE"
    fi
    return 1
  fi

  echo "==> 替换 worker（后台任务暂停约 2–3 分钟，不影响买家）"
  "${DC[@]}" up -d --no-build --no-deps --force-recreate worker
  XS_VERIFY_SERVICES=worker verify_xs_credentials_mount "${DC[@]}" || return 1
  # 从原地重建切到蓝绿的第一次：主项目里的旧应用容器已不接流量，删掉
  if [ -n "$("${DC[@]}" ps -aq web buyer-web admin-web 2>/dev/null)" ]; then
    echo "==> 删除主项目里原地重建方式留下的 web / buyer-web / admin-web"
    "${DC[@]}" rm -s -f web buyer-web admin-web >/dev/null
  fi
  bg_schedule_drain "$cur" "$switch"
}

if [ "$MODE" = "finish-drain" ]; then
  case "$DRAIN_COLOR" in blue|green) ;; *) echo "--finish-drain 颜色须为 blue 或 green" >&2; exit 2 ;; esac
  bg_lock
  read -r now_color now_switch < "$COLOR_STATE" 2>/dev/null || true
  if [ "${now_color:-}" = "$DRAIN_COLOR" ] || [ "${now_switch:-}" != "$DRAIN_SWITCH" ]; then
    echo "$(date -u +%FT%TZ) 排空结束：当前颜色 ${now_color:-无}（切换 ${now_switch:-无}）与安排时不同，${DRAIN_COLOR} 保持原样"
    exit 0
  fi
  bg_write_color "$now_color" "$now_color"
  bg_reload_gateway
  bg_dc "$DRAIN_COLOR" stop
  echo "$(date -u +%FT%TZ) 排空结束：已停掉 ${DRAIN_COLOR}，当前 ${now_color}"
  exit 0
fi

case "$MODE" in
  check)
    check_migrations
    [ "$REHEARSAL" = "0" ] || echo "彩排模式（PROD_REHEARSAL=1）：只接受测试凭证"
    echo "预检通过：${PROJECT}（未部署任何东西）"
    exit 0
    ;;
  rollback)
    images_for "$ROLLBACK_TAG"
    require_images
    echo "==> [${PROJECT}] 回滚应用到 ${ROLLBACK_TAG}（不执行迁移、不回滚数据库）"
    ROLLBACK_FROM=$(tail -n 1 "$RELEASES_FILE" 2>/dev/null || true)
    if [ "$STRATEGY" = "bluegreen" ]; then
      if bg_release; then
        record_rollback "$ROLLBACK_FROM" "$ROLLBACK_TAG"
        echo "回滚完成：${PROJECT} 现运行 ${ROLLBACK_TAG}（颜色 $(bg_current)）。在值班频道说明原因，3 个工作日内复盘（docs/runbook/oncall.md）"
        exit 0
      fi
      echo "蓝绿回滚失败（线上颜色未变或已切回）：按 docs/runbook/blue-green.md“故障处理”" >&2
      exit 1
    fi
    restart_app --no-deps
    if wait_healthz && smoke; then
      record_rollback "$ROLLBACK_FROM" "$ROLLBACK_TAG"
      echo "回滚完成：${PROJECT} 现运行 ${ROLLBACK_TAG}。在值班频道说明原因，3 个工作日内复盘（docs/runbook/oncall.md）"
      exit 0
    fi
    echo "回滚后冒烟失败：按 docs/runbook/incidents.md 处置" >&2
    exit 1
    ;;
esac

# --- deploy（版本已在开头核对） ---
TAG=$(git rev-parse --short=12 HEAD)  # 固定 12 位：与构建机 scripts/build-prod-images.sh 的标签一致（各机器缺省缩写长度可能不同）

check_migrations
images_for "$TAG"
if [ -n "${REGISTRY:-}" ] || [ "${NO_BUILD:-0}" = "1" ]; then
  require_images
else
  echo "==> [${PROJECT}] 构建镜像（标签 ${TAG}）"
  # 买家站镜像的构建参数取 STRIPE_PUBLISHABLE_KEY（compose.yaml buyer-web.build.args）
  "${DC[@]}" build migrate buyer-web admin-web
fi

echo "==> 启动依赖（MySQL、Redis、OpenSearch、MinIO；模拟服务不启动）"
"${DC[@]}" up -d --wait mysql redis
"${DC[@]}" up -d opensearch minio
# 小图服务（cn-#135）：拉不到镜像或起不来不阻断部署，网关会退回原图
"${DC[@]}" up -d imgproxy || echo "  [WARN] imgproxy 未启动：商品图暂时按原图加载" >&2
if [ "$PROFILE" = "cn" ] && [ "$REHEARSAL" = "1" ]; then
  # 模拟服务是 Node 标准库的小镜像，主机上缺了就地构建（不进 build → ship 流程）
  echo "==> 中国站彩排：启动中国渠道模拟服务（${CN_MOCKS[*]}）"
  for m in "${CN_MOCKS[@]}"; do
    docker image inspect "shop-${m}:local" >/dev/null 2>&1 || "${DC[@]}" build "$m"
  done
  "${DC[@]}" up -d --no-build "${CN_MOCKS[@]}"
  # 模拟服务没有健康检查：起来后观察 10 秒，仍在运行且没有重启过才算正常（私钥格式不对等会反复重启，验证机 2026-12-18 遇到）
  sleep 10
  for m in "${CN_MOCKS[@]}"; do
    id=$("${DC[@]}" ps -q "$m" 2>/dev/null || true)
    st=$([ -n "$id" ] && docker inspect -f '{{.State.Running}} {{.RestartCount}}' "$id" 2>/dev/null || true)
    if [ "$st" != "true 0" ]; then
      echo "模拟服务 ${m} 没有正常运行（运行/重启次数：${st:-未启动}）：应用未更新。日志：docker compose -p ${PROJECT} logs --tail=50 ${m}" >&2
      exit 1
    fi
  done
fi
ensure_report_user "${PROJECT}-mysql-1"

echo "==> 迁移"
if ! "${DC[@]}" run --rm migrate; then
  echo "迁移失败：应用未更新，旧版本继续服务。MySQL DDL 不可回滚，部分执行的迁移须先确认库状态（docs/runbook/release.md 第 4 节）" >&2
  exit 1
fi

if [ "$PROFILE" = "cn" ]; then
  # 中国站站点初始化（cn-#25）：启用 vsshop.2c、停用美国站与 B2B 身份、写站点参数；幂等，每次部署都跑，失败则中止（应用未更新）
  echo "==> 中国站站点初始化（scripts/cn/init-site.sh）"
  if ! bash scripts/cn/init-site.sh "$PROJECT" --profile app; then
    echo "站点初始化失败：应用未更新，旧版本继续服务。日志见上方输出" >&2
    exit 1
  fi
fi

echo "==> 可观测性（告警规则、联系点与看板随 lgtm 加载）"
# 先由部署用户建好：不存在时 Docker 会以 root 建出挂载目录，备份脚本就写不进“最后成功时间”指标，shop-backup-*-stale 误报
[ -z "${BACKUP_DIR:-}" ] || mkdir -p "$BACKUP_DIR/metrics"
"${DC[@]}" up -d --no-build --force-recreate lgtm alloy

if [ "$STRATEGY" = "bluegreen" ]; then
  echo "==> 蓝绿发布（不停服）"
  if bg_release; then RELEASE_OK=1; else RELEASE_OK=0; fi
else
  echo "==> 重启应用（原地重建：买家站中断约 3 分钟）"
  restart_app
  if wait_healthz && smoke; then RELEASE_OK=1; else RELEASE_OK=0; fi
fi

if [ "$RELEASE_OK" = 1 ]; then
  record_release "$TAG"
  if [ "$REHEARSAL" = "1" ]; then
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) ${TAG}" >> "$REHEARSAL_MARKER"
    echo "彩排部署完成：${PROJECT} ${TAG}（测试凭证，不会真实收款；已写彩排标记 ${REHEARSAL_MARKER}）。走查清单见 docs/runbook/prod-rehearsal.md"
  fi
  cleanup_images
  if [ "$PROFILE" = "b2b" ]; then
    echo "部署完成：${PROJECT} ${TAG}。B2B 部署档不对外开放 www：公网只读核对 ${PUBLIC_ADMIN_URL}/ 与 https://${SHOP_HOST_B2B_API}/healthz（docs/runbook/b2b-site.md）"
  else
    echo "部署完成：${PROJECT} ${TAG}。再对公网地址跑一次只读冒烟：scripts/ops/smoke.sh --buyer ${PUBLIC_BUYER_URL} --admin ${PUBLIC_ADMIN_URL} --open ${PUBLIC_OPEN_URL}"
  fi
  echo "观察 30 分钟（Grafana shop / 交易健康），见 docs/runbook/release.md 第 4 节"
  exit 0
fi
if [ "$STRATEGY" = "bluegreen" ]; then
  echo "蓝绿发布失败：${TAG}。线上仍是 $(bg_current)（未切流，或切流后冒烟失败已自动切回）；原因见上方输出，" >&2
  echo "  待命颜色日志：docker compose -p ${PROJECT}-<颜色> logs --tail=200 web buyer-web admin-web；docs/runbook/blue-green.md“故障处理”" >&2
  exit 1
fi
echo "部署后冒烟失败：${TAG}" >&2
rollback_hint "$TAG"
exit 1
