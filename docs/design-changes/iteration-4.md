# 迭代 4：设计变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。决定回写主文档后在此标注。

## 一、已确认的决定

| # | 事项 | 决定 | 依据 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | 生产环境 | 先写与环境无关的方案：runbook、监控告警、回滚演练、数据初始化在 staging 做实，生产目标定下后只补部署层 | 用户确认（2026-11-02） | 一期实施计划 迭代 4；工程与交付规范 | 待回写 |
| 2 | 告警渠道 | 先接通用 webhook，规则、值班与预案先做；用户提供 Slack / 邮件后验证可达 | 用户确认（2026-11-02） | 非功能与安全基线 | 待回写 |
| 3 | 法律与政策页面 | 按设计起草并标“待律师审阅”，功能开关隐藏、不链接；律师审完替换后开启 | 用户确认（2026-11-02） | 买家端；隐私与合规 | 待回写 |
| 4 | 报表取数 | report 模块开跨模块只读例外（只读查询、白名单表、表归属校验登记例外）；钱货巡检迁 report 并补组合 2、7、8、10 | 用户确认（2026-11-02）；迭代 3 #106 | 总纲 §3 / §11；通知与统计；专题 10 §7 | 待回写 |
| 5 | CMP 与 GA4 | 厂商中立的同意层与 dataLayer，GA4 衡量 ID 为配置默认关闭，遵守 GPC、同意前不加载统计脚本、埋点无个人信息 | 协调人按默认（用户未指定厂商；外部依赖表“GA4 与 CMP 选型”12/11） | 买家端前端架构；隐私与合规 | 待回写 |
| 6 | 压测范围 | 本机做场景脚本、隔离临时环境找瓶颈并修复、防超卖；“压测达标”待类生产环境 | 协调人按默认（本机 12GB 与 dev / staging 共用） | 非功能与安全基线 §压测 | 待回写 |

## 二、实现中的细化与偏差

编号段：前置 #10–#19；切片 1 报表与对账 #20–#39；切片 2 支付加固与安全 #40–#59；切片 3 运维与上线 #60–#79；切片 4 前端合规与质量 #80–#99；切片 5 验收 #100–#119。

### 前置

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 10 | MigrateProfileTest 排除并行替身 | `@TypeExcludeFilters` 排除类名 PendingI*Stubs* 的测试替身 | 迭代 3 PR #43 合并后 main 起不来而 CI 通过：替身被所有 @SpringBootTest 扫描，补上了生产缺失的 Bean | 工程与交付规范 | 待回写 |
| 11 | worker 内存上限 | WORKER_MEM_LIMIT 1024m → 1152m（dev / staging） | 迭代 3 后 worker 常驻约 825 MiB / 1 GiB，压测与新任务会逼近上限 | — | 已决定 |

