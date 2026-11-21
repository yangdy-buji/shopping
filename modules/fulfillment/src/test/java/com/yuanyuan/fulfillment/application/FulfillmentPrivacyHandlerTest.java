package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 履约隐私处理器的回执口径（变更 iteration-5 #284）。 */
class FulfillmentPrivacyHandlerTest {

    final ServiceProofPurge purge = mock(ServiceProofPurge.class);
    final PrivacyTaskApi tasks = mock(PrivacyTaskApi.class);
    final LegalHoldApi holds = mock(LegalHoldApi.class);
    final FulfillmentPrivacyHandler handler = new FulfillmentPrivacyHandler(purge, tasks, holds);

    static PrivacyRequestCreated event(String action, long userId, List<String> modules) {
        return new PrivacyRequestCreated(
                "e1", "PR1", Instant.EPOCH, "PR1", action, action, userId, null, Instant.EPOCH, modules, null);
    }

    static PrivacyRequestCreated delete(long userId) {
        return event("DELETE", userId, List.of("fulfillment"));
    }

    @Test
    void ignoresRequestsForOtherModulesAndCorrections() {
        handler.on(event("DELETE", 7, List.of("user")));
        handler.on(event("CORRECT", 7, List.of("fulfillment")));
        verifyNoInteractions(tasks, purge);
    }

    @Test
    void exportReportsTheCount() {
        when(purge.countOfBuyer(7)).thenReturn(3);
        PrivacyTaskReport r = handler.export(event("EXPORT", 7, List.of("fulfillment")));
        assertThat(r.action()).isEqualTo(TaskAction.EXPORT);
        assertThat(r.status()).isEqualTo(TaskStatus.DONE);
        assertThat(r.affectedRows()).isEqualTo(3);
    }

    @Test
    void reportReachesTheTaskApi() {
        when(purge.eraseOfBuyer(7)).thenReturn(new ServiceProofPurge.Result(1, 0, 0));
        handler.on(delete(7));
        verify(tasks)
                .reportTask(new PrivacyTaskReport(
                        "PR1",
                        "fulfillment",
                        TaskAction.DELETE,
                        TaskStatus.DONE,
                        FulfillmentPrivacyHandler.RETAINED,
                        1,
                        null));
    }

    @Test
    void guestRequestsTouchNothingButKeepTheRetentionNote() {
        PrivacyTaskReport r = handler.erase(delete(0));
        assertThat(r.status()).isEqualTo(TaskStatus.DONE);
        assertThat(r.retainedReason()).isEqualTo(FulfillmentPrivacyHandler.RETAINED);
        verifyNoInteractions(purge);
    }

    @Test
    void legalHoldOnTheAccountSkipsDeletion() {
        when(holds.isHeld(LegalHoldApi.SCOPE_USER, "7")).thenReturn(true);
        PrivacyTaskReport r = handler.erase(delete(7));
        assertThat(r.status()).isEqualTo(TaskStatus.DONE);
        assertThat(r.affectedRows()).isZero();
        assertThat(r.retainedReason()).contains(FulfillmentPrivacyHandler.KEPT_IN_USE);
        verify(purge, never()).eraseOfBuyer(7);
    }

    @Test
    void keptPhotosAreDisclosedInTheReceipt() {
        when(purge.eraseOfBuyer(7)).thenReturn(new ServiceProofPurge.Result(2, 1, 0));
        PrivacyTaskReport r = handler.erase(delete(7));
        assertThat(r.affectedRows()).isEqualTo(2);
        assertThat(r.retainedReason())
                .contains(FulfillmentPrivacyHandler.RETAINED)
                .contains(FulfillmentPrivacyHandler.KEPT_IN_USE);
    }

    @Test
    void objectFailureReportsFailedSoItCanBeRetried() {
        when(purge.eraseOfBuyer(7)).thenReturn(new ServiceProofPurge.Result(2, 0, 1));
        PrivacyTaskReport r = handler.erase(delete(7));
        assertThat(r.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(r.error()).contains("1 service proof");
    }

    /** privacy_task.retained_reason 是 VARCHAR(255)，超长会被截成半句。 */
    @Test
    void longestRetainedReasonFitsTheTaskColumn() {
        String longest = FulfillmentPrivacyHandler.RETAINED + "; " + FulfillmentPrivacyHandler.KEPT_IN_USE;
        assertThat(longest.length()).isLessThanOrEqualTo(255);
    }
}
