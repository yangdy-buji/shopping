#!/usr/bin/env bash
# 本机 Docker 部署 dev 或 staging（一期 AWS 就绪前）。合并到 main 后由自托管 runner 的 deploy-dev 工作流执行，
# 每周四由 deploy-staging 工作流部署 staging；也可手动执行。
# 流程：按当前提交构建镜像（标签 = git 短 sha，便于回滚）→ 执行迁移 → 重启 web / worker / 前端 / 网关 → 冒烟。
#
#   scripts/deploy-dev-local.sh                       # 部署当前检出的提交到 dev（通常先 git switch main && git pull）
#   OBS=1 scripts/deploy-dev-local.sh                 # 同时启动可观测性与告警（Grafana；staging 同样可用，端口见 env 文件）
#   DEPLOY_ENV=staging scripts/deploy-dev-local.sh    # 部署到 staging（在服务器 vs 上，端口 9000 / 9001，独立数据）：env 文件设了
#                                                     # DEPLOY_SSH_HOST 时自动转到 scripts/deploy-remote.sh（同步提交到 vs 后在 vs 上执行本脚本）
#   MOCKS_HOST=local scripts/deploy-dev-local.sh      # dev 的模拟服务临时改回本机（vs 宕机时；长期切回写 ~/.config/yuanyuan/dev.local.env）
#   SHOP_DOMAIN_MODE=1 DEPLOY_ENV=staging scripts/deploy-dev-local.sh   # 另开域名方式 www.staging.{base} 等（docs/runbook/domains.md）
#
# 环境差异只在 deploy/env/{dev,staging}.env（compose 项目名、端口、SHOP_ENV），不放密钥。
# 生产不用本脚本：scripts/deploy-prod.sh（只手动触发，deploy-prod 工作流；docs/runbook/prod-docker.md）。
# 回滚见 docs/runbook/rollback.md。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

# staging（含中国站 cn-staging，cn-#50）部署前核对全量门禁（分层门禁，platform-spi #930）：要部署的提交须已全量通过（等于或是 last-green 的祖先），否则拒绝并提示
# 先跑 scripts/ci/nightly-full.sh --now；SHOP_SKIP_FULL_GATE_CHECK=1 显式跳过（记日志）。在转到 deploy-remote.sh 之前核对；vs 上那一侧
# （SHOP_REMOTE_DEPLOY=1）与取到门禁锁后 exec 回来的这一次（SHOP_GATE_LOCK_HELD=1）不再核对。dev 部署不核对。
if { [ "${DEPLOY_ENV:-dev}" = staging ] || [ "${DEPLOY_ENV:-dev}" = cn-staging ]; } && [ "${SHOP_REMOTE_DEPLOY:-}" != 1 ] && [ "${SHOP_GATE_LOCK_HELD:-}" != 1 ] \
  && [ "${SHOP_FULL_GATE_CHECKED:-}" != 1 ]; then
  bash scripts/lib/full-gate-check.sh HEAD || exit 1
  export SHOP_FULL_GATE_CHECKED=1
fi

# 部署主机不是本机的环境（staging 在 vs 上，platform-spi #920）：env 文件的 DEPLOY_SSH_HOST 非空时转到 deploy-remote.sh——把当前提交推到
# 该主机的部署目录，再经 ssh 在那里执行本脚本（SHOP_REMOTE_DEPLOY=1）。远端构建不占本机内存，所以在取本机门禁锁之前转出
if [ "${SHOP_REMOTE_DEPLOY:-}" != "1" ] && [ -f "deploy/env/${DEPLOY_ENV:-dev}.env" ] \
  && grep -q '^DEPLOY_SSH_HOST=.' "deploy/env/${DEPLOY_ENV:-dev}.env"; then
  exec bash scripts/deploy-remote.sh "${DEPLOY_ENV:-dev}" deploy
fi

