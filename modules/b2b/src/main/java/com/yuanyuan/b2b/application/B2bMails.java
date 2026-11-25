package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.ItemRow;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** B2B 的邮件（模板变量约定见 V202612229462）：采购商的带语言与回信地址，员工的是中文、放 en-US 行。 */
@Component
class B2bMails {

    private static final String EMAIL = "EMAIL";
    private static final String CONTACT = "B2B_CONTACT";
    private static final String ADMIN = "ADMIN";

    private final NotificationSendApi sender;
    private final B2bSettings settings;
    private final ShopMessages messages;
    private final String adminBaseUrl;

    B2bMails(
            NotificationSendApi sender,
            B2bSettings settings,
            ShopMessages messages,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl) {
        this.sender = sender;
        this.settings = settings;
        this.messages = messages;
        this.adminBaseUrl = adminBaseUrl.replaceAll("/+$", "");
    }

    void loginLink(long contactId, String email, String language, long tokenId, String url) {
        sender.sendNow(
                new SendNowCommand(
                        "b2b-login:" + tokenId,
                        "B2B_LOGIN_LINK",
                        EMAIL,
                        CONTACT,
                        contactId,
                        email,
                        Map.of("loginUrl", url)),
                buyer(language));
    }

    /** 更正邮箱后给新邮箱的验证链接；事件监听器用，每次更正一封。 */
    void emailVerify(long contactId, String email, String language, long changeId, String url) {
        sender.sendForEvent(
                new SendNowCommand(
                        "b2b-email-verify:" + changeId,
                        "B2B_EMAIL_VERIFY",
                        EMAIL,
                        CONTACT,
                        contactId,
                        email,
                        Map.of("verifyUrl", url)),
                buyer(language));
    }

    /** 更正邮箱后给旧邮箱的通知（不含新邮箱）；事件监听器用，每次更正一封。返回渠道有没有收下。 */
    boolean emailChanged(long contactId, String oldEmail, String language, long changeId) {
        return "SENT"
                .equals(sender.sendForEvent(
                                new SendNowCommand(
                                        "b2b-email-changed:" + changeId,
                                        "B2B_EMAIL_CHANGED",
                                        EMAIL,
                                        CONTACT,
                                        contactId,
                                        oldEmail,
                                        Map.of()),
                                buyer(language))
                        .status());
    }

    /** 事件监听器用：没发成抛出，由补投重试。items 只来自目录标题。 */
    void inquiryConfirm(
            long contactId, String email, String language, long inquiryId, String inquiryNo, String items, String url) {
        sender.sendForEvent(
                new SendNowCommand(
                        "b2b-inquiry:" + inquiryId,
                        "B2B_INQUIRY_CONFIRM",
                        EMAIL,
                        CONTACT,
                        contactId,
                        email,
                        Map.of("inquiryNo", inquiryNo, "items", items, "verifyUrl", url)),
                buyer(language));
    }

    void newOpportunity(long staffId, String email, String requestId, Map<String, String> variables) {
        sender.sendForEvent(
                new SendNowCommand(requestId, "B2B_STAFF_NEW_OPPORTUNITY", EMAIL, ADMIN, staffId, email, variables),
                SendOptions.of(B2bIdentity.CODE, "en-US"));
    }

    /** 转交给新负责人；assignId 是事件 id，补投不重复发。 */
    void assigned(long staffId, String email, String assignId, Map<String, String> variables) {
        sender.sendForEvent(
                new SendNowCommand(
                        "b2b-assign:" + assignId, "B2B_STAFF_ASSIGNED", EMAIL, ADMIN, staffId, email, variables),
                SendOptions.of(B2bIdentity.CODE, "en-US"));
    }

    /** 报价已发送；每个报价号一封。信里只有报价号与账户链接。 */
    void quoteSent(long contactId, String email, String language, String quoteNo, String accountUrl) {
        sender.sendForEvent(
                new SendNowCommand(
                        "b2b-quote:" + quoteNo,
                        "B2B_QUOTE_SENT",
                        EMAIL,
                        CONTACT,
                        contactId,
                        email,
                        Map.of("quoteNo", quoteNo, "accountUrl", accountUrl)),
                buyer(language));
    }

    /** 跟进提醒：定时任务用，临时故障由发送记录重投。requestId 按这次到期，同一次只发一封。 */
    void followDue(long staffId, String email, String requestId, Map<String, String> variables) {
        sender.sendNow(
                new SendNowCommand(requestId, "B2B_STAFF_FOLLOW_DUE", EMAIL, ADMIN, staffId, email, variables),
                SendOptions.of(B2bIdentity.CODE, "en-US"));
    }

    String opportunityUrl(String opportunityNo) {
        return adminBaseUrl + "/b2b/opportunities/" + opportunityNo;
    }

    /** 每行一个商品：目录标题与参考编号；没有商品给一句说明。 */
    String items(List<ItemRow> items, String language) {
        boolean zh = "zh".equals(language);
        if (items.isEmpty()) {
            return messages.text("B2B_MAIL.noItems", List.of(), "-", zh ? Locale.SIMPLIFIED_CHINESE : Locale.US);
        }
        return items.stream()
                .map(i -> {
                    Bilingual t = B2bJson.read(i.title());
                    String title = t == null ? "" : zh ? t.zh() : t.en();
                    return "- " + (title == null ? "" : title) + " (" + i.refNo() + ")";
                })
                .collect(Collectors.joining("\n"));
    }

    private SendOptions buyer(String language) {
        return new SendOptions(B2bIdentity.CODE, "zh".equals(language) ? "zh-CN" : "en-US", settings.replyTo());
    }
}
