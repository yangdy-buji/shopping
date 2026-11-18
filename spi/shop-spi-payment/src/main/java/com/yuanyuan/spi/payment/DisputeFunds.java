package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;

/** 拒付的一笔渠道余额交易：amount 负 = 扣款、正 = 返还；fee 正 = 平台付出、负 = 退回。 */
public record DisputeFunds(String balanceTxnId, Money amount, Money fee) {}
