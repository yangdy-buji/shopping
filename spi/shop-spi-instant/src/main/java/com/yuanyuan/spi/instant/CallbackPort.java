package com.yuanyuan.spi.instant;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 骑手状态推送（{@link InstantCapability#CALLBACK}）：验签并解析；签名不对或不是合法报文抛 {@code INVALID_REQUEST}，平台回 4xx。 */
public interface CallbackPort {

    /**
     * @param headers 请求头（键小写）
     * @param body 原始请求体（验签要逐字节原文）
     */
    @SpiOperation(timeoutMs = InstantTimeouts.QUERY_MS)
    Parsed parse(CallContext ctx, Map<String, String> headers, byte[] body);

    /**
     * 解析结果。
     *
     * @param notices 推送里的通知，至少一条
     * @param responseBody 服务商要求的应答正文；为空时平台回自己的回执
     */
    record Parsed(List<Notice> notices, String responseBody, String responseContentType) {
        public Parsed {
            notices = List.copyOf(notices);
            if (notices.isEmpty()) {
                throw new IllegalArgumentException("at least one notice");
            }
        }
    }

    /**
     * 一条通知。推送可能乱序、重复，状态也可能倒退（骑手取消后重新派单），平台按 {@code occurredAt} 判断先后，拿不准时查单。
     *
     * @param eventId 去重键：同一条推送重发时不变
     * @param rawStatus 服务商原始状态码（排查用）
     * @param order 推送带来的订单信息；与配送无关的推送为空，平台只记录不处理
     */
    record Notice(String eventId, String rawStatus, Instant occurredAt, InstantOrder order) {
        public Notice {
            Objects.requireNonNull(eventId, "eventId");
        }
    }
}
