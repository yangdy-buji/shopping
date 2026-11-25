package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class B2bConfigControllerTest {

    static ResponseEntity<B2bConfigController.B2bConfigView> call(Set<String> on, Map<String, String> params) {
        FeatureFlags flags = (key, ctx) -> on.contains(key);
        SysConfig config = key -> Optional.ofNullable(params.get(key));
        return new B2bConfigController(flags, config).config();
    }

    @Test
    void everythingIsOffByDefault() {
        ResponseEntity<B2bConfigController.B2bConfigView> r = call(Set.of(), Map.of());
        assertThat(r.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(r.getBody())
                .isEqualTo(new B2bConfigController.B2bConfigView(
                        false, false, false, false, false, null, null, "2026-11", 10_485_760L, 5));
    }

    @Test
    void followsFlagsAndParameters() {
        var v = call(
                        Set.of("b2b.inquiry", "b2b.account", "chat.enabled", "chat.ai"),
                        Map.of(
                                "b2b.consent-version", "2027-01",
                                "b2b.upload.max-bytes", "1048576",
                                "b2b.upload.max-files", "2"))
                .getBody();
        assertThat(v.inquiryEnabled()).isTrue();
        assertThat(v.accountEnabled()).isTrue();
        assertThat(v.chatEnabled()).isTrue();
        assertThat(v.aiEnabled()).isTrue();
        // 没有真实在线坐席不显示在线
        assertThat(v.humanOnline()).isFalse();
        assertThat(v.consentVersion()).isEqualTo("2027-01");
        assertThat(v.uploadMaxBytes()).isEqualTo(1_048_576L);
        assertThat(v.uploadMaxFiles()).isEqualTo(2);
    }

    @Test
    void aiNeedsChat() {
        assertThat(call(Set.of("chat.ai"), Map.of()).getBody().aiEnabled()).isFalse();
    }
}
