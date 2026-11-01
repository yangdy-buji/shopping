# 迭代 1：设计变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。决定回写主文档后在此标注。

## 一、已确认的变更

| # | 事项 | 决定 | 依据 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | 本地 S3 / SES 模拟 | 用 MinIO（S3）与 Mailpit（邮件收件箱）替代 LocalStack | 用户确认；LocalStack 新版镜像可能需要账号令牌，MinIO / Mailpit 免费开源无需账号 | 工程与交付规范 §4 local 环境 | 已回写 |
| 2 | 登录态 | 服务端会话（Spring Session + Redis、HttpOnly Cookie、CSRF 双提交）；买家滑动 30 天 / 绝对 90 天，员工空闲 30 分钟 / 绝对 12 小时；auth_refresh_token 改为设备登录记录 auth_session | 用户确认；API 与鉴权规范 §7、§8 与用户分页 JWT 方案冲突，一期无网关 | 用户、商家与权限“认证与数据隔离” | 已回写 |
| 3 | 员工账号 | 一期自营团队与平台运营都用 admin_account（邮箱 + Argon2id + 强制 TOTP，首次登录绑定），商家视角接口固定 seller_id = 1；seller_staff 留给二期商家端；SSO 二期 | 用户确认；API 与鉴权规范 §8 | 用户、商家与权限“认证与数据隔离” | 已回写 |
| 4 | 地址校验调用方向 | 调用矩阵新增“用户 → 渠道（物流，仅地址校验）”；ArchUnit 允许 user 调 channel-logistics | 用户分页 BuyerApi.verifyAddress 写明“经 channel-logistics 调 EasyPost”，矩阵漏列 | 总纲 §3 调用矩阵 | 已回写 |
| 5 | 社交登录的身份校验位置 | web-buyer 换码并校验 id_token（签名、iss、aud、exp、nonce），AuthApi.socialLogin 只接收校验后的身份（provider、subject、email、emailVerified）而不是原始 idToken | 领域模块不得直接访问外部系统；API 规范已写“回调由 web-buyer 处理” | API 与鉴权规范 §7 | 已回写 |
| 6 | SES 接入方式 | 渠道模块经 SES 的 SMTP 端点发信（Jakarta Mail），不引入 SES SDK；本地与 dev 指向 Mailpit | 同一实现覆盖本地与生产，少一个依赖；退信与投诉回调仍走 SNS → web-hook（随事件通知加入） | 通知与统计 §渠道 | 已回写 |
| 7 | 表结构细化 | admin_account 增加 must_change_password（初始密码首次登录须修改）；otp_challenge.purpose 增加 SOCIAL_BIND；permission.`sensitive` 为 MySQL 保留字，DDL 与 SQL 加反引号；权限点目录增加 cs:case | 实现所需 | 用户、商家与权限 表结构（以迁移脚本为准） | 记录于此 |
| 8 | “不是我”链接 | 新设备提醒邮件链接指向买家站确认页 /account/sessions/revoke?token=…，页面 POST 令牌才登出 | 邮件安全网关（如 Outlook Safe Links）会预取 GET 链接，误登出买家自己的新设备 | 用户、商家与权限“账号安全与找回”（实现细节，记录于此） | 记录于此 |
| 9 | Spring Session 与 ElastiCache | indexed 会话仓库启动时执行 CONFIG SET notify-keyspace-events；ElastiCache 禁止 CONFIG。AWS 阶段设 spring.session.data.redis.configure-action=none，并在参数组中开启 keyspace 事件（Egx） | 本地 Redis 默认允许 | infra/README.md（Terraform 时落实） | 记录于此 |

