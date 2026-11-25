package com.yuanyuan.chat.api;

import java.io.IOException;

/** 一条下行连接的接收方（接口层接到 SSE）。任一方法抛异常即视为断开，连接随即释放。都在同一个虚拟线程里按序调用。 */
public interface ChatStreamListener<S> {

    void onMessage(ChatMessageView message) throws IOException;

    /** 已推过的消息补上了译文（只有坐席连接）：同一序号再来一次，客户端按序号覆盖；不推进续传进度，接到 SSE 时不带 id 行。 */
    default void onUpdate(ChatMessageView message) throws IOException {
        onMessage(message);
    }

    void onSession(S session) throws IOException;

    void onPing() throws IOException;

    /** 每 30 秒问一次观看者还能不能看（登录、权限等接口层知道的条件）；false 即结束。会话归属与开关由 chat 自己复核。 */
    default boolean allowed() {
        return true;
    }

    /** 结束（到时长上限、停机、开关关闭、不再可读、断开或出错），总会调用且只调用一次。 */
    void onEnd();
}
