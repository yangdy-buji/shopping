# B2B 贸易站（VoyageSeek）总计划

规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md`（2026-11-24 用户批准）。设计变更记 `docs/design-changes/b2b.md`。本文是进度入口；每一步有自己的实施计划，前一步验收后再写下一步的细节。

| 步 | 计划 | 状态 |
|---|---|---|
| 0 止损 | —（站点提交 `2db4ac9`） | 完成，2026-11-24 上线并复验 |
| 1 商品与发布 | `docs/plans/b2b-step1-catalog-publish.md` | 完成，2026-11-24 staging 与预览站验收通过（`docs/demos/b2b-step1/README.md`）；生产未动，`master` 换 Astro 留到步 5 |
| 2 询盘与商机 | `docs/plans/b2b-steps2-4.md` T1–T10 | 完成，2026-11-25 合并（PR #182、#184–#186 含步 2–4；dev 演示第 1 轮 16/16，记录 `docs/demos/b2b-step2/`；staging / 预览链路未验证，接通办法 `docs/runbook/b2b-api.md`） |
| 3 人工聊天 | `docs/plans/b2b-steps2-4.md` T11–T13 | 完成，2026-11-25 合并（dev 演示 20/20，记录 `docs/demos/b2b-step3/`；停 Redis、Safari / iOS 真机未验） |
| 4 AI 接待 | `docs/plans/b2b-steps2-4.md` T14–T17 | 代码与 dev 演示完成（2026-11-25，`docs/demos/b2b-step4/`）；真实模型评测复核漏判 0 / 103、误判 0 / 35、回答 55 / 55，剩 5 条（脚手架已修、字面期望与一次超时）重跑后才算达标，`chat.ai` 保持关 |
| 5 正式上线 | `b2b-step5-*`（步 1、2 在 staging 演示通过后写） | 未开始 |

## 跨步约定

- 迁移号段：步 1 用 `V202612229430`–`V202612229435`、`…442`–`459`，步 2 `…460`–`479`，步 3 `…480`–`499`，步 4 `…500`–`519`（2026-11-24 改：`440`、`441` 被 S11 用掉，步 1 未合并的 `436`–`438` 改到 `442`–`444`，后面各步顺移）。开工前核对 main 上的最高号，被占用就整体后移并改这里。
- 共用代码（SPI 配置、agent 网关与守卫、发信、`SessionConfiguration`、网关模板、部署脚本、`ArchitectureRules`）的改动 12 月 11 日前合并；12 月 18 日冻结后只改 b2b、chat、web-b2b、对应后台页、站点仓库、`deploy/env/prod-b2b.env`。
- 平台仓库：每个任务一个 PR，14 道门禁 `summary.md` 全过才合并；推 github 与 Gogs。站点仓库：分支 `b2b` 开发，`npm run check` 通过；**每次推站点 `master` 先问用户**。
- Cloudflare 改动（建桶、令牌、deploy hook、环境变量、构建命令）：先列清单给用户确认再做，做完记进 `docs/runbook/b2b-site.md`。
- 密钥不入仓库：本机 `~/.config/yuanyuan/`，vs 同路径，Pages 用加密环境变量。
