package com.yuanyuan.spi.invoice;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 开蓝票请求。
 *
 * @param requestNo 平台开票请求号，也是幂等键（1–40 位字母、数字、连字符、下划线）：同一请求号重复提交得到同一张发票
 * @param kind 发票种类
 * @param buyer 购方抬头
 * @param lines 发票行（至少一行，同一币种）
 * @param remark 备注（可空，服务商有长度上限，包按上限截断）
 * @param requestedAt 平台发起时间（服务商要“单据时间”时用）
 */
public record InvoiceIssueRequest(
        String requestNo,
        InvoiceKind kind,
        InvoiceTitle buyer,
        List<InvoiceLine> lines,
        String remark,
        Instant requestedAt) {

    public InvoiceIssueRequest {
        requireRequestNo(requestNo);
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(buyer, "buyer");
        Objects.requireNonNull(requestedAt, "requestedAt");
        lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("at least one line");
        }
        var currency = lines.getFirst().amount().currency();
        if (lines.stream().anyMatch(l -> !l.amount().currency().equals(currency))) {
            throw new IllegalArgumentException("lines must share one currency");
        }
        if (kind == InvoiceKind.DIGITAL_SPECIAL && buyer.type() != InvoiceTitle.Type.COMPANY) {
            throw new IllegalArgumentException("special invoices are for company titles only");
        }
    }

    /** 价税合计。 */
    public Money total() {
        return lines.stream().map(InvoiceLine::amount).reduce(Money::plus).orElseThrow();
    }

    /** 税额合计。 */
    public Money totalTax() {
        return lines.stream().map(InvoiceLine::taxAmount).reduce(Money::plus).orElseThrow();
    }

    static void requireRequestNo(String requestNo) {
        if (requestNo == null || !requestNo.matches("[A-Za-z0-9_-]{1,40}")) {
            throw new IllegalArgumentException("requestNo must be 1-40 letters, digits, '-' or '_'");
        }
    }

    @Override
    public String toString() {
        return "InvoiceIssueRequest[requestNo=" + requestNo + ", kind=" + kind + ", buyer=" + buyer + ", lines="
                + lines.size() + ", total=" + total() + "]";
    }
}
