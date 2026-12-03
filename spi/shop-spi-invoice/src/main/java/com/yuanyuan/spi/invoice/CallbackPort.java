package com.yuanyuan.spi.invoice;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;
import java.util.Map;

/** 开票结果推送（{@link InvoiceCapability#CALLBACK}）：验签并解析；签名不对或缺签名抛 {@code INVALID_REQUEST}，平台回 4xx。 */
public interface CallbackPort {

    /**
     * @param headers 请求头（键小写）
     * @param body 原始请求体
     */
    @SpiOperation(timeoutMs = InvoiceTimeouts.QUERY_MS)
    Parsed parse(CallContext ctx, Map<String, String> headers, String body);

    /**
     * 解析结果。
     *
     * @param results 推送里的开票结果（一次可多张）
     * @param responseBody 回给服务商的应答正文
     * @param responseContentType 应答类型
     */
    record Parsed(List<InvoiceResult> results, String responseBody, String responseContentType) {
        public Parsed {
            results = List.copyOf(results);
        }
    }
}
