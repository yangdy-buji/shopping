package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.domain.TemplateRenderer;
import com.yuanyuan.notification.infrastructure.NotificationTemplateMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 发送前的合规关口（通知与统计 §4；隐私与合规 CAN-SPAM / TCPA；变更 iteration-5 #153–#155）。所有走 {@link NotificationSendService} 的消息
 * 都经这里，新增 MARKETING 模板不需要各自记得校验：
 * <ul>
 *   <li>MARKETING / EMAIL：须买家、已同意（副本）、不在抑制名单（任意范围）、已配置实体地址；通过后追加页脚（退订链接、偏好链接、公司名与实体地址）
 *       与 List-Unsubscribe、List-Unsubscribe-Post 头（RFC 8058）；</li>
 *   <li>到货邮件 BACK_IN_STOCK（MARKETING，变更 iteration-5 #200、#201）：依据是买家对这件商品的订阅，看到货通知偏好，不看营销同意与 MARKETING 范围的退订
 *       （撤回营销同意时用户模块已取消当时等待中的订阅，还在等待的都是之后的明确订阅）；硬退信与投诉（范围 ALL）在发送服务里统一拦截；页脚与退订头同营销邮件，
 *       页脚如实写明收到的原因，退订只退这一项；</li>
 *   <li>MARKETING / SMS：Twilio、TCPA 文案与 8:00–21:00 发送窗口到位前一律拦截；</li>
 *   <li>MARKETING / INBOX：遵循站内营销提醒偏好（默认打开）；</li>
 *   <li>邀评邮件：遵循“不再邀请评价”偏好；通过后带一键退订头（页脚由模板自带）；</li>
 *   <li>事务类短信：买家可关闭短信渠道；其他事务类、运营类消息不受偏好影响（硬退信抑制在发送服务里统一处理）。</li>
 * </ul>
 * 被拦截记发送日志 SUPPRESSED + 错误码（实体地址或页脚模板缺失为 FAILED：是配置问题，要被运营看到），不抛异常。
 */
@Component
class SendPolicy {

    static final String FOOTER_TEMPLATE = "MARKETING_EMAIL_FOOTER";
    static final String BACK_IN_STOCK_TEMPLATE = "BACK_IN_STOCK";
    static final String BACK_IN_STOCK_FOOTER_TEMPLATE = "BACK_IN_STOCK_EMAIL_FOOTER";
    static final String CODE_NO_CONSENT = "NOTIFY_MARKETING_NOT_CONSENTED";
    static final String CODE_SUPPRESSED = "NOTIFY_MARKETING_SUPPRESSED";
    static final String CODE_SMS_NOT_ENABLED = "NOTIFY_MARKETING_SMS_NOT_ENABLED";
    static final String CODE_PREFERENCE_OFF = "NOTIFY_PREFERENCE_OFF";
    static final String CODE_NO_FOOTER = "NOTIFY_MARKETING_FOOTER_MISSING";

    static final String HEADER_UNSUBSCRIBE = "List-Unsubscribe";
    static final String HEADER_UNSUBSCRIBE_POST = "List-Unsubscribe-Post";
    static final String ONE_CLICK = "List-Unsubscribe=One-Click";

    private static final Set<String> REVIEW_TEMPLATES = Set.of("REVIEW_INVITATION", "REVIEW_INVITATION_UPDATE");

    private final NotificationPreferenceApi preferences;
    private final SuppressionMapper suppression;
    private final NotificationTemplateMapper templates;
    private final UnsubscribeTokens tokens;
    private final ObjectProvider<SysConfig> config;
    private final String buyerBaseUrl;

