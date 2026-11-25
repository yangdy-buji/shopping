package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import org.junit.jupiter.api.Test;

class B2bSettingsReplyToTest {

    static String replyTo(String configured) {
        SysConfig config = mock(SysConfig.class);
        when(config.getString(eq("b2b.reply-to"), any())).thenReturn(configured);
        return new B2bSettings(mock(FeatureFlags.class), config).replyTo();
    }

    @Test
    void anInvalidReplyToFallsBackToTheDefault() {
        assertThat(replyTo(" sales@voyageseekllc.com ")).isEqualTo("sales@voyageseekllc.com");
        for (String bad :
                new String[] {"", "Partners <a@b.com>", "a@b.com, c@d.com", "a@b.com\nBcc: c@d.com", "nope"}) {
            assertThat(replyTo(bad)).isEqualTo("partners@voyageseekllc.com");
        }
    }
}
