package com.yuanyuan.cs.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 投诉工单主题按站点语言（cn-#76）：买家在“我的客服工单”里看到。 */
class ComplaintSubjectTest {

    @Test
    void followsTheSiteLanguage() {
        assertThat(ComplaintService.subject("S1", "NOT_AS_DESCRIBED", false))
                .isEqualTo("Complaint about order S1 (not as described)");
        assertThat(ComplaintService.subject("S1", "NOT_AS_DESCRIBED", true)).isEqualTo("投诉订单 S1（与描述不符）");
        assertThat(ComplaintService.subject("S1", "OTHER", true)).isEqualTo("投诉订单 S1（其他）");
    }
}
