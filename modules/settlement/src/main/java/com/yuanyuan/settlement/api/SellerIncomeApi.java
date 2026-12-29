package com.yuanyuan.settlement.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 平台入驻商家一段时间的收入，按季向税务部门报送用（iteration-5 #1073）。销售按付款入账日、退款按退款入账日归属；只含平台入驻的订单：
 * 联营订单的销售方是平台，不在报送范围。
 */
public interface SellerIncomeApi {

    /** @param from 含；@param to 不含。没有任何收入与退款的商家不出现。 */
    List<SellerIncome> income(Instant from, Instant to);

    /**
     * @param sales 商家收入总额，含平台出资的优惠与运费
     * @param refunds 退款冲减，正数
     * @param platformFees 付给平台的佣金与其他费用（已减去退还的）
     * @param orders 净订单数：付款的子单 − 已全额退款的子单，部分退款不减
     */
    record SellerIncome(
            long sellerId,
            BigDecimal sales,
            BigDecimal refunds,
            BigDecimal platformFees,
            long orders,
            String currency) {

        public BigDecimal net() {
            return sales.subtract(refunds);
        }
    }
}
