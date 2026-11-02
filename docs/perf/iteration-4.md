# 迭代 4 压测记录（本机隔离环境）

依据：非功能与安全基线 §1（容量）、§3（SLO）、§8（压测）；迭代 4 用户决定 #6：本机只做场景脚本、在隔离的临时环境找瓶颈并修复、热门单品防超卖；**“压测达标”待类生产环境（外部条件），本页的数字不作为达标依据**。

## 1. 脚本与环境

| 文件 | 内容 |
| --- | --- |
| `load/mixed.js` | 混合场景：浏览与搜索 70%（首页 15%、搜索 40%、详情 45% 的 70%）、购物车 20%（加购 + 查看，行数 > 3 时删除旧行）、结算与提交 10%（立即购买 → 结算 → 提交 → 取消）。到达率加压（`RATE` 次动作 / 秒，`RAMP=1` 阶梯），阈值按 SLO |
| `load/hot-item.js` | 热门单品抢购：`VUS` 个买家同时对同一商品立即购买并提交，库存 `hot.stock` |
| `load/lib.js` | 数据读取、按 VU 绑定买家会话（CSRF 双提交）、请求封装 |
| `load/setup.py` | 准备数据：管理员首次登录绑定 TOTP、类目 / 品牌、商品（设价、审核、入库、上架）、热门单品、买家（OTP 从 Mailpit 读）与收货地址，导出会话 Cookie |
| `load/run-local.sh` | 本机编排：互斥锁 → `docker run` 起 `i4load-` 容器（独立网络）→ 迁移 → 临时库写压测专用阈值 → 准备数据 → 稳态 → 阶梯 → 抢购 → 查库核对超卖 → 删除 |

压测专用配置只写临时库：`risk_config` 的 `velocity.SEND_OTP` / `velocity.SIGN_UP`（准备 160 个买家要连续发验证码）、`sys_config.trade.unpaid-quota` = 1000；stripe-mock 下同步确认固定失败，付款失败计数（Redis `pay:*`）每 5 秒在临时 Redis 清一次。均不进迁移、不进任何共享环境。

在类生产环境复用：`API` 指向目标网关、`DATA` 指向在该环境用 `setup.py` 准备的数据；规格与目标见第 4 节。

## 2. 本机结果（2026-11-02）

环境：Colima 4 vCPU / 12 GB，与 dev、staging（约 5.5 GiB）及同事的测试容器共享；web `--cpus 2`，内存 1.5 GiB（第 1、2 轮）/ 2 GiB（第 3 轮起，生产规格 2 GB）；worker 1 CPU / 1 GiB；MySQL 1 GiB；Hikari 池 20；30 个商品 + 1 个热门单品，160 个已登录买家。每轮约 12 分钟，均在互斥锁内。

| 轮次 | 镜像 | 场景 | 结果 |
| --- | --- | --- | --- |
| 1 | 基线 | 稳态 30 动作/秒（43 请求/秒）→ 阶梯到 120 动作/秒（100 请求/秒） | 稳态 p95：详情 8 ms、加购 16 ms、结算 15 ms、提交 41 ms，错误 0；阶梯 p95 详情 100 ms / 提交 385 ms、p99 秒级，1 次 `Connection is not available … active=20, waiting=74`（3 秒取连接超时 → 500） |
| 2 | 基线 | 同上 | 稳态 30 秒后连接池耗尽（waiting 30+）、web 容器被 OOM 杀掉（1.5 GiB），后续请求全部失败。同时段同事的 Testcontainers 在跑 |
| 3 | + 修复 1、2 | 同上，web 2 GiB | 稳态 p95 详情 329 ms / 提交 1.48 s（同事容器 40% CPU 争用），阶梯中 web 再次被 OOM 杀掉 |
| 4 | + 修复 1、2 | 同上，web 2 GiB，每 10 秒采样内存 | 无争用：稳态与第 1 轮持平；阶梯 100 请求/秒 p95 详情 7.6 ms、加购 15 ms、结算 14 ms、提交 36 ms，错误 0；web 容器内存稳定 1.04–1.05 GiB |
| 5 | + 修复 1、2 | 阶梯到 400 动作/秒（最大 150 VU） | 平均 328 请求/秒、峰值段约 450 请求/秒，错误 0，丢弃迭代 1220；峰值 web CPU 166%（2 核）、MySQL 82%，连接池 20 / 20、排队 7；p95 详情 136 ms、加购 215 ms、结算 327 ms、提交 685 ms（详情、购物车超 300 ms SLO） |
| 6 | + 修复 1、2、3 | 同第 5 轮（单次对比，主机争用波动大，延迟差异不归因于修复） | 平均 336 请求/秒，错误 0，丢弃迭代 109；p95 详情 86 ms、加购 124 ms、结算 149 ms、提交 304 ms（全部在 SLO 内）；峰值 web CPU 169%、MySQL 81%，连接池仍到 20 / 20、排队 6 |

