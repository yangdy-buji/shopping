# 回滚 runbook

依据：工程与交付规范 §5。迭代 4 起发布、回滚与回滚演练合并到 [上线 runbook](release.md)，本页只保留入口，避免两份步骤不一致：

- 最快止血：关闭对应功能开关（管理后台“系统设置 / 参数与功能开关” → 功能开关页签，权限 system:config，预置角色“管理员”“运维”；切换需二次确认并记审计；本实例立即、其他实例最迟 30 秒生效）
- 回滚步骤（Compose / ECS）、N−1 的确定方式（`~/.config/yuanyuan/{env}.releases`）：[release.md#5-回滚](release.md#5-回滚)；生产 Docker 主机：`scripts/deploy-prod.sh --rollback <N−1>`（[prod-docker.md](prod-docker.md)）
- N−1 对 N 版 schema 的兼容（迁移只前向、Flyway 校验行为、CI 检查）：[release.md#2-迁移只前向n1-兼容](release.md#2-迁移只前向n1-兼容)
- 回滚演练脚本与记录：[release.md#6-回滚演练](release.md#6-回滚演练)
- 数据问题：按 PITR 恢复到临时实例后人工修数，不直接覆盖生产库（[prod-docker.md#6-备份与恢复](prod-docker.md#6-备份与恢复)）；回滚后 3 个工作日内复盘（[oncall.md](oncall.md)）

## admin-web 镜像端口与网关

admin-web 镜像在迭代 4 切片 2 起改为非 root、监听 8080，之前的镜像监听 80。网关配置已改为模板（`deploy/docker/nginx/templates/`，启动时由 `render-gateway.sh` 拼装，见 [domains.md](domains.md)），上游端口取环境变量 `ADMIN_WEB_PORT` / `BUYER_WEB_PORT`：部署脚本、`deploy-prod.sh --rollback` 与 `rollback-drill.sh` 按将运行的镜像的 `ExposedPorts` 自动推导并强制重建网关，**不再需要**手工切换网关配置文件。手工回滚时按 [release.md 第 5 节](release.md#5-回滚) 第 2 步设置 `ADMIN_WEB_PORT` 后重建网关；不确定时 `curl -fs -o /dev/null http://localhost:{ADMIN_PORT}/` 核对。
