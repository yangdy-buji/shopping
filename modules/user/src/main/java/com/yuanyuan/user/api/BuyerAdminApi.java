package com.yuanyuan.user.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 买家账号管理（管理后台 #13“用户与风控”：用户查询（脱敏显示）、封禁与解封；变更 iteration-5 #700–#709）。
 * 调用方：web-admin。查询权限 {@link Permissions#USER_READ}，封禁 / 解封 {@link Permissions#USER_BAN}。
 * 邮箱只以掩码返回；按邮箱查询只做精确匹配（经 email_hash）。
 */
public interface BuyerAdminApi {

    /** 条件都为空时按注册时间倒序列出全部；email 与 userId 同时给出时两者都须匹配。 */
    PageResult<BuyerAdminView> search(BuyerSearchQuery query, PageQuery page);

    /** 详情（含账号相关审计记录，最近 20 条）；不存在抛 COMMON_NOT_FOUND。 */
    BuyerAdminDetail get(long userId);

    /** 批量取昵称与头像（后台订单列表，变更 iteration-5 #1076）：查不到的买家不在结果里。 */
    Map<Long, BuyerBrief> briefs(Collection<Long> userIds);

    /**
     * 封禁：NORMAL / FROZEN → BANNED（条件更新 WHERE status 与 version），与审计 user:buyer:ban 同一事务；提交后吊销该买家全部会话。
     * 已是 BANNED 时幂等返回（不重复审计）；已注销抛 USER_BUYER_STATUS_CONFLICT，版本已变（含并发修改）抛 COMMON_CONFLICT（变更 iteration-5 #750）；
     * 原因必填（≤ 255）。
     */
    BuyerAdminView ban(BuyerStatusCommand cmd);

    /** 解封：BANNED → NORMAL（不恢复封禁前的 FROZEN），审计 user:buyer:unban；已是 NORMAL / FROZEN 时幂等返回。 */
    BuyerAdminView unban(BuyerStatusCommand cmd);

    /** @param status NORMAL / FROZEN / BANNED / CLOSED，可空 */
    record BuyerSearchQuery(String email, Long userId, String status) {}

    /**
     * @param maskedEmail 掩码邮箱（如 j***@example.com）；已注销为空
     * @param status NORMAL / FROZEN / BANNED / CLOSED
     * @param accountStatus ACTIVE / SHADOW
     */
    record BuyerAdminView(
            long userId,
            String maskedEmail,
            String nickname,
            String status,
            String accountStatus,
            String registerSource,
            Instant createdAt,
            Instant lastLoginAt,
            int version) {}

    /**
     * @param nickname 昵称，其中的邮箱、电话已掩码；没有填或已注销为空
     * @param avatarUrl 头像公开地址；没有为空。隐私政策只允许本人与处理订单、客服的工作人员看到，不要给其他买家看（没有内容审核）
     */
    record BuyerBrief(String nickname, String avatarUrl) {}

    record BuyerAdminDetail(BuyerAdminView buyer, List<BuyerAuditEntry> history) {}

    /** 账号相关的后台操作（封禁、解封、退款滥用名单等），operatorId 为员工 id。 */
    record BuyerAuditEntry(String action, String reason, long operatorId, Instant createdAt) {}

    /**
     * @param requestId 幂等键（可空）
     * @param version 运营看到的版本；为空时以当前版本为准
     */
    record BuyerStatusCommand(String requestId, long userId, String reason, Integer version, Long operatorId) {}
}
