package com.yuanyuan.user.domain;

import static com.yuanyuan.user.api.Permissions.*;

import java.util.List;
import java.util.Set;

/**
 * 预设角色定义（变更 5-#785）：本地 admin_role 预置行（id 1–8、29–33）在全部迁移执行后的最终状态，配上 Passport 预设角色的稳定键。
 * Passport 目录登记（{@code CatalogRegistration}）与迁移导入的 presetIds 都以这里为准。
 *
 * <p>来源：V202611090902（id 1–6）、V202612217503（7 客服主管 = 当时的客服 + 追加码）、V202612222403（8 运维）、
 * V202612223702（29 法务）、V202612228402（30 技师、31 风控）、V202612229306（8 运维追加 spi:read、spi:manage）、V202612229318（2 自营运营追加 analytics:read、analytics:link）、V202612229339（2 自营运营追加 supply:read、supply:manage，5 财务追加 supply:read）、V202612229389（2 自营运营追加 agent:inbox）、V202612229418（5 财务追加 supply:finance）、V202612229432（32 B2B 业务员、33 B2B 主管）、V202612229461（32、33 追加商机、联系方式与聊天权限）、V202612229512（4 客服、7 客服主管追加 agent:inbox、review:reply，7 追加 fulfillment:voucher:redeem，2 自营运营追加 agent:inbox-all；变更 5-#795）、V202612229782（33 B2B 主管追加 b2b:cost，b2b-#44），以及其后对预置角色追加授权的各迁移。
 * app 的 {@code PresetRolesTest} 在空库跑完全部迁移后逐行比对，改了授权迁移须同步本类。
 */
public final class PresetRoles {

    /**
     * @param localId 本地 admin_role.id
     * @param key Passport 预设角色稳定键
     * @param name 角色名（与 admin_role.name 一致）
     * @param permissions 权限码；admin 为 {@code *}
     */
    public record PresetRole(long localId, String key, String name, Set<String> permissions) {
        public PresetRole {
            permissions = Set.copyOf(permissions);
        }
    }

    /** Passport 内置的管理员预设键（持有 {@code *}，不由应用登记）。 */
    public static final String ADMIN_KEY = "admin";