## 一（续）、切片 2 商品（类目、产品库、offer）实现中的细化与偏差（待回写主文档）

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 10 | 枚举与值对象的包 | ProductType、OfferStatus、ReturnPolicy、Compliance、VariantAttr 等放 `product.api`（设计写在 domain） | api 的 DTO 引用它们，其他模块只能依赖 api 包 | 商品“领域模型” | 已回写（实现细化节） |
| 11 | brand_authorization.auth_type | VARCHAR(32)（设计 16） | AUTHORIZED_DEALER 有 17 个字符 | 商品“表结构” | 已回写（实现细化节） |
| 12 | 表字段补充 | category.version、product.status_reason、offer.content_review_note、brand_authorization.review_note / version；新表 product_request_log（requestId 幂等，与业务同事务） | 条件更新、审核意见展示、幂等落库 | 商品“表结构” | 已回写（实现细化节） |
| 13 | 接口补充 | CatalogAdminApi 增加查询方法（类目树、属性、品牌、前台类目、款、产品、提交、授权列表）；OfferSellerApi 增加 listWarrantyTerms、submitBrandAuthorization；新增 ProductMediaApi.createImageUpload；SaveProductCommand 增加 bulletPoints、inTheBox、netContent、operatorId；SubmitProductCommand 增加 variantAttrIds；SaveOfferCommand 增加 deliveryModes，去掉 services（迭代 6） | 管理后台页面与 product_version.operator_id 需要；授权清单需要提交入口 | 商品“服务接口” | 已回写（实现细化节） |
| 14 | ProductMatchView.score | BigDecimal（设计 double） | ArchUnit 禁止 api 中出现 double | 商品“服务接口” | 已回写（实现细化节） |
| 15 | listIndexableProductIds | 返回 common 的 CursorPage（nextCursor 为 id 字符串） | 复用公共分页类型 | 商品“服务接口” | 已回写（实现细化节） |
| 16 | 上架前置条件“配置完整”的口径 | 退货政策；实物须产品毛重、配送方合法、商家配送须备货天数；券与凭证须履约配置；运费模板暂不强制；可售只看 StockQueryApi.inStock（不按配送方过滤仓）；能力判定只看 cap_flags 位 2，OfferPublishCheckExt 不做 | 运费模板归履约（未实现）；扩展框架一期不做 | 商品“状态” | 已回写（按建议实现，请用户复核） |
| 17 | 一期限制在保存时拒绝 | 成色非 NEW、销售模式非 IN_STOCK、履约类型非 PHYSICAL / VOUCHER / CREDENTIAL 保存即报 PRODUCT_NOT_SUPPORTED_YET | 早失败，避免存下永远不能上架的 offer | 商品“状态” | 已回写（实现细化节） |
| 18 | 产品创建即 ACTIVE | 运营建品与审核通过的新产品直接 ACTIVE，只发 ProductChanged(CREATED)，不另发 ACTIVATED | 一期没有产品草稿流程 | 商品“状态” | 已回写（按建议实现，请用户复核） |
| 19 | 多变体提交的 offer 绑定 | 新产品提交审核通过后，关联 offer 绑定到第一个变体（表单发品）；发品协议的多变体提交按 sellerSku 绑定到各自变体，见 #63 | 表单一次提交一个在售变体；多变体映射由发品协议的 listing_submission_offer 承担（切片 3） | 商品“关键流程” | 已回写（按建议实现，请用户复核） |
| 20 | 字段来源优先级 | 一期按产品整体判定（低优先级来源不能编辑高优先级来源维护的产品），不做字段级 | 一期只有平台与商家两类来源 | 商品“两层模型” | 已回写（实现细化节） |
| 21 | publish_intent 生命周期 | 适用于任何未上架 offer；上架、手动下架、停产、封禁时清零 | 避免手动下架后被价格 / 库存事件再次自动上架 | 商品“状态” | 已回写（实现细化节） |
| 23 | 一期不启用的 DTO 字段 | OfferBrief.shopName 为空（商品模块不依赖 merchant，由 web-buyer 组装）；services、tags、extAttrOptions、propagatedAttrs 恒为空；TagValue 用 Map&lt;String,Object&gt;，ExtAttrOption.values 用 List&lt;String&gt;（EnumOption 类型尚不存在）；ProductMatchView 增加 status；offer.shop_id 一期固定 1 | 调用矩阵与“模型扩展与打标”一期不做 | 商品“服务接口” | 已回写（实现细化节） |
| 24 | 商品操作的审计位置 | web-admin 在同一事务内调用 AuditApi（product 不依赖 user） | 调用矩阵中商品不调用用户模块 | 商品“服务接口” | 已回写（实现细化节） |
| 25 | 图文净化 | detailHtml 用 jsoup Safelist.relaxed 白名单净化后入库 | 设计要求“已净化的 HTML”；切片 3 起商家与 Agent 内容会进入、切片 5 在买家端渲染 | — | 已回写（实现细化节） |
| 22 | 商品图片上传 | 后端签发 S3 预签名 PUT（10 分钟），浏览器直传，库里存公开 URL；对象存储客户端在 shop-common（`ObjectStorage`），本地 MinIO 用 alpine/minio 社区构建（官方 minio/minio 镜像已不可拉取），bucket 由后端启动时创建（dev 端口 9100 / 9101，staging 19100 / 19101） | 不经后端转发文件；与发品协议 uploadImage 同一机制 | 工程与交付规范 §4 | 已回写（实现细化节） |

