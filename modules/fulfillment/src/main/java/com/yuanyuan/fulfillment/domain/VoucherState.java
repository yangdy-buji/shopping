package com.yuanyuan.fulfillment.domain;

import java.time.Instant;

/**
 * 服务券聚合的状态与次数（履约“领域模型”Voucher；迭代 5 切片 5A）。纯 Java：应用层读出行 → 调用这里的方法 → 按 version 条件更新写回。
 *
 * <p>次数守恒：used + frozen + refunded + expired ≤ total（库里另有 CHECK 约束兜底）。“退款中”由 frozen &gt; 0 派生，不单设状态。
 * 状态：UNUSED → PARTIALLY_USED → USED_UP；未用完可部分 / 全部退款（REFUNDED 只在从未核销且全部退完时）；到期 EXPIRED
 * （自动退款策略保留剩余次数等售后退款，其他策略把剩余次数记为 expired 作废）。
 */
public final class VoucherState {

    public static final String UNUSED = "UNUSED";
    public static final String PARTIALLY_USED = "PARTIALLY_USED";
    public static final String USED_UP = "USED_UP";
    public static final String REFUNDED = "REFUNDED";
    public static final String EXPIRED = "EXPIRED";

    private final int total;
    private int used;
    private int frozen;
    private int refunded;
    private int expired;
    private String status;

    public VoucherState(int total, int used, int frozen, int refunded, int expired, String status) {
        this.total = total;
        this.used = used;
        this.frozen = frozen;
        this.refunded = refunded;
        this.expired = expired;
        this.status = status;
    }

    public int total() {
        return total;
    }

    public int used() {
        return used;
    }

    public int frozen() {
        return frozen;
    }

    public int refunded() {
        return refunded;
    }

    public int expired() {
        return expired;
    }

    public String status() {
        return status;
    }

    /** 可核销 / 可冻结的剩余次数。 */
    public int remaining() {
        return Math.max(0, total - used - frozen - refunded - expired);
    }

    public boolean refunding() {
        return frozen > 0;
    }

    /** 已到终态：用完、全部退款，或到期且没有待退的剩余与冻结。 */
    public boolean settled() {
        if (frozen > 0) {
            return false;
        }
        return USED_UP.equals(status) || REFUNDED.equals(status) || (EXPIRED.equals(status) && remaining() == 0);
    }

    /**
     * 核销前置校验；返回不可核销的原因（文案变体），可核销返回 null。部分冻结时未冻结次数仍可核销。
     *
     * @param storeEligible 门店在适用范围内且启用
     */
    public String redeemBlock(
            Instant validFrom, Instant validTo, Instant now, boolean storeEligible, int uses, int maxPerRedemption) {
        if (EXPIRED.equals(status) || (validTo != null && now.isAfter(validTo))) {
            return "expired";
        }
        if (REFUNDED.equals(status)) {
            return "closed";
        }
        if (USED_UP.equals(status)) {
            return "usedUp";
        }
        if (validFrom != null && now.isBefore(validFrom)) {
            return "notStarted";
        }
        if (!storeEligible) {
            return "storeNotEligible";
        }
        if (remaining() == 0) {
            return frozen > 0 ? "refunding" : "usedUp";
        }
        if (uses < 1 || uses > maxPerRedemption) {
            return "perRedemption";
        }
        if (uses > remaining()) {
            return "insufficient";
        }
        return null;
    }

    public void redeem(int uses) {
        if (uses < 1 || uses > remaining()) {
            throw new IllegalStateException("not enough remaining uses");
        }
        used += uses;
        status = remaining() == 0 && frozen == 0 ? USED_UP : PARTIALLY_USED;
    }

    /** 撤销核销（误操作）：次数回到可用。 */
    public void reverse(int uses) {
        if (uses < 1 || uses > used) {
            throw new IllegalStateException("cannot reverse more than used");
        }
        used -= uses;
        if (!EXPIRED.equals(status)) {
            status = used == 0 ? UNUSED : PARTIALLY_USED;
        }
    }

    public void freeze(int uses) {
        if (uses < 1 || uses > remaining()) {
            throw new IllegalStateException("not enough remaining uses to freeze");
        }
        frozen += uses;
    }

    /** 退款成功：冻结的次数转入已退。 */
    public void confirmRefund(int uses) {
        if (uses < 0 || uses > frozen) {
            throw new IllegalStateException("cannot refund more than frozen");
        }
        frozen -= uses;
        refunded += uses;
        if (EXPIRED.equals(status)) {
            return;
        }
        if (remaining() == 0 && frozen == 0) {
            status = used == 0 ? REFUNDED : USED_UP;
        } else {
            status = used == 0 ? UNUSED : PARTIALLY_USED;
        }
    }

    /** 退款失败或售后关闭：冻结的次数回到可用。 */
    public void unfreeze(int uses) {
        if (uses < 0 || uses > frozen) {
            throw new IllegalStateException("cannot unfreeze more than frozen");
        }
        frozen -= uses;
        if (!EXPIRED.equals(status)) {
            status = used == 0 ? UNUSED : remaining() == 0 && frozen == 0 ? USED_UP : PARTIALLY_USED;
        }
    }

    /**
     * 到期：autoRefund 时保留剩余次数（售后退款后到终态），否则剩余次数记为 expired 作废。返回到期时未用未退的次数。
     */
    public int expire(boolean autoRefund) {
        int unused = remaining();
        if (!autoRefund) {
            expired += unused;
        }
        status = EXPIRED;
        return unused;
    }
}
