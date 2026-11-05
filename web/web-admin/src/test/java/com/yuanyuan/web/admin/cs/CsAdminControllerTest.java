package com.yuanyuan.web.admin.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import org.junit.jupiter.api.Test;

class CsAdminControllerTest {

    @Test
    void slaFilterAcceptsOnlyKnownValues() {
        assertThat(CsAdminController.slaFilter(null)).isNull();
        assertThat(CsAdminController.slaFilter(" ")).isNull();
        assertThat(CsAdminController.slaFilter("BREACHING")).isEqualTo("BREACHING");
        assertThat(CsAdminController.slaFilter("BREACHED")).isEqualTo("BREACHED");
        assertThatThrownBy(() -> CsAdminController.slaFilter("SOON"))
                .isInstanceOf(BizException.class)
                .hasMessage("sla must be BREACHING, BREACHED or ESCALATED.");
    }
}
