# 迭代 4：设计变更与待确认事项

主文档在 Claude Docs，`docs/design/` 是快照。决定回写主文档后在此标注。

## 一、已确认的决定

| # | 事项 | 决定 | 依据 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | 生产环境 | 先写与环境无关的方案：runbook、监控告警、回滚演练、数据初始化在 staging 做实，生产目标定下后只补部署层 | 用户确认（2026-11-02） | 一期实施计划 迭代 4；工程与交付规范 | 待回写 |
| 2 | 告警渠道 | 先接通用 webhook，规则、值班与预案先做；用户提供 Slack / 邮件后验证可达 | 用户确认（2026-11-02） | 非功能与安全基线 | 待回写 |
| 3 | 法律与政策页面 | 按设计起草并标“待律师审阅”，功能开关隐藏、不链接；律师审完替换后开启 | 用户确认（2026-11-02） | 买家端；隐私与合规 | 待回写 |
| 4 | 报表取数 | report 模块开跨模块只读例外（只读查询、白名单表、表归属校验登记例外）；钱货巡检迁 report 并补组合 2、7、8、10 | 用户确认（2026-11-02）；迭代 3 #106 | 总纲 §3 / §11；通知与统计；专题 10 §7 | 待回写 |
| 5 | CMP 与 GA4 | 厂商中立的同意层与 dataLayer，GA4 衡量 ID 为配置默认关闭，遵守 GPC、同意前不加载统计脚本、埋点无个人信息 | 协调人按默认（用户未指定厂商；外部依赖表“GA4 与 CMP 选型”12/11） | 买家端前端架构；隐私与合规 | 待回写 |
| 6 | 压测范围 | 本机做场景脚本、隔离临时环境找瓶颈并修复、防超卖；“压测达标”待类生产环境 | 协调人按默认（本机 12GB 与 dev / staging 共用） | 非功能与安全基线 §压测 | 待回写 |

## 二、实现中的细化与偏差

编号段：前置 #10–#19；切片 1 报表与对账 #20–#39；切片 2 支付加固与安全 #40–#59；切片 3 运维与上线 #60–#79；切片 4 前端合规与质量 #80–#99；切片 5 验收 #100–#119。

### 前置

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 10 | MigrateProfileTest 排除并行替身 | `@TypeExcludeFilters` 排除类名 PendingI*Stubs* 的测试替身 | 迭代 3 PR #43 合并后 main 起不来而 CI 通过：替身被所有 @SpringBootTest 扫描，补上了生产缺失的 Bean | 工程与交付规范 | 待回写 |
| 11 | worker 内存上限 | WORKER_MEM_LIMIT 1024m → 1152m（dev / staging） | 迭代 3 后 worker 常驻约 825 MiB / 1 GiB，压测与新任务会逼近上限 | — | 已决定 |

