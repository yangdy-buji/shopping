package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Map;

/**
 * 税务结果的计价视图（由交易把 channel-tax 的 TaxQuote 映射而来）。税由引擎按行返回，计价不再自行四舍五入。
 * 设计的 TaxQuote 只有一个 calculationId 与 freightTax，没有州规定费用与降级标记；Stripe Tax 一次计算只有一个发货地，
 * 这里按子单（分组）给出 calculationId、运费税与 REGULATORY_FEE（变更 #13）。
 *
 * @param taxByLine lineKey → 行税额
 * @param groups 子单级：计算 ID、运费税与州规定费用
 * @param estimated 任一分组按州基础税率估算（订单打标 tax_estimated，事后补算，差额平台承担）
 */
public record TaxResult(Map<String, Money> taxByLine, List<GroupTax> groups, boolean estimated) {

    /**
     * @param calculationId 税务计算 ID（SUBMIT 记入该子单 TAX 明细 source_id，支付成功后 commit）；降级估算时为空
     * @param regulatoryFees 州规定费用，按费用代码（如 CO_RETAIL_DELIVERY_FEE）
     */
    public record GroupTax(
            String groupKey,
            String calculationId,
            Money freightTax,
            Map<String, Money> regulatoryFees,
            boolean estimated) {}
}
