package com.yuanyuan.cs.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.BizException;
import org.junit.jupiter.api.Test;

/** 客服入参校验文案（提示文案 I18N 第二阶段 Y 组，设计变更 iteration-4 #270）：英文与迁移前逐字一致，字段名作参数、details 保留 field。 */
class CsSupportMessageTest {

    @Test
    void requiredAndTooLongKeepTheirEnglish() {
        BizException required = catchThrowableOfType(BizException.class, () -> CsSupport.require(" ", "content", 10));
        assertThat(required.getMessage()).isEqualTo("content is required.");
        assertThat(required.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.cs.fieldRequired");
        assertThat(required.details()).containsEntry("field", "content");

        BizException tooLong =
                catchThrowableOfType(BizException.class, () -> CsSupport.require("x".repeat(2001), "content", 2000));
        // 数字参数在构造时转字符串，不按 Locale 加千分位
        assertThat(tooLong.getMessage()).isEqualTo("content is too long (max 2000).");
        assertThat(tooLong.messageArgs()).containsExactly("content", "2000");
    }
}
