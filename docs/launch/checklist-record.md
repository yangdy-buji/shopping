# 上线检查表核对记录（A27，2026-11-03）

结论：**上线检查表尚未全部通过。** 共核对 40 项：已达成 16 项，依赖外部条件 15 项，待用户决定 9 项（其中 D1、D2 已由切片 F 修复，PR #98，实际待决定 7 项；核对中发现的缺陷 F1 同 PR 修复）。依赖外部条件的项目在条件满足前一律不记为达成，内部能做的部分已在“内部部分”列写明。

检查表来源（设计里没有单独的检查表文件，按下列出处合并逐项核对）：

- 一期实施计划“迭代 4”的退出标准，以及后端、前端、测试三行（`docs/design/01-总纲/02-一期实施计划.md`）；
- 隐私与合规（美国）“上线前合规清单”（`docs/design/01-总纲/15-跨领域专题/16-隐私与合规（美国）.md`）；
- 非功能与安全基线 §7 合成监控、§8 压测、§9 恢复演练、§10 安全基线；
- 上线 runbook §3 发布前检查与 §7 上线当天（`docs/runbook/release.md`）；
- 一期收尾盘点的 B、C 段（`docs/plans/phase1-closeout.md`）。

核对基线：main = `8133168b`（PR #94 合并后）。dev 已部署该版本（`~/.config/yuanyuan/dev.releases`）。**staging 仍是 `fad8ff9`（PR #80）**，不含 PR #81、#90–#94。UAT 与 staging 上的复核都要先发布 staging（下周四 deploy-staging，或协调人手动触发）。

分类口径：

- **已达成**：有可复查的证据，包括 PR、演示记录、runbook 记录或测试。
- **外部条件**：只要完成还依赖账号、密钥、人员、生产环境或时间，就归这一类，即使内部部分已经做完。
- **待用户决定**：需要用户或财务拍板，或者需要决定是否在上线前补做。每项都附推荐。

关于 CI：GitHub Actions 账单停摆期间，ci / semgrep / e2e-nightly 的 job 都没有启动（例如 run 41684749606：0 个步骤，3 秒结束），所以 GitHub 上显示的 failure 不是代码问题。每个 PR 的证据是正文里的本地 13 道门禁，记录了提交 sha：commitlint、spotless、table-owners、migrations、script-tests、mocks、gitleaks、trivy-fs、semgrep、backend-verify、diff-coverage-backend、frontend、diff-coverage-frontend。

## 一、已达成（16）

