package com.yuanyuan.common.web.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Optional;

/** 读写会话中的身份。会话只在接口模块使用；领域模块收到的是显式的 accountId / sellerId 参数。 */
public final class Auth {

    public static final String PRINCIPAL_ATTR = "shop.principal";

    private Auth() {}

    public static Optional<SessionPrincipal> current(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null) {
            return Optional.empty();
        }
        return Optional.ofNullable((SessionPrincipal) s.getAttribute(PRINCIPAL_ATTR));
    }

    public static SessionPrincipal buyer(HttpServletRequest request) {
        return current(request)
                .filter(SessionPrincipal::isBuyer)
                .orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
    }

    public static SessionPrincipal admin(HttpServletRequest request) {
        return current(request)
                .filter(SessionPrincipal::isAdmin)
                .orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
    }
}
