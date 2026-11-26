package com.yuanyuan.channel.messaging.infrastructure.xs;

import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.mw.rpc.annotation.RpcReference;
import com.yuanyuan.xs.notification.EmailNotificationPort;
import com.yuanyuan.xs.notification.EmailNotificationRequest;
import com.yuanyuan.xs.notification.EmailNotificationResult;
import com.yuanyuan.xs.notification.R;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 经 Pandora RPC 调 xs 的邮件服务（{@code com.yuanyuan.xs.notification.EmailNotificationPort:1.0}，xs 再经 Resend 发出；变更 b2b-#40）。
 * B2B 身份的消息连接是 provider {@value #PROVIDER} 的连接（{@code B2B_MAIL_CONNECTION=xs-b2b}）时，{@code MessagingSpiAdapter} 改走这里；零售不经过。
 *
 * <p>本应用只做 Consumer：代理由 Pandora Spring Boot Starter 按 {@link RpcReference} 注入字段（只支持字段注入，不在构造器里用）。Pandora 关闭
 * （{@code PANDORA_ENABLED} 不是 true，或 SAR 目录不可用被启动守卫关掉）时字段为空，发送记临时失败、按通知的重投再来。
 *
 * <p>映射：收件人、Reply-To、发件人都换成裸地址（xs 不收显示名），发件人的显示名进 {@code fromName}；纯文本 → {@code text}，HTML → {@code html}；
 * {@code appName} 取连接参数 {@code app-name}（缺省 {@value #DEFAULT_APP_NAME}）；幂等键 {@code <appName>:<消息号>}（通知发送日志的 messageNo，
 * 重投时不变，xs 透传为 Resend 的 Idempotency-Key），没有消息号时用本次生成的 id；{@code metadata} 只放消息号与业务身份，不放收件地址与正文。
 * 除 Reply-To 外的邮件头不发（xs 没有邮件头字段）。
 *
 * <p>结果：{@code R.success} 且 {@code sent} 且有消息 id → 受理；{@code INVALID_ARGUMENT}、{@code DOMAIN_NOT_FOUND}、{@code APP_FORBIDDEN} →
 * {@code CHANNEL_EMAIL_REJECTED}（终态，不重投）；{@code DOMAIN_NOT_CONFIGURED}、{@code DELIVERY_TIMEOUT}、{@code DELIVERY_FAILED}、没见过的错误码、
 * 成功但没有消息 id、RPC 异常（超时、找不到 provider、Nacos 未连上）→ {@link ChannelTemporaryException}（重投）。只用 xs 的错误码，不用它的
 * {@code errorMessage}（会回显收件地址）；日志与异常消息里只有错误码与异常类型。
 */
@Component
public class XsEmailClient {

    private static final Logger log = LoggerFactory.getLogger(XsEmailClient.class);

    /** 连接的 provider（{@code shop.biz.connections.<id>.provider}）。 */
    public static final String PROVIDER = "xs-email";

    static final String DEFAULT_APP_NAME = "shopping-b2b";
    /** RPC 同步调用超时（xs 侧调 Resend 自己有 10 秒超时）。 */
    static final long TIMEOUT_MS = 15_000;

    static final Set<String> REJECTED = Set.of("INVALID_ARGUMENT", "DOMAIN_NOT_FOUND", "APP_FORBIDDEN");
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

    @RpcReference(version = "1.0", timeoutMs = TIMEOUT_MS)
    private EmailNotificationPort port;

    public XsEmailClient() {}

    /** 单测用：直接给端口。 */
    XsEmailClient(EmailNotificationPort port) {
        this.port = port;
    }

    /** Pandora 已注入代理（不代表 xs 在线：要一次真实调用才知道）。 */
    public boolean wired() {
        return port != null;
    }

    /**
     * 发一封邮件。
     *
     * @param settings 连接参数（身份上的覆盖连接上的）：{@code from}（必填）、{@code app-name}
     * @param identity 业务身份编码（进 metadata）
     * @throws BizException {@code CHANNEL_EMAIL_REJECTED}（xs 明确拒绝）或 {@code CHANNEL_MESSAGING_NO_PROVIDER}（连接的发件人不是邮件地址）
     * @throws ChannelTemporaryException 这次没发出去，稍后重投
     */
    public SendReceipt send(OutboundMessage message, Map<String, String> settings, String identity) {
        EmailNotificationRequest request = request(message, settings, identity);
        EmailNotificationPort p = port;
        if (p == null) {
            throw temporary("xs-email unavailable: Pandora RPC is not enabled (PANDORA_ENABLED / PANDORA_SAR_PATH)");
        }
        R<EmailNotificationResult> result;
        try {
            result = p.send(request);
        } catch (RuntimeException e) {
            throw rpcFailure(e);
        }
        return new SendReceipt(MessageChannel.EMAIL, PROVIDER, accepted(result));
    }

    static EmailNotificationRequest request(OutboundMessage m, Map<String, String> settings, String identity) {
        String from = settings.getOrDefault("from", "").trim();
        String fromAddress = Addresses.bare(from);
        if (!Addresses.looksLikeAddress(fromAddress)) {
            log.error("xs-email connection has no usable sender address: identity={}", identity);
            throw new BizException(
                    MessagingError.CHANNEL_MESSAGING_NO_PROVIDER,
                    MessagingError.CHANNEL_MESSAGING_NO_PROVIDER.defaultMessage());
        }
        String appName = settings.getOrDefault("app-name", "").trim();
        if (appName.isEmpty()) {
            appName = DEFAULT_APP_NAME;
        }
        EmailNotificationRequest r = new EmailNotificationRequest();
        r.setAppName(appName);
        r.setFrom(fromAddress);
        r.setFromName(Addresses.displayName(from));
        r.setTo(List.of(Addresses.bare(m.to())));
        r.setReplyTo(blankToNull(replyTo(m.headers())));
        r.setSubject(m.subject());
        r.setText(m.textBody());
        r.setHtml(m.htmlBody());
        r.setIdempotencyKey(appName + ":" + (m.messageNo() != null ? m.messageNo() : "x-" + UUID.randomUUID()));
        Map<String, String> metadata = new LinkedHashMap<>();
        if (m.messageNo() != null) {
            metadata.put("messageNo", m.messageNo());
        }
        if (identity != null) {
            metadata.put("bizIdentity", identity);
        }
        r.setMetadata(metadata);
        return r;
    }

    /** xs 的结果 → 消息 id；拒绝与临时失败按类说明抛出。 */
    static String accepted(R<EmailNotificationResult> r) {
        if (r == null) {
            throw temporary("xs-email: empty RPC response");
        }
        if (r.isSuccess()) {
            EmailNotificationResult data = r.getData();
            String id = data == null ? null : data.getMessageId();
            if (data != null && data.isSent() && id != null && !id.isBlank()) {
                return id.trim();
            }
            throw temporary("xs-email: success without a delivered message id");
        }
        String code = code(r.getErrorCode());
        if (REJECTED.contains(code)) {
            log.warn("xs-email rejected the message: errorCode={}", code);
            throw new BizException(
                    MessagingError.CHANNEL_EMAIL_REJECTED, MessagingError.CHANNEL_EMAIL_REJECTED.defaultMessage());
        }
        throw temporary("xs-email temporary failure: errorCode=" + code);
    }

    /** RPC 调用本身失败（Light RPC 的异常类在 SAR 里，按类名与原因链判断，不带原始异常与它的文本）。 */
    static ChannelTemporaryException rpcFailure(RuntimeException e) {
        String type = e.getClass().getSimpleName();
        if (inChain(e, "ServiceNotFoundException")) {
            return temporary("xs-email: no xs provider registered for EmailNotificationPort:1.0 (type=" + type + ")");
        }
        if (inChain(e, "Timeout")) {
            return temporary("xs-email: RPC timed out (type=" + type + ")");
        }
        return temporary("xs-email: RPC failed (type=" + type + ")");
    }

    private static boolean inChain(Throwable e, String namePart) {
        Throwable t = e;
        for (int guard = 0; t != null && guard < 16; guard++, t = t.getCause()) {
            if ((t instanceof TimeoutException && "Timeout".equals(namePart))
                    || t.getClass().getSimpleName().contains(namePart)) {
                return true;
            }
        }
        return false;
    }

    /** 远端给的错误码只接受大写标识符，其余按 {@code OTHER}（不把远端文本写进日志与说明）。 */
    static String code(String raw) {
        String c = raw == null ? "" : raw.trim();
        return CODE.matcher(c).matches() ? c : "OTHER";
    }

    private static ChannelTemporaryException temporary(String detail) {
        return new ChannelTemporaryException(MessagingError.CHANNEL_EMAIL_UNAVAILABLE, detail);
    }

    private static String replyTo(Map<String, String> headers) {
        return headers.entrySet().stream()
                .filter(e -> "Reply-To".equalsIgnoreCase(e.getKey()))
                .map(e -> Addresses.bare(e.getValue()))
                .findFirst()
                .orElse(null);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    @Override
    public String toString() {
        return "XsEmailClient[" + PROVIDER + "]";
    }
}
