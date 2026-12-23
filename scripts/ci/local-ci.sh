#!/usr/bin/env bash
# 本地 CI（PR 门禁以它为准；与 .github/workflows/ci.yml 同口径，Actions 2026-12-14 起只手动触发作后备）。
# 用法：local-ci.sh <worktree 目录> [基线分支，默认 main] [--stage light|heavy]；结果摘要写到 <worktree>/target/local-ci/summary.md
# 四种模式，summary.md 首行写模式；判定脚本一律取基线上的版本（改判定脚本的 PR 自身不能被判成简化模式）：
# - 纯文档（platform-spi #95）：scripts/ci/docs_only.py 判定改动全部在文档白名单内，只跑 commitlint、table-owners、migrations、
#   gitleaks、semgrep（扫描，跳过规则自测），其余 9 道记「跳过（纯文档）」；
# - 仅前端 / 仅后端（platform-spi #80）：scripts/ci/change_scope.py 判定。仅前端跳过 backend-verify、diff-coverage-backend，
#   仅后端跳过 frontend、diff-coverage-frontend，记「跳过（仅前端）」/「跳过（仅后端）」；其余 12 道照跑；
# - 相关（platform-spi #930，用户 2026-11-30 批准分层门禁）：change_scope.py 判为 related（除文档外只改非全局的业务模块、接口模块、
#   不缺省加载的接入包或 app 里具体的测试类）时，backend-verify 只跑改动模块及其下游模块的单测、app 里引用改动模块的集成测试与核心集
#   （选择器 scripts/ci/select_app_tests.py，结果 target/local-ci/selected-tests.txt；整个反应堆照常编译打包，用 -Dtest 过滤）；
#   diff-coverage-backend 照跑，基于本次运行的覆盖率（跑前删掉各模块 target/jacoco.exec，免得旧数据混入）；跳过 frontend、
#   diff-coverage-frontend，记「跳过（相关）」。选择器失败时退回仅后端（整套 verify）。全量每晚在 main 上跑（scripts/ci/nightly-full.sh），
#   staging 部署前核对（scripts/lib/full-gate-check.sh）；
# - 全量：14 道都跑。
# images 按需（#930，各模式）：change_scope.py --images 判定未改镜像相关文件（Dockerfile、pom.xml、package*.json、plugins/、scenes/、
#   deploy/ 等）时记「跳过（未改镜像相关）」；基线上的判定脚本不支持或出错时照跑。
# SHOP_GATE_FORCE_FULL=1：不判定，强制全量 14 道（含 images），nightly-full.sh 用（在 main 上 diff 为空）。
# 分段（platform-spi #81）：--stage light 只跑轻量 9 道（commitlint … semgrep）并判定模式、重写 summary.md；--stage heavy 只跑重的
# 5 道（backend-verify、images、diff-coverage-backend、frontend、diff-coverage-frontend），沿用轻量段判定的模式，追加到同一个
# summary.md（轻量段须是同一 HEAD 跑的，否则记失败）。不带 --stage 时两段连跑，与分段前行为相同。各道耗时写 timings.tsv。
set -uo pipefail
WT=${1:?worktree}; BASE=main; STAGE=all
shift
while [ $# -gt 0 ]; do
  case "$1" in
    --stage) STAGE=${2:?--stage light|heavy}; shift 2 ;;
    --stage=*) STAGE=${1#--stage=}; shift ;;
    *) BASE=$1; shift ;;
  esac
