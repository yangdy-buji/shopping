#!/usr/bin/env bash
# 本地 CI（GitHub Actions 计费停摆期间，与 .github/workflows/ci.yml 同口径的门禁）。
# 用法：local-ci.sh <worktree 目录> <基线分支，默认 main>；结果摘要写到 <worktree>/target/local-ci/summary.md
# 两种模式（platform-spi #95）：<基线>...HEAD 的改动全部在文档白名单内（判定见 scripts/ci/docs_only.py，用基线上的版本）时为
# 「纯文档」，只跑 commitlint、table-owners、migrations、gitleaks、semgrep（扫描，跳过规则自测），其余 9 道记「跳过（纯文档）」；
# 否则为「全量」，14 道都跑。summary.md 首行写模式。
set -uo pipefail
WT=${1:?worktree}; BASE=${2:-main}
cd "$WT" || exit 2
export JAVA_HOME=/opt/homebrew/opt/openjdk@25 TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
# commitlint 依赖放在仓库外，首次自动安装
CL=${COMMITLINT_DIR:-$HOME/.cache/shop-ci/commitlint}
[ -x "$CL/node_modules/.bin/commitlint" ] || { mkdir -p "$CL" && (cd "$CL" && npm init -y >/dev/null && npm i --silent @commitlint/cli @commitlint/config-conventional >/dev/null); }
OUT="$WT/target/local-ci"; mkdir -p "$OUT"; SUM="$OUT/summary.md"
# 判定用基线上的 docs_only.py：改动判定脚本本身的 PR 不在白名单内，也就不能靠改脚本把自己判成纯文档
DOCS_ONLY=0
if git cat-file -e "$BASE:scripts/ci/docs_only.py" 2>/dev/null; then
  git show "$BASE:scripts/ci/docs_only.py" > "$OUT/docs_only.py"
  python3 "$OUT/docs_only.py" "$BASE" > "$OUT/mode.log" 2>&1 && DOCS_ONLY=1
fi
if [ $DOCS_ONLY = 1 ]; then echo "模式：纯文档（$BASE...HEAD 只改文档，判定见 mode.log；跳过的 9 道不执行）" > "$SUM"; else echo "模式：全量" > "$SUM"; fi
echo "| 门禁 | 结果 |" >> "$SUM"; echo "| --- | --- |" >> "$SUM"
FAILED=0
run() { # 名称 命令...
  local name=$1; shift
  if "$@" > "$OUT/$name.log" 2>&1; then echo "| $name | 通过 |" >> "$SUM"; else echo "| $name | **失败**（$OUT/$name.log） |" >> "$SUM"; FAILED=1; fi
}
full() { # 只在全量模式执行的门禁；纯文档模式记「跳过（纯文档）」
  if [ $DOCS_ONLY = 1 ]; then echo "| $1 | 跳过（纯文档） |" >> "$SUM"; else run "$@"; fi
}
run commitlint bash -c "cp $WT/commitlint.config.mjs $CL/ && $CL/node_modules/.bin/commitlint --config $CL/commitlint.config.mjs --cwd $WT --from \$(git merge-base $BASE HEAD) --to HEAD"
full spotless ./mvnw -B -q spotless:check
run table-owners python3 scripts/check-table-owners.py
run migrations python3 scripts/ops/check-migrations.py "$BASE"
full script-tests python3 -m unittest discover -s scripts -p 'test_*.py'
full mocks node --test deploy/docker/easypost-mock/test.mjs deploy/docker/paypal-mock/test.mjs deploy/docker/claude-mock/test.mjs deploy/docker/posthog-mock/test.mjs deploy/docker/trend-mock/test.mjs
run gitleaks bash -c "git diff $BASE...HEAD > $OUT/patch.diff; docker run --rm -v $OUT:/scan -v $WT/.gitleaks.toml:/cfg.toml:ro ghcr.io/gitleaks/gitleaks:v8.28.0 dir /scan/patch.diff --config /cfg.toml --no-banner --redact"
full trivy-fs scripts/security/trivy-scan.sh fs
run semgrep bash -c "docker run --rm -v $WT:/src -w /src semgrep/semgrep:1.181.0 sh -c 'if [ -d .semgrep ] && [ $DOCS_ONLY = 0 ]; then for r in .semgrep/*.yml; do semgrep --test --metrics=off --config \"\$r\" \"\${r%.yml}.java\" | grep -q \"All tests passed\" || exit 1; done; fi && semgrep scan --metrics=off --config p/java --config p/typescript --config p/react --config p/owasp-top-ten --config p/secrets $( [ -d .semgrep ] && echo --config .semgrep ) --exclude docs --exclude .semgrep --exclude \"**/node_modules\" --exclude \"**/target\" --exclude \"**/.next\" --exclude \"**/dist\" --severity ERROR --error --quiet'"
if [ $DOCS_ONLY = 1 ]; then
  full backend-verify; full images
else
  # 全量 verify（与他人互斥）
  # 锁目录内记录持有者 pid；持有者已退出则视为陈旧锁
  L=/tmp/shop-full-verify.lock
  until mkdir "$L" 2>/dev/null; do
    owner=$(cat "$L/pid" 2>/dev/null)
    if [ -n "$owner" ] && ! kill -0 "$owner" 2>/dev/null; then rm -rf "$L"; continue; fi
    if [ -z "$owner" ] && [ -n "$(find "$L" -maxdepth 0 -mmin +150 2>/dev/null)" ]; then rm -rf "$L"; continue; fi
    sleep 30
  done
  echo $$ > "$L/pid"
  trap 'rm -rf "$L"' EXIT INT TERM
  full backend-verify ./mvnw -B verify
  # 镜像构建：门禁此前不构建镜像，#122 因 Dockerfile COPY 空目录导致部署失败才发现；放在互斥段内避免并发构建挤爆内存。
  # 后端镜像另核对 /app/plugins 里有 plugins/ 下每个包（平台 SPI 计划 R2）
  full images bash -c "docker build -q -t ci-buyer-web:local -f frontend/buyer-web/Dockerfile frontend && docker build -q -t ci-admin-web:local -f frontend/admin-web/Dockerfile frontend && docker build -q -t ci-app:local -f app/Dockerfile . && scripts/ci/check-image-plugins.sh ci-app:local ; rc=\$?; docker rmi ci-buyer-web:local ci-admin-web:local ci-app:local >/dev/null 2>&1; docker image prune -f >/dev/null 2>&1; exit \$rc"
  rm -rf "$L"; trap - EXIT INT TERM
fi
full diff-coverage-backend scripts/diff-coverage.sh backend "$BASE"
full frontend bash -c "cd frontend && npm ci --silent && npm run -s lint && npm run -s typecheck && npm run -s test:coverage && npm run -s build"
full diff-coverage-frontend scripts/diff-coverage.sh frontend "$BASE"
echo "" >> "$SUM"; echo "本地 CI 于 $(date -u +%FT%TZ) 在 $(git rev-parse --short HEAD) 上运行（基线 ${BASE}）" >> "$SUM"
cat "$SUM"; exit $FAILED
