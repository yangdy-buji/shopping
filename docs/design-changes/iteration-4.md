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

### 切片 2 支付加固与安全

| # | 事项 | 实现 | 理由 | 回写位置 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 40 | 拒付契约（迭代 3 #34） | shop-events 新增 `DisputeOpened`、`DisputeClosed`（outcome 为字符串 WON / LOST / ACCEPTED）、`EarlyFraudWarningReceived`（比设计多 warningId，用于去重与通知）；`ChannelPaymentEvent` / `ChannelEventView` 追加拒付状态原文、原因、举证截止、预警号、欺诈类型与拒付余额交易（保留旧构造器）；`ChannelPaymentApi` 追加 default `queryDispute` / `submitDisputeEvidence` / `acceptDispute` | 原 StripeJson 把拒付原因塞在 channelFailCode、丢掉状态与余额交易，payment 无法区分问询 / 正式拒付、无法记拒付费 | 支付“领域事件”“Provider SPI”；系统交互 §5 | 待回写 |
| 41 | 发卡行问询（inquiry） | Stripe `warning_needs_response / warning_under_review / warning_closed` 与 `charge_refunded` 视为问询：只记 pay_dispute（inquiry = 1），不扣款、不暂停退款、不发事件；问询转正式拒付时才发 DisputeOpened；DisputeStatus 追加 INQUIRY_CLOSED；Stripe 无“接受”状态，接受后渠道记 lost，本地按复核记录记 ACCEPTED；首次看到即已结案（closed 先于 created 到达）只发 DisputeClosed、不发 DisputeOpened（同事务两个事件在各消费方异步处理、顺序不保证），履约在败诉 / 接受时补上发货拦截，交易的 Opened 遇到已有该拒付台账行时不再写暂停；此时不发运营开立邮件 | 设计只有 OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED，问询不是拒付，按拒付处理会错误拦截发货与冲账 | 支付“拒付”、pay_dispute.status | 待回写 |
| 42 | 拒付后台 | `PaymentAdminApi`（拒付部分）：列表、详情、指派与备注、证据草稿、提交证据、接受拒付拆为“发起 → 另一人复核”两步（设计 `acceptDispute(no, operatorId, reviewerId)` 一次带两人）；审计在 web-admin 与本地操作同一事务，调渠道的操作在渠道调用后记审计（失败也记）——支付的依赖只有 config 与 channel-payment，不能调 AuditApi；权限点 `payment:dispute`、`payment:dispute:accept`（敏感）授给预置财务角色 | 双人复核需要两个会话；不放宽支付模块依赖 | 支付“服务接口”；管理后台 #12；用户与权限“权限点” | 待回写 |
| 43 | 证据与举证提醒 | 证据由运营在后台录入（Stripe 文本证据字段白名单），支付侧只给已知支付事实（卡品牌尾号、付款时间、金额）；每次提交记 `pay_dispute_evidence`（只追加，字段正文不进日志与审计）；**EvidenceAssembler 自动汇总物流轨迹、下单 IP 与设备、3DS 结果与 DisputeEvidenceJob（截止前 3 天生成草稿）未实现**；举证截止提醒由运营邮件 + 后台按截止排序承担 | 汇总需要读履约、交易数据，支付的依赖只有 config 与 channel-payment；需要新增“证据来源”只读接口或事件，请用户确认方案 | 支付“拒付”、定时任务清单 | 待用户确认 |
| 44 | 拒付资金流水 | 余额交易逐笔记 pay_flow：扣款 DISPUTE（channel_ref = 拒付号，-1）、返还 DISPUTE_REVERSAL（+1）、拒付费 FEE（channel_ref = 渠道余额交易号，付出 -1 / 退回 +1，refBizType = DISPUTE）；渠道未给余额交易时按事件类型兜底；早期欺诈预警记 `pay_fraud_warning`（按预警号去重） | (provider, channel_ref, type) 唯一：拒付费与胜诉退回的应诉费都是 FEE，不能都用拒付号；欺诈预警需要去重表 | 支付 pay_flow 注释；资金与结算 §5 | 待回写 |
| 45 | 履约拦截 | delivery_order 追加 `dispute_hold`（拒付号），所有打单与出库入口（自动 / 人工打单、扫码出库、商家发货）与 aftersale_hold / risk_hold 同组校验；发货中心“拒付暂停”队列；履约额外订阅 DisputeClosed：**胜诉解除并恢复自动打单，败诉 / 接受保持暂停并告警转人工** | 设计只写“订阅 DisputeOpened 拦截”，未定义结案后发货单如何处理；败诉后继续发货等于钱货两失。另：未出库子单败诉时账本记 DISPUTE_LOSS，但该子单的 DEFERRED_REVENUE 仍挂账（货未发、不转收入），需与发货单处置（取消并冲合同负债，或联系买家后补发）一并确定 | 履约“订阅”与 delivery_order；资金与结算 §5 | 待用户确认（败诉后的发货单处置与合同负债） |
| 46 | 交易拒付暂停 | 新表 `trade_order_dispute`（子单 × 拒付号）记 OPEN / 结果与拆分金额；订单可执行操作与售后订单视图的 disputeHold 取自它；auto_complete_hold(DISPUTE) 照设计写入 | auto_complete_hold 只对 WAIT_SHIP / SHIPPED 写入，已完成子单也会被拒付；可执行操作需要“拒付中”事实 | 交易“订单状态机”、表结构 | 待回写 |
| 47 | 拒付败诉的税与冲正同口径 | pricing-core `DisputeSplit`：拒付金额按子单实付最大余数分摊，再按“实付 − 税 / 税（含州规定费用）”拆出税额；交易据此按行 TaxProvider.reverse（幂等键 = 拒付号-序号：tax_reversal.refund_no 唯一，一个拒付多张子单逐张提交），结算据自己付款凭证的实付与税（收入确认台账追加 parent_order_no、paid_booked、tax_booked）记 DISPUTE_LOSS + SALES_TAX_PAYABLE / DISPUTE_HOLD；结算不新增交易事件、不调交易 | 设计要求交易“按子单实付比例回写”、结算“按子单冲正”，但事件目录没有回写事件；两边各算一次必须逐分一致；迁移前付款的子单台账无父单号，败诉时税额记 0 并告警由财务调整（上线前无生产数据） | 交易“TaxProvider SPI”；资金与结算 §5 / §6 | 待回写 |
| 48 | 拒付通知 | DisputeOpened → 运营邮件 DISPUTE_OPENED（含举证截止），另加 EarlyFraudWarningReceived → EARLY_FRAUD_WARNING；收件人为配置 `shop.notification.ops-email`（为空不发）；运营待办由后台拒付列表承担 | 设计“运营待办与邮件”未定义运营收件人与待办表 | 通知与统计 §2 | 待回写 |
| 49 | 早期欺诈预警 | 交易系统取消 `requestSystemCancel`（不经买家 / 运营的可执行操作判定）：未出库 → OrderCancelRequested(EARLY_FRAUD_WARNING)；已出库 / 已发货，**或该子单已有进行中的拒付或售后** → 订单日志 EFW_MANUAL_REVIEW 并告警转人工 | 拒付中钱已被扣回，再退款会重复退钱（售后本身也拒绝在拒付中建单）；Stripe 对已拒付的扣款也不允许退款 | 交易“消费事件”；系统交互 §5 | 待回写 |
| 50 | 售后拒付暂停 | DisputeOpened：同一支付单下未终结的售后单 dispute_hold = 1；DisputeClosed：解除，因 PAY_REFUND_ON_HOLD 未发出的退款重新发起（败诉后可退余额已扣减，超额由支付拒绝并置退款失败转客服）；拒付中不允许新建售后（迭代 3 既有判定） | 设计“拒付关闭后恢复”未说明暂停期间被拒的退款如何继续 | 售后“订阅的事件” | 待回写 |
| 51 | 用户风控打标 | 系统交互 §5 列出 user 订阅 EarlyFraudWarningReceived / DisputeOpened 做风控打标，本切片未实现 | 迭代 4 计划未列；风控规则（拉黑卡指纹 / 设备）需用户确认口径 | 系统交互 §5 | 待用户确认 |
| 52 | 安全扫描进 CI | 原 backend 作业内的 trivy fs 移到独立作业 `dependency-scan`（每次运行，增加 Dockerfile 配置扫描）；新增 `image-scan`（按改动构建三个镜像扫描，push 到 main 全扫）；`.trivyignore` 每条须写理由与复核日期 | 计划“依赖与镜像漏洞扫描” | 非功能与安全基线 §10；工程与交付规范 CI 门禁 | 待回写 |
| 53 | 渗透自查修复 | admin-web 以非 root 运行、监听 8080（网关同步）；admin-web 安全头每个 location 下发；后端接口统一安全头过滤器；售后凭证文件键校验；买家站 Permissions-Policy；网关隐藏版本号；镜像去 npm 与系统包升级。明细与未修项见 `docs/security/iteration-4-selfcheck.md` | 自查发现 | 非功能与安全基线 §10；买家端前端架构 §5 | 待回写 |
| 54 | 来源 IP 信任（未修） | `forward-headers-strategy: framework` 信任任意 X-Forwarded-For 最左值，按 IP 的限流与 IP 黑名单可被绕过 | 修复会改变 dev / staging 重定向 Host 推导，需环境验证（自查 U-02） | API 与鉴权规范 §7 / §8；非功能与安全基线 §10 | 待用户确认 |
| 55 | 售后凭证公开读（未修） | 凭证在公开读桶，按 publicUrl 展示 | 改私有桶 + 预签名 GET 属存储设计变更（自查 U-04） | 售后“凭证”；隐私与合规 | 待用户确认 |
