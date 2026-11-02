# 回滚 runbook

依据：工程与交付规范 §5。迭代 4 起发布、回滚与回滚演练合并到 [上线 runbook](release.md)，本页只保留入口，避免两份步骤不一致：

- 最快止血：关闭对应功能开关（管理后台“系统设置 / 功能开关”，各实例最迟 30 秒生效）
- 回滚步骤（Compose / ECS）、N−1 的确定方式（`~/.config/yuanyuan/{env}.releases`）：[release.md#5-回滚](release.md#5-回滚)
- N−1 对 N 版 schema 的兼容（迁移只前向、Flyway 校验行为、CI 检查）：[release.md#2-迁移只前向n1-兼容](release.md#2-迁移只前向n1-兼容)
- 回滚演练脚本与记录：[release.md#6-回滚演练](release.md#6-回滚演练)
- 数据问题：按 PITR 恢复到临时实例后人工修数，不直接覆盖生产库；回滚后 3 个工作日内复盘（[oncall.md](oncall.md)）

## admin-web 镜像与网关配置须同版本

注意（迭代 4 切片 2 起）：admin-web 镜像改为非 root、监听 8080，网关配置 `deploy/docker/nginx/gateway.conf` 同步改为转发 `admin-web:8080`。
把 admin-web 回滚到这之前的镜像（监听 80）时，网关配置也要回到同一版本，否则管理后台 502：

```bash
git show <上一版 sha>:deploy/docker/nginx/gateway.conf > deploy/docker/nginx/gateway.conf
docker restart <compose 项目名>-gateway-1
curl -fs -o /dev/null http://localhost:8001/
```

