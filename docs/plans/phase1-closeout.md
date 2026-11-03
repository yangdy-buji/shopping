# 一期迭代 1–4 未完成项盘点（2026-11-03，只读盘点）

## 0. 盘点范围与口径

- 来源：`docs/design/01-总纲/02-一期实施计划.md`（§3 各迭代、§4 范围总表、§7 削减线、“迭代 3 实现细化”的“实现中推后（待排期）”、“迭代 4 进展”的“推后与待办”）；`docs/design-changes/iteration-1.md` 至 `iteration-4.md`；`docs/plans/iteration-4.md`；以及代码（`*/src/main`、`frontend/*/src`、`db/migration`）。
- **算在迭代 1–4 范围内的**：计划 §3 / §4 中归迭代 1–4 的内容；设计变更里写明“迭代 2/3/4”“随迭代 N（N ≤ 4）”“上线加固”（即迭代 4）的推后项；计划“迭代 3 实现中推后（待排期）”与“迭代 4 推后与待办”两处清单中列出的全部条目。
- **D（不算在内）**：归迭代 5、6 或二期的；已记录削减的削减线项。
- **C**：只写了“后续 / 待排期”、没有指定迭代，且不在上面两处计划清单中的；或者需要用户拍板的。每项都给出推荐做法（按主流电商做法），用户可以一次性批准。
- 代码扫描结论：
  - `src/main` 里没有 `PendingI*` 替身 Bean。
  - 后端 main 代码与前端 src 里没有 TODO / FIXME。
  - api 接口中抛 `UnsupportedOperationException` 的 default 方法都已有实现类覆盖（OpsOrderApi、BuyerOrderApi 改地址、PromotionAdminApi 列表、checkGiftReturn / onRefund、revenueRecognition、retryRefund、TaxProvider.adjust、fetchLabel、拒付三件套）。
  - 仍然对外返回“不支持”的只有：`CHECKOUT_ACTION_UNSUPPORTED`（reorder、服务、赠品选择）和 `TRADE_CART_ACTION_UNSUPPORTED`（服务）。
- 建表核对只以 `db/migration` 为准，共 175 张表。尚未建的有：`inbox_message`、`notification_preference`、`privacy_task`、`data_inventory`、`legal_hold`、`order_receipt`、`order_remark`、`order_export_task`、`reconcile_diff`、`saved_payment_method`、`search_synonym`、`search_query_stat`、`hot_search_term`、`cms_page`、`listing_skill_release`、`favorite`、`browse_history`、`stock_alert`、`complaint`、`report_notice` 等。

---

## A. 现在就能在内部做（不需要外部账号、密钥或人员）

