package com.yuanyuan.web.admin.dashboard;

import com.yuanyuan.user.api.Permissions;
import java.util.List;

/**
 * 工作台待办卡片目录（管理后台 #1“待办按角色过滤”；通知与统计 §8；变更 iteration-4 #386）：类型 → 分组、标题、所需权限点（任一）与跳转页。
 * 展示时只给有权限的员工；计数来自各领域 TodoCountApi。未在目录中的类型不展示。
 *
 * <p>卡片的每个权限点都必须能打开它链接的页面（管理后台按菜单权限拦截无权页面，显示 403）；分组按业务领域（商品与库存、履约与仓储、
 * 客服与售后、资金与对账、系统与合规），不按角色（变更 iteration-5 #770、#773）。
 */
final class TodoCatalog {

    private TodoCatalog() {}

    record Entry(String type, String group, String title, List<String> permissions, String link) {}

    static final List<Entry> ENTRIES = List.of(
            // 商品与库存
            new Entry(
                    "SUBMISSION_PENDING_REVIEW",
                    "OPS",
                    "待审产品提交",
                    List.of(Permissions.PRODUCT_REVIEW),
                    "/product-reviews"),
            new Entry(
                    "OFFER_CONTENT_PENDING", "OPS", "待内容审核商品", List.of(Permissions.PRODUCT_REVIEW), "/product-reviews"),
            new Entry(
                    "LISTING_IN_REVIEW",
                    "OPS",
                    "审核中的发品提交",
                    List.of(Permissions.LISTING_SUBMISSION, Permissions.PRODUCT_REVIEW),
                    "/listing/submissions"),
            new Entry(
                    "INSPECTION_CASE_OPEN",
                    "OPS",
                    "待处理巡检案件",
                    List.of(Permissions.LISTING_INSPECTION),
                    "/listing/inspection"),
            new Entry("RULESET_PENDING_REVIEW", "OPS", "待复核合规规则", List.of(Permissions.LISTING_RULES), "/listing/rules"),
            new Entry(
                    "LISTING_REVIEW_OVERDUE",
                    "OPS",
                    "发品审核已超时",
                    List.of(Permissions.LISTING_SUBMISSION, Permissions.PRODUCT_REVIEW),
                    "/listing/submissions?overdue=1"),
            new Entry(
                    "SKILL_RELEASE_PENDING_REVIEW",
                    "OPS",
                    "发品技能包待复核",
                    List.of(Permissions.LISTING_SKILL_RELEASE),
                    "/system/skill-releases"),
            new Entry("PRICE_APPROVAL_PENDING", "OPS", "改价待审批", List.of(Permissions.PRODUCT_PRICE), "/prices"),
            new Entry(
                    "CUSTOMER_REVIEW_PENDING",
                    "OPS",
                    "评价待审核与举报",
                    List.of(Permissions.REVIEW_MODERATE),
                    "/customer-reviews"),
            new Entry("STOCK_LOW", "OPS", "库存预警", List.of(Permissions.INVENTORY_ADJUST), "/inventory?lowStock=1"),
            // 自营 COGS：在库但没有入库成本的 offer，出库按 0 记成本（变更 iteration-4 #400）
            new Entry("STOCK_COST_MISSING", "OPS", "库存缺成本", List.of(Permissions.INVENTORY_ADJUST), "/inventory"),
            // 供应链索赔：待提交的索赔草稿（平台 SPI 计划 S9；分组沿用固定的五组，见 platform-spi #910）
            new Entry("SUPPLY_CLAIM_PENDING", "OPS", "供应商索赔待提交", List.of(Permissions.SUPPLY_OPERATE), "/supply/claims"),
            // 智能选品：有授权合同的热度来源 30 天内到期（平台 SPI 计划 X1）
            new Entry(
                    "SELECTION_CONTRACT_EXPIRING",
                    "OPS",
                    "热度来源合同将到期",
                    List.of(Permissions.SELECTION_MANAGE),
                    "/selection/sources"),
            // 引流：社媒发布失败（不再自动重试）、到点待人工发布（新账号预热期）（平台 SPI 计划 G3；动作网关收件箱 N2 合并前的通知方式）
            new Entry("GROWTH_PUBLISH_FAILED", "OPS", "社媒发布失败", List.of(Permissions.GROWTH_EDIT), "/growth/posts"),
            new Entry("GROWTH_MANUAL_DUE", "OPS", "社媒帖子待人工发布", List.of(Permissions.GROWTH_EDIT), "/growth/posts"),
            new Entry(
                    "GROWTH_RESUME_SUGGESTED",
                    "OPS",
                    "暂停的社媒帖子可重新排期",
                    List.of(Permissions.GROWTH_REVIEW),
                    "/growth/posts"),
            // B2B 贸易站：已发布的展示内容里有停产产品（步 1 T3；不自动下架，由运营决定）
            new Entry(
                    "B2B_LISTING_PRODUCT_RETIRED",
                    "OPS",
                    "B2B 展示商品含停产产品",
                    List.of(Permissions.B2B_LISTING),
                    "/b2b/listings"),
            // B2B 商机（步 2 T7）：业务员的数按可见范围另算（DashboardController），主管看全部
            new Entry(
                    "B2B_OPPORTUNITY_NEW",
                    "OPS",
                    "B2B 新商机待跟进",
                    List.of(Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD),
                    "/b2b/opportunities?statuses=NEW&queue=SALES"),
            new Entry(
                    "B2B_FOLLOW_DUE",
                    "OPS",
                    "B2B 商机跟进到期",
                    List.of(Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD),
                    "/b2b/opportunities?followDue=1"),
            new Entry(
                    "B2B_OTHER_INQUIRY",
                    "OPS",
                    "B2B 供应商与其他来询",
                    List.of(Permissions.B2B_OPPORTUNITY_LEAD),
                    "/b2b/opportunities?statuses=NEW&queue=OTHER"),
            // 履约与仓储
            new Entry(
                    "LABEL_FAILED",
                    "WAREHOUSE",
                    "打单异常",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            new Entry(
                    "WAIT_OUTBOUND",
                    "WAREHOUSE",
                    "已打单待出库",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            new Entry(
                    "SHIP_DEADLINE_SOON",
                    "WAREHOUSE",
                    "24 小时内到发货截止",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            new Entry(
                    "SELLER_SHIP_PENDING",
                    "WAREHOUSE",
                    "商家配送待发货",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            new Entry(
                    "SELLER_SHIP_OVERDUE",
                    "WAREHOUSE",
                    "商家配送已迟发",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            new Entry(
                    "RESHIP_PENDING",
                    "WAREHOUSE",
                    "待补发",
                    List.of(Permissions.AFTERSALE_HANDLE, Permissions.FULFILLMENT_SHIP),
                    "/aftersales"),
            new Entry(
                    "RETURN_RECEIVED",
                    "WAREHOUSE",
                    "退货到仓待验收",
                    List.of(Permissions.AFTERSALE_INSPECT, Permissions.AFTERSALE_HANDLE),
                    "/aftersales"),
            new Entry(
                    "LOGISTICS_EXCEPTION",
                    "WAREHOUSE",
                    "物流异常包裹",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            new Entry(
                    "RETURNED_TO_SENDER",
                    "WAREHOUSE",
                    "退回发件人途中",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            new Entry(
                    "PICKUP_PREP_OVERDUE",
                    "WAREHOUSE",
                    "自提备货超时",
                    List.of(Permissions.FULFILLMENT_PICKUP),
                    "/fulfillment/pickups"),
            new Entry(
                    "PICKUP_TO_PREPARE",
                    "WAREHOUSE",
                    "待备货自提单",
                    List.of(Permissions.FULFILLMENT_PICKUP),
                    "/fulfillment/pickups"),
            new Entry(
                    "PICKUP_TO_CONFIRM",
                    "WAREHOUSE",
                    "待处理自提单（逾期催领、取消确认）",
                    List.of(Permissions.FULFILLMENT_PICKUP),
                    "/fulfillment/pickups?tab=TO_CONFIRM"),
            new Entry(
                    "INSTANT_TO_PREPARE",
                    "WAREHOUSE",
                    "待备货即时配送单",
                    List.of(Permissions.FULFILLMENT_PICKUP),
                    "/fulfillment/instant"),
            new Entry(
                    "INSTANT_ATTENTION",
                    "WAREHOUSE",
                    "待处理即时配送单（没人接单、没叫成、没送到）",
                    List.of(Permissions.FULFILLMENT_PICKUP),
                    "/fulfillment/instant?tab=ATTENTION"),
            new Entry(
                    "WORK_ORDER_UNASSIGNED",
                    "WAREHOUSE",
                    "待派服务工单",
                    List.of(Permissions.FULFILLMENT_SERVICE_DISPATCH),
                    "/fulfillment/work-orders"),
            new Entry(
                    "VIRTUAL_FULFILLMENT_FAILED",
                    "WAREHOUSE",
                    "数字凭证 / 服务券发放失败",
                    List.of(Permissions.FULFILLMENT_CREDENTIAL),
                    "/fulfillment/credentials"),
            // 客服与售后
            new Entry("CASE_UNASSIGNED", "CS", "待分配工单", List.of(Permissions.CS_CASE), "/cs/cases"),
            new Entry("CASE_SLA_BREACHING", "CS", "即将超时 / 已超时工单", List.of(Permissions.CS_CASE), "/cs/cases"),
            new Entry("CASE_ESCALATED", "CS", "已超时升级工单", List.of(Permissions.CS_CASE), "/cs/cases?sla=ESCALATED"),
            new Entry("COMPLAINT_PENDING_RULING", "CS", "待裁决投诉", List.of(Permissions.CS_COMPLAINT), "/cs/complaints"),
            new Entry(
                    "NOTICE_PENDING_REVIEW",
                    "CS",
                    "待判定举报与侵权通知",
                    List.of(Permissions.CS_COMPLAINT, Permissions.CS_IP_NOTICE),
                    "/cs/complaints"),
            new Entry(
                    "NOTICE_RESTORE_DUE", "CS", "反通知等待期届满（恢复或维持）", List.of(Permissions.CS_IP_NOTICE), "/cs/complaints"),
            // B2B 在线聊天：买家留言、没回完就关闭、提交了联系方式的会话；进坐席台处理
            new Entry(
                    "CHAT_PENDING",
                    "CS",
                    "B2B 聊天待跟进",
                    List.of(Permissions.CHAT_AGENT, Permissions.CHAT_MANAGE),
                    "/chat/desk"),
            new Entry("WAIT_SELLER_AUDIT", "CS", "售后待审核", List.of(Permissions.AFTERSALE_HANDLE), "/aftersales"),
            new Entry("WAIT_SELLER_RECEIVE", "CS", "退货在途与待验收", List.of(Permissions.AFTERSALE_HANDLE), "/aftersales"),
            new Entry(
                    "CLAIM_DEADLINE_SOON",
                    "WAREHOUSE",
                    "承运商理赔 7 天内截止",
                    List.of(Permissions.FULFILLMENT_SHIP),
                    "/fulfillment/shipping"),
            // 资金与对账
            new Entry(
                    "SUPPLY_RECON_DIFF",
                    "FINANCE",
                    "供应商余额对账差异",
                    List.of(Permissions.SUPPLY_FINANCE),
                    "/supply/wallet-recon"),
            new Entry(
                    "SUPPLY_WALLET_LOW",
                    "FINANCE",
                    "供应商余额低于水位",
                    List.of(Permissions.SUPPLY_FINANCE),
                    "/supply/wallet-recon"),
            new Entry(
                    "RECONCILE_DIFF_OPEN",
                    "FINANCE",
                    "支付对账差异",
                    List.of(Permissions.PAYMENT_RECONCILE),
                    "/payment/reconcile"),
            new Entry(
                    "REFUND_OFFLINE_PENDING",
                    "FINANCE",
                    "线下退款待登记",
                    List.of(Permissions.PAYMENT_REFUND_MANAGE),
                    "/payment/ops"),
            new Entry("REFUND_FAILED", "CS", "售后退款失败", List.of(Permissions.AFTERSALE_HANDLE), "/aftersales"),
            new Entry(
                    "REFUND_EXCEPTION_OPEN",
                    "FINANCE",
                    "退款异常待处理",
                    List.of(Permissions.PAYMENT_REFUND_EXCEPTION),
                    "/payment/refund-exceptions"),
            new Entry(
                    "DISPUTE_EVIDENCE_DUE",
                    "FINANCE",
                    "拒付待举证",
                    List.of(Permissions.PAYMENT_DISPUTE),
                    "/payment/disputes"),
            new Entry(
                    "COMPENSATION_PENDING_APPROVAL",
                    "FINANCE",
                    "赔付单待审批",
                    List.of(Permissions.CS_COMPENSATION_APPROVE),
                    "/cs/compensations"),
            new Entry(
                    "AMOUNT_DIFF_OPEN",
                    "FINANCE",
                    "金额对账差异",
                    List.of(Permissions.SETTLEMENT_READ),
                    "/settlement/reconciliation"),
            new Entry(
                    "TAX_NEXUS_ATTENTION",
                    "FINANCE",
                    "经济关联接近或达到阈值（未登记的州）",
                    List.of(Permissions.TAX_CONFIG),
                    "/settlement/tax"),
            // 系统与合规
            new Entry("JOB_FAILING", "ADMIN", "定时任务失败或超期", List.of(Permissions.SYSTEM_JOB), "/system/jobs"),
            new Entry(
                    "CONSISTENCY_DIFF_OPEN",
                    "FINANCE",
                    "钱货一致性异常",
                    List.of(Permissions.SETTLEMENT_READ),
                    "/settlement/reconciliation"),
            new Entry("INVENTORY_RECON_DIFF", "OPS", "库存对账差异", List.of(Permissions.INVENTORY_ADJUST), "/inventory"),
            // 隐私请求：进行中且 7 天内到期 / 已超期（用户模块 PrivacyTodoCounts；切片 U，变更 iteration-4 #326）
            new Entry(
                    "PRIVACY_REQUEST_DUE_SOON",
                    "ADMIN",
                    "隐私请求 7 天内到期 / 已超期",
                    List.of(Permissions.PRIVACY_HANDLE),
                    "/privacy"));
}
