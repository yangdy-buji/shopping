package com.yuanyuan.cs.api;

/**
 * 游客联系表单（联系我们 / 无障碍反馈；一期收尾 A5，设计变更 iteration-4 #304）。调用方：web-buyer（限频与人机验证在接口层完成）。
 *
 * <p>建 GUEST 工单（INQUIRY，渠道 WEB，requester_id = 0），联系方式 AES-GCM 加密存 cs_contact（email_hash 供检索与隐私请求）；
 * 只给填写的邮箱发一封受理回执（工单号与预计回复时间，不含正文，不含链接到账号页面）。幂等键 requestId。
 */
public interface GuestContactApi {

    /** 话题：CONTACT（一般咨询）/ ACCESSIBILITY（无障碍反馈，优先级 P2）/ PRIVACY（隐私相关）。 */
    String TOPIC_CONTACT = "CONTACT";

    String TOPIC_ACCESSIBILITY = "ACCESSIBILITY";
    String TOPIC_PRIVACY = "PRIVACY";

    GuestContactResult submit(GuestContactCommand cmd);

    /**
     * 坐席查看站外请求方的联系方式（解密 cs_contact；调用方 web-admin 校验 cs:handle 并记审计 cs:contact:view）。
     * 工单不存在或无联系方式（买家工单、已匿名化）返回 null。
     */
    ContactView revealContact(String caseNo);

    /**
     * 系统内回复游客（变更 iteration-5 #551，取代 #304 的“系统外邮件回复”）：回复进工单时间线（对请求方可见），邮件发到 cs_contact 解密出的地址，明文只用于这次发送，
     * 不写日志、事件、审计。requestId 幂等：同一键不重复写时间线、不重复发信。在事务外调用（要拿到发送结果）。
     *
     * @return 工单不存在或不是站外请求方（已匿名化也算）返回 null
     */
    GuestReplyResult reply(GuestReplyCommand cmd);

    record GuestReplyCommand(String caseNo, String requestId, String content, long operatorId) {
        @Override
        public String toString() {
            return "GuestReplyCommand[caseNo=" + caseNo + ", requestId=" + requestId + "]";
        }
    }

    /** @param deliveryStatus SENT / PENDING（等待重投）/ FAILED / SUPPRESSED */
    record GuestReplyResult(String caseNo, String deliveryStatus) {}

    /** 明文联系方式，toString 掩码。phone / address 只有侵权通知的权利人填写（迭代 5 切片 5D），其他为空。 */
    record ContactView(String caseNo, String email, String name, String phone, String address) {

        public ContactView(String caseNo, String email, String name) {
            this(caseNo, email, name, null, null);
        }

        @Override
        public String toString() {
            return "ContactView[caseNo=" + caseNo + "]";
        }
    }

    /**
     * @param name 称呼，可空（≤ 100）
     * @param orderNo 可空（≤ 32），只作参考，不校验归属（游客未登录）
     */
    record GuestContactCommand(
            String requestId, String email, String name, String topic, String orderNo, String subject, String content) {

        @Override
        public String toString() {
            return "GuestContactCommand[requestId=" + requestId + ", topic=" + topic + "]";
        }
    }

    record GuestContactResult(String caseNo, boolean created) {}
}