| # | 编号 / 出处 | 模块 | 要做什么（规格出处） | 规模 | 依赖 |
| --- | --- | --- | --- | --- | --- |
| A1 | iter-4 #84（计划“推后与待办”） | user（隐私子包）、notification、cs、web-admin、admin-web | **隐私请求派发与处理**。<br>• 建 `data_inventory`（个人数据清单）、`privacy_task` 与 `legal_hold`，发布 `PrivacyRequestCreated`。<br>• 处理器只在账号级个人信息所在的模块实现：user、notification、cs，负责访问 / 导出汇总、删除 / 去标识、更正。<br>• 订单、发货、售后、支付记录在 `data_inventory` 中登记为按法律或税务豁免保留（legal_hold），一期不在 trade、fulfillment、aftersale、payment 写处理器，这也是主流电商的做法。这样可以避免和切片 B、C 冲突。<br>• 管理后台“隐私与同意”页（权限 `privacy:handle`）：请求工单、身份验证状态、各域执行进度、到期提醒、同意记录查询。<br>• 45 天到期前提醒；延期通知与完成通知邮件。<br>• 保留期限与到期删除任务（#144 里写着“#84 待办”）。<br>规格：专题“隐私与合规（美国）”§系统落地“权利请求编排”“留存期限”；用户“隐私请求”；管理后台 #14。 | L | A2 的注销复用这里的删除执行器；事件类放 shop-events |
| A2 | iter-1“留到后续”表：改邮箱、账户注销 → 迭代 4 上线加固 | user、notification（sendNow 模板）、web-buyer、buyer-web | **改邮箱**：先验证原邮箱，再验证新邮箱；完成后给原邮箱发变更通知，7 天内可一键撤销；轮换会话；新旧邮箱各发一封安全提醒。<br>**账户注销**：账号页入口，走 A1 的 DELETE 执行器，有未完结订单或售后时阻止。<br>规格：用户“账号安全与找回”（01-用户、商家与权限 第 54 行）；API 与鉴权规范 §会话（敏感操作要求 15 分钟内登录过）；买家端 #19。代码中未找到任何实现。 | M | A1（注销） |
| A3 | iter-4 #223（计划“推后与待办”） | notification、web-buyer、buyer-web | **站内信**。<br>• 建 `inbox_message` 表并登记表归属。<br>• 实现 `channels() = {INBOX}` 的投递器，预置 INBOX 模板与事件映射（订单、物流、售后、券到期）。<br>• 买家接口：列表、未读数、标记已读、全部已读。<br>• buyer-web“消息中心”（买家端 #23）与顶栏未读角标。<br>规格：通知与统计 §3、§5（inbox_message DDL）、§6；notification 模块的 CLAUDE.md 已写好步骤。 | M | 无（偏好过滤见 C 段） |
| A4 | iter-4 #94（计划“推后与待办”） | web-buyer、user（RiskApi 场景） | **公开隐私接口限频**：`POST /privacy/consents` 与 `/privacy/requests` 按 IP + 访客 id 用 Redis 固定窗口限频（沿用 RiskGate / 429 + Retry-After 口径）；同一访客重复提交退出请求时合并，不再每次新建一行。规格：iter-4 #94；非功能与安全基线（限流）。 | S | 无 |
| A5 | iter-4 #86（计划“推后与待办”） | cs、web-buyer、buyer-web | **游客联系表单**（联系我们 / 无障碍反馈）：游客填邮箱、主题、正文，建成 GUEST 工单；用 A4 同一套限频，再加 A6 的人机验证；只发一封不含正文的受理回执。规格：隐私与合规“联系我们”“无障碍声明”；客服 §3.1。 | S | A4、A6 |
| A6 | iter-2 #72、iter-2 §三“风控”行（上线加固） | user（RiskService.verifyChallenge）、web-buyer、trade、buyer-web | **人机验证适配器**：接 Cloudflare Turnstile（域名已在 Cloudflare），参照 GA4 的做法，站点 key 为配置项、默认关闭。<br>• 实现 `verifyChallenge` 并回写 `challenge_passed`。<br>• 结算页、登录发码、领券、优惠码等返回 CHALLENGE 时渲染挑战组件。<br>• 令牌由 web-buyer，或由 trade 经 `RiskApi.verifyChallenge` 校验。**payment 不能调用 user**（iter-2 #65：payment 只依赖 config、channel-payment），只信任已经校验过的 riskTicket 或标记，不在 payment 内校验 captchaToken。<br>• 开发与测试用 Turnstile 官方测试 key；生产 key 见 B 段。<br>目前 `verifyChallenge` 恒返回 false。规格：用户“风控”；专题“防恶意占库存与限购”§4、§5；支付“防恶意占库存与盗卡测试”。 | M | 无 |
| A7 | iter-2 #74、iter-3 #85（上线加固） | user（风控） | **风控补齐上线加固信号**：<br>• 订阅 OrderClosed / PayFailed 做计频。<br>• 一次性邮箱域名库：内置列表，可用 sys_config 追加。<br>• 账号注册时长信号。<br>• 退款滥用按合并身份统计（地址、支付方式指纹、设备），不再只按账号；目前只有拒付标记（#133）已做。<br>规格：用户“风控”；售后“退款滥用”；管理后台 #13。 | M | 无 |
| A8 | iter-3 #132（计划“待排期”清单） | user（api 加按邮箱哈希查账号的只读接口）、cs | 外部客服工具 webhook 只带邮箱哈希时，按哈希识别买家，不再一律建成 GUEST 工单，并写入 `cs_contact`。规格：客服 §3.1；用户“服务接口”。 | S | 无（在线对话挂件 #127 属 B） |
| A9 | iter-4 #286 / #256①、iter-2 #83、iter-1 #97 | web-buyer、buyer-web、trade（PriceCalcService）、promotion（Nudge 契约） | **详情页预估到手价**：<br>• web-buyer 详情接口接入 `PriceCalcApi.display`；buyer-web 展示“到手价 $X / 领券后约 $X”，标注“以结算页为准”。<br>• 进程内按 offerId 做 60 秒匿名缓存，收到 PriceChanged / PromotionChanged 时失效。<br>**购物车凑单提示**：营销 `Nudge` 契约改为 sellerId + 文案 key + 参数（同时去掉英文字面量）；交易填充 `CartPriceView.hints` 与 `CartShopGroup.promotionHints`；buyer-web 展示。<br>规格：价格与金额一致性 §3、§6.2；买家端 #4、#5；组件化协议 §6。 | M | 改 promotion api（追加字段，旧构造器保留） |
| A10 | iter-1 #97、iter-1“留到后续”表（previewSourcing 缓存随预计送达，迭代 2–3） | web-buyer、buyer-web、inventory（previewSourcing）、fulfillment（时效） | **详情页按邮编显示预计送达**：选仓预演加承运商时效，不锁库存；商家配送按备货天数计算；所选地址不可配送时直接提示。规格：买家端 #4 与“首次购买”旅程第 2 步；库存与仓储“选仓预演”。 | M | 无 |
| A11 | iter-1 #97（限购提示） | web-buyer、buyer-web、trade（PurchaseLimitApi 只读） | 详情页显示“每人限购 N 件”，数量上限随之变化。规格：买家端 #4；专题“防恶意占库存与限购”。 | S | 无 |
| A12 | iter-2 #97 与 §三（rebuy、收据 → 迭代 3） | trade、web-buyer、buyer-web | **再次购买**：REORDER 入口改为把可售行加入购物车或立即结算，替换掉现在的 `CHECKOUT_ACTION_UNSUPPORTED(reorder)`。<br>**下载收据**：建 `order_receipt`（或按订单快照即时生成 PDF / HTML），落实 `OrderActionCodes.DOWNLOAD_RECEIPT` 与 `hasReceipt`。<br>规格：交易“服务接口”BuyerOrderApi.rebuy / receipt；买家端 #11。 | M | 无 |
| A13 | iter-2 §三（SellerOrderApi 备注与导出 → 迭代 3） | trade、web-admin、admin-web | 订单备注（`order_remark`）与订单导出（管理后台 #10 的“导出”；一期可以同步出 CSV，与 iter-4 #21 报表同一口径，不必建 `order_export_task`）。规格：交易“表结构”“服务接口”；管理后台 #10。 | M | 无 |
| A14 | iter-2 #86（请用户复核） | trade（OrderPlacementService） | **提交时只换仓、金额不变的直接落单**（设计原文“仓库变化但金额不变直接落单”）。现在一律回滚并返回 TRADE_PRICE_CHANGED，要求买家重新确认。做法：sourceAndLock 之后按实际仓重拆子单再落单，只有金额或分组的运费、税变化时才要求重新确认。亚马逊等也不会因为换仓让买家重新确认。规格：交易“订单资源 SPI”“提交时重拆”。 | M | 与 A9、A12 同在 trade，放同一切片 |
| A15 | iter-1“留到后续”表（运费模板纳入上架前置 → 迭代 2） | product（上架校验）、fulfillment api 只读 | 上架前置条件“配置完整”增加：实物商品须有可用运费模板（或默认模板兜底）。iter-1 #16 当时写“运费模板暂不强制”，现在运费模板已有，但代码里没有找到这项校验，**需要先核实**。规格：商品“状态”。 | S | 无 |
| A16 | iter-1“留到后续”表（price_daily.units_sold、成本改读库存 → 迭代 2） | product（PriceSnapshotService）、trade 事件 | `price_daily.units_sold` 仍然恒为 0（PriceSnapshotService 第 132 行）。改为订阅 OrderPaid / 退款事件累加当日销量（划线价证据“近 90 天实际成交价”依赖它）；成本改读库存移动加权成本。规格：价格模型“划线价证据”；管理后台 #21。 | S | 无 |
| A17 | iter-3 #86“线下退款登记仍随支付后续”、iter-2 §三“退款人工重试与线下退款” | payment、web-admin、admin-web | **线下退款登记**（支票、银行转账）：发起后由另一人复核（复核人不能是发起人），退款单置 `OFFLINE_DONE`（枚举已有），记 REFUND 流水与账本。同时补“支付与退款”页：支付流水、退款单与每次渠道尝试的查询，退款失败重试入口。规格：支付“安全与对账”§资金操作复核；管理后台 #12。 | M | 无 |
| A18 | iter-2 #67、#141（手续费与日对账 → 迭代 3） | channel-payment（fetchSettlement）、payment、settlement | **渠道日对账与收款手续费**：<br>• 实现 Stripe `fetchSettlement`（Balance Transactions，目前没有实现类）。<br>• 收款的 FEE 逐笔写入 pay_flow 并记账（目前只有拒付费）。<br>• 建 `reconcile_diff`，按 (provider, channel_ref, type) 逐笔比对；跨日先置 PENDING_NEXT_DAY；差异进待办。<br>代码基于 stripe-mock 和录制的样例响应开发；真实数据复演属 B。规格：支付“安全与对账”§日对账、§手续费；资金与结算 §5 FEE 分录。 | L | 对账差异的手工处置也要双人复核，与 A17 共用复核机制 |
| A19 | iter-3 #110“已知缺口” | shop-events（aftersale.RefundSplitBrief）、aftersale、settlement | **赔付券退款拆分记账错误**：RefundSplitBrief 没有带券用途，用赔付券（purpose = COMPENSATION）付的部分退款时，被当成营销券冲减了收入，应改冲 COMPENSATION_COUPON_LIABILITY。做法：事件追加 purpose 字段（只追加，保留旧构造器），结算按用途分录。规格：资金与结算 §5。 | S | 改 shop-events |
| A20 | iter-3 #56（物流与发货设置页随后补）、计划“待排期”清单 | admin-web | **“物流与发货设置”页**：后端 `/api/admin/v1/fulfillment/settings*` 已有，现有 `fulfillment/shipping` 路由是发货中心。页面内容：发货规则 shipping_rule、箱规、自动打单开关与冷静期、发货地址与退货地址、截单时间。规格：管理后台 #8。 | S | 无 |
| A21 | iter-3 #93（RTS 免费重发推后，计划“待排期”清单） | aftersale、fulfillment | 退回发件人（RTS）且原因是地址问题时，7 天内允许买家改地址后免费重发，不只是退款。规格：售后“系统发起的售后”。 | M | 无 |
| A22 | iter-3 #59（计划“待排期”清单中的内部部分） | fulfillment | 订阅 AllocationReallocated，库存改派后更新未出库发货单的仓；承运商理赔截止提醒任务 ClaimDeadlineJob（`claim_deadline_at` 已有）。InterceptTimeoutJob、FulfillmentRetryJob 按 #59 的说明一期自营仓同步完成，建议关闭。规格：履约“改派”“丢件与理赔”；超时与定时任务。 | S | 无 |
| A23 | iter-3 #71（计划“待排期”清单） | promotion、web-admin、admin-web | 上传文件发券（UploadedFile）：用 CSV 上传到对象存储（预签名 PUT 已有）后进批次。人群发券（Segment）没有人群服务，建议推到 C / 二期。规格：营销“服务接口”issue；管理后台 #17。 | S | 无 |
| A24 | iter-1 #56 / 切片未做“uploadImage 预签名上传（对象存储接入后）” | product（listing）、web-open | 发品协议的 `uploadId` 图片：签发预签名 PUT，实现 `ListingImageInspector.inspectUpload`。目前任何 uploadId 都返回 IMAGE_FETCH_FAILED。前提“对象存储接入”已满足（MinIO + presign）。规格：Agent 发品与发品协议“公网访问与发布 / 安全”。 | S | 无 |
| A25 | iter-4 #156（staging 只读账号仍待建） | scripts（deploy-staging / deploy-common）、deploy/env | 参照 prod，staging 部署时幂等创建 `shop_report` 只读账号，并设置 REPORT_DB_*。按记忆规则只能经部署脚本执行。 | S | 无 |
| A26 | iter-4 #155（请用户确认）、计划“推后与待办” | scripts/ops、docs/runbook | MinIO 备份：`mc mirror` 每日增量备份到可配置的目标（默认本机备份目录，另提供与 MySQL 相同的 `BACKUP_UPLOAD_CMD` 钩子），加恢复演练脚本。异地目标属 B。规格：非功能与安全基线 §9。 | S | 无 |
| A28 | iter-2 §三（SavedMethodApi → 迭代 3；只有代扣、转账归二期） | payment、channel-payment、web-buyer、buyer-web | **已保存的支付方式（一次性购买）**：结算时勾选“保存此卡”（setup_future_usage）；建 `saved_payment_method`；结算页列出已保存的卡并直接使用；账号页可以删除。目前 PaymentApi 的 `savedMethodId` 与 `savePaymentMethod` 是空实现。基于 stripe-mock 开发。规格：支付“交互校验补充：一次性购买的已保存支付方式（G5）”；买家端 #8、#19 与“首次购买”第 5 步。 | M | 无 |
| A29 | iter-1“留到后续”表（库存每日对账 → 迭代 2） | inventory 或 report | **库存每日对账任务**：核对 locked 合计 = 待支付订单的商品数量合计、committed 合计 = 未出库发货单件数、流水累加结果 = 当前库存；有差异就告警。代码里没有这个任务。因为要跨模块取数，可以放进 report 的只读例外（与 report.consistency-check 同一机制）。选仓规则模拟已有（admin-web warehouseApi.simulate）。规格：库存与仓储“对账”（第 130 行）。 | S | 无 |
| A27 | 计划迭代 4 切片 5（未完成） | docs | **上线检查表逐项核对记录与 UAT 剧本**（运营、客服、财务各一份），汇总 staging 连续零差异的记录方式。规格：一期实施计划 迭代 4 退出标准；docs/plans/iteration-4.md 切片 5。 | M | 放在最后，要等 A 段其余项合并 |

