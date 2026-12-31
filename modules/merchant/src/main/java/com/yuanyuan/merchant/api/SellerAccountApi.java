package com.yuanyuan.merchant.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 商家员工账号（变更 iteration-5 #1065）：登录、会话复核与员工管理。验证码由 user 模块校验，这里只认已校验过的邮箱。 */
public interface SellerAccountApi {

    /** 邮箱验证码通过后调用：首次登录即激活。没有可用账号：{@link MerchantError#MERCHANT_NO_ACCOUNT}。 */
    StaffSession login(String verifiedEmail);

    /** 邮箱有没有能登录的账号（已邀请或已激活、商家未关闭）：决定要不要真的发验证码邮件，不能告诉请求方。 */
    boolean canSignIn(String email);

    /** 每个请求复核：员工停用、会话代次变了或商家已关闭时为空；权限按当前角色与商家状态重新计算。 */
    Optional<StaffSession> session(long staffId, int sessionEpoch);

    List<StaffView> listStaff(long sellerId);

    StaffView inviteStaff(long sellerId, String email, String name, SellerRole role);

    /**
     * 改姓名、角色、停用或恢复；停用后已有会话全部失效。
     *
     * @param operatorId 操作的员工；不能停用自己或改自己的角色
     */
    StaffView updateStaff(long sellerId, long operatorId, long staffId, UpdateStaff cmd);

    /** @param enabled false 为停用 */
    record UpdateStaff(String name, SellerRole role, boolean enabled, int expectedVersion) {}

    /** @param permissions 当前可用的权限：审核通过前店长只有资料权限，其他角色没有；暂停期间没有商品权限 */
    record StaffSession(
            long staffId,
            long sellerId,
            String sellerName,
            String sellerStatus,
            String name,
            SellerRole role,
            Set<String> permissions,
            int sessionEpoch) {}

    /** @param status INVITED / ACTIVE / DISABLED */
    record StaffView(
            long staffId,
            String email,
            String name,
            SellerRole role,
            String status,
            Instant lastLoginAt,
            Instant createdAt,
            int version) {

        @Override
        public String toString() {
            return "StaffView[staffId=" + staffId + ", role=" + role + ", status=" + status + "]";
        }
    }
}
