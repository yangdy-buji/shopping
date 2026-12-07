package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 变更 iteration-5 #836：隐私导出每类最多一万条，超出才算截断（并记 ERROR）。 */
class PrivacyExportLimitTest {

    @Test
    void limitIsTenThousandPerKind() {
        long limit = (long) PrivacyExportAssembler.MAX_PAGES * PrivacyExportAssembler.PAGE_SIZE;
        assertThat(limit).isEqualTo(10_000);
        assertThat(PrivacyExportAssembler.truncated("orders", limit)).isFalse();
        assertThat(PrivacyExportAssembler.truncated("orders", limit + 1)).isTrue();
    }
}