done
case "$STAGE" in all|light|heavy) ;; *) echo "--stage 只能是 light 或 heavy" >&2; exit 2 ;; esac
cd "$WT" || exit 2
# JDK 25：macOS 用 Homebrew 的 openjdk@25（覆盖 shell 里可能指向别的版本的 JAVA_HOME）；没有它的机器（Linux 门禁机 walle）沿用环境里的 JAVA_HOME
[ -x /opt/homebrew/opt/openjdk@25/bin/java ] && export JAVA_HOME=/opt/homebrew/opt/openjdk@25
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
# commitlint 依赖放在仓库外，首次自动安装
CL=${COMMITLINT_DIR:-$HOME/.cache/shop-ci/commitlint}
[ -x "$CL/node_modules/.bin/commitlint" ] || { mkdir -p "$CL" && (cd "$CL" && npm init -y >/dev/null && npm i --silent @commitlint/cli @commitlint/config-conventional >/dev/null); }
OUT="$WT/target/local-ci"; mkdir -p "$OUT"; SUM="$OUT/summary.md"; STATE="$OUT/stage.state"
HEAD_SHA=$(git rev-parse HEAD)
mode_line() {
  case "$1" in
    docs) echo "模式：纯文档（$BASE...HEAD 只改文档，判定见 mode.log；跳过的 9 道不执行）" ;;
    frontend) echo "模式：仅前端（$BASE...HEAD 只改 frontend/ 与文档，判定见 mode.log；跳过 backend-verify、diff-coverage-backend）" ;;
    backend) echo "模式：仅后端（$BASE...HEAD 不改 frontend/ 与前后端共用的文件，判定见 mode.log；跳过 frontend、diff-coverage-frontend）" ;;
    related) echo "模式：相关（$BASE...HEAD 只改非全局的业务模块，判定见 mode.log；backend-verify 只跑相关测试，见 selected-tests.txt；跳过 frontend、diff-coverage-frontend）" ;;
    related-frontend) echo "模式：相关含前端（$BASE...HEAD 后端只改非全局的业务模块，另改前端或 OpenAPI 快照，判定见 mode.log；backend-verify 只跑相关测试，见 selected-tests.txt；前端照跑）" ;;
    *) echo "模式：全量" ;;
  esac
}
FAILED=0
if [ "$STAGE" = heavy ]; then
  # 沿用轻量段判定的模式；轻量段缺失或不是当前 HEAD 跑的就记失败（重新从轻量段跑）
  MODE=$(sed -n 's/^mode=//p' "$STATE" 2>/dev/null); LIGHT_HEAD=$(sed -n 's/^head=//p' "$STATE" 2>/dev/null)
  IMAGES=$(sed -n 's/^images=//p' "$STATE" 2>/dev/null); [ "$IMAGES" = skip ] || IMAGES=run
  [ $MODE != related ] || [ -s "$OUT/test-filter.txt" ] || MODE=backend
  [ $MODE != related-frontend ] || [ -s "$OUT/test-filter.txt" ] || MODE=full
  if [ -z "$MODE" ] || [ "$LIGHT_HEAD" != "$HEAD_SHA" ] || [ ! -f "$SUM" ]; then
    MODE=full; mode_line full > "$SUM"; echo "| 门禁 | 结果 |" >> "$SUM"; echo "| --- | --- |" >> "$SUM"
    echo "| light-stage | **失败**（轻量段没有在当前 HEAD 上跑过，先跑 --stage light） |" >> "$SUM"
    cat "$SUM"; exit 1
  fi
else
  # 判定用基线上的 docs_only.py / change_scope.py / select_app_tests.py：改动判定脚本本身的 PR 不在白名单内、属门禁自身文件，
  # 也就不能靠改脚本把自己判成简化模式
  MODE=full; IMAGES=run; : > "$OUT/mode.log"; rm -f "$OUT/selected-tests.txt" "$OUT/test-filter.txt"
  if [ "${SHOP_GATE_FORCE_FULL:-}" = 1 ]; then
    echo "SHOP_GATE_FORCE_FULL=1：强制全量（含 images）" >> "$OUT/mode.log"
  elif git cat-file -e "$BASE:scripts/ci/docs_only.py" 2>/dev/null; then
    git show "$BASE:scripts/ci/docs_only.py" > "$OUT/docs_only.py"
    python3 "$OUT/docs_only.py" "$BASE" >> "$OUT/mode.log" 2>&1 && MODE=docs
  fi
  if [ $MODE = full ] && git cat-file -e "$BASE:scripts/ci/change_scope.py" 2>/dev/null; then
    git show "$BASE:scripts/ci/change_scope.py" > "$OUT/change_scope.py"
    if python3 "$OUT/change_scope.py" "$BASE" > "$OUT/scope.log" 2>&1; then
      case "$(head -n 1 "$OUT/scope.log")" in frontend) MODE=frontend ;; backend) MODE=backend ;; related) MODE=related ;; related-frontend) MODE=related-frontend ;; esac
    fi
    cat "$OUT/scope.log" >> "$OUT/mode.log"
    # 相关 / 相关含前端：用基线上的选择器选测试；基线没有选择器或选择失败就退回仅后端 / 全量（整套 verify）
    if [ $MODE = related ] || [ $MODE = related-frontend ]; then
      if git show "$BASE:scripts/ci/select_app_tests.py" > "$OUT/select_app_tests.py" 2>/dev/null \
        && python3 "$OUT/select_app_tests.py" "$BASE" --out-dir "$OUT" >> "$OUT/mode.log" 2>&1; then :; else
        FALLBACK=backend; [ $MODE = related ] || FALLBACK=full
        echo "选择器不可用或失败：退回 $FALLBACK" >> "$OUT/mode.log"; MODE=$FALLBACK; rm -f "$OUT/selected-tests.txt" "$OUT/test-filter.txt"
      fi
    fi
    # images 按需：基线判定脚本支持 --images 且判为 skip 才跳过
    if [ $MODE != docs ] && python3 "$OUT/change_scope.py" --images "$BASE" > "$OUT/images-scope.log" 2>&1 \
      && [ "$(head -n 1 "$OUT/images-scope.log")" = skip ]; then IMAGES=skip; fi
    cat "$OUT/images-scope.log" >> "$OUT/mode.log" 2>/dev/null
  fi
  mode_line $MODE > "$SUM"
  echo "| 门禁 | 结果 |" >> "$SUM"; echo "| --- | --- |" >> "$SUM"
  : > "$OUT/timings.tsv"
  printf 'mode=%s\nhead=%s\nimages=%s\n' "$MODE" "$HEAD_SHA" "$IMAGES" > "$STATE"
