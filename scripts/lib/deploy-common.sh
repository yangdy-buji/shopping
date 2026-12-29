# shellcheck shell=bash
# 部署脚本公共函数（scripts/deploy-dev-local.sh 与 scripts/deploy-prod.sh 共用）。由调用方 source；调用前须设置：
#   SECRETS_DIR    仓库外的密钥目录（默认 ~/.config/yuanyuan）
#   SECRETS_FILE   本环境 secrets 文件
#   RELEASES_FILE  本环境已部署版本记录（每行一个标签，最新在末尾）

# 内部随机密钥：secrets 文件缺哪项补哪项（只追加，不改已有值）。用法：ensure_secret KEY "值" "说明"
# secrets 文件由 MTL 配置中心下发（MTL_CONFIG_REQUIRED=1，scripts/lib/mtl-config.sh 的 enforce 模式）时不追加：
# 本机追加的值下次下发就会被覆盖，所以缺项直接报错，须先在 MTL 录入后重新部署。
ensure_secret() {
  local key=$1 value=$2 desc=${3:-$1}
  if ! grep -q "^${key}=" "$SECRETS_FILE" 2>/dev/null; then
    if [ "${MTL_CONFIG_REQUIRED:-}" = 1 ]; then
      echo "错误：secrets 文件由 MTL 配置中心下发，缺少 ${key}（${desc}）：请先在 MTL 的 ${DEPLOY_ENV:-本} 环境录入后重新部署" >&2
      return 1
    fi
    (umask 077; echo "${key}=${value}" >> "$SECRETS_FILE")
    echo "已生成 ${desc}：${SECRETS_FILE}（${key}）"
  fi
}

# 报表只读例外的同库只读账号 shop_report（迭代 4 #20；staging 自一期收尾切片 O #389 起同样创建）：
# 幂等创建并与 secrets 中的 REPORT_DB_PASSWORD 同步、只授 SELECT。SQL 经 stdin 传入，密码不出现在进程参数里；
# root 密码取 MySQL 容器自身的 MYSQL_ROOT_PASSWORD 环境变量。用法：ensure_report_user <mysql 容器名>
ensure_report_user() {
  local container=$1
  [ -n "${REPORT_DB_PASSWORD:-}" ] || { echo "缺少 REPORT_DB_PASSWORD（secrets 文件）" >&2; return 1; }
  docker exec -i "$container" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot' <<SQL
CREATE USER IF NOT EXISTS 'shop_report'@'%' IDENTIFIED BY '${REPORT_DB_PASSWORD}';
ALTER USER 'shop_report'@'%' IDENTIFIED BY '${REPORT_DB_PASSWORD}';
GRANT SELECT ON shop.* TO 'shop_report'@'%';
SQL
}

