# 预演阶段部署方案（草案，待优化）

状态：草案（2026-11-10），用户已知有待优化的问题，未采纳前不回写设计文档。
依据：`docs/runbook/prod-docker.md`（单主机 Docker 方案与迁 AWS 替换点 §8）、`docs/perf/iteration-4.md`（压测）、本机 dev 实测。

## 1. 结论

预演阶段用 **Cloudflare（免费版）+ 1 台 AWS 主机（2 vCPU / 8 GB）跑全套 Docker Compose**，不改代码，含监控告警，约 55–60 美元/月（1 年 Savings Plan 约 40 美元/月）。
设计文档的目标架构（ECS Fargate + RDS + ElastiCache + OpenSearch Service + ALB + NAT）每项都有最低月费，合计约 170 美元/月以上，等正式上线再迁（替换点见 prod-docker.md §8）。

## 2. 资源测算（本机 dev 实测，2026-11-10，空闲，不含 mock）

| 组件 | 实测内存 | 8 GB 方案上限 | 说明 |
|---|---|---|---|
| web（Java，接口） | 约 1.0 GiB | 1.5 GiB | 压测 100 次/秒时稳定在 1.05 GiB；1.5 GiB 时曾被 OOM 杀掉 |
| worker（Java，定时任务 / 事件） | 约 1.0 GiB | 1.15 GiB | |
| MySQL 8.4 | 约 0.9 GiB | 1.5 GiB | InnoDB 缓冲池 768 MB |
| OpenSearch | 约 0.73 GiB | 768 MiB | 堆 320 MB（同 staging） |
| lgtm + alloy（监控告警） | 约 1.0 GiB | 1.25 GiB | 22 条告警规则与邮件告警依赖它 |
| MinIO / Redis / buyer-web / admin-web / gateway | 约 0.2 GiB | 约 0.6 GiB | |
| **合计** | **约 4.9 GiB** | **约 6.9 GiB** | 系统约 0.4 GiB，另加 2 GB swap 兜底 |

- CPU：空闲时全部容器合计 < 15%；本机压测单个 2 核 web 约 300 次/秒才饱和，预演流量远低于此。
- 磁盘：镜像约 5 GB + 少量数据 + 14 天本地备份，**gp3 40 GB** 足够（runbook 的 100 GB 是正式生产要求）。

## 3. 拓扑

```
 用户浏览器 / Stripe·PayPal·EasyPost 回调 / 发品 Agent
                     │ HTTPS
 ┌───────────────────▼────────────────────────────────────┐
 │ Cloudflare（免费版）                                      │
 │  DNS + 代理：www / 裸域 / admin / open / hooks / static / media │
 │  SSL Full (strict) + Origin 证书；static 走 CDN 缓存        │
 │  Access：admin（预演期可连 www 一起保护，hooks 除外）           │
 │  R2：数据库与图片的异地备份（rclone，出站免费）                 │
 └───────────────────┬────────────────────────────────────┘
                     │ 443（安全组只放行 Cloudflare 网段）
 ┌───────────────────▼──── AWS us-west-2 ──────────────────┐
 │ EC2 t4g.large（arm64，2 vCPU / 8 GB），gp3 40 GB，公网 IPv4 │
 │  Docker Compose（项目 shop-preview）                       │
 │   gateway(nginx :443) ─┬─ buyer-web(Next.js)               │
 │                        ├─ admin-web(nginx 静态)             │
 │                        ├─ web(Spring Boot) ──┐              │
 │                        └─ static/media → MinIO│              │
 │   worker(定时任务/事件) ───────────────────────┤              │
 │   MySQL 8.4 · Redis · OpenSearch · MinIO ◄───┘              │
 │   lgtm + alloy（告警邮件经 SES）                              │
 │  运维：SSM Session Manager（不开 22）；每日 EBS 快照（DLM）       │
 └────────────────────────────────────────────────────────┘
 出站：Stripe / PayPal / EasyPost 测试端点，SES SMTP 587
```

这是 prod-docker.md 已支持的路径：网关直接作 Cloudflare 源站（Origin 证书、信任 Cloudflare 网段的真实 IP），无需改代码。

选 t4g（Graviton，arm64）的原因：本机 Mac 也是 arm64，基础镜像（temurin、node、nginx、mysql）都是多架构，本机构建的镜像可直接用。备选 Lightsail 8 GB 套餐（约 44 美元/月，含 IPv4 与流量），但只有 x86，需交叉构建，Java 镜像在模拟下构建很慢。

## 4. 月费估算（us-west-2 按需价格，以官网当前价格为准）

| 资源 | 量级 |
|---|---|
| EC2 t4g.large | 约 49 美元（1 年 Savings Plan 约 31 美元） |
| gp3 40 GB + EBS 快照 | 约 4–5 美元 |
| 公网 IPv4 | 约 3.6 美元 |
| SES / 流量 / ECR | 预演量级 < 1–2 美元 |
| Cloudflare 免费版（DNS、代理、Access ≤ 50 人、R2 10 GB 内、Tunnel） | 0 |
| **合计** | **约 55–60 美元/月；Savings Plan 约 40 美元/月** |

只在工作时段演示时，可用 EventBridge Scheduler 定时开关机，计算费用约减半。

## 5. 4 GB 方案（t4g.medium，约 30 美元/月）：不推荐

需要三项取舍：

1. web 与 worker 合并为一个进程（`SPRING_PROFILES_ACTIVE=web,worker`）：代码中未发现读取 `shop.role` 的地方，但该组合**从未运行过，未验证**。
2. 去掉 OpenSearch，走降级搜索 `DegradedSearch`（最多 200 个候选、并发 8），搜索质量下降，`search.index-bootstrap` 心跳告警持续触发。
3. 不起 lgtm，告警全部失效；且 4 GB 主机上无法构建镜像。

## 6. 待做事项与缺口

1. **新增 `deploy/env/preview.env`**：`deploy-prod.sh` 预检要求 live 密钥、拒绝 mock 与 Mailpit，预演过不了；按 staging 方式部署（测试 key），内存按第 2 节调整，开启域名模式。
2. **部署脚本只能在主机上构建镜像**（构建另需约 3 GB 内存）：加“跳过构建”开关，本机构建后 `docker save | ssh … docker load` 或推 ECR；也可先在 8 GB 主机加 swap 直接构建（慢，并消耗 t4g CPU 积分）。买家站镜像在构建时写入 `STRIPE_PUBLISHABLE_KEY`，换 key 需重建。
3. **主机初始化**：装 Docker；`vm.max_map_count=262144`；2 GB swap；安全组只放行 Cloudflare 网段 443；运维走 SSM；DLM 每日 EBS 快照保留 7 天；`BACKUP_UPLOAD_CMD` 指向 R2。
4. **Cloudflare**：`hooks` 子域不挂 Access；**不开 Bot Fight Mode**（免费版无法按子域豁免，会拦截 Stripe / EasyPost 回调；凭记忆判断，开启前核实当前文档），改用 1 条免费限流规则。
5. **外部条件（用户提供）**：Stripe 测试 key、PayPal sandbox、EasyPost 测试 key（没有则继续用本地模拟）；SES 发件域名验证（沙箱只能发给已验证邮箱，内部预演够用；对外开放需申请正式发信，人工审批）。

## 7. 待确认

- 预演用“测试 key + 部分 mock（staging 方式）”还是 live 配置。
- 预演期站点是否对公众开放，还是先用 Cloudflare Access 只给受邀人访问。
- 用户提出的其他待优化问题（待补充）。
