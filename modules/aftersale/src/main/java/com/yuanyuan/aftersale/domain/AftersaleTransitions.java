package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 售后单状态迁移表（设计“售后单状态机”与领域模型 AftersaleStatus.NEXT）。api 只给枚举，迁移规则集中在这里；
 * 仓储层用条件更新（WHERE status = from AND version = ?）落库。
 */
public final class AftersaleTransitions {

    private static final Map<AftersaleStatus, Set<AftersaleStatus>> NEXT = new EnumMap<>(AftersaleStatus.class);

    static {
        NEXT.put(AftersaleStatus.INTERCEPTING, EnumSet.of(AftersaleStatus.REFUNDING, AftersaleStatus.CLOSED));
        NEXT.put(
                AftersaleStatus.WAIT_SELLER_AUDIT,
                EnumSet.of(
                        AftersaleStatus.REFUNDING,
                        AftersaleStatus.WAIT_BUYER_RETURN,
                        AftersaleStatus.RESHIPPING,
                        AftersaleStatus.REJECTED,
                        AftersaleStatus.CLOSED));
        NEXT.put(
                AftersaleStatus.WAIT_BUYER_RETURN,
                EnumSet.of(AftersaleStatus.WAIT_SELLER_RECEIVE, AftersaleStatus.CLOSED));
        NEXT.put(
                AftersaleStatus.WAIT_SELLER_RECEIVE,
                EnumSet.of(AftersaleStatus.REFUNDING, AftersaleStatus.RESHIPPING, AftersaleStatus.REJECTED));
        NEXT.put(
                AftersaleStatus.REJECTED,
                EnumSet.of(AftersaleStatus.WAIT_SELLER_AUDIT, AftersaleStatus.INTERVENING, AftersaleStatus.CLOSED));
        NEXT.put(
                AftersaleStatus.INTERVENING,
                EnumSet.of(AftersaleStatus.REFUNDING, AftersaleStatus.RESHIPPING, AftersaleStatus.CLOSED));
        NEXT.put(AftersaleStatus.REFUNDING, EnumSet.of(AftersaleStatus.REFUNDED));
        NEXT.put(AftersaleStatus.RESHIPPING, EnumSet.of(AftersaleStatus.RESHIPPED, AftersaleStatus.REFUNDING));
        NEXT.put(AftersaleStatus.REFUNDED, EnumSet.noneOf(AftersaleStatus.class));
        NEXT.put(AftersaleStatus.RESHIPPED, EnumSet.noneOf(AftersaleStatus.class));
        NEXT.put(AftersaleStatus.CLOSED, EnumSet.noneOf(AftersaleStatus.class));
    }

    private AftersaleTransitions() {}

    public static boolean canMove(AftersaleStatus from, AftersaleStatus to) {
        return NEXT.get(from).contains(to);
    }

    public static boolean isFinal(AftersaleStatus s) {
        return s == AftersaleStatus.REFUNDED || s == AftersaleStatus.RESHIPPED || s == AftersaleStatus.CLOSED;
    }

    /** 不允许的迁移抛 AFTERSALE_STATE_INVALID。 */
    public static void check(AftersaleStatus from, AftersaleStatus to) {
        if (!canMove(from, to)) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "transition", from, to));
        }
    }

    public static void require(AftersaleStatus actual, AftersaleStatus... expected) {
        for (AftersaleStatus e : expected) {
            if (e == actual) {
                return;
            }
        }
        throw new BizException(
                AftersaleError.AFTERSALE_STATE_INVALID,
                MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "status", actual));
    }
}