---

## B. 依赖外部条件（账号、密钥或人员）

| 项 | 出处 | 外部依赖 |
| --- | --- | --- |
| GA4 服务端 Measurement Protocol（purchase / refund） | iter-4 #82 | GA4 账号与 API secret |
| 短信供应商（Twilio）及 STOP 回调；SES 退信、投诉回调写抑制名单 | iter-4 #226③、#223 | Twilio 账号；SES 生产额度与 SNS 订阅 |
| 每月与 Stripe Tax 报表核对 | iter-4 #21 | Stripe Tax 真实测试 key |
| Stripe / EasyPost 真实测试环境复演；A18 日对账用真实数据验证 | 迭代 2、3 退出记录 | Stripe 测试 key、EasyPost 测试 key |
| 人机验证生产 site key | A6 | Cloudflare Turnstile 站点 |
| 买家端在线对话挂件 | iter-3 #127 | 外部客服工具选定与开通（Gorgias / Zendesk） |
| UPS 揽收预约；EasyPost 面单钱包余额告警与每日账单对账 | iter-3 #54、#59 | UPS 揽收参数；EasyPost 账号与账单接口 |
| Apple 登录真实联调；EasyPost 真实地址校验 | iter-1“留到后续”表 | Apple 开发者账号；EasyPost key |
| MinIO 备份的异地目标 | iter-4 #155 | S3 兼容存储账号 |
| 压测达标；连接池与在途请求上限（#73） | 迭代 4 退出标准 | 类生产环境 |
| UAT 执行 | 迭代 4 退出标准 | 运营、客服、财务人员 |
| 律师审阅法律页面（#149）；无障碍第三方审计（#146） | 迭代 4 退出标准 | 律师；审计方 |
| Lighthouse CI 与 e2e-nightly 首跑 | iter-4 #89、#91 | GitHub Actions 账单恢复 |
| 生产环境与数据初始化（live 密钥、生产主机、运营 / 财务确认初始化内容） | iter-4 #150、#68 | 生产目标与 live 密钥；运营、财务 |

