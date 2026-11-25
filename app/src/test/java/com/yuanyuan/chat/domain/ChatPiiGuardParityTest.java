package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.api.PiiMode;
import com.yuanyuan.agent.domain.PiiGuard;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 脱敏范围不小于网关 PiiGuard 的 CONVERSATION 模式：否则买家正常留个电话，整轮就被网关拦下。 */
class ChatPiiGuardParityTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a.b+c@acme.co.uk, A_B%x@sub.acme.io",
                "mailto:jane@acme.com?subject=x",
                "+1 415 555 0132 / +14155550132 / +1-415-555-0132 / +1 (415) 555-0132",
                "(415) 555-0132; (415)5550132; 415-555-0132; 415.555.0132; 415 555 0132; 1-415-555-0132",
                "+86 138 0013 8000, +8613800138000, +44 (0)20 7946 0958, +852 2345 6789",
                "4242 4242 4242 4242 / 4242424242424242 / 4242-4242-4242-4242 / 378282246310005",
                "ids 42424242424242421, 5555 5555 5555 4444 123",
                "phone 4155550132 or call me at +442079460958",
                "tel: 415-555-0132, whatsapp +44 7911 123456, 微信: abc_123, 手机13800138000",
                "a@b.com415-555-0132+8613800138000"
            })
    void whatTheGuardBlocksIsScrubbedFirst(String text) {
        assertThat(PiiGuard.check(Map.of("m", text), PiiMode.CONVERSATION, Set.of()))
                .isPresent();
        ChatPiiScrubber s = new ChatPiiScrubber();
        String scrubbed = s.scrub(text);
        assertThat(PiiGuard.check(Map.of("m", scrubbed), PiiMode.CONVERSATION, Set.of()))
                .as(scrubbed)
                .isEmpty();
        assertThat(s.restore(scrubbed)).isEqualTo(text);
    }
}