| # | 检查项 | 出处 | 证据 |
| --- | --- | --- | --- |
| 1 | 无已知未修的 P0 / P1 缺陷 | 迭代 4 退出标准 | 全面 review 6 组及跟进已合并：PR #62–#70、#73，注释审读发现的交易缺陷 #77。安全自查的中高危都已修复（`docs/security/iteration-4-selfcheck.md` S-01–S-09），仓库无 open issue。一期收尾 #91–#94 各自本地 13 道门禁全部通过。UAT 与压测之后的复核见外部条件 E1 |
| 2 | 告警可达 | 迭代 4 退出标准 | 2026-11-02 在 staging 验证，用户确认 alert@voyageseekllc.com 收到 4 封（`docs/runbook/alerting.md` 第 67 行）。生产上线后对 prod 的 Grafana 再做一次第 2 步 |
| 3 | 回滚演练成功 | 迭代 4 退出标准 | staging 第 2 次演练 1a62e9d → ce7614d：回滚耗时 33 秒，N−1 在 N 版 schema 上就绪，migrate 校验通过，冒烟 14/14（`docs/runbook/release.md` §6）；PR #58、#59、#61 |
| 4 | 上线 runbook | 迭代 4 后端 | `docs/runbook/release.md`（发布、回滚、迁移只前向、上线当天）、`prod-docker.md`、`domains.md`、`data-init.md` |
| 5 | 监控告警与故障预案 | 迭代 4 后端；基线 §6 | Grafana 告警规则与联系点、两张看板（`docs/runbook/alerting.md`），值班规则（`oncall.md`），故障预案 16 类（`incidents.md`）；PR #53、#57。值班人员名单见 E9 |
| 6 | 安全扫描进门禁（SAST、依赖、镜像、密钥） | 迭代 4 后端；基线 §10 | CI 工作流已有 dependency-scan、image-scan、semgrep、secrets-scan（PR #51）。停摆期间由本地门禁 trivy-fs、semgrep、gitleaks 执行，镜像用 `scripts/security/trivy-scan.sh image` 扫描 |
| 7 | 渗透自查与 ASVS 自查 | 迭代 4 后端；基线 §10 | `docs/security/iteration-4-selfcheck.md`：14 项清单，9 项已修复；未修的 U-01（低）、U-03（低）有缓解措施，不阻断上线。第三方轻量渗透测试见 E6 |
| 8 | 财务报表导出 | 迭代 4 后端 | 按州销售税、按日收入与退款、账本科目余额，均可导出 CSV（PR #49；管理后台“资金与风控 / 财务报表”） |
| 9 | 生产冒烟用例 | 迭代 4 测试 | `scripts/ops/smoke.sh`，只读，适用于任意环境；release.md §4 第 4 步。在生产执行依赖 E5 |
| 10 | 法律与政策页面已上线 | 迭代 4 前端；决定 #3 | 隐私政策、使用条款、退货、配送、隐私选择、收集时告知、无障碍声明、联系我们共 8 页，默认开放（PR #54）。正式上线前的 review 见 E3 与 D7 |
| 11 | 同意层与 GPC | 迭代 4 前端；合规清单 | 厂商中立的同意层：同意前不加载统计脚本，GPC 生效（PR #50；设计变更 #81、#85、#93） |
| 12 | 恢复演练脚本与本机演练 | 基线 §9 | MySQL：全量与按截止时间恢复，逐表行数一致（2026-11-02）。MinIO：rclone 增量镜像，恢复到临时实例后逐对象核对（2026-11-03，#390）。记录见 `docs/runbook/prod-docker.md` §6。生产主机上的首次演练见 E5 |
| 13 | 日志与链路掩码生效 | 合规清单 | 安全自查第 13 项，`SecuritySelfCheckIntegrationTest` 断言日志无 PII；`PiiMaskerTest`；法律保留期间到期删除会跳过（#308，`PrivacyRightsIntegrationTest`） |
| 14 | 权利请求编排（系统内） | 合规清单 | 派发、各模块处理、回执自动完成、45 天提醒、后台“隐私与同意”页、注销（PR #94；`PrivacyRightsIntegrationTest` 10 个场景）。外部处理方的同步删除见 E7；支付侧已保存的卡在注销 / 删除时解除并删除（D2 已修复，PR #98） |
| 15 | 一期迭代 1–4 范围内可在内部完成的项 | 一期收尾盘点 A1–A29 | 切片 P #91、O #92、T #93、U #94，A27 即本记录。各切片的“未做项”都已归入本表的 E 或 D，或计划“推后与待办”；A21 退回发件人免费重发在真实链路上不触发的缺陷（第四节 F1）已修复，PR #98 |
| 16 | 迭代 1–3 退出演示 | 计划 §3 | 迭代 1、2（17/17）、3（70/70），记录见 `docs/demos/iteration-*/README.md` |

## 二、外部条件（15）

