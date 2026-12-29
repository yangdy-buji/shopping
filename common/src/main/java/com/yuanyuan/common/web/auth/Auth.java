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

    /** 商家员工；sellerId 只能从这里取，不接受请求参数（变更 iteration-5 #1065）。 */
    public static SessionPrincipal seller(HttpServletRequest request) {
        return current(request)
                .filter(p -> p.isSellerStaff() && p.sellerId() != null)
                .orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
    }

    /** B2B 采购商联系人；没有会话或会话属于买家、员工时抛 COMMON_UNAUTHENTICATED。 */
    public static SessionPrincipal b2bContact(HttpServletRequest request) {
        return b2bContactOptional(request).orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
    }

    /** 允许匿名的 B2B 接口（询盘、聊天）用：已登录的采购商联系人，否则为空。 */
    public static Optional<SessionPrincipal> b2bContactOptional(HttpServletRequest request) {
        return current(request).filter(SessionPrincipal::isB2bContact);
    }
}