# 本机门禁锁：镜像构建与门禁（全量 mvn verify）同时跑会让 Colima VM OOM，部署全程持有与门禁包装脚本相同的
# mkdir 锁（默认 /tmp/shop-spi-gate.lock，SHOP_GATE_LOCK 可改）。等锁在 scripts/lib/gate-lock-wait.sh 的进程名下进行，
# 取到后 exec 回本脚本（pid 不变）；为什么不能在本脚本进程名下等（会与门禁互等）见该文件开头注释。
# 没有门禁的机器上锁目录不存在，立即取到。退出（含 INT / TERM）时只释放自己持有的锁。
# env 文件的 DEPLOY_GATE_LOCK 指定锁目录（中国站 staging 在 m6 上与 m6 门禁共用 ~/gate/lock，cn-#50）；调用方已设 SHOP_GATE_LOCK 的优先
if [ -z "${SHOP_GATE_LOCK:-}" ] && [ -f "deploy/env/${DEPLOY_ENV:-dev}.env" ]; then
  _lock=$(sed -n 's/^DEPLOY_GATE_LOCK=//p' "deploy/env/${DEPLOY_ENV:-dev}.env" | tail -n 1)
  if [ -n "$_lock" ]; then
    case "$_lock" in "~/"*) _lock="$HOME/${_lock#\~/}" ;; esac
    mkdir -p "$(dirname "$_lock")"
    export SHOP_GATE_LOCK=$_lock
  fi
  unset _lock
fi
if [ "${SHOP_GATE_LOCK_HELD:-}" != "1" ]; then
  exec bash scripts/lib/gate-lock-wait.sh scripts/deploy-dev-local.sh "$@"
fi
release_gate_lock() {
  local l=${SHOP_GATE_LOCK:-/tmp/shop-spi-gate.lock}
  [ "$(cat "$l/pid" 2>/dev/null)" = "$$" ] && rm -rf "$l"
  return 0
}
trap 'cleanup_internal_maven 2>/dev/null || true; release_gate_lock' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

DEPLOY_ENV=${DEPLOY_ENV:-dev}
if [ "$DEPLOY_ENV" = "prod" ]; then
  # 生产不自动生成 webhook 等第三方密钥、不启动模拟服务、部署前校验 live 密钥：走专用脚本
  echo "生产请用 scripts/deploy-prod.sh（docs/runbook/prod-docker.md）" >&2
  exit 2
fi
ENV_FILE=deploy/env/${DEPLOY_ENV}.env
[ -f "$ENV_FILE" ] || { echo "未知环境 ${DEPLOY_ENV}：缺少 ${ENV_FILE}" >&2; exit 2; }
# 调用方临时指定的模拟服务位置（如 MOCKS_HOST=local）优先于 env 文件与本机覆盖
CALLER_MOCKS_HOST=${MOCKS_HOST-}
set -a
# shellcheck source=/dev/null
. "$ENV_FILE"
set +a
# 密钥与初始管理员密码：首次部署时生成，存在仓库外（本机手动部署与自托管 runner 共用同一份）
SECRETS_DIR=${SHOP_SECRETS_DIR:-$HOME/.config/yuanyuan}
SECRETS_FILE=$SECRETS_DIR/${DEPLOY_ENV}.secrets
# 已部署版本记录（每行一个标签，最新在末尾）：镜像清理保留每个环境最近两次部署的标签（当前 N 与回滚用的 N−1），
# 回滚与回滚演练从这里取 N−1（docs/runbook/release.md、scripts/ops/rollback-drill.sh）
export RELEASES_FILE=$SECRETS_DIR/${DEPLOY_ENV}.releases
# shellcheck source=lib/deploy-common.sh
. scripts/lib/deploy-common.sh
# 仓库外的本机覆盖 <SECRETS_DIR>/<环境>.local.env（如 vs 宕机时 MOCKS_HOST=local；platform-spi #920）
load_local_overrides "$DEPLOY_ENV"
# MTL 配置中心下发 secrets 文件（MTL_CONFIG_MODE；staging 试点为 shadow，docs/runbook/mtl-config.md）
# shellcheck source=lib/mtl-config.sh
. scripts/lib/mtl-config.sh
mtl_sync_config "$DEPLOY_ENV"

if [ ! -f "$SECRETS_FILE" ]; then
  mkdir -p "$SECRETS_DIR" && chmod 700 "$SECRETS_DIR"
  umask 077
  {
    echo "SHOP_DATA_KEY=$(openssl rand -base64 32)"
    echo "SHOP_HMAC_KEY=$(openssl rand -base64 32)"
    echo "BOOTSTRAP_ADMIN_EMAIL=admin@example.test"
    echo "BOOTSTRAP_ADMIN_PASSWORD=$(openssl rand -base64 18 | tr -d '/+=' | cut -c1-20)"
  } > "$SECRETS_FILE"
  echo "已生成 ${DEPLOY_ENV} 的密钥与初始管理员密码：${SECRETS_FILE}（管理后台首次登录用其中的邮箱与密码，并绑定 TOTP）"
