# 交接说明：一期与平台 SPI 剩余事项（2026-11-21 整理）

**结论：一期范围内能在内部完成的功能都已合并；平台 SPI 计划范围内 58 项任务全部完成（S7、S9 于 2026-11-22 合并，PR #153）。上线卡在外部账号、律师和你的决定（会计改为上线前复核，不阻塞），不卡在开发。** main / dev / staging 的版本以 `~/.config/yuanyuan/{dev,staging}.releases` 为准（staging 每周四发布）。代码冻结 2027-01-01（原定 2026-12-18，用户 2026-12-19 决定延后；期间发现的问题及时修复、验证并合并），计划上线日 2027-01-11（原定 2027-01-04，用户 2026-12-19 决定顺延一周）。

**2026-12-03 进展**：中国站 C0–C4 与 C3-3e 全部合并（PR #252–#284，进度 `docs/plans/cn-site.md`），下一步 C5-1 部署要阿里云等外部条件；dev 已接通 Stripe 沙盒、PayPal 沙箱、EasyPost 测试模式三家真实测试环境，回调统一走 `hooks-dev.vsmall.cc`（Cloudflare Tunnel），各自剩余项见一节「待账号到位后复演」与三节。


**2026-12-05 进展**：中国站 C5-1a–d 合并（PR #297–#303）：阿里云 / 主体未就绪前，中国站 staging 临时在 m6（runbook `docs/runbook/cn-staging-m6.md`，买家站 http://m6.lykoi-qilin.ts.net:9010），短信、快递鸟、微信支付、支付宝、诺诺都用本地模拟服务；整链演示 40 / 40（`docs/demos/cn-c5-1c1/`、`cn-c5-1c2/`、`cn-c5-1d/`）。cn-staging 上演示写了临时数据：`geo_region` 浙江 / 杭州 / 西湖区三行、税率表 `1090511010000000000=0.13,SHIPPING=0.09`、运费税码 `invoice.freight-tax-code=3040408020000000000`——都是演示值，正式值见下文 14、15 条与行政区划数据下载。用户 2026-12-05 告知：中国主体注册办理中，C5-1e（阿里云）与各渠道真实账号随主体到位。
> 已完成任务的实现细节与 dev 核对记录、历次「最后验证结果」、一期状态、「已完成（原待办）」、已决定或仅告知的确认事项，2026-11-21 起原文移到 [`docs/handoff-archive/2026-11.md`](handoff-archive/2026-11.md)；本文件只留还没完成、需要人推进的事项。下文「（归档：X）」指归档文件里该任务的条目。

> 仓库现在是 **yangdy-buji/shopping**（remote `github`）：2026-11-10 迁到 voyageseekllc/shopping，2026-11-24 迁回，voyageseekllc/shopping 已无法访问。PR 编号：yangdy-buji 的 #1–#142 写“旧 #135”；voyageseekllc 的 #1–#160 写“新 #1”或不加前缀，合并记录在 git 历史里；#161 起是 yangdy-buji 的 PR。yangdy-buji 的 #143 是改到新仓库重提的关闭 PR、#144–#160 是 Dependabot 的，不要与 voyageseekllc 的同号 PR 混淆。

## 需要你本人做的事（总清单，2026-12-14 起统一看这里）

用户 2026-12-14 决定：所有要你本人操作或决定的事都记在本文件，统一在这里处理。本节是总清单，按急迫程度排；细节已在下文的，只写“见 …”，不重复。新增的用户待办先加到本节。

**近期（本周）**

1. ~~**对公账户**~~：已开好（用户 2026-12-23 确认）。
2. **阿里云 ACR 凭证**：登录密码 12-14 已验证可用，凭证库（Roo）里的记录待你更新；该密码在聊天里以明文出现过，建议之后更换，换后同步凭证库。
3. **冻结前（12-18）要定**：冻结后 M1–M6 的范围（见一节“staging 观察项”）。

**B2B 官网询盘（2026-12-24）**

- ~~给官网两个邮箱建账号~~：用户 2026-12-24 决定暂不建，`cmo@voyageseekllc.com`（新询盘提醒）与 `partners@voyageseekllc.com`（官网公开业务邮箱）的来信由用户在 Cloud Mail 后台“全部邮件”里统一看。
- **12-25 早上部署后，用浏览器在官网提交一条询盘**（类型选“其他”，公司写 Internal Test）：正式人机验证要真人过一次；同时确认 `alert@voyageseekllc.com` 收到提醒（b2b-#49、#50）。

**中国站上线前**

4. **中国站网页接入支付宝和微信支付（2026-12-23，方案 https://claude.ai/artifact/ACdWBBUzJXAZzL4kRabu1s ）**：两家的主要代码已写好，只对模拟服务验证过。本条是要你办的全部事项；密钥一律存 Roo 凭证库、只告诉我凭证编号，不要发在聊天里。对公账户已开好；ICP 备案已通过；公安备案申请中（不影响支付申请，备案号下来后给我填进页脚）；信用代码与公司地址已填进站点配置。
   - **现在就可以办**：
     - ~~在支付宝开放平台开沙箱应用~~：已开好并联调通过（2026-12-23）：付款、通知、取消订单、全额退款。还没测部分退款、发货后退货退款和次日对账，前两项需要你用沙箱买家账号再付一笔；
     - 给 `vsshop.cn` 配收信：用户 2026-12-23 说已配好，但当天 20:00 查公网解析仍没有 MX 记录（域名解析在阿里云，权威服务器 `dns7.hichina.com`），要在阿里云云解析里核对 MX 记录，并从外部邮箱发一封测试信。网站公开显示 `service@vsshop.cn`；注册支付平台用 `pay@`，法务和投诉用 `legal@`；
   - **网站功能验证完、首批真实商品（5–10 个）上架后，同一周一起办**（审核会看网站，不能拿演示商品申请）：
     - 支付宝：建网页应用，签约“电脑网站支付”“手机网站支付”。网站状态选“已上线”，填 `https://www.vsshop.cn`。官方要求网站能正常访问、页面有商品和价格、备案主体与支付宝账户主体一致；邀约内测期间如要求测试账号，用一个受邀手机号注册并设好密码后填进申请表，不要用你自己的账号；
     - 微信服务号认证（300 元，每年一次），主体与营业执照一致；
     - 微信支付直连商户号：经营场景勾选 PC 网站和公众号，域名填 `https://www.vsshop.cn`。准备：营业执照彩色照片、法人身份证正反面、对公账户的账号与开户支行、管理员（建议法人）姓名身份证手机邮箱、商户简称“共帆优选”、客服电话、所属行业。身份证与银行账号直接填在微信页面，不要发给我；
     - 商户号下来后申请 H5 支付权限（2026-12-23 你定手机浏览器也支持微信支付），要备案截图、首页截图、商品页截图。
   - **审核通过后**：
     - 在商户平台发起服务号 AppID 授权，再到公众平台确认绑定；
     - 商户平台“JSAPI 支付授权目录”填 `https://www.vsshop.cn/`，“H5 支付域名”填 `www.vsshop.cn`；公众号后台“网页授权域名”填 `www.vsshop.cn`（要放校验文件时把文件给我）。买家站正式地址带 www，不带 www 的会跳转过来；
     - 存好密钥。微信：商户号、商户 API 证书序列号与私钥、APIv3 密钥、微信支付公钥与公钥 ID、服务号 AppSecret；支付宝：AppID、应用私钥、支付宝公钥、卖家 ID（加签方式选“公钥”，不选“公钥证书”）；
     - 用你的手机做真实小额付款（每笔 ≤ 0.10 元、逐笔确认、立即退款）。
5. **小程序（uxapp）登录页**：改成只保留微信一键登录，手机号只在绑定那一步用（2026-12-14 决定：小程序一律微信登录，否则拿不到 openid 无法付款；后端不用改）。另外，小程序注册要先加协议勾选，提交时带 `agreementAccepted`（后端 PR #439 已要求确认年满十四周岁并记录同意，小程序没改之前注册会被拒）。
6. **中国各渠道账号与凭证**：阿里云短信、微信登录、微信支付、支付宝、快递鸟、小程序发货信息、诺诺电子发票，见“用户待办”第 3、9–13、15 条；中国实体见“用户待办”第 3 条。ICP 备案已通过，主体全称、信用代码、地址、ICP 备案号已填；公安备案申请中，备案号拿到后填进 `deploy/env/cn-*.site.env` 的“站点信息”一节，再重跑 site-init（见“中国站政策页、帮助中心与运营主体”第 1 条、`docs/runbook/cn-site-info.md`）。2026-12-14 cn-trial 走查确认：没填 ICP 备案号时页脚不显示备案号，上线前必须填好（工信部要求网站底部展示）。
7. **待讨论（我先给建议，你定）**：①中国站现在沿用美国站的仓库时区与运费模板种子数据，要换成中国站自己的（仓库时区 Asia/Shanghai、按省份的运费模板）；不论怎么定，上线前都要在中国站后台停用美国种子数据里的仓库 OAK1 和 1 号门店（2026-12-14 cn-trial 走查 #7：worker 启动时 `SiteZoneResidueCheck` 因它们的洛杉矶时区报 ERROR，见 `docs/uat/cn-trial-2026-12-14.md`）；②财务报表还没有增值税口径（现有销售税报表按美国州税），中国站要补价内税、销项税额的报表口径。
29. **中国站物流与快递鸟（2026-12-23，方案 https://claude.ai/artifact/TTzKL3rkZACnL71uAPgE5T ，技术细节 `docs/plans/cn-kdniao-live.md` 第 8 节）**：首发用快递鸟 + 顺丰月结（2026-12-23 你已确认）；上线前要改的代码已改（cn-#93），只对模拟服务验证过。本条是要你办的全部事项；密钥存 Roo 出海（voyageseek）空间，只告诉我凭证编号。
   - **现在就可以办**：
     - ~~快递鸟用户 ID 和 ApiKey 存凭证库~~（已完成，2026-12-23，凭证 `vk_de659135-0dc7-4608-8fd7-6c77534af054`；这是你的个人账号，只用于试用和联调）；
     - 顺丰企业月结：2026-12-23 已申请，预计两个工作日办好（约 12-25）。办好后把月结卡号存凭证库（不写进仓库），**当天再领快递鸟 7 天免费试用**，这样下单、面单、轨迹能在一个试用期内验完；
     - 向顺丰要合同报价表（“顺丰标快”各省首重、续重），发给我重设运费用（见“中国站常见场景补测”一条的运费模板）；再问清退货上门取件能否记月结；
     - 问快递鸟客服：试用期内能不能给账号开通“顺丰 PDF 面单”，要多久。
   - **等我通知再办**：
     - **上线前换成公司的快递鸟账号**：用公司名义注册并认证，把新的用户 ID 和 ApiKey 存凭证库。付费套餐和“顺丰 PDF 面单”都开在公司账号上，不要买在个人账号上。更换只改部署配置，不用改代码；
     - 试用通过后，在公司账号上买快递鸟基础套餐（2026-12-23 官网活动价 ¥488 / 年），并请快递鸟技术支持开通“顺丰 PDF 面单”（要他们手动配置）；
     - 真实寄一个包裹给你自己、再走一次上门退货（有运费，寄之前逐次确认）。
   - **定下来后告诉我**：发货仓的地址、联系人和手机号（不要写进仓库）。

31. **测试站后台已改走 Passport 登录（2026-12-24 你定，cn-#102、cn-#104）**：已登记应用和客户端、存好密钥，并部署 `f6ed329ee`。剩你做的：用 Passport 账号 `admin` 登录一次 https://admin.vsshop.cn ，看菜单是否齐全；以后要用后台的人，在 Passport 的 `shopping-cn-staging` 应用下加为成员。
   - **一键登录测试账号：已完成（2026-12-24）**。14 个 `walk-*` 账号都设为测试账号，中国站与美国站测试后台的客户端都打开了一键登录，各账号在两个站的角色相同；已用 `walk-admin`、`walk-cs` 登录中国站、用 `walk-cs` 登录美国站核对。中国站客户端的二次验证要求已按你的决定关闭；美国站已部署含 PR #638 的版本，但后台在公网，你 2026-12-24 决定先保留二次验证。美国站的 3 个 `walk-b2b-*` 成员是“已暂停”，要用时先恢复。正式环境的客户端不要打开一键登录。
   - **关闭后台二次验证（2026-12-24 你定，5-#1050，PR #638）**：中国站测试环境已部署含 #638 的版本，可以改了；其他环境要等部署了含 #638 的版本。到 Passport“客户端管理 → 对应客户端 → 安全”把“二次验证要求”改成“不要求”；先改会登录不了后台。

17. **中国站常见场景补测（2026-12-16，记录 `docs/uat/cn-trial-2026-12-16.md`）后要你处理的**：
   - 释放验证机 cn-trial（PR #509–#513 已合并，2026-12-17 复测完成）；合并漏改修复 `fix/cn-admin-threshold-symbol`（后台券门槛标签的 $，低）；
   - 定召回通知怎么发：现在只发邮件，只有手机号的买家收不到（建议站内信 + 短信）；
   - ~~上线前导入正式省市区（`geo_region`）数据~~：**已完成（2026-12-24，cn-#107）**，民政部 2023 版 3206 条随下次部署的迁移写入；
   - **上线前必须重设运费模板**（与第 7 条①一起；你 2026-12-24 要求记下）。现在全国一口价 5.95 元，是从美国站初始模板的 5.95 美元带过来的，没有换算，也没对照过快递报价；商品页和购物车会直接显示按模板算出的运费（cn-#99）。步骤：
     1. 你：顺丰月结办好后，把合同报价表（各省首重、续重）发给我（不写进仓库）；
     2. 我：按报价给出运费和包邮门槛的建议（包邮门槛同时参考 B13），你确认；
     3. 在后台“运费模板”新建人民币模板（按公斤计费，新疆、西藏等偏远地区单独定价或不配送）并设为默认，满额包邮在营销活动里设，不用改代码；
   - 上线前在后台“仓到省份时效”填各省快递天数，没填的省份预计送达按 2–5 天显示（cn-#99）；
   - 正式商品上架时填好规格参数、卖点、包装清单和图文详情：页面已支持，测试商品没填所以现在是空的；
   - 上线前配置小程序最低版本号，正式环境首页不要带演示图片。

18. **中国站注册登录与短信（2026-12-23，cn-#97，方案 https://claude.ai/artifact/NgkejbT9QHcHzZSrqS642R ）**：注册与登录已分开，默认用密码登录，不发短信。要你办的：
   - 阿里云短信（2026-12-24）：签名“杭州共帆科技”、验证码模板 `SMS_341435017` 已可用，只能发短信的子账号 `shop-cn-sms` 已建好，测试站配置已写好（cn-#105）。剩你做：给它生成 AccessKey 并按 `docs/runbook/cn-aliyun-sms.md` 的命令存到 m6；正式站部署前同样存一份。短信资源包等测试站收发正常后再买，不买时按条计费，账户要留余额；
   - 开通阿里云验证码 2.0（人机验证，防止有人用脚本刷短信；代码已写好、默认关闭，cn-#98），把身份标和场景 ID 告诉我，密钥同样存 Roo 凭证库（步骤见 `docs/runbook/cn-aliyun-captcha.md`）；
   - 确认全站每天最多发 2000 条短信（缺省值，后台可改；到上限后当天停发短信，密码登录不受影响）；
   - **邀约内测（2026-12-24 你定，cn-#108）**：部署后只有受邀手机号能注册和下单。要你办的：①到后台“系统设置 / 参数与功能开关”，在 `site.invite-only.phones` 填上你自己的手机号（含试短信用的联通、电信号码），逗号分隔；②收到 `service@vsshop.cn` 的申请邮件后，把对方手机号加进同一个参数再回信；③正式开放时把 `site.invite-only.enabled` 改成 `false`。做法见 `docs/runbook/cn-staging-m6.md` 第 1.5 节；
   - 改过的用户协议、隐私政策（版本 `cn-2026-12-23.2`，新增登录密码与昵称的说明）请法务一并复核。

**安全**

13. **GitHub 经典 PAT**：用完后建议吊销（它 2027-01-11 到期）。
14. **云资源程序账号（2026-12-17 建，给 Claude 用 CLI 建删验证机）**：完整做法与命令见 `docs/runbook/cloud-program-accounts.md`。
   - AWS：IAM 用户 `shop-verify-bot`（栈 `shop-iam-bootstrap` 创建，模板在项目文件 `aws/shop-iam-bootstrap.pretty.json`），只能在 us-east-1 操作名为 `shop-verify-*` 的栈、带 `purpose=verification-temporary` 标签的小型 Graviton Spot 实例和 SSM，读 `/shop/verify/*`；验证机栈名必须以 `shop-verify-` 开头。预算 `shop-monthly` 每月 100 美元，告警发 aws@vsmall.cc。
   - 阿里云（gongfantech）：RAM 用户 `shop-verify-bot` + 策略 `shop-verify-bot-ecs-hangzhou`（只限杭州 ECS 建/释放/启停/查询、安全组、密钥对、云助手，VPC 只读）。预算 `shop-monthly` 每月 ¥500，实际超 80%、预测超 100% 发邮件+短信。策略无法禁止包年包月下单，靠预算告警兜底。
   - 2026-12-17 演练：AWS 用 shop-verify-bot 建栈 `shop-verify-drill`（t4g.small Spot）→ SSM 远程命令 → 删栈，全程通过、无残留。阿里云策略补了 v2（ECS 动作也要对杭州 VPC 资源授权，否则建安全组被拒）；建安全组、删安全组、云助手远程命令（在 cn-trial 上跑 uptime）都通过，按量开机首次因余额不足被拒。
   - 同日你充值后补跑阿里云：建安全组 → 按量 Spot 开 ecs.e-c1m1.large → 云助手命令 → 强制释放 → 删安全组，全程通过、无残留（实例刚启动的约 1 分钟内释放会报 Initializing，需重试）。按量开机要求账户余额 ≥ ¥100。
   - 你要做的：两把 AccessKey 都在 Roo **出海（voyageseek）空间**凭证库（`AWS shop-verify-bot AccessKey`、`阿里云 shop-verify-bot AccessKey`），由你本人生成，不出现在聊天里；建议每年轮换一次；怀疑泄露时在 IAM / RAM 控制台把对应 AccessKey 设为停用并删除，再生成新的存回凭证库。改预箖金额在 AWS Budgets / 阿里云费用与成本 → 预算管理。

**外部账号与凭证（美国站与通用）**

30. **PayPal 对账要开 “Transaction search” 权限**：staging 已处理（2026-12-23 你同意后勾上沙箱应用 VoyageSeek Staging 的这一项并重启 staging；12-24 的自动对账成功）。还要你做：
    - 建正式（Live）应用时：同样勾选 Transaction search 与 Customer disputes，否则正式环境的 PayPal 对账每天都会失败；
    - 可不做：staging 12-14 至 12-22 这 9 天的批次仍是失败状态，这几天本地没有 PayPal 流水，补跑只是清掉失败状态（后台“渠道对账”，需管理员或财务角色）。
32. **美国站零售邮件统一走 Amazon SES（2026-12-24 你定，iteration-5 #1051，runbook `docs/runbook/mail-provider.md`）**：发信是通用 SMTP，只换 `MAIL_*`；SES 的退信与投诉回调（经 SNS）已接好、写进抑制名单；额度用满按临时故障处理，并有“发信量接近上限”、退信率、投诉率三条告警。Resend 的回调代码留着备用、不启用，不用你做任何 Resend 的事。出沙箱申请 12-24 已回复 AWS 补充材料（工单 179785913500879，等审核），账号级抑制名单已开。要你做的（步骤见 runbook 第 2 节）：
    - **现在可以做（约 5 分钟，不收费）**：CloudFormation 用 `deploy/aws/ses-feedback.json` 建堆栈 `shop-ses-feedback`（参数缺省），把输出的 `TopicArn` 告诉我；SES → Identities → `vsgoods.com` → Configuration set 设默认配置集 `shop-retail`。
    - **SES 批下来后**：告诉我结果和新配额；SES → SMTP settings 生成 SMTP 凭证（IAM 用户 `shop-ses-smtp`），存 Roo（标题“SES SMTP shop-ses-smtp”）。
    - **正式机上线、回调地址能从公网访问后**：把堆栈 `shop-ses-feedback` 的参数 `Subscribe` 改成 `true`，订阅确认由系统自动完成。
    - **注意**：沙箱期间只能发给已验证的邮箱、每天 200 封，正式上线前必须出沙箱；彩排时先在 SES 验证几个测试邮箱。
8. Stripe 正式账号与 live key、EasyPost 正式账号、SES：见三节 P0“生产目标与 live 密钥”与“用户待办”第 5 条。
14. **美国站生产彩排（三步走第 ② 步，2026-12-16 同意）**：部署脚本已支持彩排开关 `PROD_REHEARSAL=1`（只收测试凭证、页面带“非正式环境”横幅、正式部署工作流拒绝该开关），做法见 `docs/runbook/prod-rehearsal.md`。要你本人做的：
    - 在 Stripe 测试模式给 `https://hooks.<正式域名，vsgoods.com>/webhooks/payment/stripe/stripe-vsmall` 建 webhook 端点，把 `sk_test_` / `pk_test_` / 端点的 `whsec_` 给到生产主机的 `prod.secrets`；EasyPost 测试模式同样建 webhook，提供 `EZTK` Test key 与 webhook_secret；
    - SES 还在沙箱的话，先验证几个用来收验证码和订单邮件的测试邮箱；
    - 彩排期间用 Cloudflare Access 挡住公网（只放你和测试人员）；
    - **切正式（第 ③ 步）时**：确认清空彩排数据（会删除这台主机上 shop-prod 的全部数据卷），换 live 密钥、删彩排标记，再走 `deploy-prod` 工作流（runbook 第 3 节）。
