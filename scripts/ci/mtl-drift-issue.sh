#!/usr/bin/env bash
# 部署日志里有 MTL_CONFIG_DRIFT 行（scripts/lib/mtl-config.sh 影子比对发现主机与 MTL 不一致，只含 KEY 名）时，
# 开 issue（标签 mtl-config-drift），已有未关闭的就追加评论；一致时不做任何事。提醒失败不影响部署结果。
# 用户 2026-12-24 决定：主机为准，MTL 作备份，发现差异就提醒（docs/runbook/mtl-config.md）。
#   用法：scripts/ci/mtl-drift-issue.sh <部署日志> <环境>   需要 GH_TOKEN（issues: write），可选 GITHUB_REPOSITORY、SHA
set -uo pipefail
LOG=${1:?用法：mtl-drift-issue.sh <部署日志> <环境>}
ENV_NAME=${2:?用法：mtl-drift-issue.sh <部署日志> <环境>}
REPO=${GITHUB_REPOSITORY:-yangdy-buji/shopping}
GH=${GH:-gh}
LABEL=mtl-config-drift

line=$(grep -a "^MTL_CONFIG_DRIFT env=${ENV_NAME} " "$LOG" 2>/dev/null | tail -n 1)
[ -n "$line" ] || { echo "MTL 配置与主机一致或未比对（${ENV_NAME}），不提醒"; exit 0; }
keys=${line#"MTL_CONFIG_DRIFT env=${ENV_NAME} "}
run_url="${GITHUB_SERVER_URL:-https://github.com}/${REPO}/actions/runs/${GITHUB_RUN_ID:-0}"
body=$(cat <<MD
部署 ${ENV_NAME}（${SHA:-未知提交}）时，主机上的 secrets 与摩天轮（MTL）里的不一致（只列 KEY 名）：

${keys}

主机为准（用户 2026-12-24 决定），MTL 只作备份。处理：在 MTL 更新这些条目并发布，下次部署比对一致后这条提醒不再出现；
如果是主机被误改，用 MTL 的历史版本恢复主机文件。步骤见 docs/runbook/mtl-config.md。本机标记：~/.config/yuanyuan/mtl-${ENV_NAME}.drift。

部署记录：${run_url}
MD
)
if ! command -v "$GH" >/dev/null 2>&1; then echo "::warning::没有 gh，无法开 MTL 配置不一致 issue"; exit 0; fi
"$GH" label create "$LABEL" --repo "$REPO" --color d93f0b --description "主机与摩天轮配置不一致" >/dev/null 2>&1 || true
title="摩天轮配置与主机不一致：${ENV_NAME}"
num=$("$GH" issue list --repo "$REPO" --label "$LABEL" --state open --search "in:title ${title}" --json number --jq '.[0].number // empty' 2>/dev/null)
if [ -n "$num" ]; then
  "$GH" issue comment "$num" --repo "$REPO" --body "$body" >/dev/null && echo "已在 issue #${num} 追加本次差异" \
    || echo "::warning::追加 MTL 配置不一致评论失败"
else
  "$GH" issue create --repo "$REPO" --label "$LABEL" --title "$title" --body "$body" \
    || echo "::warning::开 MTL 配置不一致 issue 失败"
fi
exit 0
