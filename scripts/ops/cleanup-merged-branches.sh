#!/usr/bin/env bash
# 定时清理已合并进 main 的分支与 worktree（用户 2026-12-14、12-19 要求；runbook docs/runbook/branch-cleanup.md）。
# 定时任务见 deploy/launchd/com.yuanyuan.branch-cleanup.plist（每小时一次，远程分支每天只清一次），安装 deploy/launchd/install-branch-cleanup.sh。
#
#   scripts/ops/cleanup-merged-branches.sh             # 清理
#   scripts/ops/cleanup-merged-branches.sh --dry-run   # 只列出会删什么，不动
#
# 判定「已合并」：
#   本地分支：是主远程 main（缺省 github/main）的祖先，或全部提交在 main 上都有等价补丁（git cherry 全为 -，如合并时被拼进别的分支），
#             或 GitHub 上有已合并的 PR、且 PR 的最后提交就是本地分支的提交（squash 合并）。
#   分离 HEAD 的 worktree：检出的提交是 main 的祖先（名字在 SHOP_CLEANUP_KEEP_WT 里的不动）。
#   远程分支：是该远程自己的 main 的祖先（只认祖先，更保守）。
# 一律跳过：main / master / 仓库默认分支 / GitHub 受保护分支；GitHub 上还有 open PR 的分支（合并列车与各线程在用的都在这里）；
#   同名远程分支还有没合进 main 的提交的本地分支；检出在主 worktree 的分支；
#   worktree 有改动（缓存文件 __pycache__、.DS_Store、*.pyc 除外）、被 git worktree lock、有进程以它为当前目录、
#   或最近有过 git 操作的：PR 已合并且没有新提交的分支看 SHOP_CLEANUP_MERGED_FRESH_HOURS 小时（缺省 1），其余看 SHOP_CLEANUP_FRESH_HOURS 小时（缺省 6）。
# 查不到 open PR 列表（gh 未登录、断网）时整次不删，退出码 3。
#
# 环境变量：SHOP_CLEANUP_REPO（主仓库，缺省本脚本所在仓库的主 worktree）、SHOP_CLEANUP_REMOTES（缺省 "github origin"，第一个为主远程）、
#   GH_REPO（缺省 yangdy-buji/shopping）、SHOP_CLEANUP_GH（gh 命令，测试用桩）、SHOP_CLEANUP_FRESH_HOURS、SHOP_CLEANUP_MERGED_FRESH_HOURS、SHOP_CLEANUP_LOCK、
#   SHOP_CLEANUP_KEEP_WT（不清的分离 HEAD worktree 目录名，缺省 "nightly deploy"）、
#   SHOP_CLEANUP_REMOTE_STAMP（设了就每天只清一次远程分支，日期记在这个文件）、
#   SHOP_CLEANUP_SELF_UPDATE=1（定时任务用：main 上的脚本有更新时先换掉自己再跑）。
set -uo pipefail

DRY=0
case "${1:-}" in
  --dry-run) DRY=1 ;;
  "") ;;
  -h|--help) sed -n '2,27p' "$0"; exit 0 ;;
  *) echo "未知参数 $1（--dry-run）" >&2; exit 2 ;;
esac

export GIT_OPTIONAL_LOCKS=0 # git status 不回写 index，否则检查本身会让 worktree 看起来“刚用过”
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"
SELF_DIR=$(cd "$(dirname "$0")" && pwd)
REPO=${SHOP_CLEANUP_REPO:-$(git -C "$SELF_DIR" worktree list --porcelain 2>/dev/null | sed -n '1s/^worktree //p')}
[ -n "$REPO" ] && [ -d "$REPO" ] || { echo "找不到主仓库（SHOP_CLEANUP_REPO）" >&2; exit 2; }
read -r -a REMOTES <<< "${SHOP_CLEANUP_REMOTES:-github origin}"
PRIMARY=${REMOTES[0]}
GH_REPO=${GH_REPO:-yangdy-buji/shopping}
GH=${SHOP_CLEANUP_GH:-gh}
FRESH_HOURS=${SHOP_CLEANUP_FRESH_HOURS:-6}
MERGED_FRESH_HOURS=${SHOP_CLEANUP_MERGED_FRESH_HOURS:-1}
KEEP_WT=${SHOP_CLEANUP_KEEP_WT:-nightly deploy}
REMOTE_STAMP=${SHOP_CLEANUP_REMOTE_STAMP:-}
LOCK=${SHOP_CLEANUP_LOCK:-/tmp/shop-branch-cleanup.lock}
g() { git -C "$REPO" "$@"; }
log() { echo "[branch-cleanup $(date '+%F %T')] $*"; }

mkdir "$LOCK" 2>/dev/null || { log "另一个清理在跑（${LOCK}），跳过"; exit 0; }
trap 'rmdir "$LOCK" 2>/dev/null' EXIT

log "开始（仓库 ${REPO}，远程 ${REMOTES[*]}$([ $DRY = 1 ] && echo '，只列出不删')）"
for r in "${REMOTES[@]}"; do
  g fetch -q --prune "$r" || { log "git fetch $r 失败，本次不删"; exit 2; }
