package com.yuanyuan.spi.invoice;

import java.util.Objects;

/** 开票或红冲的提交结果：已受理（结果待查询或推送）或被服务商明确拒绝（不重试，按原因码处理）。 */
public sealed interface InvoiceSubmission {

    String requestNo();

    /**
     * 服务商已受理。
     *
     * @param providerSerialNo 服务商流水号（可空：有的服务商只按请求号查询）
     */
    record Accepted(String requestNo, String providerSerialNo) implements InvoiceSubmission {
        public Accepted {
            Objects.requireNonNull(requestNo, "requestNo");
        }
    }

    /**
     * 服务商拒绝开具（参数不合格、额度不足……）。
     *
     * @param reasonCode {@link InvoiceReasons}
     * @param message 服务商的说明（给运营看，不含个人信息）
     */
    record Rejected(String requestNo, String reasonCode, String message) implements InvoiceSubmission {
        public Rejected {
            Objects.requireNonNull(requestNo, "requestNo");
            Objects.requireNonNull(reasonCode, "reasonCode");
        }
    }
}
