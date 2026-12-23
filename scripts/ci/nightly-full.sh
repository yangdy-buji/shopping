#!/usr/bin/env bash
# 每晚全量门禁（分层门禁，用户 2026-11-30 批准；设计变更 platform-spi #930；docs/runbook/local-gate.md）。
# PR 合并前只跑与改动相关的测试（local-ci「相关」模式），全量改为每晚在 main 上跑一次、staging 部署前核对（scripts/lib/full-gate-check.sh）。
#
#   scripts/ci/nightly-full.sh                 # 定时任务用：取最新 github/main；该提交已有结果就跳过
#   scripts/ci/nightly-full.sh --now           # 立即跑（不管是否跑过）；部署 staging 被拒时用它补跑
#   scripts/ci/nightly-full.sh --now --ref <提交>   # 跑指定提交（如要部署的提交）；只有 main 上的提交会推进 last-green
#
# 做法：在专用 worktree（缺省 <仓库>/.worktrees/nightly，没有就 git worktree add --detach）检出提交并 git clean -fdx，
# 先在轻量段锁下跑 local-ci --stage light，再按 run-gate.sh 的约定排队取门禁锁（/tmp/shop-spi-gate.lock，先来后到的票据目录
# /tmp/shop-spi-gate.queue；等锁不抢锁；部署在等锁时让部署先走），持锁期间停本机 dev（compose 项目 shop）与 staging 容器、跑 --stage heavy，结束后恢复并只释放自己的锁。
# 停 dev 是为了腾内存：开发机 Colima 只有 8 GB，dev 常驻约 4 GB，两者同开时测试用的 MySQL 会被 OOM 杀掉（platform-spi #939）。
# 取代码：remote（开发机上走 SSH）失败就改走 HTTPS（仓库公开，不需要凭证），都失败按 SHOP_NIGHTLY_FETCH_TRIES 重试，仍失败退出 2。
# 以 SHOP_GATE_FORCE_FULL=1、基线 = 该提交本身运行：强制全量 14 道（含 images）。
# 结果：~/.cache/shop-gate/nightly/<美东日期>-<短 sha>.md；通过时推进 last-green（只前进、不后退）并追加 green.log。
# 失败时开 GitHub issue（标签 nightly-gate，不存在先建；同一提交不重复开），写失败的道、失败用例、last-green..本次的提交列表。
# 镜像漏洞扫描（platform-spi #933）：重段带 SHOP_GATE_IMAGE_SCAN=1，images 道删镜像前扫描（scripts/ci/image-scan.sh），只报告、不影响通过与否；
# 有高危时另开 issue（标签 nightly-image-scan，同一提交不重复开），报告里附扫描汇总。
#
# 环境变量（测试与特殊情况用）：SHOP_NIGHTLY_REPO（主仓库，缺省本脚本所在仓库的主 worktree）、SHOP_NIGHTLY_WT、SHOP_NIGHTLY_DIR、
# SHOP_NIGHTLY_REMOTE（缺省 github）、GH_REPO、SHOP_NIGHTLY_GH（gh 命令）、SHOP_NIGHTLY_LOCAL_CI（替换 local-ci 命令）、
# SHOP_GATE_LOCK / SHOP_GATE_QUEUE / SHOP_GATE_LIGHT_LOCK、SHOP_NIGHTLY_PAUSE_STAGING（0 不停 staging）、SHOP_NIGHTLY_PAUSE_DEV（0 不停 dev）、
# SHOP_NIGHTLY_FETCH_URL（备用取代码地址，空为不用）、SHOP_NIGHTLY_FETCH_TRIES（取代码最多几次，缺省 10）、SHOP_NIGHTLY_FETCH_WAIT（两次之间的秒数，缺省 180）、SHOP_NIGHTLY_POLL（等锁轮询秒数）、SHOP_NIGHTLY_DOCKER（docker 命令）、SHOP_NIGHTLY_YIELD_TO_DEPLOY（0 不给部署让路，仅自测用）。
set -uo pipefail

