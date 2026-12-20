package com.yuanyuan.channel.tax.application;

import com.yuanyuan.channel.tax.api.InvoiceChannelApi;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.invoice.InvoiceIssueRequest;
import com.yuanyuan.spi.invoice.InvoiceKind;
import com.yuanyuan.spi.invoice.InvoiceLine;
import com.yuanyuan.spi.invoice.InvoiceProvider;
import com.yuanyuan.spi.invoice.InvoiceRedRequest;
import com.yuanyuan.spi.invoice.InvoiceResult;
import com.yuanyuan.spi.invoice.InvoiceSubmission;
import com.yuanyuan.spi.invoice.InvoiceTitle;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * {@link InvoiceChannelApi} 的实现（中国站 C3-4b，cn-#38）：经 {@link SpiInvoker} 调发票接入包。业务身份同税务计价，用站点身份
 * {@code shop.biz.site-identity}（中国站 {@code vsshop.2c}），按身份链上 {@code capabilities.invoice.providers} 的绑定选服务商；单据号为开票请求号。
 * 契约模型与本模块的 DTO 在这里互转；{@link SpiException} 按分类转成提交结果（不抛），命令不合格（契约构造器拒绝）为 REJECTED / REQUEST_INVALID。
 */
@Service
class InvoiceChannelService implements InvoiceChannelApi {

    static final String REQUEST_INVALID = "REQUEST_INVALID";

    private static final Logger log = LoggerFactory.getLogger(InvoiceChannelService.class);

    private final SpiInvoker invoker;
    private final String siteIdentity;

    InvoiceChannelService(
            SpiInvoker invoker, @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity) {
        this.invoker = invoker;
        this.siteIdentity = siteIdentity;
    }

    @Override
    public Submission issue(IssueInvoiceCommand command) {
        InvoiceIssueRequest request;
        try {
            request = toContract(command);
        } catch (IllegalArgumentException | NullPointerException e) {
            log.warn("invoice request {} invalid: {}", command.requestNo(), e.getMessage());
            return new Submission(Submission.Result.REJECTED, null, REQUEST_INVALID, e.getMessage());
        }
        return submit(command.requestNo(), (p, ctx) -> p.invoices().issue(ctx, request));
    }

    @Override
    public Submission red(RedInvoiceCommand command) {
        InvoiceRedRequest request;
        try {
            request = new InvoiceRedRequest(
                    command.requestNo(),
                    command.originalRequestNo(),
                    command.originalInvoiceNo(),
                    InvoiceRedRequest.Reason.valueOf(command.reason()),
                    command.requestedAt());
        } catch (IllegalArgumentException | NullPointerException e) {
            return new Submission(Submission.Result.REJECTED, null, REQUEST_INVALID, e.getMessage());
        }
        return submit(
                command.requestNo(),
                (p, ctx) -> p.red()
                        .orElseThrow(() -> SpiException.unsupported("invoice red"))
                        .reverse(ctx, request));
    }

    @Override
    public Lookup query(String requestNo) {
        try {
            Optional<InvoiceResult> r = call(requestNo, (p, ctx) -> p.invoices().query(ctx, requestNo));
            return r.map(v -> new Lookup(Lookup.Found.FOUND, view(v)))
                    .orElseGet(() -> new Lookup(Lookup.Found.NOT_FOUND, null));
        } catch (SpiException e) {
            log.warn("invoice query {} failed: {}", requestNo, e.kind());
            return new Lookup(
                    e.kind() == SpiException.Kind.UNSUPPORTED ? Lookup.Found.UNSUPPORTED : Lookup.Found.RETRY, null);
        }
    }

    @Override
    public boolean redSupported() {
        try {
            return call(null, (p, ctx) -> p.red().isPresent());
        } catch (SpiException e) {
            if (e.kind() == SpiException.Kind.UNSUPPORTED) {
                return false; // 没有绑定服务商
            }
            // 熔断、并发上限等暂时性失败不代表不支持：按支持处理，红票照常进提交队列，真不支持时提交返回 UNSUPPORTED 再转人工。
            // 原先一律当不支持，红冲单在渠道抖动时落入永久人工态（全局 review 2026-12-19 C-05）
            log.warn("invoice red capability check failed, assuming supported: {}", e.kind());
            return true;
        }
    }

    private Submission submit(String requestNo, BiFunction<InvoiceProvider, CallContext, InvoiceSubmission> fn) {
        try {
            InvoiceSubmission s = call(requestNo, fn);
            return switch (s) {
                case InvoiceSubmission.Accepted a ->
                    new Submission(Submission.Result.ACCEPTED, a.providerSerialNo(), null, null);
                case InvoiceSubmission.Rejected r -> {
                    log.warn("invoice {} rejected by the provider: {}", requestNo, r.reasonCode());
                    yield new Submission(Submission.Result.REJECTED, null, r.reasonCode(), r.message());
                }
            };
        } catch (SpiException e) {
            log.warn("invoice {} submission failed: {}", requestNo, e.kind());
            return new Submission(
                    result(e), null, e.reasonCode().orElse(e.kind().name()), e.getMessage());
        }
    }

    /** 分类对应：没发出（熔断、并发上限）与可重试类 → RETRY；读超时 → UNKNOWN；没绑定 / 不支持 → UNSUPPORTED；请求非法、业务拒绝 → REJECTED。 */
    static Submission.Result result(SpiException e) {
        if (e.notSent()) {
            return Submission.Result.RETRY;
        }
        return switch (e.kind()) {
            case RETRYABLE, RATE_LIMITED, QUOTA_EXHAUSTED, AUTH_FAILED, ACCOUNT_SUSPENDED -> Submission.Result.RETRY;
            case UNKNOWN_OUTCOME -> Submission.Result.UNKNOWN;
            case UNSUPPORTED -> Submission.Result.UNSUPPORTED;
            case INVALID_REQUEST, BUSINESS_REJECTED -> Submission.Result.REJECTED;
        };
    }

    private <R> R call(String documentNo, BiFunction<InvoiceProvider, CallContext, R> fn) {
        BizContext biz = new BizContext(BizIdentity.of(siteIdentity), Set.of(), documentNo, null);
        return invoker.provider(InvoiceProvider.class, biz).call(fn);
    }

    static InvoiceIssueRequest toContract(IssueInvoiceCommand c) {
        Title t = c.title();
        InvoiceTitle title = new InvoiceTitle(
                t.company() ? InvoiceTitle.Type.COMPANY : InvoiceTitle.Type.PERSONAL,
                t.name(),
                t.taxNo(),
                t.address(),
                t.phone(),
                t.bankName(),
                t.bankAccount(),
                t.mobile(),
                t.email());
        return new InvoiceIssueRequest(
                c.requestNo(),
                c.special() ? InvoiceKind.DIGITAL_SPECIAL : InvoiceKind.DIGITAL_ORDINARY,
                title,
                c.lines().stream()
                        .map(l -> new InvoiceLine(
                                l.name(),
                                l.taxCode(),
                                l.spec(),
                                l.unit(),
                                l.quantity(),
                                l.amount(),
                                l.taxRate(),
                                l.taxAmount()))
                        .toList(),
                c.remark(),
                c.requestedAt());
    }

    static InvoiceView view(InvoiceResult r) {
        return new InvoiceView(
                r.requestNo(),
                r.providerSerialNo(),
                r.status().name(),
                r.invoiceNo(),
                r.issuedAt(),
                r.total(),
                r.totalTax(),
                r.pdfUrl(),
                r.ofdUrl(),
                r.failReason());
    }
}