fi
# 后加入的密钥：已有的 secrets 文件缺哪项补哪项（只追加，不改已有值）
if ! grep -q '^MINIO_ROOT_USER=' "$SECRETS_FILE"; then
  ensure_secret MINIO_ROOT_USER "shop-${DEPLOY_ENV}" "${DEPLOY_ENV} 的对象存储（MinIO）用户"
  ensure_secret MINIO_ROOT_PASSWORD "$(openssl rand -base64 24 | tr -d '/+=' | cut -c1-32)" "${DEPLOY_ENV} 的对象存储（MinIO）密码"
fi
# stripe-mock 阶段的 webhook 签名密钥（演示脚本据此自签 payment_intent.succeeded）；切换真实 Stripe 测试环境时改为
# stripe listen / Dashboard 给出的 whsec_…，并同时设 STRIPE_BASE_URL 与 STRIPE_API_KEY（docs/runbook/stripe-test-mode.md）
ensure_secret STRIPE_WEBHOOK_SECRET "whsec_$(openssl rand -hex 24)" "${DEPLOY_ENV} 的 Stripe webhook 签名密钥"
# easypost-mock 阶段的 webhook 签名密钥（模拟服务据此给轨迹 webhook 签名，后端据此验签）；切换真实 EasyPost 测试环境时
# 改为创建 webhook 时设置的 webhook_secret，并同时设 EASYPOST_BASE_URL 与 EASYPOST_API_KEY（docs/runbook/easypost-test-mode.md）
ensure_secret EASYPOST_WEBHOOK_SECRET "$(openssl rand -hex 32)" "${DEPLOY_ENV} 的 EasyPost webhook 签名密钥"
# 外部客服工具通用桩的共享密钥（webhook 与侧栏请求 HMAC 验签）；选定 Gorgias / Zendesk 后改为对应工具的密钥（迭代 3 决定 #3）
ensure_secret SUPPORT_TOOL_STUB_SECRET "$(openssl rand -hex 32)" "${DEPLOY_ENV} 的客服工具桩共享密钥"
ensure_secret BUYER_REVALIDATE_SECRET "$(openssl rand -hex 32)" "${DEPLOY_ENV} 的买家站缓存失效共享密钥"
ensure_secret GROWTH_RENDER_KEY "$(openssl rand -hex 32)" "${DEPLOY_ENV} 的帖子模板出图签名密钥（后端与买家站共享，平台 SPI G2）"
# 报表只读账号（staging 与 prod 一致，#389）：env 文件设置了 REPORT_DB_USERNAME 的环境才需要密码；dev 不设，复用主数据源
# 中国站（env 文件 SHOP_SITE=cn，cn-#50）：阿里云短信模拟服务的 AccessKey（随机模拟值，不是阿里云凭证），后端经 SHOP_SECRET_<shop.env>_ALIYUN_SMS_* 读取
if [ "${SHOP_SITE:-us}" = cn ]; then
  SMS_SECRET_PREFIX="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_ALIYUN_SMS"
  ensure_secret "${SMS_SECRET_PREFIX}_ACCESS_KEY_ID" "mock$(rand_alnum 16)" "${DEPLOY_ENV} 的短信模拟服务 AccessKeyId"
  ensure_secret "${SMS_SECRET_PREFIX}_ACCESS_KEY_SECRET" "$(rand_alnum 30)" "${DEPLOY_ENV} 的短信模拟服务 AccessKeySecret"
  # 快递鸟模拟服务的 ApiKey（C5-1b）：后端连接 kdniao-sf 经 SHOP_SECRET_<shop.env>_KDNIAO_API_KEY 读取，模拟服务用它验签与给推送签名
  KDNIAO_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_KDNIAO_API_KEY"
  ensure_secret "$KDNIAO_SECRET" "mock$(rand_alnum 28)" "${DEPLOY_ENV} 的快递鸟模拟服务 ApiKey"
  # 微信支付模拟服务（C5-1c1）：商户密钥对（私钥给后端签请求，公钥由此导出给模拟服务验签）、平台密钥对（私钥只给模拟服务、不带 SHOP_SECRET_ 前缀，
  # 公钥给后端验应答与回调）、APIv3 密钥（32 位，回调加密）、小程序 AppSecret。密钥是单行 Base64 DER（私钥 PKCS#8、公钥 SPKI），接入包与模拟服务都认
  WXP_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_WECHATPAY"
  ensure_secret "${WXP_SECRET}_MERCHANT_PRIVATE_KEY" "$(rsa_private_der_b64)" "${DEPLOY_ENV} 的微信支付模拟商户私钥"
  if ! grep -q '^WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY=' "$SECRETS_FILE"; then
    _wxp_platform=$(rsa_private_der_b64)
    ensure_secret WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY "$_wxp_platform" "${DEPLOY_ENV} 的微信支付模拟服务平台私钥"
    sed -i.bak "/^${WXP_SECRET}_PUBLIC_KEY=/d" "$SECRETS_FILE" && rm -f "$SECRETS_FILE.bak"
    ensure_secret "${WXP_SECRET}_PUBLIC_KEY" "$(rsa_public_der_b64 "$_wxp_platform")" "${DEPLOY_ENV} 的微信支付模拟平台公钥"
    unset _wxp_platform
  fi
  ensure_secret "${WXP_SECRET}_API_V3_KEY" "$(rand_alnum 32)" "${DEPLOY_ENV} 的微信支付模拟 APIv3 密钥"
  ensure_secret "${WXP_SECRET}_MP_APP_SECRET" "$(rand_alnum 32)" "${DEPLOY_ENV} 的微信小程序模拟 AppSecret"
  # 支付宝模拟服务（C5-1c2）：应用密钥对（私钥给后端签请求，公钥由此导出给模拟服务验签）、支付宝密钥对（私钥只给模拟服务、不带 SHOP_SECRET_ 前缀，
  # 公钥给后端验应答与异步通知）。单行 Base64 DER
  ALI_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_ALIPAY"
  ensure_secret "${ALI_SECRET}_APP_PRIVATE_KEY" "$(rsa_private_der_b64)" "${DEPLOY_ENV} 的支付宝模拟应用私钥"
  if ! grep -q '^ALIPAY_MOCK_PRIVATE_KEY=' "$SECRETS_FILE"; then
    _ali_platform=$(rsa_private_der_b64)
    ensure_secret ALIPAY_MOCK_PRIVATE_KEY "$_ali_platform" "${DEPLOY_ENV} 的支付宝模拟服务私钥"
    sed -i.bak "/^${ALI_SECRET}_PUBLIC_KEY=/d" "$SECRETS_FILE" && rm -f "$SECRETS_FILE.bak"
    ensure_secret "${ALI_SECRET}_PUBLIC_KEY" "$(rsa_public_der_b64 "$_ali_platform")" "${DEPLOY_ENV} 的支付宝模拟公钥"
    unset _ali_platform
  fi
  # 诺诺模拟服务（C5-1d）：appKey / appSecret，后端连接 nuonuo-main 经 SHOP_SECRET_<shop.env>_NUONUO_APP_KEY / _APP_SECRET 读取，模拟服务用它核对签名
  NN_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_NUONUO"
  ensure_secret "${NN_SECRET}_APP_KEY" "mock$(rand_alnum 12)" "${DEPLOY_ENV} 的诺诺模拟服务 appKey"
  ensure_secret "${NN_SECRET}_APP_SECRET" "$(rand_alnum 32)" "${DEPLOY_ENV} 的诺诺模拟服务 appSecret"