| # | 检查项 | 外部依赖 | 内部部分 |
| --- | --- | --- | --- |
| E1 | UAT（运营、客服、财务各走一遍日常流程）及 UAT 后无 P0 / P1 | 运营、客服、财务人员；staging 先发布到 ≥ `8133168b` | 剧本已写：`docs/uat/operations.md`、`customer-service.md`、`finance.md`，买家端冒烟见 `docs/uat/buyer-smoke.md` |
| E2 | 压测达标（600 次/秒、下单 10 单/秒持续 30 分钟、p95 在 SLO 内） | 类生产环境（决定 #6） | 场景脚本与本机隔离环境 6 轮，瓶颈已修（`docs/perf/iteration-4.md`）。连接池与在途请求上限（#73）待类生产环境验证 |
| E3 | 律师审阅完成的页面已发布 | 美国执业律师 | 页面已上线；review 清单见 `docs/legal/review-checklist.md`（标 ★ 的高风险条款）。合规清单中划线价口径、16 CFR 465 评价规则（评价在迭代 5）同样待律师 |
| E4 | staging 对账与巡检连续 5 天零差异 | 时间：合成流量 2026-11-02 起每日执行（staging-synthetic 工作流，11-02 定时与手动运行均成功），最早 11-07 才可能累计满 5 天 | 每日汇总与连续零差异天数见管理后台“资金与风控 / 每日对账”（#25）。**风险**：staging 发布一期收尾版本后会新增库存每日对账（#383）等差异来源，连续天数可能重新计算 |
| E5 | 生产环境、数据初始化与生产冒烟 | 生产目标（AWS 或专用主机）、live 密钥（Stripe、EasyPost、SES）、域名证书；运营 / 财务确认类目、税码、运费与首个自营仓地址 | Docker 主机方案、预检（缺 live 密钥时拒绝部署）、初始化包与脚本均已就绪，staging 演练过幂等（`docs/runbook/data-init.md`、`prod-docker.md`） |
| E6 | 第三方轻量渗透测试 | 渗透测试方（或决定以 ZAP + 人工复核代替） | ZAP 基线扫描与自查已完成，见已达成第 7 项 |
| E7 | 权利请求端到端演练，确认外部处理方同步删除 | GA4、Stripe Customer、邮件服务商、外部客服工具的账号 | 系统内的派发与执行已完成（#305–#309）；外部同步属 #325② |
| E8 | 全量 E2E 回归、Lighthouse / axe 进 CI | GitHub Actions 账单恢复（e2e-nightly 在 2026-11-03 未启动） | 工作流已提交（#89、#91）；前端单测与覆盖率在本地门禁中执行 |
| E9 | 值班名单与 P1 电话 / 短信通知 | 3 名值班人员与联系方式；短信或 IM 渠道 | 告警目前经邮件发出，规则与升级路径已写（`oncall.md`） |
| E10 | GA4 漏斗上线 | GA4 账号与衡量 ID | dataLayer 漏斗已实现，不含 PII，默认关闭（PR #50）；服务端 Measurement Protocol 待 GA4 API secret（#82） |
| E11 | Stripe / EasyPost 真实测试环境复演；用真实数据验证渠道日对账 | Stripe 测试 key、EasyPost 测试 key | stripe-mock 与本地 EasyPost 模拟已通过，录制了 Balance Transactions 样例（#364）；`docs/runbook/stripe-test-mode.md`、`easypost-test-mode.md`。2026-12-03：dev 已切到 EasyPost 测试模式，自动打单、出库、作废、合并面单、交接单（ScanForm）、预付退货面单、买家自寄跟踪、地址校验通过，webhook（`hooks-dev.vsmall.cc`）轨迹到签收与验签通过；退费完成与运费调整回调测试模式验证不了，生产首批面单后核对。Stripe 侧真实复演与日对账仍待做。EasyPost v2 签名时间窗（安全自查 U-01）同样待 key |
| E12 | 税务：按 nexus 登记销售税；Stripe Tax 抽样核对与月度核对 | 财务；Stripe Tax key | 备用税率表与事后补算、按州销售税报表已实现 |
| E13 | 收银页 SAQ A 自评、供应商服务协议与数据存储在美国、DOJ 数据安全规则评估 | Stripe 确认；律师；各供应商 | 收银页脚本清单与 CSP 违规上报已定稿（`docs/security/payment-page-scripts.md`；Turnstile 来源已登记，#302） |
| E14 | 第三方无障碍审计（WCAG 2.2 AA） | 审计方 | 无障碍声明写的是“计划审计”（#146）；axe 检查待 E8 |
| E15 | 首批类目合规属性（Prop 65、危险品、儿童产品）配置；各品类承诺发货时效 | 运营确认首批商品与类目 | 发品校验支持 Prop 65 等属性；FTC 邮购规则的延迟通知与自动取消已实现（迭代 3） |

## 三、待用户决定（9）