---

## C. 需要用户决定

### C1. 已有结论冲突或待拍板（附推荐）

| 项 | 现状 | 推荐 |
| --- | --- | --- |
| 拒付结果的买家邮件（iter-4 #137） | #137 已决定不做（发卡行会通知持卡人），但计划“推后与待办”仍列着它，两处冲突 | 按 #137 关闭，并把计划里的这一条删掉 |
| 选仓预演缓存的多实例失效（iter-4 #295） | 进程内缓存只清本实例，其他实例最多陈旧 5 分钟，已标“请用户知悉” | 多实例上线前改为经 Redis pub/sub 广播失效（规模 S，可并入切片 B） |
| 财务报表按支付方式拆分（iter-4 #21） | 一期只有卡 | 随迭代 5 PayPal 一起做（归 D） |
| 自营 COGS（iter-3 #31、#111） | 结算不能调库存，没有出库成本 | 需要财务决定是否一期记 COGS。要记的话由库存在出库事件里带移动加权成本 |
| 退款成功后渠道又报失败的财务处理（iter-4 #183） | 只登记异常、人工处理 | 由财务确认是否需要系统内的冲回凭证 |
| 组合 7、8 的清分事实为空（iter-4 #24） | 一期没有清分表 | 接受，二期再接 |
| staging 合成流量启用（iter-4 #26） | 工作流已就绪 | 协调人设置 `STAGING_SYNTHETIC_ENABLED=true`，开始累计连续 5 天零差异 |
| Lighthouse 性能断言何时转为 error（iter-4 #89） | 目前为 warn | 按规则：连续 10 次达标后转为 error |
| 签收邮编比对（iter-3 #94 推后） | 售后拿不到收货邮编 | 交易提供邮编前 3 位只读字段即可（S）；或者接受现状 |