    public static final List<PresetRole> ALL = List.of(
            new PresetRole(1, ADMIN_KEY, "管理员", Set.of("*")),
            new PresetRole(
                    2,
                    "self_ops",
                    "自营运营",
                    Set.of(
                            AFTERSALE_HANDLE,
                            AFTERSALE_INSPECT,
                            AGENT_ASSET,
                            AGENT_INBOX,
                            AGENT_INBOX_ALL,
                            ANALYTICS_LINK,
                            ANALYTICS_READ,
                            CMS_HOME,
                            CMS_PAGE,
                            EXT_DEFINITION,
                            EXT_TAG,
                            FULFILLMENT_CREDENTIAL,
                            FULFILLMENT_RISK_REVIEW,
                            GROWTH_ACCOUNT,
                            GROWTH_EDIT,
                            GROWTH_READ,
                            GROWTH_REVIEW,
                            FULFILLMENT_SERVICE_DISPATCH,
                            FULFILLMENT_SERVICE_PROVIDER,
                            FULFILLMENT_SETTING,
                            FULFILLMENT_SHIP,
                            FULFILLMENT_PICKUP,
                            FULFILLMENT_VOUCHER_REDEEM,
                            INVENTORY_ADJUST,
                            INVENTORY_WAREHOUSE,
                            MERCHANT_MANAGE,
                            LISTING_INSPECTION,
                            LISTING_RULES,
                            LISTING_SKILL_RELEASE,
                            LISTING_SUBMISSION,
                            MERCHANT_STORE,
                            NOTIFICATION_TEMPLATE,
                            PRODUCT_CATEGORY,
                            PRODUCT_OFFER,
                            PRODUCT_OFFER_CAPABILITY,
                            PRODUCT_PRICE,
                            PRODUCT_REVIEW,
                            PROMOTION_ISSUE,
                            PROMOTION_MANAGE,
                            REPORT_DASHBOARD,
                            REVIEW_MODERATE,
                            REVIEW_REPLY,
                            SEARCH_OPS,
                            SELECTION_MANAGE,
                            SELECTION_READ,
                            SUPPLY_MANAGE,
                            SUPPLY_OPERATE,
                            SUPPLY_READ,
                            TRADE_ORDER_OPERATE,
                            TRADE_ORDER_READ)),
            new PresetRole(
                    3,
                    "warehouse",
                    "仓库",
                    Set.of(
                            AFTERSALE_INSPECT,
                            FULFILLMENT_SETTING,
                            FULFILLMENT_SHIP,
                            INVENTORY_ADJUST,
                            INVENTORY_WAREHOUSE)),
            new PresetRole(
                    4,
                    "cs",
                    "客服",
                    Set.of(
                            AFTERSALE_HANDLE,
                            AGENT_INBOX,
                            CS_CASE,
                            CS_COMPENSATION,
                            CS_COMPLAINT,
                            FULFILLMENT_RISK_REVIEW,
                            FULFILLMENT_PICKUP,
                            FULFILLMENT_VOUCHER_REDEEM,
                            REVIEW_REPLY,
                            TRADE_ORDER_OPERATE,
                            TRADE_ORDER_READ,
                            USER_READ)),
            new PresetRole(
                    5,
                    "finance",
                    "财务",
                    Set.of(
                            CS_COMPENSATION,
                            CS_COMPENSATION_APPROVE,
                            CS_COMPENSATION_PAYOUT,
                            INVENTORY_OPENING_BALANCE,
                            PAYMENT_DISPUTE,
                            PAYMENT_DISPUTE_ACCEPT,
                            PAYMENT_READ,
                            PAYMENT_RECONCILE,
                            PAYMENT_REFUND_EXCEPTION,
                            PAYMENT_REFUND_MANAGE,
                            REPORT_DASHBOARD,
                            SETTLEMENT_READ,
                            SETTLEMENT_SELLER,
                            SUPPLY_FINANCE,
                            SUPPLY_READ,
                            TAX_CONFIG,
                            TRADE_ORDER_READ)),
            new PresetRole(
                    6,
                    "compliance",
                    "合规",
                    Set.of(
                            EXT_DEFINITION,
                            EXT_TAG,
                            LISTING_INSPECTION,
                            LISTING_RULES,
                            MERCHANT_REVIEW,
                            NOTIFICATION_LOG,
                            PRIVACY_HANDLE,
                            PRODUCT_REVIEW,
                            REVIEW_MODERATE,
                            SYSTEM_AUDIT)),
            new PresetRole(
                    7,
                    "cs_lead",
                    "客服主管",
                    Set.of(
                            AFTERSALE_FORCE_REFUND,
                            AFTERSALE_HANDLE,
                            AGENT_INBOX,
                            CS_CASE,
                            CS_COMPENSATION,
                            CS_COMPENSATION_APPROVE,
                            CS_COMPLAINT,
                            CS_SETTINGS,
                            FULFILLMENT_RISK_REVIEW,
                            FULFILLMENT_PICKUP,
                            FULFILLMENT_VOUCHER_REDEEM,
                            NOTIFICATION_LOG,
                            REVIEW_REPLY,
                            TRADE_ORDER_OPERATE,
                            TRADE_ORDER_READ,
                            USER_BAN,
                            USER_READ)),
            new PresetRole(
                    8,
                    "ops",
                    "运维",
                    Set.of(NOTIFICATION_LOG, SPI_MANAGE, SPI_READ, SYSTEM_AUDIT, SYSTEM_CONFIG, SYSTEM_JOB)),
            new PresetRole(29, "legal", "法务", Set.of(CS_CASE, CS_COMPLAINT, CS_IP_NOTICE)),
            new PresetRole(30, "technician", "技师", Set.of(FULFILLMENT_SERVICE_TECHNICIAN)),
            new PresetRole(31, "risk", "风控", Set.of(PAYMENT_READ, RISK_MANAGE, TRADE_ORDER_READ, USER_BAN, USER_READ)),
            new PresetRole(32, "b2b_sales", "B2B 业务员", Set.of(B2B_CONTACT, B2B_LISTING, B2B_OPPORTUNITY, CHAT_AGENT)),
            new PresetRole(
                    33,
                    "b2b_lead",
                    "B2B 主管",
                    Set.of(
                            B2B_CONTACT,
                            B2B_COST,
                            B2B_KB,
                            B2B_LISTING,
                            B2B_OPPORTUNITY,
                            B2B_OPPORTUNITY_LEAD,
                            B2B_PUBLISH,
                            CHAT_AGENT,
                            CHAT_MANAGE)));

    private PresetRoles() {}
}
