package com.yuanyuan.user.api;

import java.time.Instant;
import java.util.List;

/**
 * 隐私权利请求（隐私与合规（美国）“权利请求编排”）。迭代 4 切片 4 最小实现（设计变更 iteration-4 #84）：
 * 受理登记（privacy_request，due_at = 收到 + 45 天）、登录态自动验证、受理回执邮件、买家查看自己的请求；
 * 退出出售 / 共享即时生效（写 consent SALE_SHARING / ADVERTISING = DENIED）并完成。
 * 一期收尾 A1（变更 iteration-4 #305–#309）：验证后按 data_inventory 派发任务并发 PrivacyRequestCreated，各模块回执后自动完成；
 * 访问 / 导出的结果在完成后 30 天内由买家下载（{@link #exportData}，各模块只读接口实时汇总，不另存副本）；延期、驳回与后台处理见 PrivacyAdminApi。
 */
public interface PrivacyRequestApi {

    /** 提交；幂等键 requestId（同一 requestId 返回首次结果）。 */
    SubmitResult submit(SubmitPrivacyRequestCommand command);

    /** 登录买家自己的请求，按收到时间倒序（最多 50 条）。 */
    List<PrivacyRequestView> listMine(long userId);

    /**
     * 本模块的个人数据导出（访问 / 导出请求完成后 30 天内；请求不属于该买家、未完成或已过期抛 PRIVACY_EXPORT_UNAVAILABLE）。
     * 其他模块的数据（站内信、客服工单、订单、售后）由 web-buyer 经各模块只读接口一并汇总。
     */
    UserDataExport exportData(long userId, String requestNo);

    /** 导出内容（买家本人的数据，明文只在本次响应中出现；toString 不输出明细）。 */
    record UserDataExport(
            String requestNo,
            Instant generatedAt,
            ExportProfile profile,
            List<ExportAddress> addresses,
            List<ExportConsent> consents,
            List<ExportSession> sessions,
            List<PrivacyRequestView> privacyRequests) {

        @Override
        public String toString() {
            return "UserDataExport[requestNo=" + requestNo + "]";
        }
    }

    record ExportProfile(
            long userId,
            String email,
            String phone,
            String nickname,
            String registerSource,
            String termsVersion,
            Instant createdAt,
            Instant lastLoginAt) {}

    record ExportAddress(
            String receiverName,
            String phone,
            String line1,
            String line2,
            String city,
            String region,
            String postalCode,
            String country,
            boolean isDefault,
            String longitude,
            String latitude) {}

    record ExportConsent(String purpose, String status, String source, String textVersion, Instant createdAt) {}

    record ExportSession(
            String deviceLabel, String ipRegion, Instant createdAt, Instant lastSeenAt, Instant revokedAt) {}

    /**
     * @param userId 登录买家；为空时只能提交 OPT_OUT_SALE（游客，按 visitorId 记录）
     * @param visitorId 浏览器访客 id（同意 Cookie），游客退出请求必填
     * @param jurisdiction 买家自选的居住州（两位州码），可空
     * @param gpc 请求带 Sec-GPC: 1（退出请求的同意来源记为 GPC）
     */
    record SubmitPrivacyRequestCommand(
            String requestId,
            PrivacyRequestType type,
            Long userId,
            String visitorId,
            String jurisdiction,
            boolean gpc,
            String ip,
            String userAgent) {}

    record SubmitResult(String requestNo, PrivacyRequestStatus status, Instant dueAt) {}

    record PrivacyRequestView(
            String requestNo,
            PrivacyRequestType type,
            String verificationStatus,
            PrivacyRequestStatus status,
            Instant receivedAt,
            Instant dueAt,
            Instant completedAt) {

        /** 访问 / 导出完成后 30 天内可下载。 */
        public boolean downloadable(Instant now) {
            return (type == PrivacyRequestType.ACCESS || type == PrivacyRequestType.EXPORT)
                    && status == PrivacyRequestStatus.COMPLETED
                    && completedAt != null
                    && !now.isAfter(completedAt.plus(java.time.Duration.ofDays(30)));
        }
    }
}
