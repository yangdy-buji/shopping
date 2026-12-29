package com.yuanyuan.spi.payment;

import java.util.List;
import java.util.Objects;

/**
 * 进件申请的状态（契约 1.5，#1070）。
 *
 * @param channelAccountId 渠道给商家的账户号，开通后才能收款；没有时为空
 * @param actionUrl 要商家本人用微信扫码打开的页面（签约、法人验证）；没有时为空
 * @param notes 渠道给的说明：驳回原因，或账户验证要打的款
 */
public record ApplymentStatus(State state, String channelAccountId, String actionUrl, List<String> notes) {

    public ApplymentStatus {
        Objects.requireNonNull(state, "state");
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    public enum State {
        /** 渠道审核中。 */
        REVIEWING,
        /** 要商家从对公账户打一笔验证款，或做法人验证。 */
        NEED_VERIFY,
        /** 审核通过，等商家扫码签约。 */
        NEED_SIGN,
        /** 被驳回，改了资料可以再交。 */
        REJECTED,
        /** 已开通，可以收款。 */
        ACTIVE,
        /** 已冻结或作废。 */
        DISABLED
    }
}