### C2. 一期范围内、但计划没有分配迭代的能力（需要决定是否在“迭代 1–4 完成”前补上）

全部记为“后续 / 待排期”，计划 §3 与 §4 都没有给出迭代。推荐的默认做法是：除管理后台工作台待办以外，都排进迭代 5–6 的余量。

- **管理后台工作台**（#1）：TodoCountApi 与经营指标。目前 DashboardPage 是空页，`report_daily_seller_category` 未建。**推荐**：这是运营日常入口，建议补进来（M）。
- **买家资产**：收藏、最近浏览、到货通知（买家端 #18，`favorite` / `browse_history` 未建）。
- **搜索运营**：联想词、热搜、同义词、零结果报表、查询日志、sitemap、OpenSearch 熔断与降级（iter-1 切片 4 未做；iter-1 #71）。
- **通知偏好与退订、营销同意副本**（通知 §4）。**推荐**随迭代 6 弃购邮件一起做，因为一期在那之前不发营销邮件。
- **内容管理**：帮助中心与 cms_page 版本化发布（管理后台 #15）；通知模板与映射的管理页。
- **其他管理后台页面**：系统设置（sys_config、功能开关、定时任务大盘、按任务手动执行与重放，#16）、价格治理（#21）、标签与扩展属性（#22）、交易流程查看（#23）、商品巡检（#5）、税务配置（#9）。
- **发品相关**：技能包发布表与双人复核（iter-1 #58、#115）；发品审核超时告警 ReviewDeadlineJob；API Key 90 天未使用提醒（iter-1 切片 3）。
- **人群发券**（Segment，iter-3 #71）：需要人群服务。

