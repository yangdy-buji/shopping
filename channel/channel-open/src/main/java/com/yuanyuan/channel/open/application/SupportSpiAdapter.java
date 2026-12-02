package com.yuanyuan.channel.open.application;

import com.yuanyuan.channel.open.api.ChannelOpenError;
import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.channel.open.domain.SupportProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.runtime.ProviderCall;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.support.SupportCapability;
import com.yuanyuan.spi.support.SupportReasons;
import com.yuanyuan.spi.support.SupportToolProvider;
import com.yuanyuan.spi.support.TicketPort;
import com.yuanyuan.spi.support.WebhookRequest;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 客服工具的平台侧适配（平台 SPI 计划 M2）：实现模块内的 {@link SupportProvider}，经 {@link SpiInvoker} 调客服工具接入包（契约
 * {@link SupportToolProvider}），负责契约模型与 {@code SupportToolApi} 的 record 互转、把 {@link SpiException} 翻译回现有错误码。
 *
 * <ul>
 *   <li>provider 编码（M2-1）：库里与对外仍是大写（{@code STUB}，收件箱、调用记录、工单绑定的口径不变），选包时转小写（{@code stub}）
 *   <li>业务身份：webhook 与侧栏进来时还没有工单，回写字段与删除会话的门面不带身份（{@code SupportToolApi} 签名不变），一律用站点身份
 *       {@code shop.biz.site-identity}（启动时写入 {@code SiteIdentity}，美国站 {@code vsmall.2c}）；连接按身份上 {@code capabilities.support.settings.<code>.connection} 或默认连接选，
 *       新 webhook 路径带连接 id 时用指定的连接
 *   <li>错误：{@code INVALID_REQUEST} 带 {@link SupportReasons} 原因码 → CHANNEL_OPEN_SIGNATURE_INVALID（载荷不合规与字段过长沿用文案变体
 *       {@code malformedPayload}、{@code malformedPayloadFieldTooLong}）；连接不存在或不属于该工具（不带原因码的请求非法）同样按验签失败，不暴露连接是否存在；
 *       其余（包被停用或加载失败、超时、包内出错）→ CHANNEL_OPEN_UNAVAILABLE（503）
 *   <li>写操作的幂等键由平台生成：回写字段按「会话 + 排序后的字段」摘要，删除会话按会话
 *   <li>{@link #callsExternal()} 看接入包是否声明 {@link SupportCapability#EXTERNAL_CALLS}（桩不声明，调用记录记 STUBBED）
 * </ul>
 */
public final class SupportSpiAdapter implements SupportProvider {

    private static final Logger log = LoggerFactory.getLogger(SupportSpiAdapter.class);
    private static final Class<SupportToolProvider> CONTRACT = SupportToolProvider.class;

    private final SpiInvoker invoker;
    private final String code;
    private final String providerCode;
    private final String siteIdentity;

    /**
     * @param code 平台的 provider 编码（大写，如 {@code STUB}）；接入包的提供方 code 是它的小写
     */
    public SupportSpiAdapter(SpiInvoker invoker, String code, String siteIdentity) {
        this.invoker = invoker;
        this.code = code.trim().toUpperCase(Locale.ROOT);
        this.providerCode = this.code.toLowerCase(Locale.ROOT);
        this.siteIdentity = siteIdentity;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public boolean callsExternal() {
        try {
            return call(null, (p, ctx) -> p.descriptor().declares(SupportCapability.EXTERNAL_CALLS.name()));
        } catch (BizException e) {
            return true;
        }
    }

    @Override
    public ParsedTicketWebhook parseWebhook(Map<String, String> headers, byte[] body) {
        return parseWebhook(null, headers, body);
    }

    @Override
    public ParsedTicketWebhook parseWebhook(String connectionId, Map<String, String> headers, byte[] body) {
        com.yuanyuan.spi.support.ParsedTicketWebhook w =
                call(connectionId, (p, ctx) -> p.webhooks().parseWebhook(ctx, new WebhookRequest(headers, body)));
        return new ParsedTicketWebhook(
                w.channelEventId(),
                w.rawType(),
                w.eventType(),
                w.ticketId(),
                w.messageId(),
                w.customerEmail(),
                w.buyerToken(),
                w.orderNo(),
                w.fromAgent(),
                w.occurredAt());
    }

    @Override
    public SupportToolApi.SidebarRequest verifySidebar(Map<String, String> headers, byte[] body) {
        com.yuanyuan.spi.support.SidebarRequest r =
                call(null, (p, ctx) -> p.webhooks().verifySidebar(ctx, new WebhookRequest(headers, body)));
        return new SupportToolApi.SidebarRequest(code, r.ticketId(), r.customerEmail(), r.buyerToken(), r.orderNo());
    }

    @Override
    public SupportToolApi.TicketSnapshot fetchTicket(String ticketId) {
        return call(null, (p, ctx) -> tickets(p).fetchTicket(ctx, ticketId))
                .map(s -> new SupportToolApi.TicketSnapshot(
                        code,
                        s.ticketId(),
                        s.status(),
                        s.subject(),
                        s.customerEmail(),
                        s.customerName(),
                        s.createdAt(),
                        s.firstAgentReplyAt()))
                .orElse(null);
    }

    @Override
    public void updateTicketFields(String ticketId, Map<String, String> fields) {
        String key = "fields-" + Hashes.sha256Hex(ticketId + "\n" + new TreeMap<>(fields == null ? Map.of() : fields));
        call(null, (p, ctx) -> {
            tickets(p).updateTicketFields(ctx, ticketId, fields == null ? Map.of() : fields, key);
            return null;
        });
    }

    @Override
    public void deleteConversation(String ticketId) {
        call(null, (p, ctx) -> {
            tickets(p).deleteConversation(ctx, ticketId, "delete-" + ticketId);
            return null;
        });
    }

    private static TicketPort tickets(SupportToolProvider p) {
        return p.tickets().orElseThrow(() -> SpiException.unsupported("tickets"));
    }

    private <R> R call(String connectionId, BiFunction<SupportToolProvider, CallContext, R> fn) {
        ProviderCall<SupportToolProvider> c =
                invoker.provider(CONTRACT, BizContext.of(siteIdentity)).byCode(providerCode);
        if (connectionId != null) {
            c = c.connection(connectionId);
        }
        try {
            return c.call(fn);
        } catch (SpiException e) {
            throw translate(e);
        }
    }

    BizException translate(SpiException e) {
        if (e.kind() == SpiException.Kind.INVALID_REQUEST) {
            String reason = e.reasonCode().orElse("");
            // 包的消息只有原因说明（不含密钥与请求体），给排障用
            log.info("support tool request rejected: provider={} reason={} detail={}", code, reason, e.getMessage());
            return switch (reason) {
                case SupportReasons.MALFORMED_PAYLOAD ->
                    new BizException(
                            ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID,
                            MessageText.variant(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "malformedPayload"));
                case SupportReasons.FIELD_TOO_LONG ->
                    new BizException(
                            ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID,
                            MessageText.variant(
                                    ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID, "malformedPayloadFieldTooLong"));
                default -> new BizException(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID);
            };
        }
        log.warn("support tool unavailable: provider={} kind={} detail={}", code, e.kind(), e.getMessage());
        return new BizException(
                ChannelOpenError.CHANNEL_OPEN_UNAVAILABLE,
                MessageText.of(ChannelOpenError.CHANNEL_OPEN_UNAVAILABLE),
                e);
    }
}