fi
if [ -n "${REPORT_DB_USERNAME:-}" ]; then
  ensure_secret REPORT_DB_PASSWORD "$(rand_alnum 32)" "${DEPLOY_ENV} 的报表只读账号 ${REPORT_DB_USERNAME} 密码"
fi
set -a
# shellcheck source=/dev/null
. "$SECRETS_FILE"
set +a
# 业务包凭证 SHOP_SECRET_*：过滤成 env 文件经 compose env_file 注入后端（docs/runbook/spi-plugins.md）
export_spi_secrets "$DEPLOY_ENV"
if [ "${SHOP_SITE:-us}" = cn ]; then
  _id="${SMS_SECRET_PREFIX}_ACCESS_KEY_ID" _sec="${SMS_SECRET_PREFIX}_ACCESS_KEY_SECRET"
  export ALIYUN_SMS_MOCK_ACCESS_KEY_ID="${!_id}" ALIYUN_SMS_MOCK_ACCESS_KEY_SECRET="${!_sec}"
  export KDNIAO_MOCK_API_KEY="${!KDNIAO_SECRET}"
  _mk="${WXP_SECRET}_MERCHANT_PRIVATE_KEY" _v3="${WXP_SECRET}_API_V3_KEY" _mp="${WXP_SECRET}_MP_APP_SECRET"
  WECHATPAY_MOCK_MERCHANT_PUBLIC_KEY="$(rsa_public_der_b64 "${!_mk}")"
  export WECHATPAY_MOCK_MERCHANT_PUBLIC_KEY WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY
  export WECHATPAY_MOCK_API_V3_KEY="${!_v3}" WECHATPAY_MOCK_MP_APP_SECRET="${!_mp}"
  # 小程序登录（cn-#59）：后端换 openid 与手机号也走 wechatpay-mock，AppSecret 与模拟服务同一个
  export WECHAT_MP_APP_SECRET="${!_mp}"
  _ak="${ALI_SECRET}_APP_PRIVATE_KEY"
  ALIPAY_MOCK_APP_PUBLIC_KEY="$(rsa_public_der_b64 "${!_ak}")"
  export ALIPAY_MOCK_APP_PUBLIC_KEY ALIPAY_MOCK_PRIVATE_KEY
  _nk="${NN_SECRET}_APP_KEY" _ns="${NN_SECRET}_APP_SECRET"
  export NUONUO_MOCK_APP_KEY="${!_nk}" NUONUO_MOCK_APP_SECRET="${!_ns}"
  unset _id _sec _mk _v3 _mp _ak _nk _ns
