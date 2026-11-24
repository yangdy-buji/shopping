# 设计变更：B2B 贸易站（VoyageSeek）

规格：`docs/design/01-总纲/22-B2B 贸易站（VoyageSeek）.md`。编号在本文件内连续，引用写 b2b-#N。

| # | 变更 | 内容 | 依据 | 状态 |
|---|---|---|---|---|
| 1 | 新增模块与调用矩阵 | `b2b`、`chat`、`web-b2b`；总纲 §3 调用矩阵加三行 | 用户 2026-11-24 批准 | 已回写 00、22 页 |
| 2 | 动作网关对话输出豁免 | 三个聊天技能直接回复买家，不产生 `AgentAction` | 用户 2026-11-24 批准 | 已回写 21、22 页 |
| 3 | 站点步 0 止损上线 | 不再加载演示聊天；询盘邮件正文真正分行；隐藏 vsmall.cc 链接（站点提交 `2db4ac9`） | 用户 2026-11-24 批准推送 | 已上线并复验 |
| 4 | 只给 B2B 用的产品零售商品页 404 | `ProductBuyerApi.getFamilyDetail`（`/api/buyer/v1/product-families/{id}` 与 `/route`）：款内有变体带标签 `plat.b2b` 且款下没有任何 offer（不论状态）→ `PRODUCT_FAMILY_NOT_FOUND`（原先 200）；建了 offer（含草稿）或没有标签的照旧。搜索与 sitemap 原本就按 offer 收录，未改。测试 `B2bRetailVisibilityIntegrationTest` | 用户 2026-11-24 批准 | 已回写 `docs/design/` 22 页 §4.1（主文档待推送） |
| 5 | 展示内容加请求号列 | `b2b_listing.request_id`（可空、唯一）：「同时建产品」的幂等键，重放返回首次建的 id；参考编号可以改，其唯一键只兜底。违禁词初稿「第一」换成行业第一 / 全国第一 / 销量第一 / 第一品牌（误伤「第一步」） | 实现细化（T3） | 已回写 `docs/design/` 22 页 §4.1（主文档待推送） |