9. CJ 沙箱账号、Ayrshare / Zernio、PostHog、YouTube Data API key、Claude API key 与预算：见一节“待账号到位后复演”与三节对应行。

16. **生产镜像改为 vs 构建、经 SSH 直传到生产主机（2026-12-16）**：做法见 `docs/runbook/prod-images.md`，不建镜像库、不需要 PAT。要你本人做的：开生产主机（和验证机）时，在 Tailscale 后台生成一个**一次性** auth key，由你本人在主机上执行 `sudo tailscale up --auth-key=<key>`（key 不经他人、不写进文件或聊天）；主机不开公网 22，SSH 只在 tailnet 里。原先第 15 条（PR #506，生产主机经 GitHub Packages 取内部 Maven 包、需要 `GHPKG_TOKEN`）不再需要：#506 已于 2026-12-16 按你的决定关闭。

19. **美国站正式机（2026-12-17 验证机实测完，进入三步走第 ② 步）**：验证机（t4g.large 8 GB）上全量传输、彩排部署、测试卡下单、增量发版、回滚全部通过，已删除；实测数据见 `docs/runbook/prod-images.md` 第 5 节。8 GB 部署后只剩约 1.3 GB 可用、发版时 swap 用到 1.8/2 GB，**正式机维持 t4g.xlarge（16 GB，按需约 98 美元/月）**（`docs/launch/us-prod-resources.md` U1）。To C 域名用你 12-17 在 Cloudflare 注册的 **vsgoods.com**。要你本人做的：
    - 建正式机（2026-12-17 你定：你本人登录控制台用模板建，不另开程序账号）：逐步做法见 `docs/runbook/us-prod-host.md` 第 1、2 节，模板 `deploy/aws/us-prod-host.json`，堆栈名 `shop-prod-us`；建好后在 Session Manager 里用一次性 Tailscale key 执行 `tailscale up`，把输出的 InstanceId 和弹性 IP 告诉我；
    - 按第 14 条在 Stripe / EasyPost 测试模式建 webhook（地址用 `hooks.vsgoods.com`），在 Cloudflare 给 vsgoods.com 开 Access（只放你和测试人员）；
    - 验证机上测不到的回调、退款、发货、PayPal、SES 真实发信在正式机彩排时补测。正式机只有一个 web 实例，每次发版和回滚买家站停约 2–3 分钟。
    - **2026-12-17 全流程验证（你要求先在临时环境跑完主要场景再建正式机）**：验证机 t4g.xlarge（与正式机同规格）经隧道接 vsgoods.com、Access 只放你的邮箱，彩排部署后浏览器实测 Stripe 测试卡付款、拒卡、取消退款、发货、签收、退货面单通过；场景脚本第一轮 45/47、第二轮 30/35（未过的是缺 PayPal 凭证、一项脚本期望过时、开放平台发品缺类目）；首次部署、两次增量发版、一次回滚成功，内存峰值约 8.9 GB。修复并合并 #528（美式日期）、#530（换卡重付仍显示旧失败原因）、#527（favicon）、#529（Buy now 珊瑚实心）、#523（VS Goods 品牌）。验证机、临时 DNS、Access、隧道、两个测试 webhook 已全部删除。
    - **建正式机前后要处理（验证发现）**：①每次发版约 3 分钟 502、回滚约 1 分 45 秒，期间回调也收不到——低峰发版，以后再做不停机发布；②正式 Stripe webhook 按 `docs/runbook/stripe-test-mode.md` 的完整事件清单订阅（这次漏订拒付事件）；③PayPal 未接入时 $0.01–$0.49 的订单付不了款；④未配置：SES 真实发信、Google 登录、异地与定时全量备份、告警通知、人机验证（未开时付款失败过多只提示稍后再试）；⑤占位仓 OAK1 换成真实仓库或停用，打开 `tax.stripe`；⑥手机真机确认结算页 Stripe 卡号框正常（模拟高分屏时缩小，判断是模拟问题）；⑦首次全量传镜像走中继约 42 分钟 → **2026-12-18 你已同意正式机用 ECR**：正式机模板已带 5 个 ECR 仓库、主机只读拉取权限和推送用 IAM 用户 `shop-ecr-push`（`docs/runbook/prod-images.md` §7）。建栈后要你本人做：在 IAM 给 `shop-ecr-push` 创建访问密钥并存进 Roo 出海空间凭证库（标题“AWS shop-ecr-push AccessKey”），再告诉 Claude 是否同意在 vs 上 `brew install awscli` 并把这把密钥写进 vs 的 `~/.aws/credentials`（或你自己在 vs 上 `aws configure --profile shop-ecr-push`），步骤见 `docs/runbook/us-prod-host.md` 第 1 节第 6–7 步。
    - ~~旧品牌残留三处~~（**已处理**，2026-12-21 你定“都改”）：首页底部卡片改为 “VS / GOODS / COM”、邮件发件人名改为 VS Goods（prod.env `MAIL_FROM_NAME`）；后台标题与 TOTP 发行方 12-18 已按品牌取（VS Goods / VS Goods Admin）。仍待你定：12-17 进了 vs 会话记录的 B2B 官网 R2 读写密钥（voyageseek-site 桶）与 `B2B_EDGE_KEYS` 何时轮换（会影响官网）。

20. **买家体验验收清单（测试员 2026-12-17，美国站验证站）的处理结果**：确实存在的问题已修（PR #534 前端、#535 购物车件数，变更 iteration-5 #1022、#1023）。以下要你定或上线前要你做：
    - **前台类目与真实商品对齐（上线前）**：导航里的 Home / Kitchen / Electronics 来自生产初始化包 `deploy/init/catalog.json`（空气净化、厨具、充电），与 VS Goods 实际卖的服饰、家居对不上；验证站商品又是临时脚本建的、没挂前台类目，所以三个分类都是 0 件。首批商品定了以后把后台 / 前台类目与绑定按真实品类改掉（建议加 Apparel 入口），没货的前台类目先不上线。
    - **服饰规格（上线前）**：验证站 T 恤是单规格（临时造数），所以能直接加购、没有尺码。多规格商品前台会显示 “Choose options”，必须选齐才能加购。上架服饰时按尺码 / 颜色建规格，单规格的在描述写清尺寸。
    - **游客结账（请你定，建议上线后再评估）**：现在按设计结算必须登录（邮箱验证码，不用密码），订单查询也要登录；已在购物车结算按钮下提前说明。主流美国电商多数允许游客结账，改成游客结账涉及订单归属、查单链接与风控，是较大的改动，冻结后排期。
    - **手机端首屏（冻结后排期）**：页头加公告条占高、商品详情首屏几乎只有图片、分类横滑最后一项被截断、浮动工具贴近底栏——属于改版级别，冻结后另做，并用 iOS Safari / Android Chrome 真机回测。
    - **搜索同义词**：`shirt` 搜不到 Plaid Zip Overshirt、`tee` / `t-shirt`、`mug` / `cup` 这类在后台“搜索运营”里配同义词即可，不改代码。
    - **未改、原因**：发货时间早于下单（11 月 18 日）是 EasyPost 测试环境的固定假轨迹，真实承运商不会；确认邮件没有“测试订单”字样是环境问题（正式机彩排页面已有“非正式环境”横幅）；退款邮件写“已收货并验收”在直接验收时也成立（验收本身就是仓库收到货）。在途订单也能申请寄回退货（测试员建议签收后才开放），是否改请你定。退货运单订阅失败后台不提示：已有轨迹轮询兜底、14 天在途超时转客服，后台标出订阅失败另行改进。

21. **买家体验报告第二轮（测试员 2026-12-18，美国站验证站）的处理结果**：确实存在的问题已修（变更 iteration-5 #1024）。以下要你定或冻结后排期：
    - **结算页改数量同步回购物车（用户 2026-12-18 同意，冻结后做）**：按设计结算会话是购物车的快照，结算页改量只改本次结算（设计“交易”CHANGE_QTY）。测试员认为易误解；亚马逊结算页改量会同步购物车。做法：从购物车进入的结算改量时同步写回购物车；交易链路改动，冻结后排期。
    - **冻结后排期**：配送方式同屏对比各自运费与送达日（后端现在只算所选方式）；确认邮件补收货地址与预计送达（要在 OrderPaid 事件带上送达区间、通知取地址）；支付被拒按原因分类提示与“待支付提醒”邮件；结算页已存地址可编辑 / 删除；ZIP 自动带出城市与州；搜索无结果时推荐相近商品；评分筛选（现在没有评价数据，暂不加）。
    - **核实后不改、原因**：`wool` 搜不到——造数脚本建的商品标题里没有 wool（如 Ribbed Knit Beanie），若验证站后来新增或改名出了 Merino Wool 商品，需确认搜索索引已随之更新（部署后在验证站复查）；空分类与子类归属是验证站数据（见第 20 条）；商品页 “free return shipping” 只出现在设置了免费退货的商品上，与退货政策“商品页写明免费退货的免运费、其余从退款扣标签费”一致；结算日期 Dec 24–31 与运费政策（处理 1–3 个工作日 + 标准 3–7 个工作日，含圣诞假期）一致；切换配送方式时的 “Shipping +$9.00” 是设计的变化提示；P / S / RP 三种编号分别是父单、子单、收据号，暂不合并；“关闭悬浮球”不是本站代码（测试员浏览器插件）；/coupons 等页页眉页脚缺项、账户页先闪 Sign in 是测试期间正在增量部署、后端短暂不可用时的降级显示；管理后台中文与 VS Mall 字样是内部后台，品牌统一另排；演练横幅正式上线时去掉（第 20 条已列）。
22. **后台管理端走查（2026-12-18，美国站验证站，记录 `docs/uat/admin-walk-2026-12-18.md`）**：不需要你决定的问题已修（PR #540）。D1–D8 你已同意全部按建议做（PR #541 与后续 PR，见记录第 5 节）；按角色复验已在验证站用运营、仓库、客服三个测试账号走完（记录第 4 节，账号已停用）。没有要你做的事；第 3 节“记录但这次不改”的几项等冻结后排期。
23. **不停机发布（蓝绿）升级方案（2026-12-18）**：方案文档 https://claude.ai/artifact/5sLm2MHQ2c2rX4seaoZS6B 。结论：每次发版约 3 分钟 502 的原因是部署脚本原地重建同名容器；第 1 步在正式机上做“单机蓝绿”（两组应用轮流上岗、网关常驻平滑切换），不加钱，约 5–6 人日；第 2 步数据改托管 + 两台应用机，每月约多 120–170 美元。代码冻结期不改部署脚本，上线前继续低峰发版。要你定（不回复按建议）：
    - B1 第 1 步何时做：建议上线后第一批（2027-01 中旬起）；
    - B2 先单机蓝绿还是直接两台机器：建议先单机；
    - B3 切流放在哪里：第 1 步用主机内网关，第 2 步再在 Cloudflare Load Balancing 与 AWS ALB 里选；
    - B4 切流后旧版本保留多久：建议 15 分钟；
    - B5 第 2 步的启动条件（订单量 / 主机故障也不停服 / 换机型）与数据库单可用区还是多可用区：请你给一个触发条件；
    - B6 中国站：建议美国站跑稳后套用同一脚本。

24. **研发→部署全流程自动化（2026-12-19，盘点与进度 `docs/runbook/automation.md`）**：已做：生产发布一键化（`deploy-prod` 工作流 sha 留空即发 last-green，自动在 vs 构建并推 ECR，批准后蓝绿上线）、手机一键回滚（`rollback-prod`）、外部可用性探测（`prod-uptime`，失败开 issue 推送给你）、CI 汇总检查 `ci-ok` 与 main 自动合并、合并后自动同步 Gogs、Dependabot 小版本合并成组。要你本人做的一次性动作：
    - **建正式机后**：在生产主机注册 GitHub runner（标签 `shop-prod`，Settings → Actions → Runners → New self-hosted runner 拿注册令牌，Claude 可经 SSM 代跑注册命令）；~~Settings → Environments → production 设你为审批人~~（2026-12-21 已建 production 环境、审批人 yangdy-buji，管理员可绕过）；Settings → Variables 加 `PROD_REGISTRY`（栈输出 Registry）。`shop-ecr-push` 密钥与 vs 装 awscli 同第 19 条⑦；
    - ~~**main 分支保护与自动合并（约 1 分钟）**~~（2026-12-21 已完成：Allow auto-merge、Automatically delete head branches 已开；规则集“main: ci-ok required”要求 `ci-ok`、禁删除与强推、仓库管理员可绕过）：Settings → General → Pull Requests 勾选 “Allow auto-merge” 与 “Automatically delete head branches”；Settings → Branches（或 Rules → Rulesets）给 `main` 加规则：Require status checks to pass，必需检查只选 `ci-ok`，不要求审批人。之后线程开 PR 时直接开自动合并，CI 绿了 GitHub 自己合；
    - ~~**Tailscale OAuth 客户端**~~（2026-12-21 已完成：tag:aws 已建，shop-auth-keys 已存 Roo；另按你要求 Tailscale SSH 规则由 check 改为 accept，不再定期重新认证）（以后开机器不用每次找你要 auth key）：Tailscale 后台 Settings → OAuth clients → 新建，只勾 Auth Keys 写权限、tag `aws`，把 Client ID / Secret 存 Roo 出海空间（标题“Tailscale OAuth shop-auth-keys”）；
    - **上线撤掉 Access 后**：加仓库变量 `PROD_UPTIME_URLS`（如 `https://www.vsgoods.com/healthz https://www.vsgoods.com/`）启用外部探测；生产告警邮件的 SES SMTP 同第 19 条④。
    - **已定（2026-12-19 你选全部按建议）**：D1 生产发布上线初期保留一次点击审批（建议保留）；D2 staging 从每周四改为每天 10:00 UTC 部署 last-green（2026-12-24 起由开发机按美东 05:00 触发，platform-spi #946）（官网 B2B 每天约 3 分钟中断，建议改）；D3 冻结结束后 Dependabot 补丁 / 小版本 CI 绿自动合并（建议开）。
25. **架构稳定性与性能评估（2026-12-19，评估文档 https://claude.ai/artifact/RZDtsMtYLyH1yuuzEw8ehb ）**：上线前建议补 6 件事（类生产压测、web 在途请求上限、Redis maxmemory、主机层监控、异地备份与 EBS 快照、告警心跳），都不改业务代码。要你做的：
    - ~~**回复是否同意 5 项小改动**~~（**已完成**：你 2026-12-19 同意，PR #565 已合并）（文档第 4 节：Redis maxmemory + RDB 快照、主机指标与告警、日志保留期、Grafana 外部心跳、部署预检检查备份）：同意后 Claude 开 PR，CI 通过即合并；
    - **正式机建好后同意做约 1 天压测**（彩排模式，`load/mixed.js` + `load/hot-item.js`），压测结果用来定 web 在途请求上限与网关防洪速率；
    - **同意建异地备份桶与 EBS 每日快照**（约 4–8 美元/月，估算待复核；可与第 18 条配置备份桶一起建）；
    - **注册外部心跳服务**（如 healthchecks.io 免费档，用 alert@voyageseekllc.com），把心跳地址存 Roo 后告诉 Claude 编号；
    - 托管数据库 + 两台应用机的触发条件与第 23 条 B5 合并决定。
26. **没合并的旧 worktree 要你定去留（2026-12-19）**：已合并的分支与 worktree 现在每小时自动清（`docs/runbook/branch-cleanup.md`），下面这些没合进 main、脚本不会删，共约 2.9 GB：
    - 有 open PR、12-14 之后没动过：#486、#489、#490、#492、#493（M1–M6，与第 3 条一起定）、#444、#445。定了合并或关闭后告诉我，由我处理；合并的会自动清，关闭的要手动删；
    - 中国站验证机用的 `c5-1e-trial`、`test/cn-trial-1214`、`test/cn-trial-1217` 分支（前两个带 worktree）：验证机释放、不再重建后可以删。
27. **临时云资源改由网关（mw-gateway）统一管理（2026-12-21 你定的方向，同日开工）**：网关通过 MCP 工具对外提供建机、执行命令、删除和到期清扫，资源类型可以扩展（以后加 RDS、存储）；Agent 只拿网关令牌，云账号 Key 只放在网关里。方案和计划在 mw-gateway 仓库 `docs/superpowers/specs/2026-12-21-cloud-resource-management-design.md`、`docs/superpowers/plans/2026-12-21-cloud-resource-management.md`。设计第 12 节 7 个问题你已确认（yangdy.com 在 Cloudflare 上，MCP 用 `res-mcp.yangdy.com`；其余按建议；现在开工）。要你做的：
    - **阶段 3（服务器驱动）开始前**：建两个新程序账号并生成 Key 存进 Roo，步骤与模板在项目共享文件 `gateway-resources/README-accounts.md`（AWS 用 root 建栈 `mw-resource-iam-bootstrap`；阿里云在主账号 Cloud Shell 里建 RAM 用户 `mw-resource-bot`，要收短信验证码）；
    - **阶段 6（公网暴露）前**：给 Cloudflare 的 API Token 加 yangdy.com 区域的 DNS 与 Tunnel、Access 权限（或另建一个），并在 Claude 云端环境的网络白名单里加 `res-mcp.yangdy.com`；
    - **迁移完成一个月后**：在 IAM / RAM 控制台删除旧的 `shop-verify-bot` 两个账号（第 14 条）。
28. **小程序联调改用 `https://uxapp.yangdy.com`（2026-12-21 你定，12-22 完成；cn-#79、#80，PR #588、#589）**：中国站 staging（m6）经网关（mw-gateway）的内网入口对外，不单独建隧道；只用于开发联调，上线换正式域名。接口 `https://uxapp.yangdy.com/api/buyer/v1`，图片由买家端口转发（`/shop-media/…`、`/brand/…`），接口直接下发完整 https 地址；Tailscale 地址不再给小程序用。库里已存的旧图片地址已替换并重建搜索索引（备份在 m6 `~/shop-backups/cn-staging-image-url-20261221-212630.sql.gz`；事件登记表里 73 条历史记录没动）。m6 现在部署 main `f3998bcc9`，公网验证首页与搜索接口、买家站首页、轮播图、商品图全部 200。做法见 `docs/runbook/cn-staging-m6.md` 1.1 节。uxapp 仓库的对接文档已同步；**小程序侧要做的事统一看 uxapp `Docs/backend-gap-and-miniapp-tasks.md` 第 0 节**（uxapp `d2a6a09`，以后有新事项也记在那里）。
    - **要你或小程序侧做**：微信后台把 `uxapp.yangdy.com` 加入 request 与 downloadFile 合法域名；真机确认首页轮播显示、自动播放与手动切换（后端验证不了）；注册带 `agreementAccepted`、登录页只留微信登录、浏览记录清空入口（第 5 条与隐私政策一节已提过，小程序代码里还没有）。轮播字段 `floors[].banners[].image` 已核实小程序读法正确，不用改。
    - **知道一下**：演示商品与类目的图片是彩色棋盘格占位图，不是加载失败，要真实图片需你提供素材；m6 通道跑门禁时站点停约 25 分钟；同步过去的接口参考里多了两个公众号 H5 付款人授权接口（`GET /auth/wechat/payer`、`/auth/wechat/payer-callback`，小程序用不到）和几个可选字段（`brandName`、`businessLicenseCreditCode`、`businessLicenseUrl`、`agreementAccepted`）。
    - **顺带修的缺陷（PR #590，iteration-5 #1039）**：#586 的监听器停机逻辑在上下文停止后再启动时没有复位，测试框架暂停再启用缓存的上下文后监听器全部被跳过，整套后端测试里依赖异步监听器的用例失败（AccountFlow、PrivacyRights、Risk），main 门禁因此不过；生产进程只停一次，正常不触发。修复后 #590、#588、#589 经开发机合并列车通过（12 道通过、2 道按仅后端模式跳过）。
    - ~~**仍未解决**：GitHub Actions 账单问题~~（**已解决**，2026-12-21 起 ci 正常；现在合并以 `ci-ok` 为准）。原文：GitHub Actions 账单问题（见第 13 条），合并时绕过了 main 的 `ci-ok` 检查规则，依据是本机门禁；每晚全量门禁已于 2026-12-23 修好：main `e1413cbba` 14 项全过（PR #629–#632，platform-spi #940、#942–#944），`last-green` 已前进到它，部署该提交及之前的 main 提交不再需要 `SHOP_SKIP_FULL_GATE_CHECK=1`。设计变更 2026-12-22 已同步 Claude Docs 主文档（`docs/design/` 自 12-12 上次同步以来的改动：iteration-5 #1027–#1033、#1037–#1039 与 cn-#67、#74、#77；写在“实现记录 / 迭代 5”各领域末尾的“全局 review”小节，并原地改了售后、价格与金额一致性、防恶意占库存、超时与定时任务、API 与鉴权规范、中国站六页的对应句子）；cn-#79、#80 只涉及 staging 入口与 runbook，没有设计页改动。

**配置管理（摩天轮）**