done
MAIN="$PRIMARY/main"
g rev-parse -q --verify "$MAIN" >/dev/null || { log "找不到 ${MAIN}，本次不删"; exit 2; }

# 定时任务跑的是安装时复制的副本：main 上的脚本变了就换掉副本、用新版重跑（语法不过则继续用旧版）
if [ "${SHOP_CLEANUP_SELF_UPDATE:-}" = 1 ]; then
  self="$SELF_DIR/$(basename "$0")"; new="$self.new"
  if g show "$MAIN:scripts/ops/cleanup-merged-branches.sh" > "$new" 2>/dev/null && [ -s "$new" ] && bash -n "$new" 2>/dev/null; then
    if cmp -s "$new" "$self"; then rm -f "$new"; else
      chmod +x "$new" && mv "$new" "$self"
      log "脚本已更新到 ${MAIN} 的版本，重新运行"
      rmdir "$LOCK" 2>/dev/null
      SHOP_CLEANUP_SELF_UPDATE=0 exec /bin/bash "$self" "$@"
    fi
  else rm -f "$new"; log "取不到 ${MAIN} 的脚本或语法不过，用现有副本"; fi
fi

# 保留集合：open PR 分支、默认与受保护分支
OPEN=$("$GH" pr list --repo "$GH_REPO" --state open --limit 1000 --json headRefName --jq '.[].headRefName') \
  || { log "查不到 open PR 列表（gh 未登录或断网），本次不删"; exit 3; }
DEFAULT=$("$GH" api "repos/$GH_REPO" --jq .default_branch 2>/dev/null || echo main)
PROTECTED=$("$GH" api "repos/$GH_REPO/branches?protected=true&per_page=100" --jq '.[].name' 2>/dev/null || true)
KEEP=$(printf '%s\n' main master HEAD "$DEFAULT" $PROTECTED $OPEN | sort -u)
keep() { grep -qxF -- "$1" <<< "$KEEP"; }

# 已合并 PR 的「分支名 最后提交」；查不到时当作没有，只少认 squash 合并
MERGED_PRS=$("$GH" pr list --repo "$GH_REPO" --state merged --limit 300 --json headRefName,headRefOid \
  --jq '.[] | .headRefName + " " + .headRefOid' 2>/dev/null || true)
merged_pr() { grep -qxF -- "$1 $(g rev-parse "refs/heads/$1")" <<< "$MERGED_PRS"; }

merged_local() { # 祖先，或已合并 PR 的最后提交，或全部提交都有等价补丁
  local b=$1 c
  merged_pr "$b" && return 0
  g merge-base --is-ancestor "refs/heads/$b" "$MAIN" && return 0
  c=$(g cherry "$MAIN" "refs/heads/$b" 2>/dev/null) || return 1
  [ -n "$c" ] && ! grep -q '^+' <<< "$c"
}
remote_has_newer() { # 同名远程分支有没合进 main 的提交
  local b=$1 r tip
  tip=$(g rev-parse "refs/heads/$b")
  for r in "${REMOTES[@]}"; do
    g rev-parse -q --verify "refs/remotes/$r/$b" >/dev/null || continue
    merged_pr "$b" && [ "$(g rev-parse "refs/remotes/$r/$b")" = "$tip" ] && continue
    g merge-base --is-ancestor "refs/remotes/$r/$b" "$MAIN" || return 0
  done
  return 1
}
MAIN_WT=$(g worktree list --porcelain | sed -n '1s/^worktree //p')
wt_of() { # 分支所在 worktree 路径（没有就空）
  g worktree list --porcelain | awk -v ref="refs/heads/$1" '/^worktree /{w=substr($0,10)} $0=="branch " ref {print w}'
}
mtime() { # 修改时间（秒）：GNU stat 用 -c %Y，BSD / macOS 用 -f %m（GNU 的 -f 是文件系统信息，会先输出再报错，所以先试 -c 并核对是整数）
  local t
  t=$(stat -c %Y "$1" 2>/dev/null) && [[ $t =~ ^[0-9]+$ ]] && { echo "$t"; return; }
  t=$(stat -f %m "$1" 2>/dev/null) && [[ $t =~ ^[0-9]+$ ]] && { echo "$t"; return; }
  echo 0
}
wt_busy() { # 有理由不删这个 worktree 时输出原因（第二个参数：多少小时内用过算在用）
  local wt=$1 hours=${2:-$FRESH_HOURS} gd dirty now newest f
  [ "$wt" = "$MAIN_WT" ] && { echo "主 worktree"; return; }
  [ -d "$wt" ] || return 0
  gd=$(git -C "$wt" rev-parse --absolute-git-dir 2>/dev/null)
  [ -n "$gd" ] && [ -f "$gd/locked" ] && { echo "worktree 已锁定"; return; }
  dirty=$(git -C "$wt" status --porcelain 2>/dev/null | grep -vE '(__pycache__/|\.pyc$|\.DS_Store$)')
  [ -n "$dirty" ] && { echo "worktree 有未提交改动"; return; }
  # 不用 lsof | grep -q：pipefail 下 grep 先退出会让 lsof 收到 SIGPIPE、整条管道判失败，漏判“有进程在用”而删掉正在用的 worktree。
  # 路径按字面比较（不当正则），等于该目录或在它下面都算
  if command -v lsof >/dev/null \
     && awk -v p="n$wt" '$0 == p || index($0, p "/") == 1 { f = 1 } END { exit !f }' < <(lsof -a -d cwd -Fn 2>/dev/null); then
    echo "有进程在用"; return
  fi
  now=$(date +%s); newest=0
  for f in "$gd/index" "$gd/HEAD" "$gd/logs/HEAD"; do
    [ -e "$f" ] && [ "$(mtime "$f")" -gt "$newest" ] && newest=$(mtime "$f")
  done
  [ $((now - newest)) -lt $((hours * 3600)) ] && { echo "${hours} 小时内有过 git 操作"; return; }
  return 0
}

