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
| 19 | 多变体提交的 offer 绑定 | 新产品提交审核通过后，关联 offer 绑定到第一个变体 | 表单一次提交一个在售变体；多变体映射由发品协议的 listing_submission_offer 承担（切片 3） | 商品“关键流程” | 已回写（按建议实现，请用户复核） |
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

## 一（续）、切片 5 商品详情实现中的细化与偏差（待回写主文档）

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 90 | 详情页渲染与缓存 | 页面服务端动态渲染（读取 ?v= 即为动态页，Next 默认 `private, no-cache, no-store`），每次请求向后端取当前有效价与可售；后端详情与路由判定接口 `Cache-Control: no-cache`；价格模块不做本地缓存（#34）。改价、上下架在下一次请求即生效，无需失效通知。未采用“ISR + CDN 60 秒 + 商品变更事件失效、价格客户端另取” | 设计内部有冲突：JSON-LD 的 offers.price 必须在服务端 HTML 中，而矩阵要求价格客户端获取；PriceChanged 只在发布实例内投递，本地与 dev 没有 CDN，也没有失效通道；退出标准要求运营改价即时生效。AWS 阶段如需 CDN：页面 s-maxage 短缓存 + 价格岛客户端刷新 + CloudFront 按 ProductChanged / OfferChanged / PriceChanged 失效（需评估 CsrfFilter 对匿名 GET 下发的 Set-Cookie） | 买家端前端架构 §2 | 记录于此（请用户确认） |
| 91 | 301 / 410 / 404 的判定位置 | buyer-web 的 proxy 对 /p/{段} 先调 `GET /api/buyer/v1/product-families/{familyId}/route?v=`（不带 Cookie，只读商品不取价）：slug 不一致 → 301 到当前 slug（保留有效 v 与其他参数）；v 不属于该款或非数字 → 301 到款页；BLOCKED → 重写到 /product-unavailable 并返回 410；款不存在或段不合法 → 404。详情接口 `GET /api/buyer/v1/product-families/{familyId}?v=`；页面对 404 / 410 再兜底一次 | App Router 页面只能产生 200 / 404 / 307 / 308，301 与 410 须在 proxy 决定；路由判定接口不取价格、库存与店铺名，但内部仍按款组装商品详情（媒体、属性、图文、offer 快照），每次详情页请求多一次商品读；变体链接关闭预取（prefetch={false}），避免每个变体各触发一次。需要时可为它增加只读款、产品状态与 slug 的轻量方法。不保存 slug 历史：任何不一致都 301 到当前 slug。路径中的 familyId 与设计的详情页 URL 一致（API 规范“雪花 id 不作路径参数”针对业务单据） | 商品“URL 与 SEO”；买家端前端架构 §7 | 记录于此 |
| 92 | 410 的错误类别 | common 的 ErrorCategory 增加 GONE(410)；ProductError 增加 PRODUCT_GONE（web-buyer 对 BLOCKED 详情抛出） | 设计要求封禁商品 410，原映射表没有 410 | API 与鉴权规范 §3 映射表 | 记录于此 |
| 93 | 按款取详情 | ProductBuyerApi 新增 `getFamilyDetail(familyId, productId)` 返回 FamilyDetailView(detail, requestedMatched)；默认变体：有在售 offer 的 ACTIVE → ACTIVE → RETIRED → BLOCKED（同级按 id）；DRAFT 对买家不可见（款下没有可见变体按款不存在）；ProductDetailView 增加 variantDimensions（维度名，供选择器分组），siblings 不含 BLOCKED / DRAFT | 设计 URL 以款为主（不带 v 也要能打开），原接口只能按 productId 取；VariantAttr 只有取值没有维度名 | 商品“服务接口” | 记录于此 |
| 94 | 能力位的读取 | OfferBrief 增加 priceHidden（cap_flags 位 3）与 addToCartDenied（位 1 或位 2）；位定义与判定集中在商品模块 `domain.offer.CapFlags`（OfferShelfPolicy 同用），web-buyer 不读位图；隐藏价格时详情不输出价格（含 JSON-LD），仍按有价判定可购买 | 设计写“隐藏价格、加购按钮由能力判定决定”，OfferBrief 原无能力字段；展示与执行共用一套判定 | 商品“服务接口”；专题“模型扩展与打标” | 记录于此 |
| 95 | 商品图片 | next/image 以 unoptimized 方式直出对象存储 URL（主图 priority、缩略图懒加载） | 本地 MinIO、未来 CloudFront 的域名未定，Next 图片优化需要 remotePatterns；多尺寸 WebP / AVIF 由 AWS 阶段 CloudFront 图片处理或配置 remotePatterns 后启用 | 买家端前端架构 §9 | 记录于此 |
| 96 | JSON-LD 字段口径 | sku = productId（产品没有 sku 字段，sellerSku 是商家内部编码），mpn = 型号，description = 要点拼接，seller = 店铺名，限时价输出 priceValidUntil；aggregateRating 随评价（迭代 5），BreadcrumbList 待类目路径进入详情接口 | 设计写“sku 取产品”但产品表无 sku | 商品“URL 与 SEO”；买家端前端架构 §7 | 记录于此（请用户确认 sku 口径） |
| 97 | 加购按钮与本切片未做的详情模块 | 有货时“Add to cart”禁用并说明 “Online ordering opens soon.”，缺货 / 停产显示原因；立即购买、收藏、到货通知、预估到手价、邮编预计送达、活动标签与优惠券、赠品、可选服务、买家可选参数、限购提示、评价不在本切片 | 购物车与计价在迭代 2，评价迭代 5；预计送达依赖选仓预演与承运商时效（迭代 2–3），因此本切片也未调用 previewSourcing，其结果缓存随预计送达交付 | 买家端页面清单 #4 | 记录于此 |
| 98 | 停产页的同类推荐 | 停产（RETIRED）显示 “discontinued” 提示与 Discontinued 可售标记，暂不展示同类推荐 | 推荐依赖搜索（切片 4 并行开发），合并后补 | 商品“URL 与 SEO” | 记录于此 |
| 99 | 可售口径（web-buyer 组装） | availability：RETIRED → DISCONTINUED；任一 offer 可购买 → IN_STOCK；否则（含全部下架）OUT_OF_STOCK。offer 可购买 = 有效价 > 0 且有货且未禁止加购；只有实物（PHYSICAL）看库存 inStock，库存结果中没有该 offer 按无货（#42），券、凭证、服务不看库存 | 与上架前置条件 OfferShelfPolicy 的实物判定一致；购物车（迭代 2）应复用同一口径 | 商品“URL 与 SEO” | 记录于此 |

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
| previewSourcing 结果缓存 | 随详情页预计送达（迭代 2–3） | 切片 5 的详情页尚未调用 previewSourcing（#97） |
| 运费模板纳入上架前置条件 | 迭代 2（履约运费） | 运费模板归履约模块，尚未实现 |
| price_daily.units_sold、成本改读库存移动加权成本 | 迭代 2（交易） | 依赖订单销量与成本接口 |
| 详情页 E2E 进 CI | 待定（需用户确认） | 商品详情 Playwright 用例需要真实后端，CI 前端作业没有后端时跳过；本地按 frontend/README.md 运行 |
| 从搜索进入详情的 E2E | 切片 4 合并后 | 本切片只做直接访问详情页 |