17. **生产配置上线后再分步迁到摩天轮（2026-12-17 决定）**：上线前生产不接摩天轮，密钥照旧放主机 `prod.secrets`（美国站 live 密钥按计划放 AWS SSM）；分步计划见 `docs/runbook/mtl-config.md`“生产迁移计划”。要你本人做的：
    - **随时可做**：登录摩天轮控制台（应用 shopping），登记美国站、中国站生产环境和主机，只当台账，不建交付凭证、不接部署（登录后告诉我，我可以帮着填）；
    - **冻结后（12-18 起）**：确认 staging 从 `shadow` 切到 `enforce`（runbook“从 shadow 切到 enforce”）；
    - **上线后**：定摩天轮搬到哪台云主机，以及 `mtl.yangdy.com` 怎么让 AWS、阿里云主机访问（公网 HTTPS 或 Tailscale；杭州跨境走 Tailscale 不稳）；确认后再让生产走 shadow → enforce。
    - **测试环境配置导入摩天轮（2026-12-24 要求）**：摩天轮的建环境、导入接口只认浏览器登录会话，需要你本人登录后在页面上操作（密钥不经聊天）：
      - staging：用“从 .env 导入”重新导入 vs 的 `~/.config/yuanyuan/staging.secrets`（整份替换，标签 `staging-secrets`）并发布。2026-12-24 核对：55 项 KEY 一致，只有 `PASSPORT_CLIENT_SECRET` 在摩天轮里是旧值；
      - cn-staging：新建环境 `cn-staging`（类型不要选 PROD），导入 m6 的 `cn-staging.secrets`（28 项，标签 `cn-staging-secrets`）并发布；文件由我临时拷到 vs 上 600 位置，导入后删除；
      - 摩天轮不会自动跟着主机更新：在主机上改了密钥，要在摩天轮里同步一次（或按线程里的决定改流程）；
      - 边界：在 Passport 等外部系统里重置的密钥，旧值立刻失效，摩天轮恢复旧配置也连不上，只能登记新值；摩天轮防的是主机上的配置被误改、误删；
      - 摩天轮本身（家里的 Mac）的数据库与 `MTL_ENCRYPTION_KEY` 需要另做离线备份。

**线上配置备份（2026-12-17 要求）**

18. **线上配置防误删备份**（做法见 `docs/runbook/config-backup.md`）：主机上的 `prod.secrets`、部署记录、证书会自动拍本机快照，并加密上传到开了防删的桶；误删 `SHOP_DATA_KEY` 时部署会拒绝重新生成。**正式上线（第 ③ 步）前必须配好，否则正式部署会被拒绝**（彩排只告警）。要你本人做的：
    - 两把 age 密钥已按你 2026-12-17 的要求由 Claude 生成，私钥存在 Roo 出海空间凭证库（`vk_7b30b1f3…`、`vk_0ace4290…`）。**建议你从 Roo 抄一份纸质备份放保险柜**；
    - 美国站 S3 桶 `shop-config-backup-<账号 ID>` **已存在**（2026-12-24 核对）；正式机模板的实例角色已带写权限（PR #660），正式部署前我在主机 `prod.secrets` 配上传命令。原文：确认后我来建美国站 S3 桶（Object Lock 90 天，费用每月远低于 1 美元）；阿里云就绪后再建中国站 OSS 桶（合规保留 90 天）；
    - 上线前和我一起做一次恢复演练（runbook 第 4 节，需要你本人在自己的 Mac 上用私钥解密）。

**律师、会计、采购**

10. **律师审阅**：美国站约 30 条（清单 `docs/legal/review-checklist.md`，三节 P0“律师审阅”与“配送政策第 2 版律师审阅”）；
    - **2026-12-21 进展**：已按美国执业律师视角先做一轮预审（Claude Doc“VS Goods 政策页法律预审（上线前）”https://claude.ai/artifact/8JRG5NuB4sfTCp5ft7J8dg ），你确认主体为怀俄明州 VOYAGESEEK LLC、选“按建议改” 8 处必改：条款写明怀俄明 LLC、付款写明 Stripe 与 PayPal、评价改为已上线口径、公共禁令救济由法院裁决；隐私政策补 PayPal / 3PL 履约中心 / Cloudflare、去掉未使用的客服软件、申诉 45 天内答复、未满 18 岁不出售不共享；收集通知同步。联系邮箱改为 **support@vsgoods.com**（cloud-mail 共享信箱，首封来信自动建）。七个政策页各追加一版（迁移 V202612229906，非重大变更、生效 2026-12-20），`site.legal.terms-version` = 2026-12-20（V202612229907）。仍待真律师复核预审文档里的 6 个问题；DMCA 代理人登记不阻塞上线，建议做（$6）。中国站政策页（见“中国站政策页、帮助中心与运营主体”第 2 条）。
11. **会计**：中国站各类目的 19 位税收分类编码、运费税码 `invoice.freight-tax-code`、起征点（月 10 万 / 季 30 万）以下是否开免税发票（见“用户待办”第 14、15 条）；美国站已登记州 `tax.registered-states`（三节 P1“财务”，上线前必填）。
12. **采购**：品牌 .com 主域名（“用户待办”第 2 条）、生产服务器（三节 P0“生产目标与 live 密钥”）、3PL 签约（“请用户确认”A4、“用户待办”第 6 条）。

**全局 review 2026-12-19（外部清单 16 项 P1，核实结论与处理见变更 iteration-5 #1027–#1029）**

13. **全局 review 2026-12-19（你 2026-12-19 决定：确认的问题全部处理，修复验证后合并）**：全部确认项已合并到 main `90c8d0069`（PR #568–#577，设计变更 iteration-5 #1027–#1035）。#568 合并时 `backend-coverage` 作业因 GitHub 账单问题未启动，按同一步骤本地核对新代码覆盖率 98%；#569–#577 经开发机合并列车过全量门禁 14 道。
    - ~~**要你处理**：GitHub Actions 所有作业起不来~~（**已解决**，2026-12-21 起 ci 正常）。原文：GitHub Actions 所有作业起不来（提示 recent account payments have failed or your spending limit needs to be increased），到 GitHub 的 Billing & plans 看一下；恢复前合并走本机门禁与合并列车（`docs/runbook/local-gate.md` 第 4 节）。开发机到 GitHub 的 SSH（22 与 443 端口）2026-12-20 起超时、HTTPS 正常，可能是代理没恢复。
    - **核实后不改**：U-03、C-08（未发货全退运费符合设计）、R-06、C-10（单币种部署无风险）、“重试退款缺确认”（已有）、S-05 webhook 时间窗（重放已被收件箱去重与状态机挡住；PayPal / 支付宝重试时签名时间是否不变未确认，贸然加会拒掉合法重试）。
    - **成立但没做，建议上线后（不回复就按建议）**：Q-04 约 70 行写死的中英文案迁资源文件（会改掉 cn-#41、#57、#58 的做法）；Q-06 15 个 700 行以上的类继续拆；Q-05 CI 重复编译 8 次；详情页购买区聚合接口（买家接口契约变更，要同步小程序）；R-03 监听器排队（积压已有 shop-event-backlog 告警；另有一个没确认的“web 重启时排队事件要等 worker 重启才补投”缺口，需先写集成测试确认）。
    - **小事要你定（不回复就按当前实现）**：① 地址留存任务的两个新参数 `fulfillment.address-retention.batch-size` / `max-batches` 没有种子行，后台参数页看不到，要运营可调需补一条种子迁移；② 管理后台时间显示统一按站点业务时区（与日期筛选、报表一致），不是浏览器时区；③ 税号是否按个人信息在日志里掩码（现在不掩）；④ ArchUnit 是否禁止 api → domain（现在不禁，`BizIdentityApi` 引用 `BizIdentityRules`）；⑤ `docs/launch/us-prod-resources.md` E 行的“12-28 前”是否随上线日顺延一周。
    - **已知边界**：搜索全量重建超过 1 小时且另一实例接手时，仍在导入的索引会在对方开始时被删（原先是切换别名时才删）；同一支付单多张拒付不提前解除售后暂停的路径只有既有集成测试覆盖，没有专门用例；数据库迁到独立主机或托管服务时必须设 `DB_SSL=true`（缺省 false，现有部署 MySQL 与应用在同一 compose 网络内）。
    - **前端补验（2026-12-20，dev `90c8d0069`，Chromium）**：已有走查 smoke、product、walk-admin 35 个通过（walk-buyer 整链走查未跑）；专项检查通过：非支付页 CSP 四条指令且控制台无违规、搜索框跳转后复位、数量框可清空并在失焦回到 1、购物车行链接经 301 到商品页、后台订单筛选写进地址栏且刷新后保留、后台路由按需取分包；买家站与后端容器日志无报错。没在浏览器里验的：微信二维码刷新恢复（U-01）、3DS 失败提示（U-02）、售后上传进度、`global-error.tsx`、后台三处二次确认与关闭保护、iOS 上不失焦直接加购。zh-CN 新文案“再查一次”“正在上传 {current} / {total}”待母语审校。

## D1–D3 方案的待确认事项与用户待办（2026-11-29）

方案文档在 Roo 文档库 shopping 空间：D1 北美一体化 v2.1、D2 中美双站点 v1.2、D3 移动多端 v2.0、D4 uxapp 接口对照表。本地副本在 `~/.cache/shop-plans/`。三份方案顶部是同一份统一执行顺序。

**中国站设计（2026-12-02 用户批准，§7 十项都按建议）**：设计 `docs/design/01-总纲/23-中国站（vsshop.cn）.md`，变更 `docs/design-changes/cn-site.md`（cn-#1–#18，覆盖 D2 阶段 2 与 D3 后端缺口 G1–G10），进度 `docs/plans/cn-site.md`；已回写总纲（调用矩阵、金额与业务日约定、双站点）、SPI 规范、API 鉴权、前端架构、安全基线、用户、交易、售后、支付、履约各页与 CLAUDE.md，并已同步到 Claude Docs 主文档。核对代码发现 `Money` 只接受 USD 等美国假设，先做不改美国站行为的 C0 切片（用户 2026-12-02 决定：系统未上线前大步改动、能现在做的尽快做，C0 立即开工，不等 12-18 冻结）；阶段 2 估算改为 2027-01→03。待用户：会计确认中国实体纳税人类型（决定价内税率与发票类型），以及进度文件里列的外部条件。

### 中国站政策页、帮助中心与运营主体（C5-2c，cn-#52，用户待办）

正文在 `app/src/main/resources/site-init/cn/`（政策页 5 个：退货退款、配送、隐私、用户协议、知识产权投诉规则；帮助页 8 个，含新增“电子发票”），由 Agent 起草，site-init 每次部署发布到 CMS。上线前要做：

1. **运营主体、营业执照、备案号、客服**（cn-#62）：信息都填在站点信息配置文件里（staging `deploy/env/cn-staging.site.env`，生产模板 `deploy/env/cn-prod.site.env`，“站点信息”一节已留好空位），填好后重跑 site-init 即生效，办法见 `docs/runbook/cn-site-info.md`。已填：主体全称、联系邮箱（`service@vsshop.cn`）、通信地址、统一社会信用代码、ICP 备案号（备案已通过）。还差：公安备案号（申请中）、营业执照公示链接（可选）、客服时间；客服电话不进公开仓库，放部署机的 secrets 文件（同一份 runbook）。没填时页面用站点字标代替主体名，会出现“本站的运营者和个人信息处理者是 vsshop.cn”这类句子；联系邮箱显示为“联系客服”链接；页脚不显示执照与备案。
2. **法务审阅**，重点条款：
   - 合同成立时点：写的是“付款成功后成立”，《电子商务法》第 49 条的默认规则是提交订单即成立。
   - 价格明显错误：写的是发货前协商，不接受就取消并全额退款。
   - 代收（快递柜、驿站）视为本人签收；风险自签收时转移。
   - 加粗的免责条款（不可抗力、第三方原因、间接损失）：是否满足《民法典》第 496 条的提示说明义务。
   - 知识产权：不侵权声明转送后十五日的规则，以及恶意投诉的赔偿表述。自营模式下这套投诉流程的适用范围是否合适。
   - 隐私政策里的保存期限（交易信息不少于三年、税务凭证），以及“一般十五个工作日答复”的依据。
   - 不满十四周岁：已改为“本站不面向不满十四周岁的儿童”，注册（手机号、微信、小程序）须勾选协议并确认年满十四周岁，同意记时间、版本与客户端；监护人反映的由后台“代买家提交删除”走删除流程（cn-#63）。政策正文改动时须同步改 `shop.legal.privacy-version` 与 `site.legal.terms-version`（application-cn.yml）。
   - 不完好商品的认定（电子产品已激活、贴身包装已拆开）：对照《网络购买商品七日无理由退货暂行办法》第 8 条。赠品处理与揽收后先行退款已按实际规则实现并改写政策（cn-#64）。
   - 质量问题退换没有写具体期限（“三包”措辞）。
   - 如果前台展示划线价，协议里缺划线价或参考价说明（明码标价规定）。
3. **隐私政策工程声明（cn-#65 已核实并改写）**：
   - “敏感数据加密存储”原本不属实（手机号、地址、发票抬头在库里是明文），已改为“数据库和备份存放在启用了存储加密的云服务上”。**上线前置**：中国站生产库与备份须开启云盘 / 数据库存储加密（阿里云 RDS 云盘加密或 TDE），否则这句仍不属实。字段级加密约 2–3 周工作量，未做。
   - “访问个人信息需要审批”原本不属实（没有审批流程），已改为“后台默认脱敏，只有工作需要的岗位（如发货、上门安装）才能看到完整收货信息；查看订单收货人、投诉联系人等完整信息需要相应权限并留下记录”。订单详情查看未脱敏收货人已记审计 `trade:order:pii:view`（中国站）；客服查看游客 / 投诉联系人本来要填理由并记审计；发票抬头掩码；发货、上门服务、代发页面为履约必需的明文、不留痕。“安全和保密培训”是组织措施，须运营主体自己落实。
   - 不做个性化推荐或定向推送：属实（没有基于浏览的推荐）；弃购邮件中国站 site-init 每次部署写关。
   - 浏览记录：网页端关闭分析类 Cookie 时会清除并不再记录，属实；已补“可以随时清空浏览记录”。小程序没有 Cookie 设置入口，浏览记录照常记录，小程序须提供清空入口（接口 `DELETE /api/buyer/v1/account/recent-views` 已有）。
4. **运营确认**：配送范围只到中国大陆（港澳台与海外暂不支持）。
5. **改正文的方式**：改仓库里的文件，下次部署自动发布。也可以在后台直接发布，后台版本会保留到仓库文件再次改动为止。

### 中国站中文文案母语审校（C4-2e，cn-#48，用户待办）

买家站中文（`frontend/buyer-web/messages/zh-CN.json`）与后端买家提示中文（`common-core/src/main/resources/i18n/messages_zh_CN.properties` 末尾“中国站买家侧提示”一节）由 Agent 翻译，上线前请母语者在中国站页面上过一遍。重点看：

1. **品牌名**：买家站多处写“VS Mall”（页面标题、购物车店名、“VS Mall 发货”），中国站页脚已是 vsshop.cn。中国站对外品牌名请你定，定了统一替换；首页品牌标语 `page.home.about.vs.text` 意译为“远航去探索，寻觅去发现。”，待品牌确认。
2. **拼接句的语序**：以下文案由几段拼成，中文语序受限，要在页面上看：`shipBy`、`eligibleUntil`、`searchResults.for`、`productCard.sellersFrom`、`redeliveryChoice`、`signedIn`、`review.productReviews.global` / `foundThisHelpful`、`buyBoxEstimates.arrives`、`vouchers.vouchers.at`（后者别扭，要改组件拼成整句）。
3. **用语选择**（已统一，确认即可）：订单页签 WAIT_SHIP→待发货、COMPLETED→已签收；昵称（nameLabel）；voucher→服务券、product.buyBox.voucher→凭证、serviceCredit→服务补偿券；support request→客服工单；promoCode→兑换码；Digital codes→卡密；payout→打款；first carrier scan→快递首次揽收；trusted customers→信誉良好的用户；售后 APPLY_INTERVENE / ARBITRATE→已申请平台介入 / 平台已处理；召回 Remedy→补救；排序 RELEVANCE→综合推荐、RATING→评分最高。
4. **折扣写法**：`lib.promotion.percentOff` 译为“立减 {percent}%”；国内习惯“几折”，要改需先在代码里换算折数。
5. **美国法规文案**：商品详情的加州 Prop 65 警示（数据驱动，商品没有该属性就不显示）；举报类型 `lib.cs.reportKinds.COPYRIGHT` 保留“（DMCA 通知）”、DMCA 伪证声明 `cs.reportForm.theInformationInThisNotice` 为意译——中国站是否另写，上线前请法务过目。
6. **已按站点改好的**（核对即可）：公告条“国内仓发货”、购买框发货地“国内仓”、延迟发货截止时间写北京时间、联系页客服时段读站点设置 `serviceHours`（中国站上线前在后台站点设置里填）、价格筛选与优惠提示用 ¥。

### 请用户确认（按必须决定的时间排序；建议参考主流电商做法；不回复就按建议执行）

**A. 冻结（2026-12-18）前要定，影响美国站上线**

| # | 问题 | 建议 |
|---|---|---|
| A1 | 拒付证据：记录卡片地址校验（AVS）、安全码校验（CVC）、3DS 结果。**已完成**（2026-12-01，PR #229 变更 5-#805、#230 订单详情跳转 5-#806） | **冻结前补上**。改动小：从 Stripe 的 `card.checks` / `three_d_secure` 和 PayPal 的处理器响应读取，存进支付尝试记录，后台订单与拒付页显示。Shopify、Stripe Dashboard 都把这些放在订单风险信息里，拒付申诉（Visa CE3.0）也要用。先写设计变更，再实现 |
| A2 | 首批真实 SKU 数量（D1 里写了 10 个和 1+2 个两种口径）。**已决定（2026-12-12）**：用户同意按建议——10 个 Tier A SKU、小批量（3 主推 + 7 加购 / 套装件，每款 50–150 件，预算 $3–6k）；SKU 名单、打样与备证书仍待用户 | **10 个 Tier A SKU，小批量**：3 个主推、7 个加购或套装件，每款 50–150 件。只有 3 件商品的站点看起来不可信，也凑不出 $79 的套装；主流 DTC 新站首发通常是 10–20 个精选 SKU。预算按 D1 §8 控制在 $3–6k |
| A3 | T-Mobile 申诉上线前没有结果，怎么办。**已决定（2026-12-12）**：T-Mobile 继续申诉，同时用户自己另申请一个品牌 .com 域名（尚未购买，域名名称待用户告知）；12-20 前申诉未解决就用 .com 上线，vsmall.cc 跳转。**2026-12-17 进展**：用户已在 Cloudflare 注册 **vsgoods.com** 作为美国站 To C 主域名并配好邮箱收发；生产 `SHOP_BASE_DOMAIN` 已改为 vsgoods.com（买家站字标缺省与版权行同改），上线前 DNS、证书、webhook、Google OAuth 与 vsmall.cc 跳转按 `docs/runbook/domains.md` 顶部说明做。T-Mobile 申诉仍待用户提交。**品牌（2026-12-17 用户选定，按业务身份配置）**：美国站品牌名 VS Mall → **VS Goods**，标志沿用现有青绿方块 VS（候选图在项目文件 brand/）。品牌写在站点身份上：`shop.biz.identities."[vsmall.2c]".settings.brand.name / wordmark`（中国站 `vsshop.2c` 暂沿用 VS Mall / vsshop.cn，随母语审校另定；部署可用 SITE_BRAND_NAME / SITE_BRAND_WORDMARK 覆盖），启动时写入 `SiteBrand`：买家站文案的 `{siteBrand}`、站点设置 brandName / brandWordmark、自营卖家与店铺展示名、邮件模板全局变量 `{{brand}}` 都取它。美国站专属的种子（英文政策页种子、门店 1、面单寄件人 1）用迁移 V202612229901、9903、9904 改名；管理后台标题、TOTP 发行方未改。**Google 登录（2026-12-17）**：新建 Google Cloud 项目 vsgoods-shop，同意屏幕应用名 VS Goods、受众外部、授权网域 vsgoods.com、首页 / 隐私 / 条款链接已填；Web 客户端回调 `https://www.vsgoods.com/api/buyer/v1/auth/google/callback`，Client ID / Secret 在 Roo 出海空间凭证库（vk_d787d8d2…），主机就绪后写入 prod.secrets。**上线前用户待办**：同意屏幕现为“测试中”，须点“发布应用”；上传 logo（120×120）会触发品牌验证（需网站已上线、Search Console 验证域名），网站上线后再传 | **现在就申诉，同时准备 .com 主域名**。`.cc` 这类域名本身信誉偏低，主流品牌站的主域名都是 .com。建议注册一个品牌 .com 作为长期主域名，vsmall.cc 做跳转。12-20 前申诉没解决就用 .com 上线。购买域名需要你操作 |
| A4 | 政策页写的是 "our own U.S. warehouses"，但计划用 3PL。**政策页已改**（2026-12-01，PR #228，变更 5-#804）；3PL 签约仍待用户。**已决定（2026-12-12）**：用户同意签一家 3PL（ShipMonk / ShipHero 询价），签约仍待用户。风险：一期没有 3PL 的 WMS 适配器，也不支持 3PL 回传出库（见 `docs/design/01-总纲/11-履约与物流.md`、`04-库存与仓储.md`），签约后发货交接方式（后台手工录入或其他）需另定。**已决定（2026-12-17）**：上线首批订单与 3PL 人工交接（运营导出订单给 3PL、回填运单号），冻结前不改代码；**2026-12-24**：后台已支持给平台配送的发货单录运单号（iteration-5 #1053），操作与上线前要关的“自动打单”开关见 `docs/runbook/3pl-manual-shipping.md`；上线后再写 3PL 适配器方案 | **签一家 3PL**（ShipMonk / ShipHero 询价），政策页改成 "U.S. fulfillment centers"。FTC 要求描述属实，不宣称自营仓 |
| A5 | Airwallex 什么时候开户。**已完成**（2026-12-12）：用户告知 Airwallex 已完成申请与开户，Stripe 基于该账户接入 | **现在申请开户**：审核周期长，开户本身不花钱；对接代码放到阶段 2 |
| A6 | B2B 站正式上线（步 5）放在零售站之前还是之后；`chat.ai` 什么时候打开。**已决定（2026-12-12）**：用户同意按建议——零售站上线约 2 周后上 B2B 正式站；`chat.ai` 随 B2B 正式上线打开，先“只建议、人工确认后发出”两周再改自动回答 | **零售站上线约 2 周后**再上 B2B 正式站，错开排障。`chat.ai` 跟 B2B 正式上线一起打开，先运行在“只建议、人工确认后发出”的模式两周，再改成自动回答。阿里国际站、Shopify Inbox 的 AI 回复也都是先给建议再放量 |
| A7 | B2B 的 T/T 收款账户要不要和零售分开。**已决定（2026-12-12）**：用户同意 B2B T/T 用单独银行账户收款，与零售卡款分开；开户仍待用户（B2B 正式上线前） | **分开**：B2B 用单独的银行账户收 T/T，零售卡款进 Stripe / PayPal。这和 D1 的隔离原则一致，大额 T/T 不进卡通道 |

