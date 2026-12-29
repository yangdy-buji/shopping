package com.yuanyuan.report.domain;

import java.util.Map;

/** 科目中文名（资金与结算 §5 科目表）；带子科目的按前缀匹配（如 PLATFORM_CLEARING:STRIPE）。 */
public final class LedgerAccounts {

    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("PLATFORM_CLEARING", "平台渠道待清算资金"),
            Map.entry("SELLER_PENDING", "商家待结算"),
            Map.entry("SELLER_RESERVE", "商家预留"),
            Map.entry("SELLER_DEBT", "商家欠款"),
            Map.entry("SELF_REVENUE", "自营收入"),
            Map.entry("COMMISSION_INCOME", "佣金收入"),
            Map.entry("MARKETING_EXPENSE", "营销费用"),
            Map.entry("DEFERRED_REVENUE", "合同负债"),
            Map.entry("SALES_TAX_PAYABLE", "应交销售税"),
            Map.entry("CHANNEL_FEE", "渠道手续费"),
            Map.entry("LOGISTICS_RECEIVABLE", "应收面单邮费"),
            Map.entry("SELLER_DEPOSIT", "商家保证金"),
            Map.entry("COMPENSATION_ADVANCE", "先行赔付待扣回"),
            Map.entry("PENALTY_INCOME", "罚款收入"),
            Map.entry("BUYER_RECEIPT_SUSPENSE", "待匹配收款"),
            Map.entry("REFUND_SUSPENSE", "待匹配退款"),
            Map.entry("PLATFORM_BANK", "平台银行存款"),
            Map.entry("DISPUTE_HOLD", "拒付扣留"),
            Map.entry("DISPUTE_LOSS", "拒付损失"),
            Map.entry("DISPUTE_FEE", "拒付费"),
            Map.entry("SELF_LOGISTICS_COST", "自营物流成本"),
            Map.entry("LOGISTICS_PAYABLE", "应付物流供应商"),
            Map.entry("SELF_COGS", "自营销售成本"),
            Map.entry("CONSIGNMENT_COGS", "联营销售成本"),
            Map.entry("DROPSHIP_COGS", "直发销售成本"),
            Map.entry("SUPPLIER_PREPAID", "供应商预付款"),
            Map.entry("SUPPLIER_CLAIM_RECEIVABLE", "供应商索赔应收"),
            Map.entry("INVENTORY_ASSET", "库存商品"),
            Map.entry("PURCHASE_PAYABLE", "应付采购款"),
            Map.entry("INVENTORY_GAIN_LOSS", "存货盘盈盘亏"),
            Map.entry("OPENING_BALANCE_EQUITY", "期初权益"),
            Map.entry("BAD_DEBT_EXPENSE", "坏账损失"),
            Map.entry("COMPENSATION_COUPON_LIABILITY", "赔付券负债"),
            Map.entry("COMPENSATION_BREAKAGE", "赔付券过期收入"),
            Map.entry("COMPENSATION_EXPENSE", "客服赔付费用"));

    private LedgerAccounts() {}

    public static String name(String accountCode) {
        if (accountCode == null) {
            return "";
        }
        int colon = accountCode.indexOf(':');
        String base = colon < 0 ? accountCode : accountCode.substring(0, colon);
        return NAMES.getOrDefault(base, "");
    }
}
