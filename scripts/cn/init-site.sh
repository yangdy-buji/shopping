#!/usr/bin/env bash
# 中国站站点初始化（中国站设计 §5.4 第 3 条，变更 cn-#25）：迁移之后、web / worker 启动之前运行一次（重复运行无副作用）。
# 用 migrate 服务的镜像与库连接，以 Spring profile cn,site-init 启动 shopping 镜像：启用中国站身份 vsshop.2c 子树，停用美国站与 B2B 身份、
# 关闭 B2B 与聊天开关，按 shop.site-init.sys-config 写站点参数；完成后退出，退出码 0 = 成功。
#
# 用法：scripts/cn/init-site.sh <compose 项目名> [额外的 docker compose 参数…]
#   例：scripts/cn/init-site.sh shop-cn
# 中国站部署环境（阿里云，C5-1）就绪前只在本机或 staging 演练用。
set -euo pipefail

if [[ $# -lt 1 ]]; then
  echo "usage: $0 <compose-project> [compose args...]" >&2
  exit 2
fi
project="$1"
shift

exec docker compose -p "$project" "$@" run --rm --no-deps \
  -e SPRING_PROFILES_ACTIVE=cn,site-init \
  --entrypoint sh migrate \
  -c 'exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher'