**B. 中国站设计前要定（阶段 2，2027-01）**

| # | 问题 | 建议 |
|---|---|---|
| B1 | 中国实体公司的经营范围 | 写“互联网销售（除销售需要许可的商品）、日用百货、礼品、家居用品、服装鞋帽、化妆品零售”等。首期不做食品、医疗器械这类需要许可的类目 |
| B2 | 中国站域名与云厂商 | `vsshop.cn` + **阿里云**（ICP 备案接入、境内 CDN 最常见）。具体接入商待你确认 |
| B3 | 微信 / 支付宝商户号：直连还是服务商子商户 | **直连**：自有实体，费率约 0.6%，资金直接到对公账户 |
| B4 | 中国站业务身份命名 | **`vsshop.2c`**（与域名对应；一旦有订单就不宜再改） |
| B5 | 两站共用一个管理后台还是各一套 | **各一套**：中国站数据不出境（个人信息保护法）；Passport 在境内能否使用要实测 |
| B6 | 站点按域名（Host）解析，还是按部署写死 | **按 Host 解析，每个部署只登记自己的域名**：符合规范预留的做法，以后一个部署服务多个站点（如加拿大并入美国站）不用改代码 |
| B7 | 商品是否跨站共享 | **不共享，各站独立建品**，提供导出 / 导入工具同步需要的商品。亚马逊各国站点也是独立 listing，用“同步到其他站点”的工具复制 |
| B8 | 中国站语言 | **只做中文**（天猫、京东主站都只有中文），按部署固定语言，页面缓存不受影响 |
| B9 | 中国站的税和发票 | **价内含税，平台自己算**，不接税务服务；电子发票接第三方开票服务（诺诺、百望等），做成一个可替换的插件 |
| B10 | 功能开关要不要按业务身份灰度 | **暂不需要**：两套部署，各自的库里各有一套开关 |
| B11 | 两站的配置与初始数据怎么区分 | **按部署的配置覆盖业务身份配置**；美国站的初始数据在中国站库里停用，迁移只做前向兼容 |
| B12 | 账号体系 | **两站账号不共用**；同一站点内 Web、小程序、App 共用账号。中国站登录用手机号验证码 + 微信授权（京东、天猫的主流做法） |
| B13 | 中国站包邮门槛、定价、售后 | 按国内竞品重新测算，**不照搬美国站**。建议在满 59–99 元包邮之间测算后定；七天无理由退货是法定要求 |
| B14 | 货源结构，以及境内货和跨境货能否同一单混装 | 第一阶段只卖境内货。到跨境阶段**支持混装、按包裹拆单**（天猫国际、京东国际都这样做） |
| B15 | 履约模式怎么建模（跨境阶段） | 跨境项目立项时再定，倾向做成发货单上的普通字段 |

**C. 移动端**

| # | 问题 | 建议 |
|---|---|---|
| C1 | uxapp 的 AppID `wx48dc0828c5da8d6d` 是不是中国实体的；微信开放平台注册了没有 | 先核实。如果不是企业主体，**用中国实体注册新小程序**（主体迁移流程比新注册麻烦），同时注册开放平台并绑定小程序，拿到 `unionid`，以后 App 才能合并同一用户 |
| C2 | 多端框架 POC 谁来判定、有没有时间上限 | 技术结论由我给出，最终由你拍板；**时间上限 4 周**（到 2027-01 初），超时或任一必测项不通过就改走 React Native |
| C3 | 后端加 `X-Client-Type` / `X-App-Version` 请求头 | **加**：用于按端灰度和强制升级，主流 App 都这么做，走设计变更 |
| C4 | uxapp 的门禁 / CI | 先在本机跑 lint + 单测 + 构建，作为合并前检查；以后在它的仓库托管平台上配流水线 |

### 用户待办（需要你本人操作）

1. **域名信誉**（2026-11-30 进展）：
   - 查询结果：Google Safe Browsing 无不安全内容；VirusTotal 92 家中 Forcepoint ThreatSeeker 判恶意、alphaMountain.ai 判可疑（suspicious content），其余干净。T-Mobile 拦截很可能引用这类分类库（推测）。
   - 已做：`vsmall.cc` 与 `www.vsmall.cc` 上线“Coming January 2027”预告页（Cloudflare Worker `vsmall-coming-soon`，自定义域名绑定，源文件 `~/.cache/shop-plans/coming-soon/index.html`；MX / SPF 与 `mail.vsmall.cc`、`*-staging` 未动）。用户已用 founder@ 向 `reviewmysite@forcepoint.com`、`support@alphamountain.ai` 申诉。
   - alphaMountain 回复“站点在建设中，完工后再重新分类”；用户回信**承诺 2027-01-20 前上线并通知**（比计划上线日 01-04 留余量），并请其先改为中性分类。
   - **2026-12-01 alphaMountain 已重新扫描并改为 shopping 类**（合作方系统 24 小时内更新）；12-03 前后查一次 VirusTotal 确认 alphaMountain 不再判可疑。Forcepoint 仍待回复。
   - **上线当天必做**：正式站上线、两个域名从预告页改绑到买家站后，给 Forcepoint 发上线通知请求重新分类（alphaMountain 已改为 shopping，上线时回原线程告知已上线即可，兑现 01-20 前通知的承诺），再查 VirusTotal；最迟 2027-01-20。T-Mobile 申诉仍待用户提交。
2. ~~**备用 / 主域名**~~（**已完成**：2026-12-17 注册 vsgoods.com，生产已改用）：用户已决定（2026-12-12，A3）另申请一个品牌 .com 作主域名，vsmall.cc 跳转；待用户购买并告知域名。
3. **中国实体**：公司注册（已完成）→ `vsshop.cn` 实名 → 境内云 + ICP 备案（2026-12 已通过，公安备案申请中）→ 微信认证（¥300/年）、微信开放平台、微信支付 / 支付宝商户号。
4. **开发者账号**：Apple Developer（$99/年）、Google Play（$25 一次性）。
5. **支付**：~~Stripe 企业验证与正式账号、账单描述符~~（**已完成** 2026-12-21：正式账号已激活，账单描述 VSGOODS.COM）；Stripe Tax 的各州 nexus 登记（财务）；PayPal 沙箱 key（2026-12-03 已到位，dev 已切换）；~~申请 Airwallex 开户~~（**已完成**，2026-12-12）；拒付预警（Ethoca / Verifi / RDR）。按支付通道逐个确认开通方式。
6. **履约与商品**：3PL 询价签约；首批 10 个 SKU 打样，备齐证书（GCC / Prop 65 / 食品接触声明等，满足 CPSC 电子报关要求）。
7. **uxapp 手动验证**：在微信开发者工具里关掉 urlCheck、配置 apiBase，用真机验证；用多端框架打一个 Android 包。步骤写在 uxapp `Docs/buyer-api-integration.md`。
8. **安全**：在 Roo 界面重置口令（11-29 会话用过口令）；更换 Passport admin 口令（11-27 曾出现在工具输出中）。
9. **中国站登录（C2-1 / C2-2 已实现，2026-12-02）**：阿里云短信——AccessKey、短信签名与验证码模板须审核通过（模板编码填 `shop.biz.connections.aliyun-sms-main.settings.templates`，见 `docs/runbook/cn-aliyun-sms.md`），之后在中国站 staging 真发一条；微信登录——小程序、公众号（服务号）、App 的 AppID 与 AppSecret（环境变量 `WECHAT_*`，见 `docs/runbook/cn-wechat-login.md`），小程序须在微信开放平台绑定才有 unionid（否则各端账号按 openid 各自识别），手机号快速验证组件按次收费需在小程序后台开通；人机验证提供方（阿里云 / 腾讯验证码）推后再定。
10. **中国站微信支付（C3-1b 接入包已实现，2026-12-03）**：微信支付**直连**商户号并与小程序 / 公众号 AppID 绑定；商户 API 证书序列号与私钥、APIv3 密钥、微信支付公钥与公钥 ID（放 secrets，见 `docs/runbook/cn-wechatpay.md`）。到位后在中国站 staging 做真实商户小额验证（每笔 ≤ 0.10 元、逐笔确认、立即退款）。**网页端要办的事统一看“需要你本人做的事”第 4 条**；小程序 AppID 也要与商户号绑定。
11. **中国站支付宝（C3-2 已实现，2026-12-03）**：支付宝开放平台应用（签约电脑 / 手机网站支付，公钥模式 RSA2）的 AppID、应用私钥、支付宝公钥、卖家 ID（放 secrets，见 `docs/runbook/cn-alipay.md`）；设计验收要先在支付宝**沙箱**跑通 授权 → 支付 → 通知 → 部分 / 全额退款 → 次日对账，需要你的开放平台账号开沙箱应用。之后同微信支付在中国站 staging 做真实小额验证。**要办的事统一看“需要你本人做的事”第 4 条**。
12. **中国站快递鸟（C3-3a 已实现，2026-12-03）**：快递鸟账号（用户 ID、ApiKey，开通电子面单与轨迹推送）；顺丰月结卡号，备用中通 / 圆通的电子面单客户号与密码（网点开通、充值单号）；放 secrets，见 `docs/runbook/cn-kdniao.md`。推送地址在快递鸟后台填写。**要办的事统一看“需要你本人做的事”第 29 条“中国站物流与快递鸟”**。
13. **中国站小程序发货信息（C3-3d 已实现，2026-12-03）**：在小程序后台开通“发货信息管理服务”；用 get_delivery_list 核对快递公司编码后填 `WECHATPAY_EXPRESS_CODES`（如 `SF=SF,ZTO=ZTO`）；小程序 AppSecret 与登录用的不同时另配 `WECHATPAY_MP_APP_SECRET_REF`。见 `docs/runbook/cn-wechatpay.md`。
14. **中国站价内含税（C3-4a 已实现，2026-12-03，上线阻塞）**：用户 2026-12-12 确认是**小规模纳税人**（cn-#62）：按财政部 税务总局公告 2026 年第 10 号，2027-12-31 前依 3% 减按 1%，税率表各编码与 `SHIPPING` 都填 `0.01`；**2028-01-01 起若无延续公告，改回 `0.03`**。还要会计给出各类目的 19 位税收分类编码、运费编码 `invoice.freight-tax-code`，并确认起征点（月 10 万 / 季 30 万）以下是否开免税发票。在类目上填税码、在后台运行参数 `tax.cn-inclusive.rates` 填税率表（空表时中国站商品不能上架与结算）。见 `docs/runbook/cn-tax-invoice.md`。
15. **中国站电子发票（C3-4b 渠道与诺诺包、C3-4c 开票流程已实现，2026-12-03）**：注册诺诺开放平台自用型应用（appKey / appSecret 放 secrets）、销方税号授权给诺诺、定开票员；给我沙箱 appKey / appSecret 联调开票与查询；请会计给出运费的税收分类编码（后台运行参数 `invoice.freight-tax-code`，没配时含运费的子单开票失败待重试）。诺诺不支持自动红冲，退款后由运营在诺诺后台红冲再回填（runbook“开票处理”）；cn-#39 请复核。见 `docs/runbook/cn-tax-invoice.md`。
16. **中国站售后金额阈值（C4-1a，2026-12-03）**：售后金额阈值（运行参数 `aftersale.returnless-threshold` 免退货仅退款、`aftersale.fast-refund-max` 极速退款、`aftersale.inr-auto-max` 未收到货自动退款、`aftersale.return-label-fee-estimate` 退货面单费估算）的缺省数值按美元定，中国站上线前请运营按人民币重设；七天无理由与签收后 10 天自动确认已由 site-init 写好（`SITE_RETURN_WINDOW_DAYS`、`SITE_AUTO_CONFIRM_AFTER_DELIVERED` 可覆盖）。

## staging 全量走查、Passport 登录与后台 UX 改造（2026-11-27～29）

- **走查**：场景清单 [`docs/uat/full-walk-2026-11-27.md`](uat/full-walk-2026-11-27.md)，按各预置角色走完全部章节（含 B2B），后台员工登录已切到 Passport（staging 的 `~/.config/yuanyuan/staging.local.env`：`STAFF_AUTH_MODE=PASSPORT`、`PASSPORT_CATALOG_SYNC=true`）。走查账号 14 个（walk-*，凭据在本机与 vs 的 `~/.config/yuanyuan/staging-walk-staff.json`，0600）。脚本登录助手：Python `scripts/lib/passport_login.py`，浏览器 `~/.cache/shop-walk/lib.mjs`（经 m2 的 SOCKS 代理，本机网络拦截 *.vsmall.cc）。
- **修复已合并**：#199–#203、#205–#214（变更 5-#787–#796）；后台 UI / UX 改造 #215（5-#797–#801：不手写 JSON、1440×900 一屏可用、页头 / 筛选 / 操作列 / 状态统一、编码转中文）；菜单按角色与频率分五区、PASSPORT 模式员工与角色只读视图 #216（5-#802、#803）。
- **staging 当前**：`bbc9173c`（#216 合并后部署）。`530cd012` 上的基线：冒烟 20 / 20、合成流量通过、B2B 步 2 16 / 16、采购商 12 / 12、步 3 20 / 20、步 4 21 / 21（3 项按环境跳过：backend_down、ip_probe、ai_review），后台 91 页截图 89 页不超过一屏（工作台、B2B 报表按设计可滚动）、无横向溢出。预置角色新权限（agent:inbox / inbox-all、review:reply、voucher:redeem）已在 Passport 生效并用走查账号核对。
- **5 个 B2B 叶子类目已补齐**（2026-11-28，staging 后台）：税码 `txcd_99999999`、默认退货 30 天卖家付运费、备货 1 天；Beauty & personal care 标 PROP65，Party supplies 标 CHILDREN。
- **工具**（本机，不入库）：`~/.cache/shop-walk/ux-local.mjs`（逐页截图；带 `DIST=` 时用本地构建替换 staging 后台页面文件，用于合并前看效果；跨进程锁）、`baseline.sh`（staging 全套基线）、`flag_set.py`（staging 开关读写）、`gate-chain.sh` / `union-merge.py`（依次变基门禁、文案与设计变更表冲突两边保留）。
- **请用户留意**：Passport admin 口令曾在工具输出中出现，建议更换；走查结束后可删 `~/.config/yuanyuan/passport-admin/`。Stella 的 Passport 激活邮件因 Passport 未配发信待发（用户 2026-11-27：先放着）。
- **已知未做**：只读员工表不区分应急账号（要改接口字段）；Passport 里新建的角色不出现在本应用角色页（只列本地冻结的角色表）；运维脚本 init-data / recon-fixups / cleanup 与 chat_walk / browser_walk 仍走本地登录（2026-12-01 核对：生产缺省 `STAFF_AUTH_MODE=LOCAL`，不卡上线；**生产数据初始化须在切 Passport 之前做完**，切换后本地登录只认应急账号、每次发告警邮件）；提示词 v2 上 AI 前须真实模型重跑评测；`app_member` 计数器滞后若再出现按 Passport runbook 处理。

## dev 模拟服务与 staging 迁到 vs（2026-11-22，platform-spi #920）

用户决定把 dev 的九个模拟服务（compose 项目 `shop-mocks`）与 staging 整套迁到服务器 vs（Tailscale 名 `vs.lykoi-qilin.ts.net`，ssh 别名 `vs-ts`），运维、地址与回退见 [`docs/runbook/vs-server.md`](runbook/vs-server.md)。

- **staging 地址**：买家站 http://vs.lykoi-qilin.ts.net:9000、管理后台 :9001；版本记录在 vs 的 `~/.config/yuanyuan/staging.releases`（开发机上的同名文件停在 4f83eecd）。staging 的运维脚本经 `scripts/deploy-remote.sh staging run|exec …` 在 vs 上执行。
- **dev 的模拟服务**：后端经 `http://vs.lykoi-qilin.ts.net:121xx` 访问；开发机浏览器与脚本经 launchd 端口转发仍用 `localhost:12111–12119`。迁移后 paypal-mock 状态保留（迁移到合并部署之间新产生的 dev PayPal 模拟交易不在 vs 上，对账可能出现 LOCAL_ONLY），其余模拟服务状态重置。
- **迁移后 dev 验证（dev `757ac23`，2026-11-23～24）**：`gap_flows.py` 75 / 75、`reverse_flows.py` 46 / 46、`supply_cj` 22 / 22、`oversell.py` 8 / 8（门禁锁内跑）；`payment_flows.py` 两次 53 / 54，失败项都是 RTS「买家收到退回通知」——邮件已发出（Mailpit 可见退款与退回两封），比脚本检查晚约一分钟，脚本改为轮询等待（PR yangdy-buji/shopping#163，判定不变）后 `--only RTS` 6 / 6。staging 在 vs 上冒烟 14 / 14。日志 `~/.cache/shop-spi/logs/vs-*-757ac23*.log`、`rts-mailwait.log`、`wave-end/oversell-757ac23a-locked.log`（本机，不入库）。
- **staging 接真实测试环境（2026-12-05）**：Stripe 独立沙盒、PayPal 独立沙箱应用、EasyPost 与 dev 共用测试 key，回调都走 `hooks-staging.vsmall.cc`；staging 的 `tax.stripe` 同时打开。复验：4242、3DS 通过 / 失败、Stripe Tax 提交、EasyPost 自动打单与轨迹 webhook 通过；PayPal 沙箱买家批准付款（12-06，订单待发货、webhook 200）全部通过。部署脚本对已切到 https 的服务不再启动模拟服务（PR #311），dev 与 staging 的 stripe / paypal / easypost 三个模拟服务容器 12-05 已删（paypal-mock 数据卷保留，切回用）。ID 与回退见三份 runbook。
- **回退**：vs 宕机时 `deploy/launchd/install-mocks-tunnel.sh --remove` 后 `echo MOCKS_HOST=local >> ~/.config/yuanyuan/dev.local.env` 再部署 dev。
- **留作回退、待删**：开发机的 `shop-staging_*` 五个卷与停用的 `shop-staging-*` 容器、`shop_paypal-mock-data` 卷——staging 在 vs 上稳定 3 天（2026-11-26，用户 2026-11-23 定）后由总控确认删除。
- **需要用户留意**：`~/.ssh/config` 的别名 `vs` 指向局域网 IP（DHCP），自动化一律用 `vs-ts`；建议给 vs 做 DHCP 保留或把 `vs` 也改成 Tailscale 名。staging.secrets 里的 `PASSPORT_REDIRECT_URI` / `PASSPORT_POST_LOGOUT_REDIRECT_URI` 仍是 localhost（当前 LOCAL 模式不用）；staging 切 Passport 时改成 vs 地址并在 Passport 登记。

## B2B 贸易站（VoyageSeek）（2026-11-25）

进度入口 [`docs/plans/b2b-voyageseek.md`](plans/b2b-voyageseek.md)，设计 22 页，变更 [`docs/design-changes/b2b.md`](design-changes/b2b.md)。

