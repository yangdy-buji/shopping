package com.yuanyuan.user.api;

import com.yuanyuan.common.web.auth.SessionPrincipal;
import java.util.Optional;

/**
 * 在请求线程之外复核员工会话（B2B 步 3 T12：坐席台的 SSE 连接每 30 秒复核一次）。只读：不续期、不触碰空闲时间。
 * 权限取自会话（PASSPORT 模式来自令牌，本地角色不准）；停用、改角色、远程登出都会删会话，所以会话还在即权限有效。
 */
public interface StaffSessionQuery {

    /** 会话仍有效（存在、是员工、没到绝对期限）时的身份；否则为空。 */
    Optional<SessionPrincipal> find(String sessionId);
}
