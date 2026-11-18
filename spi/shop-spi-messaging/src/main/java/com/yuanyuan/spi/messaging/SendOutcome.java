package com.yuanyuan.spi.messaging;

import java.util.Objects;

/** 发送结果：已受理，或被供应商明确拒绝（终态）。临时故障不在这里，抛 {@code SpiException}。 */
public sealed interface SendOutcome permits SendOutcome.Accepted, SendOutcome.Rejected {

    /**
     * 供应商已受理。
     *
     * @param providerMessageId 供应商侧的消息 id（SMTP 为 Message-ID 头的值），写入发送日志，回执、退信与投诉关联用
     */
    record Accepted(String providerMessageId) implements SendOutcome {
        public Accepted {
            Objects.requireNonNull(providerMessageId, "providerMessageId");
        }
    }

    /**
     * 供应商明确拒绝：重试也不会成功，平台记 FAILED 终态。
     *
     * @param reasonCode 标准原因码（{@link MessagingReasons}）
     * @param detail 给运维看的说明（如 SMTP 返回码与异常类型），不得含收件地址与正文
     */
    record Rejected(String reasonCode, String detail) implements SendOutcome {
        public Rejected {
            Objects.requireNonNull(reasonCode, "reasonCode");
            detail = detail == null ? "" : detail;
        }
    }
}
