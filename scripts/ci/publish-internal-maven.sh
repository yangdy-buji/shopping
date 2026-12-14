#!/usr/bin/env bash
# 把 scripts/ci/internal-maven-artifacts.txt 列出的内部构件从 repo.yangdy.com 发布一份到本仓库的 GitHub Packages，
# 供 GitHub 托管 runner 构建（docs/runbook/github-packages-maven.md）。坐标不变（groupId / artifactId / version）。
# 前提：~/.m2/settings.xml 里有 <server><id>ghpkg-internal</id>…</server>，密码是带 write:packages 的经典令牌。
# 用法：scripts/ci/publish-internal-maven.sh [--dry-run]
# 已发布的版本 GitHub Packages 不允许覆盖（409），脚本跳过并继续。
# -N：只在根 POM 上执行一次（不带时多模块反应堆会对每个模块重复上传）。
set -euo pipefail
cd "$(dirname "$0")/../.."
SRC=${INTERNAL_MAVEN_SRC:-https://repo.yangdy.com/releases}
DEST=${GHPKG_MAVEN_URL:-https://maven.pkg.github.com/yangdy-buji/shopping}
DRY=${1:-}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
ok=0 skip=0 fail=0
while IFS=: read -r g a v p; do
  [[ -z "$g" || "$g" == \#* ]] && continue
  base="$SRC/${g//.//}/$a/$v/$a-$v"
  curl -fsSL -o "$work/$a-$v.pom" "$base.pom"
  if [[ "$p" == pom ]]; then file="$work/$a-$v.pom"; else curl -fsSL -o "$work/$a-$v.jar" "$base.jar"; file="$work/$a-$v.jar"; fi
  echo "== $g:$a:$v ($p)"
  if [[ "$DRY" == --dry-run ]]; then ok=$((ok + 1)); continue; fi
  if out=$(./mvnw -B -q -N org.apache.maven.plugins:maven-deploy-plugin:3.1.4:deploy-file \
      -DrepositoryId=ghpkg-internal -Durl="$DEST" -DpomFile="$work/$a-$v.pom" -Dfile="$file" 2>&1); then
    ok=$((ok + 1))
  elif grep -q "409" <<<"$out"; then
    echo "   已存在，跳过"; skip=$((skip + 1))
  else
    echo "$out" | tail -20; fail=$((fail + 1))
  fi
done < scripts/ci/internal-maven-artifacts.txt
echo "发布 $ok，已存在 $skip，失败 $fail"
[[ $fail -eq 0 ]]
