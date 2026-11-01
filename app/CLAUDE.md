# shop-app — 可部署应用

> 规格：工程与交付规范 §1、§5、§10；非功能与安全基线 §5。

## 职责
组装全部模块，打包一个镜像。按 Spring profile 以三种角色运行：
- `web`：处理 /api、/open、/webhooks 请求与提交后的事件监听
- `worker`：定时任务（`@Scheduled` + `@SchedulerLock`）、事件发布登记补投（`EventPublicationMaintenanceJob`）
- `migrate`：执行 Flyway 后退出（部署前一次性任务）
- `local`：本地开发叠加，启动时迁移、可读日志、开启 Swagger UI

## 装配
- `SessionConfiguration`：Spring Session（Redis indexed）按路径选择 Cookie：/api/admin → `SHOP_ADMIN_SID`，其余 → `SHOP_SID`
- `app/id`：雪花 id worker 租约（`id_worker_lease`）

## 架构测试（在这里跑，因为只有这里的 classpath 有全部模块）
- `ModularityTest`：Modulith verify（含按总纲 §3 调用矩阵配置的 `allowedDependencies`）+ 反例 fixture
- `ArchitectureRulesTest`：ArchUnit 规则 + 反例 fixture
- `EventCycleProbeTest`：证明事件放在发布模块内会形成循环、放在契约库 shop-events 则不会（设计变更 A）
- `AppIntegrationTest`：Testcontainers 集成测试、OpenAPI 与提交版本一致
- `SearchCmsIntegrationTest`：搜索与 CMS 切片端到端（商品数据源用内存替身，只测搜索语义；OpenSearch 容器 `OpenSearchTestContainer` 为 JVM 内单例、堆 256m，测试默认指向不可达地址，不连本机 dev 的 9200）
- `SearchChainIntegrationTest`：切片 4 全链路，不用替身：后台建类目 / 属性模板 / 前台类目 / 产品 / offer → 审核、设价、入库 → 自动上架 → 事件驱动索引 → 买家搜索按关键词 / 前台类目 / 属性筛到 → 改价后价格更新 → 首次全量重建（部署引导）与后台触发重建 → 下架后移除
- `src/test/resources/spring.properties`：测试上下文只缓存 1 个（各测试类容器配置不同、不复用），避免多套容器耗尽 Docker 内存
- `app/MigrateProfileTest`：migrate 角色上下文能启动、执行 Flyway、拒绝发号（领域 Bean 的依赖不能只在 web / worker 下可用）
- `AccountFlowIntegrationTest`：账号切片端到端（真实 HTTP + Cookie）：CSRF、验证码限流与注册、地址、新设备“不是我”、员工 TOTP、默认拒绝、停用即下线
- `CatalogFlowIntegrationTest` / `PriceFlowIntegrationTest`：商品（类目到上架、自动上架、审核、封禁）与价格（设价、护栏、审批、限时价、快照）各自的端到端（价格与库存用可控替身）
- `ProductChainIntegrationTest`：切片 2 全链路，不用替身：offer → 库存建 0 库存行 → 内容审核 → 设价 → 入库 → 自动上架 → 类目护栏 → 库存列表按标题搜索；切片 5 买家详情（同一上下文、游客无 Cookie）：详情返回价格与可售、no-cache → 后台改价即时生效 → 限时价与 MSRP 划线 → 隐藏价格 → 变体参数与路由判定 → 下架缺货 → 停产 DISCONTINUED → 封禁 410
- `InventoryFlowIntegrationTest`：库存切片端到端：OfferChanged 建 0 库存行（幂等）、管理后台调整单与安全库存（HTTP）、预占 / 扣减 / 出库 / 回补 / 补发 / 释放与幂等、防悬挂、并发预占不超卖

## 规则
- 不在本模块写业务代码；只放装配、角色配置与跨模块的基础设施任务。
- 新定时任务一律加 `@SchedulerLock` 与 `JobHeartbeat.success(job)`，并登记到专题“超时与定时任务”。
