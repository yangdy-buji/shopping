package com.yuanyuan.user.api;

import java.time.Instant;

/**
 * 因 Passport 变更删员工会话（变更 5-#785，计划 Task 5；安全事件与对账共用）。删会话前先写删会话标记（Redis
 * {@code admin-staff-revoked:<accountId>}，值为毫秒时间戳，13 小时过期，长于会话绝对时长 12 小时），登录回调建好会话后据此判定：
 * 登录开始之后写的标记表示登录过程中该员工被停用或改了权限，刚建的会话要作废（停用事件先于会话记录提交时，删会话删不到它）。
 */
public interface StaffSessionRevoker {

    /** 写删会话标记，再删该员工的全部会话（调用方在状态更新提交之后调用）。 */
    void revoke(long accountId);

    /** 该员工是否有不早于 {@code since} 的删会话标记。 */
    boolean revokedSince(long accountId, Instant since);
}