### 切片 3 运维与上线

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 60 | 指标与告警的载体 | 指标只有一个来源：Micrometer `/actuator/prometheus`（管理端口 8081），alloy 按 compose 项目发现 web / worker 每 15 秒抓取、remote write 到 otel-lgtm 的 Prometheus（`honor_labels`，`job` = web / worker，任务心跳的 job 为任务名）；OTel 代理只导出链路（`OTEL_METRICS_EXPORTER=none`，避免同名 JVM 指标两份）。告警用 Grafana 统一告警（provisioning 文件 22 条 PromQL 规则，随 lgtm 加载，界面不可改），看板两张（交易健康、应用资源） | 设计 §5 / §6 写 CloudWatch → SNS → Incident Manager（AWS 专有）；用户决定 #1 要求环境无关、先在 staging 做实。PromQL 规则可原样用于 Amazon Managed Prometheus / Grafana（ADOT 抓同一端点），或按同一表达式改写为 CloudWatch 告警 | 非功能与安全基线 §5、§6 | 待回写 |
| 61 | 定时任务心跳的周期与缺失判定 | `JobHeartbeat.expect(job, period)`（追加方法）上报 `deadline_scan_period_seconds` 与 `deadline_scan_tracking_since_seconds`；worker 启动后 `JobScheduleMetrics` 按 `@Scheduled` + `@SchedulerLock` 自动登记（任务名 = 锁名，周期 = cron 相邻执行最大间隔或 fixedRate / fixedDelay，占位符按环境解析）。告警：距上次成功（本进程从未成功则从开始跟踪时间算）> 3 个周期，`max by (job)` 聚合多实例 | 设计“超过 3 个周期未更新告警”需要每个任务的周期；手工维护周期表会与代码漂移。只读注解不读调度器内部对象（Spring 7 把任务包成内部类）。重启后从未成功的任务同样会在 3 个周期后告警，每日任务部署后不误报 | 非功能与安全基线 §5；专题“超时与定时任务” | 待回写 |
| 62 | 应用侧新增指标 | `event_publication_incomplete` / `_oldest_incomplete_age_seconds`（worker，查询 10 秒缓存，失败 -1）；`shop_dependency_up{component=db\|redis\|opensearch}`（actuator 健康检查转指标，Redis 在响应式注册表里也能取到，15 秒缓存）；领域事件计数 `shop_orders_created_total` / `_amount_total` / `shop_orders_closed_total` / `shop_payments_total{outcome,reason,class}` / `shop_refunds_total{outcome,permanent}`（app 内普通同步监听、提交后计数，不进事件发布登记）；`shop_label_attempts_total{outcome,reason,mode}`（履约 LabelService）、`shop_tax_fallback_total{stripe_enabled}`（channel-tax，setter 注入不改构造器）。HTTP 延迟按 SLO 阈值分桶（`management.metrics.distribution.slo`），告警用“超过阈值的请求占比 > 5%”精确判定 p95 不达标 | 设计 §5 列的业务指标此前只有心跳与巡检计数；支付成功率技术口径按 FailReason 排除卡拒绝、余额不足、验证失败、风控拦截 | 非功能与安全基线 §5 | 待回写 |
| 63 | 告警联系点 | `shop-webhook`（`ALERT_WEBHOOK_URL`，放在仓库外的 secrets 文件，部署脚本据此设 `ALERT_RECEIVER=shop-webhook`）与 `shop-mailpit`（未配置时的默认，经 Grafana SMTP 发到本环境 Mailpit）；按 severity 分路由（P1 group_wait 10 秒、每小时重复；P2 4 小时；P3 24 小时）。模板里的 `$` 写成 `$$`（Grafana provisioning 会做环境变量替换） | 用户决定 #2：先接通用 webhook、渠道稍后；未配置时告警不能丢 | 非功能与安全基线 §6 | 待回写；告警可达待用户提供渠道 |
| 64 | staging 可观测性 | 部署脚本取消“OBS 只在 dev”的限制；`GRAFANA_PORT` 进 env 文件（dev 3001、staging 13001）；lgtm 上限 1 GiB、alloy 256 MiB；OBS 部署强制重建 lgtm / alloy（单文件挂载）；之前起过 lgtm 的环境普通部署保持链路导出开启 | 用户决定 #1 在 staging 做实；本机 12 GB，按需开启 | 工程与交付规范 §4 | 待回写 |
| 65 | N−1 对 N 版 schema 的启动与 Flyway | 核实结论：web / worker 不启用 Flyway，直接在 N 的 schema 上运行；N−1 的 migrate（Flyway 12.4）把库里更高版本的迁移视为 future 并忽略（默认 `ignoreMigrationPatterns = *:future`，日志“newer than the latest available migration”，退出 0），不需要额外配置。新增 CI 检查 `scripts/ops/check-migrations.py`：合并请求里新增的迁移出现删表 / 删列 / 重命名 / MODIFY / CHANGE / 加 NOT NULL 无默认列、或修改已合并迁移即失败，安全例外用 `-- migration-compat: allow <原因>` 标注 | 回滚不回滚数据库；被禁止的变更会让 N−1 运行期失败，靠评审不可靠 | 工程与交付规范 §5 | 待回写 |
| 66 | 镜像清理保留 N−1 | 部署脚本按环境记录已部署标签（`~/.config/yuanyuan/{env}.releases`），清理时保留每个环境最近两次部署、正在使用的镜像（按镜像 id，同一提交在另一环境重建会把标签挪走）与最近构建的 3 个标签 | 原逻辑只保留最近 3 个标签：dev 一天多次部署会把每周发布的 staging 的 N−1 清掉；正在用的镜像按“仓库:标签”比较，标签被挪走时匹配不上 | 工程与交付规范 §5；docs/runbook/release.md | 已决定 |
| 67 | 回滚演练脚本 | `scripts/ops/rollback-drill.sh`：部署 N → 冒烟 → 回滚 N−1（只换镜像）→ 核实 schema 不变、N−1 的 migrate 校验通过 → 冒烟 → 默认前滚回 N；compose 命令一律显式 `-p`，项目 `shop` 拒绝、`shop-staging` 须 `--confirm shop-staging` | compose.yaml 默认项目名是 shop（dev），漏 `-p` 会直接打到 dev | 工程与交付规范 §5 | 已决定；staging 演练待协调人执行 |
| 68 | 生产数据初始化 | 初始化包 `deploy/init/`（属性、类目树与税码、属性模板、前台类目、运费模板、仓库、config.sql）经管理后台接口幂等写入（`scripts/ops/init-data.py`，默认预演、`--apply` 只建缺失项、`--update` 才覆盖差异），运行参数与功能开关用 INSERT IGNORE；不含密钥 | 走与运营相同的校验、审计与领域事件（索引等下游自动更新），与部署环境无关；类目与税码是起步结构，待运营 / 财务确认 | 一期实施计划 迭代 4 | 已决定；内容待业务确认 |
| 69 | 发布冒烟 | `scripts/ops/smoke.sh`：任意环境 URL 只读检查（就绪、首页、类目、搜索、详情、游客购物车、Agent 发现、管理接口默认拒绝、安全头）；`--order` 只用于非生产（OTP 经 Mailpit，提交后取消）；演练脚本复用 | 生产真实下单验证按设计 §7 由运营真实卡小额下单并退款 | 非功能与安全基线 §7 | 已决定 |
| 70 | 迭代 3 #74 的“列表页 N 次逐 offer 计价” | 核实：`PriceCalcApi.display`（逐 offer 单件计价的预估到手价）目前没有任何调用方，搜索 / 类目列表卡片只用索引里的价格，商品详情经 `PriceQueryApi.getEffectivePrices` 一次批量取价；不存在 N 次调用路径，本迭代不改。列表卡片要展示“领券后约”到手价时，须改为批量接口（一次营销 quote 按 offer 分组）或缓存，不能在列表里逐个调用 display | 压测前按任务说明排查；不为不存在的路径做修复 | 价格与金额一致性 §3 | 已决定 |
| 71 | 事件发布登记按状态建索引 | 迁移 `V202612216001__infra__event_publication_status_idx.sql`：`EVENT_PUBLICATION` 加 `idx_status (status)` | 压测发现 Modulith 处理中超时检查（每实例每分钟）`WHERE STATUS = ?` 全表扫描，表内保留 7 天已完成记录 | 非功能与安全基线 §5（事件发布登记） | 已决定 |
| 72 | JDBC 会话状态往返 | 数据源 URL 加 `useLocalSessionState=true&readOnlyPropagatesToServer=false`：驱动本地记录 autocommit / 只读状态，只读事务不再向服务端发 `SET SESSION TRANSACTION READ ONLY/WRITE`（只读由 `@Transactional(readOnly)` 在应用侧约束） | 压测：会话状态语句约占全部语句三分之一；修复后每请求语句 41.9 → 37.4、`SET SESSION TRANSACTION` 38 万 → 0、`transaction_read_only` 查询 403 → 0（docs/perf/iteration-4.md）。集成测试经 `@ServiceConnection` 取 Testcontainers 的 URL，CI 不覆盖这两个参数，只在镜像压测与演练中运行过；READ COMMITTED（迭代 2 #33）未直接核实，压测第 4–6 轮日志无死锁 / 锁等待超时 | 工程与交付规范（配置） | 已决定 |
| 73 | 连接池饱和与无上限的在途请求 | 未改：记录为待类生产环境验证的风险。本机 I/O 争用时连接池耗尽（取连接 3 秒超时 → 500），虚拟线程下在途请求无上限，排队推高内存导致 web 容器 OOM（1.5 / 2 GiB 各一次）。建议：类生产压测中确认后限制单实例在途请求（`server.tomcat.max-connections`）或加舱壁；池大小按实例数 × 池 ≤ RDS max_connections 的 70% 核算 | 本机复现依赖外部争用，无法稳定验证修复效果；不在无证据时改线上并发参数 | 非功能与安全基线 §2、§8 | 待类生产环境 |
