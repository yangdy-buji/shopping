package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class HumanChecksTest {

    static HumanChecks checks(HumanCheck impl, boolean turnstile) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        if (impl != null) {
            beans.registerSingleton("impl", impl);
        }
        return new HumanChecks(beans.getBeanProvider(HumanCheck.class), turnstile);
    }

    /** 没有实现：Turnstile 没启用放行，启用了一律拒绝。 */
    @Test
    void withoutAnImplementationItNeverSkipsAnEnabledCheck() {
        assertThatCode(() -> checks(null, false).require(null, "203.0.113.7")).doesNotThrowAnyException();
        assertThatThrownBy(() -> checks(null, true).require("x".repeat(20), "203.0.113.7"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON_FORBIDDEN"));
    }

    @Test
    void theImplementationDecides() {
        List<String> seen = new ArrayList<>();
        checks((token, ip) -> seen.add(token + "@" + ip), true).require("t", "203.0.113.7");
        assertThat(seen).containsExactly("t@203.0.113.7");
    }
}
