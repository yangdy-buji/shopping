package com.yuanyuan.common.web.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;

/**
 * 登录成功后建立服务端会话：轮换会话 id（防会话固定）、设置空闲超时，并写入 Spring Session 的主体名索引，
 * 供会话列表、远程登出与员工停用时按主体删除。
 */
public final class SessionLogin {

    /** 与 Spring Session FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME 相同（common 不直接依赖 Spring Session）。 */
    public static final String PRINCIPAL_NAME_INDEX =
            "org.springframework.session.FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME";

    private SessionLogin() {}

    /** 返回轮换后的会话 id。 */
    public static String rotate(HttpServletRequest request, Duration idleTimeout) {
        HttpSession s = request.getSession(true);
        request.changeSessionId();
        s = request.getSession(false);
        s.setMaxInactiveInterval((int) idleTimeout.toSeconds());
        return s.getId();
    }

    public static void bind(HttpServletRequest request, SessionPrincipal principal) {
        HttpSession s = request.getSession(false);
        s.setAttribute(Auth.PRINCIPAL_ATTR, principal);
        s.setAttribute(PRINCIPAL_NAME_INDEX, principal.principalName());
    }

    public static void logout(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s != null) {
            s.invalidate();
        }
    }
}
