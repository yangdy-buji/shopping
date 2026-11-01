package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.Money;

/**
 * 分录。amount 一律为正数，方向用 D / C 表示；负数金额按反方向记（如净额为负的合同负债记借方）。
 *
 * @param direction D 借 / C 贷
 */
public record Posting(String accountCode, String direction, Money amount) {

    public static Posting debit(String account, Money amount) {
        return amount.isNegative() ? new Posting(account, "C", amount.negate()) : new Posting(account, "D", amount);
    }

    public static Posting credit(String account, Money amount) {
        return amount.isNegative() ? new Posting(account, "D", amount.negate()) : new Posting(account, "C", amount);
    }
}
