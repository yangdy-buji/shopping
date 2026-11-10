package com.yuanyuan.cs.application;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.GuestContactApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.notification.api.NotificationSendApi;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 游客联系表单（一期收尾 A5，变更 iteration-4 #304）：GUEST 工单 + cs_contact 密文 + 不含正文的受理回执。
 * 限频与人机验证在 web-buyer（PublicRateLimiter、RiskApi.verifyChallenge）。
 */
@Service
class GuestContactService implements GuestContactApi {

    /** 受理回执模板（只含工单号与回复时效，不含正文）。 */
    static final String RECEIPT_TEMPLATE = "CS_GUEST_CASE_RECEIVED";
    /**
     * 系统内回复模板。走 sendNow 的重发载荷（不进 NOT_RETRIED，变更 iteration-5 #551）：回复不是一次性内容，渠道抖动时丢了买家就等不到；
     * 载荷加密、最多存 6 小时（与受理回执相同）。游客没有账号，隐私删除按收件人 id 删不到这份载荷，靠 TTL 自然过期。
     */
    static final String REPLY_TEMPLATE = "CS_GUEST_REPLY";

    private static final Logger log = LoggerFactory.getLogger(GuestContactService.class);
    private static final Pattern EMAIL =
            Pattern.compile("^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,190}\\.[A-Za-z]{2,24}$");

    private final CaseService cases;
    private final GuestContacts contacts;
    private final NotificationSendApi notifications;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;

    GuestContactService(
            CaseService cases,
            GuestContacts contacts,
            NotificationSendApi notifications,
            TransactionTemplate tx,
            JdbcClient jdbc) {
        this.tx = tx;
        this.jdbc = jdbc;
        this.cases = cases;
        this.contacts = contacts;
        this.notifications = notifications;
    }

    static String normalizeEmail(String raw) {
        String e = CsSupport.require(raw, "email", 254).toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(e).matches()) {
            throw CsSupport.invalid(
                    "email", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.emailInvalid"));
        }
        return e;
    }

    @Override
    @Transactional
    public GuestContactResult submit(GuestContactCommand cmd) {
        String requestId = CsSupport.require(cmd.requestId(), "requestId", 64);
        String email = normalizeEmail(cmd.email());
        String topic = cmd.topic() == null ? TOPIC_CONTACT : cmd.topic().trim().toUpperCase(Locale.ROOT);
        if (!TOPIC_CONTACT.equals(topic) && !TOPIC_ACCESSIBILITY.equals(topic) && !TOPIC_PRIVACY.equals(topic)) {
            throw CsSupport.invalid(
                    "topic", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.unknownInquiryType"));
        }
        String name = CsSupport.optional(cmd.name(), "name", 100);
        String orderNo = CsSupport.optional(cmd.orderNo(), "orderNo", 32);
        String subject = CsSupport.require(cmd.subject(), "subject", 200);
        String content = CsSupport.require(cmd.content(), "content", 2000);
        String emailHash = Hashes.emailHash(email);

        CaseService.Opened o = cases.open(new CaseService.OpenSpec(
                "GUEST:" + Hashes.sha256Hex(emailHash + ":" + requestId).substring(0, 56),
                CaseType.INQUIRY,
                TOPIC_ACCESSIBILITY.equals(topic) ? "ACCESSIBILITY" : TOPIC_PRIVACY.equals(topic) ? "PRIVACY" : "OTHER",
                CaseChannel.WEB,
                "GUEST_FORM",
                "",
                RequesterType.GUEST,
                0,
                null,
                null,
                null,
                0,
                // 无障碍反馈 2 个工作日内回复（无障碍声明 #146），优先级高于一般咨询
                TOPIC_ACCESSIBILITY.equals(topic) ? Priority.P2 : Priority.P3,
                "GENERAL",
                subject,
                orderNo == null ? content : "Order " + orderNo + "\n\n" + content,
                CaseVisibility.ALL));
        if (o.created()) {
            contacts.save(o.row().caseNo, emailHash, email, name);
            sendReceipt(o.row().caseNo, email, topic);
        }
        return new GuestContactResult(o.row().caseNo, o.created());
    }

    @Override
    public ContactView revealContact(String caseNo) {
        return contacts.reveal(caseNo);
    }

    @Override
    public GuestReplyResult reply(GuestReplyCommand cmd) {
        ContactView contact = contacts.reveal(cmd.caseNo());
        if (contact == null || contact.email() == null || contact.email().isBlank()) {
            return null;
        }
        String requestId = cmd.requestId() == null ? "" : cmd.requestId().strip();
        if (requestId.isEmpty() || requestId.length() > 64) {
            throw CsSupport.invalid(
                    "requestId", MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.requestIdRequired"));
        }
        // 时间线与幂等登记同一事务；已登记的重复请求只再取一次发送结果（发送日志去重）
        tx.executeWithoutResult(s -> {
            int first = jdbc.sql("INSERT IGNORE INTO cs_guest_reply (case_no, request_id, operator_id, created_at)"
                            + " VALUES (:no, :rid, :op, UTC_TIMESTAMP(3))")
                    .param("no", cmd.caseNo())
                    .param("rid", requestId)
                    .param("op", cmd.operatorId())
                    .update();
            if (first == 1) {
                cases.addNote(cmd.caseNo(), cmd.content(), CaseVisibility.REQUESTER.name(), cmd.operatorId());
            }
        });
        NotificationSendApi.SendResult r = notifications.sendNow(new NotificationSendApi.SendNowCommand(
                "guest-reply-" + cmd.caseNo() + "-" + requestId,
                REPLY_TEMPLATE,
                "EMAIL",
                "GUEST",
                0,
                contact.email(),
                Map.of("caseNo", cmd.caseNo(), "message", cmd.content())));
        return new GuestReplyResult(cmd.caseNo(), r.status());
    }

    /** 回执在提交后发送（sendNow 在事务中登记到提交后）；失败只记工单号，不影响受理。 */
    private void sendReceipt(String caseNo, String email, String topic) {
        try {
            notifications.sendNow(new NotificationSendApi.SendNowCommand(
                    "guest-case-" + caseNo,
                    RECEIPT_TEMPLATE,
                    "EMAIL",
                    "GUEST",
                    0,
                    email,
                    Map.of(
                            "caseNo",
                            caseNo,
                            "replyWithin",
                            TOPIC_ACCESSIBILITY.equals(topic) ? "2 business days" : "1 business day")));
        } catch (RuntimeException e) {
            log.warn(
                    "guest case receipt not sent: caseNo={} cause={}",
                    caseNo,
                    e.getClass().getSimpleName());
        }
    }
}
