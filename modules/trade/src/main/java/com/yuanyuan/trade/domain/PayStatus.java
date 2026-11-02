package com.yuanyuan.trade.domain;

/**
 * 父单支付状态 parent_order.pay_status（专题“交易状态机与钱货一致性”§6）：UNPAID → PAID（支付成功）或 UNPAID → CLOSED（关单），二者互斥，
 * 由条件更新 WHERE pay_status = 'UNPAID' 保证先到者生效。库里存枚举名。
 */
public enum PayStatus {
    UNPAID,
    PAID,
    CLOSED;

    /** 库里的字符串是否为本状态（null 安全）。 */
    public boolean is(String value) {
        return name().equals(value);
    }
}
