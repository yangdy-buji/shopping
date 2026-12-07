package com.yuanyuan.invoice.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 变更 iteration-5 #826：“提交超时 + 查无”的重提有次数上限与退避，不再立即重提、无限循环。 */
class InvoiceProcessorBackoffTest {

    @Test
    void resubmitAfterUnknownBacksOffAndGivesUp() {
        assertThat(InvoiceProcessor.resubmitDelay(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(InvoiceProcessor.resubmitDelay(2)).isEqualTo(Duration.ofMinutes(5));
        int max = InvoiceProcessor.SUBMIT_BACKOFF.size();
        assertThat(InvoiceProcessor.resubmitDelay(max)).isEqualTo(InvoiceProcessor.SUBMIT_BACKOFF.get(max - 1));
        assertThat(InvoiceProcessor.resubmitDelay(max + 1)).isNull();
        // 每次等待都大于 0：不会在同一轮任务里原地重提
        for (int n = 1; n <= max; n++) {
            assertThat(InvoiceProcessor.resubmitDelay(n)).isPositive();
        }
    }
}
