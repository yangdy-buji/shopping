package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.Money;

/**
 * 分录。amount 一律为正数，方向用 D / C 表示；负数金额按反方向记（如净额为负的合同负债记借方）。
 *
 * @param direction D 借 / C 贷
 */
public record Posting(String accountCode, String direction, Money amount) {

    /** 借方（ledger_posting.direction）。 */
    public static final String DEBIT = "D";
    /** 贷方（ledger_posting.direction）。 */
    public static final String CREDIT = "C";

    public static Posting debit(String account, Money amount) {
        return amount.isNegative()
                ? new Posting(account, CREDIT, amount.negate())
                : new Posting(account, DEBIT, amount);
    }

    public static Posting credit(String account, Money amount) {
        return amount.isNegative()
                ? new Posting(account, DEBIT, amount.negate())
                : new Posting(account, CREDIT, amount);
    }
}
