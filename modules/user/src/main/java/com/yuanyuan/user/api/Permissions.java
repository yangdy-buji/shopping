package com.yuanyuan.user.api;

import java.util.List;

/**
 * 权限点目录（随代码发布，启动时同步到 permission 表）。管理后台菜单（admin-web menu.tsx）与接口注解
 * {@code @RequirePermission} 引用这里的 code；新增页面须先在此登记。
 */
public final class Permissions {

    public static final String PRODUCT_CATEGORY = "product:category";
    public static final String PRODUCT_OFFER = "product:offer";
    public static final String PRODUCT_OFFER_CAPABILITY = "product:offer:capability";
    /** 标签与扩展属性定义、规则打标（管理后台 #22）；能力变更双人复核。 */
    public static final String EXT_DEFINITION = "ext:definition";
    /** 给商品与订单打标、批量打标（管理后台 #22）。 */
    public static final String EXT_TAG = "ext:tag";
    /** 合规规则库：草稿、提交、复核发布（管理后台 #5）。 */
    public static final String LISTING_RULES = "listing:rules";
    /** 已上架商品巡检：下架、驳回、白名单（管理后台 #5）。 */
    public static final String LISTING_INSPECTION = "listing:inspection";
    /** 客服队列、处理时限与成员（客服 §6）。 */
    public static final String CS_SETTINGS = "cs:settings";

    public static final String PRODUCT_PRICE = "product:price";
    public static final String PRODUCT_REVIEW = "product:review";
    public static final String INVENTORY_ADJUST = "inventory:adjust";
    public static final String LISTING_SUBMISSION = "listing:submission";
    public static final String CMS_HOME = "cms:home";
    public static final String SEARCH_OPS = "search:ops";
    public static final String TRADE_ORDER_READ = "trade:order:read";
    public static final String AFTERSALE_HANDLE = "aftersale:handle";
    public static final String CS_CASE = "cs:case";
    public static final String FULFILLMENT_SHIP = "fulfillment:ship";
    public static final String USER_READ = "user:read";
    /** 买家封禁与解封（管理后台 #13，敏感：封禁即吊销该买家全部会话；变更 iteration-5 #702）。 */
    public static final String USER_BAN = "user:ban";

    public static final String SETTLEMENT_READ = "settlement:read";
    /** 商家结算管理：扣点规则、出账、登记付款、调账、解除暂停（敏感，iteration-5 #1064）。 */
    public static final String SETTLEMENT_SELLER = "settlement:seller";

    /** 邀请商家、暂停与恢复（iteration-5 #1065）。 */
    public static final String MERCHANT_MANAGE = "merchant:manage";
    /** 审核商家资质，查看收款账号明文（敏感）。 */
    public static final String MERCHANT_REVIEW = "merchant:review";

    public static final String PRIVACY_HANDLE = "privacy:handle";
    public static final String SYSTEM_ACCOUNT = "system:account";
    public static final String SYSTEM_ROLE = "system:role";
    public static final String SYSTEM_AUDIT = "system:audit";
    public static final String SYSTEM_CONFIG = "system:config";
    /** 定时任务大盘与手动执行（管理后台 #16，变更 iteration-5 #240）。 */
    public static final String SYSTEM_JOB = "system:job";
    /** 帮助中心（管理后台 #15，变更 iteration-5 #243）。 */
    public static final String CMS_PAGE = "cms:page";
    /** 通知模板与事件映射（管理后台 #15，变更 iteration-5 #246）。 */
    public static final String NOTIFICATION_TEMPLATE = "notification:template";

    public static final String NOTIFICATION_LOG = "notification:log";
    /** 税务配置（管理后台 #9，变更 iteration-5 #253）。 */
    public static final String TAX_CONFIG = "tax:config";
    /** 发品协议 API Key 的签发、轮换与吊销（设计“用户、商家与权限 / open-auth”：open:manage）。 */
    public static final String OPEN_MANAGE = "open:manage";