- **步 1（商品与发布）完成**：PR #165–#169、#173–#179；staging 与预览站验收通过，后台页面在 dev `e79a0f61` 复验通过，记录 [`docs/demos/b2b-step1/README.md`](demos/b2b-step1/README.md)。dev 的开关 `b2b.site-publish` 关着（dev 没配 R2）；staging 打开。
- **步 2–4（询盘与商机、人工聊天、AI 接待）完成**：PR #182（共用代码）、#184（步 2）、#185（步 3）、#186（步 4）、#187（采购商页、按 IP 的 AI 上限、终审收尾）。dev `5e0729fa` 上最后一轮演示：步 2 16 / 16、步 3 20 / 20、步 4 20 通过 + 1 项跳过（复核拦下在 mock 下触发不了，由自动化用例覆盖）、采购商 12 / 12，浏览器走查 4 种组合 + 后台 0 问题，记录 `docs/demos/b2b-step2|3|4/`。站点分支 `b2b`（预览站已更新，未接后端时自动退回邮件流程）；站点 `master` 未动。开关 `b2b.inquiry`、`b2b.account`、`chat.enabled`、`chat.ai`、`chat.translate` 在 dev、staging 都关着。真实模型评测（`5e0729fa`，用户同意花费，三次约 $0.55）**达标**：回答 55 / 55、复核漏判 0 / 103、误判 1 / 36、总结 12 / 12、翻译 13 / 13，首次未达标的经过见 `docs/demos/b2b-step4/eval.md`。staging 已部署 `5e0729fa`（迁移到 `V202612229509`，启动后 ERROR 0，B2B 与聊天开关全关，`/api/b2b` 未接通）。
- **没有验证的**：真实模型走 dev / staging 部署环境（只在评测进程里跑过）；预览站 → Function → staging 后端整条链路（要 Tunnel、Pages 预览变量，办法见 `docs/runbook/b2b-api.md`，用本机 `wrangler pages dev` + dev 后端代替验过）；真实发信（SPF / DKIM）；真实 Turnstile 的后端校验（站点侧用公开测试 key 验过）；`deploy-prod.sh --profile b2b` 真实部署；Safari / Firefox / iOS 真机；Word / Excel 原生附件。
- **步 2–4 请用户确认**：2026-11-26 已按主流做法逐项定稿（b2b-#41）；剩下 `chat.ai` 开启等用户（2026-12-12 已决定，见上方 A6：随 B2B 正式上线打开，先只建议、人工确认两周），#15 起订量与定制说明上站、#19 下架自动 301 与后台跳转管理已做（b2b-#42；站点改动只推了预览分支 b2b，推 master 前问用户；商品编辑页“定制服务”“起订量”两处说明已改为“填了就显示在站点商品页，空着不显示”（`c40ee11c4`），用户 2026-12-14 确认按此）。
- **步 2–4 需要用户提供**：业务员与主管账号（没有主管时新询盘通知走运营邮箱）、营业时间与时区、发信服务与域名验证、Turnstile 站点、Cloudflare Tunnel 与 Pages 变量、知识库文章审核发布（现在 0 篇已发布，AI 只有商品目录可答）、`chat.ai.blocked-terms` 里的供应商名称。
- **2026-11-26 跟进**（PR #190）：业务员 Stella（cmo@voyageseekllc.com，B2B 业务员）已在 dev 与 staging 建号，聊天营业时间美东周一至周五 9:00–17:00；初始口令在本机 `~/.config/yuanyuan/stella-{dev,staging}.txt`（0600），首次登录改口令并绑定 TOTP。知识库新增 10 篇（`scripts/b2b/kb_articles.json`、`kb_seed.py`，来源对照 `docs/b2b/kb-sources.md`），dev 已发布全部 19 篇；staging 只有原 9 篇。B2B 发信可选经 xs 的 `EmailNotificationPort`（b2b-#40，Pandora Starter + Nacos，runbook `b2b-api.md` 第 8 节）：dev 实测 RPC 打通，xs 返回 `DOMAIN_NOT_CONFIGURED`——**xs 服务端还没配 voyageseekllc.com 的 Resend 密钥（`RESEND_VOYAGESEEKLLC_KEY`）**，配好前真实邮件发不出；dev 已切回 Mailpit。SAR 已升级（2026-11-26，atlas-mw 分支 `fix/sar-dependency-cves` 8294439：netty 4.1.137、jackson 2.21.7、guava 33.7.2、httpcore5 5.4.3；trivy HIGH+ 42 → 1，剩 nacos-client 3.2.4 内部 shaded 的 guava 33.5.0-android，nacos 3.3.0 也未升级，等上游），本机与 vs 的 `~/.pandora/mw.sar` 已换（旧版备份 `mw.sar.bak.20261126030852`），清单 `deploy/pandora/manifest.sha256` 已更新；**atlas-mw 分支合入 master 待用户**（自动权限不允许我推 master）。xs 实例在 m2 上、用自己的 SAR，同样需要换新 SAR 后重启。生产共用这个 xs 实例（用户 2026-11-26 确认）。Nacos 口令在本地测试中出现过（对话记录与 `~/logs/nacos`、`~/logs/mw`、`~/nacos` 调试残留），建议更换并删除这些目录。
- **2026-11-26 预发验收**（用户：先在预发跑通全部场景再考虑线上）：staging 经 Cloudflare Tunnel `b2b-api-staging.vsmall.cc` 接到预览站，B2B 步 2–4、采购商、站点发布、浏览器走查（人工与 AI）、后端断开与零售合成流量全部通过，记录 `docs/uat/staging-acceptance-2026-11-26.md`；修了中文 AI 回答误判（#196）。staging 现在开着 `agent.ai`、`chat.ai`、`chat.enabled`、`b2b.inquiry`、`b2b.account`，用真实 Claude API 与 Turnstile 测试 key。官网暂不切到 staging（用户选择），仍是旧站。
- **已知小问题**：演示中出现过一次坐席台事件流在 Redis 超时时回 500——聊天自己的 Redis 调用已改为后台订阅加轮询兜底、响应已开始时不再写错误体（#187）；这一次的超时来自 Spring Session 保存会话（平台共用，Redis 抖动时任何接口都会），页面会自动重连或改轮询，没有另改。后台在 390 宽度下拥挤（采购商、报表、坐席台，与后台其他页同源）留作后续，后台按桌面使用。站点询盘表单的必填星号单独占一行是原有样式，没有改（视觉不变）。联系人资料差异里别人写的邮箱见下方“请用户确认”。
- **AI 经 Octopus（2026-12-01，ao-#8）**：dev 与 staging 的 B2B AI（2b）已改经 Octopus。启用方式是 Pandora RPC，Nacos 命名空间 `staging`，Claude 只在 vs 上执行；零售（2c）仍直连。B2B 步 4 演示与真实模型评测经 Octopus 都已通过，记录在 `docs/demos/b2b-step4-octopus/`。staging 观察到 2026-12-08，看复核超时和 `AGT_AI_UNAVAILABLE`。回退：secrets 写 `AI_PROVIDER_2B=claude` 后重跑部署。生产（prod.env）未切。同日在预览站 `b2b.voyageseek.pages.dev` 用浏览器实测 AI 接待（预览站的 AI 聊天自 11-26 起一直开着）：英文问 VS-GC-101 能否印 Logo，回答正确引用编号并提示起订量待确认，回答与复核两次调用都是 `provider=octopus`、结果 OK，与 vs 上 Octopus 日志一致。同日 staging 知识库补到与 dev 相同的 19 篇（`kb_seed.py seed` + `publish --all-drafts` 发布 10 篇 kb-*；站点的 site-note 另有一份未发布的新草稿，没动），预览站中文问付款方式，AI 按 kb-payment 回答（T/T 或 PayPal、生产前付定金、发货前付尾款），经 Octopus。官网（旧静态站，Pages 部署 `d0c52b34`，源码站点仓库 `3acc1eb`）加「内测中、即将开放」横幅：站点分支 `site/beta-banner`（`072b703`，已推 github，没进 master），用户确认文案后 2026-12-01 发到官网（Pages 生产部署 `d96c8d03`，直接上传；回滚到 `d0c52b34` 即去掉横幅；换成新站时横幅随旧站一起下线）；发布用 `wrangler pages deploy <目录> --branch master`，要在不含 `functions/` 的目录执行（否则会带上新站的 Function）。
- **迁移号**：B2B 已用到 `V202612229509`，新迁移须更大（Flyway 没开乱序）。
- **请用户确认**：①b2b-#10 翻译草稿不走 `PUBLIC_CONTENT`；②b2b-#14 Cloudflare 套餐（查不到，按 Free 每月 500 次构建设防）；③b2b-#15 后台能填而站点不显示的内容（定制说明、起订量数字、首页方块与场景卡文案写死）；④b2b-#16 正式用单独的桶 `voyageseek-site-prod`；⑤b2b-#18 业务员发布商品后 5 分钟自动上站，`b2b:publish` 不把关；⑥b2b-#19 改名走重定向步 1 没有写入入口。
- **上线前要做（步 5）**：建生产桶、令牌、Pages 生产变量与 `master` hook；推站点 `master`（先问用户）；`prod.secrets` 配 `B2B_SITE_*` 与 hook；部署 `--profile b2b`；真实模型跑翻译评测。
- **vs 上镜像构建解析不到 `repo.yangdy.com`（已修，2026-11-24，platform-spi #928）**：不是网络断了，是虚拟机的 dnsmasq 把 IPv6 的 NXDOMAIN 缓存成整个名字不存在。用户同意后在 vs 的 Colima 虚拟机加了 dnsmasq 记录，staging 已部署 `ee43397b`（2026-11-24，冒烟通过、三个应用容器启动后无 ERROR）；虚拟机重建后要重加，办法见 [`docs/runbook/vs-server.md`](runbook/vs-server.md) 第 2 节。
- **遗留**：站点仓库公开前要清 Git 历史里的 1688 链接（`SEASONAL_SOURCES.md`，现在私有、不上线）；Gogs 上的站点仓库落后；staging 后台新建的 5 个 B2B 叶子类目已于 2026-11-28 补齐（见上方走查一节）。

## 平台 SPI 计划进度（`docs/plans/platform-spi-master.md`）

任务状态以 [`docs/plans/platform-spi-master.md`](plans/platform-spi-master.md) 各任务标题的「已完成」标记为准；设计变更 `docs/design-changes/platform-spi.md`；bmf 的改动见 `~/works/bmf/CHANGELOG.md`。

**已完成 58 / 58**（范围：SPI 与业务身份、波次 2、M 泳道、网关、K / S / X / G 子系统、N1–N3、AI1）。2026-11-22 收尾：货源契约升 1.1（`WALLET_STATEMENT`，用户批准改两条断言，#914）、AI1 动作 21 `supply.claim.submit` 接入（#915–#917），同一 PR #157：

| 泳道 | 完成 / 总数 | 任务 |
| --- | --- | --- |
| A 业务身份 | 10 / 10 | A1、A2、A3、A3b、A4、A5、A6、A7、A8、A9 |
| B bmf | 6 / 6 | B1–B6（bmf 1.2.0） |
| C 网关 | 2 / 2 | C1、C2 |
| 波次 2 运行时 | 6 / 6 | R1–R6 |
| M 渠道迁移 | 6 / 6 | M1–M5、MC 已完成（MC：PR #149，2026-11-21 用户决定不等 staging 一周，删除支付旧实现与开关） |
| K 流量分析 | 4 / 4 | K1–K4 |
| S 供应链 | 10 / 10 | S1–S10（S7、S9 合并于 PR #153） |
| X 智能选品 | 4 / 4 | X1–X4 |
| G 引流 | 5 / 5 | G1、G1b、G2、G3、G4 |
| N AI 底座 | 4 / 4 | N1、N2、AGW（选品与引流接入动作网关）、N3 |
| AI1 | 1 / 1 | AI1（PR #145、#148） |

不计入：波次 0 准备（P1–P4 已完成，P5 是你的外部确认，见三节）、门禁改进 GATE3（已完成，PR #121）、GATE4（已完成，PR #152）、补充卡 S3c（已完成，PR #123，只在 wave4）。**不在本期范围**：AI2、AI3（上线后运行满 30 天起，需要真实运行数据）；Z1–Z3（二期设计，只出设计不编码）。

**12/8 评估点（2026-12-14 补记结论）**：不需要逐卡判定。wave5 各卡（M1–M5、MC）在 11-21～11-22 已全部合并，早于 12/8 评估点与 12/11 合并截止，没有推迟或整项退回旧实现的卡；支付按接入包上线（MC 已删旧实现）。

**剩余任务**

| 任务 | 状态 | 卡在什么 | 谁来推进 |
| --- | --- | --- | --- |
| M5 staging 运行一周 | 进行中（12/11–12/17） | staging `f6dda686`（12-11 部署）；每天按一节「staging 观察项」记录（MC 后只有接入包一条路径，第 ⑧ 项切换演练取消）。12-14 第一次记录见该节 | 总控 |

## 一、平台 SPI 剩余事项（按类）

各条后面括号是来源任务与设计变更号；原文与上下文见归档对应任务条目。

### 待账号到位后复演（复演前只记「对模拟服务 / 桩通过」）

- **Stripe 测试 key**：M5 支付按 `docs/runbook/stripe-test-mode.md` 复演，只跑接入包一遍（MC 后没有切回开关；归档：M5）；同时做日对账、3DS 回归、PAYMENT_ACTION_REQUIRED 真实复跑（见四节）。
- **PayPal 沙箱凭证**（2026-12-03 已到位，dev 已切换）：下单、批准、capture、手续费、部分退款与 capture / 退款 webhook（经 `hooks-dev.vsmall.cc`，验签通过）已在 dev 用沙箱验证，结算页 JS SDK 按钮正常（`docs/runbook/paypal-test-mode.md`「当前状态」）。争议已核实（12-03）：INQUIRY 阶段 PayPal 冻结争议金额、问询期间退款照常、升级后拒付冻结与退款拦截正确；提交证据发现多条证据须带 item_id，接入包已改为只发一条（5-#106、#117）。Transaction Search 12-04 已开（用户登录开发者后台），事件码已核实；UTC 12-04 整日对账真实收款、手续费、退款全部对平；拒付结案用沙箱 adjudicate 核实，发现 PayPal 索赔期只冻结、结案才扣回并收 $15 争议费，记账与对账已按结案修正（5-#807），CAPTURE.REVERSED 忽略无副作用。修复（PR #295）12-05 在 dev 用新拒付复验通过。剩：退款 PENDING / FAILED 异步推送（沙箱造不出，留到 Live）；dev 已打开 `payment.reconcile.paypal`（12-05），见三节 P1。
- **EasyPost 测试 key**（2026-12-03 已到位，dev 已切换，**接入场景已全部验证**）：自动打单、出库、作废、合并面单、交接单（USPS ScanForm）、预付退货面单（is_return）、预付面单改自寄、买家自寄跟踪、webhook 轨迹到签收与验签、退回原因取值都已在 dev 用真实测试接口验证；**地址校验已切到 EasyPost**（dev `ADDRESS_VERIFIER=easypost`，与生产一致：真实地址给标准化建议、编造地址不可投递、PO Box 识别）。测试模式验证不了退费完成（`refund.successful`）与运费调整（`shipment.invoice.updated`）两类回调，生产首批面单后核对。明细见 `docs/runbook/easypost-test-mode.md`「当前状态」（归档：M3）。
- **Claude API key 与预算**（runbook `docs/runbook/claude-api.md`「复演」）：①N1 dev 真实 key、预算 5 美元，结构化输出与批量各一次，核对审计费用与 Console 用量（归档：N1）；②N3 dev 打开 `agent.daily-digest`、`agent.daily-digest.ai` 与 `agent.ai`，看一封真实解读邮件，核对数字与后台工作台一致（归档：N3）；③X1 网页搜索来源跑一次（Haiku 5.5 基础版网页搜索不可用时把 `selection.websearch.model-tier` 改 STANDARD）（归档：X1）。
- **YouTube Data API key**：Google Cloud 建项目、开 YouTube Data API v3、建 API key，写进 secrets 文件 `SHOP_SECRET_<环境>_YOUTUBE_API_KEY` 并设 `YOUTUBE_BASE_URL` 为官方地址，dev 跑一次采集核对配额与数据（每日采集 verify 约 1,010 单位 / 天）（归档：X1）。
- **PostHog 项目**：按 `docs/runbook/posthog.md`「复演」（归档：K2；配置见二节）。
- **Ayrshare / Zernio 账号**（归档：G3）：
  - **对模拟服务通过，待 Ayrshare / Zernio 账号到位后复演**：①开通 Ayrshare Premium 与 Zernio，secrets 文件放 `SHOP_SECRET_<环境>_PUBLISH_AYRSHARE_API_KEY`、`SHOP_SECRET_<环境>_PUBLISH_ZERNIO_API_KEY`，把 `AYRSHARE_BASE_URL` / `AYRSHARE_CONNECT_URL` / `ZERNIO_BASE_URL` **显式设成官方地址**（不能留空：compose 用 `${VAR:-默认}`，变量为空时回落到 mock 地址；官方地址见 compose.yaml 注释）、`*_API_KEY_REF=secret:<环境>/publish/<服务>/api-key`、`ZERNIO_PROFILE_ID`；②Pinterest、Instagram、Facebook、TikTok 测试账号在两家各连接一次，后台「同步授权状态」；③在 dev 各发一条，核对回执、链接与次日指标；④**先核对**（模拟服务按假设实现）：Ayrshare 重复 idempotencyKey 的返回码与 `/history` 是否带回 notes（包的先查后发依赖它）、`tikTokOptions` 草稿字段、Premium 档 `/user` 能否列账号；Zernio Pinterest 的 board 选择与 `platformSpecificData` 链接字段；⑤上线前两周主备对比试用（同一批帖子分别经两家发，比较成功率、TikTok 是否直接公开、图片比例处理、状态与指标），再定主备顺序（`application.yml` 的 `publish.providers` 顺序）。
- **CJ 沙箱账号**（归档：S5；runbook `docs/runbook/cj-sandbox.md`）：
  - **待 CJ 沙箱账号到位后复演（用户待办）**：开通 CJ 沙箱账号 1 个（dev）、预发与生产各 1 个正式账号（每个 webhook 主题只能登记一个回调，预发账号每月需一笔小额交易防 `1600014` 停用）；复演步骤见 runbook，顺带实测 DISPUTE status 写法、ORDER 报文的 orderStatus 与订单 id 变化时是否带原 id、LOGISTIC 换运单号时是否带旧号、重复单号 `1603003` 的回显形态、`order/list` 能否按 orderNumber 查、缺货拦截的原因码。复演前只记「对 cj-mock 通过」。
  - 同时复演 X3 一键上架第 ③ 步之后（审核、绑定、设价、上架、买家站搜到）：dev 上 cj-mock 图片地址不可抓取，需 cj-mock 提供可抓取图片或用 CJ 沙箱（归档：X3、AGW）。
- **Google Merchant Center**：feed 登记后按 wave3 K4 卡复演诊断页错误与警告数并记在这里；复演前只记「本地校验通过」（归档：K4；操作见三节 P1 Merchant Center 一行）。
- **波次末四个演示（2026-11-21，dev，日志 `~/.cache/shop-spi/logs/wave-end/`）**：`fc5d320`（AGW 合并后）上 `gap_flows.py --fast-label` **75 / 75**、`reverse_flows.py --fast-label` **46 / 46**、`payment_flows.py --fast-label` **54 / 54**；`a85ef04` 上 `oversell.py` **8 / 8**（该脚本不接受 `--fast-label`；门禁重段并行时 dev 后台接口 30 秒超时两次，改为经 `scripts/lib/gate-lock-wait.sh` 取门禁锁后跑，门禁会让行）。
- **dev 补跑（已完成，2026-12-01）**：`iteration-3.py --fast-label` **70 / 70**、`iteration-5/paypal.py` **22 / 22**（dev `90cddd58`，PayPal 仍只对模拟服务验证；日志 `~/.cache/shop-spi/tmp/handoff-1201/`）。旧演示脚本缺省的 TOTP 文件 `frontend/buyer-web/.e2e-auth/admin-totp` 已不在主仓库，跑时加 `--totp-file ~/.config/yuanyuan/dev-admin-totp`。
- **MC 清理支付旧实现**（2026-11-21，PR #149，设计变更 platform-spi #891–#896）：用户 2026-11-21 决定不等 staging 一周（依据 dev `fc5d320` 上 payment 54 / 54、gap 75 / 75、reverse 46 / 46；上线前出问题用回退 PR 或热修）。删除 `channel/channel-payment-legacy`、`@LegacyImpl`、`PaymentCutoverConsistencyCheck`，`PaymentCutoverRouter` 改为 `PaymentProviderRegistry`；开关 `spi.cutover.payment` 由迁移 `V202612229406` 标已停用（不删行、enabled 保持 1）。依赖树与 `shop-app.jar` 中 stripe-java 为 0，只在 `/app/plugins/payment-stripe-*/lib/`。runbook「支付切回旧实现」改为「支付接入包异常」。**dev 核对（`84bdb9b`，2026-11-22）**：web 启动日志 `payment-stripe`、`payment-paypal` active；镜像里 stripe-java 只在 `/app/plugins/payment-stripe-*/lib/`（`/app` 其余位置 0 个）；`scripts/demo/e2e/payment_flows.py --fast-label` **54 / 54**（日志 `~/.cache/shop-spi/logs/mc-payment_flows-84bdb9b.log`）。未在 dev 复跑：`iteration-5/paypal.py`、`iteration-3.py`、gap / reverse（OTP 限频，随下一次演示补）。
- **S7 dev 核对（`4d1db83`，2026-11-22，脚本 `~/.cache/shop-spi/tmp/S7/devcheck_s7.py --fast-label`，复用 `scripts/demo/platform-spi/supply_cj.py`，日志 `~/.cache/shop-spi/logs/s7-devcheck-4d1db83.log`）**：34 项中 33 项通过。另一项是脚本自身的比较写法问题：全库借贷差额实际为 0.00，脚本拿它和字符串 "0" 比较判了不通过，不是缺陷。
  - CJ 直发单全链路：cj-mock，预充值；采购单 PO2124442219760828418 受理、已发货，实付 10.48。
  - 开关部署后缺省关闭时：采购实付暂存 1 行（payment_mode = PREPAID_WALLET），直发包裹 PK2124442450363662338 暂存、未配对，没有 COGS 凭证；此时调补记接口返回 409。
  - 后台打开 `settlement.dropship-cost` 后补记：1 张凭证 JN2124442601329242114，借 DROPSHIP_COGS 10.48、贷 SUPPLIER_PREPAID 10.48，等于采购单实付。再补一次不重复，补记后待配对包裹为 0。
  - 试算平衡：全库每张凭证借贷平衡、合计差额 0.00；科目余额报表 balanced = true。
  - **dev 上 `settlement.dropship-cost` 按决定保持 1**；`inventory.supplier-warehouse`、`supply.enabled`、`supply.po.submit`、`supply.sync`、`supply.handoff` 原已打开，未改。部署前已发货的直发单没有暂存，永远没有成本凭证（platform-spi #903④）。S9 的 `supply.claims`、`supply.wallet-recon` 在 dev 未打开。
