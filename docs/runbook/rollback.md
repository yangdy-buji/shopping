# 回滚 runbook

依据：工程与交付规范 §5。迁移一律前向兼容（先加列 / 表，再发代码，再清理旧列，至少分两次发布），因此回滚应用无需回滚数据库。

## 最快止血

关闭对应功能开关（`feature_flag` 表，管理后台“系统设置 / 功能开关”；各实例最迟 30 秒生效）。

## Docker 部署（当前 dev 环境：本机 Docker）

```bash
cd <仓库根目录>
# 1. 找到上一个可用版本的镜像标签（git 短 sha，由 scripts/deploy-dev-local.sh 打）
docker image ls | grep shop-app
# 2. 切回上一个版本（不执行迁移）
export SHOP_IMAGE=shop-app:<上一版 sha>
export BUYER_WEB_IMAGE=shop-buyer-web:<上一版 sha>
export ADMIN_WEB_IMAGE=shop-admin-web:<上一版 sha>
docker compose --profile app up -d --no-build --no-deps web worker buyer-web admin-web
# 3. 冒烟
curl -fs http://localhost:8000/healthz && curl -fs http://localhost:8000/
```

注意（迭代 4 切片 2 起）：admin-web 镜像改为非 root、监听 8080，网关配置 `deploy/docker/nginx/gateway.conf` 同步改为转发 `admin-web:8080`。
把 admin-web 回滚到这之前的镜像（监听 80）时，网关配置也要回到同一版本，否则管理后台 502：

```bash
git show <上一版 sha>:deploy/docker/nginx/gateway.conf > deploy/docker/nginx/gateway.conf
docker restart <compose 项目名>-gateway-1
curl -fs -o /dev/null http://localhost:8001/
```

## AWS ECS（上线后）

1. 在 ECS 把 web、worker 服务切回上一个任务定义版本。
2. 确认本次迁移是前向兼容的，无需回滚数据库。
3. 若是数据问题：按 PITR 恢复到临时实例后人工修数，不直接覆盖生产库。
4. 回滚后在事故复盘中记录原因（3 个工作日内）。
