package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 完成说明按整条原因汇总（6B 发现 VARCHAR(500) 把回执截成半句，变更 iteration-5 #280）。 */
class PrivacyCompletionNoteTest {

    @Test
    void noReasonsMeansNoNote() {
        assertThat(PrivacyTaskService.summaryOf(Set.of())).isNull();
    }

    @Test
    void everyReasonIsKeptWholeWellPastTheOldLimit() {
        Set<String> reasons = new LinkedHashSet<>();
        for (String module : List.of("trade", "fulfillment", "aftersale", "settlement", "payment", "cs", "user")) {
            reasons.add(module + " records are kept " + "for tax and accounting ".repeat(9) + "until the period ends");
        }
        String note = PrivacyTaskService.summaryOf(reasons);
        assertThat(note.length()).isGreaterThan(500).isLessThanOrEqualTo(PrivacyTaskService.NOTE_MAX);
        assertThat(reasons).allSatisfy(reason -> assertThat(note).contains(reason));
    }

    @Test
    void overTheColumnLengthDropsWholeReasonsNeverHalfASentence() {
        Set<String> reasons = new LinkedHashSet<>();
        for (int i = 0; i < 40; i++) {
            reasons.add("Reason " + i + " " + "x".repeat(200) + " end");
        }
        String note = PrivacyTaskService.summaryOf(reasons);
        assertThat(note.length()).isLessThanOrEqualTo(PrivacyTaskService.NOTE_MAX);
        assertThat(note).endsWith(" end").contains("Reason 0 ").doesNotContain("Reason 39 ");
    }
}