热门单品抢购（60 个买家同时立即购买并提交，库存 20）：第 1、4、5、6 轮均为 **提交成功 20、库存不足拒绝 40、异常 0；库存行 可售 0 + 预占 20 + 已扣减 0 = 入库 20；未关闭订单数量 20；无负数库存行**，结论 PASS（`load/run-local.sh` 自动判定，任一条不满足即失败）。第 2、3 轮 web 先被 OOM 杀掉，抢购未执行（成交 0，脚本标为“少卖”提示而非通过依据）。

每个请求的数据库开销（第 5 / 6 轮 performance_schema 语句摘要）：平均约 13 次取连接、4.4 个事务、40 条语句；其中会话状态语句（`SET autocommit` 每个事务 2 条、只读事务的 `SET SESSION TRANSACTION READ ONLY/WRITE`、`SELECT @@session.transaction_read_only`）约占三分之一。修复 3 后每请求语句数 41.9 → 37.4（−11%），只读会话语句 38 万条 → 0。

## 3. 瓶颈与修复

| # | 发现 | 证据 | 处理 |
| --- | --- | --- | --- |
| 1 | Modulith 处理中超时检查 `SELECT … FROM EVENT_PUBLICATION WHERE STATUS = ?` 全表扫描（web 与 worker 每实例每分钟一次；表内保留 7 天已完成记录、`SERIALIZED_EVENT` 为 MEDIUMTEXT） | EXPLAIN `type=ALL`；第 2 轮该语句最长 22 秒（I/O 抖动时首当其冲） | 迁移 `V202612216001__infra__event_publication_status_idx.sql` 加 `idx_status`；修复后 EXPLAIN `ref idx_status`、`Using index`（设计变更 #71） |
| 2 | 每次取连接的会话状态往返：`SELECT @@session.transaction_read_only` 与冗余 `SET autocommit` | 第 2 轮 12,406 条语句中会话状态语句 4,438 条 | JDBC URL 加 `useLocalSessionState=true`，`transaction_read_only` 查询 403 → 0（设计变更 #72） |
| 3 | 只读事务每次向服务端发 `SET SESSION TRANSACTION READ ONLY` / `READ WRITE` | 第 5 轮 38 万条（占 11.5%） | `readOnlyPropagatesToServer=false`（只读由应用侧 `@Transactional(readOnly)` 约束）：每请求语句 41.9 → 37.4、`SET SESSION TRANSACTION` 38 万条 → 0（确定性指标）。第 6 轮同负载 p95 约为第 5 轮的一半、丢弃迭代 1220 → 109，但这是噪声很大的主机上的一组对比，不作为因果结论（设计变更 #72） |
| 4 | 连接池在峰值饱和；I/O 抖动时请求排队、取连接 3 秒超时转 500，排队请求（虚拟线程无并发上限）推高内存直至容器 OOM | 第 1 轮 waiting=74；第 2、3 轮 OOM（1.5 / 2 GiB）均发生在池耗尽之后；无争用的第 4 轮内存平稳 | **未改代码**：本机复现依赖外部争用、无法稳定验证。建议在类生产压测中确认后二选一：限制单实例在途请求（`server.tomcat.max-connections`）或给只读接口加舱壁；池大小按“实例数 × 池 ≤ RDS max_connections 的 70%”核算（设计变更 #73，待类生产环境） |
| 5 | 每请求 13 次取连接、4.4 个事务（跨模块 api 各自开短事务） | 语句摘要 | 本迭代不改：单条语句平均 < 0.1 ms，生产 RDS 网络往返约 0.3–0.5 ms 时每请求约 15–20 ms 额外开销，仍在 SLO 内；若类生产压测显示 DB CPU 是瓶颈，再考虑合并请求级只读事务（跨模块改动） |
| 6 | 迭代 3 #74“列表页逐 offer 计价 N 次调用” | `PriceCalcApi.display` 无调用方；详情页一次批量取价（`getEffectivePrices` 次数 ≈ 请求数） | 不存在该路径，不改（设计变更 #70） |

