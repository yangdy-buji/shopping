package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.net.URI;
import java.util.List;
import java.util.Set;

/**
 * webhook（{@link SupplyProfile#pushTopics()} 非空时必须提供）。平台入口 {@code /webhooks/supply/<提供方 code>/<连接 id>}：收原始字节 →
 * {@link #verify}（失败返回 401 且不落库）→ 按 {@link VerifiedMessage#dedupKey()} 写收件箱 → 立即返回 {@link #ackBody()}；之后由任务
 * {@link #parse} 并分派。
 */
public interface WebhookPort {

    /** 验签；签名不对、密钥未配置或不是该供应商的报文抛 {@code INVALID_REQUEST}（{@link SupplyReasons#WEBHOOK_SIGNATURE_INVALID}）。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.LOCAL_MS)
    VerifiedMessage verify(CallContext ctx, RawWebhook raw);

    /** 解析成标准事件（认不出的给 {@link SupplierEvent.Unrecognized}，不抛异常）；同一报文多次解析结果相同（含 dedupKey）。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.LOCAL_MS)
    List<SupplierEvent> parse(CallContext ctx, VerifiedMessage msg);

    /** 向供应商登记回调地址与主题（幂等）。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    void register(CallContext ctx, URI callback, Set<EventTopic> topics);

    /** 应答体（如 CJ 要求特定 JSON）；静态内容，不访问外部系统。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.LOCAL_MS)
    byte[] ackBody();
}