rand_b64() { openssl rand -base64 "$1"; }
# 只含字母数字（可安全放进 SQL 字面量与 URL）
rand_alnum() { openssl rand -base64 $(($1 * 2)) | tr -d '/+=\n' | cut -c1-"$1"; }
# RSA 2048 私钥（PKCS#8 DER）与其公钥（SubjectPublicKeyInfo DER）的单行 Base64：可以直接 source、可以进 compose env_file（中国站支付模拟服务用）
# 私钥一律转成 PKCS#8：OpenSSL 3.0（Ubuntu 22.04）的 genpkey -outform DER 输出 PKCS#1，模拟服务（Node）与接入包只认 PKCS#8（cn-trial 验证发现）
rsa_private_der_b64() { openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\n'; }
rsa_public_der_b64() { printf '%s' "$1" | base64 -d | openssl pkey -inform DER -pubout -outform DER | base64 | tr -d '\n'; }

# 中国站（SHOP_SITE=cn，cn-#50）中国渠道模拟服务（profile cn-mocks）的模拟凭证：阿里云短信、快递鸟、微信支付、支付宝、诺诺。
# 全是随机生成的模拟值（不是任何服务商的凭证），首次部署写入 $SECRETS_FILE，之后不变。dev / staging（deploy-dev-local.sh）与
# 中国站生产彩排（deploy-prod.sh --profile cn，PROD_REHEARSAL=1）共用。用法：ensure_cn_mock_secrets <环境名，只用于说明文字>
ensure_cn_mock_secrets() {
  local label=$1
  SMS_SECRET_PREFIX="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_ALIYUN_SMS"
  ensure_secret "${SMS_SECRET_PREFIX}_ACCESS_KEY_ID" "mock$(rand_alnum 16)" "${label} 的短信模拟服务 AccessKeyId"
  ensure_secret "${SMS_SECRET_PREFIX}_ACCESS_KEY_SECRET" "$(rand_alnum 30)" "${label} 的短信模拟服务 AccessKeySecret"
  # 快递鸟模拟服务的 ApiKey（C5-1b）：后端连接 kdniao-sf 经 SHOP_SECRET_<shop.env>_KDNIAO_API_KEY 读取，模拟服务用它验签与给推送签名
  KDNIAO_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_KDNIAO_API_KEY"
  ensure_secret "$KDNIAO_SECRET" "mock$(rand_alnum 28)" "${label} 的快递鸟模拟服务 ApiKey"
  # 微信支付模拟服务（C5-1c1）：商户密钥对（私钥给后端签请求，公钥由此导出给模拟服务验签）、平台密钥对（私钥只给模拟服务、不带 SHOP_SECRET_ 前缀，
  # 公钥给后端验应答与回调）、APIv3 密钥（32 位，回调加密）、小程序 AppSecret。密钥是单行 Base64 DER（私钥 PKCS#8、公钥 SPKI），接入包与模拟服务都认
  WXP_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_WECHATPAY"
  ensure_secret "${WXP_SECRET}_MERCHANT_PRIVATE_KEY" "$(rsa_private_der_b64)" "${label} 的微信支付模拟商户私钥"
  if ! grep -q '^WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY=' "$SECRETS_FILE"; then
    _wxp_platform=$(rsa_private_der_b64)
    ensure_secret WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY "$_wxp_platform" "${label} 的微信支付模拟服务平台私钥"
    sed -i.bak "/^${WXP_SECRET}_PUBLIC_KEY=/d" "$SECRETS_FILE" && rm -f "$SECRETS_FILE.bak"
    ensure_secret "${WXP_SECRET}_PUBLIC_KEY" "$(rsa_public_der_b64 "$_wxp_platform")" "${label} 的微信支付模拟平台公钥"
    unset _wxp_platform
  fi
  ensure_secret "${WXP_SECRET}_API_V3_KEY" "$(rand_alnum 32)" "${label} 的微信支付模拟 APIv3 密钥"
  ensure_secret "${WXP_SECRET}_MP_APP_SECRET" "$(rand_alnum 32)" "${label} 的微信小程序模拟 AppSecret"
  # 支付宝模拟服务（C5-1c2）：应用密钥对（私钥给后端签请求，公钥由此导出给模拟服务验签）、支付宝密钥对（私钥只给模拟服务、不带 SHOP_SECRET_ 前缀，
  # 公钥给后端验应答与异步通知）。单行 Base64 DER
  ALI_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_ALIPAY"
  ensure_secret "${ALI_SECRET}_APP_PRIVATE_KEY" "$(rsa_private_der_b64)" "${label} 的支付宝模拟应用私钥"
  if ! grep -q '^ALIPAY_MOCK_PRIVATE_KEY=' "$SECRETS_FILE"; then
    _ali_platform=$(rsa_private_der_b64)
    ensure_secret ALIPAY_MOCK_PRIVATE_KEY "$_ali_platform" "${label} 的支付宝模拟服务私钥"
    sed -i.bak "/^${ALI_SECRET}_PUBLIC_KEY=/d" "$SECRETS_FILE" && rm -f "$SECRETS_FILE.bak"
    ensure_secret "${ALI_SECRET}_PUBLIC_KEY" "$(rsa_public_der_b64 "$_ali_platform")" "${label} 的支付宝模拟公钥"
    unset _ali_platform
  fi
  # 诺诺模拟服务（C5-1d）：appKey / appSecret，后端连接 nuonuo-main 经 SHOP_SECRET_<shop.env>_NUONUO_APP_KEY / _APP_SECRET 读取，模拟服务用它核对签名
  NN_SECRET="SHOP_SECRET_$(printf '%s' "${SHOP_ENV:-dev}" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')_NUONUO"
  ensure_secret "${NN_SECRET}_APP_KEY" "mock$(rand_alnum 12)" "${label} 的诺诺模拟服务 appKey"
  ensure_secret "${NN_SECRET}_APP_SECRET" "$(rand_alnum 32)" "${label} 的诺诺模拟服务 appSecret"
}

# 把模拟服务需要的凭证导出给 compose（模拟服务的环境变量）。先 ensure_cn_mock_secrets 并读入 secrets 文件
export_cn_mock_env() {
  local _id _sec _mk _v3 _mp _ref _ak _nk _ns
  _id="${SMS_SECRET_PREFIX}_ACCESS_KEY_ID" _sec="${SMS_SECRET_PREFIX}_ACCESS_KEY_SECRET"
  export ALIYUN_SMS_MOCK_ACCESS_KEY_ID="${!_id}" ALIYUN_SMS_MOCK_ACCESS_KEY_SECRET="${!_sec}"
  export KDNIAO_MOCK_API_KEY="${!KDNIAO_SECRET}"
  _mk="${WXP_SECRET}_MERCHANT_PRIVATE_KEY" _v3="${WXP_SECRET}_API_V3_KEY" _mp="${WXP_SECRET}_MP_APP_SECRET"
  WECHATPAY_MOCK_MERCHANT_PUBLIC_KEY="$(rsa_public_der_b64 "${!_mk}")"
  export WECHATPAY_MOCK_MERCHANT_PUBLIC_KEY WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY
  export WECHATPAY_MOCK_API_V3_KEY="${!_v3}" WECHATPAY_MOCK_MP_APP_SECRET="${!_mp}"
  # 小程序登录（cn-#59）与发货信息上传用同一个 AppSecret：站点文件的 WECHATPAY_MP_APP_SECRET_REF 指到哪条 secret:，登录就用哪条（cn-#120，
  # 临时接真实小程序时只改这一处引用）；没写或不是 secret: 引用时用模拟服务的
  _ref=$(sed -n 's/^WECHATPAY_MP_APP_SECRET_REF=secret://p' "${SHOP_SITE_ENV_FILE:-/dev/null}" 2>/dev/null | tail -n 1)
  [ -z "$_ref" ] || _mp="SHOP_SECRET_$(printf '%s' "$_ref" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9\n' '_')"
  if [ -z "${!_mp:-}" ]; then
    echo "错误：站点文件的 WECHATPAY_MP_APP_SECRET_REF 指向的 ${_mp} 不在 secrets 文件里" >&2
    return 1
  fi
  export WECHAT_MP_APP_SECRET="${!_mp}"
  _ak="${ALI_SECRET}_APP_PRIVATE_KEY"
  ALIPAY_MOCK_APP_PUBLIC_KEY="$(rsa_public_der_b64 "${!_ak}")"
  export ALIPAY_MOCK_APP_PUBLIC_KEY ALIPAY_MOCK_PRIVATE_KEY
  _nk="${NN_SECRET}_APP_KEY" _ns="${NN_SECRET}_APP_SECRET"
  export NUONUO_MOCK_APP_KEY="${!_nk}" NUONUO_MOCK_APP_SECRET="${!_ns}"
}

# 业务包凭证（平台 SPI 计划 R2，变更 platform-spi #209、#218）：包的连接配置以 `secret:<路径>` 引用凭证，运行时读环境变量
# SHOP_SECRET_<路径大写，非字母数字换成下划线>。secrets 文件里以 SHOP_SECRET_ 开头的行过滤到 <SECRETS_DIR>/<环境>.spi-secrets.env
# （600），compose 经 env_file（SHOP_SPI_SECRETS_FILE）注入后端容器；其余 secrets 仍由 compose environment 逐项传，不整份注入。
# 每次部署重写，删掉的条目随之消失。用法：export_spi_secrets <环境名>
export_spi_secrets() {
  local env=${1:?usage: export_spi_secrets <env>} out
  out="$SECRETS_DIR/${env}.spi-secrets.env"
  (umask 077; { grep -E '^SHOP_SECRET_[A-Z0-9_]+=' "$SECRETS_FILE" 2>/dev/null || true; } > "$out")
  chmod 600 "$out"
  export SHOP_SPI_SECRETS_FILE="$out"
}

# B2B 发信经 xs（变更 b2b-#40，docs/runbook/b2b-api.md「发信」）：
#   - secrets 文件里有 XS_NACOS_SERVER_ADDR、XS_NACOS_USERNAME、XS_NACOS_PASSWORD（与 XS_NACOS_NAMESPACE，xs 注册所在的命名空间）时，
#     生成 <SECRETS_DIR>/xs-credentials/<环境>.credentials（[nacos] 组）：目录 0700、文件 0644（容器里的 app 用户 uid 999 要能读，
#     宿主机上只有本用户能进目录，评审 M4），compose 只读挂到 web / worker 的工作目录 /app/.credentials；没有时挂空的占位文件；
#   - B2B_MAIL_CONNECTION=xs-b2b：SAR 必须进镜像（PANDORA_SAR_REQUIRED=1，scripts/stage-pandora-sar.sh 缺来源就失败）；凭证与命名空间齐全时
#     打开 Pandora（PANDORA_ENABLED=true，调用方已显式设置的不改），缺命名空间时告警且不打开（缺省命名空间找不到 xs，评审 M2）。
# AI 模型经 Octopus（变更 ao-#1、ao-#8，docs/plans/ai-octopus-centralization.md）：AI_PROVIDER_2B / AI_PROVIDER_2C 任一为 octopus 时
#   与 xs 一样要 SAR 进镜像、凭证与命名空间齐全时打开 Pandora（Octopus 与 xs 注册在同一个 Nacos 命名空间）；另核对调用方密钥
#   SHOP_SECRET_<环境>_OCTOPUS_COMPLETION_SECRET（连接 octopus-main 的缺省引用 secret:<环境>/octopus/completion-secret），缺了告警。
# 不在输出里打印任何取值。用法：export_xs_credentials <环境名>
export_xs_credentials() {
  local env=${1:?usage: export_xs_credentials <env>} dir out xs=0 octo=0 rpc=0 key
  dir="$SECRETS_DIR/xs-credentials"
  out="$dir/${env}.credentials"
  [ "${B2B_MAIL_CONNECTION:-}" = "xs-b2b" ] && xs=1
  { [ "${AI_PROVIDER_2B:-}" = "octopus" ] || [ "${AI_PROVIDER_2C:-}" = "octopus" ]; } && octo=1
  { [ "$xs" = 1 ] || [ "$octo" = 1 ]; } && rpc=1
  [ "$rpc" = 1 ] && export PANDORA_SAR_REQUIRED=1
  if [ "$octo" = 1 ]; then
    key="SHOP_SECRET_$(printf '%s' "$env" | tr '[:lower:]' '[:upper:]' | tr -c 'A-Z0-9' '_')_OCTOPUS_COMPLETION_SECRET"
    if ! grep -q "^${key}=." "${SECRETS_FILE:-/dev/null}" 2>/dev/null; then
      echo "警告：AI_PROVIDER_2B / AI_PROVIDER_2C 选了 octopus，但 secrets 里没有 ${key}（Octopus 的调用方密钥）：" \
        "经 Octopus 的 AI 调用会被拒（AGT_AI_UNAVAILABLE）" >&2
    fi
  fi
  if [ -n "${XS_NACOS_SERVER_ADDR:-}" ] && [ -n "${XS_NACOS_USERNAME:-}" ] && [ -n "${XS_NACOS_PASSWORD:-}" ]; then
    mkdir -p "$dir" && chmod 700 "$dir"
    (umask 077; {
      echo "[nacos]"
      echo "serverAddr=${XS_NACOS_SERVER_ADDR}"
      echo "username=${XS_NACOS_USERNAME}"
      echo "password=${XS_NACOS_PASSWORD}"
      if [ -n "${XS_NACOS_NAMESPACE:-}" ]; then echo "namespace=${XS_NACOS_NAMESPACE}"; fi
    } > "$out")
    chmod 644 "$out"
    export SHOP_XS_CREDENTIALS_FILE="$out"
    if [ "$rpc" = 1 ]; then
      if [ -n "${XS_NACOS_NAMESPACE:-}" ]; then
        export PANDORA_ENABLED=${PANDORA_ENABLED:-true}
      else
        echo "警告：选了经 Pandora RPC 的连接（B2B_MAIL_CONNECTION=xs-b2b 或 AI_PROVIDER_*=octopus），但 secrets 里没有 XS_NACOS_NAMESPACE" \
          "（xs 与 Octopus 注册所在的 Nacos 命名空间）：不打开 Pandora，B2B 邮件记临时失败按重投再试、经 Octopus 的 AI 调用不可用" \
          "（docs/runbook/b2b-api.md）" >&2
      fi
    fi
    echo "Pandora RPC（xs 发信 / Octopus）：已生成 Nacos 凭证文件（${out}），PANDORA_ENABLED=${PANDORA_ENABLED:-false}"
  else
    rm -f "$out"
    export SHOP_XS_CREDENTIALS_FILE=./deploy/env/xs-credentials.none
    if [ "$rpc" = 1 ]; then
      echo "警告：选了经 Pandora RPC 的连接（B2B_MAIL_CONNECTION=xs-b2b 或 AI_PROVIDER_*=octopus），但 secrets 里没有齐全的" \
        "XS_NACOS_SERVER_ADDR / XS_NACOS_USERNAME / XS_NACOS_PASSWORD：B2B 邮件记临时失败按重投再试、经 Octopus 的 AI 调用不可用" \
        "（docs/runbook/b2b-api.md）" >&2
    fi
  fi
}

# 部署后核对（评审 M4）：挂了真实的 Nacos 凭证文件时，web 与 worker 容器里的 app 用户读得到 /app/.credentials。
# 用法：verify_xs_credentials_mount <compose 命令…>（如 verify_xs_credentials_mount docker compose --profile app）
verify_xs_credentials_mount() {
  [ "${SHOP_XS_CREDENTIALS_FILE:-./deploy/env/xs-credentials.none}" = "./deploy/env/xs-credentials.none" ] && return 0
  local svc
  # 蓝绿时 web 在颜色项目里：调用方用 XS_VERIFY_SERVICES 指定本次核对的服务（scripts/deploy-prod.sh）
  for svc in ${XS_VERIFY_SERVICES:-web worker}; do
    if ! "$@" exec -T "$svc" test -r /app/.credentials; then
      echo "错误：${svc} 容器里读不到 /app/.credentials（Nacos 凭证挂载或权限不对，经 xs 的 B2B 邮件不可用）" >&2
      return 1
    fi
  done
  echo "xs 发信：web 与 worker 都读得到 /app/.credentials"
}

# 告警联系点与 Grafana SMTP（docs/runbook/alerting.md）：
#   - 配置了 ALERT_WEBHOOK_URL → 邮件 + webhook（shop-email-webhook），否则只发邮件（shop-email，compose 默认）；
#   - 配置了 GF_SMTP_HOST（外部 SMTP）→ 校验证书；未配置时 compose 默认投递到本环境 Mailpit。
configure_alerting() {
  if [ -n "${ALERT_WEBHOOK_URL:-}" ]; then
    export ALERT_RECEIVER=${ALERT_RECEIVER:-shop-email-webhook}
  fi
  if [ -n "${GF_SMTP_HOST:-}" ]; then
    export GF_SMTP_SKIP_VERIFY=${GF_SMTP_SKIP_VERIFY:-false}
  fi
}

# 前端镜像监听的端口，网关模板据此转发（deploy/docker/nginx/templates/，render-gateway.sh 拼装）。取镜像 ExposedPorts 中最大的 tcp 端口：
# admin-web 新镜像同时带基础镜像 nginx 继承的 80 与自己声明的 8080（实际监听 8080），旧镜像只有 80；buyer-web 只有 3000。
# 用法：frontend_port 镜像 缺省端口。镜像不在本机或未声明端口时输出缺省端口
frontend_port() {
  local port
  port=$(docker image inspect --format '{{range $p, $_ := .Config.ExposedPorts}}{{$p}} {{end}}' "$1" 2>/dev/null \
    | tr ' ' '\n' | sed -n 's|^\([0-9][0-9]*\)/tcp$|\1|p' | sort -n | tail -n 1)
  echo "${port:-$2}"
}

# 按将要运行的前端镜像设置网关上游端口（admin-web 迭代 4 切片 2 起 8080，之前 80；buyer-web 3000）。调用后须强制重建网关
export_gateway_ports() {
  ADMIN_WEB_PORT=$(frontend_port "$ADMIN_WEB_IMAGE" 8080)
  BUYER_WEB_PORT=$(frontend_port "$BUYER_WEB_IMAGE" 3000)
  export ADMIN_WEB_PORT BUYER_WEB_PORT
  echo "网关上游端口：admin-web ${ADMIN_WEB_PORT}、buyer-web ${BUYER_WEB_PORT}（取自 ${ADMIN_WEB_IMAGE}、${BUYER_WEB_IMAGE}）"
}

# 网关挂载文件（模板、拼装脚本、*.inc）的内容摘要：路径与内容都算进去，与检出时间、inode 无关（cn-#100）
gateway_config_hash() {
  local dir=${1:-deploy/docker/nginx}
  (cd "$dir" && find . -type f ! -path './color-none/*' ! -path './tls-none/*' | LC_ALL=C sort | while IFS= read -r f; do
    printf '%s %s\n' "$f" "$(git hash-object --no-filters "$f")"
  done) | git hash-object --stdin
}

# 记录本次部署的标签（与上一条相同则不重复记录），只保留最近 10 条。重新部署过的版本不再算“回滚掉的”
record_release() {
  local tag=$1 rb
  touch "$RELEASES_FILE"
  if [ "$(tail -n 1 "$RELEASES_FILE")" != "$tag" ]; then
    echo "$tag" >> "$RELEASES_FILE"
  fi
  tail -n 10 "$RELEASES_FILE" > "$RELEASES_FILE.tmp" && mv "$RELEASES_FILE.tmp" "$RELEASES_FILE"
  rb=$(rollbacks_file)
  if [ -f "$rb" ]; then { grep -vxF -- "$tag" "$rb" || true; } > "$rb.tmp" && mv "$rb.tmp" "$rb"; fi
}

# 被回滚掉的版本（RELEASES_FILE 同目录、扩展名 .rollbacks，每行一个标签）。RELEASES_FILE 不写回滚：迁移前向兼容检查以它的
# 最后一行为“数据库已到的版本”；默认回滚目标靠这份记录跳过坏版本（回滚后又发了新版时，不再默认回到被回滚掉的那版）
rollbacks_file() { echo "${RELEASES_FILE%.releases}.rollbacks"; }

# 回滚成功后记录：record_rollback 回滚前的版本 回滚到的版本（相同或为空时不记），只保留最近 10 条
record_rollback() {
  local from=${1:-} to=${2:-} rb
  [ -n "$from" ] && [ "$from" != "$to" ] || return 0
  rb=$(rollbacks_file)
  touch "$rb"
  grep -qxF -- "$from" "$rb" || echo "$from" >> "$rb"
  tail -n 10 "$rb" > "$rb.tmp" && mv "$rb.tmp" "$rb"
}

# 上一次成功部署的标签：给了标签时排除它和被回滚掉的版本（回滚目标）；不给时就是最后一条（迁移基线，不排除）。没有则输出空
previous_release() {
  local current=${1:-}
  [ -f "$RELEASES_FILE" ] || return 0
  if [ -z "$current" ]; then tail -n 1 "$RELEASES_FILE"; return 0; fi
  { grep -vxF -f <(printf '%s\n' "$current"; cat "$(rollbacks_file)" 2>/dev/null) "$RELEASES_FILE" || true; } | tail -n 1
}

# 清理旧镜像（每次部署都会构建新标签，曾把 Docker 虚拟机磁盘占满，OpenSearch 因磁盘水位拒绝写入）。保留：
#   - 每个仓库最近构建的 3 个标签；
#   - 正在被容器使用的镜像（按镜像 id 判断：同一提交在另一环境重建会把标签挪走，容器只剩 id）；
#   - 每个环境（dev、staging、prod 共用镜像仓库名）已部署记录的最近两个标签：N 与回滚用的 N−1。dev 一天部署多次，只按“最近 3 个”
#     会把每周发布一次的 staging 的 N−1 清掉（迭代 4 设计变更 #66）
cleanup_images() {
  local keep_ids keep_tags
  keep_ids=$(docker ps -a --format '{{.Image}}' | sort -u | while read -r ref; do
    docker image inspect --format '{{.Id}}' "$ref" 2>/dev/null || true
  done)
  keep_tags=$(for f in "$SECRETS_DIR"/*.releases; do if [ -f "$f" ]; then tail -n 2 "$f"; fi; done | sort -u)
  # 设了 REGISTRY（如正式机的 ECR）时，主机上的镜像名带仓库前缀，前缀名与不带前缀的都清理
  local name repo
  for name in shop-app shop-buyer-web shop-buyer-web-prod shop-buyer-web-rehearsal shop-admin-web shop-admin-web-rehearsal; do
   for repo in "$name" ${REGISTRY:+"$REGISTRY/$name"}; do
    docker images "$repo" --format '{{.Tag}} {{.CreatedAt}}' | sort -k2 -r | awk 'NR>3{print $1}' \
      | while read -r tag; do
          [ "$tag" = "<none>" ] && continue
          echo "$keep_tags" | grep -qx "$tag" && continue
          id=$(docker image inspect --format '{{.Id}}' "$repo:$tag" 2>/dev/null || true)
          [ -n "$id" ] && echo "$keep_ids" | grep -qx "$id" && continue
          docker rmi "$repo:$tag" >/dev/null 2>&1 || true
        done
   done
  done
  docker image prune -f >/dev/null 2>&1 || true
}

# 把 Colima 虚拟机里已删除数据占的磁盘还给宿主机（platform-spi #927）：虚拟机磁盘是稀疏文件，镜像构建会把它撑大，删镜像后宿主机不会
# 自动收回（一次部署约 10–20G），要在虚拟机里 fstrim。只在 docker 由 Colima 提供时执行（开发机与 vs；Linux 主机没有这个问题）。
# 失败或超时（VM_TRIM_TIMEOUT 秒，缺省 120）只告警，不影响部署结果；标准输入接 /dev/null，避免 colima ssh 吞掉调用方的输入
reclaim_vm_disk() {
  local out
  command -v colima >/dev/null 2>&1 || return 0
  [ "$(docker info --format '{{.Name}}' 2>/dev/null)" = "colima" ] || return 0
  # macOS 没有 timeout 命令，用 perl。须放进独立进程组、超时结束整组：占着输出管道的是 colima 的子进程（limactl、ssh），只结束 colima 的话
  # $(…) 会一直等下去，部署挂住并占着门禁锁（2026-11-24 vs 上虚拟机访问主目录卡住时遇到）
  if out=$(perl -e '
      my $limit = shift; my $pid = fork // exit 127;
      if (!$pid) { setpgrp(0, 0); exec @ARGV or exit 127 }
      $SIG{ALRM} = sub { kill "KILL", -$pid; print "超过 ${limit} 秒，已中止\n"; exit 124 };
      alarm $limit; waitpid $pid, 0; exit($? ? 1 : 0)' \
      "${VM_TRIM_TIMEOUT:-120}" colima ssh -- sudo -n fstrim -a -v </dev/null 2>&1); then
    echo "==> 归还虚拟机磁盘空间"
    echo "$out"
  else
    echo "警告：归还虚拟机磁盘空间失败（不影响部署），可手动执行 colima ssh -- sudo fstrim -a：${out}" >&2
  fi
  return 0
}

# ---------------------------------------------------------------------------------------------------------------------
# 域名（docs/runbook/domains.md；迭代 4 上线前收尾 E）。推导只在这里实现一处：部署、回滚与演练脚本在读取 env 与 secrets 之后调用。
#   SHOP_DOMAIN_MODE=1   开启域名方式（prod 必须；staging 可选；dev 缺省 0 = 保持 localhost 端口方式，不推导任何值）
#   SHOP_BASE_DOMAIN     基础域名，缺省 vsmall.cc
#   SHOP_ENV_SUBDOMAIN   环境子域（staging → www.staging.{base} 等）；prod 为空
#   SHOP_HOST_WWW / APEX / ADMIN / SELLER / OPEN / HOOKS / STATIC / MEDIA / OPS / GO / B2B_API   逐项覆盖（缺省按上面两项推导；GO 为短链站点，平台 SPI C1；B2B_API 为 B2B 官网接口主机 b2b-api.{suffix}，设计 22）
#   SHOP_PUBLIC_SCHEME   浏览器看到的协议，缺省 https（Cloudflare 或网关 TLS）；本机不配证书试验时可设 http
#   SHOP_PUBLIC_PORT     浏览器看到的端口，缺省空（443 / 80）；本机多环境同机时如 9443
# 推导结果（已设置的值一律保留，可逐项覆盖）：PUBLIC_BUYER_URL、PUBLIC_ADMIN_URL、PUBLIC_SELLER_URL、PUBLIC_OPEN_URL、PUBLIC_HOOKS_URL、PUBLIC_GO_URL（短链）、
#   S3_PUBLIC_BASE_URL（static：公开商品图）、S3_PUBLIC_ENDPOINT（media：预签名直传与签名读取）、GRAFANA_ROOT_URL（ops）、
#   MAIL_FROM（system@{base}）、CSP_IMG_SRC / CSP_CONNECT_SRC（两个前端 CSP 放行的图片源 / 直传源）；网关开关 GATEWAY_DOMAINS=1、
#   GATEWAY_TLS（GATEWAY_TLS_DIR 非空时为 1）；并把 deploy/compose.domains.yaml（网关 80 / 443 端口与证书目录）追加到 COMPOSE_FILE。
# 返回 2 表示配置不合法（调用方 set -e 时直接退出）
derive_domains() {
  if [ "${SHOP_DOMAIN_MODE:-0}" != "1" ]; then
    export GATEWAY_DOMAINS=0 GATEWAY_TLS=0
    return 0
  fi
  local base=${SHOP_BASE_DOMAIN:-vsmall.cc} suffix scheme port=""
  base=${base%.}
  if ! [[ $base =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]]; then
    echo "SHOP_BASE_DOMAIN 不是合法的小写域名：${base}" >&2
    return 2
  fi
  suffix=$base
  if [ -n "${SHOP_ENV_SUBDOMAIN:-}" ]; then
    if ! [[ $SHOP_ENV_SUBDOMAIN =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?$ ]]; then
      echo "SHOP_ENV_SUBDOMAIN 不是合法的子域标签：${SHOP_ENV_SUBDOMAIN}" >&2
      return 2
    fi
    suffix=$SHOP_ENV_SUBDOMAIN.$base
  fi
  scheme=${SHOP_PUBLIC_SCHEME:-https}
  case "$scheme" in http|https) ;; *) echo "SHOP_PUBLIC_SCHEME 只能是 http 或 https：${scheme}" >&2; return 2 ;; esac
  case "$scheme:${SHOP_PUBLIC_PORT:-}" in
    *: | https:443 | http:80) ;;
    *) port=":${SHOP_PUBLIC_PORT}" ;;
  esac
  export SHOP_BASE_DOMAIN=$base SHOP_PUBLIC_SCHEME=$scheme SHOP_PUBLIC_PORT_SUFFIX=$port
  export SHOP_HOST_WWW=${SHOP_HOST_WWW:-www.$suffix}
  export SHOP_HOST_APEX=${SHOP_HOST_APEX:-$suffix}
  export SHOP_HOST_ADMIN=${SHOP_HOST_ADMIN:-admin.$suffix}
  export SHOP_HOST_SELLER=${SHOP_HOST_SELLER:-seller.$suffix}
  export SHOP_HOST_OPEN=${SHOP_HOST_OPEN:-open.$suffix}
  export SHOP_HOST_HOOKS=${SHOP_HOST_HOOKS:-hooks.$suffix}
  export SHOP_HOST_STATIC=${SHOP_HOST_STATIC:-static.$suffix}
  export SHOP_HOST_MEDIA=${SHOP_HOST_MEDIA:-media.$suffix}
  export SHOP_HOST_OPS=${SHOP_HOST_OPS:-ops.$suffix}
  export SHOP_HOST_GO=${SHOP_HOST_GO:-go.$suffix}
  export SHOP_HOST_B2B_API=${SHOP_HOST_B2B_API:-b2b-api.$suffix}
  export PUBLIC_BUYER_URL=${PUBLIC_BUYER_URL:-$scheme://$SHOP_HOST_WWW$port}
  export PUBLIC_ADMIN_URL=${PUBLIC_ADMIN_URL:-$scheme://$SHOP_HOST_ADMIN$port}
  export PUBLIC_SELLER_URL=${PUBLIC_SELLER_URL:-$scheme://$SHOP_HOST_SELLER$port}
  export PUBLIC_OPEN_URL=${PUBLIC_OPEN_URL:-$scheme://$SHOP_HOST_OPEN$port}
  export PUBLIC_HOOKS_URL=${PUBLIC_HOOKS_URL:-$scheme://$SHOP_HOST_HOOKS$port}
  export PUBLIC_GO_URL=${PUBLIC_GO_URL:-$scheme://$SHOP_HOST_GO$port}
  export S3_PUBLIC_BASE_URL=${S3_PUBLIC_BASE_URL:-$scheme://$SHOP_HOST_STATIC$port}
  export S3_PUBLIC_ENDPOINT=${S3_PUBLIC_ENDPOINT:-$scheme://$SHOP_HOST_MEDIA$port}
  export GRAFANA_ROOT_URL=${GRAFANA_ROOT_URL:-$scheme://$SHOP_HOST_OPS$port}
  # 发信地址用基础域名（staging 也用：SES 只验证一个发信域；退信域 bounce.{base} 是 SES 的 MAIL FROM 设置，见 domains.md）
  # 发件人显示名用站点品牌（美国站 prod.env MAIL_FROM_NAME="VS Goods"，2026-12-21）；未设时沿用 VoyageSeek
  export MAIL_FROM=${MAIL_FROM:-${MAIL_FROM_NAME:-VoyageSeek} <system@$base>}
  export CSP_IMG_SRC=${CSP_IMG_SRC:-$S3_PUBLIC_BASE_URL}
  # 买家站取小图的地址前缀（cn-#135）：域名方式下 static 主机经网关提供 /img/{宽}/…
  export IMAGE_VARIANT_BASES=${IMAGE_VARIANT_BASES:-$S3_PUBLIC_BASE_URL}
  export CSP_CONNECT_SRC=${CSP_CONNECT_SRC:-$S3_PUBLIC_ENDPOINT}
  export GATEWAY_DOMAINS=1
  if [ -n "${GATEWAY_TLS_DIR:-}" ]; then export GATEWAY_TLS=1; else export GATEWAY_TLS=0; fi
  case ":${COMPOSE_FILE:-compose.yaml}:" in
    *:deploy/compose.domains.yaml:*) ;;
    *) export COMPOSE_FILE="${COMPOSE_FILE:-compose.yaml}:deploy/compose.domains.yaml" ;;
  esac
}

# 打印本环境的域名与地址（部署日志；核对 SwitchHosts 与 Cloudflare 记录用）
print_domains() {
  if [ "${GATEWAY_DOMAINS:-0}" != "1" ]; then
    echo "域名方式未开启（SHOP_DOMAIN_MODE≠1）：localhost 端口方式"
    return 0
  fi
  echo "域名（基础域名 ${SHOP_BASE_DOMAIN}${SHOP_ENV_SUBDOMAIN:+，环境子域 ${SHOP_ENV_SUBDOMAIN}}；网关 TLS $([ "${GATEWAY_TLS:-0}" = 1 ] && echo 开启 || echo 关闭)）："
  echo "  买家站 ${PUBLIC_BUYER_URL}（裸域 ${SHOP_HOST_APEX} 301 到 www）  管理后台 ${PUBLIC_ADMIN_URL}  商家后台 ${PUBLIC_SELLER_URL}"
  echo "  开放平台 ${PUBLIC_OPEN_URL}  回调 ${PUBLIC_HOOKS_URL}  静态 ${S3_PUBLIC_BASE_URL}  直传 ${S3_PUBLIC_ENDPOINT}  运维 ${GRAFANA_ROOT_URL}"
  echo "  短链 ${PUBLIC_GO_URL}（只放行短码与 /bio）"
  echo "  B2B 接口 ${SHOP_PUBLIC_SCHEME}://${SHOP_HOST_B2B_API}${SHOP_PUBLIC_PORT_SUFFIX}（只放行 /api/b2b/，边缘密钥由后端校验）"
}

# ---------------------------------------------------------------------------------------------------------------------
# 模拟服务位置（用户决定 2026-11-22，platform-spi #920；docs/runbook/vs-server.md）。部署脚本在读取 env 与 secrets 之后调用。
#   MOCKS_HOST           local（缺省）= 模拟服务在本 compose 项目内（profile mocks），后端经容器名访问；
#                        主机名（dev：vs.lykoi-qilin.ts.net）= 模拟服务在该主机上以独立 compose 项目运行，后端经 http://<主机名>:<端口> 访问
#   MOCKS_DOCKER_HOST    远端模拟服务的 Docker 端点（如 ssh://vs-ts）；MOCKS_HOST 不是 local 时必填
#   MOCKS_PROJECT        远端 compose 项目名，缺省 shop-mocks
#   MOCKS_CALLBACK_URL   远端模拟服务回调本环境网关的根地址（如 http://nym6.lykoi-qilin.ts.net:8000）；MOCKS_HOST 不是 local 时必填
# 推导结果（已设置的值一律保留：secrets 文件里切到真实 Stripe / EasyPost 等时不被覆盖）：后端访问模拟服务的 STRIPE_BASE_URL、
#   EASYPOST_BASE_URL、EASYPOST_LABEL_FETCH_BASE_URL、PAYPAL_BASE_URL、ANTHROPIC_BASE_URL、POSTHOG_HOST、YOUTUBE_BASE_URL、CJ_BASE_URL、
#   AYRSHARE_BASE_URL、ZERNIO_BASE_URL；模拟服务的回调 EASYPOST_MOCK_WEBHOOK_URL、PAYPAL_MOCK_WEBHOOK_URL、CJ_MOCK_WEBHOOK_URL；MOCKS_REMOTE=0/1。
# 浏览器打开的模拟页（PayPal 批准页、面单、假授权页）用 MOCKS_PUBLIC_HOST（缺省 localhost，dev 经本机端口转发到 vs）。
# 返回 2 表示配置不合法（调用方 set -e 时直接退出）
derive_mocks() {
  local h=${MOCKS_HOST:-local}
  if [ "$h" = "local" ]; then
    export MOCKS_REMOTE=0
    return 0
  fi
  if ! [[ $h =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]]; then
    echo "MOCKS_HOST 只能是 local 或主机名：${h}" >&2
    return 2
  fi
  [ -n "${MOCKS_DOCKER_HOST:-}" ] || { echo "MOCKS_HOST=${h} 时须设置 MOCKS_DOCKER_HOST（如 ssh://vs-ts）" >&2; return 2; }
  [ -n "${MOCKS_CALLBACK_URL:-}" ] || { echo "MOCKS_HOST=${h} 时须设置 MOCKS_CALLBACK_URL（模拟服务回调本环境网关的根地址）" >&2; return 2; }
  local cb=${MOCKS_CALLBACK_URL%/}
  export MOCKS_REMOTE=1 MOCKS_PROJECT=${MOCKS_PROJECT:-shop-mocks}
  export STRIPE_BASE_URL=${STRIPE_BASE_URL:-http://$h:${STRIPE_MOCK_HOST_PORT:-12111}}
  export EASYPOST_BASE_URL=${EASYPOST_BASE_URL:-http://$h:${EASYPOST_MOCK_HOST_PORT:-12112}}
  export EASYPOST_LABEL_FETCH_BASE_URL=${EASYPOST_LABEL_FETCH_BASE_URL-http://$h:${EASYPOST_MOCK_HOST_PORT:-12112}}
  export PAYPAL_BASE_URL=${PAYPAL_BASE_URL:-http://$h:${PAYPAL_MOCK_HOST_PORT:-12113}}
  export ANTHROPIC_BASE_URL=${ANTHROPIC_BASE_URL:-http://$h:${CLAUDE_MOCK_HOST_PORT:-12114}}
  export POSTHOG_HOST=${POSTHOG_HOST:-http://$h:${POSTHOG_MOCK_HOST_PORT:-12115}}
  export YOUTUBE_BASE_URL=${YOUTUBE_BASE_URL:-http://$h:${TREND_MOCK_HOST_PORT:-12117}/youtube/v3}
  export CJ_BASE_URL=${CJ_BASE_URL:-http://$h:${CJ_MOCK_HOST_PORT:-12116}/api2.0/v1}
  export AYRSHARE_BASE_URL=${AYRSHARE_BASE_URL:-http://$h:${AYRSHARE_MOCK_HOST_PORT:-12118}/api}
  export ZERNIO_BASE_URL=${ZERNIO_BASE_URL:-http://$h:${ZERNIO_MOCK_HOST_PORT:-12119}/api/v1}
  export EASYPOST_MOCK_WEBHOOK_URL=${EASYPOST_MOCK_WEBHOOK_URL:-$cb/webhooks/logistics/easypost}
  export PAYPAL_MOCK_WEBHOOK_URL=${PAYPAL_MOCK_WEBHOOK_URL:-$cb/webhooks/paypal}
  export CJ_MOCK_WEBHOOK_URL=${CJ_MOCK_WEBHOOK_URL:-$cb/webhooks/supply/cj/cj-main}
}

# 已切到真实测试环境的渠道不再构建与启动对应模拟服务（2026-12-05，dev 与 staging 的 Stripe / EasyPost / PayPal 已切）：
# STRIPE_BASE_URL / EASYPOST_BASE_URL / PAYPAL_BASE_URL 为 https:// 时，从调用方的 BUILT_MOCKS 与 ALL_MOCKS 数组里去掉
# stripe-mock / easypost-mock / paypal-mock。在 derive_mocks 之后、构建与启动模拟服务之前调用。切回模拟服务只需删掉 secrets 里的基址。
prune_switched_mocks() {
  local m v keep_built=() keep_all=()
  # bash 3.2 + set -u 下空数组展开会报错：一律用 ${a[@]+"${a[@]}"}
  for m in ${ALL_MOCKS[@]+"${ALL_MOCKS[@]}"}; do
    case $m in
      stripe-mock) v=${STRIPE_BASE_URL:-} ;;
      easypost-mock) v=${EASYPOST_BASE_URL:-} ;;
      paypal-mock) v=${PAYPAL_BASE_URL:-} ;;
      *) v= ;;
    esac
    if [[ $v == https://* ]]; then
      echo "==> 跳过 ${m}（已切到 ${v}）"
      continue
    fi
    keep_all+=("$m")
    for v in ${BUILT_MOCKS[@]+"${BUILT_MOCKS[@]}"}; do [ "$v" = "$m" ] && keep_built+=("$m"); done
  done
  ALL_MOCKS=(${keep_all[@]+"${keep_all[@]}"})
  BUILT_MOCKS=(${keep_built[@]+"${keep_built[@]}"})
}

# 远端模拟服务的 compose（derive_mocks 之后、MOCKS_REMOTE=1 时用）：只用 compose.yaml（模拟服务没有绑定挂载，build context 从本机发送），
# 端口对外发布（后端容器跨机访问），项目名 MOCKS_PROJECT。用法：mocks_remote_compose build|up -d|ps … <服务…>
mocks_remote_compose() {
  DOCKER_HOST=$MOCKS_DOCKER_HOST MOCKS_BIND_ADDR=0.0.0.0 docker compose -f compose.yaml -p "$MOCKS_PROJECT" --profile mocks "$@"
}

# 浏览器经主机名访问的端口方式（staging 在 vs 上，platform-spi #920）：SHOP_PUBLIC_HOST 非空且未开域名方式时，浏览器可达的地址
# 由 localhost 换成该主机名，并让这些端口监听全部网卡（缺省只绑回环）。已设置的值一律保留。在 derive_domains 之后调用。
#   PUBLIC_BUYER_URL / PUBLIC_ADMIN_URL（http://主机:BUYER_PORT / ADMIN_PORT）、S3_PUBLIC_ENDPOINT 与 CSP_IMG_SRC / CSP_CONNECT_SRC
#   （MinIO 端口）、MOCKS_PUBLIC_HOST（PayPal 批准页、面单、假授权页）、POSTHOG_BROWSER_HOST（posthog-mock 端口）、
#   MINIO_BIND_ADDR / MOCKS_BIND_ADDR / MAILPIT_BIND_ADDR = 0.0.0.0
derive_public_host() {
  local h=${SHOP_PUBLIC_HOST:-}
  [ -n "$h" ] || return 0
  [ "${GATEWAY_DOMAINS:-0}" = "1" ] && return 0
  if ! [[ $h =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]]; then
    echo "SHOP_PUBLIC_HOST 不是合法的主机名：${h}" >&2
    return 2
  fi
  export PUBLIC_BUYER_URL=${PUBLIC_BUYER_URL:-http://$h:${BUYER_PORT:-8000}}
  export PUBLIC_ADMIN_URL=${PUBLIC_ADMIN_URL:-http://$h:${ADMIN_PORT:-8001}}
  export PUBLIC_SELLER_URL=${PUBLIC_SELLER_URL:-http://$h:${SELLER_PORT:-8003}}
  export S3_PUBLIC_ENDPOINT=${S3_PUBLIC_ENDPOINT:-http://$h:${MINIO_HOST_PORT:-9100}}
  export CSP_IMG_SRC=${CSP_IMG_SRC:-$S3_PUBLIC_ENDPOINT}
  export CSP_CONNECT_SRC=${CSP_CONNECT_SRC:-$S3_PUBLIC_ENDPOINT}
  export MOCKS_PUBLIC_HOST=${MOCKS_PUBLIC_HOST:-$h}
  export POSTHOG_BROWSER_HOST=${POSTHOG_BROWSER_HOST:-http://$h:${POSTHOG_MOCK_HOST_PORT:-12115}}
  export MINIO_BIND_ADDR=${MINIO_BIND_ADDR:-0.0.0.0} MOCKS_BIND_ADDR=${MOCKS_BIND_ADDR:-0.0.0.0} MAILPIT_BIND_ADDR=${MAILPIT_BIND_ADDR:-0.0.0.0}
}

# 仓库外的本机覆盖（platform-spi #920）：<SECRETS_DIR>/<环境>.local.env 存在时在 env 文件之后读取，放跟机器有关、不进仓库的设置
# （如 vs 宕机时 MOCKS_HOST=local 一行切回）。不放密钥（密钥在 secrets 文件）。用法：load_local_overrides <环境名>
load_local_overrides() {
  local f="${SECRETS_DIR:-$HOME/.config/yuanyuan}/${1:?usage: load_local_overrides <env>}.local.env"
  if [ -f "$f" ]; then
    set -a
    # shellcheck source=/dev/null
    . "$f"
    set +a
    echo "已读取本机覆盖：${f}"
  fi
}