本机未发现慢查询（> 50 ms 的只有 I/O 抖动期间的 COMMIT 与上面第 1 项）；搜索与详情在 100 请求/秒以内 p95 < 10 ms。本机拐点约 300–350 请求/秒（2 核 web 的 CPU 与 20 连接池同时饱和），**不能外推到生产**：生产为 2 个以上 web 实例、RDS 独立主机，“压测达标”（600 请求/秒、10 单/秒、30 分钟）须在类生产环境验证。

## 4. 类生产环境压测（外部条件，未做）

目标：后端 600 次/秒、下单 10 单/秒持续 30 分钟，p95 在 SLO 内，错误率 < 0.1%，数据库 CPU < 70%（规格临时调到与生产一致：web 2 × 1 vCPU / 2 GB 起、RDS db.t4g.large）。本机 4 核与 dev / staging 及同事共享，结果只用于找瓶颈和相对比较。

## 附：告警验证

2026-11-02，临时 compose 项目 `i4drill`（端口 23001 / 28025，不碰 shop / shop-staging），N 镜像为本分支：

| 时间（UTC） | 事件 |
| --- | --- |
| 09:21 | lgtm 启动，`/api/v1/provisioning/alert-rules` 22 条、通知策略 receiver = `shop-mailpit`；Prometheus 中 `up{job="web"}`、`up{job="worker"}` = 1，`deadline_scan_period_seconds` 33 个任务（与 `deadline_scan_last_success_seconds` 的任务名全部对得上），`event_publication_incomplete` = 0，`shop_dependency_up` db = 1、opensearch = 0（未启动） |
| 09:24:50 → 09:25:25 | `OpenSearch 不可用`（P2）firing，Mailpit 收到 `[FIRING:1] OpenSearch 不可用 P2 (shop)` |
| 09:26 | 以 `ALERT_WEBHOOK_URL=http://i4drill-sink:8080/alerts ALERT_RECEIVER=shop-webhook` 重建 lgtm（临时 webhook 接收端）；09:27:21 接收端收到 OpenSearch 告警（status firing、severity P2、summary、runbook_url） |
| 09:26:19 | 停止 worker；09:27:10 `worker 实例全部不可用` pending，09:29:10 firing，09:29:28 webhook 收到 P1 |
| 09:29:30 | 重新启动 web / worker；09:31:28 webhook 收到 resolved |

过程中发现并修正：Redis 健康检查在 Lettuce 下注册在响应式注册表（指标为 -1）→ `DependencyHealthMetrics` 兼容响应式指示器；抓取目标的 `job` 覆盖了心跳指标自带的任务名（变成 `exported_job`）→ alloy 抓取改为 `honor_labels`。

第二次验证（11:00–11:11 UTC，修正 `honor_labels` 与开始跟踪时间之后的镜像）：

- Prometheus 中 `deadline_scan_period_seconds{job="trade.pay-timeout-close"} = 60`（job 为任务名，不再被抓取目标覆盖）；`http_server_requests_seconds_bucket` 有 `le="0.3" / "0.8" / "1.5"` 三个 SLO 桶。
- 发现并修正：`deadline_scan_tracking_since_seconds` 在 GC 后变成 NaN（Micrometer Gauge 只弱引用被观测对象），未成功过的任务永远不会告警 → `JobHeartbeat` 强引用该值，单测 `trackingStartSurvivesGarbageCollection` 在修复前失败、修复后通过。
- 未启动 OpenSearch：`search.index-bootstrap` 一直不能成功，worker 启动约 4 分钟后 `定时任务心跳缺失`（P2）只对该任务 firing（其余 32 个任务 Normal），11:11:02 Mailpit 收到 `[FIRING:1] 定时任务心跳缺失 P2 (shop search.index-bootstrap)`。
- `scripts/ops/smoke.sh --order`（加 OpenSearch、前端与网关后，`load/setup.py --products 1 --buyers 0` 准备 1 个商品）：只读 14 项 + 测试下单 6 项（OTP 登录、地址、加购、结算、提交、取消）共 20 项通过。

