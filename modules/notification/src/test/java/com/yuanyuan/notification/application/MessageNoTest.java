package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MessageNoTest {
    /** 回归：曾用 base64url 去掉 - 与 _ 后截取，偶发长度不足而越界。 */
    @Test
    void alwaysSixteenCharsAndUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 20_000; i++) {
            String no = NotificationSendService.newMessageNo();
            assertThat(no).matches("M[0-9A-F]{15}");
            seen.add(no);
        }
        assertThat(seen).hasSize(20_000);
    }
}