fi
case $MODE in
  docs) SKIP="spotless script-tests mocks trivy-fs backend-verify images diff-coverage-backend frontend diff-coverage-frontend"; LABEL="跳过（纯文档）" ;;
  frontend) SKIP="backend-verify diff-coverage-backend"; LABEL="跳过（仅前端）" ;;
  backend) SKIP="frontend diff-coverage-frontend"; LABEL="跳过（仅后端）" ;;
  related) SKIP="frontend diff-coverage-frontend"; LABEL="跳过（相关）" ;;
  *) SKIP=""; LABEL="" ;;
esac
IMAGES_LABEL="跳过（未改镜像相关）"
DOCS_ONLY=0; [ $MODE = docs ] && DOCS_ONLY=1
run() { # 名称 命令...
  local name=$1; shift; local t0=$SECONDS r
  if "$@" > "$OUT/$name.log" 2>&1; then r="通过"; echo "| $name | 通过 |" >> "$SUM"; else r="失败"; echo "| $name | **失败**（$OUT/$name.log） |" >> "$SUM"; FAILED=1; fi
  printf '%s\t%s\t%s\n' "$name" $((SECONDS - t0)) "$r" >> "$OUT/timings.tsv"
}
full() { # 当前模式跳过的门禁记「跳过（…）」，其余照跑
  case " $SKIP " in *" $1 "*) echo "| $1 | $LABEL |" >> "$SUM" ;; *) run "$@" ;; esac
}
images_gate() { # images 按需：判为未改镜像相关时记「跳过（未改镜像相关）」
  if [ "$IMAGES" = skip ]; then echo "| images | $IMAGES_LABEL |" >> "$SUM"; else full images "$@"; fi
}
if [ "$STAGE" != heavy ]; then
run commitlint bash -c "cp $WT/commitlint.config.mjs $CL/ && $CL/node_modules/.bin/commitlint --config $CL/commitlint.config.mjs --cwd $WT --from \$(git merge-base $BASE HEAD) --to HEAD"
full spotless ./mvnw -B -q spotless:check
run table-owners python3 scripts/check-table-owners.py
run migrations python3 scripts/ops/check-migrations.py "$BASE"
full script-tests python3 -m unittest discover -s scripts -p 'test_*.py'
full mocks node --test deploy/docker/easypost-mock/test.mjs deploy/docker/paypal-mock/test.mjs deploy/docker/claude-mock/test.mjs deploy/docker/posthog-mock/test.mjs deploy/docker/trend-mock/test.mjs deploy/docker/cj-mock/test.mjs deploy/docker/ayrshare-mock/test.mjs deploy/docker/zernio-mock/test.mjs deploy/docker/aliyun-sms-mock/test.mjs deploy/docker/kdniao-mock/test.mjs deploy/docker/wechatpay-mock/test.mjs deploy/docker/alipay-mock/test.mjs deploy/docker/nuonuo-mock/test.mjs
run gitleaks bash -c "git diff $BASE...HEAD > $OUT/patch.diff; docker run --rm -v $OUT:/scan -v $WT/.gitleaks.toml:/cfg.toml:ro ghcr.io/gitleaks/gitleaks:v8.28.0 dir /scan/patch.diff --config /cfg.toml --no-banner --redact"
full trivy-fs scripts/security/trivy-scan.sh fs
run semgrep bash -c "docker run --rm -v $WT:/src -w /src semgrep/semgrep:1.181.0 sh -c 'if [ -d .semgrep ] && [ $DOCS_ONLY = 0 ]; then for r in .semgrep/*.yml; do semgrep --test --metrics=off --config \"\$r\" \"\${r%.yml}.java\" | grep -q \"All tests passed\" || exit 1; done; fi && semgrep scan --metrics=off --config p/java --config p/typescript --config p/react --config p/owasp-top-ten --config p/secrets $( [ -d .semgrep ] && echo --config .semgrep ) --exclude docs --exclude .semgrep --exclude \"**/node_modules\" --exclude \"**/target\" --exclude \"**/.next\" --exclude \"**/dist\" --severity ERROR --error --quiet'"
fi
if [ "$STAGE" != light ]; then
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
  # 编译产物里已不在源码 db/migration 中的迁移脚本先删掉：Maven 复制资源只增不删，迁移改名后旧名会被 Flyway 一起加载，
  # 同一批列加两遍导致全部集成测试起不来（2026-11-30 PR #229，V…9520 改名 V…9540）
  for d in "$WT"/app/target/classes/db/migration "$WT"/app/target/test-classes/db/migration; do
    [ -d "$d" ] || continue
    for f in "$d"/*; do
      [ -e "$f" ] || continue
      [ -e "$WT/db/migration/$(basename "$f")" ] || { echo "删除过期迁移产物：${f#$WT/}" >> "$OUT/stale-migrations.log"; rm -f "$f"; }
    done
  done
  # 覆盖率：jacoco 缺省追加写 target/jacoco.exec，工作树不 clean 时旧代码的数据会混进 diff-coverage；每次 verify 前删掉（#930）
  find "$WT" \( -name node_modules -o -name .git -o -path "$WT/frontend" \) -prune -o -path '*/target/jacoco.exec' -type f -print 2>/dev/null | while read -r f; do rm -f "$f"; done
  if [ $MODE = related ] || [ $MODE = related-frontend ]; then
    # 相关 / 相关含前端：整个反应堆照常编译、打包，只跑选中的测试类（各模块单测与 app 集成测试，选择见 selected-tests.txt）；
    # 接入包的 TCK（plugin-tck 执行显式指定 test）照跑
    full backend-verify bash -c "./mvnw -B verify -Dtest=\"\$(cat '$OUT/test-filter.txt')\" -Dsurefire.failIfNoSpecifiedTests=false"
  else
    full backend-verify ./mvnw -B verify
  fi
  # 镜像构建：门禁此前不构建镜像，#122 因 Dockerfile COPY 空目录导致部署失败才发现；放在互斥段内避免并发构建挤爆内存。
  # 后端镜像另核对 /app/plugins 里有 plugins/ 下每个包（平台 SPI 计划 R2）
  # SHOP_GATE_IMAGE_SCAN=1（每晚全量设置）时删镜像前另做漏洞扫描，只报告、不影响本道结果（scripts/ci/image-scan.sh，platform-spi #933）
  # 后端镜像的 Maven 源与 dev 部署一致（deploy/env/dev.env，环境变量 MAVEN_MIRROR_URL 可覆盖，设空为直连）：开发机出口的 IPv4 被 Maven 中央仓库限流、
  # 容器内只有 IPv4，直连时一律 404（iteration-5 #1041、platform-spi #943）
  MAVEN_MIRROR=${MAVEN_MIRROR_URL-$(sed -n 's/^MAVEN_MIRROR_URL=//p' deploy/env/dev.env)}
  images_gate bash -c "docker build -q -t ci-buyer-web:local -f frontend/buyer-web/Dockerfile frontend && docker build -q -t ci-admin-web:local -f frontend/admin-web/Dockerfile frontend && scripts/stage-pandora-sar.sh && docker build -q -t ci-app:local --build-arg MAVEN_MIRROR_URL='$MAVEN_MIRROR' -f app/Dockerfile . && scripts/ci/check-image-plugins.sh ci-app:local && scripts/ci/check-image-pandora.sh ci-app:local ; rc=\$?; [ \"\${SHOP_GATE_IMAGE_SCAN:-}\" != 1 ] || bash scripts/ci/image-scan.sh '$OUT' ci-buyer-web:local ci-admin-web:local ci-app:local; docker rmi ci-buyer-web:local ci-admin-web:local ci-app:local >/dev/null 2>&1; docker image prune -f >/dev/null 2>&1; exit \$rc"
  rm -rf "$L"; trap - EXIT INT TERM
fi
full diff-coverage-backend scripts/diff-coverage.sh backend "$BASE"
full frontend bash -c "cd frontend && npm ci --silent && npm run -s lint && npm run -s typecheck && npm run -s test:coverage && npm run -s build"
full diff-coverage-frontend scripts/diff-coverage.sh frontend "$BASE"
if [ $MODE = related ] || [ $MODE = related-frontend ]; then
  echo "" >> "$SUM"; echo "相关模式选择：$(grep -c '^- ' "$OUT/selected-tests.txt" 2>/dev/null) 行，见 $OUT/selected-tests.txt" >> "$SUM"
fi
echo "" >> "$SUM"; echo "本地 CI 于 $(date -u +%FT%TZ) 在 $(git rev-parse --short HEAD) 上运行（基线 ${BASE}）" >> "$SUM"
fi
cat "$SUM"; exit $FAILED
