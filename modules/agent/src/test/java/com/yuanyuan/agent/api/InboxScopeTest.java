package com.yuanyuan.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 变更 5-#795：客服的收件箱只限客服类动作。 */
class InboxScopeTest {

    @Test
    void customerServiceCoversOnlyCsActionsAndReviewReply() {
        InboxScope cs = InboxScope.of(false);
        assertThat(cs).isEqualTo(InboxScope.CUSTOMER_SERVICE);
        assertThat(cs.covers("cs.classify")).isTrue();
        assertThat(cs.covers("cs.reply.general")).isTrue();
        assertThat(cs.covers("cs.reply.order-status")).isTrue();
        assertThat(cs.covers("review.reply")).isTrue();
        // 同属 AI 角色 cs、但不归客服处理的动作
        assertThat(cs.covers("review.moderate")).isFalse();
        assertThat(cs.covers("dispute.evidence.prepare")).isFalse();
        assertThat(cs.covers("product.title.update")).isFalse();
        assertThat(cs.covers("patrol.finding")).isFalse();
        assertThat(cs.covers("csx.other")).isFalse();
        assertThat(cs.covers(null)).isFalse();
    }

    @Test
    void allCoversEverything() {
        InboxScope all = InboxScope.of(true);
        assertThat(all).isEqualTo(InboxScope.ALL);
        assertThat(all.covers("product.title.update")).isTrue();
        assertThat(all.covers("patrol.finding")).isTrue();
        assertThat(all.covers("cs.reply.general")).isTrue();
    }
}
