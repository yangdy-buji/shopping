#!/usr/bin/env bash
# 在另一台 Docker 主机上部署或操作某个环境（staging 在服务器 vs 上，用户决定 2026-11-22，platform-spi #920；docs/runbook/vs-server.md；
# 中国站 cn-staging 临时在 m6 上，cn-#50，docs/runbook/cn-staging-m6.md）。
# 主机与目录取自 deploy/env/<环境>.env 的 DEPLOY_SSH_HOST（ssh 别名，如 vs-ts）与 DEPLOY_REMOTE_DIR（相对远端主目录，如 shop-deploy/staging）。
#
#   scripts/deploy-remote.sh staging [deploy]        # 先核对全量门禁（staging；scripts/lib/full-gate-check.sh），再把当前提交推到远端部署目录（一个 git 仓库）并检出，再在那里执行
#                                                    # DEPLOY_ENV=staging scripts/deploy-dev-local.sh（远端自己的门禁锁、secrets、镜像与数据卷）
#   scripts/deploy-remote.sh staging run <命令…>     # 同步当前提交后在远端部署目录执行命令（如 python3 scripts/ops/synthetic-traffic.py）
#   scripts/deploy-remote.sh staging exec <命令…>    # 不同步，直接在远端部署目录执行命令（如看日志、docker ps）
#
# 远端部署目录是普通 git 仓库：本机 git push 到 refs/deploy/head（不是分支，不受“推送到已检出分支”限制），远端 checkout -f。
# 这样远端的 git rev-parse（镜像标签）、git status（-dirty 判断）与回滚演练脚本照常可用，远端也不需要 GitHub 凭证。
# 透传给远端部署的环境变量：OBS、SHOP_DOMAIN_MODE、PAUSE_STAGING_DURING_BUILD、SYNTHETIC_*（只透传已设置的）。
# 远端须已装 git、docker、docker compose，且非交互 ssh 的 PATH 含它们（vs：~/.zshenv）。
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"

ENV_NAME=${1:?用法：scripts/deploy-remote.sh <环境> [deploy|run <命令…>|exec <命令…>]}
shift
ACTION=${1:-deploy}
[ $# -gt 0 ] && shift

ENV_FILE=deploy/env/${ENV_NAME}.env
[ -f "$ENV_FILE" ] || { echo "未知环境 ${ENV_NAME}：缺少 ${ENV_FILE}" >&2; exit 2; }
# 只取两项，不 source（避免把本环境的端口等变量带进本机进程）
env_value() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1 | sed -e "s/^['\"]//" -e "s/['\"]\$//"; }
HOST=${DEPLOY_SSH_HOST_OVERRIDE:-$(env_value DEPLOY_SSH_HOST)}
DIR=${DEPLOY_REMOTE_DIR_OVERRIDE:-$(env_value DEPLOY_REMOTE_DIR)}
[ -n "$HOST" ] || { echo "${ENV_FILE} 没有 DEPLOY_SSH_HOST：该环境在本机部署（scripts/deploy-dev-local.sh）" >&2; exit 2; }
[ -n "$DIR" ] || DIR=shop-deploy/${ENV_NAME}
case "$DIR" in /*|*..*) echo "DEPLOY_REMOTE_DIR 须是远端主目录下的相对路径：${DIR}" >&2; exit 2 ;; esac

SSH=(ssh -o BatchMode=yes -o ServerAliveInterval=30 -o ServerAliveCountMax=6 "$HOST")

sync_head() {
  local sha
  sha=$(git rev-parse HEAD)
  if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
    echo "警告：本机工作区有未提交的改动，远端只部署已提交的 ${sha:0:8}" >&2
  fi
  # 只推完整历史：浅克隆推过去会把远端变成只有一个提交的浅仓库，之后从更早处分叉的提交都推不上去（缺父提交，platform-spi #929）
  if [ "$(git rev-parse --is-shallow-repository)" = true ]; then
    echo "本地是浅克隆，不能部署：先 git fetch --unshallow（工作流用 actions/checkout 的 fetch-depth: 0）" >&2
    exit 2
  fi
  # 首次：建仓库。远端已经是浅仓库的：去掉部署引用，让这次推送带上全部历史（不动 HEAD 与工作区），推送成功后再去掉浅标记
  "${SSH[@]}" "mkdir -p ~/$DIR && cd ~/$DIR && { [ -d .git ] || git init -q; } && if [ -f .git/shallow ]; then git for-each-ref --format='delete %(refname)' | git update-ref --stdin; fi"
  git push -q --force "$HOST:$DIR" "$sha:refs/deploy/head"
  "${SSH[@]}" "cd ~/$DIR && rm -f .git/shallow && git config --unset receive.shallowUpdate || true"
  "${SSH[@]}" "cd ~/$DIR && git checkout -q -f --detach $sha && git clean -q -fd"
  echo "==> 已同步 ${sha:0:8} 到 ${HOST}:~/${DIR}"
}

# 远端命令行：在部署目录下执行，参数逐个转义
remote_cmd() {
  local envs="" v
  for v in OBS SHOP_DOMAIN_MODE PAUSE_STAGING_DURING_BUILD SYNTHETIC_SECRETS_FILE SYNTHETIC_TOTP_FILE SYNTHETIC_STATE_FILE; do
    if [ -n "${!v:-}" ]; then envs+="$v=$(printf '%q' "${!v}") "; fi
  done
  printf 'cd ~/%s && %s' "$DIR" "$envs"
  printf '%q ' "$@"
}

case "$ACTION" in
  deploy)
    # prod-build 只是生产镜像构建机（scripts/release/build-ship-remote.sh），不是可部署的环境
    [ "$ENV_NAME" != prod-build ] || { echo "prod-build 不是部署环境：用 scripts/release/build-ship-remote.sh" >&2; exit 2; }
    # staging 与中国站 cn-staging（cn-#50）部署前核对全量门禁（platform-spi #930；scripts/lib/full-gate-check.sh）；run / exec 不核对，其他环境不核对
    if { [ "$ENV_NAME" = staging ] || [ "$ENV_NAME" = cn-staging ]; } && [ "${SHOP_FULL_GATE_CHECKED:-}" != 1 ]; then
      bash scripts/lib/full-gate-check.sh HEAD || exit 1
    fi
    sync_head
    echo "==> 在 ${HOST} 上部署 ${ENV_NAME}"
    "${SSH[@]}" "$(remote_cmd env DEPLOY_ENV="$ENV_NAME" SHOP_REMOTE_DEPLOY=1 bash scripts/deploy-dev-local.sh)"
    ;;
  run)
    [ $# -gt 0 ] || { echo "run 需要命令" >&2; exit 2; }
    sync_head
    "${SSH[@]}" "$(remote_cmd "$@")"
    ;;
  exec)
    [ $# -gt 0 ] || { echo "exec 需要命令" >&2; exit 2; }
    "${SSH[@]}" "$(remote_cmd "$@")"
    ;;
  *) echo "未知动作 ${ACTION}（deploy | run | exec）" >&2; exit 2 ;;
esac
