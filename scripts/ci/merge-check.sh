#!/usr/bin/env bash
# 合并前核对门禁汇总：用法 merge-check.sh <worktree>。14 道全“通过”且失败数为 0 才退出 0。
# 不要用后台任务或包装命令的退出码判断门禁结果（2026-11-03 #103 因此带着失败合入）。
s="$1/target/local-ci/summary.md"
p=$(grep -c '| 通过 |' "$s"); f=$(grep -c '失败' "$s")
grep '本地 CI 于' "$s"; echo "pass=$p fail=$f head=$(git -C "$1" rev-parse --short HEAD)"
[ "$p" = 14 ] && [ "$f" = 0 ]