NOW=0; REF=""
while [ $# -gt 0 ]; do
  case "$1" in
    --now) NOW=1; shift ;;
    --ref) REF=${2:?--ref <提交>}; shift 2 ;;
    --ref=*) REF=${1#--ref=}; shift ;;
    -h|--help) sed -n '2,23p' "$0"; exit 0 ;;
    *) echo "未知参数 $1（--now、--ref <提交>）" >&2; exit 2 ;;
  esac
done

export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"
export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@25}
# 每晚全量强制更新 trivy 漏洞库（PR 门禁在库 7 天内不联网更新，见 scripts/security/trivy-scan.sh）
export TRIVY_DB_MAX_AGE_HOURS=0
SELF_DIR=$(cd "$(dirname "$0")" && pwd)
default_repo() { # 主 worktree（git worktree list 第一行）
  git -C "$SELF_DIR" worktree list --porcelain 2>/dev/null | sed -n '1s/^worktree //p'
}
REPO=${SHOP_NIGHTLY_REPO:-$(default_repo)}
[ -n "$REPO" ] && [ -d "$REPO" ] || { echo "找不到主仓库（SHOP_NIGHTLY_REPO）" >&2; exit 2; }
WT=${SHOP_NIGHTLY_WT:-$REPO/.worktrees/nightly}
DIR=${SHOP_NIGHTLY_DIR:-$HOME/.cache/shop-gate/nightly}
REMOTE=${SHOP_NIGHTLY_REMOTE:-github}
GH_REPO=${GH_REPO:-yangdy-buji/shopping}
GH=${SHOP_NIGHTLY_GH:-gh}
L=${SHOP_GATE_LOCK:-/tmp/shop-spi-gate.lock}
Q=${SHOP_GATE_QUEUE:-/tmp/shop-spi-gate.queue}
LL=${SHOP_GATE_LIGHT_LOCK:-/tmp/shop-spi-gate-light.lock}
POLL=${SHOP_NIGHTLY_POLL:-20}
DOCKER=${SHOP_NIGHTLY_DOCKER:-docker}
YIELD=${SHOP_NIGHTLY_YIELD_TO_DEPLOY:-1}  # 1：有部署在等锁 / 在跑时让部署先走（同 run-gate.sh）；自测设 0，免受本机真实部署影响
mkdir -p "$DIR" "$Q"
log() { echo "[nightly $(date '+%F %T')] $*"; }