### 切片 4 前端合规与质量（#80–#99）

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 80 | 法律页面开关与运行时设置 | 功能开关 `site.legal-pages`（迁移 V202612214001，默认关闭）；公开接口 `GET /api/buyer/v1/site/settings` 返回 `{legalPages, ga4MeasurementId}`（public 60 秒，`/api/buyer/v1/site/` 与 catalog 一样不下发 XSRF Cookie，CsrfFilter 追加前缀）；buyer-web 服务端读取（缓存 60 秒）。页面 `/policies/privacy`、`/policies/terms`、`/policies/returns`、`/policies/shipping`、`/policies/notice-at-collection`、`/policies/accessibility`、`/privacy-choices`、`/contact`：开关关闭时 404、页脚不链接；草稿期间（`lib/legal.ts` `LEGAL_DRAFT = true`）页面与代码注释都标 “Draft — pending legal review”、一律 noindex，不确定措辞标 [LEGAL REVIEW]；律师审完替换正文 → `LEGAL_DRAFT = false` → 运营开开关 | 用户决定 #3；同一镜像跑多个环境，开关不能在前端构建时固化 | 买家端（页脚、帮助与客服 #20）；买家端前端架构 §2 | 待回写 |
| 81 | 同意层与 GPC 口径 | 自建同意层：必要（常开）/ 分析 / 广告；首访横幅（Accept all / Reject non-essential / Manage preferences）+ 偏好中心（模态框、焦点陷阱、Esc）；一方 Cookie `yy_consent`（访客随机 id、两个布尔值、文案版本 `cookie-v1`、决定时间；SameSite=Lax、HTTPS 下 Secure、12 个月，版本变化重新询问）；页脚 “Cookie settings” 始终显示（撤回随时可用），“Your Privacy Choices” 链接与图标只在开关打开后显示。GPC：`navigator.globalPrivacyControl` 为真时广告恒关且不可勾选并显示“已识别”；后端 `/privacy/consents` 见 `Sec-GPC: 1` 强制 ADVERTISING 与 SALE_SHARING = DENIED（来源 GPC）。检测到 GPC 时同意层每个浏览器会话回写一次（`syncGpc`：只带广告 = false、不带分析，后端只写 ADVERTISING / SALE_SHARING，已登录同时写账号；还没有同意 Cookie 时访客 id 暂存 sessionStorage，买家随后保存选择沿用同一 id）。分析类在 GPC 下仍须主动同意（不视为“出售 / 共享”） | 用户决定 #5；设计“识别 GPC 并显示退出请求已生效”；GA4 已关闭 signals 与广告个性化，只做分析 | 隐私与合规“前端与第三方”；买家端前端架构 §8 | 待回写；请用户 / 律师复核：GA4 分析是否属于各州法下的 sharing |
| 82 | GA4 埋点触发点 | dataLayer + gtag（只在同意分析 + 衡量 ID 已配置 + 非 `/checkout`、`/pay` 时加载；Consent Mode v2 默认全拒）；GA4 衡量 ID 放 sys_config `web.ga4.measurement-id`（默认空 = 关闭）。七个事件见 docs/analytics/events.md：begin_checkout 改在购物车“去结算”成功时记（结算页是支付路由，不加载分析脚本）；add_payment_info、purchase 在支付路由上入 sessionStorage 队列，离开后补发；purchase 按子单（transaction_id = 子单号，与 refund 对齐）；refund 在买家打开已退款的售后详情时记（按售后单号去重）；gtag 已加载后客户端导航进支付路由时整页重新加载 | 设计 §8 写 purchase / refund“由后端经 Measurement Protocol 上报”，需要 GA4 API secret（外部条件：GA4 账号）；PCI SAQ A 要求支付页不加载分析脚本 | 买家端前端架构 §8；docs/security/payment-page-scripts.md | 待回写；服务端 MP 待 GA4 账号到位（外部条件） |
| 83 | 政策正文与实现同源 | 页面引用的数字集中在 `lib/legal.ts` `POLICY_FACTS`（退货 30 天、质量问题 90 天、11–12 月下单延至 1 月 31 日、寄回 30 天、到仓 1–3 个工作日、冷静期 30 分钟、无承诺 30 天发货、隐私答复 45 天、改地址 2 次），注释写明对应的 sys_config / 超时配置键；运费、面单费、首扫即退金额阈值不写死（“以结算页 / 申请页为准”“符合条件的退货在首扫后退款”）；不配送区域按自营默认运费模板（AA / AE / AP、GU、VI 不配送，AK / HI / PR 单独费率，加急只配送本土） | 设计“承诺发货时效与履约配置同源”；首扫即退阈值属于风控参数 | 隐私与合规“政策页面与告知” | 待回写；运营改配置时须同步改页面（律师定稿前再核对一次） |
| 84 | 隐私权利请求最小实现 | user 隐私子包：`PrivacyRequestApi.submit / listMine`、表 privacy_request（迁移 V202612214002）。相对设计：增加 `request_id`（幂等键）与 `subject_visitor_id`（游客退出请求），`subject_email_hash` 可空，channel 增加 WEB，verification_status 增加 NOT_REQUIRED。访问 / 导出 / 更正 / 删除须登录：按设计“登录态提交的自动验证”记 VERIFIED、状态 IN_PROGRESS（未额外要求 PRIVACY_VERIFY 验证码；登录本身是邮箱验证码或 Google / Apple OIDC）；OPT_OUT_SALE 游客可提交，立即写 consent 并 COMPLETED；登录买家发受理回执（模板 PRIVACY_REQUEST_RECEIVED，迁移 V202612214003，sendNow，失败不影响受理），游客不发邮件（不按未验证地址发信）。web-buyer `/api/buyer/v1/privacy/requests`（POST 幂等 requestId、GET 我的请求） | 任务允许“最小接口（user 模块记录请求并邮件确认）”；派发需要 data_inventory 与各模块处理器，超出切片范围 | 用户、商家与权限“隐私请求”；隐私与合规“权利请求编排” | 待回写；**待办**：privacy_task / data_inventory / PrivacyRequestCreated 派发与回执、管理后台处理页（权限 privacy:handle）、延期与完成通知——当前请求由运营在 45 天内人工处理，需排期 |
| 85 | ConsentApi 范围 | 实现 `record`（状态与文案版本都不变时不追加，天然幂等；设计的 requestId 不落库）、`current`、`mergeVisitor`（逐用途取更严格）。mergeVisitor 在登录买家保存同意时调用，未接入登录流程本身；`canSendMarketing` 与 ConsentChanged 事件随营销同意（通知模块副本）一起做。已知：隐私选择页退出（文案版本 privacy-choices-v1）与 Cookie 偏好（cookie-v1）交替保存时，每次都会追加一条证据（版本变化即视为变化），不影响正确性 | 本切片只涉及 Cookie 同意；营销邮件 / 短信同意不在范围 | 用户、商家与权限“同意管理” | 待回写 |
| 86 | 联系我们 / 无障碍反馈表单 | 登录买家链接到站内咨询（`/account/cases/new`，BuyerCaseApi 建工单）；游客只给邮箱（[LEGAL REVIEW] 占位） | 现有建单接口须登录；游客建单需要防滥用（验证码 / 风控）另做 | 隐私与合规“联系我们”“无障碍声明” | 待回写；游客表单待排期 |
| 87 | 法律页面渲染方式 | `dynamic = "force-dynamic"`（运行时设置缓存 60 秒） | 设计矩阵“法律页面静态生成、CDN 长缓存”；但开关在运行时判定，构建期没有后端会把 404 固化进静态产物。律师定稿、开关常开后可改回静态生成 | 买家端前端架构 §2 | 待回写 |
| 88 | 根布局读取运行时设置 | 页脚与 GA4 衡量 ID 由根布局读取（fetch revalidate 60）；首页、类目总览等 ISR 页面在开关变化后最多一个 ISR 周期（60 秒 + 一次请求）才更新 | 不为读设置让可缓存页面变成动态渲染 | — | 已决定 |
| 89 | Lighthouse / axe 阈值策略 | axe（Playwright + @axe-core/playwright，wcag2a / 2aa / 21a / 21aa）：serious / critical 一律 error；moderate / minor 记为测试注解（warn）。Lighthouse CI（@lhci/cli 0.15.1，`lighthouserc.json`，移动端默认模拟，每页 3 次取中位数，7 个页面）：无障碍分 ≥ 0.95 与 color-contrast、image-alt、label、button-name、link-name、document-title、html-has-lang 为 error；性能分 ≥ 0.85、LCP ≤ 2.5 s、CLS ≤ 0.1、TBT ≤ 200 ms 先为 warn。转 error 的条件：main 上连续 10 次（约两周）CI 中位数都达标后，把对应断言改为 error（GitHub 托管 runner 的性能波动 ±10 分，过早阻断会误伤）；报告只存 CI 制品，不上传第三方临时存储 | 买家端前端架构 §6（严重问题阻断）、§9（性能预算回退阻断） | 买家端前端架构 §6、§9 | 待回写；转 error 的时间点待协调人确认 |
| 90 | 冒烟用后端桩 | `e2e/support/mock-api.mjs`（Node 标准库）：站点设置（开关开、测试衡量 ID）、类目、列表、一个商品详情与图片，其余 404；Playwright（PR 冒烟）与 Lighthouse CI 都用它，buyer-web 服务端经 API_INTERNAL_URL 指向 | PR 门禁不起整套后端也能真跑同意层、GA4 门控、法律页面与 7 个页面的 axe / Lighthouse | — | 已决定 |
| 91 | 全量 E2E 回归 | 新工作流 `.github/workflows/e2e-nightly.yml`：GitHub 托管 ubuntu runner 上 compose 全套（项目名 shop-e2e，随机生成密钥与初始管理员密码，stripe-mock / easypost-mock / Mailpit），对经网关的买家站跑 buyer-web 全部 E2E（desktop + mobile），每天 09:00 UTC 与手动触发；不用自托管 runner、不碰本机 dev / staging。admin-web 目前没有 E2E 用例（只有 vitest 组件测试） | 全量回归约 25–40 分钟（主要是镜像构建），不适合每个 PR | 一期实施计划 §8 | 待回写；首跑结果待 CI（本机不能 compose up） |
| 92 | 无障碍与 CWV 修复 | ① 页脚加入后，动态页流式输出时骨架屏太矮、客户端页面内容长高或跳转，页脚先进入视口再被推下（类目 / 搜索 / 详情 CLS 0.227，订单 → 登录 0.244）→ 路由级 loading 与 main 都至少一屏高（页脚始终在首屏之下）；② 详情页首图 Next 16 起 `priority` 已弃用、未输出 fetchpriority → 改 `preload` + `fetchPriority="high"` + `loading="eager"`；③ 商品卡片图片加宽高与 fetchpriority / decoding；④ 结算页无会话时缺少 h1（axe page-has-heading-one）→ 补标题 | Lighthouse / axe 实测 | — | 已修复 |
| 93 | Your Privacy Choices 图标 | 页脚用简化的切换图标（内联 SVG，aria-hidden，文字链接承载含义） | 加州 CPPA 官方图标需按其规范使用 | 隐私与合规 | 请律师复核是否改用官方图标文件 |
| 94 | 公开隐私接口限频 | 未做：`POST /privacy/consents` 与 `/privacy/requests` 游客可调用（有 CSRF 双提交，无频率限制），每次退出请求新建一行 privacy_request | 本切片按最小接口实现 | — | **待办**：接 RiskGate / Redis 固定窗口限频（按 IP + 访客 id），与切片 2 渗透自查结论一起处理 |
| 95 | axe 覆盖真实页面 | 冒烟模式下浏览器侧 /api/buyer/* 打到 buyer-web 自身（404），购物车、结算、订单只渲染空壳或登录跳转；a11y.spec 另用 page.route 返回已登录的固定数据（trade.fixture，与组件单测同一份），检查有商品的购物车、有会话的结算、订单列表与订单详情。由此发现并修复两处 serious：购物车 / 结算提示消息 `li` 上加 role 破坏了列表语义（axe list）→ 播报角色移到内层 span；订单详情价格明细 dl 中有 p（axe definition-list）→ 付款方式改为 dt / dd。Lighthouse 无法路由拦截，购物车、结算、订单三页的 Lighthouse 只覆盖空壳 / 错误态 / 登录跳转，真实内容的性能数据待对真实环境补测 | 任务要求检查购物车、结算、订单页 | — | 已修复；Lighthouse 真实内容待补（nightly 或 staging） |