## 一（续）、切片 2 价格与库存实现中的细化与偏差（待回写主文档）

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 26 | 价格接口包名 | PriceQueryApi / PriceSellerApi / PriceAdminApi 放 `product.api`（设计 `product.price.api`） | Modulith 命名接口只覆盖一个包 | 价格模型“服务接口” | 已回写（实现细化节） |
| 27 | 价格对外字符串 | 取价来源 LIST / SALE、划线类型 WAS_PRICE / MSRP / NONE、PriceChanged.priceType 用 LIST；库与领域层仍用设计的 REGULAR / WAS，转换集中在 PriceCodes；事件里的 productType、priceType 用字符串 | 对外名称自解释；事件契约库不依赖商品模块的枚举 | 价格模型“服务接口”“领域事件” | 已回写（按建议实现，请用户复核） |
| 28 | 价格命令带 operatorId | ChangePriceCommand、confirmChanges、scheduleSale、cancelSale、submitMsrp 增加 operatorId；新增 getOfferPrices、listGuardrails | 改价单、日志、价格行的操作人列非空；页面需要 | 价格模型“服务接口” | 已回写（实现细化节） |
| 29 | 类目护栏 | PricedOffer 增加 categoryId（所绑定产品的后台类目），护栏 OFFER → CATEGORY（叶子类目本身）→ GLOBAL 就近匹配 | 设计要求类目级护栏；端口原先缺类目 | 价格模型“价格护栏与审批” | 已回写（实现细化节） |
| 30 | 限时价排期触发护栏 | scheduleSale 触发护栏时抛 PRICE_GUARDRAIL_CONFIRM_REQUIRED（details 带 requestId），改价单先独立提交，可确认或等审批 | 设计签名返回 long，无法同时返回护栏结果 | 价格模型“服务接口” | 已回写（实现细化节） |
| 31 | 审批权限 | 审批与改价同一权限点 product:price，后端禁止审批自己发起的改价 | 设计未单列审批权限；职责分离靠“不能自批” | 管理后台“价格治理” | 已回写（实现细化节） |
| 32 | 价格表结构细化 | price_change_request 增加 current_amount、price_id、review_reason、version；price_change_log 唯一键 (offer_id, price_version)；MSRP 行 start_at / end_at 表示核验有效期（核验时刻至 +90 天） | 审批展示与并发兜底；不增列表达核验有效期 | 价格模型“表结构” | 已回写（实现细化节） |
| 33 | 划线价优先级 | 前期价与 MSRP 同时满足时优先前期价 | 设计未写；前期价是本平台真实成交依据，合规风险更低 | 价格模型“划线价规则” | 已回写（实现细化节） |
| 34 | 价格读缓存 | 一期不做本地缓存，bypassCache 不影响结果 | PriceChanged 只在发布实例内投递，多实例缓存会读到旧价；退出标准要求改价即时生效 | 价格模型“生效与一致性” | 已回写（实现细化节） |
| 35 | 每日快照口径 | 当天任意时段在促销即 on_sale；on_shelf 取快照时刻；units_sold 待交易模块合并（暂 0）；unitPricePerMeasure 待产品净含量（暂空） | 从严判定前期价；依赖尚未交付 | 价格模型“生效与一致性” | 已回写（实现细化节） |
| 36 | 库存表结构细化 | order_allocation 增加 shipped_quantity、released_quantity；新增 stock_lock_tombstone（设计只描述了语义）；sourceAndLock 重放结果存 sourcing_log.result | 分批出库与部分退款；重放须原样返回 giftShortages / lowStock | 库存与仓储“表结构” | 已回写（实现细化节） |
| 37 | 库存错误码与流水类型 | ORDER_ABORTED → INV_ORDER_ABORTED；INBOUND 与 DAMAGE 的流水 biz_type 记 ADJUST；INIT 流水 biz_no 为 offerId；调整 / 安全库存遇到无库存行报 INV_STOCK_NOT_FOUND（库存不能调商品模块区分服务类） | 错误码须带模块前缀；设计 biz_type 枚举无对应值 | 库存与仓储“表结构”“服务接口” | 已回写（实现细化节） |
| 38 | 报损 DAMAGE 的含义 | 正数，从可售转入残次，之后走残次处置单（SCRAP / RTV / LIQUIDATE）并记损失 | 设计注释写“增量（可负）”；转残次可追溯处置与损失，盘点差异另走 STOCKTAKE | 库存与仓储“核心接口” | 已回写（按建议实现，请用户复核） |
| 39 | 调整单字段 | AdjustmentLine 增加 unitCost（INBOUND 必填，更新 offer_cost 移动加权成本）；AdjustmentCommand 增加 supplierName、poRef、recoveryAmount；新增 cancelAdjustment、listAdjustments；confirm / cancel 带 sellerId | 设计要求入库更新成本但签名无单价；草稿须可撤销；二期多商家隔离 | 库存与仓储“服务接口” | 已回写（实现细化节） |
| 40 | 库存列表的商品信息 | StockRowView 不含 sellerSku / title / stockAlertSubscribers（库存不调商品与用户）；web-admin 经 OfferInternalApi 补充 sellerSku / title，标题与 sellerSku 搜索由 OfferSellerApi 解析为 offerIds；到货提醒订阅数随用户模块到货通知交付 | 调用矩阵：库存只调平台配置 | 库存与仓储“服务接口” | 已回写（实现细化节） |
| 41 | 回补 restore 的分支 | 分配仍有未出库数量 → 释放 committed（未发货仅退款）；已出库 → 退货入仓（可售或残次）；从未出库 → 拒绝 | 设计按场景描述，实现按分配状态判定 | 库存与仓储“核心接口与库存流转” | 已回写（实现细化节） |
| 42 | 单仓下的简化 | 默认仓固定 PLATFORM，订阅 OfferChanged 时不看配送方；previewSourcing 不做 5 分钟缓存；主商品在默认仓无库存行按缺货 | 一期单仓 | 库存与仓储“选仓” | 已回写（实现细化节） |