| # | 事项 | 现状 | 推荐 |
| --- | --- | --- | --- |
| D1 | **已修复（2026-11-03，切片 F，PR #98）**：管理后台“系统设置 / 参数与功能开关”上线（列表、搜索、改值按类型校验、开关与灰度规则、二次确认、审计、条件更新防覆盖；权限 system:config，预置角色“运维”，#396、#397），runbook 已改为指向该页面。原记录：**功能开关与运行参数的管理入口**（本次核对发现） | 管理后台菜单“系统设置 / 参数与功能开关”指向 `/system/config`，但 admin-web 没有这个路由，点进去是 404，web-admin 也没有改 feature_flag / sys_config 的接口。`release.md` 回滚第 0 步、`incidents.md`、`rollback.md`、`data-init.md` 都把“后台关功能开关”当作最快的止血手段；#368 也写着“在后台打开”。目前只能用 SQL 修改（`stripe-test-mode.md`） | 上线前补一个最小页面（S）：列出 feature_flag 与 sys_config，可切换开关、改值，权限 system:config，记审计。如果不补，就把这几份 runbook 改成经堡垒机执行 SQL 的步骤，并在菜单里隐藏该项 |
| D2 | **已修复（2026-11-03，切片 F，PR #98）**：data_inventory 补登两表；支付模块隐私处理器在 Stripe 解除已保存的卡、删除本地记录、pay_customer 去标识，回执齐全自动完成（#398、#399）。渠道侧删除 Customer 仍随 E7。原记录：个人数据清单补登支付侧的新表（本次核对发现） | 切片 P 新增的 saved_payment_method、pay_customer（卡品牌、尾号、有效期、Stripe Customer ID）不在 data_inventory 里。注销时支付模块登记为 NOT_APPLICABLE，已保存的卡不会解除 | 补登这两张表；注销 / 删除时由支付模块 DETACH 已保存的卡（规模 S，作为一期收尾补丁）。渠道侧删除 Customer 随 E7 |
| D3 | **已决定并实现（2026-11-03 用户决定入账，切片 D，PR #104）**：出库按库存 SHIP 流水的移动加权成本借 SELF_COGS 贷 INVENTORY_ASSET，退货入仓可售按原出库成本冲回，无成本记 0 并进工作台待办“库存缺成本”；采购入库不记账，INVENTORY_ASSET 为贷方余额待财务录期初（变更 iteration-4 #400、#401）。**库存账务已补齐（切片 D2，PR #110）**：采购入库借 INVENTORY_ASSET 贷 PURCHASE_PAYABLE、盘点 / 调整 / 报损记 INVENTORY_GAIN_LOSS（残次零账面）、期初库存每仓一次（贷 OPENING_BALANCE_EQUITY，管理后台接口与 init-data.py）、库存每日对账加账实核对（变更 iteration-4 #403–#409）。原记录：自营 COGS 是否一期记账（iteration-3 #31、#111） | 结算不能调库存，没有出库成本 | 由财务决定。如果要记，由库存在出库事件里带移动加权成本（`StockQueryApi.averageCosts` 已有，#338） |
| D4 | **已决定：按推荐**（2026-11-03）——一期保持人工处理。原记录：退款成功后渠道又报失败，是否需要系统内冲回凭证（#183） | 只登记退款异常，由人工处理 | 一期保持人工处理（频率极低）；由财务确认 |
| D5 | **已决定并实现（2026-11-03 用户决定补发，切片 D，PR #104）**：退款中赔付券拆回的金额在原券不返还时补发等额赔付券（按售后单号幂等，模板与有效期天数沿用原券），补发不另记账（退款凭证已贷回负债）（变更 iteration-4 #402）。补发时按退款场景专用的交易类模板 COUPON_REFUND_REISSUED 通知买家（邮件 + 站内信，切片 D2，PR #110，变更 iteration-4 #407）。原记录：赔付券部分退款后负债留余额（#369） | 部分退款时券不返还，但负债已贷回 | 按退回的赔付券金额补发等额赔付券（按售后单号幂等）；备选是改贷 COMPENSATION_EXPENSE |
| D6 | **已决定：按推荐**（2026-11-03）——拿到 Stripe 测试 key 后在 staging 打开，生产上线即打开（后台“参数与功能开关”页）。原记录：渠道日对账开关上线时打开（#368） | 默认关闭（stripe-mock 只返回固定样例） | 拿到 Stripe 测试 key 后在 staging 打开，生产上线即打开（依赖 D1 的入口或 SQL） |
| D7 | **已决定**（2026-11-03）：主体与邮箱已确认（VoyageSeek LLC、support@voyageseekllc.com）；邮寄地址已配置（V202612222404）；留存期限按建议值执行，待律师与会计确认。原记录：法律主体、联系邮箱与邮寄地址；留存期限 | VoyageSeek LLC、support@voyageseekllc.com 是推断值，邮寄地址为空（#141）；留存期限是建议值（#144、#308） | 用户确认主体与邮箱，配置邮寄地址；留存期限请律师与会计确认，在此之前按建议值执行 |
| D8 | **已决定：按推荐**（2026-11-03）——退订与通知偏好上线前只发交易类消息，不发营销邮件 / 短信。**退订与偏好已实现（切片 6B，变更 iteration-5 #150–#169）**：弃购邮件开关 notification.abandoned-cart.enabled 默认关闭，打开前确认 SES 退信回调、营销发信子域（MAIL_MARKETING_FROM）与 DKIM；营销短信仍一律拦截。原记录：营销邮件与短信的同意、退订、STOP | 注册页可勾选“Email me deals…”，但退订链路与通知偏好（通知 §4）尚未实现 | 一期在退订上线前不发营销邮件与短信（只发交易类）；退订与偏好随迭代 6 弃购邮件一起做。如需上线即发营销邮件，须先补退订（M） |
| D9 | **已决定：按推荐**（2026-11-03）——断言连续 10 次达标后转 error；大版本依赖推后单独评估。原记录：Lighthouse 性能断言何时转 error（#89）；依赖升级 PR | 断言目前为 warn；后端 patch 级依赖已由 PR #95 升级（pdfbox 3.0.8、mybatis-plus 3.5.18.1、AWS SDK 2.57.4、commonmark 0.31.0），dependabot 仍有 9 个 PR 未处理 | 断言连续 10 次达标后转 error。nginx 1.31 在上线前合并；大版本（TypeScript 7、stripe-js 10、react-stripe-js 7、GitHub Actions 各大版本）推后单独评估 |

