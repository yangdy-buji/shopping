#!/usr/bin/env bash
# 本机门禁锁（/tmp/shop-spi-gate.lock，mkdir 锁，目录里的 pid 文件记持锁进程）的取锁等待器，供 deploy-dev-local.sh 使用。
# 原因：部署的镜像构建（容器内整套编译）与门禁（local-ci.sh 全量 mvn verify）同时跑会让 Colima VM OOM（exit 137）。
#
# 用法（由 deploy-dev-local.sh 在开头 exec 进来，不要直接调用）：
#   bash scripts/lib/gate-lock-wait.sh <被保护的脚本> [参数…]
# 取到锁后把自己的 pid 写进 pid 文件，再以 SHOP_GATE_LOCK_HELD=1 exec 回被保护的脚本（exec 不换 pid，pid 文件始终指向
# 真正持锁的部署进程；部署退出时由 release_gate_lock 释放，被 SIGKILL 时由下一个取锁者按陈旧锁清掉）。
#
# 为什么等待要放在这个单独的进程名下（防死锁）：门禁包装脚本 run-gate.sh 取到锁之后，还会等
#   pgrep -f "^[^ ]*bash [^ ]*deploy-dev-local\.sh"
# 匹配不到为止（部署进行中不跑门禁）。如果部署在 deploy-dev-local.sh 自己的进程名下等锁，就可能出现：门禁 A 放锁 →
# 门禁 B 抢先拿到锁 → B 看到正在等锁的部署进程、等它结束 → 部署等 B 的锁，互相等待、永不结束。
# 这里等锁时的命令行是 "bash scripts/lib/gate-lock-wait.sh scripts/deploy-dev-local.sh"，上面的模式要求 bash 后面紧跟的
# 第一个参数就是 deploy-dev-local.sh，因此匹配不到，门禁不会等一个还在排队的部署；取到锁后 exec 回 deploy-dev-local.sh，
# 命令行恢复为可匹配，门禁（此时排在锁外）照旧在锁上排队。两边都是"先取锁、再干活"，不会互等。
#
# 环境变量：SHOP_GATE_LOCK 锁目录（默认 /tmp/shop-spi-gate.lock）；SHOP_GATE_LOCK_POLL 轮询秒数（默认 10）；
# SHOP_GATE_LOCK_REPORT 打印"在等谁"的间隔秒数（默认 60）。
set -uo pipefail

TARGET=${1:?被保护的脚本}
shift
L=${SHOP_GATE_LOCK:-/tmp/shop-spi-gate.lock}
POLL=${SHOP_GATE_LOCK_POLL:-10}
REPORT=${SHOP_GATE_LOCK_REPORT:-60}

started=$SECONDS
last_report=-1
until mkdir "$L" 2>/dev/null; do
  # 陈旧锁判定与 run-gate.sh 相同：pid 文件非空且该进程已不存在 → 删锁重试（pid 文件尚未写入的瞬间不算陈旧）
  holder=$(cat "$L/pid" 2>/dev/null || true)
  if [ -n "$holder" ] && ! kill -0 "$holder" 2>/dev/null; then
    rm -rf "$L"
    continue
  fi
  waited=$((SECONDS - started))
  if [ "$last_report" -lt 0 ] || [ $((waited - last_report)) -ge "$REPORT" ]; then
    who=$( [ -n "$holder" ] && ps -o command= -p "$holder" 2>/dev/null | cut -c1-200 )
    echo "==> 等门禁锁 ${L}（已等 ${waited}s）：持锁 pid ${holder:-（未写入）} ${who:-}" >&2
    last_report=$waited
  fi
  sleep "$POLL"
done
echo $$ > "$L/pid"
export SHOP_GATE_LOCK="$L"
[ "$((SECONDS - started))" -gt 0 ] && echo "==> 已取得门禁锁 ${L}（等了 $((SECONDS - started))s）" >&2
SHOP_GATE_LOCK_HELD=1 exec bash "$TARGET" "$@"