## 二、本切片按计划留到后续迭代的内容

| 内容 | 计划迭代 | 原因 |
| --- | --- | --- |
| 风控 RiskApi（SEND_OTP 的人机验证挑战、黑名单） | 迭代 2（与下单风控一起） | 本切片用 Redis 冷却与 IP 限流兜底 |
| 改邮箱（新旧邮箱双验证、7 天撤销）、账户注销 | 迭代 4 上线加固 | 账号页的安全类功能集中交付 |
| notification 的 RecipientResolver 实现、事件到模板映射、偏好与退订、站内信 | 迭代 2 起（订单通知） | 本切片只需同步发送 |
| Apple 登录的真实联调 | Apple 开发者账号就绪后 | 代码与模拟测试已完成 |
| EasyPost 真实地址校验 | 测试 key 就绪后 | 适配器与录制响应测试已完成，运行时用桩 |
| 库存 reallocate 与 AllocationReallocated 事件 | 迭代 3（履约） | 改派需要多仓（迭代 2）且由履约消费 |
| 选仓规则链、仓库增删改、服务区域与能力、规则模拟、选仓日志、shipping_zone 导入、stock_velocity 汇总、库存每日对账 | 迭代 2（多仓与下单） | 一期迭代 1 只有单仓；对账依赖交易订单 |
| previewSourcing 结果缓存 | 切片 5 | 详情页高频调用时再加 |
| 运费模板纳入上架前置条件 | 迭代 2（履约运费） | 运费模板归履约模块，尚未实现 |
| price_daily.units_sold、成本改读库存移动加权成本 | 迭代 2（交易） | 依赖订单销量与成本接口 |


