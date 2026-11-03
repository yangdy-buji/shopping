package com.yuanyuan.cs.application;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.GuestContactApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.domain.CaseVisibility;
import com.yuanyuan.cs.infrastructure.ContactMapper;
import com.yuanyuan.notification.api.NotificationSendApi;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 游客联系表单（一期收尾 A5，变更 iteration-4 #304）：GUEST 工单 + cs_contact 密文 + 不含正文的受理回执。
 * 限频与人机验证在 web-buyer（PublicRateLimiter、RiskApi.verifyChallenge）。
 */
@Service
class GuestContactService implements GuestContactApi {

    /** 受理回执模板（只含工单号与回复时效，不含正文）。 */
    static final String RECEIPT_TEMPLATE = "CS_GUEST_CASE_RECEIVED";

    private static final Logger log = LoggerFactory.getLogger(GuestContactService.class);
    private static final Pattern EMAIL =
            Pattern.compile("^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,190}\\.[A-Za-z]{2,24}$");

    private final CaseService cases;
    private final ContactMapper contacts;
    private final SecretCipher cipher;
    private final NotificationSendApi notifications;
    private final JsonMapper json;

    GuestContactService(
            CaseService cases,
            ContactMapper contacts,
            @Lazy SecretCipher cipher,
            NotificationSendApi notifications,
            JsonMapper json) {
        this.cases = cases;
        this.contacts = contacts;
        this.cipher = cipher;
        this.notifications = notifications;
        this.json = json;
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
            Map<String, String> contact = new LinkedHashMap<>();
            contact.put("email", email);
            if (name != null) {
                contact.put("name", name);
            }
            contacts.insertIgnore(
                    o.row().caseNo,
                    cipher.encrypt(json.writeValueAsString(contact).getBytes(StandardCharsets.UTF_8)),
                    emailHash,
                    CsSupport.ldt(cases.now()));
            sendReceipt(o.row().caseNo, email, topic);
        }
        return new GuestContactResult(o.row().caseNo, o.created());
    }

    @Override
    public ContactView revealContact(String caseNo) {
        byte[] c = caseNo == null ? null : contacts.cipherOf(caseNo);
        if (c == null) {
            return null;
        }
        Map<?, ?> m = json.readValue(new String(cipher.decrypt(c), StandardCharsets.UTF_8), Map.class);
        Object email = m.get("email");
        Object name = m.get("name");
        return new ContactView(caseNo, email == null ? null : email.toString(), name == null ? null : name.toString());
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