n_local=0; n_wt=0; skipped=()
for b in $(g for-each-ref --format='%(refname:short)' refs/heads/); do
  keep "$b" && continue
  merged_local "$b" || continue
  if remote_has_newer "$b"; then skipped+=("本地 ${b}：远程同名分支有新提交"); continue; fi
  wt=$(wt_of "$b")
  if [ -n "$wt" ]; then
    hours=$FRESH_HOURS; merged_pr "$b" && hours=$MERGED_FRESH_HOURS
    why=$(wt_busy "$wt" "$hours")
    if [ -n "$why" ]; then skipped+=("本地 ${b}（${wt}）：$why"); continue; fi
    log "删 worktree $wt"
    if [ $DRY = 0 ]; then g worktree remove --force "$wt" || { skipped+=("本地 ${b}：删 worktree 失败"); continue; }; fi
    n_wt=$((n_wt + 1))
  fi
  log "删本地分支 $b"
  [ $DRY = 0 ] && { g branch -D "$b" >/dev/null || { skipped+=("本地 ${b}：删除失败"); continue; }; }
  n_local=$((n_local + 1))
done

# 分离 HEAD 的 worktree（验证、彩排用完留下的）
while IFS=$'\t' read -r wt sha; do
  [ -n "$wt" ] && [ "$wt" != "$MAIN_WT" ] && [ -d "$wt" ] || continue
  case " $KEEP_WT " in *" $(basename "$wt") "*) continue ;; esac
  if ! g merge-base --is-ancestor "$sha" "$MAIN"; then skipped+=("分离 HEAD ${wt}：提交没合进 main"); continue; fi
  why=$(wt_busy "$wt")
  if [ -n "$why" ]; then skipped+=("分离 HEAD ${wt}：$why"); continue; fi
  log "删 worktree ${wt}（分离 HEAD ${sha:0:9}）"
  if [ $DRY = 0 ]; then g worktree remove --force "$wt" || { skipped+=("分离 HEAD ${wt}：删除失败"); continue; }; fi
  n_wt=$((n_wt + 1))
done < <(g worktree list --porcelain | awk '/^worktree /{w=substr($0,10)} /^HEAD /{h=$2} $0=="detached"{print w "\t" h}')
[ $DRY = 0 ] && g worktree prune

remote_counts=""
if [ -n "$REMOTE_STAMP" ] && [ "$(cat "$REMOTE_STAMP" 2>/dev/null)" = "$(date +%F)" ]; then
  remote_counts=" 今天已清过"; REMOTES=()
fi
for r in "${REMOTES[@]+"${REMOTES[@]}"}"; do
  rmain="refs/remotes/$r/main"
  g rev-parse -q --verify "$rmain" >/dev/null || { skipped+=("远程 ${r}：没有 main，整个跳过"); continue; }
  list=()
  for ref in $(g for-each-ref --format='%(refname)' "refs/remotes/$r/"); do
    b=${ref#refs/remotes/$r/}
    keep "$b" && continue
    g merge-base --is-ancestor "$ref" "$rmain" && list+=("$b")
  done
  n=${#list[@]}
  if [ "$n" -gt 0 ]; then
    printf '%s\n' "${list[@]}" | sed "s|^|[$r] |"
    if [ $DRY = 0 ]; then
      ok=0
      for ((i = 0; i < n; i += 30)); do
        chunk=("${list[@]:i:30}")
        if g push -q "$r" --delete "${chunk[@]}"; then ok=$((ok + ${#chunk[@]})); else
          for b in "${chunk[@]}"; do g push -q "$r" --delete "$b" && ok=$((ok + 1)) || skipped+=("远程 $r/${b}：删除失败"); done
        fi
      done
      n=$ok
    fi
  fi
  remote_counts="$remote_counts $r $n"
done
[ -n "$REMOTE_STAMP" ] && [ $DRY = 0 ] && [ ${#REMOTES[@]} -gt 0 ] && date +%F > "$REMOTE_STAMP"

log "完成：本地分支 ${n_local}、worktree ${n_wt}、远程${remote_counts:- 无}$([ $DRY = 1 ] && echo '（只列出）')"
for s in "${skipped[@]+"${skipped[@]}"}"; do log "跳过 $s"; done
exit 0
