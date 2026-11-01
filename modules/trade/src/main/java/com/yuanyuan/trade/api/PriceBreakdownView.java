package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;

/**
 * 金额汇总（结算页、订单详情、收据）。优惠类金额为正数展示（如 orderPromo = 10.00 表示减 $10）。
 * payAmount = itemAmount − orderPromo − coupon + freight − shippingDiscount + tax + regulatoryFee。
 *
 * @param regulatoryFee 州规定费用（如科罗拉多零售配送费），收据单列；设计 PriceBreakdownView 无此字段，按“价格与金额一致性”§4.3 补充（变更 #13）
 * @param saved 相对标准价与优惠合计节省的金额
 */
public record PriceBreakdownView(
        Money itemAmount,
        Money orderPromo,
        Money coupon,
        Money freight,
        Money shippingDiscount,
        Money tax,
        Money regulatoryFee,
        Money payAmount,
        Money saved) {}