- **S11 dev 核对（`908eec85`，2026-11-24，PR yangdy-buji/shopping#170，脚本 `~/.cache/shop-spi/tmp/S11/devcheck_s11.py --fast-label`，日志 `~/.cache/shop-spi/logs/s11-devcheck-908eec85.log`）**：66 项中 61 项通过；另 5 项是脚本把小数按字符串比较（3.100000 与 3.1000），脚本已改，5 项按数值对同一批数据重核全部相等，不是缺陷。
  - 直发退回发件人：CJ 采购单 PO2125232930236178433 发货后轨迹 refused，没有仓库扫码即建系统售后单并退款 19.55（运费不退）、包裹 RTS_RECEIVED、各仓可售不变、索赔草稿 REFUND 对准原采购单、CLAIM_PENDING 工单 1、自动完成暂停解除。
  - 退货冲回：PO2125233433049341953 实付 10.48（货款 6.20 + 运费 4.28），退 1 件可售：`dropship_item_cost`、RESTORE 流水、`offer_cost` 均为 3.10，凭证 JN2125233679678607361 借 INVENTORY_ASSET 3.10、贷 DROPSHIP_COGS 3.10，没有 SELF_COGS 与盘盈盘亏；全库借贷差额 0，科目余额报表 balanced。
  - 地址原因改址重发（补发由供应商另发、索赔对准原采购单）由 `DropshipFulfillmentIntegrationTest` Order 13 覆盖，未在 dev 走。
  - **dev 自动部署已恢复**（用户 2026-11-24 决定）：本机 runner 由旧仓库重新注册到 `yangdy-buji/shopping`（在线；先取消了积压的旧提交 `c45b5722` 的 deploy-dev，避免 dev 回退；旧注册备份 `~/actions-runner-shopping-backup-20261124`）。核对时 `908eec85` 是手动部署的。`~/.cache/shop-spi/run-gate.sh` 的 MERGE_PR 已改到本仓库，并只合并门禁验证过的那个提交。
  - 观察：部署构建镜像期间 Colima 磁盘冲过高水位，OpenSearch 索引短暂只读（1 条搜索索引写入失败日志，已自动恢复，核对后磁盘 86%）；`TagsRulesSlaIntegrationTest` 第 3 条在门禁里偶发失败一次（标签定义启用后的异步重算落在打标之后，`offer.version` 多 1，连带 3 条；单独跑与第二次门禁均通过）；已修：测试在启用定义后等 ExtDefinitionChanged 的监听器处理完，断言未改。（人为延迟复现：修前 4 条失败、修后 19 / 19）。测试临时目录残留也已修：`SmtpProviderPathTest`（每次约 96M）用完即删，`StubSupportProviderTest` 改建在 `target/`。
- **S9 待 CJ 沙箱账号到位后复演**（PR #153，platform-spi #913）：
  - 索赔创建：`disputes/create` 的字段与 refundType。
  - DISPUTE 推送的状态写法。
  - 余额流水 `wallet/billingHistory` 的路径与字段（现按 cj-mock 约定）。
  - CJ 索赔时限与证据要求：登录 CJ 政策页确认后改 `supply.claim.submit-within`（现缺省 P30D）。
  - 复演前只记「对 cj-mock 通过」。

### staging 观察项（12/11–12/17 每天看一次，记在这里）

- **M5 支付**：
  - **staging 运行一周的观察项**（随 12/11 前后的 staging 部署开始，每天看一次记在这里；MC 后第 ⑧ 项切换演练取消）：①支付成功率与切换前持平、处理中超过 15 分钟的尝试为 0；②`shop.spi.calls{spi="PaymentProvider", outcome!="success"}`、`shop_payment_channel_errors_total` 日计数不升，`shop_channel_breaker_state{channel=~"stripe|paypal"}` 无打开；③webhook 验签失败为 0、事件处理延迟不升；④退款失败或进待办为 0，退款单 `connection_id` 与原交易一致（`refund_order` 与 `pay_transaction` 按 `txn_no` 关联，同模块）；⑤`payment.reconcile` 每天跑完、无新增未解释差异；⑥`spiPlugins` 中两个支付包 UP，metaspace 与线程数不单调上涨；⑦`createPayment`、`confirm` 的 p95 不高于切换前加 100 毫秒；~~⑧周中切换演练一次~~（MC 后没有开关，取消）。
- **M1 消息**：`shop_messaging_send_total{outcome=error|rejected}` 日计数不高于切换前一周；发送日志 FAILED 率不变；staging Mailpit 每天能收到演示邮件；`spiPlugins` 健康检查里 `messaging-smtp` 为 ACTIVE。
- **M4 税**（同 wave5 M4 卡）：staging 的 `tax.stripe` 须打开；`shop_tax_fallback_total{stripe_enabled="true"}` 日计数不高于切换前、`tax_transaction` PENDING 超过 1 小时为 0、`shop_channel_breaker_state{channel="stripe-tax"}` 无打开、计价 p95 不高于切换前 + 50 毫秒。
- **M2 客服工具**（同 wave5 M2 卡）：`open_webhook_inbox` 无新增验签失败（除演示脚本那一条）；`support_tool_call_log` 每日调用量与切换前持平、没有 FAILED。

- **2026-12-14 第一次记录**（staging `f6dda686`，12-11 部署；Prometheus 取近 3 天、库里取 12-11 起；本机 vs 上查）：
  - M5 ②：`PaymentProvider` 非成功调用 77 次，熔断 `stripe` / `paypal` / `stripe-tax` / `easypost*` 全程未打开。其中 **PayPal 72 次是缺陷**：worker 每小时的漏回调兜底拉 `/v1/notifications/webhooks-events?page_size=300`，PayPal 只接受不超过 100，每次 400，兜底从没成功过（修复见下一条 PR）；Stripe 5 次是合成流量造成的（见 ④）。
  - M5 ③④：`payment_webhook_inbox` 4 条都是合成流量自签的 Stripe 事件；`refund_order` 12-11 起 4 张 FAILED（`CHANNEL_PAYMENT_STATE`，每张 130.00，冷静期取消）。原因是 **staging 合成流量自 12-06 起每天失败**：12-05 staging 改接真实 Stripe 沙盒与 EasyPost 测试模式后，`scripts/ops/synthetic-traffic.py` 仍按模拟服务自签 `payment_intent.succeeded`，订单被记为已付但沙盒里的付款意图并没有付款，退款必然失败，脚本在“退款关单”超时中止（GitHub Actions `staging-synthetic` 12-06 起连续失败）。脚本改造见下一条 PR。
  - M5 ⑤：staging 的 `payment.reconcile`、`payment.reconcile.paypal` 都是关的，日对账没有跑（日志 skipped），这一项现在无法观察，见下方“请用户确认”。每日一致性巡检 12-10～12-13 都是零差异（连续 8 天），但合成流量中途失败，这个零差异只说明已有数据一致。
  - M1：`notification_send_log` 32 条全部 SENT，`shop_messaging_send_total` 只有 sent。
  - M4：`tax.stripe` 打开，`tax_transaction` 4 条全部 COMMITTED，`shop_tax_fallback_total` 无增量。
  - M2：`support_tool_call_log`、`open_webhook_inbox` 12-11 起都是 0 条（staging 没有客服工具流量）。
  - 其他：worker 3 天里 10 次 Passport 取令牌超时（`passport.yangdy.com/oauth2/token`，员工对账任务），下一轮自动重试，未见影响。
  - 12-14 跟进：PayPal page_size 改 100（PR #482）；合成流量改走真实 Stripe 沙盒（test_helpers 确认令牌 + 真实 webhook）与 EasyPost 测试模式（等真实轨迹签收），合成仓与收货地址换成能过 EasyPost 地址校验的真实地址（PR #485）。手动对 staging 跑下单、退货、满减加券三个场景：付款、出库、签收、退货退款全部走真实沙盒通过。改造前试跑留下一张打单失败的子单 `S213244723307033805089`（地址校验不过），不影响其他数据。
  - 12-14 用户同意后在 staging 打开 `payment.reconcile`、`payment.reconcile.paypal`（后台功能开关接口，记审计 system:config:update），从下一次日对账起可观察 M5 ⑤。

### 请用户确认（未决定；不回复就按当前实现）

- **N3 日报**（#558、N3-1）：①收件人现按本地角色取持有 `agent:inbox`（或 `*`）的员工；**切换到 Passport 后本地角色表冻结**，须在 sys_config `agent.daily-digest.recipients` 填员工 id 名单；②生产是否打开日报 `agent.daily-digest`，以及 Claude key 到位后是否打开 AI 解读 `agent.daily-digest.ai`（归档：N3）。
- **X2 选品**（#620、#622、X2-4）：建议价上限（「(货源价 + 运费) × 4」与信号里观察到的同类售价中位数取小）；六维的具体公式；一期重点品类 `selection.focus-category-ids`（空 = 不限）（归档：X2）。
- **X3 一键上架合规申报**（#647）：类目要求申报时由运营确认「无需 Prop 65 警示、非危险品、不含电池」，带电或危险品走供应链后台的发品草稿（归档：X3）。
- **X4 复盘**（#660、#663、#664）：供应维 v2 权重（库存 0.35、时效 0.35、历史可靠性 0.30；缺货率 20%、纠纷率 10% 记满扣）与样本下限（近 90 天 10 张采购单）；复盘下架阈值（退货率 15%、纠纷率 5%、至少 5 单才按比率判、连续缺货 14 天）及「长期缺货即使没流量也可建议下架」；命中率口径（观察、驳回的不计；采纳下架后的不评估）（归档：X4）。
- **N2 改商品标题策略**：`product.title.update` 在 `self.vsmall.2c` 上 L1、`perDay = 20` 是起步值（归档：N2）。
- **G3 Ayrshare 档位**：Premium 没有连接链接接口，账号只能在 Ayrshare 后台连接、平台同步状态；够用就保持 Premium，要在我们后台一键授权需升 Business 档（归档：G3）。
- 律师、会计与外部账号类的待办见三节；「请用户确认」的一期旧事项见附录。

### 请总控确认 / 决定（设计变更状态列仍写「请总控确认」）

- **A 泳道**：#15 payment、fulfillment 不能调交易接口做回填（A4 / A5 已按「交易侧传入」实现）；#21 PayPal 预建单不落支付单、无需单独取值；#74 ReviewInvitationDue 要带 bizCode 需给邀评资格表加列，是否做（归档：A3b–A5、A9）。
- **B / 设计快照**：#103 B2 缺省父优先、白名单比规范页宽；#94 四个恢复页里仓库有、主文档没有的补充说明与任务行（清单见 PR #77）是否回写主文档（归档：「遗留 / 需总控决定」）。
- **N1**：#506 ① 运行时给包的 `CallBudget` 仍是 unlimited，预算只在网关执行；统一计量（N1-2）单开卡时在运行时加可选工厂（归档：N1）。
- **M 泳道**：#853 渠道命令不加 bizCode（按站点身份选连接）、#856 运行时加 `registerBreaker`（M5）；#872② 地址校验 4xx 保持「抛不可用、不计熔断」、#879② 三个熔断 / 超时测试搬到 app 后的写法（M3）；#828③④ `TaxPromotionIntegrationTest`、`TaxProviderServiceTest` 改了构造与断言写法（M4）（归档：M3、M4、M5）。
- **K1 现象**（#460）：dev 上同一浏览器首访的几个并发页面请求可能各得到不同的 `yy_aid`（触点记在先下发的 id 上、Cookie 最终是另一个，UTM 订单可能归为 direct）；同意层回写后端是尽力而为，一次核对中「Accept all」后分析同意没有落库（疑似首个页面 XSRF Cookie 未就绪，K2 先同意制下该访客的服务端事件会被放弃）（归档：K2）。

### 已知遗留（不阻塞上线，未排期）

- **给 AI1（已处理）**：收件箱驳回帖子后退回草稿（AI1 #565，新事件 `agent.InboxItemDecided`）；AI 触发器按读到的工具输出设 `taintedInput`（#566）（归档：AGW、N3）。
- **AI1 dev 核对**（2026-11-22）：
  - 第一批（`97e78db`，脚本 `~/.cache/shop-spi/tmp/AI1/devcheck1.py`，日志同目录 `devcheck1-97e78db.log`）13 / 13：迁移 9398 / 9399、策略 8–12、提示词；`cs.classify` 人工提交 L2 自动生效写内部备注，撤销写更正备注；承诺退款被拒（`promise`）；两条 `cs.reply.general` 进收件箱，按角色筛选、批量批准逐条结果，批准后两张工单各一条回复。
  - 第二、三批（`37efcb6`，`devcheck2.py` / `devcheck3.py`，日志 `devcheck2-37efcb6.log`、`devcheck3-37efcb6.log`）15 / 15 通过、2 项跳过：迁移 9410–9413、策略 13–20、提示词；巡检 8 条规则手动跑出 188 条发现（超时工单、畅销品低库存、超时未发货），再跑新增 0；跟价 $48.00 → $49.44 批准生效、撤销恢复 $48.00、超幅度被拒；对账说明（claude-mock）在 L2 自动生效；丢件补救一件进收件箱、批准后生成售后单（`REFUND_ONLY_SHIPPED`，按售后政策进 `WAIT_SELLER_AUDIT`）；促销方案只建议。跳过：转为动作（dev 没有近 30 天货源采购，不出毛利低于底线的发现）、拒付证据（dev 没有待处理拒付）。
  - 开关全部关回原值（`agent.gateway`、`agent.patrol`、`agent.triggers`、`agent.trigger.*` 为 0，`agent.ai` 原本是 1）。dev 收件箱留有 188 条巡检建议（只建议，可在「待我处理 → 巡检发现」忽略）。
- **AI1 遗留**：对账页不显示 AI 差异说明（#583）；巡检「有流量没转化」「差评率异常」缺按商品数据（#586）；真实模型评测待 Claude API key（#569）；`supply.claim.submit` 已接入（2026-11-22，#915–#917，L1：AI 起草、金额取采购实付上限、证据由批准人补；供应商受理前可撤回，受理后不可回滚）；dev 核对（`51953b5`，#919）10 过 2 未过：未过一项是脚本断言位置，另一项是 cj-mock 状态只在内存、部署重启丢单导致批准提交时 CJ 报 NOT_FOUND，提交 → 撤销链路待 CJ 沙箱复演（集成测试已覆盖）；守护测试补齐第二、三批并修正供应链分诊的技能映射（#918）；**需要你决定**：AI1-2 客服回复是否标明 AI 生成（律师，确认前回复一律 L1、以批准人身份发出）、AI1-3 风控订单放行（本期没接，含取消建议）。开关全部默认关：`agent.triggers`、`agent.trigger.<技能>`、`agent.patrol`（另需 `agent.ai`、`agent.gateway`）。
- **供应链**：S10 后台商品页不显示下架原因码（要改 OpenAPI 与前端）、「毛利低于底线也暂停」随 `pricing.adjust`；S6 已交接后不支持部分取消（#372）（直发退回发件人与退货成本冲回已由 S11 补上，platform-spi #921–#926）、K3 单笔毛利不含直发包裹（#903②，需改 analytics）；S5 对账只按一个供应商订单号查（#362）、令牌桶进程内（多副本各算，统一计量卡 R7，#365）、`supply_supplier_order.status` 可能是不在枚举里的 `REPLACED`（S9 读时不要直接 `valueOf`）；S3c 预询后、首次提交前改址不重新询价；S8 看板积压阈值为常量、连接健康统计按包与本实例、发品草稿由运营补全、停用绑定不立即清零虚拟仓；S2 契约金额只支持 USD（#315）；S1 report 账实核对没排除虚拟仓（#302，S7 注意）；A9 买家自寄无面单的存量退货包裹回填不到（按设计）（归档：各任务条目）。
- **选品与引流**：X4 按商品的曝光、详情页访问、加购拿不到（#665）、X4 / X1 未接入 `PostPerformanceApi`（#673 ②）；X3 预览里改价试算的成本表在窄列里竖排显示；X2 合规规则集没有品牌 / IP 词类（以后加在 `CandidateScorer.brandWords`）；G1b 后台素材列表不显示转存状态与重复关系、FAILED 后不自动再试；G3 按篇计费的月度预算未做（等 R7）；G4 ONE_TIME 批量码未做（归档：各任务条目）。
- **运行时与门禁**：R6 / R1 的 #209 其余项（sys_config 配置源、配置留痕与回滚、「每个可下单身份能解析出支付与履约」的整体校验、按 SPI / 按身份停用与灰度）留后续（#279）；R6 近一小时统计是单实例的（#273）；B3 差异（#104：超时换线程后 ThreadLocal 不可见、并发上限只按业务包）；B5 基线文档里「删除 EagleEye / Diamond」未做（#107）；GATE3 pub/sub 不分库（缓存失效广播跨上下文送达，只多清一次本地缓存）（归档：R1、R6、泳道 B、GATE3）。

### 暂不处理（买生产服务器后一次做齐）

- **暂不处理（2026-11-17 用户决定：现阶段只在本机开发验证，验证通过后再买生产服务器与 IP）**：Cloudflare 的站点 A 记录（含 `go`）、SSL/TLS 设置、`www` 按 IP 限流（拟 120 次 / 10 秒，排除 `/_next/`）、源站证书，买服务器后按 `docs/runbook/domains.md` 第 5 节一次做齐；Bot Fight Mode 保持关闭（会拦截 `hooks` 回调）。Cloudflare 已可由总控经 MCP 操作（vsmall.cc 免费版，目前只有邮件记录）。防洪阈值在类生产压测后再定。本机用域名方式访问时 SwitchHosts 方案补上 `go.*` 主机名（`gen-local-certs.sh` 打印的 hosts 行已包含）。

### 上线前要修的缺陷（由 Claude 修，不用你操作）

- ~~美国站：登录超过 15 分钟的买家改不了邮箱、注销不了账号（重新登录时来回跳转）~~：2026-12-23 已修，`login-form.tsx` 在 `reauth=1` 时留在登录页，重新登录成功后再回原页面。

## 二、上线前配置

生产「参数与功能开关」与部署配置的取值。新功能开关默认 0；下表「生产取值」是上线时要设的值，「前提」没满足就保持关闭。**2026-12-24 起**，不涉及第三方、不等律师的 6 个开关（`payment.reconcile`、`analytics.shortlink`、`analytics.attribution`、`analytics.survey`、`agent.assets`、`agent.content-guard`）由生产初始化 `deploy/init/config.sql` 直接打开（只改从未动过的行），不用再手工设；改价与发品“须另一人审核”要有第二名员工才能开，由你定。账号与 webhook 登记的操作步骤见三节对应行。

