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

## 2. 本机结果

（见下）

## 3. 瓶颈与修复

（见下）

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