FETCH_TRIES=${SHOP_NIGHTLY_FETCH_TRIES:-10}; FETCH_WAIT=${SHOP_NIGHTLY_FETCH_WAIT:-180}
FETCH_URL=${SHOP_NIGHTLY_FETCH_URL-https://github.com/$GH_REPO.git}
fetch_main() {
  git -C "$REPO" fetch -q "$REMOTE" main && return 0
  [ -n "$FETCH_URL" ] || return 1
  log "从 $REMOTE 取代码失败，改走 $FETCH_URL"
  GIT_TERMINAL_PROMPT=0 git -C "$REPO" fetch -q "$FETCH_URL" "+refs/heads/main:refs/remotes/$REMOTE/main"
}
try=1
until fetch_main; do
  [ "$try" -lt "$FETCH_TRIES" ] || { log "git fetch $REMOTE main 失败（已试 $try 次），本次没有跑全量"; exit 2; }
  log "git fetch $REMOTE main 失败（第 $try 次），${FETCH_WAIT} 秒后重试"
  try=$((try + 1)); sleep "$FETCH_WAIT"
done
MAIN=$(git -C "$REPO" rev-parse "$REMOTE/main")
SHA=$(git -C "$REPO" rev-parse --verify -q "${REF:-$REMOTE/main}^{commit}") || { log "找不到提交 ${REF}"; exit 2; }
SHORT=$(git -C "$REPO" rev-parse --short "$SHA")
DAY=$(TZ=America/New_York date +%F)
REPORT="$DIR/$DAY-$SHORT.md"
if [ $NOW = 0 ] && ls "$DIR"/*-"$SHORT".md >/dev/null 2>&1; then
  log "$SHORT 已有全量结果（$(ls "$DIR"/*-"$SHORT".md | tail -n 1)），跳过；要重跑加 --now"; exit 0
fi

# ---- worktree ----
if [ ! -e "$WT/.git" ]; then
  mkdir -p "$(dirname "$WT")"
  git -C "$REPO" worktree add -q --detach "$WT" "$SHA" || { log "git worktree add 失败"; exit 2; }
else
  git -C "$WT" checkout -q --detach -f "$SHA" || { log "检出 $SHORT 失败"; exit 2; }
fi
git -C "$WT" clean -q -fdx
log "worktree $WT 检出 $SHORT"

if [ -n "${SHOP_NIGHTLY_LOCAL_CI:-}" ]; then read -r -a LOCAL_CI <<< "$SHOP_NIGHTLY_LOCAL_CI"; else LOCAL_CI=(bash "$WT/scripts/ci/local-ci.sh"); fi
STARTED=$(date -u +%FT%TZ); T0=$SECONDS
HELD_L=0; HELD_LL=0; TICKET=""; PAUSED=""
resume_paused() { # 恢复本次暂停的容器；失败只记日志，不影响门禁结果
  [ -n "$PAUSED" ] || return 0
  echo "$PAUSED" | xargs $DOCKER start >/dev/null 2>&1 || log "恢复容器失败，请检查：$(echo $PAUSED)"
  PAUSED=""
}
cleanup() {
  resume_paused
  [ -n "$TICKET" ] && rm -f "$TICKET"
  [ $HELD_LL = 1 ] && [ "$(cat "$LL/pid" 2>/dev/null)" = "$$" ] && rm -rf "$LL"
  [ $HELD_L = 1 ] && [ "$(cat "$L/pid" 2>/dev/null)" = "$$" ] && rm -rf "$L"
  return 0
}
trap cleanup EXIT; trap 'exit 130' INT; trap 'exit 143' TERM
stale() { # 锁目录的持有者已退出（pid 文件非空且进程不在）
  local o; o=$(cat "$1/pid" 2>/dev/null); [ -n "$o" ] && ! kill -0 "$o" 2>/dev/null
}

PREFLIGHT=""
$DOCKER info >/dev/null 2>&1 || PREFLIGHT="docker 不可达（Colima 未启动？）"

if [ -z "$PREFLIGHT" ]; then
  # ---- 轻量段（与别的轻量段互斥：trivy 漏洞库缓存共用）----
  until mkdir "$LL" 2>/dev/null; do stale "$LL" && { rm -rf "$LL"; continue; }; sleep "$POLL"; done
  echo $$ > "$LL/pid"; HELD_LL=1
  log "轻量段开始"
  SHOP_GATE_FORCE_FULL=1 "${LOCAL_CI[@]}" "$WT" "$SHA" --stage light > "$DIR/.light-$SHORT.log" 2>&1
  rm -rf "$LL"; HELD_LL=0

  # ---- 重段：按 run-gate.sh 的票据排队取门禁锁 ----
  TICKET="$Q/$(date +%s)-$$"; echo "$WT" > "$TICKET"
  log "排队等门禁锁 $L"
  while :; do
    head=""
    for f in $(ls "$Q" 2>/dev/null | sort -n); do p=${f#*-}; if kill -0 "$p" 2>/dev/null; then head=$f; break; else rm -f "$Q/$f"; fi; done
    if [ "$Q/$head" = "$TICKET" ] && { [ "$YIELD" = 0 ] || ! pgrep -f "gate-lock-wait\.sh" >/dev/null; } && mkdir "$L" 2>/dev/null; then break; fi
    stale "$L" && rm -rf "$L"
    sleep "$POLL"
  done
  echo $$ > "$L/pid"; HELD_L=1; rm -f "$TICKET"; TICKET=""
  while [ "$YIELD" = 1 ] && pgrep -f "^[^ ]*bash [^ ]*deploy-dev-local\.sh" >/dev/null; do sleep 30; done
  PAUSED=$({
    [ "${SHOP_NIGHTLY_PAUSE_STAGING:-1}" = 1 ] && $DOCKER ps --filter name=shop-staging- --format '{{.Names}}'
    [ "${SHOP_NIGHTLY_PAUSE_DEV:-1}" = 1 ] && $DOCKER ps --filter label=com.docker.compose.project=shop --format '{{.Names}}'
  } 2>/dev/null | sort -u)
  if [ -n "$PAUSED" ]; then
    log "暂停 dev / staging 容器 $(echo "$PAUSED" | wc -l | tr -d ' ') 个，结束后恢复"
    echo "$PAUSED" | xargs $DOCKER stop >/dev/null 2>&1
  fi
  log "取得门禁锁，重段开始"
  SHOP_GATE_FORCE_FULL=1 SHOP_GATE_IMAGE_SCAN=1 "${LOCAL_CI[@]}" "$WT" "$SHA" --stage heavy > "$DIR/.heavy-$SHORT.log" 2>&1
  resume_paused
  rm -rf "$L"; HELD_L=0
fi

# ---- 结果 ----
OUT="$WT/target/local-ci"; SUM="$OUT/summary.md"
GREEN=0
if [ -z "$PREFLIGHT" ] && [ -f "$SUM" ] && grep -q '^模式：全量' < <(head -n 1 "$SUM") \
  && bash "$WT/scripts/ci/merge-check.sh" "$WT" "$SHA" > "$DIR/.merge-check-$SHORT.log" 2>&1; then
  GREEN=1
fi
LAST=$(cat "$DIR/last-green" 2>/dev/null)
if [ -n "$LAST" ] && git -C "$REPO" cat-file -e "$LAST^{commit}" 2>/dev/null; then
  RANGE=$(git -C "$REPO" log --oneline "$LAST..$SHA" 2>/dev/null | head -n 100)
  LAST_DESC="$(git -C "$REPO" log -1 --format='%h %s' "$LAST")"
else
  RANGE=$(git -C "$REPO" log --oneline -20 "$SHA"); LAST_DESC="（尚无全量通过记录，下面是最近 20 个提交）"
fi
failed_gates() { grep '失败' "$SUM" 2>/dev/null | sed -n 's/^| \([^ |]*\) | .*/\1/p'; }
failed_tests() { # surefire 的失败 / 错误用例；前端 vitest 的 FAIL 行
  grep -hE '<<< (FAILURE|ERROR)!' "$OUT/backend-verify.log" 2>/dev/null | sed -E 's/^\[ERROR\] *//; s/ +-- Time elapsed.*//; s/ +Time elapsed.*//' | sort -u | head -n 50
  grep -hE '^ *(FAIL|×) ' "$OUT/frontend.log" 2>/dev/null | sort -u | head -n 30
}
{
  echo "# 每晚全量门禁 $DAY ${SHORT}：$([ $GREEN = 1 ] && echo 通过 || echo 未通过)"
  echo
  echo "- 提交：\`$SHA\`（$(git -C "$REPO" log -1 --format='%s' "$SHA")）"
  echo "- main：\`$(git -C "$REPO" rev-parse --short "$MAIN")\`$([ "$SHA" = "$MAIN" ] && echo "（即本次提交）")"
  echo "- 开始 ${STARTED}，耗时 $(( (SECONDS - T0) / 60 )) 分钟；worktree \`$WT\`"
  echo "- 上次全量通过：$LAST_DESC"
  [ -n "$PREFLIGHT" ] && echo "- 预检失败：$PREFLIGHT"
  if [ $GREEN = 0 ]; then
    echo; echo "## 失败的道"; failed_gates | sed 's/^/- /'
    [ -f "$SUM" ] || echo "- 没有生成 summary.md（见 $DIR/.light-$SHORT.log、.heavy-$SHORT.log）"
    echo; echo "## 失败用例"; ft=$(failed_tests); [ -n "$ft" ] && echo "$ft" | sed 's/^/- /' || echo "- （未从日志提取到，见各道日志 $OUT/<道>.log）"
    echo; echo "## 上次通过以来的提交（便于定位）"; echo '```'; echo "$RANGE"; echo '```'
  fi
  echo; echo "## 汇总"; [ -f "$SUM" ] && cat "$SUM" || echo "（无）"
  [ -f "$OUT/timings.tsv" ] && { echo; echo "## 各道耗时（秒）"; echo '```'; cat "$OUT/timings.tsv"; echo '```'; }
  [ -f "$OUT/image-scan.md" ] && { echo; echo "## 镜像漏洞扫描（只报告、不影响通过与否）"; cat "$OUT/image-scan.md"; }
} > "$REPORT"
log "结果写入 $REPORT"

# ---- 镜像扫描有高危：另开 issue（不影响 GREEN；同一提交不重复）----
if grep -q '^镜像扫描：高危' < <(head -n 1 "$OUT/image-scan.md" 2>/dev/null); then
  if [ -e "$DIR/image-issued-$SHA" ]; then
    log "$SHORT 镜像扫描 issue 已开过（$(cat "$DIR/image-issued-$SHA")）"
  else
    $GH label create nightly-image-scan --repo "$GH_REPO" --color D93F0B --description "每晚镜像漏洞扫描有高危（scripts/ci/image-scan.sh）" >/dev/null 2>&1 || true
    ibody="$DIR/.image-issue-$SHORT.md"
    { echo "每晚全量 $DAY 在 \`$SHA\` 上构建的镜像有 HIGH / CRITICAL 漏洞（有修复版本）。升级基础镜像或依赖后关闭；确认可接受的写进 .trivyignore（写明理由与复核日期）。"; echo; head -c 60000 "$OUT/image-scan.md"; } > "$ibody"
    if url=$($GH issue create --repo "$GH_REPO" --label nightly-image-scan --title "nightly 镜像扫描有高危：${SHORT}（$(head -n 1 "$OUT/image-scan.md" | sed 's/^镜像扫描：//')）" --body-file "$ibody" 2>&1); then
      echo "$url" > "$DIR/image-issued-$SHA"; log "已开镜像扫描 issue $url"
    else
      log "开镜像扫描 issue 失败：$url"
    fi
  fi
fi

if [ $GREEN = 1 ]; then
  echo "$SHA $(date -u +%FT%TZ)" >> "$DIR/green.log"
  # last-green 只前进：只有 main 上的提交、且是原 last-green 的后代（或原值缺失 / 不可解析）才更新
  if git -C "$REPO" merge-base --is-ancestor "$SHA" "$MAIN" \
    && { [ -z "$LAST" ] || ! git -C "$REPO" cat-file -e "$LAST^{commit}" 2>/dev/null || git -C "$REPO" merge-base --is-ancestor "$LAST" "$SHA"; }; then
    echo "$SHA" > "$DIR/last-green.tmp" && mv "$DIR/last-green.tmp" "$DIR/last-green"
    log "last-green → $SHORT"
  fi
  exit 0
fi

# ---- 失败：开 issue（同一提交不重复）----
TITLE="nightly 全量门禁失败：$SHORT"
if [ -e "$DIR/issued-$SHA" ]; then
  log "$SHORT 已开过 issue（$(cat "$DIR/issued-$SHA")），不重复开"
elif existing=$($GH issue list --repo "$GH_REPO" --label nightly-gate --state all --search "$SHORT in:title" --json url -q '.[0].url' 2>/dev/null) && [ -n "$existing" ]; then
  echo "$existing" > "$DIR/issued-$SHA"; log "已有 issue ${existing}，不重复开"
else
  $GH label create nightly-gate --repo "$GH_REPO" --color B60205 --description "每晚全量门禁失败（scripts/ci/nightly-full.sh）" >/dev/null 2>&1 || true
  body="$DIR/.issue-$SHORT.md"; head -c 60000 "$REPORT" > "$body"
  if url=$($GH issue create --repo "$GH_REPO" --label nightly-gate --title "$TITLE" --body-file "$body" 2>&1); then
    echo "$url" > "$DIR/issued-$SHA"; log "已开 issue $url"
  else
    log "开 issue 失败：$url"
  fi
fi
exit 1
