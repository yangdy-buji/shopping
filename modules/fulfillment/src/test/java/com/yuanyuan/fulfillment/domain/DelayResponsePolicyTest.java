package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.DelayConsent;
import com.yuanyuan.fulfillment.api.DelayNoticeOutcome;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 延迟通知的可回复判定（展示与执行共用）。 */
class DelayResponsePolicyTest {

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    static final Instant LATER = NOW.plusSeconds(3600);
    static final Instant EARLIER = NOW.minusSeconds(3600);

    static DelayResponsePolicy.Facts facts(String response, boolean consentRequired, Instant deadline) {
        return new DelayResponsePolicy.Facts(response, true, true, false, consentRequired, deadline, NOW);
    }

    @Test
    void pendingNoticeBeforeDeadlineCanConsentOrCancel() {
        var f = facts(null, true, LATER);
        assertThat(DelayResponsePolicy.canConsent(f)).isTrue();
        assertThat(DelayResponsePolicy.canCancel(f)).isTrue();
        assertThat(DelayResponsePolicy.outcome(f)).isEqualTo(DelayNoticeOutcome.PENDING);
        assertThat(DelayResponsePolicy.consent(null)).isEqualTo(DelayConsent.NONE);
    }

    @Test
    void expressConsentRequiredIsClosedAfterDeadlineEvenBeforeTheJobRuns() {
        var f = facts(null, true, EARLIER);
        assertThat(DelayResponsePolicy.canConsent(f)).isFalse();
        assertThat(DelayResponsePolicy.canCancel(f)).isFalse();
    }

    @Test
    void deemedTypeCanStillCancelAfterDeadline() {
        var pendingJob = facts(null, false, EARLIER);
        assertThat(DelayResponsePolicy.canConsent(pendingJob)).isFalse();
        assertThat(DelayResponsePolicy.canCancel(pendingJob)).isTrue();
        var deemed = facts("DEEMED", false, EARLIER);
        assertThat(DelayResponsePolicy.canCancel(deemed)).isTrue();
        assertThat(DelayResponsePolicy.outcome(deemed)).isEqualTo(DelayNoticeOutcome.DEEMED);
        assertThat(DelayResponsePolicy.consent("DEEMED")).isEqualTo(DelayConsent.DEEMED);
    }

    @Test
    void consentedBuyerCanCancelBeforeShipmentButCancelIsFinal() {
        var consented = facts("CONSENT", true, EARLIER);
        assertThat(DelayResponsePolicy.canConsent(consented)).isFalse();
        assertThat(DelayResponsePolicy.canCancel(consented)).isTrue();
        assertThat(DelayResponsePolicy.outcome(consented)).isEqualTo(DelayNoticeOutcome.CONSENTED);
        var canceled = facts("CANCEL", true, LATER);
        assertThat(DelayResponsePolicy.canConsent(canceled)).isFalse();
        assertThat(DelayResponsePolicy.canCancel(canceled)).isFalse();
        assertThat(DelayResponsePolicy.outcome(canceled)).isEqualTo(DelayNoticeOutcome.DECLINED);
    }

    @Test
    void supersededShippedOrCanceledNoticesAreClosed() {
        var superseded = new DelayResponsePolicy.Facts("CONSENT", false, true, false, true, LATER, NOW);
        assertThat(DelayResponsePolicy.canCancel(superseded)).isFalse();
        var shipped = new DelayResponsePolicy.Facts(null, true, false, false, true, LATER, NOW);
        assertThat(DelayResponsePolicy.canConsent(shipped)).isFalse();
        assertThat(DelayResponsePolicy.outcome(shipped)).isEqualTo(DelayNoticeOutcome.CLOSED);
        var shippedInTime = new DelayResponsePolicy.Facts("EXPIRED", true, false, false, true, EARLIER, NOW);
        assertThat(DelayResponsePolicy.outcome(shippedInTime)).isEqualTo(DelayNoticeOutcome.CLOSED);
        var autoCanceled = new DelayResponsePolicy.Facts("EXPIRED", true, true, true, true, EARLIER, NOW);
        assertThat(DelayResponsePolicy.outcome(autoCanceled)).isEqualTo(DelayNoticeOutcome.AUTO_CANCELED);
        assertThat(DelayResponsePolicy.canCancel(autoCanceled)).isFalse();
        var sellerOverdue = new DelayResponsePolicy.Facts(null, true, true, true, false, LATER, NOW);
        assertThat(DelayResponsePolicy.canConsent(sellerOverdue)).isFalse();
        assertThat(DelayResponsePolicy.outcome(sellerOverdue)).isEqualTo(DelayNoticeOutcome.AUTO_CANCELED);
    }
}