| 开关 / 参数 | 生产取值 | 前提 / 说明 | 来源 |
| --- | --- | --- | --- |
| `spi.cutover.payment` | 无需配置（MC 已停用，行保留为 1，**不要改成 0**） | 代码不再读取；支付异常按 `docs/runbook/incidents.md`「支付接入包异常」处理（回退 PR 或热修） | M5、MC，三节 P1 |
| `STRIPE_ENVIRONMENT`、`PAYPAL_CONNECTION_ENVIRONMENT`、`EASYPOST_ENVIRONMENT` | `LIVE` | 连接的环境标记（缺省 SANDBOX），不影响请求地址 | M5、M3 |
| `tax.stripe` | 1（随 Stripe Tax 正式账号） | staging 须打开；关闭或停用 `tax-stripe` 包时按备用税率收单 | M4 |
| `tax.registered-states` | **必填已登记州** | 为空时备用税率对所有州照算；邮编前缀表 `tax.fallback.zip-rates` 由财务提供 | 三节 P1 财务、附录 B / D2 |
| `payment.reconcile` | 1 | 拿到真实 key 后打开日对账 | 四节 |
| 价格「护栏设置」全局「触发需审批」、`product.review.require-different-reviewer` | 打开、true | 改价与发品审核须另一人；`selection.listing` 也依赖后者 | 三节 P1 |
| `trade.zero-pay.daily-limit` | 3（按运营需要调整） | 零元单每账号每业务日上限 | 三节 P1 |
| `settlement.dropship-cost` | **1**（迁移缺省 0，生产缺省未改） | 直发成本入账（S7）：打开后直发包裹出库即出 COGS 凭证；打开前已暂存的用 `POST /api/admin/v1/settlement/dropship-costs/backfill`（inventory:opening-balance，理由必填）补记一次；财务录入 CJ 钱包期初余额（借 SUPPLIER_PREPAID） | S7，platform-spi #897–#903 |
| `supply.claims`、`supply.wallet-recon` | **1**（迁移缺省 0） | 供应商索赔提交跟踪、余额流水对账与水位告警（S9）；财务角色已有 `supply:finance`。货源契约 1.1 起流水与对账只对声明 `WALLET_STATEMENT` 的连接（CJ 声明） | S9，platform-spi #904–#914 |
| `supply.claim.submit-within` | CJ 政策确认后的时限（缺省 P30D） | 索赔提交截止 = 售后完成 + 本值；登录 CJ 政策页确认后改（S9-3） | S9，#906 |
| `analytics.shortlink`、`analytics.attribution`、`analytics.survey` | 1 | 上线即可打开，不涉及第三方 | K1、K3 |
| `analytics.touchpoint` | 律师确认前 **0** | 律师确认「第一方触点按退出制」并补好隐私政策披露后再开 | K1，三节 P1 |
| `analytics.posthog`、`analytics.posthog.browser` | 律师确认前 **0** | PostHog 账号与 secrets 到位、律师确认披露 PostHog 后打开；`analytics.posthog.replay` 不开 | K2，三节 P1 |
| `search.merchant-feed` | 上线后 1 | 与 Merchant Center 登记 feed 同时打开；`search.merchant-feed.store-brand` 缺省 `vsmall` | K4，三节 P1 |
| `agent.ai`、`agent.ai.monthly-budget-usd` | key 到位并 dev 复演后 1；预算起步 200 | 关闭时 AI 调用一律返回 AGT_AI_DISABLED；选品子预算 `agent.ai.role-budget.selector` = 120 | N1、X1、X2 |
| `agent.gateway` | 用一键上架、复盘采纳下架、帖子提交审核或 AI1 动作时 **1** | 关闭时一键上架按钮置灰、采纳下架与帖子提交审核提示网关未开启；`agent.suggest-only` 保持 0 | N2、AGW |
| `agent.assets`、`agent.content-guard` | 1 | G2 帖子与选品一键上架上线前必须为 1 | G1 |
| `agent.asset.supplier-default-license` | `["SITE"]`（律师确认前） | 某家供应商协议写明可用于社媒后加 `agent.asset.supplier-license.<供应商 id>` = `["SITE","SOCIAL_ORGANIC"]` | G1 |
| `agent.daily-digest`、`agent.daily-digest.ai` | 待你决定（一节） | Passport 模式须填 `agent.daily-digest.recipients` | N3 |
| `selection.enabled`、`selection.source.websearch` | 按需 | 打开前在后台确认各来源的合规等级再启用；网页搜索每检索式最多 3 次搜索，约 10 美元 / 千次 | X1 |
| `selection.pipeline`、`selection.ai-report` | 按需 | 先确认供应商（`selection.supplier-ids` 或全部启用中的）有目录端口（CJ）；报告需 Claude key 与选品子预算 | X2 |
| `selection.listing` | 按需 | 先打开 `agent.assets`、`agent.content-guard`、`product.review.require-different-reviewer` 与 `agent.gateway`；每日上限与库存上限已迁到策略 limits（`listing.publish` perDay 3、maxStockCap 50） | X3、AGW |
| `selection.review` | 按需 | 先确认 `growth.enabled`（加推要生成草稿）与 `agent.content-guard`；`selection.review.boost-platforms` 改成实际要发的平台 | X4 |
| `growth.enabled`、`growth.ai-creative` | 按需 | 另需 `agent.ai`、`agent.assets`、`agent.content-guard`；在「社媒账号」登记官方账号；`GROWTH_RENDER_KEY` 由部署脚本自动生成 | G2 |
| `growth.publish`、`growth.publish.<平台>` | 按平台逐个打开 | Ayrshare / Zernio 账号与 secrets 到位、每个账号在「授权管理」两家都「已授权」；新账号先过 21 天预热 | G3，三节 P1 |
| `growth.offer-pause`、`growth.bio`、`growth.channel-coupon` | 按需（`offer-pause` 建议随 `growth.publish`） | Instagram / TikTok 简介填 `https://go.{基础域名}/bio/{账号名}`；渠道券建「发码领取、每人限 1、有效期 7–14 天」的券模板 | G4 |
| CloudFront `assets/*` | 暴露（与 `product/*` 同规则） | Terraform 推后时一并做 | G1b |
| `inventory.supplier-warehouse` | 直发上线时 1 | 按需调 `inventory.supplier.safety-default` / `safety-ratio` | S1 |
| 部署配置 `shop.biz.connections.<连接>`；`supply.enabled` → `supply.sync` → `supply.po.submit` | 直发上线时按序打开 | 先在后台登记供应商、连接、虚拟仓、绑定；供应商后台登记回调 `https://hooks.{base}/webhooks/supply/<provider>/<连接>` | S3 |
| `supply.manual` | 用人工供应商时 1 | 另需 S3 的开关与 `inventory.supplier-warehouse`；后台建人工供应商（连接 `manual-main`，备用 `manual-2`、`manual-3`） | S4、S8 |
| `supply.handoff` | 直发上线时 1（S3 开关之后） | 不开则直发单停在待交接，不会被自动打单；签收兜底随它 | S6、S8 |
| `supply.offer-sync` | 与 `supply.sync` 一起 1 | 供应商下架 / 成本暂停联动 offer 下架 | S10 |
| 可选 sys_config | 缺省即可 | `supply.curation.min-stock`（10）、`supply.curation.max-sla-days`（5）、`fulfillment.dropship.delivery-confirm-days`（3）、`supply.po.freight-overrun`（0.10）、`supply.po.freight-overrun-min`（1.00）、`supply.po.freight-max-days`（10）；部署配置 `CJ_LOGISTIC_NAME` 非空时 CJ 报价只返回该方式 | S8、S3c |
| webhook 新地址 | 随正式账号登记 | 支付 `…/webhooks/payment/stripe/stripe-vsmall`、`…/payment/paypal/paypal-vsmall`；物流 `…/webhooks/logistics/easypost/easypost-main`；客服工具 `…/webhooks/support/<code>/<连接 id>`；旧地址保留为别名 | M5、M3、M2，三节 |
| Turnstile 生产 site key | 上线即开（建议） | 风控升级为挑战需要它 | 三节 P2 |

## 三、用户待办（按优先级）

| 优先级 | 事项 | 怎么做 / 解锁什么 |
| --- | --- | --- |
| P0 | **GitHub Actions** | **已解决（2026-12-14）**：仓库改为公开，托管 runner 不限分钟，`ci` 在 PR 与 main 上自动跑并作为主门禁（`docs/runbook/local-gate.md` 第 4 节）。剩：Dependabot 的升级 PR 逐个评估 |
| P0 | **Stripe 测试 key** | **已到位（2026-12-02）**：沙盒 “VOYAGESEEK LLC sandbox”（`acct_1UiJwb…`）的 key 在 `~/.config/yuanyuan/stripe-test.secrets` 并已写入 dev.secrets，Stripe Tax 已开通（CA / CO / NJ / TX 测试登记），转发服务 `com.yuanyuan.stripe-listen` 常驻；dev 已切到沙盒，自签 Stripe webhook 的演示脚本在 dev 上预期失败（先按 runbook §4 切回）。dev 卡付款已通（Payment Element 只收卡、关闭 Link，12-03；EasyPost 与 PayPal 验证都用沙盒卡下单）。剩余：真实复演、日对账、3DS 回归、PAYMENT_ACTION_REQUIRED 复跑、Stripe Tax 交易核对。步骤 `docs/runbook/stripe-test-mode.md` |
| P0 | **生产目标与 live 密钥**（Stripe、EasyPost、SES） | 压测、数据初始化、生产冒烟都依赖它。建议首发单台 Docker 主机 + 托管 MySQL / Redis。`docs/runbook/prod-docker.md`、`data-init.md` |
| P0 | **律师审阅**（含 DMCA 指定代理人登记） | 清单 `docs/legal/review-checklist.md`，事项见附录 A 与 D1。代理人须在美国版权局登记后才有避风港保护，登记后在后台 CMS 改政策页（政策页已进 CMS） |
| P0 | **VS Mall 改版图片授权**（2026-11-11 新增；**2026-12-21 已处理**：`home.webp`、`apparel.webp` 换成自绘的品牌色抽象图（无第三方版权），有自家实拍图后再替换 `public/brand/`；dev 演示商品图不进正式站） | 买家站首屏 `frontend/buyer-web/public/brand/home.webp`、服饰故事区 `apparel.webp`，以及 dev 演示数据的 12 张商品图，均取自官网 voyageseekllc.com，官网自注“Representative photo of a similar item”（同类商品示意图）。**正式上线前确认授权或换成实拍图**（后台商品编辑换图；品牌图替换 `public/brand/` 后重新构建买家站镜像） |
| P0 | **配送政策第 2 版律师审阅**（2026-11-11 新增） | 已按官网口径发布（迁移 V202612226603：$5.95 / 满 $75 免运费 / 加急 $14.95 / 1–3 个工作日发出 / 30 天退货），未群发政策变更通知。与上面的律师审阅一并进行，确认按非重大变更处理是否可以（附录「已定但上线前仍要有人动作」5-#664 / #679） |
| P0 | **平台域名切换到 vsmall.cc**（2026-11-14 新增，变更 5-#786） | 代码与文档的基础域名已改为 vsmall.cc，**下次部署前**须完成：Cloudflare 建 `@`、`www`、`admin`、`open`、`hooks`、`static`、`media` 记录并放源站证书（`docs/runbook/domains.md` 第 5 节）；SES 验证发件域 vsmall.cc（SPF / DKIM / DMARC），否则 system@vsmall.cc 发不出邮件；本机按新域名重新生成自签证书，更新 `~/.config/yuanyuan/staging.secrets` 的 `GATEWAY_TLS_DIR` 与 /etc/hosts。告警、客服邮箱仍是 @voyageseekllc.com，是否迁到 @vsmall.cc 由你决定 |
| P1 | **支付后台商家显示名改为 VS Goods**（2026-11-11 新增；**2026-12-21 已处理**：Stripe 公开名 VS Goods、客服邮箱 support@vsgoods.com、账单描述 VSGOODS.COM / 简称 VSGOODS；PayPal 由 prod.env `PAYPAL_BRAND_NAME="VS Goods"` 控制（compose 原先漏传此变量，已补）。Stripe 的 Business website 仍是 voyageseekllc.com，**切正式（vsgoods.com 能公开访问）时再改**，免得审核时打不开） | 需你在第三方后台操作：PayPal 的品牌名（部署环境变量 `PAYPAL_BRAND_NAME`，结算弹窗与买家对账单显示）、Stripe Dashboard 的 Public business name 与 Statement descriptor（买家信用卡账单显示）。改名后买家才不会在账单上看到旧名称 |
| P1 | **财务** | ① 已登记州 `tax.registered-states` **上线前必填**（为空时备用税率对所有州照算）；② 期初库存，须先于第一笔采购入库；③ 应付采购款科目与供应商付款分录；④ COGS 口径；⑤ 邮编前缀备用税率表（5-#538）；⑥ 审计留存分类（5-#547，与律师一起）。事项见附录 B 与 D2 |
| P2 | **EasyPost：启用 UPS**（测试 key、dev webhook、地址校验 2026-12-03 已到位并验证） | dev 的 EasyPost 接入场景已全部验证（打单、作废、合并面单、交接单、预付退货面单、自寄跟踪、webhook、地址校验），回调入口 `hooks-dev.vsmall.cc`（环境用子域、服务用路径，用户 2026-12-03 决定）。需你：要用 UPS 时在 EasyPost Dashboard → Carriers 启用（现在只有 USPS 与 EasyPost 自带 FedEx，接入包只买 USPS / UPS）。`docs/runbook/easypost-test-mode.md` |
| P1 | **PayPal 沙箱：对账与剩余事件核实**（沙箱凭证 2026-12-03 已到位） | dev 已切到沙箱（应用 VoyageSeek Test，Roo 出海文档 D14），付款、手续费、部分退款与 webhook（`hooks-dev.vsmall.cc`）已验证。Transaction search 已于 12-04 开通，事件码已核实（冻结 T1110 / 解冻 T1111 非 S 状态，不进对账），UTC 12-04 整日对账真实明细全部对平；拒付结案已核实并修正记账与对账（5-#807）。修复（PR #295）已部署 dev，12-05 用新拒付 PP-R-ITE-10204243 复验通过（升级不记流水，买家胜记 DISPUTE 134.45 + FEE 15.00）。`payment.reconcile.paypal` 已于 12-05 经用户同意在 dev 打开（后台功能开关，记审计），每天 UTC 03:00 自动对前一 UTC 日；12-06 首次自动对账（12-05）3 条全部对平、差异 0，含拒付合成明细；退款 PENDING / FAILED 异步推送留到 Live。`docs/runbook/paypal-test-mode.md` |
| P1 | **UAT**（运营、客服、财务各一人） | 剧本 `docs/uat/`，在 staging 上约各半天。客服须知道：**工单只分给在线坐席**，没人开着后台就不自动分派（5-#492） |
| P1 | **上线前配置：支付接入包**（2026-11-17 新增，平台 SPI 计划 M5，platform-spi #840–#855） | ①~~功能开关 `spi.cutover.payment` 生产取值 1~~：MC（2026-11-21）已删除旧实现，开关停用、代码不读，**无需配置**（迁移保留该行为 1，不要改成 0）；支付异常按 `docs/runbook/incidents.md`「支付接入包异常」处理。②环境变量 `STRIPE_ENVIRONMENT=LIVE`、`PAYPAL_CONNECTION_ENVIRONMENT=LIVE`（连接的环境标记，缺省 SANDBOX；不影响请求地址）。③随支付正式账号开通，在 Stripe Dashboard 与 PayPal Developer 后台登记新 webhook 地址 `https://hooks.<域名>/webhooks/payment/stripe/stripe-vsmall`、`…/payment/paypal/paypal-vsmall`；旧地址 `/webhooks/stripe`、`/webhooks/paypal` 保留为别名、不删（W5-9）。④密钥仍是原来的 `STRIPE_API_KEY`、`STRIPE_WEBHOOK_SECRET`、`PAYPAL_CLIENT_ID`、`PAYPAL_CLIENT_SECRET`、`PAYPAL_WEBHOOK_ID`，连接直接读它们，不需要新增 secrets |
| P1 | **上线前配置：物流接入包**（2026-11-18 新增，平台 SPI 计划 M3，platform-spi #870–#879、#890） | ①环境变量 `EASYPOST_ENVIRONMENT=LIVE`（连接 `easypost-main` 的环境标记，缺省 SANDBOX；不影响请求地址）。②随 EasyPost 正式账号开通，在 EasyPost 后台登记新 webhook 地址 `https://hooks.<域名>/webhooks/logistics/easypost/easypost-main`；旧地址 `/webhooks/logistics/easypost` 保留为别名、不删（W5-9）。③密钥仍是原来的 `EASYPOST_API_KEY`、`EASYPOST_WEBHOOK_SECRET`，连接直接读它们，不需要新增 secrets；生产 `ADDRESS_VERIFIER=easypost`（prod.env 已是）时地址校验经接入包 |
| P2 | **上线前配置：客服工具 webhook 地址**（2026-11-18 新增，平台 SPI 计划 M2，platform-spi #885） | 选定 Gorgias / Zendesk 并接入后，在工具后台登记新 webhook 地址 `https://hooks.<域名>/webhooks/support/<code>/<连接 id>`（一期桩为 `…/webhooks/support/stub/support-stub`）；旧地址 `/webhooks/support/{provider}` 保留为别名、不删（W5-9）。密钥仍是 `SUPPORT_TOOL_STUB_SECRET`，连接直接读它，不需要新增 secrets |
| P1 | **Claude API 预算与 key**（2026-11-18 新增，N1，platform-spi #511、#512） | ①确认 AI 月预算（sys_config `agent.ai.monthly-budget-usd`，起步 200 美元）、模型（重任务 claude-opus-5-5、轻任务 claude-haiku-5-5）与单价表；②在 Anthropic Console 建 key 并设 workspace 月度花费上限，key 放仓库外 secrets 文件 `SHOP_SECRET_<环境>_ANTHROPIC_API_KEY`；③dev 复演后再在生产打开开关 `agent.ai`（默认关闭，关闭时 AI 调用一律返回 AGT_AI_DISABLED）。步骤 `docs/runbook/claude-api.md` |
| P1 | **上线前配置：流量分析开关**（2026-11-17 新增，K1，platform-spi #400–#414；K3 补 #428） | “参数与功能开关”：①`analytics.shortlink`（短链点击计数）、`analytics.attribution`（订单归因）上线即可打开，只写自己库里的统计、不涉及第三方；②`analytics.touchpoint`（落地触点与 `yy_aid` Cookie）**律师确认“第一方触点按退出制”并补好隐私政策披露后**再打开，之前保持关闭（关闭时买家站不下发该 Cookie，订单不带匿名 id，归因全部记为 direct）。短链跳转不受开关影响；③`analytics.survey`（支付成功页自报来源问卷，K3）上线即可打开，不涉及第三方 |
| P1 | **上线前配置：PostHog 漏斗事件**（2026-11-19 新增，K2，platform-spi #429–#439） | ①PostHog 项目（美国区）开通、在 Billing 设费用上限；secrets 文件放 `SHOP_SECRET_PROD_POSTHOG_PROJECT_KEY`、`SHOP_SECRET_PROD_POSTHOG_PERSONAL_KEY`（只读个人 key，漏斗查询用），prod.env 设 `POSTHOG_PROJECT_ID`、`POSTHOG_BROWSER_KEY`（公开项目 key）；②**律师确认隐私政策披露 PostHog 后**再在「参数与功能开关」打开 `analytics.posthog`（服务端事件与后台漏斗）、`analytics.posthog.browser`（买家站浏览事件），之前保持关闭；`analytics.posthog.replay` 不开（一期不做会话回放）；③打开后按 `docs/runbook/posthog.md`「复演」核对一次 |
| P1 | **上线前配置：素材库与内容红线**（2026-11-19 新增，G1，platform-spi #700–#709） | “参数与功能开关”：①`agent.assets` 打开（关着时素材照常登记，但帖子不能引用任何素材）；②`agent.content-guard` 打开（关着时只查违禁词与功效宣称）；G2 帖子上线前两项必须为 1。③律师确认供应商图片社媒授权前保持 `agent.asset.supplier-default-license` = `["SITE"]`，逐家放开用 `agent.asset.supplier-license.<供应商 id>`（律师待办 G1-2） |
| P1 | **上线前配置：社媒自动发布**（2026-11-20 新增，G3，platform-spi #740–#753） | ①开通 Ayrshare（主用）、Zernio（备用），API key 写进仓库外的 secrets 文件（`SHOP_SECRET_PROD_PUBLISH_AYRSHARE_API_KEY`、`SHOP_SECRET_PROD_PUBLISH_ZERNIO_API_KEY`），生产 env 设 `AYRSHARE_API_KEY_REF` / `ZERNIO_API_KEY_REF` 为 `secret:prod/publish/<服务>/api-key`、`ZERNIO_PROFILE_ID`；②各社媒账号在两家授权，后台「授权管理」同步为已授权；③“参数与功能开关”打开 `growth.publish`，按平台逐个打开 `growth.publish.<平台>`；④复演清单见一节「待账号到位后复演」Ayrshare / Zernio |
| P1 | **上线后：Google Merchant Center 商品 feed**（2026-11-18 新增，K4，platform-spi #440–#447） | ①在 Merchant Center 登记 feed 地址 `https://www.{基础域名}/feeds/google-merchant.xml`（定期抓取，每天），同时在“参数与功能开关”打开 `search.merchant-feed`（关闭时该地址 404）；②Merchant Center 账号级配置运费与退货（feed 不带运费）；③验证并声明网站；④首次抓取后看诊断页错误与警告，有问题交开发修正。店铺品牌缺省 `vsmall`（`search.merchant-feed.store-brand`），品牌名定了再改。 |
| P1 | **上线前后台配置：改价与发品审核分离**（2026-11-14 新增，5-#776、#778） | ① “价格管理 / 护栏设置”打开全局“触发需审批”：低于成本、单次降价超过 30% 等改价进入待审批，由另一名有价格权限的员工通过后生效；② “参数与功能开关”把 `product.review.require-different-reviewer` 改为 true：员工提交的新产品与修改建议须由另一名员工审核通过。两项现默认关闭（本人确认 / 本人审核即可），主流自营零售上线后都要求另一人审批；③ 零元单每账号每业务日上限 `trade.zero-pay.daily-limit` 默认 3（5-#781），按运营需要调整；④ 供应商直发上线时打开 `inventory.supplier-warehouse`（供应商虚拟仓，platform-spi #300），按需调 `inventory.supplier.safety-default` / `safety-ratio` |
| P1 | **员工账号按新预置角色分配**（2026-11-14 新增，5-#771、#772、#775） | 自营运营已含订单查询 / 操作与运费模板；经营指标只给运营与财务；新增“技师”（id 30）“风控”（id 31）。建员工时按岗位选角色，员工账号与角色只由管理员维护 |
| P0 | **员工登录接入 Passport：切换前置**（2026-11-15 新增，5-#785） | 代码默认 `LOCAL`，不影响现有员工。切到 `PASSPORT` 前须由你：① 把 Claude Docs 主文档同步设计变更 5-#785（`docs/design-changes/iteration-5.md`，`docs/design/` 已回写）；② 部署顺序：Passport 的 `feat/app-rbac` 分支（**含单成员接口** `GET /api/service/apps/{appKey}/members/{sub}`）必须先于 shopping 的 `PASSPORT` 模式部署，否则安全事件全部失败，只剩 15 分钟对账兜底；③ 生产 Passport 客户端 `shopping-admin` 登记与密钥 `PASSPORT_CLIENT_SECRET` 存入 `~/.config/yuanyuan/prod.secrets`（只在创建响应出现一次）；④ 确定 1 到 2 个应急账号人选与保管人（`break_glass` 只能运维 SQL 设置，见 runbook“应急账号”）；⑤ 批准 staging 演练（需部署到 staging，runbook 第 9 节清单，记录模板 `docs/uat/passport-staff-login-2026-11-15.md` 待执行）；⑥ 迁移名单决定（`--dry-run` 后的重合账号处理）。步骤全文 `docs/runbook/passport-staff-login.md` |
| P1 | **压测环境** | 目标 600 次 / 秒、下单 10 单 / 秒持续 30 分钟。与生产主机同规格临时起一套 |
| P1 | **SES** 出沙箱与退信、投诉回调 | **2026-12-24**：零售邮件统一走 SES；回调代码已合并（PR #653），出沙箱工单等 AWS 审核。你要做的见总清单第 32 条，步骤 `docs/runbook/mail-provider.md` |
| P2 | **Turnstile** 生产 site key | 已接好、默认关闭。建议上线即开，风控升级为挑战需要它 |
| P2 | **旧仓库处理** | voyageseekllc/shopping 用现账号访问返回 404；如果还在，是否归档或删除由你决定（那里的 PR 讨论没有搬回来，代码与合并记录都在 git 历史里） |
| P2 | **Spotlight 排除仓库目录** | 系统设置里排除 `/Users/admin/works/shopping`，构建期间索引占 CPU 与磁盘 |
| P2 | **Colima 容量** | 2026-11-22 起 staging 与 dev 模拟服务迁到 vs（platform-spi #920），开发机只剩 dev 与门禁。16GB 主机给 12GB，再加会挤压宿主。2026-12-01 起开发机 Colima 登录后自启（`deploy/launchd/install-colima-autostart.sh`，PR #240）、系统已开自动登录，重启后 Colima、每晚全量、runner、mocks 转发自动运行。2026-11-14 Colima 意外停机重启后配置变成 8GB（dev 后端重启、门禁超时），2026-11-15 已改回 12GB（重启前协调了同机其他会话，zc-db 需手动启动，Testcontainers 残留不恢复）。跑门禁时先停 staging，或换机器。**2026-12-10 重启后又变成 8GB（原因未查到），现在仍是 8GB**；2026-12-23 起每晚全量在重的阶段自动暂停 dev 与 staging、跑完恢复（platform-spi #940），8GB 下已 14 项全过，暂不调回 12GB（同机另有 4GB 的 zc 虚拟机） |
| P3 | 值班名单与 P1 电话通道、GA4 ID、MinIO 异地备份、银行对账单来源、第三方渗透与无障碍审计、首批类目与运费模板 | 上线前后按需。告警目前只发邮件（可达已实测），建议接 PagerDuty 或 Opsgenie 免费档 |