fi
# B2B 发信经 xs（b2b-#40）：Nacos 凭证文件与 Pandora 开关；SAR 暂存进镜像构建上下文
export_xs_credentials "$DEPLOY_ENV"
scripts/stage-pandora-sar.sh
[ -n "$CALLER_MOCKS_HOST" ] && export MOCKS_HOST=$CALLER_MOCKS_HOST
# 模拟服务位置（platform-spi #920）：MOCKS_HOST 为主机名时在 MOCKS_DOCKER_HOST 上起（dev → vs），后端经主机名访问
derive_mocks

# 告警（docs/runbook/alerting.md）：邮件发到 ALERT_EMAIL_TO（默认 alert@voyageseekllc.com）；secrets 文件配置了 GF_SMTP_HOST 等时
# 经外部 SMTP 外发，否则投递到本环境 Mailpit；配置了 ALERT_WEBHOOK_URL 时同时发 webhook。地址与凭证视同密钥，只放在 secrets 文件
configure_alerting
# 域名方式（可选，SHOP_DOMAIN_MODE=1；docs/runbook/domains.md）：推导主机名与公网地址，网关追加域名虚拟主机。
# 缺省不开启：dev / staging 保持 localhost 端口方式，冒烟与 easypost-mock 回调依赖的旧端口始终保留（GATEWAY_LEGACY_PORTS=1）
derive_domains
print_domains
# 浏览器经主机名访问（staging 在 vs 上：SHOP_PUBLIC_HOST）：localhost 地址换成主机名，相关端口监听全部网卡
derive_public_host

TAG=$(git rev-parse --short HEAD)
if [ -n "$(git status --porcelain)" ]; then
  TAG="$TAG-dirty"
  echo "警告：工作区有未提交的改动，镜像标签为 ${TAG}" >&2
fi

export SHOP_IMAGE=shop-app:$TAG
# 买家站镜像按语言区分（中国站 zh-CN 构建，cn-#50），同一台机器上两站的镜像不会互相顶替
BUYER_WEB_SUFFIX=$(printf '%s' "${SHOP_SITE_LOCALE:-}" | tr '[:upper:]' '[:lower:]')
export BUYER_WEB_IMAGE=shop-buyer-web${BUYER_WEB_SUFFIX:+-$BUYER_WEB_SUFFIX}:$TAG
export ADMIN_WEB_IMAGE=shop-admin-web:$TAG

PROFILES=(--profile app)
if [ "${OBS:-0}" = "1" ]; then
  PROFILES+=(--profile obs)
  export OTEL_SDK_DISABLED=false
elif docker ps --format '{{.Names}}' | grep -qx "${COMPOSE_PROJECT_NAME}-lgtm-1"; then
  # 之前用 OBS=1 起过可观测性：普通部署（合并自动部署、每周 staging 发布）不停它，链路导出也保持开启
  export OTEL_SDK_DISABLED=false
