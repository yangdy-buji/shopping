package com.yuanyuan.web.b2b;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/** 会话里记的登录代次：后台更正联系人邮箱后代次变了，之前登录的会话不再有效（重新验证也不会复活）。 */
final class B2bSessions {

    private static final String EPOCH = "B2B_CONTACT_SESSION_EPOCH";

    private B2bSessions() {}

    static void bindEpoch(HttpServletRequest request, int epoch) {
        request.getSession(false).setAttribute(EPOCH, epoch);
    }

    /** 没记过（这一版之前登录的）为 0，等于从没更正过邮箱的联系人的代次。 */
    static int epoch(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        return s != null && s.getAttribute(EPOCH) instanceof Number n ? n.intValue() : 0;
    }
}
