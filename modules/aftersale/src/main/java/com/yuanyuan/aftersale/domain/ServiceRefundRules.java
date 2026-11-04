package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;

/**
 * 主商品退款时服务子行的联动规则（售后“增值服务”；专题“增值服务”售后表；迭代 6 切片 6A）。纯函数。
 */
public final class ServiceRefundRules {

    public static final String SELLER_FAULT = "SELLER_FAULT";
    public static final String ALWAYS = "ALWAYS";
    public static final String NEVER = "NEVER";

    /** 联动动作。 */
    public enum Linked {
        /** 未开工：取消工单并退服务费。 */
        CANCEL_AND_REFUND,
        /** 已完工且规则允许：退服务费（工单保持完工）。 */
        REFUND_COMPLETED,
        /** 不退（已开工、已完工规则不允许、工单已结束且售后已处理）。 */
        NONE
    }

    private ServiceRefundRules() {}

    /**
     * @param completedServiceRefund 下单时快照的 completedServiceRefund，空按 SELLER_FAULT
     * @param mainResponsibility 主售后单的责任方
     */
    public static Linked linked(
            WorkOrderStatus status, String completedServiceRefund, Responsibility mainResponsibility) {
        if (status.cancellable()) {
            return Linked.CANCEL_AND_REFUND;
        }
        if (status != WorkOrderStatus.COMPLETED) {
            return Linked.NONE;
        }
        String rule = completedServiceRefund == null ? SELLER_FAULT : completedServiceRefund;
        boolean refund = switch (rule) {
            case ALWAYS -> true;
            case NEVER -> false;
            default -> mainResponsibility == Responsibility.SELLER;
        };
        return refund ? Linked.REFUND_COMPLETED : Linked.NONE;
    }

    /** 主商品退了 mainRefunded 件时服务行要退的数量：不超过服务行剩余。 */
    public static java.math.BigDecimal linkedQuantity(
            java.math.BigDecimal mainRefunded, java.math.BigDecimal remaining) {
        return mainRefunded.min(remaining);
    }
}
