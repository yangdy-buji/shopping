# 迭代 1 退出演示记录（2026-11-01，dev 环境）

退出标准（docs/plans/iteration-1.md）：Claude 读取公网技能包，按规范提交 20 个真实商品，校验打回后修正通过，商品出现在买家端搜索与详情页；运营用表单改价后详情页即时生效。

结论：**全部达成**。

## 过程

| 步骤 | 执行方 | 做法 | 结果 |
| --- | --- | --- | --- |
| 1. 准备类目 | 运营（管理后台接口） | 建 5 个叶子类目与属性模板：Coffee Makers、Blenders、Fans、Headphones、Keyboards；签发发品 API Key（listing:write / read / publish） | — |
| 2. 发品 | 一个从未看过代码的 Claude Agent | 只读公网 `/.well-known/agent-skills.json`、`/skills/listing/v1/…` 与 `/open/listing/v1`；查 Target、厂商官网获取规格、GTIN（校验位逐个核对）与图片；写 Listing Markdown → 校验 → 按问题定位修正 → 提交 | 20 个款（34 个变体）全部提交，状态 IN_REVIEW |
| 3. 校验打回与修正 | 同上 | 校验报 IMAGE_MAIN_BACKGROUND（ERROR）、SPECIFICATION_CONFLICT（WARNING）等，按定位修正后通过；2 个商品复查后以 revision 2 重新提交（旧版本自动 SUPERSEDED） | 修正后全部通过 |
| 4. 审核、设价、入库 | 运营 | 审核 20 个新产品提交 → 每个 offer 设标准售价 → 入库 25 件 | 34 个 offer 由 publish_intent **自动上架**，20 条发品记录变 PUBLISHED |
| 5. 买家端 | 校验脚本 | 13 个关键词搜索覆盖 20 个款；逐个打开详情页核对 JSON-LD 价格 | 20 / 20 可搜到，详情 200，价格一致 |
| 6. 表单改价 | 运营（真实浏览器，Playwright 操作管理后台“价格管理”表单） | Sony WH-1000XM5：$399.99 → $349.99 | 保存后 0.9 秒打开详情页即为 $349.99（JSON-LD 同步）；搜索结果随事件更新为 $349.99 |

## 商品

| externalRef | 商品 | 类目 | 变体 |
| --- | --- | --- | --- |
| COF-MRCOFFEE-12PROG | Mr. Coffee 12-Cup Programmable Coffee Maker | Coffee Makers | 1 |
| COF-CUISINART-DCC3200 | Cuisinart 14-Cup Programmable Coffeemaker DCC-3200NAS | Coffee Makers | 1 |
| COF-HB-46290 | Hamilton Beach 12-Cup Programmable Coffee Maker 46290 | Coffee Makers | 1 |
| COF-HB-PROG12-SS | Hamilton Beach Programmable 12-Cup Coffee Maker（不锈钢） | Coffee Makers | 1 |
| BLD-HB-58146 | Hamilton Beach Power Elite Blender 58146 | Blenders | 1 |
| BLD-OSTER-2IN1 | Oster 2-in-1 One-Touch Blender | Blenders | 1 |
| BLD-OSTER-EASYCLEAN | Oster Easy-to-Clean Blender + Blend-n-Go | Blenders | 1 |
| BLD-NINJA-BN753 | Ninja Professional Plus Blender DUO BN753TGT | Blenders | 1 |
| FAN-LASKO-3733 | Lasko 3733 20-Inch Box Fan | Fans | 1 |
| FAN-HONEYWELL-HT900 | Honeywell TurboForce HT-900 | Fans | 3 |
| FAN-LASKO-TOWER36 | Lasko 36-Inch Oscillating Tower Fan | Fans | 1 |
| FAN-LASKO-DESKTOWER | Lasko Desktop Wind Tower | Fans | 1 |
| HP-SONY-WH1000XM5 | Sony WH-1000XM5 | Headphones | 3 |
| HP-SONY-WHCH520 | Sony WH-CH520 | Headphones | 3 |
| HP-BOSE-QCULTRA | Bose QuietComfort Ultra Headphones | Headphones | 4 |
| HP-BEATS-SOLO4 | Beats Solo 4 | Headphones | 4 |
| KB-LOGI-MXKEYSS | Logitech MX Keys S | Keyboards | 2 |
| KB-LOGI-PEBBLE2 | Logitech Pebble Keys 2 K380s | Keyboards | 2 |
| KB-RAZER-HUNTSMANMINI | Razer Huntsman Mini | Keyboards | 1 |
| KB-RAZER-ORNATAV3X | Razer Ornata V3 X | Keyboards | 1 |

提交的 Listing Markdown 原文见 `listings/`，Agent 的逐次校验与提交记录见 `agent-log.md`。

## 演示中发现并修复的问题

- **外部 Agent 反馈**（`agent-findings.md`，31 条）：示例与真实规格不一致、模板预填合规事实、19 位 id 在 Schema 中声明为整数、违禁词与全大写规则未生效、同一问题只报第一处、价格消息截断、主图背景提示有误导、规格冲突匹配规则不一致、试运行与提交对同一 revision 不一致、文档缺口等。修复见设计变更 #100 起与对应 PR。
- **运营数据**：connectivity 缺 “Bluetooth and Wired”、颜色枚举只有 11 个值——已在 dev 补充（类目数据，不入代码）。
- **平台**（演示前后的部署与 E2E 中发现）：
  - migrate 角色缺 IdGenerator（PR #15）
  - 网关不重新解析上游地址（PR #16 / #17）
  - 不同 offer 并发首次入库在 offer_cost 上死锁（PR #20）
  - 网关未转发技能包路径（PR #22）
  - 后端容器无内存上限，JVM 按整机内存定堆，staging 部署时挤掉 dev（本 PR 加 mem_limit）

## 复现

- dev：买家站 http://localhost:8000 ，管理后台 http://localhost:8001 （初始员工账号见 `~/.config/yuanyuan/dev.secrets`）
- 技能包：http://localhost:8000/.well-known/agent-skills.json
- 商品详情 E2E（含从搜索进入详情）对 dev 运行方式见 `frontend/README.md`
