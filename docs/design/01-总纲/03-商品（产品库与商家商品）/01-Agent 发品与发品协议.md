

## 退出演示后的修订（技能包 1.1.0，2026-11-01）

明细见代码库 docs/design-changes/iteration-1.md #100–#115，演示记录见 docs/demos/iteration-1/。

- **示例与模板**：示例按真实类目运行时生成（保证通过校验）；模板不预填合规事实，类目要求的合规字段留空并注明须按来源填写，不填报 COMPLIANCE_REQUIRED。
- **id 类型**：categoryId 等 19 位 id 在字段表、spec 与 JSON Schema 中为字符串（不带引号的数字仍接受）；spec 新增对象形式的 frontmatterSchema，字符串形式弃用；类目必填（合规、必填属性、净含量）进入 Schema 的 required。
- **内容规则**：违禁词表扩充（best、greatest、#1、number one 等，常见中性用法除外）与全大写单词（≥ 4 个字母，标题与卖点）；每处命中各报一条、行号为原文实际行；金额消息给出完整金额，“2 cents”等数字 + 货币单位一律报出。
- **主图（贴边为 WARNING，待用户确认）**：背景不白为 ERROR；背景白但主体贴边或边距不足为 WARNING，建议四周留 ≥ 3% 白边。
- **规格对应**：Specifications 行按规范化名称匹配属性，数值按“数字 + 单位”比较（单位别名等价，不换算）。
- **revision**：validate 与 submit 同口径，同 revision 同内容为 WARNING（等同重试），内容不同为 ERROR“Expected revision N”。
- **类目搜索**：按相关度排序（叶子名相同优先），limit 默认 10、最大 50。
- **图片来源**：source 表示权利来源；零售商 CDN 上的厂商图标 MANUFACTURER，图片所在页面写进 Sources；不新增 RETAILER。
- **GTIN 与包装尺寸**：品牌商品找不到可核实的 GTIN 时省略并告知商家，仍可提交（按品牌 + 型号 + 变体匹配，未命中进人工审核）；包装重量与尺寸可取自包装标签、零售商页面结构化数据、厂商规格表。
- **公网 OpenAPI**：网关只转发 /v3/api-docs/open。
- **技能包版本**：只托管当前版本（不可变版本目录随“技能包发布”上线）。

## 迭代 4 实现细化（2026-11，以代码与迁移脚本为准）

明细见代码库 docs/design-changes/iteration-4.md。

- **字段大小写（#213）**：offer.fulfillmentType / offer.deliveryModes 忽略大小写，并在校验后的规范化文档中写成大写；其他枚举字段仍区分大小写。JSON Schema 的 enum、校验器允许值与上架允许值改由枚举生成，规范输出逐字节不变（技能包版本不变）。小写现被接受，**请用户复核**。
- **错误文案（#262、#265）**：LISTING_REVISION_CONFLICT 的 message 用 key 变体 sameRevision / expected（参数为 revision、externalRef）；details 中 Issue 的英文 message 属于协议内容（与技能包、JSON Schema 同口径），保持英文、不做多语言。
- **限流（#203）**：/skills/、/.well-known/agent-skills.json、/llms.txt 与 /open/ 一起在网关按 IP 限流（默认 10 r/s、突发 20，超限 429）。


### 一期收尾（2026-11-03）

明细见代码库 `docs/design-changes/iteration-4.md` #300–#393（PR #91–#94 与设计变更 #393）。

- **图片预签名上传（#384）**：`POST /open/listing/v1/uploads`（listing:write，与校验共用限频）签发预签名 PUT（JPEG / PNG / WebP ≤ 10 MB，15 分钟）；uploadId = `upl_` + 32 位随机十六进制，对象 key `listing-upload/{sellerId}/{uploadId}`（私有，按卖家解析）。`ListingImageInspector.inspectUpload` 服务端读回对象按文件头确认格式，与 URL 图片同一套解码检查；提交通过后转存到公开 `product/listing/{sha256}.{ext}`，有效期内被覆盖导致不一致时 422 IMAGE_FETCH_FAILED。技能包升 1.2.0；MCP 的 upload_listing_image 随迭代 5。

## 迭代 5 实现细化（2026-11，以代码与迁移脚本为准）

明细见代码库 `docs/design-changes/iteration-5.md`。