fi

# record_release、cleanup_images、reclaim_vm_disk 见 scripts/lib/deploy-common.sh

echo "==> [${DEPLOY_ENV}] 构建镜像（标签 ${TAG}，compose 项目 ${COMPOSE_PROJECT_NAME}）"
# easypost-mock、paypal-mock、claude-mock、posthog-mock、trend-mock、cj-mock、ayrshare-mock、zernio-mock 是本仓库构建的镜像（不同于拉取的 stripe-mock）：随部署重建，server.mjs 的改动才会生效
# 构建期暂停同机 staging（platform-spi #387）：镜像构建（容器内 mvn package 与前端构建并行）峰值内存大，staging 全套在跑时
# Colima VM 会 OOM（exit 137）。只在部署 dev 时暂停正在运行的 shop-staging-* 容器，构建结束（含失败退出）立即恢复；
# PAUSE_STAGING_DURING_BUILD=0 关闭。
PAUSED_STAGING=""
resume_staging() {
  if [ -n "$PAUSED_STAGING" ]; then
    echo "$PAUSED_STAGING" | xargs docker start >/dev/null 2>&1 || true
    PAUSED_STAGING=""
  fi
}
if [ "$DEPLOY_ENV" = "dev" ] && [ "${PAUSE_STAGING_DURING_BUILD:-1}" = "1" ]; then
  PAUSED_STAGING=$(docker ps --filter name=shop-staging- --format '{{.Names}}' || true)
  if [ -n "$PAUSED_STAGING" ]; then
    trap 'cleanup_internal_maven 2>/dev/null || true; resume_staging; release_gate_lock' EXIT
    echo "==> 构建期暂停 staging（$(echo "$PAUSED_STAGING" | wc -l | tr -d ' ') 个容器）"
    echo "$PAUSED_STAGING" | xargs docker stop >/dev/null
  fi
fi
BUILT_MOCKS=(easypost-mock paypal-mock claude-mock posthog-mock trend-mock cj-mock ayrshare-mock zernio-mock)
ALL_MOCKS=(stripe-mock "${BUILT_MOCKS[@]}")
MOCK_PROFILE=mocks
if [ "${SHOP_SITE:-us}" = cn ]; then
  # 中国站只起中国渠道的模拟服务（profile cn-mocks，cn-#50）；不支持远端模拟服务
  BUILT_MOCKS=(aliyun-sms-mock kdniao-mock wechatpay-mock alipay-mock nuonuo-mock)
  ALL_MOCKS=("${BUILT_MOCKS[@]}")
  MOCK_PROFILE=cn-mocks
  [ "$MOCKS_REMOTE" = "1" ] && { echo "中国站部署不支持 MOCKS_HOST 远端模拟服务" >&2; exit 2; }
fi
# 已切到真实测试环境的 Stripe / EasyPost / PayPal 不再构建与启动模拟服务（deploy-common.sh prune_switched_mocks）
prune_switched_mocks
# 内部 Maven 构件：secrets 有 GHPKG_TOKEN 时改从 GitHub Packages 取（解析不到 repo.yangdy.com 的主机），构建后删除生成的设置文件
if [ -z "${GHPKG_TOKEN:-}" ] && [ ! -s "$INTERNAL_MAVEN_SETTINGS" ] && ! internal_maven_resolvable; then
  echo "解析不到内部 Maven 仓库 ${INTERNAL_MAVEN_HOST:-repo.yangdy.com}，后端镜像构建会失败：在 ${SECRETS_FILE} 配 GHPKG_TOKEN（docs/runbook/github-packages-maven.md“部署主机”）" >&2
  exit 3
fi
prepare_internal_maven
if [ "$MOCKS_REMOTE" = "1" ]; then
  # 模拟服务在 MOCKS_DOCKER_HOST 上（dev → vs，compose 项目 MOCKS_PROJECT）：镜像在那台机器上构建，本机只构建应用镜像
  docker compose "${PROFILES[@]}" build migrate buyer-web admin-web
else
  # 按服务启用模拟服务的 profile（compose.yaml 里每个模拟服务另带同名 profile）：整组启用 $MOCK_PROFILE 时，
  # 后端的 depends_on（required: false）会把 prune_switched_mocks 跳过的模拟服务重新拉起
  for m in ${ALL_MOCKS[@]+"${ALL_MOCKS[@]}"}; do PROFILES+=(--profile "$m"); done
  docker compose "${PROFILES[@]}" build migrate buyer-web admin-web "${BUILT_MOCKS[@]}"
