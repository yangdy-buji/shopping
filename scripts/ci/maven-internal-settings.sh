#!/usr/bin/env bash
# 生成 GitHub 托管 runner 用的 Maven settings.xml：把内部仓库 yangdy-releases / yangdy-snapshots（repo.yangdy.com，公网解析不到）
# 镜像到本仓库的 GitHub Packages（docs/runbook/github-packages-maven.md）。中央仓库照旧直连。
# 用法：GHPKG_TOKEN=<令牌> scripts/ci/maven-internal-settings.sh [输出文件，缺省 ~/.m2/settings.xml]
#   CI 里令牌是 secrets.GITHUB_TOKEN（job 须有 permissions: packages: read）；用户名取 GITHUB_ACTOR。
# 本地开发与 local-ci 不用它：本机能直连 repo.yangdy.com。
set -euo pipefail
out=${1:-$HOME/.m2/settings.xml}
: "${GHPKG_TOKEN:?须设置 GHPKG_TOKEN}"
user=${GITHUB_ACTOR:-github-actions}
url=${GHPKG_MAVEN_URL:-https://maven.pkg.github.com/yangdy-buji/shopping}
mkdir -p "$(dirname "$out")"
umask 077
cat > "$out" <<XML
<settings>
  <servers>
    <server>
      <id>ghpkg-internal</id>
      <username>${user}</username>
      <password>${GHPKG_TOKEN}</password>
    </server>
  </servers>
  <mirrors>
    <mirror>
      <id>ghpkg-internal</id>
      <mirrorOf>yangdy-releases,yangdy-snapshots</mirrorOf>
      <url>${url}</url>
    </mirror>
  </mirrors>
</settings>
XML
echo "已写 $out（yangdy-releases、yangdy-snapshots → $url）"
