package com.yuanyuan.common.event;

/**
 * 事件监听器的执行通道（全局 review H6，变更 iteration-5 #817）。
 *
 * <p>缺省通道给交易主链路的监听器用，并发上限是连接池的一半。会同步调用模型等慢外部服务的监听器（一次几秒到几十秒）
 * 如果也占这条通道，积压时会把额度占满，支付、履约、通知的监听器只能排队。这类监听器在方法上另加
 * {@code @Async(ListenerExecutors.SLOW)} 走单独的通道：自己的并发上限、自己的排队，不占缺省额度。
 * 事件发布登记、失败补投的语义不变（仍是 {@code @ApplicationModuleListener}）。
 */
public final class ListenerExecutors {

    /** 慢监听器通道的执行器 bean 名（app 的 EventListenerExecutionConfiguration 提供）。 */
    public static final String SLOW = "slowEventListenerExecutor";

    private ListenerExecutors() {}
}
