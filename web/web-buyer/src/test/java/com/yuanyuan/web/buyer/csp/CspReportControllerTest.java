package com.yuanyuan.web.buyer.csp;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class CspReportControllerTest {

    @Test
    void countsViolationsAndReturnsNoContent() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        CspReportController controller = new CspReportController(meters);

        assertThat(controller
                        .report("{\"csp-report\":{\"blocked-uri\":\"https://evil.example/x.js\"}}")
                        .getStatusCode()
                        .value())
                .isEqualTo(204);
        controller.report("x".repeat(CspReportController.MAX_LOGGED_CHARS + 10));
        controller.report(null);

        assertThat(meters.counter("csp_violation_total").count()).isEqualTo(3.0);
    }
}
