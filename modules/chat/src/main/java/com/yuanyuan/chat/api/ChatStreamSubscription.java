package com.yuanyuan.chat.api;

/** 下行连接；关闭后释放线程与名额，可重复调用。 */
public interface ChatStreamSubscription extends AutoCloseable {

    @Override
    void close();
}