fi
cleanup_internal_maven
resume_staging

if [ "$MOCKS_REMOTE" = "1" ]; then
  echo "==> 远端模拟服务（${MOCKS_DOCKER_HOST}，compose 项目 ${MOCKS_PROJECT}，后端经 ${MOCKS_HOST} 访问）"
  if ! DOCKER_HOST=$MOCKS_DOCKER_HOST docker info >/dev/null 2>&1; then
    echo "模拟服务主机 ${MOCKS_DOCKER_HOST} 不可达。临时改回本机：MOCKS_HOST=local scripts/deploy-dev-local.sh；" \
      "长期切回：echo MOCKS_HOST=local >> ${SECRETS_DIR}/${DEPLOY_ENV}.local.env（docs/runbook/vs-server.md“回退”）" >&2
    exit 1
  fi
  mocks_remote_compose build "${BUILT_MOCKS[@]}"
  mocks_remote_compose up -d "${ALL_MOCKS[@]}"
fi

echo "==> 启动依赖并执行迁移"
if [ "$MOCKS_REMOTE" = "1" ]; then
  docker compose up -d mysql redis opensearch mailpit minio
else
  docker compose --profile "$MOCK_PROFILE" up -d mysql redis opensearch mailpit minio "${ALL_MOCKS[@]}"
fi
docker compose "${PROFILES[@]}" run --rm migrate
if [ "${SHOP_SITE:-us}" = cn ]; then
  # 中国站站点初始化（cn-#25）：启用 vsshop.2c、停用美国站与 B2B 身份、写站点参数；每次部署都跑（幂等），失败则中止部署
  echo "==> 中国站站点初始化（scripts/cn/init-site.sh）"
  bash scripts/cn/init-site.sh "$COMPOSE_PROJECT_NAME" "${PROFILES[@]}"
fi
if [ -n "${REPORT_DB_USERNAME:-}" ]; then
  echo "==> 报表只读账号 ${REPORT_DB_USERNAME}（幂等创建并同步密码）"
  ensure_report_user "${COMPOSE_PROJECT_NAME}-mysql-1"
fi

if [ "${OBS:-0}" = "1" ]; then
  # 先起采集端，应用启动后的第一批链路就能送达。告警规则、看板与 alloy 配置是单文件挂载（更新换 inode，内容变化
  # 也不触发重建），强制重建才能加载新版本；数据在 lgtm-data 卷里，不丢
  docker compose "${PROFILES[@]}" up -d --no-build --force-recreate lgtm alloy
fi

echo "==> 重启应用"
export_gateway_ports
docker compose "${PROFILES[@]}" up -d --no-build web worker buyer-web admin-web
# 网关配置是单文件挂载：git 更新文件会换 inode，运行中的容器仍看到旧文件（nginx -s reload 读不到新配置），
# 内容变化也不会触发 compose 重建，所以每次部署强制重建网关（无状态，秒级）
docker compose "${PROFILES[@]}" up -d --no-build --force-recreate gateway
# B2B 发信经 xs（b2b-#40 评审 M4）：挂了 Nacos 凭证时核对容器里读得到
verify_xs_credentials_mount docker compose "${PROFILES[@]}" || exit 1

echo "==> 冒烟"
for _ in $(seq 1 30); do
  if curl -fs "http://localhost:${BUYER_PORT}/healthz" >/dev/null && curl -fs "http://localhost:${BUYER_PORT}/" >/dev/null \
    && curl -fs "http://localhost:${ADMIN_PORT}/" >/dev/null \
    && curl -fs "http://localhost:${BUYER_PORT}/.well-known/agent-skills.json" >/dev/null; then
    echo "部署完成：${DEPLOY_ENV} ${TAG}  买家站 http://localhost:${BUYER_PORT}  管理后台 http://localhost:${ADMIN_PORT}"
    record_release "$TAG"
    cleanup_images
    reclaim_vm_disk
    exit 0
  fi
  sleep 5
done
echo "冒烟失败，查看日志：COMPOSE_PROJECT_NAME=${COMPOSE_PROJECT_NAME} docker compose --profile app logs --tail=200 web buyer-web gateway" >&2
exit 1