一期收尾 #300–#392 中需要用户确认的口径类事项（如 #335 收据形式、#337 调用矩阵、#382 重发只给一次、#387 工作台口径、#362 两步复核、#390 rclone）都已按推荐实现，不阻断上线，见 `docs/design-changes/iteration-4.md` 与 PR #91–#94 的“需要用户决定”。

## 四、核对中发现的缺陷

| # | 缺陷 | 级别 | 影响 | 建议修复 |
| --- | --- | --- | --- | --- |
| F1 | **已修复（2026-11-03，切片 F，PR #98）**：履约按该包裹轨迹的 status_detail 与承运商文字判定退回原因（ADDRESS / REFUSED / UNCLAIMED / OTHER，#394），easypost-mock 可模拟原因（#395），真实链路集成测试从 webhook 到售后 RTS_CHOICE；2026-12-03 用测试 key 核实：EZ5000000005 的退回轨迹为 `return_to_sender/return` + “Address Does Not Exist - Returning to Sender”，原映射判 OTHER，已补短语；status_detail 精确值仍以首批真实退回件为准。原记录：履约发布 ReturnToSenderReceived 时，退回原因写死为 `"OTHER"`（`ShipmentProgress.returnedToWarehouse`）。售后只有在原因为 ADDRESS 时才提供免费重发（#382），所以真实链路上永远不会出现重发选择，只有集成测试里直接发事件才走得到 | P2（功能不生效，但回落为原有的直接退款，钱货正确） | 买家端“退回发件人免费重发”与配套邮件 #392 的地址分支实际不触发；客服 UAT 3.7 按已知缺陷记录 | 履约按承运商轨迹的 status_detail / message 映射退回原因（ADDRESS / REFUSED / UNCLAIMED / OTHER），拿到 EasyPost 测试 key 后核实取值，并补一条从轨迹到售后的集成测试。规模 S，列为收尾补丁 |

本表不改变第 1 项“无已知未修 P0 / P1”的结论；F1 已由 PR #98 修复（UAT 客服剧本 3.7 已改为带地址原因推进）。

## 五、上线前的内部动作（无需决定，按顺序执行）

1. 协调人发布 staging 到 ≥ `8133168b`：只读账号 shop_report 随此次部署生效（#389）；之后观察“每日对账”的连续零差异天数是否重新计算。
2. 按 `docs/uat/` 组织 UAT；UAT 中发现的 P0 / P1 修完后，回到本表更新第 1 项与 E1。
3. 零售上线切回完整预检时，把 B2B 项并进 `deploy/env/prod.env` 与 `scripts/deploy-prod.sh` 的完整预检（`B2B_EDGE_KEYS`、`B2B_ALLOWED_ORIGINS`、`B2B_PUBLIC_URL`、`TURNSTILE_*`、`B2B_MAIL_*`、`B2B_SITE_*` 四行）；并确认 www.voyageseekllc.com 301 到根域或已进来源白名单（B2B 终审 M12、M13，`docs/runbook/b2b-api.md` 第 6、7 节）。
4. 外部条件逐项到位后在本表改状态，写上日期与证据（PR、记录路径），不删历史行。

## 更新记录

| 日期 | 变更 |
| --- | --- |
| 2026-11-03 | 首版（A27）：40 项，已达成 16、外部条件 15、待用户决定 9 |
| 2026-11-03 | 切片 F（PR #98）：修复 F1、D1、D2（设计变更 #394–#399），待用户决定实际剩 7 项 |
