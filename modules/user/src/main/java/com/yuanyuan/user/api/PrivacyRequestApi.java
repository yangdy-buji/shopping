package com.yuanyuan.user.api;

import java.time.Instant;
import java.util.List;

/**
 * 隐私权利请求（隐私与合规（美国）“权利请求编排”）。迭代 4 切片 4 最小实现（设计变更 iteration-4 #84）：
 * 受理登记（privacy_request，due_at = 收到 + 45 天）、登录态自动验证、受理回执邮件、买家查看自己的请求；
 * 退出出售 / 共享即时生效（写 consent SALE_SHARING / ADVERTISING = DENIED）并完成。
 * 派发（data_inventory、privacy_task、PrivacyRequestCreated）、回执、延期、完成与管理后台处理随后续迭代。
 */
public interface PrivacyRequestApi {

    /** 提交；幂等键 requestId（同一 requestId 返回首次结果）。 */
    SubmitResult submit(SubmitPrivacyRequestCommand command);

    /** 登录买家自己的请求，按收到时间倒序（最多 50 条）。 */
    List<PrivacyRequestView> listMine(long userId);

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
            Instant completedAt) {}
}
