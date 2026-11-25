package com.yuanyuan.web.b2b;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** 允许匿名的接口（配置、询盘、附件、聊天）判断这位访客是不是已登录的采购商：账户开关关着时一律按匿名。 */
@Component
class B2bVisitor {

    private final FeatureFlags flags;

    B2bVisitor(FeatureFlags flags) {
        this.flags = flags;
    }

    /** 联系人 id；匿名为 null。 */
    Long contactId(HttpServletRequest request) {
        return flags.isOn(B2bConfigController.ACCOUNT_FLAG)
                ? Auth.b2bContactOptional(request)
                        .map(SessionPrincipal::accountId)
                        .orElse(null)
                : null;
    }
}