    public static final String LISTING_SKILL_RELEASE = "listing:skill:release";
    /** 仓库管理与选仓规则（管理后台 #6、#7；迭代 2 切片 1 新增，变更 #48）。 */
    public static final String INVENTORY_WAREHOUSE = "inventory:warehouse";
    /** 物流与发货设置（管理后台 #8：运费模板等；迭代 2 切片 1 新增，变更 #48）。 */
    public static final String FULFILLMENT_SETTING = "fulfillment:setting";
    /** 用户与风控：六类黑名单、频率阈值、判定记录（设计未给权限点 code，iteration-2 #73）。 */
    public static final String RISK_MANAGE = "risk:manage";
    // ---- 迭代 3 追加（变更 iteration-3 #33；设计 permission 表注释举例 promotion:issue，其余设计未给 code） ----
    /** 营销中心：满减 / 包邮 / 买赠活动、券模板、优惠码、数据（管理后台 #17）。 */
    public static final String PROMOTION_MANAGE = "promotion:manage";
    /** 批量发券、客服单张补发营销券（敏感：直接产生优惠成本）。 */
    public static final String PROMOTION_ISSUE = "promotion:issue";
    /** 售后到仓验收（仓库角色；售后队列的其余操作沿用 aftersale:handle）。 */
    public static final String AFTERSALE_INSPECT = "aftersale:inspect";
    /** 客服主管强制退款（代客发起 force = true；超过 $500 另需双人复核）。 */
    public static final String AFTERSALE_FORCE_REFUND = "aftersale:force_refund";
    /** 赔付单列表与发起（坐席自批额度内）。 */
    public static final String CS_COMPENSATION = "cs:compensation";
    /** 赔付审批（第 2、3 级；审批人不得为发起人）。 */
    public static final String CS_COMPENSATION_APPROVE = "cs:compensation:approve";
    /** 财务登记人工打款凭证号。 */
    public static final String CS_COMPENSATION_PAYOUT = "cs:compensation:payout";
    /** 投诉与举报（判定、下架、反通知）。 */
    public static final String CS_COMPLAINT = "cs:complaint";
    /** 侵权通知（法务）：完整性判定、下架、反通知、恢复或维持、查看反通知方联系方式、解除法律保留（迭代 5 切片 5D，设计客服 §7 LEGAL）。 */
    public static final String CS_IP_NOTICE = "cs:ip_notice";
    /** 改地址命中人工复核的发货单审核解除（订单详情）。 */
    public static final String FULFILLMENT_RISK_REVIEW = "fulfillment:risk_review";
    /** 订单运营操作：强制关单（待支付）、客服代取消、代为完成、延后完成、代改收货地址（迭代 3 切片 4，变更 iteration-3 #108）。 */
    public static final String TRADE_ORDER_OPERATE = "trade:order:operate";
    // ---- 迭代 4 追加（变更 iteration-4 #42） ----
    /** 拒付（chargeback）列表、详情、跟进与证据暂存 / 提交（管理后台 #12）。 */
    public static final String PAYMENT_DISPUTE = "payment:dispute";
    /** 接受拒付的发起与复核（资金操作，双人复核：复核人 ≠ 发起人）。 */
    public static final String PAYMENT_DISPUTE_ACCEPT = "payment:dispute:accept";
    /** 退款异常待办：成功后渠道又报失败、自动重发超限、渠道已全额退款的人工核对与处理（review 跟进 B，变更 iteration-4 #185）。 */
    public static final String PAYMENT_REFUND_EXCEPTION = "payment:refund:exception";
    // ---- 切片 P 追加（变更 iteration-4 #361、#364） ----
    /** 支付与退款查看：支付单、支付尝试、资金流水、退款单与渠道尝试、对账批次与差异（管理后台 #12）。 */
    public static final String PAYMENT_READ = "payment:read";
    /** 退款失败重试、线下退款登记与复核（资金操作，双人复核：复核人 ≠ 发起人）。 */
    public static final String PAYMENT_REFUND_MANAGE = "payment:refund:manage";
    /** 渠道日对账：手动触发对账、差异手工处置与复核（双人复核）。 */
    public static final String PAYMENT_RECONCILE = "payment:reconcile";

