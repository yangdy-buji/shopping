package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.Objects;

/**
 * 合单支付的子单：一个商家的一笔订单，货款直接进这个商家在渠道的账户并冻结，等平台分账（契约 1.5，#1070）。
 *
 * @param splitNo 子单号，渠道侧的商户订单号；固定为「支付流水号_两位序号」，接入包据此从子单找回合单
 * @param channelAccountId 收款商家在渠道的账户号
 * @param amount 买家为这笔订单付的钱
 * @param subsidy 平台要补给商家的钱（平台券），没有为 0；多数渠道要求下单时就声明
 */
public record PaymentSplit(String splitNo, String channelAccountId, Money amount, Money subsidy) {

    public PaymentSplit {
        Objects.requireNonNull(splitNo, "splitNo");
        Objects.requireNonNull(channelAccountId, "channelAccountId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(subsidy, "subsidy");
    }
}
