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


## 三、切片 4（搜索与 CMS）：实现决定与待确认（未回写主文档）

| # | 事项 | 实现 | 依据 / 理由 | 状态 |
| --- | --- | --- | --- | --- |
| S1 | OpenSearch 访问方式 | search 模块直接以 Spring RestClient + Jackson 3 调 OpenSearch REST，不经 channel 模块，不引入 opensearch-java | 设计写明“索引写入 OpenSearch”，是 search 自有的存储（同 MySQL 之于各模块）；opensearch-java 的 JSON 映射依赖 Jackson 2 或 JSON-B，与仓库的 Jackson 3 冲突，且只用到少量 REST 接口 | 待确认（模块 CLAUDE.md 的“外部调用一律经 channel”是否把 OpenSearch 视为例外） |
| S2 | OpenSearch 不可用时 | 搜索接口返回 SEARCH_UNAVAILABLE（503），首页商品楼层不展示；不做“降级为 MySQL 简单查询” | 基线 §4 的降级需要按类目与标题查商品表，search 不拥有商品表、商品模块也无此查询接口 | 待确认（是否由商品模块补一个简单查询接口） |
| S3 | 首页商品楼层取数 | 按 productIds 或查询条件从搜索索引取卡片（与列表同口径的价格与有货），不调商品批量接口 | 设计写“商品服务批量取数”，商品读接口尚未定稿；索引已含卡片所需字段 | 待确认 |
| S4 | 买家首页楼层视图 | FloorView 按类型给出 banners / categories / items（类型化字段），不是 Map content；BANNER 的 content 存为 {items:[…]} | 前端用生成的类型，不手写解析；JSON 对象便于以后加字段 | 记录于此 |
| S5 | 索引与卡片字段补充 | attrs 增加 attr_name（分面标题）；增加 rating_sort（评价少于 5 条按 0）、title.plain（拼写建议）；ItemCardView 增加 familyId、slug、brandName（拼详情页 URL 与展示） | 设计的 AttrDoc 没有属性名，分面无标题；排序规则“少于 5 条按 0”需要可排序字段 | 记录于此 |
| S6 | 增量同步 | 四类事件都整篇回查重建（含价格、库存），不做局部更新；不做“短时间合并”；写入用 external_gte 版本（回查开始时刻毫秒），旧回查结果不覆盖新写入 | 设计“所有事件归并到重建某个产品的文档”；版本号避免并发乱序 | 记录于此 |
| S7 | 全量重建期间的增量 | 增量写入同时写到全部 item_v* 物理索引（新旧都写），切别名后不丢更新；数量校验：新索引文档数 ≥ 导入数 × 95% 且 ≥ 旧索引 × 50%，否则删新索引、不切换 | 设计只写“校验数量” | 记录于此 |
| S8 | 重建互斥与权限 | 每日 04:20（America/Los_Angeles）worker 定时 + 管理后台 POST /api/admin/v1/search/index/rebuild，两者共用 shedlock 锁 search.rebuild-index（search 自建 provider，web 角色也能拿锁）；后台入口权限用 system:config 并记审计 | 设计未给权限点，“按任务手动执行”在 #16 系统设置 | 待确认（是否新增 search:index 权限点） |
| S9 | 公开导购接口与 CSRF Cookie | /api/buyer/v1/catalog/ 下的 GET 不下发 XSRF-TOKEN Cookie（CsrfFilter） | 首页与类目响应 CDN 缓存 60 秒，缓存的响应不能带 Set-Cookie | 记录于此 |
| S10 | 翻页 | 页码分页，size ≤ 48、页码 × size ≤ 1000；不做 search_after | 折叠（collapse）与 search_after 只能在按折叠字段排序时一起用 | 记录于此 |
| S11 | 分面计数 | 分面在应用全部筛选后计数（同一分面内多选不保留其他选项的计数） | 一期简化 | 记录于此 |
| S13 | 定时任务登记（专题“超时与定时任务”） | search.rebuild-index.daily：cron 0 20 4 * * *（America/Los_Angeles），调度锁 search.rebuild-index.daily（@SchedulerLock，最长 1 小时）+ 重建锁 search.rebuild-index（与后台触发互斥）；JobHeartbeat 只在成功切换别名时更新，因后台重建占锁而跳过或数量校验失败时不更新（连续 3 个周期未成功按基线 P2 告警） | app/CLAUDE.md：新任务须登记到专题 | 待回写专题 |
| S14 | 结构化数据 | 首页输出 WebSite + SearchAction，类目页输出 BreadcrumbList（JSON-LD，站点地址取 buyer-web 的 SITE_URL）；搜索结果页不输出 | 买家端全局规范“首页、类目、商品详情输出结构化数据” | 记录于此 |
| S12 | 首页楼层编辑 | 已发布楼层修改后立即生效（不另存草稿版本）；预览展示给定时刻的草稿与已发布楼层 | 一期简版 CMS | 记录于此 |

本切片按计划未做：联想词与热搜（G4，含 suggest_term 索引；商品索引已写入 completion 字段）、搜索运营（同义词表 search_synonym、搜索词干预、零结果报表；同义词暂为映射内置的静态列表）、查询日志与 search_query_stat、帮助与政策页 cms_page / cms_page_version（迭代 4 法律页面）、sitemap、活动标签 tags（营销模块未上线）、销量与评分写入（订单与评价上线后）、EntityTagChanged（标签框架本迭代不做）、OpenSearch 熔断（基线 §4 “1 分钟失败率 50% 打开”）。
