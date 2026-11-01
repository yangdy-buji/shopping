package com.yuanyuan.promotion.api;

import java.math.BigDecimal;
import java.util.List;

/**
 * 买赠规则：门槛按满减后的参与金额或参与件数判断。
 *
 * @param threshold AMOUNT：美元；QUANTITY：件数；买就送 = QUANTITY 1
 * @param repeatable true = 每满一次送一份
 * @param chooseCount = pool.size() 为全送，小于则为 M 选 N
 * @param perBuyerLimit 每人（合并身份）最多份数，null 不限
 */
public record GiftRule(
        GiftTrigger trigger,
        BigDecimal threshold,
        boolean repeatable,
        int perOrderMax,
        List<GiftOption> pool,
        int chooseCount,
        Integer perBuyerLimit,
        String returnPolicyText) {}