- **MCP 传输（#60）**：`POST /mcp`，手写 Streamable HTTP 无状态子集（一条 JSON-RPC 对应一个 JSON 响应，GET / DELETE 405，无会话，无批量）；校验 Origin 防 DNS rebinding。**偏差**：不用 MCP Java SDK（Servlet 在 Spring MVC 之外，无法复用鉴权与错误体，且 2.2 仍是里程碑版本）；设计的 OAuth 一期为 api-key，OAuth 2.1 放二期。
- **同一实现（#61）**：`ListingOpenService` 收拢限频、幂等与调用方身份；`listing_submission.client_type` 区分 API 与 MCP；REST 行为与 `open.json` 不变。
- **工具（#62）**：search_categories、get_listing_spec、validate_listing、submit_listing、get_listing_status、list_listing_submissions、upload_listing_image，以及新增 withdraw_listing；逐工具判 scope。业务错误用 `isError: true` 的工具结果，参数错误用 JSON-RPC -32602。
- **发现文件（#63）**：`/.well-known/agent-skills.json` 的 mcp 标为可用，`auth` 为 api-key；llms.txt 链接 `/mcp`。
- **虚拟商品配置（#27）**：offer 段追加 `fulfillmentConfig`，VOUCHER / CREDENTIAL 用 `VirtualConfig` 同一套校验；凭证内容不经发品协议导入。
- **技能包**：1.3.0 增加 MCP（#63），1.4.0 增加 `fulfillmentConfig`（#27）。

### 波次 2–3（2026-11-04）

明细见代码库 `docs/design-changes/iteration-5.md`。技能包升到 1.5.0。

- **发布表（#270）**：`listing_skill_release` 追加 archive_key、base_url、rejected_by、reject_note、deprecated_by、download_count、row_version，状态追加 REJECTED。暂存即发起发布；驳回后同版本可重新暂存；已发布或已废弃不能再暂存。暂存前用生产校验器跑包内全部示例，并要求 CHANGELOG 有本版本段落。**偏差**：设计的“CI 上传并刷新 CDN”改为后台暂存时由应用写对象存储（一期无 CDN）。
- **快照下发（#271）**：有发布记录后 v1、latest、固定版本一律由快照下发，代码升版本不影响线上；vN 指该主版本最新已发布；只有固定版本目录是 immutable。没有任何发布记录时退回运行时生成。**请用户确认：上线前发布首版。**
- **公网地址（#272）**：暂存时写死 base_url（优先 `shop.open.public-base-url`，否则操作人必填）。校验和对应写死后的内容，下发不再按请求替换。
- **双人复核（#273）**：权限 `listing:skill:release`；发布人不能复核（同 DualControl 口径，未抽公共类）；通过带 archiveSha256 防替换；废弃单人操作，不能废弃最后一个已发布版本。
- **审核超时（#274、#275）**：`product.listing-review-deadline` 每 15 分钟；每个提交只告警一次（review_escalated_at），一批合并为一个 ListingReviewOverdue，不改提交状态。**偏差**：专题事件列原为“—”，商品不依赖通知，只能发事件。工作台待办读时判定，任务停了也准。
- **统计（#277）**：下载量只计经应用的 zip 与 SKILL.md 请求。首次校验通过率**偏差**：dryRun 不落库，口径是 revision = 1 未 VALIDATION_FAILED 的比例，近 30 天按客户端，不按版本拆。
- **serviceOptions（#278，取代 #121）**：写了才整体替换 offer_service（空列表清空，没写不动），保留后台配的互斥组与排序，内容没变不发事件。校验前移为 Issue。按“offer 交易配置即时生效”**不经审核**。**请用户确认 INCLUDED 不经审核。** **已知限制**：`listApplicableServices` 未做，serviceOfferId 需商家从后台获取；协议不能设互斥组与依赖。
- **巡检（#256、#257）**：`GET /listing/metrics` 最小指标已有。规则库外置未做（`ContentRules` 是内置词表，外置会改变校验行为并牵涉技能包升版），建议单独切片。
- **未做（#279）**：CDN 上传与刷新、agent-skills 多主版本条目；技能包待复核不发邮件。

### 验收与功能收尾（2026-11-05）

明细见代码库 `docs/design-changes/iteration-5.md`。

- **校验不退化（#369）**：规则库只外置数据，引擎结构不变；全大写判定仍大小写敏感。类目必备警示进 spec 与校验器（#370）。
- **技能包 1.6.0（#373）**：CHANGELOG 写明规则可更新、类目可能新增必填警示、已上架商品会被巡检。代码常量已是 1.6.0（`ListingSkillPackService.VERSION`）。
- **不做（#373）**：Agent 任务成功率、人工修改率没有数据（站内助手未上线）。

### 低于 $0.50 的价格提示（2026-11-14，变更 iteration-5 #782）

- **发品协议不变**：listing-md/v1 不含价格（技能包要求文档里不写价格，MCP 也没有改价工具），发品校验没有可检查的价格，所以不新增 Issue code，技能包版本不变（仍 1.6.0）。设价提示放在 `PriceSellerApi`（见“价格模型”），将来开放 Agent 改价时自动带上。**请用户确认**：是否需要在技能包里另写一句“建议价格不低于 $0.50”。
