package com.yuanyuan.spi.messaging;

import java.util.Objects;

/**
 * 一个收件地址的退信或投诉（契约 1.1）。
 *
 * @param type 硬退信或投诉（软退信、暂时性失败不在契约里，包直接忽略）
 * @param address 收件地址（个人信息：平台收到后只取哈希，{@code toString} 不输出）
 * @param providerMessageId 供应商侧的消息 id，没有时为空串
 */
public record MailFeedback(Type type, String address, String providerMessageId) {

    public enum Type {
        /** 永久退信（地址不存在、域名不收信……）：之后对该地址的所有邮件（含事务类）都不再发。 */
        HARD_BOUNCE,
        /** 收件人标记为垃圾邮件：同上。 */
        COMPLAINT
    }

    public MailFeedback {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(address, "address");
        providerMessageId = providerMessageId == null ? "" : providerMessageId;
    }

    @Override
    public String toString() {
        return "MailFeedback[type=" + type + ", providerMessageId=" + providerMessageId + "]";
    }
}