    // ---- 迭代 5 切片 5A 追加（变更 iteration-5 #9、#13） ----
    /** 服务券核销台：查券、核销、撤销误核销、核销记录。 */
    public static final String FULFILLMENT_VOUCHER_REDEEM = "fulfillment:voucher:redeem";
    /** 门店自提：备货、交货、延长与到期确认（cn-#144）。 */
    public static final String FULFILLMENT_PICKUP = "fulfillment:pickup";
    /** 数字凭证池：导入、作废、发放异常处理（敏感：凭证即商品价值）。 */
    public static final String FULFILLMENT_CREDENTIAL = "fulfillment:credential";
    /** 服务方、资质、服务区域与产能（迭代 6 切片 6A）。 */
    public static final String FULFILLMENT_SERVICE_PROVIDER = "fulfillment:service:provider";
    /** 服务工单：派单、代约、代录、提货（派单员）。 */
    public static final String FULFILLMENT_SERVICE_DISPATCH = "fulfillment:service:dispatch";
    /** 技师端：只看派给自己的工单。 */
    public static final String FULFILLMENT_SERVICE_TECHNICIAN = "fulfillment:service:technician";
    /** 门店管理（服务券适用门店）。 */
    public static final String MERCHANT_STORE = "merchant:store";
    // ---- 迭代 5 切片 5B 追加（变更 iteration-5 #48） ----
    /** 评价审核：人工队列、通过 / 不通过、举报处理、作者身份标注（审核标准与星级无关）。 */
    public static final String REVIEW_MODERATE = "review:moderate";
    /** 评价的商家回复（自营：运营代商家回复；商家不能删除或隐藏评价）。 */
    public static final String REVIEW_REPLY = "review:reply";

    /** 期初库存录入与查看（一次性、直接记 OPENING_BALANCE_EQUITY，归财务；变更 iteration-5 #183）。 */
    public static final String INVENTORY_OPENING_BALANCE = "inventory:opening-balance";

    /** 工作台经营指标（GMV、订单数、支付成功率、退款率与类目下钻）；只给经营与财务岗位，客服、仓库不看（变更 iteration-5 #770）。 */
    public static final String REPORT_DASHBOARD = "report:dashboard";

    /** 短链管理（创建、停用、查看点击；平台 SPI 计划 K1，菜单与预置角色授权在 K3）。 */
    public static final String ANALYTICS_LINK = "analytics:link";

    /** 流量分析报表（按渠道、活动、帖子看点击、访问、订单、销售额、毛利与新客，自报来源与漏斗；平台 SPI 计划 K3）。 */
    public static final String ANALYTICS_READ = "analytics:read";

    /** 查看「平台配置 → 扩展与接入」：SPI 包状态与调用统计、业务身份树与合并后的配置（平台 SPI 计划 R6，变更 platform-spi #275）。 */
    public static final String SPI_READ = "spi:read";

    /** 启用与停用 SPI 包（停用后调用改走父身份或默认实现；关键包需二次确认）。 */
    public static final String SPI_MANAGE = "spi:manage";

    /** 新增、停用与启用业务身份（停用的身份不能再产生新订单）。 */
    public static final String BIZ_IDENTITY_MANAGE = "biz-identity:manage";

    /** 供应链人工采购单：接单、录入运单号与签收、拒单、查看收件信息（明文查看写审计；平台 SPI 计划 S4，变更 platform-spi #350–#369）。 */
    public static final String SUPPLY_OPERATE = "supply:operate";

    /** 供应链只读：供应商与连接、货源与候选、绑定、采购单看板、异常工单、承运商映射、连接健康（平台 SPI 计划 S8，变更 platform-spi #390）。 */
    public static final String SUPPLY_READ = "supply:read";

