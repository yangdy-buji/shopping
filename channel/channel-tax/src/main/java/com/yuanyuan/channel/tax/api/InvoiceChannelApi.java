package com.yuanyuan.channel.tax.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 电子发票渠道（中国站 C3-4b，cn-#38；中国站设计 §5.8）：经发票接入包（契约 {@code shop-spi-invoice}，首个包诺诺）开蓝票、查询、红冲。
 * 只给 invoice 模块用（C3-4c）；发票属税务，外部开票服务经 channel-tax 接入，不新增渠道模块。
 *
 * <p>开票异步：提交只表示受理，结果按请求号查询。请求号是幂等键，同一请求号重复提交不会重复开具。渠道错误不抛异常，按 {@link Submission.Result} /
 * {@link Lookup.Found} 返回，由调用方决定重试或转人工。行金额含税、已扣优惠，税额用 C3-4a 订单行上的价内税额（渠道不重算）。
 */
public interface InvoiceChannelApi {

    /** 开蓝票。 */
    Submission issue(IssueInvoiceCommand command);

    /** 全额红冲；服务商不支持红冲时返回 {@link Submission.Result#UNSUPPORTED}（转人工在服务商后台红冲）。 */
    Submission red(RedInvoiceCommand command);

    /** 按请求号查结果（蓝票、红票都可）。 */
    Lookup query(String requestNo);

    /** 当前发票服务商是否支持红冲（没有绑定服务商时为 false；渠道暂时不可用时按支持返回，由提交结果 UNSUPPORTED 兜底）。 */
    boolean redSupported();

    /**
     * 开蓝票命令。{@code toString} 不输出抬头名称、税号与联系方式。
     *
     * @param requestNo 开票请求号（1–40 位字母、数字、连字符、下划线）
     * @param special 数电专票（单位抬头）；否则数电普票
     */
    record IssueInvoiceCommand(
            String requestNo, boolean special, Title title, List<Line> lines, String remark, Instant requestedAt) {

        public IssueInvoiceCommand {
            Objects.requireNonNull(requestNo, "requestNo");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(requestedAt, "requestedAt");
            lines = List.copyOf(lines);
        }

        @Override
        public String toString() {
            return "IssueInvoiceCommand[requestNo=" + requestNo + ", special=" + special + ", title=" + title
                    + ", lines=" + lines.size() + "]";
        }
    }

    /**
     * 抬头。
     *
     * @param company 单位（须税号）；否则个人
     */
    record Title(
            boolean company,
            String name,
            String taxNo,
            String address,
            String phone,
            String bankName,
            String bankAccount,
            String mobile,
            String email) {

        @Override
        public String toString() {
            return "Title[company=" + company + ", name=***, taxNo=" + (taxNo == null ? "null" : "***")
                    + ", contact=***]";
        }
    }

    /** 发票行（含税、已扣优惠；税额照传）。 */
    record Line(
            String name,
            String taxCode,
            String spec,
            String unit,
            BigDecimal quantity,
            Money amount,
            BigDecimal taxRate,
            Money taxAmount) {}

    /**
     * 全额红冲命令。
     *
     * @param reason RETURN / WRONG_ISSUE / SERVICE_STOPPED / ALLOWANCE
     */
    record RedInvoiceCommand(
            String requestNo, String originalRequestNo, String originalInvoiceNo, String reason, Instant requestedAt) {}

    /**
     * 提交结果。
     *
     * @param providerSerialNo 服务商流水号（受理时，可空）
     * @param reasonCode 拒绝原因码（BUYER_INVALID、LINE_INVALID、QUOTA_EXCEEDED、SELLER_INVALID、ORIGINAL_INVALID、OTHER；请求不合格为
     *     REQUEST_INVALID）
     * @param detail 给运营看的说明（不含购方信息）
     */
    record Submission(Result result, String providerSerialNo, String reasonCode, String detail) {

        public enum Result {
            /** 已受理，按请求号查询结果。 */
            ACCEPTED,
            /** 服务商拒开或请求不合格：改正后用新请求号重开，不要原样重试。 */
            REJECTED,
            /** 渠道暂不可用（网络、5xx、限流、鉴权、熔断）：原请求号稍后重试。 */
            RETRY,
            /** 结果未知（写请求读超时）：先按请求号查询，查无再用原请求号重提。 */
            UNKNOWN,
            /** 没有绑定发票服务商、包被停用，或服务商不支持该操作。 */
            UNSUPPORTED
        }
    }

    /** 查询结果。 */
    record Lookup(Found found, InvoiceView invoice) {

        public enum Found {
            /** 查到（{@link #invoice()} 非空）。 */
            FOUND,
            /** 服务商没有这个请求号。 */
            NOT_FOUND,
            /** 渠道暂不可用，稍后再查。 */
            RETRY,
            /** 没有绑定发票服务商或包被停用。 */
            UNSUPPORTED
        }
    }

    /**
     * 发票结果。
     *
     * @param status PROCESSING / ISSUED / FAILED / VOIDED
     */
    record InvoiceView(
            String requestNo,
            String providerSerialNo,
            String status,
            String invoiceNo,
            Instant issuedAt,
            Money total,
            Money totalTax,
            String pdfUrl,
            String ofdUrl,
            String failReason) {}
}
