package com.yuanyuan.spi.support;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Map;
import java.util.Optional;

/** 工具里的会话（出站调用）。写操作带平台给的幂等键，同一个键重复调用结果相同。 */
public interface TicketPort {

    /** 取会话快照；工具里没有这个会话（或桩没有会话可取）时返回空。 */
    @SpiOperation(timeoutMs = SupportTimeouts.OUTBOUND_MS)
    Optional<TicketSnapshot> fetchTicket(CallContext ctx, String ticketId);

    /**
     * 回写自定义字段（工单号、订单号、工单状态，不含个人信息）。
     *
     * @param idempotencyKey 平台生成，同样的会话与字段得到同样的键
     */
    @SpiOperation(timeoutMs = SupportTimeouts.OUTBOUND_MS)
    void updateTicketFields(CallContext ctx, String ticketId, Map<String, String> fields, String idempotencyKey);

    /**
     * 隐私删除：删除工具里的会话（法律保留中的工单由平台跳过，不会调到这里）。
     *
     * @param idempotencyKey 平台生成
     */
    @SpiOperation(timeoutMs = SupportTimeouts.OUTBOUND_MS)
    void deleteConversation(CallContext ctx, String ticketId, String idempotencyKey);
}
