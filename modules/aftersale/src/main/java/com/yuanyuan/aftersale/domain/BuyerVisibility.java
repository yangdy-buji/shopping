package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.api.ActorType;
import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.OrderAftersaleProgress;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

/**
 * 买家可见口径（变更 iteration-5 #740、#743）。
 * <ul>
 *   <li>时间线：动作由买家端按 i18n 文案映射；日志正文多为内部记录（政策命中码、验收分级、金额、包裹号），买家视图只保留写给买家的正文：
 *       卖家 / 平台的拒绝理由与协商留言、买家自己填写的申请说明，以及系统写给买家的退货跟进说明（面单生成失败可改自寄 #711、
 *       退货包裹被退回 / 投递异常 #713）
 *   <li>订单进度：子单下任一售后单退款中 → REFUND_IN_PROGRESS；否则有拦截中的取消 → CANCELING
 * </ul>
 */
public final class BuyerVisibility {

    private static final Set<AftersaleAction> STAFF_MESSAGES =
            Set.of(AftersaleAction.REJECT, AftersaleAction.NEGOTIATE);
    private static final Set<AftersaleAction> BUYER_TEXT = Set.of(AftersaleAction.APPLY, AftersaleAction.MODIFY);
    private static final Set<AftersaleAction> SYSTEM_NOTICES =
            Set.of(AftersaleAction.RETURN_LABEL_FAILED, AftersaleAction.RETURN_EXCEPTION);

    private BuyerVisibility() {}

    /** 时间线正文是否给买家看。 */
    public static boolean showContent(ActorType actor, AftersaleAction action) {
        if (actor == ActorType.BUYER) {
            return BUYER_TEXT.contains(action);
        }
        if (actor == ActorType.SYSTEM) {
            return SYSTEM_NOTICES.contains(action);
        }
        return (actor == ActorType.SELLER || actor == ActorType.PLATFORM) && STAFF_MESSAGES.contains(action);
    }

    public static Optional<OrderAftersaleProgress> orderProgress(Collection<AftersaleStatus> statuses) {
        if (statuses.contains(AftersaleStatus.REFUNDING)) {
            return Optional.of(OrderAftersaleProgress.REFUND_IN_PROGRESS);
        }
        if (statuses.contains(AftersaleStatus.INTERCEPTING)) {
            return Optional.of(OrderAftersaleProgress.CANCELING);
        }
        return Optional.empty();
    }
}
