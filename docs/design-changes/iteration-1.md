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

## 二、本切片按计划留到后续迭代的内容

| 内容 | 计划迭代 | 原因 |
| --- | --- | --- |
| 风控 RiskApi（SEND_OTP 的人机验证挑战、黑名单） | 迭代 2（与下单风控一起） | 本切片用 Redis 冷却与 IP 限流兜底 |
| 改邮箱（新旧邮箱双验证、7 天撤销）、账户注销 | 迭代 4 上线加固 | 账号页的安全类功能集中交付 |
| notification 的 RecipientResolver 实现、事件到模板映射、偏好与退订、站内信 | 迭代 2 起（订单通知） | 本切片只需同步发送 |
| Apple 登录的真实联调 | Apple 开发者账号就绪后 | 代码与模拟测试已完成 |
| EasyPost 真实地址校验 | 测试 key 就绪后 | 适配器与录制响应测试已完成，运行时用桩 |


## 三、切片 3（发品协议 v1）实现取舍（待确认，确认后回写主文档）

| # | 事项 | 实现 | 依据 / 理由 | 回写位置 |
| --- | --- | --- | --- | --- |
| S3-1 | OpenApiKeyApi 包名 | 放在 `com.yuanyuan.user.api`，设计为 `user.api.open` | Spring Modulith 的命名接口 api 不覆盖子包，放子包则 web-open / web-admin 违反边界 | 用户、商家与权限 open-auth |
| S3-2 | authenticate 返回值 | `Optional<ApiKeyPrincipal>`（无效时为空，不区分原因），principal 增加 prefix | 防探测；错误码 OPEN_ 由 web-open 决定；prefix 用于调用日志与限流键 | 同上 |
| S3-3 | open_api_key 增列 | `rotated_from`、`version`；轮换为“签发新 Key + 旧 Key 在重叠期（默认 24 小时）后过期” | API 规范 §9“轮换（新旧 Key 并存一段时间）” | 同上（以迁移脚本为准） |
| S3-4 | 新权限点 | `open:manage`（敏感），预置角色不含，管理员（*）可用 | 设计 open-auth 写明 open:manage | 用户、商家与权限 权限点 |
| S3-5 | 原文存储 | listing_submission 增加 `content MEDIUMTEXT`，`content_key = db:{submissionNo}`；另增 `reviewer_id`；listing_submission_offer 冗余 `seller_id`、`external_ref` | 对象存储（MinIO / S3）尚未接入；sellerSku 归属判定（SKU_CONFLICT）需按商家查 | Agent 发品与发品协议 表结构 |
| S3-6 | DTO 位置与命名 | 设计的 `product.listing.api.*` 改为 `product.api.ListingProtocolApi` 内嵌 record（Issue、SubmissionView…） | 约定“对外 DTO 直接放 product.api”，嵌套避免与商品提交的同名类型冲突 | 同上 服务接口 |
| S3-7 | 补充 Issue 代码 | `SPECIFICATION_CONFLICT`（WARNING）：Specifications 行与头部冲突，以头部为准 | 设计正文要求报 WARNING 但代码表未列 | 同上 Issue 代码表 |
| S3-8 | 无代码对应的规则映射 | 标题超长、卖点条数、Specifications 表格格式 → FIELD_TYPE（定位到章节）；标题全大写单词 → CONTENT_PROHIBITED_WORD（WARNING）；正文外链 → CONTENT_HTML；未知头部字段 → FIELD_TYPE（WARNING）；类目不存在 / 停用、保修条款不可用 → ENUM_NOT_ALLOWED；同一文档内 GTIN 重复 → GTIN_IN_USE、sellerSku 重复 → SKU_CONFLICT | 设计未细化 | 同上 |
| S3-9 | 文档格式细化 | `compliance.hazmat` 可写 `NONE` 或 `{hazmatClass, unNumber}`；`batteries.contained: true` 等同 `packing: IN_EQUIPMENT`；数值可写带单位的字符串（"1.2 lb"、"17.5 in"、"40 hours"）；gtin 必须是加引号的字符串 | 与设计示例兼容并一一映射 Java Compliance | 同上 文档格式 |
| S3-10 | SHIP_RESTRICTION_CONFLICT 判定 | 锂金属电池、或单独销售（STANDALONE）的锂离子电池未声明危险品等级；危险品允许 APO/FPO | 设计示例（内置锂电池 + hazmat NONE）应当通过 | 同上 |
| S3-11 | 无可识别 externalRef / revision 的提交 | 不落记录，返回 422 LISTING_VALIDATION_FAILED（details.issues） | 幂等键缺失无法形成记录 | 同上 提交规则 |
| S3-12 | SUPERSEDED 时机 | 新版本通过同步校验（进入 IN_REVIEW）时才把旧的 IN_REVIEW 置 SUPERSEDED，并撤回其产品提交；新版本校验失败不影响审核中的旧版 | 避免一次错误提交打断审核 | 同上 |
| S3-13 | 同一 revision 不同内容 | 409 LISTING_REVISION_CONFLICT | 幂等只对同内容重试成立 | 同上 |
| S3-14 | 图片 | uploadId 一律 IMAGE_FETCH_FAILED（预签名上传未上线）；URL 抓取在 product 模块 infrastructure 内实现（SSRF 防护），未经 channel 模块 | 对象存储未接入；抓取商家给的任意公网图片不是渠道对接，暂不新建 channel 模块——请确认 | 同上 公网访问与发布 / 安全 |
| S3-15 | 单号 | `LS` + 雪花 id 的 36 进制大写 | 19 位纯数字会被日志掩码误判为卡号 | 同上 |
| S3-16 | 技能包托管 | dev 由 web-open 直接提供 /skills/listing/…、/.well-known/agent-skills.json、/llms.txt；参考文档与常用类目模板运行时生成；zip 固定时间戳，内容不变则 sha256 不变；OpenAPI 地址为 /v3/api-docs/open；listing_skill_release 表与“技能包发布双人复核”未做 | iteration-1 外部依赖表：dev 上由 web-open 提供同一路径 | 同上 |
| S3-17 | 限流位置与默认值 | web-open 用 Redis 固定窗口：每 Key 每分钟 120（新增）、validate 每商家每分钟 60、submit 每商家每日 500 / 每 externalRef 每日 20；sys_config 可调 | API 规范 §9“按 Key 限流”未给数值 | API 与鉴权规范 §9 |
| S3-18 | open 分组 OpenAPI | 提交 frontend/api-client/openapi/open.json，CI 用 oasdiff 比对破坏性变更（不生成前端类型） | API 规范 §6：open 是对外契约 | 工程与交付规范 |

本切片未做（按计划或依赖）：MCP 服务（迭代 5）、uploadImage 预签名上传（对象存储接入后）、ReviewDeadlineJob 审核超时告警（依赖通知）、API Key 90 天未使用提醒（依赖通知）、listing_submission_offer.product_id 在产品审核通过后的回填（由转换端口实现方在 PRODUCT_BOUND 时处理）。