    /** 供应链维护：供应商与连接的新建、修改、启停，货源登记与选品审核、发品草稿，绑定，承运商映射（平台 SPI 计划 S8，变更 platform-spi #390）。 */
    public static final String SUPPLY_MANAGE = "supply:manage";

    /** 供应商资金：余额概览、余额流水对账差异与处理（平台 SPI 计划 S9，变更 platform-spi #912）。 */
    public static final String SUPPLY_FINANCE = "supply:finance";

    /** 智能选品查看：热度来源、采集记录与信号（平台 SPI 计划 X1，变更 platform-spi #613；X3 起含推荐列表）。 */
    public static final String SELECTION_READ = "selection:read";

    /** 智能选品管理：热度来源启停与合规确认、人工导入线索（X1）；X3 起含推荐决策与一键上架。 */
    public static final String SELECTION_MANAGE = "selection:manage";

    /** 公共素材库：查看素材与引用、改授权范围与撤销（涉及版权，敏感）、内容红线检查（平台 SPI 计划 G1，变更 platform-spi #700–#719）。 */
    public static final String AGENT_ASSET = "agent:asset";

    /** 社媒帖子、账号与活动查看（平台 SPI 计划 G2，变更 platform-spi #710–#729）。 */
    public static final String GROWTH_READ = "growth:read";

    /** 建帖（AI 生成）、编辑、模板出图、提交审核、维护活动（G2）。 */
    public static final String GROWTH_EDIT = "growth:edit";

    /** 帖子审核通过 / 驳回、排期、归档（G2；动作网关 N2 合并后审核改为收件箱批准）。 */
    public static final String GROWTH_REVIEW = "growth:review";

    /** 社媒账号与授权（G2 维护账号，G3 起含 OAuth 授权，敏感）。 */
    public static final String GROWTH_ACCOUNT = "growth:account";

    /** B2B 贸易站：商品展示内容与类目的维护（B2B 步 1，设计 22-B2B 贸易站 §4）。 */
    public static final String B2B_LISTING = "b2b:listing";

    /** B2B 贸易站：发布站点快照、回滚（对外公开内容的上线动作）。 */
    public static final String B2B_PUBLISH = "b2b:publish";

    /** B2B 贸易站：知识库文章的编辑与发布（步 2、3 使用，权限点随步 1 预留）。 */
    public static final String B2B_KB = "b2b:kb";

    /** B2B 贸易站：商机与询盘（自己负责的与未分派的；B2B 步 2，设计 22-B2B 贸易站 §5.3）。 */
    public static final String B2B_OPPORTUNITY = "b2b:opportunity";

    /** B2B 贸易站：全部商机与分派（主管，敏感：看得到所有人的客户）。 */
    public static final String B2B_OPPORTUNITY_LEAD = "b2b:opportunity-lead";

    /** B2B 贸易站：查看采购商联系方式明文（敏感）。 */
    public static final String B2B_CONTACT = "b2b:contact";

    /** B2B 贸易站：查看与修改产品的内部贸易信息（EXW 底价、装箱原始数据，b2b-#44；敏感）。 */
    public static final String B2B_COST = "b2b:cost";

    /** 在线聊天：坐席接待（B2B 步 3，权限点随步 2 预留）。 */
    public static final String CHAT_AGENT = "chat:agent";

    /** 在线聊天：全部会话、话术与营业时间管理（敏感）。 */
    public static final String CHAT_MANAGE = "chat:manage";

    /** 「待我处理」：处理 AI 准备好的动作（批准、修改后批准、驳回、撤销已生效的动作）（平台 SPI 计划 N2，变更 platform-spi #520–#539）。 */
    public static final String AGENT_INBOX = "agent:inbox";

    /**
     * 「待我处理」看全部类别（变更 5-#795）：只有 {@link #AGENT_INBOX} 的员工（客服、客服主管）只看到并只能处理客服类条目
     * （{@code com.yuanyuan.agent.api.InboxScope}），另持本权限（自营运营；管理员为 {@code *}）的看全部、处理全部，并收 AI 日报。
     */
    public static final String AGENT_INBOX_ALL = "agent:inbox-all";

