# shop-app — 可部署应用

> 规格：工程与交付规范 §1、§5、§10；非功能与安全基线 §5。

## 职责
组装全部模块，打包一个镜像。按 Spring profile 以三种角色运行：
- `web`：处理 /api、/open、/webhooks 请求与提交后的事件监听
- `worker`：定时任务（`@Scheduled` + `@SchedulerLock`）、事件发布登记补投（`EventPublicationMaintenanceJob`）
- `migrate`：执行 Flyway 后退出（部署前一次性任务）
- `local`：本地开发叠加，启动时迁移、可读日志、开启 Swagger UI

## 架构测试（在这里跑，因为只有这里的 classpath 有全部模块）
- `ModularityTest`：Modulith verify + 反例 fixture
- `ArchitectureRulesTest`：ArchUnit 规则 + 反例 fixture
- `EventCycleProbeTest`：记录反向事件订阅与循环检测的冲突（待设计确认）
- `AppIntegrationTest`：Testcontainers 集成测试、OpenAPI 与提交版本一致

## 规则
- 不在本模块写业务代码；只放装配、角色配置与跨模块的基础设施任务。
- 新定时任务一律加 `@SchedulerLock` 与 `JobHeartbeat.success(job)`，并登记到专题“超时与定时任务”。