### C3. “请用户复核”的条目

四份变更记录里共约 80 条：iter-1 29 条、iter-2 8 条、iter-3 26 条、iter-4 17 条，大多已按建议实现，复核只是确认口径。需要改代码的已经单列：iter-2 #86 → A14；iter-3 #93 → A21；iter-3 #85 → A7；iter-3 #132 → A8；iter-4 #155 → A26。其余条目建议按“已实现即默认通过”一次批量确认。仍需用户给出具体值的有：#141 法律主体、邮箱与地址；#144 保留期限；#53 备用税率表的来源核对；#72 CHALLENGE 时按“稍后再试”的口径（A6 上线后自然改成真正的挑战）。

---

## D. 归迭代 5、6 或二期（只计数）

共约 14 类，不在本次范围内：
- **迭代 5**：PayPal 直连；服务券与电子凭证（iter-3 #35，含 VOUCHER / CREDENTIAL 流程）；发品 MCP；评价（含 JSON-LD aggregateRating）；召回最小版；投诉与举报（iter-3 #121）。
- **迭代 6**：送装与安装（可选服务、时段、CHANGE_SERVICES）；弃购邮件；BNPL 评估；FTC 二次延迟界面。
- **削减线 4**：工单超时升级、节假日计时、自动分派（iter-3 #124）。
- **二期**：商家端、SSO、清分与结算、订阅、平台介入（aftersale_intervention）、代扣与转账。

