package com.yuanyuan.b2b.api;

import java.util.List;
import java.util.Map;

/**
 * 提交询盘。字段长度见买家接口契约，超长或缺必填 COMMON_INVALID_ARGUMENT（details.field）。toString 不含个人信息。
 *
 * @param requestId 幂等键 {@code [A-Za-z0-9_-]{8,64}}，全局唯一；同一键同样内容返回首次的号，内容不同 COMMON_IDEMPOTENCY_KEY_REUSED
 * @param message FORM 必填；聊天的联系方式卡片可空
 * @param listingSlugs ≤ 30，只认已发布的，标题与编号按库取；未发布的记进 productNote，不报错
 * @param uploadTokens 附件上传令牌；过期、已用或不存在的 B2B_UPLOAD_INVALID
 * @param language en / zh
 * @param utm 只收 source、medium、campaign、term、content
 * @param consentVersion FORM、CHAT 必填
 * @param contactId 已登录的联系人（ACTIVE 时询盘归他，表单邮箱不同只记差异）；未登录为 null
 * @param chatSessionId 关联的聊天会话；调用方须先确认会话属于这位访客
 * @param ip 来源 IP；防刷由调用方先做，这里不用也不落库
 */
public record SubmitInquiryCommand(
        String requestId,
        InquirySource source,
        InquiryType type,
        String company,
        String contactName,
        String email,
        String phone,
        String market,
        String quantityNote,
        String message,
        String productNote,
        List<String> listingSlugs,
        List<String> uploadTokens,
        String language,
        String sourcePage,
        Map<String, String> utm,
        String consentVersion,
        Long contactId,
        Long chatSessionId,
        String ip) {

    @Override
    public String toString() {
        return "SubmitInquiryCommand[source=" + source + ", type=" + type + ", language=" + language + "]";
    }
}
