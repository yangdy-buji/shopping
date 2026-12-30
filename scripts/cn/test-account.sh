#!/usr/bin/env bash
# 新建或重设中国站测试账号（变更 cn-#157），给小程序审核员用手机号加密码登录。在部署机上对运行中的 web 容器执行：
# 用同一镜像、环境变量、挂载与网络另起一个临时容器，以 Spring profile cn,test-account 运行后删除，不影响线上容器。
#
# 用法：printf '%s\n%s\n' "$手机号" "$密码" | scripts/cn/test-account.sh <web 容器名>
#   手机号须在 142 号段（没有分配给运营商，收不到短信）；号码会加进邀约名单。账号已存在时重设密码并登出所有设备。
#   号码与密码只从标准输入读：不要写进命令行参数、仓库、文档或聊天。
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: printf '%s\\n%s\\n' PHONE PASSWORD | $0 <web-container>" >&2
  exit 2
fi
web="$1"

umask 077
env_file="$(mktemp)"
trap 'rm -f "$env_file"' EXIT
docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "$web" | sed '/^$/d' >"$env_file"
image="$(docker inspect --format '{{.Image}}' "$web")"

docker run --rm -i \
  --network "container:$web" \
  --volumes-from "$web" \
  --env-file "$env_file" \
  -e SPRING_PROFILES_ACTIVE=cn,test-account \
  -e OTEL_SDK_DISABLED=true \
  --entrypoint sh "$image" \
  -c 'exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher'
