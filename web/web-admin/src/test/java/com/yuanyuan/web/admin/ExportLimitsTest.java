package com.yuanyuan.web.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 同步导出行数上限（变更 iteration-5 #823）：取运行参数，空、非法或越界时用缺省值。 */
class ExportLimitsTest {

    static ExportLimits with(String value) {
        return new ExportLimits(key -> ExportLimits.KEY.equals(key) ? Optional.ofNullable(value) : Optional.empty());
    }

    @Test
    void defaultsWhenNotConfigured() {
        assertThat(with(null).maxRows()).isEqualTo(10_000);
    }

    @Test
    void usesTheConfiguredValue() {
        assertThat(with("50000").maxRows()).isEqualTo(50_000);
        assertThat(with(" 200000 ").maxRows()).isEqualTo(200_000);
    }

    @Test
    void fallsBackOnInvalidOrOutOfRangeValues() {
        assertThat(with("abc").maxRows()).isEqualTo(10_000);
        assertThat(with("0").maxRows()).isEqualTo(10_000);
        assertThat(with("-5").maxRows()).isEqualTo(10_000);
        assertThat(with("200001").maxRows()).isEqualTo(10_000);
    }
}
