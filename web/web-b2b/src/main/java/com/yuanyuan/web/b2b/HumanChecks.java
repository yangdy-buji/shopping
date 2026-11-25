package com.yuanyuan.web.b2b;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 取 {@link HumanCheck} 实现；没有实现而 Turnstile 已启用时拒绝（宁可不开聊天，也不放过验证）。 */
@Component
class HumanChecks {

    private final ObjectProvider<HumanCheck> delegate;
    private final boolean turnstileEnabled;

    HumanChecks(
            ObjectProvider<HumanCheck> delegate,
            @Value("${shop.channel.turnstile.enabled:false}") boolean turnstileEnabled) {
        this.delegate = delegate;
        this.turnstileEnabled = turnstileEnabled;
    }

    void require(String token, String ip) {
        HumanCheck check = delegate.getIfAvailable();
        if (check != null) {
            check.require(token, ip);
        } else if (turnstileEnabled) {
            throw new BizException(CommonError.COMMON_FORBIDDEN);
        }
    }
}
