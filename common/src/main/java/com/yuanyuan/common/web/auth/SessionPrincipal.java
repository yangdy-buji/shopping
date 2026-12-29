package com.yuanyuan.common.web.auth;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Set;

/**
 * 会话中的调用方身份（服务端会话，存 Redis；API 与鉴权规范 §7、§8）。
 *
 * @param accountType BUYER / ADMIN / SELLER_STAFF（商家员工，accountId = seller_staff.id）/ B2B_CONTACT（B2B 贸易站采购商联系人，accountId = b2b_contact.id，与买家 id 不是同一套）
 * @param sellerId 商家视角的卖家；平台员工固定为自营 1，商家员工为所属商家，买家为空
 * @param permissions 员工权限点；含 "*" 表示全部
 * @param absoluteExpiresAt 绝对过期时间（买家 90 天、员工 12 小时），到点即使有活动也须重新登录
 * @param authSessionId 设备登录记录 auth_session.id，会话列表与远程登出用
 */
public record SessionPrincipal(
        String accountType,
        long accountId,
        Long sellerId,
        String displayName,
        Set<String> permissions,
        Instant authenticatedAt,
        Instant absoluteExpiresAt,
        long authSessionId)
        implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public static final String BUYER = "BUYER";
    public static final String ADMIN = "ADMIN";
    public static final String B2B_CONTACT = "B2B_CONTACT";

    public static final String SELLER_STAFF = "SELLER_STAFF";

    public boolean isBuyer() {
        return BUYER.equals(accountType);
    }

    public boolean isAdmin() {
        return ADMIN.equals(accountType);
    }

    public boolean isSellerStaff() {
        return SELLER_STAFF.equals(accountType);
    }

    public boolean isB2bContact() {
        return B2B_CONTACT.equals(accountType);
    }

    public boolean hasPermission(String code) {
        return permissions != null && (permissions.contains("*") || permissions.contains(code));
    }

    /** 显示名变化（买家改昵称、会话复核读到新昵称）后重新写入会话用。 */
    public SessionPrincipal withDisplayName(String name) {
        return new SessionPrincipal(
                accountType, accountId, sellerId, name, permissions, authenticatedAt, absoluteExpiresAt, authSessionId);
    }

    /** Spring Session 按主体名建索引，用于远程登出与员工停用时清除全部会话。 */
    public String principalName() {
        return accountType + ":" + accountId;
    }

    /** 敏感操作（改邮箱、改地址、支付）要求最近 15 分钟内登录或重新验证。 */
    public boolean recentlyAuthenticated(Instant now) {
        return authenticatedAt.isAfter(now.minusSeconds(15 * 60));
    }
}
