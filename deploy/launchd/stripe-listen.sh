#!/usr/bin/env bash
# dev 对接 Stripe 沙盒时，把沙盒事件转发到本机买家站网关的 /webhooks/payment/stripe/stripe-vsmall（旧地址 /webhooks/stripe 为别名）（docs/runbook/stripe-test-mode.md §1）。
# 由 launchd 服务 com.yuanyuan.stripe-listen 运行（install-stripe-listen.sh 安装时复制到 ~/.local/share/yuanyuan/）。
#
# - 凭证只从仓库外的 secrets 文件读（缺省 ~/.config/yuanyuan/dev.secrets），不写进 plist、不打印。
# - secrets 里 STRIPE_BASE_URL 不是 https://api.stripe.com（即仍用 stripe-mock）时直接退出 0：launchd 不再拉起。
# - 用 key（环境变量 STRIPE_API_KEY）而不是 stripe login：固定在 key 所属的沙盒账号，不会误连同一用户下的其他测试环境，也没有登录过期问题。
#   该 key 下 stripe listen 的签名密钥是固定的，与 secrets 里的 STRIPE_WEBHOOK_SECRET 一致（重启不变）。
set -euo pipefail
SECRETS_FILE=${STRIPE_LISTEN_SECRETS_FILE:-$HOME/.config/yuanyuan/dev.secrets}
FORWARD_TO=${STRIPE_LISTEN_FORWARD_TO:-localhost:8000/webhooks/payment/stripe/stripe-vsmall}
# 与生产 webhook 端点同一组事件（docs/runbook/prod-docker.md 第 9 条）：缺拒付 / 早期欺诈预警时 dev 上拒付不会建单（发布基线 BL-F04 发现）
EVENTS=payment_intent.succeeded,payment_intent.processing,payment_intent.payment_failed,payment_intent.requires_action,payment_intent.canceled,charge.refunded,charge.refund.updated,refund.created,refund.updated,refund.failed,charge.dispute.created,charge.dispute.updated,charge.dispute.closed,charge.dispute.funds_withdrawn,charge.dispute.funds_reinstated,radar.early_fraud_warning.created

[ -f "$SECRETS_FILE" ] || { echo "$(date -u +%FT%TZ) 缺少 $SECRETS_FILE，不转发"; exit 0; }
STRIPE_BASE_URL=$(sed -n 's/^STRIPE_BASE_URL=//p' "$SECRETS_FILE" | tail -1)
STRIPE_API_KEY=$(sed -n 's/^STRIPE_API_KEY=//p' "$SECRETS_FILE" | tail -1)
if [ "$STRIPE_BASE_URL" != "https://api.stripe.com" ] || [ -z "$STRIPE_API_KEY" ]; then
  echo "$(date -u +%FT%TZ) $SECRETS_FILE 未配置 Stripe 沙盒（仍为 stripe-mock），不转发"
  exit 0
fi
case "$STRIPE_API_KEY" in
  sk_test_*|rk_test_*) ;;
  *) echo "$(date -u +%FT%TZ) STRIPE_API_KEY 不是测试 key，拒绝转发" >&2; exit 0 ;;
esac
export STRIPE_API_KEY
# key 经环境变量传给 CLI（不放命令行参数，ps 里看不到）
exec stripe listen --forward-to "$FORWARD_TO" --events "$EVENTS"