    SendPolicy(
            NotificationPreferenceApi preferences,
            SuppressionMapper suppression,
            NotificationTemplateMapper templates,
            UnsubscribeTokens tokens,
            ObjectProvider<SysConfig> config,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.preferences = preferences;
        this.suppression = suppression;
        this.templates = templates;
        this.tokens = tokens;
        this.config = config;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    Verdict evaluate(SendNowCommand cmd, MessageChannel channel, String category, String addressHash) {
        boolean buyer = PreferenceService.BUYER.equals(cmd.recipientType());
        if (buyer && channel == MessageChannel.EMAIL && BACK_IN_STOCK_TEMPLATE.equals(cmd.templateCode())) {
            return preferences.isOptedIn(cmd.recipientId(), PreferenceKey.BACK_IN_STOCK_EMAIL)
                    ? withFooter(cmd.recipientId(), BACK_IN_STOCK_FOOTER_TEMPLATE, PreferenceKey.BACK_IN_STOCK_EMAIL)
                    : Verdict.suppressed(CODE_PREFERENCE_OFF);
        }
        if ("MARKETING".equals(category)) {
            if (!buyer) {
                return Verdict.suppressed(CODE_NO_CONSENT);
            }
            return switch (channel) {
                case EMAIL -> marketingEmail(cmd.recipientId(), addressHash);
                case SMS -> Verdict.suppressed(CODE_SMS_NOT_ENABLED);
                case INBOX ->
                    preferences.isOptedIn(cmd.recipientId(), PreferenceKey.MARKETING_INBOX)
                            ? Verdict.ALLOW
                            : Verdict.suppressed(CODE_PREFERENCE_OFF);
            };
        }
        if (buyer && channel == MessageChannel.EMAIL && REVIEW_TEMPLATES.contains(cmd.templateCode())) {
            if (!preferences.isOptedIn(cmd.recipientId(), PreferenceKey.REVIEW_INVITATION_EMAIL)) {
                return Verdict.suppressed(CODE_PREFERENCE_OFF);
            }
            String token = tokens.issue(cmd.recipientId(), PreferenceKey.REVIEW_INVITATION_EMAIL);
            return new Verdict(null, null, null, unsubscribeHeaders(token));
        }
        if (buyer
                && channel == MessageChannel.SMS
                && "TRANSACTIONAL".equals(category)
                && !preferences.isOptedIn(cmd.recipientId(), PreferenceKey.TRANSACTIONAL_SMS)) {
            return Verdict.suppressed(CODE_PREFERENCE_OFF);
        }
        return Verdict.ALLOW;
    }

    private Verdict marketingEmail(long userId, String addressHash) {
        if (!preferences.isOptedIn(userId, PreferenceKey.MARKETING_EMAIL)) {
            return Verdict.suppressed(CODE_NO_CONSENT);
        }
        if (suppression.countAnyScope(MessageChannel.EMAIL.name(), addressHash) > 0) {
            return Verdict.suppressed(CODE_SUPPRESSED);
        }
        return withFooter(userId, FOOTER_TEMPLATE, PreferenceKey.MARKETING_EMAIL);
    }

    private Verdict withFooter(long userId, String footerTemplate, PreferenceKey topic) {
        SysConfig c = config.getIfAvailable();
        String address = c == null ? "" : c.getString("site.legal.address", "");
        NotificationTemplateRow footer = templates
                .selectList(new QueryWrapper<NotificationTemplateRow>()
                        .eq("template_code", footerTemplate)
                        .eq("locale", NotificationSendService.DEFAULT_LOCALE)
                        .eq("channel", MessageChannel.EMAIL.name())
                        .eq("status", "ACTIVE")
                        .orderByDesc("version")
                        .last("LIMIT 1"))
                .stream()
                .findFirst()
                .orElse(null);
        if (address.isBlank() || footer == null) {
            return new Verdict(NotificationSendService.FAILED, CODE_NO_FOOTER, null, Map.of());
        }
        String token = tokens.issue(userId, topic);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("unsubscribeUrl", buyerBaseUrl + "/unsubscribe?token=" + encode(token));
        vars.put("preferencesUrl", buyerBaseUrl + "/account/notifications");
        vars.put("companyName", c.getString("site.legal.entity-name", ""));
        vars.put("companyAddress", address);
        return new Verdict(null, null, TemplateRenderer.render(footer.body, vars), unsubscribeHeaders(token));
    }

    private Map<String, String> unsubscribeHeaders(String token) {
        return Map.of(
                HEADER_UNSUBSCRIBE,
                "<" + buyerBaseUrl + "/api/buyer/v1/notifications/unsubscribe?token=" + encode(token) + ">",
                HEADER_UNSUBSCRIBE_POST,
                ONE_CLICK);
    }

    private static String encode(String token) {
        return URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    /**
     * @param blockedStatus 非空即拦截：写入发送日志的终态
     * @param footer 追加到正文之后的页脚，可为空
     */
    record Verdict(String blockedStatus, String blockedCode, String footer, Map<String, String> headers) {
        static final Verdict ALLOW = new Verdict(null, null, null, Map.of());

        static Verdict suppressed(String code) {
            return new Verdict(NotificationSendService.SUPPRESSED, code, null, Map.of());
        }

        boolean blocked() {
            return blockedStatus != null;
        }
    }
}
