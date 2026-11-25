package com.yuanyuan.chat.application;

/** 会话有新内容：唤醒所有实例上等它的下行连接。只是加速，收不到也会按轮询间隔读库补齐。 */
public interface ChatWake {

    /** 跨实例广播；不得阻塞调用方，失败只记日志。 */
    void broadcast(long sessionId);
}
