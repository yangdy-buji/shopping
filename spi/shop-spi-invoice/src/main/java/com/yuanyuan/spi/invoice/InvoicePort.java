package com.yuanyuan.spi.invoice;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/**
 * 开票端口。错误分类：网络错误、5xx、服务商“系统繁忙” → RETRYABLE（连接没建立上用 notSent）；限流 → RATE_LIMITED；凭证或 token 无效 → AUTH_FAILED
 * （包先清令牌缓存）；写请求读超时 → UNKNOWN_OUTCOME（平台先按请求号查询再决定是否重提）；请求在提交前就不合格 → INVALID_REQUEST。
 */
public interface InvoicePort {

    /**
     * 开蓝票。同一 {@code requestNo} 重复提交返回已受理（服务商报“单号重复”时包按请求号查到原流水号），不重复开具。
     */
    @SpiOperation(breaker = true, timeoutMs = InvoiceTimeouts.WRITE_MS)
    InvoiceSubmission issue(CallContext ctx, InvoiceIssueRequest request);

    /**
     * 按平台请求号查结果（蓝票与红票都可）。服务商没有这个请求号时返回空：平台在结果未知后据此判断可以安全重提。
     */
    @SpiOperation(timeoutMs = InvoiceTimeouts.QUERY_MS)
    Optional<InvoiceResult> query(CallContext ctx, String requestNo);
}
