# 设计变更：B2B 贸易站（VoyageSeek）

规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md`。编号在本文件内连续，引用写 b2b-#N。

| # | 变更 | 内容 | 依据 | 状态 |
|---|---|---|---|---|
| 1 | 新增模块与调用矩阵 | `b2b`、`chat`、`web-b2b`；总纲 §3 调用矩阵加三行 | 用户 2026-11-24 批准 | 已回写 00、22 页 |
| 2 | 动作网关对话输出豁免 | 三个聊天技能直接回复买家，不产生 `AgentAction` | 用户 2026-11-24 批准 | 已回写 21、22 页 |
| 3 | 站点步 0 止损上线 | 不再加载演示聊天；询盘邮件正文真正分行；隐藏 vsmall.cc 链接（站点提交 `2db4ac9`） | 用户 2026-11-24 批准推送 | 已上线并复验 |
| 4 | 只给 B2B 用的产品零售商品页 404 | `ProductBuyerApi.getFamilyDetail`（`/api/buyer/v1/product-families/{id}` 与 `/route`）：款内有变体带标签 `plat.b2b` 且款下没有任何 offer（不论状态）→ `PRODUCT_FAMILY_NOT_FOUND`（原先 200）；建了 offer（含草稿）或没有标签的照旧。搜索与 sitemap 原本就按 offer 收录，未改。测试 `B2bRetailVisibilityIntegrationTest` | 用户 2026-11-24 批准 | 已回写 `docs/design/` 22 页 §4.1（主文档待推送） |
| 5 | 展示内容加请求号列 | `b2b_listing.request_id`（可空、唯一）：「同时建产品」的幂等键，重放返回首次建的 id；参考编号可以改，其唯一键只兜底。违禁词初稿「第一」换成行业第一 / 全国第一 / 销量第一 / 第一品牌（误伤「第一步」） | 实现细化（T3） | 已回写 `docs/design/` 22 页 §4.1（主文档待推送） |
| 6 | 站点发布的细化 | 发布记录与快照版本分开：`b2b_publish_run.catalog_version` 是每条记录的唯一标识（`run-{id}`），新列 `snapshot_version` 是让站点显示的快照版本（回滚与原记录相同），`request_generation` 与 `b2b_publish_request.generation` 用来比较并清除待发布标记（构建期间的修改不丢）。状态 BUILDING / WAITING_LIVE / LIVE / FAILED / SKIPPED；排队 = BUILDING 且 `building_at` 为空；更新的发布出去后旧的 WAITING_LIVE 记 FAILED（SUPERSEDED）。“内容没变”只在 `latest.json` 指的快照确实发出去了时跳过，失败的可以原样重发。去抖：最后一次修改后安静 300 秒，持续修改时最早一次起 600 秒也发；失败后内容问题等下一次修改、其余隔 15 分钟自动再试。回滚只回到曾上线过的快照，含已封禁产品的拒绝；成功后清掉积压标记，下一次修改自动发出库里最新内容。契约：`listings[].packaging` 由双语文字改为双语列表（站点提交 `527b523`）。`ArchitectureRules` 允许 b2b 调 channel-open（用户已批准）。展示商品 slug 不能用 `catalog`（与目录页撞名）。链路采集（alloy）掩码 `deploy_hooks/` 后的路径段 | 实现细化（T5） | 已回写 `docs/design/` 22 页 §4.3（主文档待推送） |
