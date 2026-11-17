package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.SpiException.Kind;
import java.time.Duration;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SpiExceptionTest {

    @Test
    void hasTheNineKindsFromTheSupplyDesign() {
        assertThat(Arrays.stream(Kind.values()).map(Enum::name))
                .containsExactly(
                        "RETRYABLE",
                        "RATE_LIMITED",
                        "QUOTA_EXHAUSTED",
                        "AUTH_FAILED",
                        "ACCOUNT_SUSPENDED",
                        "INVALID_REQUEST",
                        "BUSINESS_REJECTED",
                        "UNKNOWN_OUTCOME",
                        "UNSUPPORTED");
        assertThat(Arrays.stream(Kind.values()).filter(Kind::retryable))
                .containsExactly(Kind.RETRYABLE, Kind.RATE_LIMITED);
    }

    @Test
    void factoriesSetKindAndDetails() {
        IllegalStateException cause = new IllegalStateException("read timed out");
        assertThat(SpiException.retryable("5xx").kind()).isEqualTo(Kind.RETRYABLE);
        assertThat(SpiException.retryable("5xx", cause).getCause()).isSameAs(cause);
        assertThat(SpiException.quotaExhausted("q").kind()).isEqualTo(Kind.QUOTA_EXHAUSTED);
        assertThat(SpiException.authFailed("a").kind()).isEqualTo(Kind.AUTH_FAILED);
        assertThat(SpiException.accountSuspended("s").kind()).isEqualTo(Kind.ACCOUNT_SUSPENDED);
        assertThat(SpiException.invalidRequest("i").kind()).isEqualTo(Kind.INVALID_REQUEST);
        assertThat(new SpiException(Kind.UNKNOWN_OUTCOME, "x").getCause()).isNull();

        SpiException limited = SpiException.rateLimited("429", Duration.ofSeconds(3));
        assertThat(limited.kind()).isEqualTo(Kind.RATE_LIMITED);
        assertThat(limited.retryAfter()).contains(Duration.ofSeconds(3));
        assertThat(limited.reasonCode()).isEmpty();

        SpiException rejected = SpiException.businessRejected("OUT_OF_STOCK", "sold out");
        assertThat(rejected.kind()).isEqualTo(Kind.BUSINESS_REJECTED);
        assertThat(rejected.reasonCode()).contains("OUT_OF_STOCK");
        assertThat(rejected.retryAfter()).isEmpty();

        SpiException unknown = SpiException.unknownOutcome("timeout", cause);
        assertThat(unknown.kind()).isEqualTo(Kind.UNKNOWN_OUTCOME);
        assertThat(unknown.getCause()).isSameAs(cause);

        SpiException unsupported = SpiException.unsupported("cancel");
        assertThat(unsupported.kind()).isEqualTo(Kind.UNSUPPORTED);
        assertThat(unsupported).hasMessage("unsupported operation: cancel");
    }

    @Test
    void notSentMarksRequestsTheRuntimeNeverSent() {
        SpiException notSent = SpiException.notSent("circuit open: stripe");
        assertThat(notSent.kind()).isEqualTo(Kind.RETRYABLE);
        assertThat(notSent.notSent()).isTrue();
        assertThat(notSent).hasMessage("circuit open: stripe");
        IllegalStateException cause = new IllegalStateException("bulkhead full");
        assertThat(SpiException.notSent("rejected", cause).getCause()).isSameAs(cause);
        assertThat(SpiException.notSent("rejected", cause).notSent()).isTrue();
        assertThat(SpiException.retryable("5xx").notSent()).isFalse();
        assertThat(SpiException.unknownOutcome("timeout", null).notSent()).isFalse();
        assertThat(SpiException.rateLimited("429", null).notSent()).isFalse();
    }

    @Test
    void invalidRequestCanCarryAContractReasonCode() {
        SpiException plain = SpiException.invalidRequest("bad");
        assertThat(plain.kind()).isEqualTo(Kind.INVALID_REQUEST);
        assertThat(plain.reasonCode()).isEmpty();
        SpiException withReason = SpiException.invalidRequest("TOKEN_INVALID", "no such order");
        assertThat(withReason.kind()).isEqualTo(Kind.INVALID_REQUEST);
        assertThat(withReason.reasonCode()).contains("TOKEN_INVALID");
        assertThat(withReason.notSent()).isFalse();
        assertThat(withReason).hasMessage("no such order");
    }
}