其他提醒：Google Drive 的 `vsllc/mailbox.md` 存有 SMTP 凭据，建议删除或限制访问；生产密钥迁到生产主机后删除本机 `~/.config/yuanyuan/prod.secrets`。

### 平台 SPI 波次 4 的用户与外部待办（2026-11-19）

- 已决定：聚合发布服务 Ayrshare 主用、Zernio 备用（上线前两周试用对比）；AI 标准档改 Sonnet；发品协议也受「须另一人复核」开关约束；AI 动作与选品参数按推荐起步值。
- 待你处理：①律师：货源图片能否用于社媒（推荐默认只许站内）、AI 客服回复是否需标明 AI 生成（确认前一律人工批准后发出）；②会计（**复核，非阻塞**）：用户 2026-11-21 决定按主流电商做法先落地（S7、S9：直发按采购单实际成本个别计价、发货时借 DROPSHIP_COGS；CJ 预充值记 SUPPLIER_PREPAID，充值借预付贷银行；索赔应收 SUPPLIER_CLAIM_RECEIVABLE），上线前请会计复核，改科目只改 `PostingRules` 常量；③CJ 沙箱 1 个、正式账号 2 个（预发、生产）；④登录 CJ 政策页确认索赔时限（系统先按 30 天兜底提醒）；⑤申请 Meta、TikTok 开发者应用；⑥开通 Ayrshare（与 Zernio 试用）。
- 详见 `docs/plans/platform-spi-wave4.md` 开头「总控决定」。

### 运维待办（2026-11-10 新增）

| 事项 | 现状 | 建议 |
| --- | --- | --- |
| **Docker 磁盘** | 2026-11-13 复核：Docker 数据盘 40GB 用 27GB（71%）；卷可回收只剩 116MB（原 6.5GB 匿名卷已不在），未用镜像约 9GB 可回收 | 门禁前保持在 85% 以下；需要时 `docker image prune` 清未用镜像（先确认不是 staging 回滚要用的版本） |
| **web / worker 内存余量偏小** | `81ef18d` 验证期间 web 1.046GiB、worker 1012MiB，上限 1.125GiB；没有 OOM | 压测前用 NativeMemoryTracking 复核，必要时 dev / staging 上调到 1.5GiB |
| **GitHub 迁移** | 2026-11-24 迁回 yangdy-buji/shopping，远端与 runner 都已切换 | voyageseekllc/shopping 用现账号访问返回 404（见三节 P2） |
| **GitHub Actions 托管分钟数** | **已解决（2026-12-14）**：仓库公开后托管 runner 不限分钟 | — |

### 一期明确推后（有理由，不算遗漏）

| 项目 | 理由 | 变更 |
| --- | --- | --- |
| 短信（Twilio）、第三方服务商开放 API | 依赖外部账号 | — |
| Stripe Tax 日对账 | 依赖真实账号 | 5-#557 |
| 购物车级、子单级参数仍走 FieldWhitelist | 不在一期收尾范围（游客合并 attr_key 的测试已于 2026-11-15 补上，5-#784） | 5-#504 |
| 客服队列积压告警 | 非功能，你说先记录 | 5-#493 |
| 交易展示标签追加码 | 按推荐暂不做（归档附录 D3） | 5-#585 |

## 四、非功能待办（你说先记录，暂不做）

| 事项 | 现状 | 何时做 |
| --- | --- | --- |
| **熔断告警实际触发** | 熔断已实现（5-#450），告警 shop-channel-breaker-payment / degraded 未真实触发 | staging 由协调人注入故障 |
| **prod JVM 压测复核** | 堆 55%，最坏约 1.9GB，上限 2048MB。用 NativeMemoryTracking 复核。dev / staging 的 1152MB 同样偏紧（#301） | 压测时 |
| **监听器并发上限复核** | 已加上限（5-#454），压测时看 `shop_event_listener_waiting` 与事件最老年龄，确认上限合适 | 压测时 |
| **其余告警规则实际触发** | 告警可达已实测（OpenSearch 停机）。通知发送失败、任务逐条失败、OpenSearch 磁盘与写入块、熔断仍未真实触发。告警注解模板已修正（5-#601，新 #4），staging 部署后 grafana.log 无模板展开错误 | 生产主机就绪后 |
| **发布技能包并复核公网地址** | 校验和对应暂存时写死的地址，**发布前按实际地址重新暂存**。没有发布记录时退回运行时生成（#271、#272） | 上线前 |
| **打开日对账** | `payment.reconcile` 默认关（4-#368） | 拿到 key 后 |
| **PAYMENT_ACTION_REQUIRED 真实复跑** | stripe-mock 走不到，只经集成测试（#396） | 拿到 Stripe key 后 |
| **真实 SES 的 DKIM 与一键退订** | 只对 Mailpit 验证过 | SES 就绪后 |
| **真机** | WebKit 已于 2026-11-13 在 dev 跑过（桌面 Desktop Safari、手机 iPhone 14，5-#766；跑法 `E2E_WEBKIT=1 … --project desktop-webkit`，手机视口 `E2E_MOBILE_BROWSER=webkit … --project mobile`），真机未测 | UAT 时 |
| **前端性能观察** | 多语言后本机 Lighthouse 结算页 0.97 → 0.94、搜索 0.97 → 0.95（单样本，未确认是否真实退化，5-#573） | nightly Lighthouse 恢复后 |

## 五、约定

- **门禁跑法**（以 [`docs/runbook/local-gate.md`](runbook/local-gate.md) 为准）：`bash scripts/ci/local-ci.sh <worktree 绝对路径> github/main`，合并前 `bash scripts/ci/merge-check.sh <worktree>`；日常用 `MERGE_PR=<n> ~/.cache/shop-spi/gate-any.sh <worktree>`（本机锁忙走 m6 第二通道），多个 PR 用合并列车 `~/.cache/shop-spi/train.sh <PR> …`（只跑一次门禁）。summary.md 首行写模式，按 `github/main...HEAD` 自动判定（判定脚本取基线上的版本）：**纯文档**（5 道）、**仅前端**、**相关**（只改非全局业务模块、`web/*` 等时 backend-verify 只跑改动模块及下游与相关 app 测试，platform-spi #930）、**相关含前端**（另改前端或 OpenAPI 快照；`messages*.properties` 按相关单元 i18n，#931）、**仅后端**、**全量**（14 道）；改 pom、common*、spi、events、迁移、`scripts/ci/**` 等全局影响路径仍走整套。全量每晚 02:30 在 main 上跑（`scripts/ci/nightly-full.sh`，结果与 `last-green` 在 `~/.cache/shop-gate/nightly/`），staging 部署 last-green。各道耗时写 `target/local-ci/timings.tsv`。磁盘（Docker 40GB）超过 85% 或机器紧张时先腾资源。
- **测试上下文与整套 verify**（platform-spi #891，GATE4）：`app/src/test/resources/application-test.yml` 排除 Spring Modulith 的 actuator 端点自动配置（每个上下文省 3–4 秒，全量门禁 backend-verify 由约 1770 秒降到约 1310 秒）；新测试类在 `@SpringBootTest(properties = …)` 里写 `spring.autoconfigure.exclude` 会覆盖这条排除，要一并写上。整套 `./mvnw verify` 只经 `run-gate.sh` 跑，不要放进相关测试槽（`run-related.sh`）：与门禁重段并发时主机 swap 由 6 GB 涨到 10 GB，两边都超时失败（2026-11-21 实测）。
- **合并前读 summary**：以 `target/local-ci/summary.md` 为准（全量 14 道全“通过”；简化模式按上条核对，`merge-check.sh` 无报错），不看后台任务退出码。
- **部署后核对版本**：`tail -n 2 ~/.config/yuanyuan/{env}.releases` 与要发布的提交一致才算部署成功。dev 只经 `scripts/deploy-dev-local.sh`，不手动 compose up。
- **提交**：仓库 yangdy-buji/shopping，提交邮箱 founder@voyageseekllc.com。
- **CMS 发布即失效**：部署后应看到 `shop_buyer_revalidate_total{outcome="ok"}` 随发布增长；仍有 failed 时查两端 `BUYER_REVALIDATE_SECRET` 是否一致与 `shop.buyer-web.internal-url`（5-#592）。
- **Flyway 版本号全局领号**：2026-11-18 起用 `~/.cache/shop-spi/claim-migration.sh`（platform-spi #91），主计划「编号段」表的 Flyway 列作废。
- **部署与门禁互斥**：dev 部署全程取本机门禁锁 `/tmp/shop-spi-gate.lock`（platform-spi #92，`docs/runbook/self-hosted-runner.md`「与本机门禁互斥」）；staging 在 vs 上部署，取 vs 自己的锁（platform-spi #920）。
- **模拟服务与 staging 在 vs 上**（platform-spi #920）：本机 `docker compose up -d` 只起依赖，模拟服务挂 profile `mocks`；本机全套要 `--profile app --profile mocks`。dev 部署不要手动 compose up `shop-mocks`，同样只经部署脚本；单独重启用 `ssh vs-ts docker restart shop-mocks-<名>-1`。
- **新包**：照 `plugins/CLAUDE.md`「如何新建一个包」，必须有一个继承 `PackageTck` 的 `*TckTest`；带可选能力的契约在 `shop-spi-tck` 写 `<契约>Tck`；真实接入包另加一条从 zip 加载的集成用例（R5）。第一个业务包若挂在子身份上并实现 PickInstructionExt，bmf「找到即停」会让该身份的场景与平台实现都不执行（#264）。
- **本机直接跑 jar**（`java -jar app/target/shop-app.jar`）：先 `scripts/collect-plugins.sh target/plugins` 并设 `SHOP_PLUGINS_DIR` 指向该目录，否则没有 SMTP 等接入包、配置启用的场景包起不来（#267；镜像与 compose 部署不受影响）。
- **开关缓存**：后台改开关后 worker 约 30 秒才读到新值，改完紧接着手动执行任务会按旧值跑，等半分钟再执行。
- **compose 变量**：compose 用 `${VAR:-默认}`，变量为空时回落到 mock 地址；切真实服务时 `AYRSHARE_BASE_URL` 等须显式设成官方地址，不能留空。
- **旧 dev 核对脚本复演前先开 `agent.gateway`**：G2–G4、X3、X4 的 dev 核对脚本（`~/.cache/shop-spi/tmp/{G2,G3,G4}/devcheck.py` 等）直接调提交审核 / 一键上架 / 采纳下架，AGW 之后须先打开 `agent.gateway`，且提交后要在「待我处理」批准（帖子页「审核通过」即批准同一条目）。仓库内 `scripts/` 的演示与 E2E 脚本不调这些接口（归档：AGW）。
- **dev 上保持打开的开关**（各任务核对后留着的，以 dev 库 `feature_flag` 为准）：`spi.cutover.payment`、K1 三个与 `analytics.survey`、`search.merchant-feed`、`agent.ai`（**dev 上所有 AI 调用都打到 claude-mock**）、`agent.assets`、`agent.content-guard`、`selection.enabled`、`selection.source.websearch`、`selection.pipeline`、`selection.ai-report`、`selection.listing`、`growth.enabled`、`growth.ai-creative`、`growth.publish`、`growth.publish.pinterest`、`growth.publish.facebook`、`inventory.supplier-warehouse`、`supply.enabled`、`supply.po.submit`、`supply.sync`、`supply.manual`、`supply.handoff`、`supply.offer-sync`。核对时临时打开、结束已恢复关闭的：`agent.gateway`、`agent.daily-digest`、`analytics.posthog`、`analytics.posthog.browser`、`selection.review`、`growth.offer-pause`、`growth.bio`、`growth.channel-coupon`。
- **OTP 限频**：演示脚本 OTP 每 IP 每小时 20 次，四套演示与 oversell 错开一小时。

## 附录：“请用户确认”事项汇总

取自 `docs/design-changes/iteration-4.md`（记 4-#）与 `iteration-5.md`（记 5-#）的状态列。这里只留还需要律师、财务或你动作的 41 条（需律师 30：A 24 + D1 6；需财务 11：B 10 + D2 1），另列 5 条已定但上线前仍要有人动作的。**「默认已定，仅告知」的 C、D3 与已决定的 D4–D6 已移到归档附录**（默认已定的都已按推荐实现，不回复就保持现状）。

### A. 需律师（24）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 4-#81 | GA4 是否属于州法下的 sharing | 同意层分析类开关，GPC 只关广告 | 按“非 sharing”保持，律师确认 |
| 4-#83 | 政策页数字 | 集中在 `POLICY_FACTS`，运营改配置时须同步改页面 | 定稿前再核对一次 |
| 4-#93 | Your Privacy Choices 图标 | 简化内联图标 | 改用 CPPA 官方图标文件 |
| 4-#141 | 法律主体、邮箱、地址 | VoyageSeek LLC（怀俄明 LLC）、support@vsgoods.com（2026-12-21 由 voyageseekllc.com 改）、Sheridan WY 地址，可配置 | **已确认**（2026-12-21） |
| 4-#143 | 使用条款高风险条款 | 仲裁、集体诉讼放弃、责任限制等（清单 ★） | 律师定稿 |
| 4-#144 | 隐私政策与保留期限 | 按设计建议值；GA4 保留期须在 GA4 后台设 | 律师与会计确认 |
| 4-#148 | 适用法律 | FAA + 联邦法 + 买家居住州 | 确认注册州后可改指定州 |
| 4-#149 | 上线前审阅清单 | `docs/legal/review-checklist.md` | 逐项过 |
| 5-#40 | 激励评价判定 | 只有实付为 0 记激励，客服赔付不计入 | 不计入 |
| 5-#44 | 邀评邮件内容 | 无促销，带退出链接与地址 | 保持 |
| 5-#87 | 法律保留范围 | 侵权通知自动保留；投诉不保留，2 年匿名化 | 保持 |
| 5-#89 | 反通知等待期 | 默认 12 个工作日（10–14），只适用版权 | 保持 |
| 5-#98 | 重复侵权 | 一期自营不做累计阈值，政策页写明 | 保持 |
| 5-#165 | GPC 与营销同意 | GPC 不改变营销邮件同意 | 保持 |
| 5-#167 | 邀评邮件归类 | TRANSACTIONAL，已具备退出、退订头、地址 | 保持 |
| 5-#170 | 二次延迟回复截止 | 截止 = 上一次发货期限，迟发兜底可超过旧期限 | 保持 |
| 5-#179④ | 首次延迟 3 天窗口模板 | 沿用迭代 3 #50 | 律师确认文案 |
| 5-#191 | 最短回复时间 | 视为同意型最短约 11 小时 | 律师一并看 |
| 5-#200 | 到货邮件归类 | MARKETING，依据是明确订阅，不要求营销同意 | 保持 |
| 5-#201 | 退订与到货邮件 | 撤回营销同意时取消所有等待中的到货通知 | 保持 |
| 5-#206 | 最近浏览与同意 | 未决定时记录，拒绝即删除 | 保持 |
| 5-#210 | 买家资产留存 | 到货订阅行 1 年，收藏到注销 | 保持 |
| 5-#284 | 完工照片隐私 | 删除请求删照片，未终结工单保留到到期 | 保持 |
| 5-#330 | 商业记录豁免 | 17 张表登记豁免；client_ip 不清理；订单收件快照 7 年 | 律师确认豁免与留存 |

### B. 需财务（10）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 4-#21 | 财务报表口径 | 同步 CSV，州 = 子单收货快照 | 财务复核 |
| 4-#22 | AmountCheck 核对项 | 每日逐笔核对付款、退款、账本 | 财务复核 |
| 4-#183 | 退款成功后渠道又报失败 | 不自动冲回，登记异常，线下处理后标记已知悉 | 保持人工 |
| 4-#401 | COGS：入库与盘点差异 | 成本按出库确认；盘点差异等一期不记账部分已由 #403–#406 补齐 | 财务确认剩余口径 |
| 4-#409 | 库存账务 | PURCHASE_PAYABLE 只有贷方，付款分录未做；OPENING_BALANCE_EQUITY 月结手工转 | 财务定付款登记方式 |
| 5-#20 | 服务券收入确认 | 发券一次确认，不按核销分期 | 一期保持，金额大时改分期 |
| 5-#136 | 送装账本 | 服务费随子单确认收入，未单独确认履约义务 | 一期保持 |
| 5-#183 | 期初库存权限 | 独立权限点，授财务，无双人复核 | 保持 |
| 5-#253 | 税务配置 | `tax.registered-states` 为空时行为不变 | **上线前填已登记州** |
| 5-#254 | 经济关联阈值 | 默认 10 万美元或 200 笔，CA、TX、NY 单列，只在页面显示 | 税务顾问核实 |

### D. 2026-11-10 新增（切片 N、F2、G、H）

#### D1. 需律师（6）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 5-#453 | 注销后加密载荷保留 | 隐私删除会删该收件人的待重投载荷，但隐私回执与注销确认要保证送达，保留到期（最长约 26 小时）后自动删 | 保持，政策页的保留期限覆盖这一点 |
| 5-#525 | 重大变更的生效日 | 发布即群发 POLICY_UPDATE，邮件写生效日；生效日由运营发布时填 | 重大变更至少在发布 30 天后生效 |
| 5-#551 | 游客工单回复的重投与隐私删除 | 渠道抖动时重投，载荷加密最多 6 小时；游客没有账号，隐私删除按收件人删不到，靠 6 小时到期 | 保持 |
| 5-#547 | 审计日志分类留存 | 一般操作 1 年；资金、税务、库存计价、裁决、隐私、风控与未分类 7 年；法律保留跳过 | 律师与会计一起确认分类 |
| 5-#531 | 同意层文案流程 | 后台改文案即升文案版本，买家站重新询问，新选择带新版本留证；只收纯文本 | 文案改动先过律师再发布 |
| 5-#571 | 政策页多语言 | 政策正文按“内容”处理，每种语言在 CMS 单独发版本，不进界面文案资源 | 按语言整篇维护、整篇审阅，译文审阅后才上线 |

#### D2. 需财务（1）

| # | 事项 | 当前实现 | 推荐 |
| --- | --- | --- | --- |
| 5-#538 | 邮编前缀备用税率表 | 已支持 `tax.fallback.zip-rates`，同州最长前缀优先；表是空的 | 财务提供已登记州的前缀表，上线前录入 |

#### 已定但上线前仍要有人动作（原文在归档附录 C、D3、D4、D5）

| # | 事项 | 当前实现 / 决定 | 要做的 |
| --- | --- | --- | --- |
| 4-#155 | MinIO 备份 | 未实现，runbook 建议 mc mirror；生产前定目标 | 生产前定备份目标 |
| 5-#243 | 帮助文章内容 | 需运营 review | 上线前运营 review 帮助文章 |
| 5-#492 | 工单只分给在线坐席 | 没人在线不分派，有人上线后接手；`cs.assign.require-online = false` 可退回。**上线说明要写明** | 上线说明写明 |
| 5-#664 / #679 | 配送政策页 | 已按官网口径发布第 2 版（V202612226603，静态回退同步）；未群发政策变更通知；**正式上线前请律师审阅** | 律师审阅（同三节 P0） |
| 5-#641 / #680 | 联系邮箱 | 改版时曾按官网改为 founder@；用户 2026-11-11 决定**用 support@voyageseekllc.com**（迁移 V202612226801 改回，买家站缺省值同步）。仲裁退出、隐私请求、DMCA 通知的法定时限从该邮箱收到时起算；用户已决定：support@；**须有人每日值守该邮箱** | 安排每日值守 support@ |
