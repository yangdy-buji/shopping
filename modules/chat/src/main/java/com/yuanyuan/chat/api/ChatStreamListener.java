package com.yuanyuan.chat.api;

import java.io.IOException;

/** 一条下行连接的接收方（接口层接到 SSE）。任一方法抛异常即视为断开，连接随即释放。都在同一个虚拟线程里按序调用。 */
public interface ChatStreamListener<S> {

    void onMessage(ChatMessageView message) throws IOException;

    void onSession(S session) throws IOException;

    void onPing() throws IOException;

    /** 正常结束（到时长上限、停机、开关关闭、会话不再可读）；断开时不调用。 */
    void onEnd();
}