---

## E. 建议的并行切片（尽量减少共享文件冲突，按规模从大到小）

**所有切片都会碰到的共享文件**，按以下办法处理：
- `db/table-owners.yml`：每张新表一行。
- `common-core/.../i18n/messages.properties`：每个切片把新 key 写在文件末尾自己的段落里。
- admin-web 的 `router.tsx`、`menu.tsx`、`api.ts`。
- buyer-web 的生成客户端：`npm run api:generate`，最后合并的切片重新生成一次。
- notification 模板迁移。
- shop-events。
- 每个切片用独立的 Flyway 版本段：切片 A 用 `V2026122220xx`，切片 B 用 `V2026122221xx`，切片 C 用 `V2026122222xx`。

### 切片 A（L）：用户、隐私与通知

- **内容**：A1 隐私派发与后台页、A2 改邮箱与注销、A3 站内信与消息中心、A4 隐私接口限频、A5 游客联系表单、A6 Turnstile 适配器、A7 风控信号与合并身份、A8 按邮箱哈希识别买家。
- **涉及模块**：user、notification、cs（只有 A5、A8）、web-buyer、web-admin、buyer-web（账号页、消息中心）、admin-web（隐私页）、shop-events（PrivacyRequestCreated）。
- **内部顺序**：A6、A4 → A5；A1 → A2。

### 切片 B（M–L）：交易、计价与买家详情页

- **内容**：A9 预估到手价与凑单提示、A10 邮编预计送达、A11 限购提示、A12 再次购买与收据、A14 换仓直接落单、A13 订单备注与导出、A15 运费模板上架前置、A16 units_sold 与成本；可选 C1 的预览缓存 Redis 失效。
- **涉及模块**：trade、promotion（Nudge 契约）、inventory、product、web-buyer、buyer-web（详情页、购物车、订单详情）、admin-web（只有订单页的导出与备注）。
- **注意**：A9、A12、A14 都改 trade 的 checkout / placement，要在同一个切片里串行做。

### 切片 C（M–L）：资金、履约、售后与运维

- **内容**：A18 渠道日对账与 FEE、A17 线下退款与“支付与退款”页、A19 赔付券拆分记账、A21 RTS 免费重发、A22 改派订阅与理赔提醒、A20 物流与发货设置页、A23 文件发券、A24 发品预签名上传、A25 staging 只读账号、A26 MinIO 备份、A28 已保存的支付方式、A29 库存每日对账。A27 不在本切片内，见下方“收尾”。
- **涉及模块**：payment、channel-payment、settlement、aftersale、fulfillment、report 或 inventory（只有 A29）、web-buyer 与 buyer-web（只有 A28）、promotion（只有 A23）、product（只有 A24）、web-admin、web-open、admin-web（支付、发货设置、营销页）、shop-events（A19）、scripts / docs。
- **注意**：A23 与切片 B 都会改 promotion，但文件不重叠（一边是 issue，一边是 quote 与 Nudge）。

### 跨切片冲突点

- admin-web 的 router / menu：切片 A 加隐私页，切片 B 改订单页，切片 C 加支付页与发货设置页。
- shop-events：切片 A 加 PrivacyRequestCreated，切片 C 给 RefundSplitBrief 追加字段。
- web-buyer：切片 A 改账号与隐私，切片 B 改详情、购物车与订单，包不重叠。

建议按 C → B → A 的顺序合并：切片 A 改动面最大，放在最后 rebase。

**补充冲突点**：A28 会碰 buyer-web 的结算页与账号页，和切片 B（结算、订单）以及切片 A（账号页）都有交集。A28 只新增支付组件文件；结算页的接入点要和切片 B 事先约定。

**收尾（三个切片都合并后）**：A27 上线检查表逐项核对与 UAT 剧本。
