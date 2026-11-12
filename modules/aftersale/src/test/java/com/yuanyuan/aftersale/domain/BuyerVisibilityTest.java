package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.api.ActorType;
import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.OrderAftersaleProgress;
import java.util.List;
import org.junit.jupiter.api.Test;

class BuyerVisibilityTest {

    /** 买家时间线（变更 iteration-5 #740）：只保留拒绝理由、协商留言与买家自己写的说明；系统记录（政策命中码、验收分级、金额、包裹号）不给买家。 */
    @Test
    void buyerTimelineKeepsOnlyMessagesWrittenForTheBuyer() {
        assertThat(BuyerVisibility.showContent(ActorType.SELLER, AftersaleAction.REJECT))
                .isTrue();
        assertThat(BuyerVisibility.showContent(ActorType.PLATFORM, AftersaleAction.REJECT))
                .isTrue();
        assertThat(BuyerVisibility.showContent(ActorType.SELLER, AftersaleAction.NEGOTIATE))
                .isTrue();
        assertThat(BuyerVisibility.showContent(ActorType.BUYER, AftersaleAction.APPLY))
                .isTrue();
        assertThat(BuyerVisibility.showContent(ActorType.BUYER, AftersaleAction.MODIFY))
                .isTrue();

        assertThat(BuyerVisibility.showContent(ActorType.SYSTEM, AftersaleAction.APPROVE))
                .isFalse(); // IN_WINDOW
        assertThat(BuyerVisibility.showContent(ActorType.SYSTEM, AftersaleAction.REFUND_REQUESTED))
                .isFalse();
        assertThat(BuyerVisibility.showContent(ActorType.SYSTEM, AftersaleAction.RETURN_SIGNED))
                .isFalse(); // 签收邮编
        assertThat(BuyerVisibility.showContent(ActorType.PLATFORM, AftersaleAction.INSPECT))
                .isFalse();
        assertThat(BuyerVisibility.showContent(ActorType.SYSTEM, AftersaleAction.REJECT))
                .isFalse();
        assertThat(BuyerVisibility.showContent(ActorType.BUYER, AftersaleAction.TRANSFERRED_TO_CS))
                .isFalse();
    }

    /** 订单进度（变更 iteration-5 #743）：退款中优先于拦截中，其余为空。 */
    @Test
    void orderProgress() {
        assertThat(BuyerVisibility.orderProgress(List.of())).isEmpty();
        assertThat(BuyerVisibility.orderProgress(List.of(AftersaleStatus.REFUNDED, AftersaleStatus.CLOSED)))
                .isEmpty();
        assertThat(BuyerVisibility.orderProgress(List.of(AftersaleStatus.INTERCEPTING)))
                .contains(OrderAftersaleProgress.CANCELING);
        assertThat(BuyerVisibility.orderProgress(List.of(AftersaleStatus.INTERCEPTING, AftersaleStatus.REFUNDING)))
                .contains(OrderAftersaleProgress.REFUND_IN_PROGRESS);
    }
}
