package com.yuanyuan.spi.logistics;

import com.yuanyuan.common.Money;

/**
 * @param rateId 不透明的报价引用，购买时原样带回
 * @param carrierCode 标准承运商码
 * @param serviceLevel 标准服务码
 * @param estDays 预计天数，未知为空
 */
public record RateQuote(String rateId, String carrierCode, String serviceLevel, Money rate, Integer estDays) {}
