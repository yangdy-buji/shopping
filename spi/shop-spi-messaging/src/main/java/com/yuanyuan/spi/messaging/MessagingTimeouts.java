package com.yuanyuan.spi.messaging;

/**
 * 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}）。包内连接与读写各有自己的超时（SMTP：连接 3 秒、每条命令读写 5 秒，非功能与安全基线 §4），
 * 运行时的超时只作兜底，取大于包内最坏耗时的值：运行时先判超时会把可能已经被服务器接受的邮件当成「结果未知」再重投，造成重复发信。
 */
public final class MessagingTimeouts {

    /** 发送一封（SMTP 一次会话约 7 条命令，最坏约 3 + 7 × 5 秒）。 */
    public static final long SEND_MS = 60_000;

    private MessagingTimeouts() {}
}
