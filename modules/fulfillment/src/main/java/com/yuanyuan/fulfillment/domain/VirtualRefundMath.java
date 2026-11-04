package com.yuanyuan.fulfillment.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 虚拟商品退款金额（专题“虚拟商品与租赁”按比例退款；迭代 5 切片 5A）。纯函数，金额两位小数、向下取整到分。
 */
public final class VirtualRefundMath {

    private VirtualRefundMath() {}

    /**
     * 行实付按份拆分：前 n − 1 份各取 floor(pay ÷ n)，最后一份吸收尾差（发券 / 发凭证时写入每张券 / 每份凭证）。
     */
    public static List<BigDecimal> split(BigDecimal linePay, int units) {
        if (units < 1) {
            throw new IllegalArgumentException("units must be positive");
        }
        BigDecimal each = linePay.divide(BigDecimal.valueOf(units), 2, RoundingMode.DOWN);
        List<BigDecimal> out = new ArrayList<>(units);
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < units - 1; i++) {
            out.add(each);
            sum = sum.add(each);
        }
        out.add(linePay.subtract(sum).setScale(2, RoundingMode.UNNECESSARY));
        return out;
    }

    /**
     * 一张服务券退 uses 次的金额。累计口径：退款后累计已退次数 k 的累计可退 = floor(pay × k ÷ total)；
     * 退完该券最后的剩余（k + used + expired = total）时取 pay − floor(pay × (used + expired) ÷ total)，消除尾差。
     * 本次金额 = 累计可退 − 已退金额（不小于 0）。
     *
     * @param pay 本券分摊的实付
     * @param refundedAmount 本券已退金额
     * @param refundedUses 本券已退次数（不含本次）
     */
    public static BigDecimal voucherRefund(
            BigDecimal pay, BigDecimal refundedAmount, int total, int used, int expired, int refundedUses, int uses) {
        if (uses <= 0 || total <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        int k = refundedUses + uses;
        BigDecimal cumulative;
        if (k + used + expired >= total) {
            cumulative = pay.subtract(floor(pay, used + expired, total));
        } else {
            cumulative = floor(pay, k, total);
        }
        BigDecimal amount = cumulative.subtract(refundedAmount);
        return amount.signum() < 0 ? BigDecimal.ZERO.setScale(2) : amount.setScale(2, RoundingMode.DOWN);
    }

    /**
     * 凭证按份退：与售后按件上限同口径——floor(行实付 × q ÷ 行份数)；本次退完该行全部未退份数时取行实付 − 行已退。
     *
     * @param lineUnits 行份数
     * @param refundedUnits 行已退份数（不含本次）
     */
    public static BigDecimal credentialRefund(
            BigDecimal linePay, BigDecimal lineRefunded, int lineUnits, int refundedUnits, int units) {
        if (units <= 0 || lineUnits <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        if (refundedUnits + units >= lineUnits) {
            BigDecimal rest = linePay.subtract(lineRefunded);
            return rest.signum() < 0 ? BigDecimal.ZERO.setScale(2) : rest.setScale(2, RoundingMode.DOWN);
        }
        return floor(linePay, units, lineUnits);
    }

    static BigDecimal floor(BigDecimal pay, int part, int total) {
        return pay.multiply(BigDecimal.valueOf(part)).divide(BigDecimal.valueOf(total), 2, RoundingMode.DOWN);
    }
}