## 三、切片 3（发品协议 v1）实现取舍

| # | 事项 | 决定 | 依据 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 43 | OpenApiKeyApi 包名 | 放在 `com.yuanyuan.user.api`，设计为 `user.api.open` | Spring Modulith 的命名接口 api 不覆盖子包，放子包则 web-open / web-admin 违反边界 | 用户、商家与权限 open-auth | 待确认 |
| 44 | authenticate 返回值 | `Optional<ApiKeyPrincipal>`（无效时为空，不区分原因），principal 增加 prefix | 防探测；错误码 OPEN_ 由 web-open 决定；prefix 用于调用日志与限流键 | 同上 | 待确认 |
| 45 | open_api_key 增列 | `rotated_from`、`version`；轮换为“签发新 Key + 旧 Key 在重叠期（默认 24 小时）后过期” | API 规范 §9“轮换（新旧 Key 并存一段时间）” | 同上（以迁移脚本为准） | 待确认 |
| 46 | 新权限点 | `open:manage`（敏感），预置角色不含，管理员（*）可用 | 设计 open-auth 写明 open:manage | 用户、商家与权限 权限点 | 记录于此 |
| 47 | 原文存储 | listing_submission 增加 `content MEDIUMTEXT`，`content_key = db:{submissionNo}`；另增 `reviewer_id`；listing_submission_offer 冗余 `seller_id`、`external_ref` | 原文迁出到对象存储留到后续（当前对象存储只用于图片）；sellerSku 归属判定（SKU_CONFLICT）需按商家查 | Agent 发品与发品协议 表结构 | 待确认 |
| 48 | DTO 位置与命名 | 设计的 `product.listing.api.*` 改为 `product.api.ListingProtocolApi` 内嵌 record（Issue、SubmissionView…） | 约定“对外 DTO 直接放 product.api”，嵌套避免与商品提交的同名类型冲突 | 同上 服务接口 | 待确认 |
| 49 | 补充 Issue 代码 | `SPECIFICATION_CONFLICT`（WARNING）：Specifications 行与头部冲突，以头部为准 | 设计正文要求报 WARNING 但代码表未列 | 同上 Issue 代码表 | 记录于此 |
| 50 | 无代码对应的规则映射 | 标题超长、卖点条数、Specifications 表格格式 → FIELD_TYPE（定位到章节）；标题全大写单词 → CONTENT_PROHIBITED_WORD（WARNING）；正文外链 → CONTENT_HTML；未知头部字段 → FIELD_TYPE（WARNING）；类目不存在 / 停用、保修条款不可用 → ENUM_NOT_ALLOWED；同一文档内 GTIN 重复 → GTIN_IN_USE、sellerSku 重复 → SKU_CONFLICT | 设计未细化 | 同上 | 记录于此 |
| 51 | 文档格式细化 | `compliance.hazmat` 可写 `NONE` 或 `{hazmatClass, unNumber}`；`batteries.contained: true` 等同 `packing: IN_EQUIPMENT`；数值可写带单位的字符串（"1.2 lb"、"17.5 in"、"40 hours"）；gtin 必须是加引号的字符串 | 与设计示例兼容并一一映射 Java Compliance | 同上 文档格式 | 记录于此 |
| 52 | SHIP_RESTRICTION_CONFLICT 判定 | 锂金属电池、或单独销售（STANDALONE）的锂离子电池未声明危险品等级；危险品允许 APO/FPO | 设计示例（内置锂电池 + hazmat NONE）应当通过 | 同上 | 记录于此 |
| 53 | 无可识别 externalRef / revision 的提交 | 不落记录，返回 422 LISTING_VALIDATION_FAILED（details.issues） | 幂等键缺失无法形成记录 | 同上 提交规则 | 待确认 |
| 54 | SUPERSEDED 时机 | 新版本通过同步校验（进入 IN_REVIEW）时才把旧的 IN_REVIEW 置 SUPERSEDED，并撤回其产品提交；新版本校验失败不影响审核中的旧版 | 避免一次错误提交打断审核 | 同上 | 待确认 |
| 55 | 同一 revision 不同内容 | 409 LISTING_REVISION_CONFLICT | 幂等只对同内容重试成立 | 同上 | 待确认 |
| 56 | 图片 | uploadId 一律 IMAGE_FETCH_FAILED（预签名上传未上线）；URL 抓取与转存在 product 模块 infrastructure 内实现（SSRF 与 DNS rebinding 防护，见 #68、#69），未经 channel 模块 | 抓取商家给的任意公网图片不是渠道对接，暂不新建 channel 模块——请确认 | 同上 公网访问与发布 / 安全 | 待确认 |
| 57 | 单号 | `LS` + 雪花 id 的 36 进制大写 | 19 位纯数字会被日志掩码误判为卡号 | 同上 | 记录于此 |
| 58 | 技能包托管 | dev 由 web-open 直接提供 /skills/listing/…、/.well-known/agent-skills.json、/llms.txt；参考文档与常用类目模板运行时生成；zip 固定时间戳，内容不变则 sha256 不变；OpenAPI 地址为 /v3/api-docs/open；listing_skill_release 表与“技能包发布双人复核”未做 | iteration-1 外部依赖表：dev 上由 web-open 提供同一路径 | 同上 | 待确认 |
| 59 | 限流位置与默认值 | web-open 用 Redis 固定窗口：每 Key 每分钟 120（新增）、validate 每商家每分钟 60、submit 每商家每日 500 / 每 externalRef 每日 20；sys_config 可调 | API 规范 §9“按 Key 限流”未给数值 | API 与鉴权规范 §9 | 待确认 |
| 60 | open 分组 OpenAPI | 提交 frontend/api-client/openapi/open.json，CI 用 oasdiff 比对破坏性变更（不生成前端类型） | API 规范 §6：open 是对外契约 | 工程与交付规范 | 记录于此 |
| 61 | 发品规范的合规必填与净含量来源（ListingCatalogSource） | 合规必填直接取类目 `compliance_flags`（PROP65 / HAZMAT / CHILDREN / BATTERIES，该列已存在）；“要求 netContent”没有对应列，约定 `compliance_flags` 含 `NET_CONTENT` 时要求（运营在类目表单中维护），该标记不作为合规字段下发 | 净含量标注本身是 FPLA 的合规要求，复用已有 JSON 列不加迁移；按属性模板推导会与头部 netContent 字段重复 | 商品“表结构”category.compliance_flags 注释；发品协议“规范按类目生成” | 待确认 |
| 62 | 先匹配的口径 | 按 GTIN 精确命中产品库；否则品牌 + 型号（规范化）+ 变体维度全部一致且唯一的 ACTIVE 产品才算命中；同一 sellerSku（或 variants[].offerId）已有且已绑定产品的 offer 视为命中该产品（与 GTIN 结果冲突时 409）；GTIN 命中停产 / 封禁产品时整个提交 409（不静默转为新产品）；部分命中时未命中的变体单独进一个新款（不并入已命中变体所在的款） | 防止同型号不同颜色绑错；停产产品不能新建 offer；跨款合并需运营判断 | 发品协议“转换为商品数据” | 待确认 |
| 63 | 多变体提交的 offer 绑定（对应 #19） | `SubmitProductCommand` 增加 `listingSubmissionNo`（写 product_submission.listing_submission_no）与 `variantSellerSkus`（与 variants 一一对应）；审核通过时按 offer.sellerSku 绑定到同位置的变体，同一事务经模块内端口 `ListingProductBinding` 回填该提交单号下的 listing_submission_offer.product_id；表单发品（variantSellerSkus 为空）仍绑定第一个变体；“合并到已有产品”时全部绑定合并目标 | 设计：一次提交可能对应多个 offer，对应关系记在 listing_submission_offer；产品提交草稿须带变体与 sellerSku 的对应才能在审核时还原 | 商品“服务接口”ProductSubmissionApi；“关键流程” | 待确认 |
| 64 | 新版本沿用 offer 草稿 | 上一版被驳回 / 撤回 / 取代后提交新版本：同一 sellerSku 的未绑定草稿改挂到本版的产品提交（`OfferShelfService.relinkSubmission`，内容审核回到 PENDING）；此前未命中、本版命中产品库的草稿改绑已有产品（`bindExistingProduct`，内容审核按快速通道规则，解除与旧提交的关联）；草稿其余字段经 `OfferSellerApi.saveOffer` 更新 | offer 编辑不允许改 submission / product，原草稿会永远绑不上产品 | 发品协议“提交规则” | 记录于此 |
| 65 | 转换时的缺省与映射 | 文档未写退货政策 / 备货天数用类目默认（offer 子域只在已绑定产品时回落类目默认）；createdVia：API / MCP → OPEN_API，AGENT_INTERNAL → AGENT，WORKBENCH → IMPORT；产品标题即文档 Title（变体差异由变体维度展示）；Specifications 中未对应属性的行并入图文规格表；开放接口提交的产品版本操作人记 0；requestId 由 submissionNo 派生（重复调用返回同一批记录）。另修正：解析器把 19 位雪花 id（categoryId、warrantyTermsId、offerId）判为类型错误；EVENT_PUBLICATION 增加 (listener_id, completion_date) 索引（V202611140902），Modulith 按监听器标记完成时不再锁住全部未完成行，消除与并发发布的死锁（全量测试中复现） | 待审核产品的草稿须在转换时补齐必填配置 | 发品协议“转换为商品数据” | 记录于此 |
| 66 | 修改建议（EDIT_SUGGESTION）的范围 | 命中产品库时比较标题、卖点、包装清单、图文（同一渲染与净化结果）、型号、毛重，有差异即生成修改建议，不阻塞 offer；不比较图片（转存后地址必然不同）；属性差异与 packageDimsIn 无法提议（修改建议只支持 EDITABLE 字段、SaveProductCommand 无包装尺寸）；修改建议独立于发品结果（撤回 / 驳回不联动）；品牌库未命中时 brandId 为空、品牌名只留在原文中 | 修改建议本身进入产品审核队列；扩展 EDITABLE / 新增品牌由运营处理 | 商品“服务接口”SuggestEditCommand；发品协议“转换为商品数据” | 待确认 |
| 67 | 提交记录“通过”联动内容审核 | 运营在提交记录中通过（或新产品提交审核通过后置 APPROVED）时，命中产品库但未走快速通道、内容审核仍为 PENDING 的 offer 置 APPROVED，之后按 publish_intent 自动上架（`ListingConverter.approve`） | 否则这些 offer 永远满足不了上架前置条件 | 发品协议“校验与打回”异步审核 | 记录于此 |
| 68 | 图片转存与图文渲染 | 外部图片在提交事务之外抓取并转存到对象存储（`ObjectStorage.put`，key `product/listing/{sha256}.{ext}`，同内容幂等），转存前重新解码并与校验结果比对尺寸与白底（防两次请求之间换图——快速通道没有人工复核），产品媒体写平台地址；转存失败按 422 返回 IMAGE_FETCH_FAILED、不落记录（revision 未占用）；dryRun 不转存。Description 用 commonmark 0.30.1 渲染（原始 HTML 转义、链接净化）后经切片 2 的 jsoup 白名单净化写 detailHtml | 设计“抓取后转存到平台存储”“Markdown 渲染前去除原始 HTML 与脚本”；网络 I/O 不放进事务 | 发品协议“公网访问与发布 / 安全” | 记录于此 |
| 69 | 抓图加固与放置位置 | Apache HttpClient 5 + 自定义 DnsResolver：每次建连只解析一次、校验全部地址后只把校验过的地址交给连接器（Host 头与 SNI 保持原域名），重定向逐跳重走；接受 JPEG / PNG / GIF / WebP（TwelveMonkeys imageio-webp 3.15.3）；成功结果缓存 10 分钟、失败 60 秒；实现仍在 product infrastructure（是否改经 channel 模块见 #56）。迁移改为 V202611140900 / V202611140901（避开切片 4 已占用的版本） | JDK HttpClient 不能自设 Host 且直连 IP 会破坏 SNI；失败缓存过长会让修好的图片 10 分钟内仍被打回 | 发品协议“公网访问与发布 / 安全” | 待确认 |

本切片未做（按计划或依赖）：MCP 服务（迭代 5）、uploadImage 预签名上传（对象存储接入后）、ReviewDeadlineJob 审核超时告警（依赖通知）、API Key 90 天未使用提醒（依赖通知）。