    /** 「平台配置 → 自动化级别」：改动作 × 业务身份的级别、限额、影子模式与总开关，手动提交动作（敏感：决定 AI 能否不经人生效）。 */
    public static final String AGENT_POLICY = "agent:policy";

    public record Definition(String code, String name, boolean sensitive) {}

    public static final List<Definition> ALL = List.of(
            new Definition(PRODUCT_CATEGORY, "类目与属性", false),
            new Definition(PRODUCT_OFFER, "商品管理", false),
            new Definition(PRODUCT_OFFER_CAPABILITY, "商品能力设置（不可搜索、隐藏价格）", true),
            new Definition(EXT_DEFINITION, "标签与扩展属性定义", true),
            new Definition(EXT_TAG, "商品与订单打标", false),
            new Definition(LISTING_RULES, "合规规则库", true),
            new Definition(LISTING_INSPECTION, "商品巡检处理", true),
            new Definition(CS_SETTINGS, "客服队列与处理时限设置", true),
            new Definition(PRODUCT_PRICE, "价格管理", false),
            new Definition(PRODUCT_REVIEW, "商品审核", false),
            new Definition(INVENTORY_ADJUST, "库存调整", false),
            new Definition(INVENTORY_OPENING_BALANCE, "期初库存录入", true),
            new Definition(LISTING_SUBMISSION, "发品提交记录", false),
            new Definition(CMS_HOME, "首页配置", false),
            new Definition(SEARCH_OPS, "搜索运营", false),
            new Definition(TRADE_ORDER_READ, "订单查看", false),
            new Definition(AFTERSALE_HANDLE, "售后处理", false),
            new Definition(CS_CASE, "客服工单", false),
            new Definition(FULFILLMENT_SHIP, "发货", false),
            new Definition(USER_READ, "用户查询", true),
            new Definition(USER_BAN, "买家封禁与解封", true),
            new Definition(SETTLEMENT_READ, "资金查看", true),
            new Definition(SETTLEMENT_SELLER, "商家结算管理", true),
            new Definition(MERCHANT_MANAGE, "商家邀请与暂停", false),
            new Definition(MERCHANT_REVIEW, "商家资质审核", true),
            new Definition(PRIVACY_HANDLE, "隐私请求处理", true),
            new Definition(SYSTEM_ACCOUNT, "员工账号", true),
            new Definition(SYSTEM_ROLE, "角色与权限", true),
            new Definition(SYSTEM_AUDIT, "审计日志", true),
            new Definition(SYSTEM_CONFIG, "参数与功能开关", true),
            new Definition(SYSTEM_JOB, "定时任务大盘与手动执行", true),
            new Definition(CMS_PAGE, "帮助中心", false),
            new Definition(NOTIFICATION_TEMPLATE, "通知模板与映射", true),
            new Definition(NOTIFICATION_LOG, "发送日志查询", true),
            new Definition(TAX_CONFIG, "税务配置", true),
            new Definition(OPEN_MANAGE, "发品协议 API Key", true),
            new Definition(LISTING_SKILL_RELEASE, "发品技能包发布", true),
            new Definition(INVENTORY_WAREHOUSE, "仓库与选仓规则", false),
            new Definition(FULFILLMENT_SETTING, "物流与发货设置", false),
            new Definition(RISK_MANAGE, "风控名单与阈值", true),
            new Definition(PROMOTION_MANAGE, "营销中心", false),
            new Definition(PROMOTION_ISSUE, "发券", true),
            new Definition(AFTERSALE_INSPECT, "售后验收", false),
            new Definition(AFTERSALE_FORCE_REFUND, "强制退款", true),
            new Definition(CS_COMPENSATION, "赔付单", false),
            new Definition(CS_COMPENSATION_APPROVE, "赔付审批", true),
            new Definition(CS_COMPENSATION_PAYOUT, "人工打款登记", true),
            new Definition(CS_COMPLAINT, "投诉与举报", false),
            new Definition(CS_IP_NOTICE, "侵权通知（法务）", true),
            new Definition(FULFILLMENT_RISK_REVIEW, "改地址风控复核", false),
            new Definition(TRADE_ORDER_OPERATE, "订单运营操作", false),
            new Definition(REPORT_DASHBOARD, "工作台经营指标", true),
            new Definition(ANALYTICS_LINK, "短链管理", false),
            new Definition(ANALYTICS_READ, "流量分析", false),
            new Definition(SPI_READ, "扩展与接入查看", true),
            new Definition(SPI_MANAGE, "扩展包启停", true),
            new Definition(BIZ_IDENTITY_MANAGE, "业务身份维护", true),
            new Definition(SUPPLY_OPERATE, "人工采购单（供应链）", true),
            new Definition(SUPPLY_READ, "供应链查看", false),
            new Definition(SUPPLY_MANAGE, "供应链维护（供应商、货源、绑定、映射）", true),
            new Definition(SUPPLY_FINANCE, "供应商资金对账", true),
            new Definition(SELECTION_READ, "智能选品查看", false),
            new Definition(SELECTION_MANAGE, "智能选品管理", false),
            new Definition(AGENT_ASSET, "素材库与内容检查", true),
            new Definition(GROWTH_READ, "社媒帖子查看", false),
            new Definition(GROWTH_EDIT, "社媒帖子编辑", false),
            new Definition(GROWTH_REVIEW, "社媒帖子审核与排期", false),
            new Definition(GROWTH_ACCOUNT, "社媒账号与授权", true),
            new Definition(B2B_LISTING, "B2B 商品展示内容与类目", false),
            new Definition(B2B_PUBLISH, "B2B 站点发布与回滚", true),
            new Definition(B2B_KB, "B2B 知识库", false),
            new Definition(B2B_OPPORTUNITY, "B2B 商机与询盘", false),
            new Definition(B2B_OPPORTUNITY_LEAD, "B2B 全部商机与分派", true),
            new Definition(B2B_CONTACT, "B2B 查看采购商联系方式", true),
            new Definition(B2B_COST, "B2B 查看与修改底价", true),
            new Definition(CHAT_AGENT, "聊天坐席", false),
            new Definition(CHAT_MANAGE, "聊天管理", true),
            new Definition(AGENT_INBOX, "AI 待我处理", false),
            new Definition(AGENT_INBOX_ALL, "AI 待我处理：全部类别", false),
            new Definition(AGENT_POLICY, "AI 自动化级别与总开关", true),
            new Definition(PAYMENT_DISPUTE, "拒付跟进", true),
            new Definition(PAYMENT_DISPUTE_ACCEPT, "接受拒付复核", true),
            new Definition(PAYMENT_REFUND_EXCEPTION, "退款异常处理", true),
            new Definition(PAYMENT_READ, "支付与退款查看", true),
            new Definition(PAYMENT_REFUND_MANAGE, "退款重试与线下退款", true),
            new Definition(PAYMENT_RECONCILE, "渠道对账与差异处置", true),
            new Definition(FULFILLMENT_VOUCHER_REDEEM, "服务券核销", false),
            new Definition(FULFILLMENT_PICKUP, "门店自提与即时配送", false),
            new Definition(FULFILLMENT_CREDENTIAL, "数字凭证池", true),
            new Definition(FULFILLMENT_SERVICE_PROVIDER, "服务商管理", false),
            new Definition(FULFILLMENT_SERVICE_DISPATCH, "服务工单派单", false),
            new Definition(FULFILLMENT_SERVICE_TECHNICIAN, "技师端", false),
            new Definition(MERCHANT_STORE, "门店管理", false),
            new Definition(REVIEW_MODERATE, "评价审核", false),
            new Definition(REVIEW_REPLY, "评价回复", false));

    private Permissions() {}
}
