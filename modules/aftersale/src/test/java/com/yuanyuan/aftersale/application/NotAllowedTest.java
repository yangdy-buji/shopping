package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 不可申请售后的原因按站点语言（cn-#76）：中国站全部中文，美国站文案不变。 */
class NotAllowedTest {

    @Test
    void chinaSiteIsChineseAndUsSiteKeepsEnglish() {
        for (NotAllowed r : NotAllowed.values()) {
            assertThat(r.text(true)).matches("[\\u4e00-\\u9fff，]+。");
            assertThat(r.text(false)).isASCII();
        }
        assertThat(NotAllowed.OPEN_REQUEST.text(false)).isEqualTo("There is already an open request for this item.");
    }
}
