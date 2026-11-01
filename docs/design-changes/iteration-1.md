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
| 10 | 枚举与值对象的包 | ProductType、OfferStatus、ReturnPolicy、Compliance、VariantAttr 等放 `product.api`（设计写在 domain） | api 的 DTO 引用它们，其他模块只能依赖 api 包 | 商品“领域模型” | 记录于此 |
| 11 | brand_authorization.auth_type | VARCHAR(32)（设计 16） | AUTHORIZED_DEALER 有 17 个字符 | 商品“表结构” | 记录于此 |
| 12 | 表字段补充 | category.version、product.status_reason、offer.content_review_note、brand_authorization.review_note / version；新表 product_request_log（requestId 幂等，与业务同事务） | 条件更新、审核意见展示、幂等落库 | 商品“表结构” | 记录于此 |
| 13 | 接口补充 | CatalogAdminApi 增加查询方法（类目树、属性、品牌、前台类目、款、产品、提交、授权列表）；OfferSellerApi 增加 listWarrantyTerms、submitBrandAuthorization；新增 ProductMediaApi.createImageUpload；SaveProductCommand 增加 bulletPoints、inTheBox、netContent、operatorId；SubmitProductCommand 增加 variantAttrIds；SaveOfferCommand 增加 deliveryModes，去掉 services（迭代 6） | 管理后台页面与 product_version.operator_id 需要；授权清单需要提交入口 | 商品“服务接口” | 记录于此 |
| 14 | ProductMatchView.score | BigDecimal（设计 double） | ArchUnit 禁止 api 中出现 double | 商品“服务接口” | 记录于此 |
| 15 | listIndexableProductIds | 返回 common 的 CursorPage（nextCursor 为 id 字符串） | 复用公共分页类型 | 商品“服务接口” | 记录于此 |
| 16 | 上架前置条件“配置完整”的口径 | 退货政策；实物须产品毛重、配送方合法、商家配送须备货天数；券与凭证须履约配置；运费模板暂不强制；可售只看 StockQueryApi.inStock（不按配送方过滤仓）；能力判定只看 cap_flags 位 2，OfferPublishCheckExt 不做 | 运费模板归履约（未实现）；扩展框架一期不做 | 商品“状态” | 待确认 |
| 17 | 一期限制在保存时拒绝 | 成色非 NEW、销售模式非 IN_STOCK、履约类型非 PHYSICAL / VOUCHER / CREDENTIAL 保存即报 PRODUCT_NOT_SUPPORTED_YET | 早失败，避免存下永远不能上架的 offer | 商品“状态” | 记录于此 |
| 18 | 产品创建即 ACTIVE | 运营建品与审核通过的新产品直接 ACTIVE，只发 ProductChanged(CREATED)，不另发 ACTIVATED | 一期没有产品草稿流程 | 商品“状态” | 待确认 |
| 19 | 多变体提交的 offer 绑定 | 新产品提交审核通过后，关联 offer 绑定到第一个变体 | 表单一次提交一个在售变体；多变体映射由发品协议的 listing_submission_offer 承担（切片 3） | 商品“关键流程” | 待确认 |
| 20 | 字段来源优先级 | 一期按产品整体判定（低优先级来源不能编辑高优先级来源维护的产品），不做字段级 | 一期只有平台与商家两类来源 | 商品“两层模型” | 记录于此 |
| 21 | publish_intent 生命周期 | 适用于任何未上架 offer；上架、手动下架、停产、封禁时清零 | 避免手动下架后被价格 / 库存事件再次自动上架 | 商品“状态” | 记录于此 |
| 23 | 一期不启用的 DTO 字段 | OfferBrief.shopName 为空（商品模块不依赖 merchant，由 web-buyer 组装）；services、tags、extAttrOptions、propagatedAttrs 恒为空；TagValue 用 Map&lt;String,Object&gt;，ExtAttrOption.values 用 List&lt;String&gt;（EnumOption 类型尚不存在）；ProductMatchView 增加 status；offer.shop_id 一期固定 1 | 调用矩阵与“模型扩展与打标”一期不做 | 商品“服务接口” | 记录于此 |
| 24 | 商品操作的审计位置 | web-admin 在同一事务内调用 AuditApi（product 不依赖 user） | 调用矩阵中商品不调用用户模块 | 商品“服务接口” | 记录于此 |
| 25 | 图文净化 | detailHtml 用 jsoup Safelist.relaxed 白名单净化后入库 | 设计要求“已净化的 HTML”；切片 3 起商家与 Agent 内容会进入、切片 5 在买家端渲染 | — | 记录于此 |
| 22 | 商品图片上传 | 后端签发 S3 预签名 PUT（10 分钟），浏览器直传，库里存公开 URL；对象存储客户端在 shop-common（`ObjectStorage`），本地 MinIO 用 alpine/minio 社区构建（官方 minio/minio 镜像已不可拉取），bucket 由后端启动时创建（dev 端口 9100 / 9101，staging 19100 / 19101） | 不经后端转发文件；与发品协议 uploadImage 同一机制 | 工程与交付规范 §4 | 记录于此 |

## 二、本切片按计划留到后续迭代的内容

| 内容 | 计划迭代 | 原因 |
| --- | --- | --- |
| 风控 RiskApi（SEND_OTP 的人机验证挑战、黑名单） | 迭代 2（与下单风控一起） | 本切片用 Redis 冷却与 IP 限流兜底 |
| 改邮箱（新旧邮箱双验证、7 天撤销）、账户注销 | 迭代 4 上线加固 | 账号页的安全类功能集中交付 |
| notification 的 RecipientResolver 实现、事件到模板映射、偏好与退订、站内信 | 迭代 2 起（订单通知） | 本切片只需同步发送 |
| Apple 登录的真实联调 | Apple 开发者账号就绪后 | 代码与模拟测试已完成 |
| EasyPost 真实地址校验 | 测试 key 就绪后 | 适配器与录制响应测试已完成，运行时用桩 |

