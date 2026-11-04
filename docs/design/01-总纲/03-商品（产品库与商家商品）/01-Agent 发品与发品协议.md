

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
